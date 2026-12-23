package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.ToIntFunction;

/**
 * Pure Java 8, {@link SymbolTable}-driven {@link MethodHandle} adapter wiring
 * real Minecraft 1.21.1 hooks into {@link HostCoreRuntime}.
 *
 * <p>Every Minecraft class, field, and method lookup runs strictly through the
 * active {@link SymbolTable} ({@code MVMAP} v1); zero inline obfuscated names
 * or version ternaries exist here. Covers:
 * <ul>
 *   <li>Real {@code HF_TERRAIN_ATLAS_TEX}, {@code HF_LIGHTMAP_TEX_ID},
 *       {@code HF_EYE_IN_WATER}, framebuffer, depth-far, and camera matrices
 *       via {@link RenderFrameSync}.</li>
 *   <li>{@code EV_KEY}, {@code EV_CHAR}, {@code EV_MOUSE_BTN}, and
 *       {@code EV_SCROLL} transport plus DPI normalization via
 *       {@link InputDpiNormalizer}.</li>
 *   <li>Multi-player tracking keyed by {@code entityId} via
 *       {@link PlayerInvSync} (never indexing {@code players.get(0)}).</li>
 *   <li>Authoritative single-fire block events via {@link WorldEventGate}.</li>
 *   <li>{@code OUT_CAMERA_OVERRIDE}, {@code OUT_SET_ANGLES}, cursor grab, and
 *       fog color tinting.</li>
 *   <li>ABI v2 {@code CMD_SET_BLOCK} and {@code CMD_BLOCK_BATCH} (with
 *       {@code dim} and {@code stateMeta}) plus {@code CMD_MARK_SECTION_DIRTY}
 *       and {@code CMD_DIRTY_CHUNK}.</li>
 * </ul>
 */
public final class MinecraftAdapter21
    implements MarrowBridge.Dispatcher,
        MarrowBridge.ExtraDispatcher,
        HostCoreRuntime.ServerCommandListener,
        HostCoreRuntime.ClientCommandListener,
        MarrowBridge.ErrorSink {

    /** Numeric version tag for Minecraft 1.21.1 ({@code 12101}). */
    public static final int MC_VERSION = HostAbi.MC_1_21_1;

    /** ABI v2 {@code CMD_SET_BLOCK} fixed header length in bytes. */
    public static final int CMD_SET_BLOCK_HEADER_BYTES = 20;

    /** ABI v2 {@code CMD_BLOCK_BATCH} fixed header length in bytes. */
    public static final int CMD_BLOCK_BATCH_HEADER_BYTES = 16;

    /** ABI v2 {@code CMD_BLOCK_BATCH} per-edit stride in bytes ({@code BlockEdit}). */
    public static final int CMD_BLOCK_EDIT_BYTES = 16;

    /** ABI v2 {@code CMD_MARK_SECTION_DIRTY} payload length in bytes. */
    public static final int CMD_MARK_SECTION_DIRTY_BYTES = 12;

    /** ABI v2 {@code CMD_DIRTY_CHUNK} payload length in bytes. */
    public static final int CMD_DIRTY_CHUNK_BYTES = 16;

    /** ABI v2 {@code CMD_OPEN_SCREEN} payload length in bytes. */
    public static final int CMD_OPEN_SCREEN_BYTES = 16;
    private static final long TERRAIN_INGEST_HOOK_MASK =
        HostAbi.HOOK_TERRAIN_REBUILD | HostAbi.HOOK_TERRAIN_DRAW | HostAbi.HOOK_ENTITY_CULL;
    private static final MethodType MT_O_ = MethodType.methodType(Object.class);
    private static final MethodType MT_O_O = MethodType.methodType(Object.class, Object.class);
    private static final MethodType MT_O_OO = MethodType.methodType(Object.class, Object.class, Object.class);
    private static final MethodType MT_O_S = MethodType.methodType(Object.class, String.class);
    private static final MethodType MT_I_O = MethodType.methodType(int.class, Object.class);
    private static final MethodType MT_I_OO = MethodType.methodType(int.class, Object.class, Object.class);
    private static final MethodType MT_J_O = MethodType.methodType(long.class, Object.class);
    private static final MethodType MT_F_ = MethodType.methodType(float.class);
    private static final MethodType MT_FA_ = MethodType.methodType(float[].class);
    private static final MethodType MT_V_O = MethodType.methodType(void.class, Object.class);
    private static final MethodType MT_O_OIIII = MethodType.methodType(
        Object.class, Object.class, int.class, int.class, int.class, int.class);
    private static final MethodType MT_F_OF = MethodType.methodType(float.class, Object.class, float.class);
    private static final MethodType MT_F_OOF = MethodType.methodType(float.class, Object.class, Object.class, float.class);
    private static final MethodType MT_D_O = MethodType.methodType(double.class, Object.class);
    private static final MethodType MT_Z_O = MethodType.methodType(boolean.class, Object.class);
    private static final MethodType MT_Z_OO = MethodType.methodType(boolean.class, Object.class, Object.class);
    private static final MethodType MT_V_OOO = MethodType.methodType(void.class, Object.class, Object.class, Object.class);
    private static final MethodType MT_V_6O = MethodType.methodType(
        void.class, Object.class, Object.class, Object.class, Object.class, Object.class, Object.class);
    private static final MethodType MT_V_6OZO = MethodType.methodType(
        void.class, Object.class, Object.class, Object.class, Object.class, Object.class, Object.class,
        boolean.class, Object.class);

    /** Default Minecraft near clip plane in blocks. */
    public static final float DEFAULT_NEAR_PLANE = 0.05f;

    /** Canonical resource location for the 1.21.1 terrain block texture atlas. */
    public static final String BLOCKS_ATLAS_ID = "minecraft:textures/atlas/blocks.png";

    /** Optional hook applying a 16-bit Marrow {@code stateMeta} value to a {@code BlockState}. */
    public interface StateMetaMapper {
        /** Returns the target {@code BlockState} for {@code (block, baseState, stateMeta)}. */
        Object apply(Object block, Object baseState, int stateMeta);
    }

    /** Optional hook resolving a Marrow block {@code defId} or {@code stateId} to a {@code BlockState}. */
    public interface BlockStateResolver {
        /** Returns a host {@code BlockState} for {@code stateId}, or {@code null} to fall back to vanilla lookup. */
        Object resolve(int stateId, int stateMeta);
    }

    /** Optional hook bridging non-empty 1.21.1 {@code DataComponentPatch} values to {@code ComponentInternBridge} IDs. */
    public interface ComponentMetaCodec {
        /** Interns a non-empty {@code DataComponentPatch} and returns its {@code metaId} (or {@code 0}). */
        int internPatch(Object componentPatch, ComponentInternBridge bridge);
    }

    // Additional Mojang class names used by runtime MethodHandle binding.
    private static final String MOJANG_RENDER_SYSTEM = "com/mojang/blaze3d/systems/RenderSystem";
    private static final String MOJANG_TEXTURE_MANAGER = "net/minecraft/client/renderer/texture/TextureManager";
    private static final String MOJANG_ABSTRACT_TEXTURE = "net/minecraft/client/renderer/texture/AbstractTexture";
    private static final String MOJANG_TEXTURE_ATLAS = "net/minecraft/client/renderer/texture/TextureAtlas";
    private static final String MOJANG_FOG_TYPE = "net/minecraft/world/level/material/FogType";
    private static final String MOJANG_VEC3 = "net/minecraft/world/phys/Vec3";
    private static final String MOJANG_AABB = "net/minecraft/world/phys/AABB";
    private static final String MOJANG_ENTITY_TYPE = "net/minecraft/world/entity/EntityType";
    private static final String MOJANG_BLOCK_ENTITY = "net/minecraft/world/level/block/entity/BlockEntity";
    private static final String MOJANG_BLOCK_ENTITY_TYPE = "net/minecraft/world/level/block/entity/BlockEntityType";
    private static final String MOJANG_ENTITY_RENDER_DISPATCHER =
        "net/minecraft/client/renderer/entity/EntityRenderDispatcher";
    private static final String MOJANG_BE_RENDER_DISPATCHER =
        "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher";
    private static final String MOJANG_CLIENT_MANNEQUIN = "net/minecraft/client/entity/ClientMannequin";
    private static final String MOJANG_OPTION_INSTANCE = "net/minecraft/client/OptionInstance";
    private static final String MOJANG_ENTITY = "net/minecraft/world/entity/Entity";
    private static final String MOJANG_LIVING_ENTITY = "net/minecraft/world/entity/LivingEntity";
    private static final String MOJANG_PLAYER = "net/minecraft/world/entity/player/Player";
    private static final String MOJANG_INVENTORY = "net/minecraft/world/entity/player/Inventory";
    private static final String MOJANG_ABSTRACT_MENU = "net/minecraft/world/inventory/AbstractContainerMenu";
    private static final String MOJANG_GAME_TYPE = "net/minecraft/world/level/GameType";
    private static final String MOJANG_ITEM = "net/minecraft/world/item/Item";
    private static final String MOJANG_ITEM_LIKE = "net/minecraft/world/level/ItemLike";
    private static final String MOJANG_ITEM_ENTITY = "net/minecraft/world/entity/item/ItemEntity";
    private static final String MOJANG_DATA_COMPONENT_PATCH = "net/minecraft/core/component/DataComponentPatch";
    private static final String MOJANG_BLOCK = "net/minecraft/world/level/block/Block";
    private static final String MOJANG_BLOCK_STATE = "net/minecraft/world/level/block/state/BlockState";
    private static final String MOJANG_BLOCK_STATE_BASE =
        "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase";
    private static final String MOJANG_STATE_DEFINITION = "net/minecraft/world/level/block/state/StateDefinition";
    private static final String MOJANG_REGISTRY = "net/minecraft/core/Registry";
    private static final String MOJANG_ID_MAP = "net/minecraft/core/IdMap";
    private static final String MOJANG_RESOURCE_LOCATION = "net/minecraft/resources/ResourceLocation";
    private static final String MOJANG_RESOURCE_KEY = "net/minecraft/resources/ResourceKey";
    private static final String MOJANG_DIRECTION = "net/minecraft/core/Direction";
    private static final String MOJANG_CHUNK_ACCESS = "net/minecraft/world/level/chunk/ChunkAccess";
    private static final String MOJANG_USE_ON_CONTEXT = "net/minecraft/world/item/context/UseOnContext";
    private static final String MOJANG_BLOCKABLE_EVENT_LOOP = "net/minecraft/util/thread/BlockableEventLoop";
    private static final String MOJANG_OPTIONS = "net/minecraft/client/Options";
    private static final String MOJANG_KEY_MAPPING = "net/minecraft/client/KeyMapping";
    private static final String MOJANG_ABILITIES = "net/minecraft/world/entity/player/Abilities";
    private static final String MOJANG_COMMAND_SOURCE_STACK = "net/minecraft/commands/CommandSourceStack";
    private static final String MOJANG_DAMAGE_SOURCE = "net/minecraft/world/damagesource/DamageSource";
    private static final String MOJANG_LEVEL_CHUNK = "net/minecraft/world/level/chunk/LevelChunk";
    private static final String MOJANG_ITEM_ENCHANTMENTS = "net/minecraft/world/item/enchantment/ItemEnchantments";
    private static final String MOJANG_CLIENT_PACKET_LISTENER =
        "net/minecraft/client/multiplayer/ClientPacketListener";
    private static final String MOJANG_HOLDER = "net/minecraft/core/Holder";
    private static final String MOJANG_MOB_EFFECTS = "net/minecraft/world/effect/MobEffects";
    private static final String MOJANG_MOB_EFFECT_INSTANCE = "net/minecraft/world/effect/MobEffectInstance";
    private static final String MOJANG_LEVEL_RESOURCE = "net/minecraft/world/level/storage/LevelResource";
    private static final String MOJANG_LEVEL_STORAGE_ACCESS =
        "net/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess";
    private static final String MOJANG_LEVEL_DIRECTORY =
        "net/minecraft/world/level/storage/LevelStorageSource$LevelDirectory";
    private static final String GAME_PROFILE_INTERNAL = "com/mojang/authlib/GameProfile";
    private static final String MOJANG_SCREEN = "net/minecraft/client/gui/screens/Screen";
    private static final String MOJANG_BLOCK_COLOR = "net/minecraft/client/color/block/BlockColor";
    private static final String MOJANG_BLOCK_COLORS = "net/minecraft/client/color/block/BlockColors";
    private static final String MOJANG_ITEM_COLOR = "net/minecraft/client/color/item/ItemColor";
    private static final String MOJANG_ITEM_COLORS = "net/minecraft/client/color/item/ItemColors";
    private static final String DESC_BLOCK_COLOR_GET =
        "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;I)I";
    private static final String DESC_ITEM_COLOR_GET = "(Lnet/minecraft/world/item/ItemStack;I)I";
    private static final String CFG_UI_MC_PAUSE_SCREEN = "ui.mc_pause_screen";
    private static final String CFG_UI_MC_CONTAINER_SCREEN = "ui.mc_container_screen";
    private static final String CFG_UI_MC_CREATIVE_SCREEN = "ui.mc_creative_screen";
    private static final String CFG_UI_MC_CREATIVE_SEARCH = "ui.mc_creative_search";
    private static final String CFG_UI_MC_TITLE_SCREEN = "ui.mc_title_screen";
    private static final String CFG_UI_MODS_MENU_OPEN = "ui.mods_menu_open";
    private static final String MOJANG_CREATIVE_SCREEN =
        "net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen";
    private static final String MOJANG_EDIT_BOX =
        "net/minecraft/client/gui/components/EditBox";
    private static final String MOJANG_BUTTON = "net/minecraft/client/gui/components/Button";
    private static final String MOJANG_ABSTRACT_WIDGET =
        "net/minecraft/client/gui/components/AbstractWidget";
    private static final String MOJANG_ABSTRACT_CONTAINER_EVENT_HANDLER =
        "net/minecraft/client/gui/components/events/AbstractContainerEventHandler";
    private static final String MOJANG_GUI_EVENT_LISTENER =
        "net/minecraft/client/gui/components/events/GuiEventListener";
    private static final String[] MOVEMENT_KEY_FIELDS = {
        "keyUp", "keyDown", "keyLeft", "keyRight",
        "keyJump", "keyShift", "keySprint", "keyAttack", "keyUse"
    };

    private static final int HOOK_BIT_WORLD_LOAD = 25;
    private static final int HOOK_BIT_WORLD_SAVE = 26;
    private static final int SET_BLOCK_NOTIFY_AND_CLIENT = 3;
    private static final int SET_BLOCK_CLIENT_ONLY = 2;
    private static final int MAX_HOTBAR_SLOT = 8;
    private static final int MAX_TRACKED_MOUSE_BUTTON = 31;
    private static final int GLFW_FOCUSED = 0x00020001;
    private static final int GLFW_VISIBLE = Mc21PatchPlan.GLFW_VISIBLE;
    private static final int GLFW_AUTO_ICONIFY = 0x00020006;
    private static final int GLFW_FOCUS_ON_SHOW = 0x0002000C;
    private static final int GLFW_FALSE = 0;
    private static final int GLFW_CURSOR = 0x00033001;
    private static final int GLFW_CURSOR_NORMAL = 0x00034001;
    private static final int GLFW_CURSOR_DISABLED = 0x00034003;
    private static final float MIN_DT_SEC = 1.0e-6f;
    private static final float MAX_DT_SEC = 0.5f;
    private static final int MOVE_ALLOW_FLIGHT = 1 << 0;
    private static final int MOVE_FLYING = 1 << 1;
    private static final int MOVE_SET_THRUST = 1 << 2;
    private static final int MOVE_FORWARD = 1 << 4;
    private static final int MOVE_BACK = 1 << 5;
    private static final int MOVE_LEFT = 1 << 6;
    private static final int MOVE_RIGHT = 1 << 7;
    private static final int MOVE_JUMP = 1 << 8;
    private static final int MOVE_SNEAK = 1 << 9;
    private static final int MOVE_SPRINT = 1 << 10;
    private static final int MOVE_ATTACK = 1 << 11;
    private static final int MOVE_USE = 1 << 12;
    private static final int MOVE_SET_ANGLES = 1 << 13;
    private static final int GLFW_KEY_E = 69;
    private static final int GLFW_KEY_F1 = 290;

    // CMD_STORAGE_TRANSFER wire header & flags live on VanillaPortBusBridge.

    private static final int MCNT_FLAG_SHAPES_V1 = 1 << 1;
    private static final int MSHP_MAGIC = 0x4D534850;
    private static final int MSHP_HEADER_BYTES = 16;
    private static final int MSHP_STRIDE = 16;
    private static final int RENDER_CUTOUT = 1;
    private static final int RENDER_TRANSLUCENT = 2;
    private static final int MAX_SOUND_VOICES = 64;
    private static final int DIRTY_DEDUP_SIZE = 2048;
    private static final int DIRTY_DEDUP_MASK = DIRTY_DEDUP_SIZE - 1;
    private static final int DIRTY_DEDUP_MAX_LOAD = 1536;
    private static final long DIRTY_DEDUP_EMPTY = Long.MIN_VALUE;
    private static final double DEFAULT_PLAYER_EYE_HEIGHT = 1.62d;
    private static final String VIRTUAL_PACK_ID = "marrow:clot";
    private static final String OPAQUE_PATCH_KEY = "marrow:opaque_patch";

    private static volatile MinecraftAdapter21 active;

    private final HostCoreRuntime runtime;
    private final HostDiagRing diag;
    private final MethodHandles.Lookup lookup = MethodHandles.lookup();
    private final Set<String> loggedOnce = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final ConcurrentHashMap<Long, Object> playersById = new ConcurrentHashMap<Long, Object>();
    private final ConcurrentHashMap<Long, Object> itemsByHash = new ConcurrentHashMap<Long, Object>();
    private final ConcurrentHashMap<Object, Long> itemHashCache = new ConcurrentHashMap<Object, Long>();
    private final Map<Object, String> itemNameByObj =
        Collections.synchronizedMap(new IdentityHashMap<Object, String>());
    private volatile boolean vanillaCatalogPublished;
    private final Object portBusLock = new Object();
    private volatile VanillaPortBusBridge portBusBridge;
    private volatile ClassLoader portBusBridgeLoader;
    private final MarrowBridge.Hooks17 fogHooks = new FogBridgeHooks();

    // Thread-confined client scratch buffers (zero heap allocation on hot paths).
    private final byte[] clientEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final float[] mvScratch = new float[RenderFrameSync.MATRIX_FLOATS];
    private final float[] projScratch = new float[RenderFrameSync.MATRIX_FLOATS];
    private final float[] invScratch = new float[RenderFrameSync.MATRIX_FLOATS];
    private Object invMatrixTmp;
    private MethodHandle mhMatGet;
    private MethodHandle mhMatInvert;
    private Class<?> boundMatClass;
    private final long[] prevKeys = new long[8];
    private int mouseButtonsMask;
    private static final long SLOW_FRAME_JAVA_THRESHOLD_NS = 100_000_000L;
    private static final long SLOW_FRAME_JAVA_COOLDOWN_NS = 250_000_000L;
    private static final int SLOW_FRAME_JAVA_MAX_LOGS = 30;
    private long lastWorldSyncFrame = -1L;
    private long lastFrameNs;
    private long lastFrameBeginWallNs;
    private long lastFrameEndNs;
    private long lastHudEndNs;
    private long slowFrameTickNs;
    private long slowFrameIngestNs;
    private long slowFrameLightNs;
    private long slowFrameHudNs;
    private long slowFrameSwapNs;
    private long slowFrameDirtyNs;
    private long slowFrameMmdl2Ns;
    private long slowFrameTickNestedNs;
    private boolean inOnTick;
    private long slowFrameLastLogNs;
    private int slowFrameLogCount;
    private boolean virtualInputActive;
    private boolean prevBotAtk;
    private boolean prevBotUse;
    private boolean prevSynthKeyE;
    private boolean prevSynthKeyEsc;
    private boolean prevSynthKeyF1;
    private boolean dispatchingSyntheticKey;

    // Thread-confined server scratch buffers.
    private final byte[] serverEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final Set<Long> seenOnlineIds = new HashSet<Long>();

    // Cached host references and extension hooks.
    private volatile Object minecraftInstance;
    private volatile Object serverInstance;
    private volatile long windowHandle;
    private volatile Handles handles;
    private volatile Object cachedBlocksAtlasLoc;
    private volatile boolean itemIndexBuilt;
    private volatile StateMetaMapper stateMetaMapper;
    private volatile BlockStateResolver blockStateResolver;
    private volatile ComponentMetaCodec componentMetaCodec;
    private volatile boolean installed;
    private volatile boolean splashDone;
    private volatile boolean quitRequested;
    private volatile boolean marrowScreenOpen;
    private volatile int marrowScreenId;
    private volatile long lastInteractCancelTick = Long.MIN_VALUE;
    private volatile int lastInteractCancelDim;
    private volatile long lastInteractCancelPos64;
    private volatile int lastInteractCancelBits;
    private volatile boolean pendingMarrowScreenWorldClose;
    private volatile WeakReference<Object> lastObservedClientLevel;
    private volatile MethodHandle glfwSetInputModeHandle;
    private volatile ClassLoader glfwSetInputModeLoader;
    private volatile boolean glfwSetInputModeProbed;

    // Counters for telemetry and testing.
    private volatile long netC2sCount;
    private volatile Object lastNetPacket;
    private volatile long dirtySectionEvents;
    private volatile long blocksSetCount;
    private volatile long dirtySectionCommands;
    private volatile long chunkSectionsIngested;
    private volatile long chunkUnloadsEmitted;
    private volatile long lastStorageTransferMoved;
    private volatile long soundsDispatched;

    private final Object playerInvRegionLock = new Object();
    private volatile OffHeapRegion localPlayerInvRegion;
    private final byte[] invSnapScratch = new byte[PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES];
    private final AtomicInteger globalInvGen = new AtomicInteger();

    private final Object chunkIngestLock = new Object();
    private final AtomicInteger chunkIngestGen = new AtomicInteger();
    private final short[] paletteScratch = new short[ChunkIngestBridge.MAX_INDIRECT_PALETTE_LEN];
    private final short[] uniformPaletteScratch1 = new short[1];
    private final int[] lightFillScratch = new int[2];
    private final int[] biomesScratch = new int[ChunkIngestBridge.BIOME_COUNT];
    private volatile Object vesselMmdl2BiomeLevel;
    private Class<?> cachedGraphicsModeOptionsClass;
    private Field cachedGraphicsModeField;
    private Object cachedBiomeRegistryLevel;
    private Object cachedBiomeRegistry;
    private static final long LIVE_CHUNK_INGEST_RING_BYTES = 32L * 1024L * 1024L;
    private static final int PENDING_INGEST_RETRY_MAX = 32_768;
    static final int PENDING_INGEST_MAX_PER_DRAIN = 32;
    static final int PENDING_INGEST_MIN_PER_DRAIN = 4;
    static final long PENDING_INGEST_BUDGET_NS = 2_000_000L;
    private static final int PENDING_LIGHT_RETRY_MAX = 16_384;
    private static final int PENDING_LIGHT_RETRY_BUDGET = 16;
    private static final int OVERWORLD_SKY_RETRY_MIN_SECTION_Y = 0;
    private static final int OVERWORLD_SKY_EMPTY_RETRY_MIN_SECTION_Y = 3;
    static final int LIGHT_LAYER_UNAVAILABLE = 0;
    static final int LIGHT_LAYER_PRESENT = 1;
    static final int LIGHT_LAYER_MISSING = -1;
    static final int LIGHT_LAYER_EMPTY = -2;
    private static final long[] LIGHT_RETRY_DELAY_TICKS = new long[] { 2L, 10L, 40L, 120L };
    private final long[] dirtyDedupKeys = new long[DIRTY_DEDUP_SIZE];
    private int dirtyDedupCount;
    private final LinkedHashSet<Long> pendingIngestRetry = new LinkedHashSet<Long>();
    private volatile boolean pendingIngestRetryNonEmpty;
    private final LinkedHashMap<Long, Long> pendingLightRetry = new LinkedHashMap<Long, Long>();
    private volatile boolean pendingLightRetryNonEmpty;
    private volatile boolean chunkIngestRingInitAttempted;
    private final double[] camPosScratch = new double[3];
    private volatile double lastCamX;
    private volatile double lastCamY;
    private volatile double lastCamZ;
    private volatile boolean hasLastCamPos;
    private volatile boolean standingChunkIngestedThisWorld;
    private final AtomicBoolean vanillaCatalogPublishInFlight = new AtomicBoolean();
    private final AtomicLong vanillaRecipesPublishSeq = new AtomicLong();
    private volatile WeakReference<Object> lastSelectWorldScreenRef;
    private volatile WeakReference<Object> lastPrewarmScreenRef;
    private volatile boolean lastWasReceivingScreen;
    private int receivingScreenTicks;
    private volatile boolean firstWorldFrameMarkedThisWorld;
    private int lastEyeBx = Integer.MIN_VALUE;
    private int lastEyeBy = Integer.MIN_VALUE;
    private int lastEyeBz = Integer.MIN_VALUE;
    private Object cachedEyeBlockPos;
    private ClassLoader cachedEyeBlockPosLoader;
    private volatile boolean reloadOverlayActive;

    private final ConcurrentHashMap<Integer, Object> registeredBlocksByDef = new ConcurrentHashMap<Integer, Object>();
    private final ConcurrentHashMap<Integer, Integer> blockMapColorsByDef = new ConcurrentHashMap<Integer, Integer>();
    private final ConcurrentHashMap<Integer, Object> blockItemByBlockDef = new ConcurrentHashMap<Integer, Object>();
    private final Object blockColorsLock = new Object();
    private volatile boolean blockColorsDirty;
    private volatile SymbolTable blockColorsLastSymbols;
    private int blockColorsGeneration;
    private WeakReference<Object> blockColorsAppliedTarget;
    private WeakReference<SymbolTable> blockColorsUnmappedSymbols;
    private final Set<Object> appliedBlockColorBlocks =
        Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
    private WeakReference<Object> itemColorsAppliedTarget;
    private WeakReference<SymbolTable> itemColorsUnmappedSymbols;
    private final Set<Object> appliedItemColorItems =
        Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
    private final ConcurrentHashMap<Integer, Object> registeredEffectsByWireId = new ConcurrentHashMap<Integer, Object>();
    private final ConcurrentHashMap<Integer, Object> registeredEntityTypesByDefId = new ConcurrentHashMap<Integer, Object>();
    private volatile boolean customEffectsFromMcnt;
    private volatile boolean customEntitiesFromMcnt;
    private volatile List<HostKeybindBridge.KeybindSpec> mcntKeybinds = Collections.emptyList();
    private volatile boolean mcntKeybindsFromClot;
    private final Object keybindsLock = new Object();
    private WeakReference<Object> keybindsRegisteredOptions;
    private WeakReference<SymbolTable> keybindsRegisteredSymbols;
    private List<HostKeybindBridge.KeybindSpec> keybindsRegisteredSpecs;
    private final Object netPayloadBridgeLock = new Object();
    private volatile HostNetPayloadBridge netPayloadBridge;
    private WeakReference<SymbolTable> netPayloadBridgeSymbols;
    private WeakReference<ClassLoader> netPayloadBridgeLoader;
    private boolean netPayloadBridgeProbed;
    private final HostWorldActions.EntityTypeResolver entityTypeResolver21 =
        new HostWorldActions.EntityTypeResolver() {
            @Override
            public Object resolveEntityType(int wireDefId) {
                if (wireDefId <= 0) {
                    return null;
                }
                int rawDefId = wireDefId - 1;
                Object custom = registeredEntityTypesByDefId.get(Integer.valueOf(rawDefId));
                if (custom != null || customEntitiesFromMcnt) {
                    return custom;
                }
                return HostCoreRuntime.findRegisteredEntityTypeByDefId(rawDefId);
            }
        };
    private volatile boolean entityRenderersRegistered;
    private final ConcurrentHashMap<String, Object> registeredBlocksById = new ConcurrentHashMap<String, Object>();
    private final ConcurrentHashMap<String, Object> registeredItemsById = new ConcurrentHashMap<String, Object>();
    private final Map<Object, Integer> blockRenderLayers =
        Collections.synchronizedMap(new IdentityHashMap<Object, Integer>());
    private final Map<Object, Integer> defIdByBlock =
        Collections.synchronizedMap(new IdentityHashMap<Object, Integer>());
    private volatile int registeredBlockCount;
    private volatile int registeredItemCount;
    private final List<Object> registeredCreativeItems = new ArrayList<Object>();
    private boolean creativeTabsDirty;
    private volatile Object creativeTabsSyncedConn;
    private volatile Thread renderThread;
    private final Object shadowLock = new Object();
    private volatile ShaderShadowPassDriver shadowDriver;
    private ShaderShadowPassDriver.ShadowGl shadowGl;
    private boolean shadowGlProbed;
    private ClassLoader shadowGlLoader;
    private boolean shadowGlTestOverride;
    private ShaderShadowPassDriver.Mc21ChunkDrawer shadowDrawer;
    private boolean shadowDrawerProbed;
    private ClassLoader shadowDrawerLoader;
    private volatile boolean shadowDestroyPending;
    private volatile boolean inShadowPass;
    private boolean shadowPassRanThisFrame;
    private boolean shaderEnvSyncedThisFrame;
    private long lastShadowPassFrame = Long.MIN_VALUE;
    private final Runnable shadowDisableCallback = new Runnable() {
        @Override
        public void run() {
            requestDestroyShadowResources(false);
            requestReleaseChunkEntitySidecars(false);
        }
    };
    private static final int MAX_DEFERRED_CHUNK_ENTITY_RELEASES = 65536;
    private final Object chunkEntityLock = new Object();
    private volatile VanillaChunkEntityAttrib21 chunkEntityAttrib;
    private VanillaChunkEntityAttrib21.SidecarGl chunkEntityGl;
    private boolean chunkEntityGlTestOverride;
    private boolean chunkEntityGlProbed;
    private ClassLoader chunkEntityGlLoader;
    private SymbolTable chunkEntityVaoGetterSymbols;
    private ClassLoader chunkEntityVaoGetterLoader;
    private volatile boolean chunkEntityReleasePending;
    private volatile boolean chunkEntityClosePending;
    private volatile boolean chunkEntityClearPending;
    private volatile boolean chunkEntityHasTrackedOrPending;
    private volatile int pendingChunkEntityLutEpoch;
    private volatile short[] pendingChunkEntityLut;
    private final java.util.concurrent.ConcurrentLinkedQueue<Object> deferredChunkEntityReleases =
        new java.util.concurrent.ConcurrentLinkedQueue<Object>();
    private final AtomicInteger deferredChunkEntityReleaseCount = new AtomicInteger();
    private volatile SectionCompilerHandles sectionCompilerHandles;
    private final HostCoreRuntime.BlockEntityLutListener blockEntityLutListener21 =
        new HostCoreRuntime.BlockEntityLutListener() {
            @Override
            public void onBlockEntityLutChanged(int epoch, short[] lut) {
                applyBlockEntityLutUpdate(epoch, lut);
            }
        };
    private final MarrowBridge.ChunkEntityHook21 chunkEntityHook21 =
        new MarrowBridge.ChunkEntityHook21() {
            @Override
            public void renderLiquid(
                Object dispatcher, Object pos, Object level, Object consumer, Object blockState, Object fluidState
            ) throws Throwable {
                handleSectionRenderLiquid(dispatcher, pos, level, consumer, blockState, fluidState);
            }

            @Override
            public void renderBatched(
                Object dispatcher, Object blockState, Object pos, Object level,
                Object poseStack, Object consumer, boolean checkSides, Object random
            ) throws Throwable {
                handleSectionRenderBatched(
                    dispatcher, blockState, pos, level, poseStack, consumer, checkSides, random);
            }

            @Override
            public Object buildMesh(Object bufferBuilder) throws Throwable {
                return handleSectionBuildMesh(bufferBuilder);
            }

            @Override
            public void onVertexBufferUploadHead(Object vertexBuffer, Object meshData) {
                handleVertexBufferUploadHead(vertexBuffer, meshData);
            }

            @Override
            public void onVertexBufferUploadTail(Object vertexBuffer) {
                handleVertexBufferUploadTail(vertexBuffer);
            }

            @Override
            public void onVertexBufferClose(Object vertexBuffer) {
                handleVertexBufferClose(vertexBuffer);
            }
        };
    private final HostCoreRuntime.ShadowPass121Hook shadowPass121Hook = new HostCoreRuntime.ShadowPass121Hook() {
        @Override
        public void onBeforeTerrainDraw(
            Object levelRenderer,
            Object renderType,
            double camX,
            double camY,
            double camZ,
            Object modelView,
            Object projection
        ) {
            ShaderGbufferBridge gb = runtime.shaderGbufferBridge();
            if (inShadowPass || (gb != null && gb.isInShadowPass())) {
                return;
            }
            if (gb != null && gb.isEnabled()) {
                syncWorldMatrices(modelView, projection);
                runtime.flushRenderToHostFrame();
                runtime.syncShaderUniforms();
            }
            maybeRunShadowPass(levelRenderer, camX, camY, camZ, modelView, projection);
        }
    };
    private final Object vesselLock = new Object();
    private VesselSuite.EntityAabbReader vesselEntityReader;
    private VesselSuite.BlockEntityPosReader vesselBeReader;
    private VesselSuite.LightmapKeyProvider vesselLightmapProvider;
    private VesselChunkRenderDriver.TerrainGl vesselTerrainGl;
    private VesselHudCacheBridge.HudGl vesselHudGl;
    private VesselImmediateBatcher.StreamingVboFlushSink vesselBatchSink;
    private VesselSuite.ServerTickKeyReader vesselServerTickKeyReader;
    private volatile VesselCullBridge.ChunkIngestOpacityLookup vesselOpacityLookup;
    private VesselCullBridge vesselOpacityLookupOwner;
    private volatile VesselSectionCompileDelegate vesselSectionCompileDelegate;
    private boolean vesselSectionCompileAttempted;
    private boolean vesselRendererNamesRegistered;
    private volatile boolean contentRegistered;
    private volatile boolean proxyCallbacksInstalled;
    private volatile boolean renderLayersApplied;
    private final Set<Integer> appliedRenderLayerDefs = new HashSet<Integer>();
    private final Map<Object, Integer> jeiMenuRevisions =
        Collections.synchronizedMap(new WeakHashMap<Object, Integer>());
    private final HostCoreRuntime.JeiPayloadHandler jeiPayloadHandler21 =
        new HostCoreRuntime.JeiPayloadHandler() {
            @Override
            public boolean onJeiPayload(long senderPlayerId, String channel, byte[] payload, int off, int len) {
                return handleJeiCustomPayloadWithSender(null, senderPlayerId, senderPlayerId != 0L, channel, payload, off, len);
            }
        };
    private final HostCoreRuntime.JeiRecipeResolver defaultJeiRecipeResolver21 =
        new HostCoreRuntime.JeiRecipeResolver() {
            @Override
            public HostCoreRuntime.ResolvedJeiRecipe resolveRecipe(
                int recipeId, long categoryHash, VanillaJeiTransferBridge.VanillaMenuLayout layout
            ) {
                HostCoreRuntime.ResolvedJeiRecipe fromClot = runtime.resolveMrcpJeiRecipe(recipeId, categoryHash, layout);
                if (fromClot != null) {
                    return fromClot;
                }
                return resolveRecipeManagerRecipe21(recipeId, categoryHash, layout);
            }
        };
    private final HostCoreRuntime.NetS2cSender defaultNetS2cSender21 =
        new HostCoreRuntime.NetS2cSender() {
            @Override
            public boolean sendS2c(long playerEntityId, String channel, byte[] payload, int off, int len) {
                return sendPlayerNetS2c21(playerEntityId, channel, payload, off, len);
            }
        };
    private final Object jeiDefaultHandlesLock = new Object();
    private volatile JeiDefaultHandles21 jeiDefaultHandles;
    private final VanillaJeiTransferBridge.ItemIdentityResolver jeiItemResolver21 =
        new VanillaJeiTransferBridge.ItemIdentityResolver() {
            @Override
            public long itemHash(Object hostStack) {
                if (hostStack == null) {
                    return 0L;
                }
                Handles hnd = ensureHandles(hostStack);
                if (hnd == null || hnd.mStackGetItem == null) {
                    return 0L;
                }
                try {
                    if (hnd.mStackEmpty != null && (boolean) hnd.mStackEmpty.invoke(hostStack)) {
                        return 0L;
                    }
                    Object item = hnd.mStackGetItem.invoke(hostStack);
                    return item != null ? resolveItemHash(hnd, item) : 0L;
                } catch (Throwable t) {
                    handleInvokeError("jeiItemResolver21.itemHash", t);
                    return 0L;
                }
            }

            @Override
            public int metaId(Object hostStack) {
                if (hostStack == null) {
                    return ComponentInternBridge.META_ID_EMPTY;
                }
                Handles hnd = ensureHandles(hostStack);
                if (hnd == null || hnd.mStackPatch == null) {
                    return ComponentInternBridge.META_ID_EMPTY;
                }
                try {
                    Object patch = hnd.mStackPatch.invoke(hostStack);
                    if (patch == null || (hnd.mPatchEmpty != null && (boolean) hnd.mPatchEmpty.invoke(patch))) {
                        return ComponentInternBridge.META_ID_EMPTY;
                    }
                    int id = internComponentPatch(patch);
                    return id == ComponentInternBridge.META_ID_INVALID ? ComponentInternBridge.META_ID_EMPTY : id;
                } catch (Throwable t) {
                    handleInvokeError("jeiItemResolver21.metaId", t);
                    return ComponentInternBridge.META_ID_EMPTY;
                }
            }

            @Override
            public Object createStack(long itemHash, int count, int metaId) {
                Handles hnd = ensureHandles(activeServerOrMc());
                if (hnd == null || itemHash == 0L || count <= 0) {
                    return null;
                }
                try {
                    return buildItemStack(hnd, itemHash, count, metaId);
                } catch (Throwable t) {
                    handleInvokeError("jeiItemResolver21.createStack", t);
                    return null;
                }
            }
        };
    private final HostCoreRuntime.HeldStackMetaResolver heldStackMetaResolver21 =
        new HostCoreRuntime.HeldStackMetaResolver() {
            @Override
            public int resolveStackMetaId(Object stack) {
                if (stack == null) {
                    return ComponentInternBridge.META_ID_EMPTY;
                }
                if (stack instanceof McComponentSerializers.ModernStack) {
                    McComponentSerializers.ModernStack ms = (McComponentSerializers.ModernStack) stack;
                    if (ms.count() <= 0) {
                        return ComponentInternBridge.META_ID_EMPTY;
                    }
                    int id = runtime.internModernStack(ms);
                    return id == ComponentInternBridge.META_ID_INVALID ? ComponentInternBridge.META_ID_EMPTY : id;
                }
                Handles hnd = ensureHandles(stack);
                if (hnd != null && hnd.mStackEmpty != null) {
                    try {
                        if ((boolean) hnd.mStackEmpty.invoke(stack)) {
                            return ComponentInternBridge.META_ID_EMPTY;
                        }
                    } catch (Throwable t) {
                        handleInvokeError("heldStackMeta21.isEmpty", t);
                        return ComponentInternBridge.META_ID_EMPTY;
                    }
                }
                return jeiItemResolver21.metaId(stack);
            }
        };
    private volatile boolean useOnTargetListenerInstalled;
    private volatile boolean placementHandlerInstalled;
    private static final int PENDING_PLACEMENT_FACE_CAP = 16;
    private static final int MAX_WATCHED_MOD_ANCHORS = 4096;
    private static final int MAX_PENDING_PORT_PROBES = 4096;
    private static final int MAX_PORT_PROBES_PER_TICK = 128;
    private static final int MAX_BLOCK_STATE_REGISTRY_SIZE = 1048576;
    private final Object pendingFaceLock = new Object();
    private final boolean[] pendingFaceClient = new boolean[PENDING_PLACEMENT_FACE_CAP];
    private final int[] pendingFaceDim = new int[PENDING_PLACEMENT_FACE_CAP];
    private final long[] pendingFacePos = new long[PENDING_PLACEMENT_FACE_CAP];
    private final int[] pendingFaceVal = new int[PENDING_PLACEMENT_FACE_CAP];
    {
        Arrays.fill(pendingFaceVal, -1);
    }
    private final long[] pendingFaceThread = new long[PENDING_PLACEMENT_FACE_CAP];
    private final long[] pendingFaceTick = new long[PENDING_PLACEMENT_FACE_CAP];
    private int pendingFaceCursor;
    private final Object vanillaPortWatchLock = new Object();
    private final Set<PortMirrorContainer.PortKey> watchedModAnchors =
        new LinkedHashSet<PortMirrorContainer.PortKey>();
    private final Set<VanillaPortBusBridge.EndpointKey> pendingVanillaPortProbes =
        new LinkedHashSet<VanillaPortBusBridge.EndpointKey>();
    private volatile long hudDispatchedFrame = -1L;
    private int cancelledVanillaMouseMask;
    private final Object blockStatesPublishLock = new Object();
    private volatile Object publishedBlockStatesRegistry;
    private volatile int publishedBlockStatesSize = -1;
    private final VanillaPortBusBridge.DeltaListener portBusDeltaListener21 =
        new VanillaPortBusBridge.DeltaListener() {
            @Override
            public void onInventoryDelta(VanillaPortBusBridge.InventoryDelta delta) {
                runtime.publishPortMirrorDelta(delta);
            }
        };
    private final HostCoreRuntime.JeiTransferGate jeiTransferGate21 =
        new HostCoreRuntime.JeiTransferGate() {
            @Override
            public boolean allowsVanillaRecipeTransfer(long senderPlayerId) {
                return allowsVanillaRecipeTransfer21(senderPlayerId);
            }
        };
    private final ProxyBlockFactory.PlacementHandler placementHandler21 =
        new ProxyBlockFactory.PlacementHandler() {
            @Override
            public Object computePlacementState(
                Object block, int defId, ProxyBlockFactory.BlockStateSpec spec,
                Object baseState, Object ctx, int versionTag
            ) {
                if (versionTag == HostAbi.MC_1_21_1 && ctx != null) {
                    recordPlacementFaceFromContext(ctx);
                }
                return null;
            }
        };
    private final ProxyItemFactory.UseOnTargetListener useOnTargetListener21 =
        new ProxyItemFactory.UseOnTargetListener() {
            @Override
            public int onUseOn(
                int defId, long idHash, ProxyItemFactory.UseOnTarget target, Object useOnContext, int versionTag
            ) {
                if (versionTag != HostAbi.MC_1_21_1 || target == null) {
                    return 0;
                }
                long actorId = 0L;
                if (target.player != null) {
                    Handles hnd = ensureHandles(target.player);
                    if (hnd != null) {
                        actorId = readEntityId(hnd, target.player);
                    }
                }
                long itemHash = idHash;
                int count = 0;
                int metaId = ComponentInternBridge.META_ID_EMPTY;
                Object stack = target.itemStack;
                if (stack != null) {
                    Handles hnd = ensureHandles(stack);
                    if (hnd != null) {
                        try {
                            boolean empty = hnd.mStackEmpty != null && (boolean) hnd.mStackEmpty.invoke(stack);
                            if (!empty) {
                                count = hnd.mStackGetCount != null
                                    ? Math.max(0, (int) hnd.mStackGetCount.invoke(stack))
                                    : 1;
                            }
                        } catch (Throwable t) {
                            handleInvokeError("useOnTarget21.stack", t);
                        }
                    }
                    if (itemHash == 0L) {
                        itemHash = jeiItemResolver21.itemHash(stack);
                    }
                    metaId = jeiItemResolver21.metaId(stack);
                }
                if (target.hasHitPos) {
                    runtime.writeUseOnTarget(
                        actorId, itemHash, target.pos64(), target.face, target.interactFlags(), count, metaId
                    );
                } else {
                    runtime.writeUntargetedItemAction(actorId, itemHash, target.interactFlags(), count, metaId);
                }
                return 0;
            }
        };
    private volatile ProxyBlockFactory.ProxyChildClassLoader proxyClassLoader;
    private volatile Class<?> proxyBlockClass;
    private volatile Class<?> proxyBlockWaterloggedClass;
    private volatile Class<?> proxyItemClass;
    private volatile Class<?> proxyBlockItemClass;
    private volatile Class<?> proxyArmorItemClass;

    private volatile boolean soundIndexBuilt;
    private final ConcurrentHashMap<Long, Object> soundEventsByHash = new ConcurrentHashMap<Long, Object>();
    private final ConcurrentHashMap<Long, Object> activeSoundVoices = new ConcurrentHashMap<Long, Object>();
    private final SoundCommandQueue.SoundPlayer soundPlayer = new AdapterSoundPlayer();

    private final Object worldActionsLock = new Object();
    private volatile HostWorldActions worldActions;
    private volatile HostWorldActions.ReflectiveItemStackResolver worldActionsResolver;
    private volatile boolean hasPendingDrops;
    private int lastHideGui = -1;
    private int lastMcPauseScreen = -1;
    private int lastMcContainerScreen = -1;
    private int lastMcCreativeScreen = -1;
    private int lastMcCreativeSearch = -1;
    private int lastMcTitleScreen = -1;
    private TitleModsButton titleModsButton;
    private NativeBackend lastScreenFlagsBackend;
    private Handles terrainRtHandles;
    private Object cachedRtSolid;
    private Object cachedRtCutoutMipped;
    private Object cachedRtCutout;
    private Object cachedRtTranslucent;
    private Object cachedRtTripwire;

    private volatile ClassLoader boundPatchBridgeLoader;
    private final Object patchCacheEpochLock = new Object();
    private volatile long lastComponentBridgeEpoch;
    private final ConcurrentHashMap<Integer, Object> hostPatchByMetaId = new ConcurrentHashMap<Integer, Object>();
    private final Map<Object, Integer> metaIdByHostPatch =
        Collections.synchronizedMap(new IdentityHashMap<Object, Integer>());

    /** Creates an adapter bound to {@code runtime}. Call {@link #install()} to wire into {@link MarrowBridge}. */
    public MinecraftAdapter21(HostCoreRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.diag = runtime.diagnostics();
        this.lastComponentBridgeEpoch = runtime.componentBridge().clearEpoch();
        Arrays.fill(this.dirtyDedupKeys, DIRTY_DEDUP_EMPTY);
        ShaderGbufferBridge gb = runtime.shaderGbufferBridge();
        if (gb != null) {
            gb.setFastHostStateRestore(true);
        }
        runtime.setPreGlDispatchHook(new Runnable() {
            @Override
            public void run() {
                syncHostGlShadowPreDispatch();
            }
        });
    }

    public HostCoreRuntime runtime() { return runtime; }
    public boolean isInstalled() { return installed; }
    public Object minecraft() { return minecraftInstance; }
    public Object server() { return serverInstance; }
    public long windowHandle() { return windowHandle; }
    public boolean isMarrowScreenOpen() { return marrowScreenOpen; }
    public int marrowScreenId() { return marrowScreenId; }
    public boolean isQuitRequested() { return quitRequested; }
    public long netC2sCount() { return netC2sCount; }
    public Object lastNetPacket() { return lastNetPacket; }
    public long dirtySectionEvents() { return dirtySectionEvents; }
    public long blocksSetCount() { return blocksSetCount; }
    public long dirtySectionCommands() { return dirtySectionCommands; }
    public long chunkSectionsIngested() { return chunkSectionsIngested; }
    public long chunkUnloadsEmitted() { return chunkUnloadsEmitted; }
    public long lastStorageTransferMoved() { return lastStorageTransferMoved; }
    public long soundsDispatched() { return soundsDispatched; }
    public int activeVoiceCount() { return activeSoundVoices.size(); }
    public int registeredBlockCount() { return registeredBlockCount; }
    public int registeredItemCount() { return registeredItemCount; }

    public long playerInvRegionAddress() {
        OffHeapRegion r = localPlayerInvRegion;
        return r != null ? r.address() : 0L;
    }

    /**
     * Pre-window static hook helper invoked strictly before {@code GLFW.glfwCreateWindow}.
     * Sets {@code GLFW_VISIBLE = GLFW_FALSE} when the active runtime runs headless.
     */
    public static void onBeforeCreateWindow() {
        MinecraftAdapter21 a = active;
        if (a != null && a.runtime.isHeadless()) {
            a.applyHeadlessWindowHint();
        }
    }

    public void setMinecraft(Object mc) { this.minecraftInstance = mc; }
    public void setServer(Object server) {
        Object prev = this.serverInstance;
        if (server != null && prev != null && prev != server) {
            clearPendingDrops();
        }
        this.serverInstance = server;
    }
    public void setStateMetaMapper(StateMetaMapper mapper) { this.stateMetaMapper = mapper; }
    public void setBlockStateResolver(BlockStateResolver resolver) { this.blockStateResolver = resolver; }
    public void setComponentMetaCodec(ComponentMetaCodec codec) { this.componentMetaCodec = codec; }

    /** Clears cached {@link MethodHandle} bindings so the next hook re-binds against the current {@link SymbolTable}. */
    public void invalidateBindings() {
        this.handles = null;
        this.cachedBlocksAtlasLoc = null;
        this.itemIndexBuilt = false;
        this.soundIndexBuilt = false;
        this.boundPatchBridgeLoader = null;
        this.itemsByHash.clear();
        this.itemHashCache.clear();
        this.itemNameByObj.clear();
        this.soundEventsByHash.clear();
        synchronized (portBusLock) {
            this.portBusBridge = null;
            this.portBusBridgeLoader = null;
        }
        clearVanillaPortWatches();
        synchronized (worldActionsLock) {
            HostWorldActions hwa = this.worldActions;
            if (hwa != null) {
                hwa.onWorldUnload();
            }
            this.worldActions = null;
            this.worldActionsResolver = null;
            this.hasPendingDrops = false;
        }
        synchronized (this) {
            this.renderLayersApplied = false;
            this.appliedRenderLayerDefs.clear();
        }
        this.jeiMenuRevisions.clear();
        resetKeybindRegistrationState();
        resetBlockColorRegistrationState();
        resetNetPayloadBridge();
        this.shaderEnvSyncedThisFrame = false;
        synchronized (chunkEntityLock) {
            this.sectionCompilerHandles = null;
            this.chunkEntityVaoGetterSymbols = null;
            this.chunkEntityVaoGetterLoader = null;
            if (!this.chunkEntityGlTestOverride) {
                this.chunkEntityGlProbed = false;
                this.chunkEntityGlLoader = null;
            }
        }
        this.lastHideGui = -1;
        this.lastMcPauseScreen = -1;
        this.lastMcContainerScreen = -1;
        this.lastMcCreativeScreen = -1;
        this.lastMcCreativeSearch = -1;
        this.lastMcTitleScreen = -1;
        this.lastScreenFlagsBackend = null;
        clearCachedTerrainRenderTypes();
    }

    /** Returns the lazily created {@link HostWorldActions} instance, or {@code null} without mappings. */
    public HostWorldActions worldActions() {
        return ensureWorldActions(activeServerOrMc());
    }

    private HostWorldActions ensureWorldActions(Object hint) {
        HostWorldActions existing = this.worldActions;
        if (existing != null) {
            return existing;
        }
        SymbolTable sym = runtime.symbolTable();
        if (sym == null) {
            return null;
        }
        ClassLoader cl = hint != null ? hint.getClass().getClassLoader() : resolveGameClassLoader();
        if (cl != null && !runtime.hasModernComponentPatchBridge()) {
            Handles hnd = ensureHandlesForLoader(cl);
            if (hnd != null) {
                bindModernPatchBridgeOnce(hnd);
            }
        }
        synchronized (worldActionsLock) {
            existing = this.worldActions;
            if (existing != null) {
                return existing;
            }
            HostWorldActions.ReflectiveItemStackResolver resolver =
                new HostWorldActions.ReflectiveItemStackResolver(
                    HostAbi.MC_1_21_1, sym, cl, runtime.componentBridge(),
                    runtime.modernComponentSerializer(), null, diag);
            for (Map.Entry<String, Object> e : registeredItemsById.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    resolver.registerItem(e.getKey(), e.getValue());
                }
            }
            for (Map.Entry<Long, Object> e : itemsByHash.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    resolver.registerItemByHash(e.getKey().longValue(), e.getValue());
                }
            }
            synchronized (patchCacheEpochLock) {
                long copyEpoch = syncComponentPatchCacheEpochLocked(runtime.componentBridge());
                for (Map.Entry<Integer, Object> e : hostPatchByMetaId.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        resolver.registerHostPatch(e.getKey().intValue(), e.getValue(), copyEpoch);
                    }
                }
                this.worldActionsResolver = resolver;
            }
            HostWorldActions created = new HostWorldActions(HostAbi.MC_1_21_1, sym, cl, resolver, diag);
            this.worldActions = created;
            return created;
        }
    }

    /** Resolves the 1.21.1 bytecode hook plan from {@link HostCoreRuntime#symbolTable()}. */
    public Mc21PatchPlan buildPatchPlan(boolean headless) {
        return Mc21PatchPlan.resolve(runtime.symbolTable(), headless, runtime.isDedicatedServer(), diag);
    }

    /** Wires this adapter into {@link MarrowBridge} and {@link HostCoreRuntime}'s command listeners. */
    public synchronized void install() {
        runtime.installIntoBridge();
        MarrowBridge.errorSink = this;
        MarrowBridge.dispatcher = this;
        MarrowBridge.setExtraDispatcher(this);
        MarrowBridge.hooks17 = fogHooks;
        runtime.setServerCommandListener(this);
        runtime.setClientCommandListener(this);
        runtime.setJeiPayloadHandler(jeiPayloadHandler21);
        runtime.setJeiTransferGate(jeiTransferGate21);
        runtime.installDefaultJeiRecipeResolver(defaultJeiRecipeResolver21);
        runtime.installDefaultNetS2cSender(defaultNetS2cSender21);
        runtime.setShaderDisableListener(shadowDisableCallback);
        runtime.setShadowPass121Hook(shadowPass121Hook);
        MarrowBridge.setChunkEntityHook21(chunkEntityHook21);
        runtime.setBlockEntityLutListener(blockEntityLutListener21);
        runtime.setSoundPlayer(soundPlayer);
        runtime.syncProxyFactories();
        installProxyBlockCallbacks();
        ensureChunkIngestRing();
        ensurePlayerInvRegion();
        quitRequested = false;
        active = this;
        installed = true;
    }

    /** Detaches this adapter from {@link MarrowBridge} and {@link HostCoreRuntime}. */
    public synchronized void uninstall() {
        installed = false;
        runtime.setPreGlDispatchHook(null);
        releaseHostGlShadow();
        quitRequested = false;
        lastFrameNs = 0L;
        resetSlowFrameJava();
        virtualInputActive = false;
        prevBotAtk = false;
        prevBotUse = false;
        prevSynthKeyE = false;
        prevSynthKeyEsc = false;
        prevSynthKeyF1 = false;
        dispatchingSyntheticKey = false;
        Arrays.fill(prevKeys, 0L);
        marrowScreenOpen = false;
        marrowScreenId = 0;
        pendingMarrowScreenWorldClose = false;
        lastObservedClientLevel = null;
        vesselMmdl2BiomeLevel = null;
        cachedGraphicsModeOptionsClass = null;
        cachedGraphicsModeField = null;
        cachedBiomeRegistryLevel = null;
        cachedBiomeRegistry = null;
        reloadOverlayActive = false;
        creativeTabsSyncedConn = null;
        cachedEyeBlockPos = null;
        cachedEyeBlockPosLoader = null;
        hasLastCamPos = false;
        standingChunkIngestedThisWorld = false;
        lastSelectWorldScreenRef = null;
        lastPrewarmScreenRef = null;
        lastWasReceivingScreen = false;
        receivingScreenTicks = 0;
        firstWorldFrameMarkedThisWorld = false;
        resetDirtySectionDedup();
        clearPendingIngestRetry();
        clearPendingLightRetry();
        chunkIngestRingInitAttempted = false;
        if (active == this) {
            active = null;
        }
        if (MarrowBridge.dispatcher == this) {
            MarrowBridge.dispatcher = null;
            MarrowBridge.setExtraDispatcher(null);
        }
        if (MarrowBridge.hooks17 == fogHooks) {
            MarrowBridge.hooks17 = null;
        }
        if (MarrowBridge.errorSink == this) {
            MarrowBridge.errorSink = null;
        }
        runtime.setServerCommandListener(null);
        runtime.setClientCommandListener(null);
        if (runtime.jeiPayloadHandler() == jeiPayloadHandler21) {
            runtime.setJeiPayloadHandler(null);
        }
        if (runtime.jeiTransferGate() == jeiTransferGate21) {
            runtime.setJeiTransferGate(null);
        }
        runtime.clearDefaultJeiRecipeResolver(defaultJeiRecipeResolver21);
        runtime.clearDefaultNetS2cSender(defaultNetS2cSender21);
        jeiMenuRevisions.clear();
        jeiDefaultHandles = null;
        resetNetPayloadBridge();
        resetKeybindRegistrationState();
        resetBlockColorRegistrationState();
        this.lastMcPauseScreen = -1;
        resetMcScreenTypeFlagsOnTeardown();
        clearCachedTerrainRenderTypes();
        this.mcntKeybindsFromClot = false;
        runtime.setShaderDisableListener(null);
        runtime.setShadowPass121Hook(null);
        runtime.setBlockEntityLutListener(null);
        MarrowBridge.clearChunkEntityHook21If(chunkEntityHook21);
        requestReleaseChunkEntitySidecars(true);
        requestDestroyShadowResources(true);
        renderThread = null;
        runtime.setSoundPlayer(null);
        clearUseOnTargetListener21();
        clearPlacementHandler21();
        clearPendingPlacementFaces();
        clearVanillaPortWatches();
        this.cancelledVanillaMouseMask = 0;
        this.hudDispatchedFrame = -1L;
        synchronized (blockStatesPublishLock) {
            this.publishedBlockStatesRegistry = null;
            this.publishedBlockStatesSize = -1;
        }
        if (proxyCallbacksInstalled) {
            proxyCallbacksInstalled = false;
            ProxyBlockFactory.setPosResolver(null);
            ProxyBlockFactory.setStackCodec(null);
        }
        runtime.setBlockDefIdResolver(null);
        if (runtime.heldStackMetaResolver() == heldStackMetaResolver21) {
            runtime.setHeldStackMetaResolver(null);
        }
        runtime.portStore().setChangeListener(null);
        activeSoundVoices.clear();
        detachVesselSuiteReaders();
        runtime.uninstallFromBridge();
    }

    /** Encodes a canonical Minecraft dimension identifier into the Marrow 32-bit wire {@code dim} ID. */
    public static int encodeDimId(String dim) {
        if (dim == null || "minecraft:overworld".equals(dim)) {
            return 0;
        }
        if ("minecraft:the_nether".equals(dim)) {
            return -1;
        }
        if ("minecraft:the_end".equals(dim)) {
            return 1;
        }
        return (int) Xxh64.hash(dim);
    }

    /** Maps a 1.21.1 {@code FogType} enum instance to the {@link RenderFrameSync} eye submersion code. */
    public static int mapFogType(Object fogType) {
        if (fogType == null) {
            return RenderFrameSync.EYE_IN_AIR;
        }
        String name = (fogType instanceof Enum<?>) ? ((Enum<?>) fogType).name() : fogType.toString();
        if ("WATER".equals(name)) {
            return RenderFrameSync.EYE_IN_WATER;
        }
        if ("LAVA".equals(name)) {
            return RenderFrameSync.EYE_IN_LAVA;
        }
        if ("POWDER_SNOW".equals(name)) {
            return RenderFrameSync.EYE_IN_POWDER_SNOW;
        }
        return RenderFrameSync.EYE_IN_AIR;
    }

    // -------------------------------------------------------------------------
    // MarrowBridge.ErrorSink & lifecycle hooks
    // -------------------------------------------------------------------------

    @Override
    public void onHookError(String hook, Throwable error) {
        diag.error("MC21_BRIDGE_" + (hook == null ? "UNKNOWN" : hook), String.valueOf(error));
    }

    @Override
    public void onModelReloadBegin() {
        runtime.beginResourceReload();
    }

    /** Resource-reload tail hook exporting baked 1.21.1 block-state models for Vessel when ready. */
    public static void onModelApplyTail(Object modelManager, Object reloadState) {
        MinecraftAdapter21 a = active;
        if (a != null) {
            a.handleModelApplyTail(modelManager);
        }
    }

    private void handleModelApplyTail(Object modelManager) {
        creativeTabsSyncedConn = null;
        runtime.endResourceReload();
        ClassLoader cl = modelManager != null
            ? modelManager.getClass().getClassLoader()
            : resolveGameClassLoader();
        exportVesselMmdl2IfReady(cl, modelManager);
    }

    @Override
    public int onHook(long hookBit) {
        if (hookBit == HostAbi.HOOK_ITEM_ACTION) {
            OffHeapRegion frame = runtime.hostFrame();
            boolean hasFrame = frame != null && frame.address() != 0L;
            long prevHeld = hasFrame ? frame.getLong(HostAbi.HF_HELD_ITEM_HASH) : 0L;
            boolean restoreHeld = hasFrame && syncHeldItemForItemAction(frame);
            try {
                return runtime.dispatchIfActive(hookBit);
            } finally {
                if (restoreHeld) {
                    frame.putLong(HostAbi.HF_HELD_ITEM_HASH, prevHeld);
                }
            }
        }
        return runtime.dispatchIfActive(hookBit);
    }

    @Override
    public void onInit(Object mc, int versionTag) {
        this.lastHideGui = -1;
        this.lastMcPauseScreen = -1;
        if (mc != null) {
            this.minecraftInstance = mc;
            runtime.setClientInstance(mc);
            ensureHandles(mc);
        }
        runtime.setSoundPlayer(soundPlayer);
        ensureChunkIngestRing();
        ensurePlayerInvRegion();
        if (runtime.backend().isBound() && !runtime.isInitialized() && !runtime.isShutdown()) {
            long procLoader = lookupGlfwProcLoader(mc != null ? mc.getClass().getClassLoader() : resolveGameClassLoader());
            if (runtime.init(procLoader)) {
                if (splashDone) {
                    OffHeapRegion hf = runtime.hostFrame();
                    hf.putInt(HostAbi.HF_HOST_FLAGS, hf.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_SPLASH_DONE);
                }
                if (mc != null && procLoader == 0L) {
                    runtime.setClientInstance(mc);
                }
            }
        }
        if (!runtime.isDedicatedServer()) {
            resetMcScreenTypeFlagsOnInit();
        }
        ClassLoader initCl = mc != null ? mc.getClass().getClassLoader() : resolveGameClassLoader();
        if (!runtime.isDedicatedServer()) {
            Handles initHnd = handles != null ? handles : ensureHandlesForLoader(initCl);
            attachVesselSuiteReaders(initCl, initHnd);
        }
        applyClientRenderLayersIfNeeded(initCl);
        if (!runtime.isDedicatedServer()) {
            registerEntityClientRenderersIfNeeded(initCl);
            refreshKeybindsFromMcntIfNeeded();
            maybeRegisterKeybinds(handles != null ? handles : ensureHandlesForLoader(initCl), mc, initCl);
            maybeRegisterBlockColors(mc, initCl);
            publishBlockStateRegistryIfNeeded(initCl);
        }
        publishVanillaRegistryCatalogIfNeeded(initCl);
    }

    /**
     * Initializes the native runtime on dedicated servers (or headless server runs) that skip
     * client initialization. Idempotent and safe to call on every server lifecycle entrypoint.
     */
    private synchronized void ensureServerRuntimeInit() {
        ensureChunkIngestRing();
        ensurePlayerInvRegion();
        if (runtime.backend().isBound() && !runtime.isInitialized() && !runtime.isShutdown()) {
            runtime.init(0L);
        }
    }

    private long lookupGlfwProcLoader(ClassLoader cl) {
        ClassLoader[] loaders = new ClassLoader[] {
            cl,
            Thread.currentThread().getContextClassLoader(),
            MinecraftAdapter21.class.getClassLoader(),
            ClassLoader.getSystemClassLoader()
        };
        for (int i = 0; i < loaders.length; i++) {
            ClassLoader cand = loaders[i];
            if (cand == null) {
                continue;
            }
            try {
                Class<?> fnCls = Class.forName("org.lwjgl.glfw.GLFW$Functions", false, cand);
                Field f = fnCls.getField("GetProcAddress");
                if (f.getType() == long.class && Modifier.isStatic(f.getModifiers())) {
                    return f.getLong(null);
                }
            } catch (ClassNotFoundException e) {
                if (i == loaders.length - 1) {
                    logOnceInfo("MC21_GLFW_LOADER_ABSENT", "GLFW$Functions.GetProcAddress unavailable");
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logOnceInfo("MC21_GLFW_LOADER_ABSENT", "GLFW$Functions.GetProcAddress unavailable: " + t.getMessage());
                return 0L;
            }
        }
        return 0L;
    }

    private void resetSlowFrameJava() {
        lastFrameBeginWallNs = 0L;
        lastFrameEndNs = 0L;
        lastHudEndNs = 0L;
        slowFrameTickNs = 0L;
        slowFrameIngestNs = 0L;
        slowFrameLightNs = 0L;
        slowFrameHudNs = 0L;
        slowFrameSwapNs = 0L;
        slowFrameDirtyNs = 0L;
        slowFrameMmdl2Ns = 0L;
        slowFrameTickNestedNs = 0L;
        inOnTick = false;
        slowFrameLastLogNs = 0L;
        slowFrameLogCount = 0;
        MarrowBridge.renderLevelBeginNs = 0L;
        MarrowBridge.renderLevelAccumNs = 0L;
    }

    /** Formats and emits one rate-limited Java slow-frame line when the prior frame exceeded 100 ms. */
    String finishSlowFrameJava(long nowNs, long frameIdx) {
        long prevBegin = this.lastFrameBeginWallNs;
        long prevEnd = this.lastFrameEndNs;
        long tickNs = this.slowFrameTickNs;
        long ingestNs = this.slowFrameIngestNs;
        long lightNs = this.slowFrameLightNs;
        long worldNs = MarrowBridge.renderLevelAccumNs;
        long hudNs = this.slowFrameHudNs;
        long frameSwapNs = this.slowFrameSwapNs;
        long dirtyNs = this.slowFrameDirtyNs;
        long mmdl2Ns = this.slowFrameMmdl2Ns;
        long tickNestedNs = this.slowFrameTickNestedNs;
        this.lastFrameBeginWallNs = nowNs;
        this.lastFrameEndNs = 0L;
        this.lastHudEndNs = 0L;
        this.slowFrameTickNs = 0L;
        this.slowFrameIngestNs = 0L;
        this.slowFrameLightNs = 0L;
        this.slowFrameHudNs = 0L;
        this.slowFrameSwapNs = 0L;
        this.slowFrameDirtyNs = 0L;
        this.slowFrameMmdl2Ns = 0L;
        this.slowFrameTickNestedNs = 0L;
        MarrowBridge.renderLevelBeginNs = 0L;
        MarrowBridge.renderLevelAccumNs = 0L;
        if (prevBegin == 0L || nowNs <= prevBegin) {
            return null;
        }
        long totalNs = nowNs - prevBegin;
        if (totalNs <= SLOW_FRAME_JAVA_THRESHOLD_NS) {
            return null;
        }
        if (this.slowFrameLogCount >= SLOW_FRAME_JAVA_MAX_LOGS) {
            return null;
        }
        if (!runtime.isInitialized()) {
            return null;
        }
        long lastLog = this.slowFrameLastLogNs;
        if (lastLog != 0L && nowNs >= lastLog && (nowNs - lastLog) < SLOW_FRAME_JAVA_COOLDOWN_NS) {
            return null;
        }
        long swapNs = frameSwapNs + ((prevEnd > 0L && nowNs > prevEnd) ? (nowNs - prevEnd) : 0L);
        long accountedNs = tickNs + ingestNs + lightNs + worldNs + hudNs + swapNs + dirtyNs + mmdl2Ns - tickNestedNs;
        if (accountedNs < 0L) {
            accountedNs = 0L;
        }
        long otherNs = totalNs > accountedNs ? (totalNs - accountedNs) : 0L;
        this.slowFrameLogCount++;
        this.slowFrameLastLogNs = nowNs;
        return "[Marrow] slow_frame_java frame=" + frameIdx
            + " total_ms=" + (totalNs / 1_000_000L)
            + " tick_ms=" + (tickNs / 1_000_000L)
            + " ingest_ms=" + (ingestNs / 1_000_000L)
            + " light_ms=" + (lightNs / 1_000_000L)
            + " world_ms=" + (worldNs / 1_000_000L)
            + " hud_ms=" + (hudNs / 1_000_000L)
            + " swap_ms=" + (swapNs / 1_000_000L)
            + " dirty_ms=" + (dirtyNs / 1_000_000L)
            + " mmdl2_ms=" + (mmdl2Ns / 1_000_000L)
            + " other_ms=" + (otherNs / 1_000_000L);
    }

    @Override
    public void onTick(Object mc, int versionTag) {
        boolean onRender = Thread.currentThread() == this.renderThread;
        boolean prevInTick = this.inOnTick;
        if (onRender) {
            this.inOnTick = true;
        }
        long tickStartNs = System.nanoTime();
        try {
        resetDirtySectionDedup();
        if (mc != null) {
            this.minecraftInstance = mc;
        }
        flushPendingMarrowScreenWorldClose();
        flushPendingIngestRetry(PENDING_INGEST_MAX_PER_DRAIN);
        flushPendingLightRetry(mc, PENDING_LIGHT_RETRY_BUDGET);
        if (mc != null) {
            Handles hnd = ensureHandles(mc);
            if (hnd != null) {
                Object tickScreen = handleWorldLoadScreen(hnd, mc, readScreen(hnd, mc), true);
                pollResourceReloadAndSplash(hnd, mc, tickScreen);
                maybeRefreshVesselMmdl2ForFancyLeaves(hnd, mc);
                syncMcPauseScreen(hnd, tickScreen);
                maybeRegisterKeybinds(hnd, mc, mc.getClass().getClassLoader());
                maybeRegisterBlockColors(mc, mc.getClass().getClassLoader());
                maybePopulateCreativeTabsOnTick(hnd, mc);
            }
        }
        boolean wasMarrowScreenOpen = this.marrowScreenOpen;
        int pending = consumeFrameOut();
        int out = pending | runtime.onClientTick(mc, versionTag) | consumeFrameOut();
        applyClientControlOutputs(mc, out, wasMarrowScreenOpen);
        if ((out & HostAbi.OUT_MOVEMENT_OVERRIDE) == 0) {
            if (virtualInputActive) {
                releaseVirtualInput();
            }
            prevSynthKeyE = false;
            prevSynthKeyEsc = false;
            prevSynthKeyF1 = false;
        }
        ensureCursorReleasedWhileScreenOpen();
        } finally {
            if (onRender) {
                this.inOnTick = prevInTick;
                long tickElapsed = System.nanoTime() - tickStartNs;
                if (tickElapsed > 0L) {
                    this.slowFrameTickNs += tickElapsed;
                }
            }
        }
    }

    @Override
    public void onShutdown(Object mc) {
        quitRequested = true;
        lastFrameNs = 0L;
        resetSlowFrameJava();
        virtualInputActive = false;
        prevBotAtk = false;
        prevBotUse = false;
        prevSynthKeyE = false;
        prevSynthKeyEsc = false;
        prevSynthKeyF1 = false;
        dispatchingSyntheticKey = false;
        marrowScreenOpen = false;
        marrowScreenId = 0;
        pendingMarrowScreenWorldClose = false;
        lastObservedClientLevel = null;
        vesselMmdl2BiomeLevel = null;
        cachedGraphicsModeOptionsClass = null;
        cachedGraphicsModeField = null;
        cachedBiomeRegistryLevel = null;
        cachedBiomeRegistry = null;
        reloadOverlayActive = false;
        creativeTabsSyncedConn = null;
        cachedEyeBlockPos = null;
        resetKeybindRegistrationState();
        resetBlockColorRegistrationState();
        cachedEyeBlockPosLoader = null;
        resetDirtySectionDedup();
        clearPendingIngestRetry();
        clearPendingLightRetry();
        activeSoundVoices.clear();
        runtime.setSoundPlayer(null);
        playersById.clear();
        runtime.playerInvSync().clearAll();
        this.shaderEnvSyncedThisFrame = false;
        clearComponentCaches();
        requestReleaseChunkEntitySidecars(true);
        requestDestroyShadowResources(true);
        clearPendingDrops();
        this.lastHideGui = -1;
        this.lastMcPauseScreen = -1;
        resetMcScreenTypeFlagsOnTeardown();
        clearCachedTerrainRenderTypes();
        renderThread = null;
        clearUseOnTargetListener21();
        clearPlacementHandler21();
        clearPendingPlacementFaces();
        clearVanillaPortWatches();
        this.cancelledVanillaMouseMask = 0;
        this.hudDispatchedFrame = -1L;
        synchronized (blockStatesPublishLock) {
            this.publishedBlockStatesRegistry = null;
            this.publishedBlockStatesSize = -1;
        }
        lastPrewarmScreenRef = null;
        WorldLoadAccel.shutdownWorldStemPrewarmer();
        detachVesselSuiteReaders();
        runtime.shutdown();
    }

    @Override
    public void onResize(Object target, int w, int h) {
        if (w > 0 && h > 0) {
            Handles hnd = handles;
            Object mc = minecraftInstance;
            if (hnd != null && mc != null) {
                syncViewport(hnd, mc);
                runtime.flushInputToHostFrame();
            } else {
                int fallbackScale = resolveFallbackGuiScale(hnd, mc);
                runtime.inputNormalizer().updateGlfwViewport(w, h, w, h, fallbackScale);
            }
        }
        ShaderGbufferBridge gb = runtime.shaderGbufferBridge();
        if (gb != null) {
            gb.invalidateCachedGlLimits();
        }
        ShaderShadowPassDriver sd = this.shadowDriver;
        if (sd != null) {
            sd.invalidateCachedGlLimits();
        }
        runtime.onResize(target, w, h);
    }

    @Override
    public void onFrameBegin(Object mc) {
        this.renderThread = Thread.currentThread();
        String slowJavaLine = finishSlowFrameJava(System.nanoTime(), runtime.frameCount());
        if (slowJavaLine != null) {
            System.out.println(slowJavaLine);
        }
        shadowPassRanThisFrame = false;
        shaderEnvSyncedThisFrame = false;
        if (shadowDestroyPending) {
            requestDestroyShadowResources(false);
        }
        flushPendingChunkEntityMaintenance(mc, true);
        resetDirtySectionDedup();
        if (mc != null) {
            this.minecraftInstance = mc;
        }
        flushPendingMarrowScreenWorldClose();
        flushPendingIngestRetry(PENDING_INGEST_MAX_PER_DRAIN);
        Handles hnd = ensureHandles(mc);
        float pt = readPartialTick(hnd, mc, runtime.renderFrameSync().getPartialTick());
        long now = System.nanoTime();
        float dt = 0.0f;
        if (lastFrameNs != 0L) {
            float raw = (float) ((now - lastFrameNs) * 1.0e-9d);
            dt = Math.max(MIN_DT_SEC, Math.min(MAX_DT_SEC, Float.isFinite(raw) ? raw : MIN_DT_SEC));
        }
        lastFrameNs = now;
        runtime.hostFrame().putFloat(HostAbi.HF_DT_SEC, dt);
        if (hnd != null && mc != null) {
            syncFrameTargetsAndInput(hnd, mc);
            syncWorldAndCamera(hnd, mc, null, pt, true);
        }
        Object activeMc = mc != null ? mc : minecraftInstance;
        Object vanillaScreen = (hnd != null && activeMc != null)
            ? handleWorldLoadScreen(hnd, activeMc, readScreen(hnd, activeMc), false)
            : null;
        maybeMarkFirstWorldFrame(hnd, activeMc);
        runtime.hostFrame().putInt(
            HostAbi.HF_MC_SCREEN_OPEN,
            (vanillaScreen != null || isMarrowScreenOpen()) ? 1 : 0);
        syncMcPauseScreen(hnd, vanillaScreen);
        boolean wasMarrowScreenOpen = this.marrowScreenOpen;
        int out = runtime.onFrameBegin(mc);
        OffHeapRegion frame = runtime.hostFrame();
        forwardVesselBeginFrame(frame);
        runtime.onShaderFrameBegin(frame != null ? frame.address() : 0L);
        try {
            applyClientControlOutputs(mc, out, wasMarrowScreenOpen);
        } catch (Throwable t) {
            runtime.onShaderFrameEnd();
            throw t;
        }
    }

    @Override
    public void onWorldRenderInstanced(Object target, Object mv, Object proj, int tag) {
        Handles hnd = ensureHandles(target != null ? target : minecraftInstance);
        if (hnd != null) {
            syncWorldAndCamera(hnd, minecraftInstance, target, runtime.renderFrameSync().getPartialTick(), false);
        }
        syncWorldMatrices(mv, proj);
        runtime.flushRenderToHostFrame();
        runtime.syncShaderUniforms();
        runtime.dispatchIfActive(HostAbi.HOOK_WORLD_RENDER_INSTANCED);
    }

    @Override
    public void onWorldPost(Object target, Object mv, Object proj, int tag) {
        Handles hnd = ensureHandles(target != null ? target : minecraftInstance);
        if (hnd != null) {
            boolean needShaderEnv = !shaderEnvSyncedThisFrame && runtime.isShaderPackActive();
            syncWorldAndCamera(hnd, minecraftInstance, target, runtime.renderFrameSync().getPartialTick(), needShaderEnv);
        }
        syncWorldMatrices(mv, proj);
        int out = runtime.onWorldPost(target, mv, proj, tag);
        applyCameraOverrideIfActive(hnd, minecraftInstance, out);
    }

    @Override
    public void onHud(Object target, float partialTick, int tag) {
        boolean onRender = Thread.currentThread() == this.renderThread;
        long hudStartNs = onRender ? System.nanoTime() : 0L;
        try {
            Object mc = minecraftInstance;
            Handles hnd = ensureHandles(target != null ? target : mc);
            if (hnd != null && mc != null) {
                Object screen = readScreen(hnd, mc);
                runtime.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, (screen != null || isMarrowScreenOpen()) ? 1 : 0);
                syncMcPauseScreen(hnd, screen);
            }
            float pt = partialTick != 0.0f ? partialTick : readPartialTick(hnd, mc, runtime.renderFrameSync().getPartialTick());
            this.hudDispatchedFrame = runtime.frameCount();
            boolean wasMarrowScreenOpen = this.marrowScreenOpen;
            int out = runtime.onHud2d(target, pt, tag);
            applyClientControlOutputs(mc, out, wasMarrowScreenOpen);
        } finally {
            if (onRender) {
                long endNs = System.nanoTime();
                long hudElapsed = endNs - hudStartNs;
                if (hudElapsed > 0L) {
                    this.slowFrameHudNs += hudElapsed;
                }
                this.lastHudEndNs = endNs;
            }
        }
    }

    /** Callback for {@code Gui.render(GuiGraphics, DeltaTracker)} keeping partial tick synchronized. */
    public void onGuiRender(Object gui, Object guiGraphics, Object deltaTracker, int tag) {
        long hudStartNs = System.nanoTime();
        try {
            Handles hnd = ensureHandles(gui != null ? gui : minecraftInstance);
            if (hnd != null && deltaTracker != null && hnd.mDeltaPartial != null) {
                try {
                    float pt = (float) hnd.mDeltaPartial.invoke(deltaTracker, Boolean.FALSE);
                    runtime.renderFrameSync().setPartialTick(pt);
                } catch (Throwable t) {
                    handleInvokeError("DeltaTracker.getGameTimeDeltaPartialTick", t);
                }
            }
            runtime.dispatchIfActive(HostAbi.HOOK_HUD_CACHE);
        } finally {
            long hudElapsed = System.nanoTime() - hudStartNs;
            if (hudElapsed > 0L && Thread.currentThread() == this.renderThread) {
                this.slowFrameHudNs += hudElapsed;
            }
        }
    }

    @Override
    public void onFrameEnd(Object mc) {
        if (Thread.currentThread() == this.renderThread && this.lastHudEndNs > 0L) {
            long swapElapsed = System.nanoTime() - this.lastHudEndNs;
            if (swapElapsed > 0L) {
                this.slowFrameSwapNs += swapElapsed;
            }
            this.lastHudEndNs = 0L;
        }
        boolean wasMarrowScreenOpen = this.marrowScreenOpen;
        int out;
        try {
            out = runtime.onFrameEnd(mc);
        } finally {
            shaderEnvSyncedThisFrame = false;
            runtime.onShaderFrameEnd();
            this.lastFrameEndNs = System.nanoTime();
        }
        applyClientControlOutputs(mc != null ? mc : minecraftInstance, out, wasMarrowScreenOpen);
        this.lastFrameEndNs = System.nanoTime();
    }

    @Override
    public void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int tag) {
        Handles hnd = ensureHandles(screen != null ? screen : minecraftInstance);
        runtime.renderFrameSync().setPartialTick(pt);
        runtime.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, (screen != null || isMarrowScreenOpen()) ? 1 : 0);
        syncMcPauseScreen(hnd, screen);
        if (screen == null) {
            this.cancelledVanillaMouseMask = 0;
            return;
        }
        long curFrame = runtime.frameCount();
        if (curFrame > 0L && this.hudDispatchedFrame == curFrame
                && hnd != null && hnd.clsAbstractContainerScreen != null
                && hnd.clsAbstractContainerScreen.isInstance(screen)) {
            if (gfx != null && hnd.mGfxFlush != null) {
                try {
                    hnd.mGfxFlush.invoke(gfx);
                } catch (Throwable t) {
                    handleInvokeError("GuiGraphics.flush", t);
                }
            }
            boolean wasMarrowScreenOpen = this.marrowScreenOpen;
            int out = runtime.onHud2d(screen, pt, tag);
            applyClientControlOutputs(minecraftInstance, out, wasMarrowScreenOpen);
        }
    }

    /**
     * Terrain-pass {@code HEAD_VETO} callback for {@code LevelRenderer.renderSectionLayer}.
     * Returns {@code true} to skip vanilla section rendering when a mod sets {@code OUT_CANCEL_EVENT}.
     */
    public boolean onTerrainDraw(
        Object levelRenderer,
        Object renderType,
        double camX,
        double camY,
        double camZ,
        Object frustumMat,
        Object projMat,
        int versionTag
    ) {
        ShaderGbufferBridge gb = runtime.shaderGbufferBridge();
        boolean isShadow = inShadowPass || (gb != null && gb.isInShadowPass());
        boolean gbEnabled = gb != null && gb.isEnabled();
        boolean shaderActive = gbEnabled || runtime.isExternalZipShaderActive();
        boolean shadedMdi = shaderActive && gbEnabled && VesselConfigBridge.isShadedMdiEnabled();
        if (isShadow && !shadedMdi) {
            return false;
        }
        long curFrame = runtime.frameCount();
        boolean terrainSyncedThisFrame = !isShadow
            && curFrame > 0L
            && curFrame == this.lastTerrainSyncFrame
            && gbEnabled == this.lastTerrainSyncGb
            && shaderActive == this.lastTerrainSyncShader
            && camX == this.lastTerrainCamX
            && camY == this.lastTerrainCamY
            && camZ == this.lastTerrainCamZ
            && frustumMat == this.lastTerrainMvRef
            && projMat == this.lastTerrainProjRef;
        if (gbEnabled && !isShadow && !terrainSyncedThisFrame) {
            if (Double.isFinite(camX) && Double.isFinite(camY) && Double.isFinite(camZ)) {
                RenderFrameSync rfs = runtime.renderFrameSync();
                if (camX != rfs.getCamX() || camY != rfs.getCamY() || camZ != rfs.getCamZ()) {
                    rfs.setCamera(camX, camY, camZ, rfs.getYaw(), rfs.getPitch());
                }
            }
            syncWorldMatrices(frustumMat, projMat);
            runtime.flushRenderToHostFrame();
            runtime.syncShaderUniforms();
        }
        if (!isShadow) {
            maybeRunShadowPass(levelRenderer, camX, camY, camZ, frustumMat, projMat);
        }
        if (shaderActive && !shadedMdi) {
            return false;
        }
        if (!runtime.isVesselTerrainDrawActive()) {
            return false;
        }
        Handles hnd = handles != null ? handles : ensureHandles(levelRenderer != null ? levelRenderer : renderType);
        int passBit = classifyTerrainRenderType(hnd, renderType);
        if (passBit == 0 || passBit == HostAbi.TERRAIN_PASS_BIT_TRIPWIRE) {
            return false;
        }
        OffHeapRegion frame = runtime.hostFrame();
        if (frame == null) {
            return false;
        }
        if (!isShadow && !terrainSyncedThisFrame) {
            if (!gbEnabled) {
                if (Double.isFinite(camX) && Double.isFinite(camY) && Double.isFinite(camZ)) {
                    RenderFrameSync rfs = runtime.renderFrameSync();
                    if (camX != rfs.getCamX() || camY != rfs.getCamY() || camZ != rfs.getCamZ()) {
                        rfs.setCamera(camX, camY, camZ, rfs.getYaw(), rfs.getPitch());
                    }
                }
                syncWorldMatrices(frustumMat, projMat);
                runtime.flushRenderToHostFrame();
            }
            if (!shaderActive) {
                syncTerrainFogToHostFrame(hnd, frame);
            }
            if (curFrame > 0L) {
                this.lastTerrainSyncFrame = curFrame;
                this.lastTerrainSyncGb = gbEnabled;
                this.lastTerrainSyncShader = shaderActive;
                this.lastTerrainCamX = camX;
                this.lastTerrainCamY = camY;
                this.lastTerrainCamZ = camZ;
                this.lastTerrainMvRef = frustumMat;
                this.lastTerrainProjRef = projMat;
            }
        }
        int wireReq = isShadow ? (passBit | 0x20) : passBit;
        frame.putByte(HostAbi.HF_TERRAIN_REQ_PASS_MASK, (byte) wireReq);
        int out;
        try {
            out = runtime.dispatchIfActive(HostAbi.HOOK_TERRAIN_DRAW);
        } finally {
            frame.putByte(HostAbi.HF_TERRAIN_REQ_PASS_MASK, (byte) 0);
        }
        if (isShadow) {
            return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
        }
        boolean drew = HostCoreRuntime.didTerrainPassDraw(frame, out, passBit);
        if (drew && shadedMdi) {
            runtime.markShadedTerrainPassDispatched(passBit);
        }
        return drew;
    }

    private OffHeapRegion hostGlShadowRegion;
    private boolean hostGlShadowPublished;
    private volatile GlStateShadowReader glShadowReader;
    private volatile ClassLoader glShadowProbedLoader;
    private volatile boolean glShadowProbed;

    private static final int MGLS_MAGIC = 0x4D474C53;
    private static final int MGLS_BYTES = 192;
    private static final int MGLS_VALID_CAPS     = 1 << 0;
    private static final int MGLS_VALID_TEX0_11  = 1 << 1;
    private static final int MGLS_VALID_FBO      = 1 << 2;
    private static final int MGLS_VALID_VIEWPORT = 1 << 3;
    private static final int MGLS_VALID_PROGRAM  = 1 << 4;
    private static final int MGLS_VALID_VAO_BUF  = 1 << 5;
    private static final int MGLS_FAST_CLEAR     = 1 << 6;
    private static final int MGLS_UBO0_5_UNUSED     = 1 << 7;
    private static final int MGLS_VALID_ELEMENT_BUF = 1 << 8;

    private static final class GlStateShadowReader {
        final MethodHandle gBlendEnabled;
        final MethodHandle gBlendSrcRgb;
        final MethodHandle gBlendDstRgb;
        final MethodHandle gBlendSrcA;
        final MethodHandle gBlendDstA;

        final MethodHandle gDepthTest;
        final MethodHandle gDepthMask;
        final MethodHandle gDepthFunc;

        final MethodHandle gCullEnabled;
        final MethodHandle gScissorEnabled;

        final MethodHandle gCmR;
        final MethodHandle gCmG;
        final MethodHandle gCmB;
        final MethodHandle gCmA;

        final MethodHandle gActiveTexture;
        final MethodHandle[] gTexBindings;

        final MethodHandle gVpX;
        final MethodHandle gVpY;
        final MethodHandle gVpW;
        final MethodHandle gVpH;

        private GlStateShadowReader(
            MethodHandle gBlendEnabled,
            MethodHandle gBlendSrcRgb, MethodHandle gBlendDstRgb, MethodHandle gBlendSrcA, MethodHandle gBlendDstA,
            MethodHandle gDepthTest, MethodHandle gDepthMask, MethodHandle gDepthFunc,
            MethodHandle gCullEnabled, MethodHandle gScissorEnabled,
            MethodHandle gCmR, MethodHandle gCmG, MethodHandle gCmB, MethodHandle gCmA,
            MethodHandle gActiveTexture, MethodHandle[] gTexBindings,
            MethodHandle gVpX, MethodHandle gVpY, MethodHandle gVpW, MethodHandle gVpH
        ) {
            this.gBlendEnabled = gBlendEnabled;
            this.gBlendSrcRgb = gBlendSrcRgb;
            this.gBlendDstRgb = gBlendDstRgb;
            this.gBlendSrcA = gBlendSrcA;
            this.gBlendDstA = gBlendDstA;
            this.gDepthTest = gDepthTest;
            this.gDepthMask = gDepthMask;
            this.gDepthFunc = gDepthFunc;
            this.gCullEnabled = gCullEnabled;
            this.gScissorEnabled = gScissorEnabled;
            this.gCmR = gCmR;
            this.gCmG = gCmG;
            this.gCmB = gCmB;
            this.gCmA = gCmA;
            this.gActiveTexture = gActiveTexture;
            this.gTexBindings = gTexBindings;
            this.gVpX = gVpX;
            this.gVpY = gVpY;
            this.gVpW = gVpW;
            this.gVpH = gVpH;
        }

        private static Field[] nonStaticFieldsOfType(Class<?> cls, Class<?> wantType, int wantCount) {
            Field[] decl = cls.getDeclaredFields();
            List<Field> out = new ArrayList<Field>(wantCount);
            for (int i = 0; i < decl.length; i++) {
                Field f = decl[i];
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (wantType == Object.class) {
                    if (!f.getType().isPrimitive()) {
                        f.setAccessible(true);
                        out.add(f);
                    }
                } else if (f.getType() == wantType) {
                    f.setAccessible(true);
                    out.add(f);
                }
            }
            return out.size() == wantCount ? out.toArray(new Field[wantCount]) : null;
        }

        static GlStateShadowReader tryBind(ClassLoader cl) {
            if (cl == null) return null;
            try {
                Class<?> gsm = Class.forName("com.mojang.blaze3d.platform.GlStateManager", false, cl);
                MethodHandles.Lookup lk = MethodHandles.lookup();

                Field fBlend = gsm.getDeclaredField("BLEND");
                fBlend.setAccessible(true);
                Object blendObj = fBlend.get(null);
                if (blendObj == null) return null;
                Field[] blendObjRef = nonStaticFieldsOfType(blendObj.getClass(), Object.class, 1);
                Field[] blendInts = nonStaticFieldsOfType(blendObj.getClass(), int.class, 4);
                if (blendObjRef == null || blendInts == null) return null;
                Object blendMode = blendObjRef[0].get(blendObj);
                if (blendMode == null) return null;
                Field[] boolStField = nonStaticFieldsOfType(blendMode.getClass(), boolean.class, 1);
                if (boolStField == null) return null;
                MethodHandle gBoolEnabled = lk.unreflectGetter(boolStField[0]);

                Field fDepth = gsm.getDeclaredField("DEPTH");
                fDepth.setAccessible(true);
                Object depthObj = fDepth.get(null);
                if (depthObj == null) return null;
                Field[] depthObjRef = nonStaticFieldsOfType(depthObj.getClass(), Object.class, 1);
                Field[] depthBools = nonStaticFieldsOfType(depthObj.getClass(), boolean.class, 1);
                Field[] depthInts = nonStaticFieldsOfType(depthObj.getClass(), int.class, 1);
                if (depthObjRef == null || depthBools == null || depthInts == null) return null;
                Object depthMode = depthObjRef[0].get(depthObj);
                if (depthMode == null || depthMode.getClass() != blendMode.getClass()) return null;

                Field fCull = gsm.getDeclaredField("CULL");
                fCull.setAccessible(true);
                Object cullObj = fCull.get(null);
                if (cullObj == null) return null;
                Field[] cullObjRef = nonStaticFieldsOfType(cullObj.getClass(), Object.class, 1);
                if (cullObjRef == null) return null;
                Object cullMode = cullObjRef[0].get(cullObj);
                if (cullMode == null || cullMode.getClass() != blendMode.getClass()) return null;

                Field fScissor = gsm.getDeclaredField("SCISSOR");
                fScissor.setAccessible(true);
                Object scissorObj = fScissor.get(null);
                if (scissorObj == null) return null;
                Field[] scissorObjRef = nonStaticFieldsOfType(scissorObj.getClass(), Object.class, 1);
                if (scissorObjRef == null) return null;
                Object scissorMode = scissorObjRef[0].get(scissorObj);
                if (scissorMode == null || scissorMode.getClass() != blendMode.getClass()) return null;

                Field fCm = gsm.getDeclaredField("COLOR_MASK");
                fCm.setAccessible(true);
                Object cmObj = fCm.get(null);
                if (cmObj == null) return null;
                Field[] cmBools = nonStaticFieldsOfType(cmObj.getClass(), boolean.class, 4);
                if (cmBools == null) return null;

                Field fAct = gsm.getDeclaredField("activeTexture");
                fAct.setAccessible(true);
                MethodHandle gAct = lk.unreflectGetter(fAct);

                Field fTex = gsm.getDeclaredField("TEXTURES");
                fTex.setAccessible(true);
                Object[] rawTex = (Object[]) fTex.get(null);
                if (rawTex == null || rawTex.length < 12 || rawTex[0] == null) return null;
                Object[] tex12 = new Object[12];
                System.arraycopy(rawTex, 0, tex12, 0, 12);
                Field[] texInts = nonStaticFieldsOfType(tex12[0].getClass(), int.class, 1);
                if (texInts == null) return null;
                MethodHandle gTexBind = lk.unreflectGetter(texInts[0]);

                Object vpObj = null;
                Field[] vpInts = null;
                Class<?>[] inner = gsm.getDeclaredClasses();
                for (int i = 0; i < inner.length; i++) {
                    Class<?> ic = inner[i];
                    if (ic.isEnum()) {
                        Object[] consts = ic.getEnumConstants();
                        if (consts != null && consts.length == 1 && consts[0] != null) {
                            Field[] cand = nonStaticFieldsOfType(ic, int.class, 4);
                            if (cand != null) {
                                vpObj = consts[0];
                                vpInts = cand;
                                break;
                            }
                        }
                    }
                }
                if (vpObj == null || vpInts == null) return null;

                MethodType mtBool = MethodType.methodType(boolean.class);
                MethodType mtInt = MethodType.methodType(int.class);
                MethodHandle[] texGetters = new MethodHandle[12];
                for (int u = 0; u < 12; u++) {
                    texGetters[u] = gTexBind.bindTo(tex12[u]).asType(mtInt);
                }
                return new GlStateShadowReader(
                    gBoolEnabled.bindTo(blendMode).asType(mtBool),
                    lk.unreflectGetter(blendInts[0]).bindTo(blendObj).asType(mtInt),
                    lk.unreflectGetter(blendInts[1]).bindTo(blendObj).asType(mtInt),
                    lk.unreflectGetter(blendInts[2]).bindTo(blendObj).asType(mtInt),
                    lk.unreflectGetter(blendInts[3]).bindTo(blendObj).asType(mtInt),
                    gBoolEnabled.bindTo(depthMode).asType(mtBool),
                    lk.unreflectGetter(depthBools[0]).bindTo(depthObj).asType(mtBool),
                    lk.unreflectGetter(depthInts[0]).bindTo(depthObj).asType(mtInt),
                    gBoolEnabled.bindTo(cullMode).asType(mtBool),
                    gBoolEnabled.bindTo(scissorMode).asType(mtBool),
                    lk.unreflectGetter(cmBools[0]).bindTo(cmObj).asType(mtBool),
                    lk.unreflectGetter(cmBools[1]).bindTo(cmObj).asType(mtBool),
                    lk.unreflectGetter(cmBools[2]).bindTo(cmObj).asType(mtBool),
                    lk.unreflectGetter(cmBools[3]).bindTo(cmObj).asType(mtBool),
                    gAct.asType(mtInt),
                    texGetters,
                    lk.unreflectGetter(vpInts[0]).bindTo(vpObj).asType(mtInt),
                    lk.unreflectGetter(vpInts[1]).bindTo(vpObj).asType(mtInt),
                    lk.unreflectGetter(vpInts[2]).bindTo(vpObj).asType(mtInt),
                    lk.unreflectGetter(vpInts[3]).bindTo(vpObj).asType(mtInt)
                );
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return null;
            }
        }
    }

    private void syncHostGlShadowPreDispatch() {
        Thread rt = this.renderThread;
        if (rt == null || Thread.currentThread() != rt || !runtime.isInitialized()) {
            return;
        }
        OffHeapRegion reg = this.hostGlShadowRegion;
        if (reg == null) {
            if (runtime.isShutdown()) {
                return;
            }
            reg = runtime.backend().allocAligned(MGLS_BYTES, HostAbi.ALIGNMENT);
            if (reg != null && reg.address() != 0L) {
                reg.putInt(0x84L, -1);
                reg.putInt(0x88L, 0);
            }
            this.hostGlShadowRegion = reg;
            this.hostGlShadowPublished = false;
        }
        if (reg == null || reg.address() == 0L) {
            return;
        }
        if (!this.hostGlShadowPublished) {
            int rc = runtime.setConfig("gl.host_shadow_addr",
                Long.toUnsignedString(reg.address()) + ":" + MGLS_BYTES);
            if (rc >= 0) {
                this.hostGlShadowPublished = true;
            } else {
                return;
            }
        }
        ClassLoader cl = resolveGameClassLoader();
        GlStateShadowReader rdr = this.glShadowReader;
        if ((!this.glShadowProbed || this.glShadowProbedLoader != cl) && cl != null) {
            this.glShadowProbedLoader = cl;
            this.glShadowProbed = true;
            rdr = GlStateShadowReader.tryBind(cl);
            this.glShadowReader = rdr;
        }
        if (rdr == null) {
            reg.putInt(0x00L, 0);
            return;
        }

        try {
            ShaderGbufferBridge gb = runtime.shaderGbufferBridge();
            boolean isShadow = this.inShadowPass || (gb != null && gb.isInShadowPass());
            int valid = MGLS_FAST_CLEAR | MGLS_UBO0_5_UNUSED;

            if (MarrowBridge.trackedGlProgramValid) {
                reg.putInt(0x08L, MarrowBridge.trackedGlProgram);
                valid |= MGLS_VALID_PROGRAM;
            }
            if (isShadow && this.shadowDriver != null && this.shadowDriver.activeShadowFbo() > 0) {
                int sfbo = this.shadowDriver.activeShadowFbo();
                int sres = this.shadowDriver.activeShadowResolution();
                reg.putInt(0x0CL, sfbo);
                reg.putInt(0x10L, sfbo);
                valid |= MGLS_VALID_FBO;
                if (sres > 0) {
                    reg.putInt(0x20L, 0);
                    reg.putInt(0x24L, 0);
                    reg.putInt(0x28L, sres);
                    reg.putInt(0x2CL, sres);
                    valid |= MGLS_VALID_VIEWPORT;
                }
            } else {
                if (MarrowBridge.trackedGlFboValid) {
                    reg.putInt(0x0CL, MarrowBridge.trackedGlDrawFbo);
                    reg.putInt(0x10L, MarrowBridge.trackedGlReadFbo);
                    valid |= MGLS_VALID_FBO;
                }
                int vx = (int) rdr.gVpX.invokeExact();
                int vy = (int) rdr.gVpY.invokeExact();
                int vw = (int) rdr.gVpW.invokeExact();
                int vh = (int) rdr.gVpH.invokeExact();
                if (vw > 0 && vh > 0) {
                    reg.putInt(0x20L, vx);
                    reg.putInt(0x24L, vy);
                    reg.putInt(0x28L, vw);
                    reg.putInt(0x2CL, vh);
                    valid |= MGLS_VALID_VIEWPORT;
                }
            }

            if (MarrowBridge.trackedGlVaoBufValid) {
                reg.putInt(0x14L, MarrowBridge.trackedGlVao);
                reg.putInt(0x18L, MarrowBridge.trackedGlArrayBuf);
                valid |= MGLS_VALID_VAO_BUF;
                if (MarrowBridge.trackedGlElementBufValid) {
                    reg.putInt(0x1CL, MarrowBridge.trackedGlElementBuf);
                    valid |= MGLS_VALID_ELEMENT_BUF;
                }
            }

            if (MarrowBridge.trackedGlActiveJavaDirty) {
                MarrowBridge.trackedGlActiveJavaDirty = false;
                reg.putInt(0x84L, -1);
            }
            int jTexDirty = MarrowBridge.trackedGlTexJavaDirtyMask;
            if (jTexDirty != 0) {
                MarrowBridge.trackedGlTexJavaDirtyMask = 0;
                int cMask = reg.getInt(0x88L);
                if ((cMask & jTexDirty) != 0) {
                    reg.putInt(0x88L, cMask & ~jTexDirty);
                }
            }

            int au = (int) rdr.gActiveTexture.invokeExact();
            if (au >= 0 && au < 32) {
                reg.putInt(0x30L, au);
                MethodHandle[] tg = rdr.gTexBindings;
                for (int u = 0; u < 12; u++) {
                    int tid = (int) tg[u].invokeExact();
                    reg.putInt(0x50L + (long) u * 4L, tid > 0 ? tid : 0);
                }
                valid |= MGLS_VALID_TEX0_11;
            }

            if (isShadow) {
                // Inside ShaderShadowPassDriver: known shadow-pass fixed scalar caps.
                boolean shCull = this.shadowDriver != null && this.shadowDriver.isFaceCullingEnabled();
                int capBits = (1 << 1) | (1 << 2) | (shCull ? (1 << 3) : 0) | (0x0F << 8);
                reg.putInt(0x34L, 1);
                reg.putInt(0x38L, 0);
                reg.putInt(0x3CL, 1);
                reg.putInt(0x40L, 0);
                reg.putInt(0x44L, 0x8006);
                reg.putInt(0x48L, 0x8006);
                reg.putInt(0x4CL, 0x0203); // GL_LEQUAL
                reg.putInt(0x80L, capBits);
                valid |= MGLS_VALID_CAPS;
            } else {
                boolean blEn = (boolean) rdr.gBlendEnabled.invokeExact();
                boolean dpEn = (boolean) rdr.gDepthTest.invokeExact();
                boolean dpMk = (boolean) rdr.gDepthMask.invokeExact();
                boolean cuEn = (boolean) rdr.gCullEnabled.invokeExact();
                boolean scEn = (boolean) rdr.gScissorEnabled.invokeExact();
                boolean cmR = (boolean) rdr.gCmR.invokeExact();
                boolean cmG = (boolean) rdr.gCmG.invokeExact();
                boolean cmB = (boolean) rdr.gCmB.invokeExact();
                boolean cmA = (boolean) rdr.gCmA.invokeExact();
                int cmMask = (cmR ? 1 : 0) | (cmG ? 2 : 0) | (cmB ? 4 : 0) | (cmA ? 8 : 0);
                int capBits = (blEn ? (1 << 0) : 0)
                    | (dpEn ? (1 << 1) : 0)
                    | (dpMk ? (1 << 2) : 0)
                    | (cuEn ? (1 << 3) : 0)
                    | (scEn ? (1 << 4) : 0)
                    | (cmMask << 8);
                reg.putInt(0x34L, (int) rdr.gBlendSrcRgb.invokeExact());
                reg.putInt(0x38L, (int) rdr.gBlendDstRgb.invokeExact());
                reg.putInt(0x3CL, (int) rdr.gBlendSrcA.invokeExact());
                reg.putInt(0x40L, (int) rdr.gBlendDstA.invokeExact());
                int beq = MarrowBridge.trackedGlBlendEq > 0 ? MarrowBridge.trackedGlBlendEq : 0x8006;
                reg.putInt(0x44L, beq);
                reg.putInt(0x48L, beq);
                reg.putInt(0x4CL, (int) rdr.gDepthFunc.invokeExact());
                reg.putInt(0x80L, capBits);
                valid |= MGLS_VALID_CAPS;
            }

            reg.putInt(0x04L, valid);
            reg.putInt(0x00L, MGLS_MAGIC);
        } catch (Throwable t) {
            reg.putInt(0x00L, 0);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    private void releaseHostGlShadow() {
        this.hostGlShadowPublished = false;
        this.glShadowReader = null;
        this.glShadowProbedLoader = null;
        this.glShadowProbed = false;
        OffHeapRegion reg = this.hostGlShadowRegion;
        if (reg != null) {
            try {
                reg.putInt(0x00L, 0);
                if (runtime.isInitialized() && reg.address() != 0L) {
                    runtime.setConfig("gl.host_shadow_addr", "0");
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
            }
        }
    }

    private long lastTerrainSyncFrame = -1L;
    private boolean lastTerrainSyncGb;
    private boolean lastTerrainSyncShader;
    private double lastTerrainCamX;
    private double lastTerrainCamY;
    private double lastTerrainCamZ;
    private Object lastTerrainMvRef;
    private Object lastTerrainProjRef;

    private void clearCachedTerrainRenderTypes() {
        this.terrainRtHandles = null;
        this.cachedRtSolid = null;
        this.cachedRtCutoutMipped = null;
        this.cachedRtCutout = null;
        this.cachedRtTranslucent = null;
        this.cachedRtTripwire = null;
        this.lastTerrainSyncFrame = -1L;
        this.lastTerrainMvRef = null;
        this.lastTerrainProjRef = null;
    }

    private int classifyTerrainRenderType(Handles hnd, Object renderType) {
        if (renderType == null) {
            return 0;
        }
        if (hnd != null && this.terrainRtHandles != hnd) {
            SymbolTable s = hnd.symbols;
            ClassLoader cl = hnd.loader;
            String rtCls = Mc21PatchPlan.MOJANG_RENDER_TYPE;
            String rtDesc = "()L" + rtCls + ";";
            this.cachedRtSolid = (s != null && s.findMethod(rtCls, "solid", rtDesc) != null)
                ? invokeStaticObjectOpt(bindMethod(cl, s, rtCls, "solid", rtDesc, true), "RenderType.solid") : null;
            this.cachedRtCutoutMipped = (s != null && s.findMethod(rtCls, "cutoutMipped", rtDesc) != null)
                ? invokeStaticObjectOpt(bindMethod(cl, s, rtCls, "cutoutMipped", rtDesc, true), "RenderType.cutoutMipped") : null;
            this.cachedRtCutout = (s != null && s.findMethod(rtCls, "cutout", rtDesc) != null)
                ? invokeStaticObjectOpt(bindMethod(cl, s, rtCls, "cutout", rtDesc, true), "RenderType.cutout") : null;
            this.cachedRtTranslucent = (s != null && s.findMethod(rtCls, "translucent", rtDesc) != null)
                ? invokeStaticObjectOpt(bindMethod(cl, s, rtCls, "translucent", rtDesc, true), "RenderType.translucent") : null;
            this.cachedRtTripwire = (s != null && s.findMethod(rtCls, "tripwire", rtDesc) != null)
                ? invokeStaticObjectOpt(bindMethod(cl, s, rtCls, "tripwire", rtDesc, true), "RenderType.tripwire") : null;
            this.terrainRtHandles = hnd;
        }
        if (renderType == this.cachedRtSolid) {
            return HostAbi.TERRAIN_PASS_BIT_SOLID;
        }
        if (renderType == this.cachedRtCutoutMipped) {
            return HostAbi.TERRAIN_PASS_BIT_CUTOUT_MIPPED;
        }
        if (renderType == this.cachedRtCutout) {
            return HostAbi.TERRAIN_PASS_BIT_CUTOUT;
        }
        if (renderType == this.cachedRtTranslucent) {
            return HostAbi.TERRAIN_PASS_BIT_TRANSLUCENT;
        }
        if (renderType == this.cachedRtTripwire) {
            return HostAbi.TERRAIN_PASS_BIT_TRIPWIRE;
        }
        if (renderType instanceof String) {
            String name = (String) renderType;
            if ("solid".equals(name)) {
                return HostAbi.TERRAIN_PASS_BIT_SOLID;
            }
            if ("cutout_mipped".equals(name) || "cutoutMipped".equals(name)) {
                return HostAbi.TERRAIN_PASS_BIT_CUTOUT_MIPPED;
            }
            if ("cutout".equals(name)) {
                return HostAbi.TERRAIN_PASS_BIT_CUTOUT;
            }
            if ("translucent".equals(name)) {
                return HostAbi.TERRAIN_PASS_BIT_TRANSLUCENT;
            }
            if ("tripwire".equals(name)) {
                return HostAbi.TERRAIN_PASS_BIT_TRIPWIRE;
            }
        }
        return 0;
    }

    private Object invokeStaticObjectOpt(MethodHandle mh, String label) {
        if (mh == null) {
            return null;
        }
        try {
            return mh.invoke();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_RT_RESOLVE_FAIL", label + " failed: " + t.getMessage());
            return null;
        }
    }

    private void syncTerrainFogToHostFrame(Handles hnd, OffHeapRegion frame) {
        if (hnd == null || frame == null) {
            HostCoreRuntime.writeTerrainFogParams(frame, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                HostCoreRuntime.TERRAIN_FOG_SHAPE_SPHERICAL, false);
            return;
        }
        float fogR = 0.0f;
        float fogG = 0.0f;
        float fogB = 0.0f;
        float fogA = 1.0f;
        float fogStart = 0.0f;
        float fogEnd = 0.0f;
        boolean hasColor = false;
        boolean hasRange = false;
        try {
            if (hnd.mRsGetShaderFogColor != null) {
                float[] fc = (float[]) hnd.mRsGetShaderFogColor.invokeExact();
                if (fc != null && fc.length >= 3) {
                    fogR = fc[0];
                    fogG = fc[1];
                    fogB = fc[2];
                    fogA = fc.length >= 4 ? fc[3] : 1.0f;
                    hasColor = true;
                }
            }
            if (!hasColor && hnd.gFogRed != null && hnd.gFogGreen != null && hnd.gFogBlue != null) {
                fogR = (float) hnd.gFogRed.invoke();
                fogG = (float) hnd.gFogGreen.invoke();
                fogB = (float) hnd.gFogBlue.invoke();
                hasColor = true;
            }
            if (hnd.mRsGetShaderFogStart != null && hnd.mRsGetShaderFogEnd != null) {
                fogStart = (float) hnd.mRsGetShaderFogStart.invokeExact();
                fogEnd = (float) hnd.mRsGetShaderFogEnd.invokeExact();
                hasRange = Float.isFinite(fogStart) && Float.isFinite(fogEnd) && fogEnd > fogStart;
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_TERRAIN_FOG_ERR", "Failed reading vanilla terrain fog: " + t.getMessage());
        }
        int rgba = MarrowBridge.fogOverrideRgba;
        if (rgba == 0) {
            rgba = frame.getInt(HostAbi.HF_OUT_FOG_RGBA);
        }
        if ((rgba & 0xFF) != 0) {
            fogR = MarrowBridge.blendFog(fogR, rgba, 24);
            fogG = MarrowBridge.blendFog(fogG, rgba, 16);
            fogB = MarrowBridge.blendFog(fogB, rgba, 8);
            fogA = 1.0f;
            hasColor = true;
        }
        int shape = frame.getInt(HostAbi.HF_EYE_IN_WATER) != 0
            ? HostCoreRuntime.TERRAIN_FOG_SHAPE_SPHERICAL
            : HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL;
        HostCoreRuntime.writeTerrainFogParams(frame, fogR, fogG, fogB, fogA, fogStart, fogEnd, shape, hasColor && hasRange);
    }

    /** Releases any managed shadow framebuffer target and notifies Vessel on world unload. */
    public void onWorldUnload() {
        lastPrewarmScreenRef = null;
        shaderEnvSyncedThisFrame = false;
        requestDestroyShadowResources(false);
        requestReleaseChunkEntitySidecars(false);
        clearPendingDrops();
        clearPendingPlacementFaces();
        this.cancelledVanillaMouseMask = 0;
        jeiMenuRevisions.clear();
        OffHeapRegion frame = runtime.hostFrame();
        int dim = frame != null ? frame.getInt(HostAbi.HF_DIMENSION_ID) : 0;
        clearVanillaPortWatchesForDim(dim);
        VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
        if (opLookup != null) {
            opLookup.unloadWorld(dim);
        }
        VesselSectionCompileDelegate scd = this.vesselSectionCompileDelegate;
        if (scd != null) {
            try {
                scd.drainPendingReleases();
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.warn("VESSEL_SCD_DRAIN_FAIL", "VesselSectionCompileDelegate.drainPendingReleases failed: " + t);
            }
        }
        runtime.onWorldUnload(dim);
    }

    private void forwardVesselBeginFrame(OffHeapRegion frame) {
        RenderFrameSync rfs = runtime.renderFrameSync();
        InputDpiNormalizer.Viewport vp = runtime.inputNormalizer().getCurrentViewport();
        float aspect = (vp.fbWidth > 0 && vp.fbHeight > 0)
            ? ((float) vp.fbWidth / (float) vp.fbHeight)
            : (16.0f / 9.0f);
        int dim = frame != null ? frame.getInt(HostAbi.HF_DIMENSION_ID) : 0;
        long frameIdx = frame != null ? frame.getLong(HostAbi.HF_FRAME_INDEX) : runtime.frameCount();
        HostCoreRuntime.forwardVesselFrameBegin(
            dim,
            rfs.getCamX(), rfs.getCamY(), rfs.getCamZ(),
            rfs.getYaw(), rfs.getPitch(),
            rfs.getEffectiveFovDeg(),
            aspect,
            rfs.getDepthNear(), rfs.getDepthFar(),
            frameIdx,
            diag);
    }

    private void attachVesselSuiteReaders(ClassLoader cl, final Handles hnd) {
        if (hnd == null) {
            return;
        }
        VesselSuite suite = VesselSuite.getInstance();
        synchronized (vesselLock) {
            VesselSuite.EntityAabbReader nextEntity = buildVesselEntityReader(hnd);
            if (suite != null && (suite.entityAabbReader() == null || suite.entityAabbReader() == vesselEntityReader)) {
                suite.setEntityAabbReader(nextEntity);
                vesselEntityReader = nextEntity;
            }
            VesselSuite.BlockEntityPosReader nextBe = buildVesselBeReader(hnd);
            if (suite != null && (suite.blockEntityPosReader() == null || suite.blockEntityPosReader() == vesselBeReader)) {
                suite.setBlockEntityPosReader(nextBe);
                vesselBeReader = nextBe;
            }
            VesselSuite.LightmapKeyProvider nextLm = buildVesselLightmapProvider(hnd);
            if (suite != null && (suite.lightmapKeyProvider() == null || suite.lightmapKeyProvider() == vesselLightmapProvider)) {
                suite.setLightmapKeyProvider(nextLm);
                vesselLightmapProvider = nextLm;
            }
            if (suite != null) {
                boolean hadEntity = suite.entityAabbReader() != null;
                boolean hadBe = suite.blockEntityPosReader() != null;
                boolean hadSrvTick = suite.serverTickKeyReader() != null;
                LongSupplier tickSupplier = new LongSupplier() {
                    @Override
                    public long getAsLong() {
                        return runtime.serverTickCount();
                    }
                };
                try {
                    VesselLiveReaders.attachAllIfReady(
                        HostAbi.MC_1_21_1, hnd.symbols, cl, suite, null, tickSupplier, diag);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    diag.warn("VESSEL_LIVE_READERS_FAIL", "VesselLiveReaders.attachAllIfReady failed: " + t);
                }
                if (!hadEntity && suite.entityAabbReader() != null) {
                    vesselEntityReader = suite.entityAabbReader();
                }
                if (!hadBe && suite.blockEntityPosReader() != null) {
                    vesselBeReader = suite.blockEntityPosReader();
                }
                if (!hadSrvTick && suite.serverTickKeyReader() != null) {
                    vesselServerTickKeyReader = suite.serverTickKeyReader();
                }
                if (runtime.isVesselTerrainDrawActive()) {
                    vesselTerrainGl = HostCoreRuntime.attachVesselTerrainGl(
                        HostAbi.MC_1_21_1, cl, suite, vesselTerrainGl, diag);
                    vesselHudGl = HostCoreRuntime.attachVesselHudGl(
                        HostAbi.MC_1_21_1, cl, suite, vesselHudGl, diag);
                    vesselBatchSink = HostCoreRuntime.attachVesselImmediateBatchSink(
                        cl, suite, vesselBatchSink, diag);
                    attachVesselSectionCompileDelegateLocked(cl, hnd.symbols, suite);
                }
                VesselCullBridge cull = suite.cullBridge();
                if (cull != null && (vesselOpacityLookup == null || vesselOpacityLookupOwner != cull)) {
                    VesselCullBridge.ChunkIngestOpacityLookup nextLookup =
                        new VesselCullBridge.ChunkIngestOpacityLookup();
                    cull.setOpacityLookup(nextLookup);
                    vesselOpacityLookup = nextLookup;
                    vesselOpacityLookupOwner = cull;
                }
            }
            if (HostCoreRuntime.registerVesselRendererMemberNames(
                hnd.symbols,
                MOJANG_ENTITY, "getType", "()L" + MOJANG_ENTITY_TYPE + ";",
                MOJANG_BLOCK_ENTITY, "getType", "()L" + MOJANG_BLOCK_ENTITY_TYPE + ";",
                MOJANG_ENTITY_RENDER_DISPATCHER, "renderers",
                MOJANG_BE_RENDER_DISPATCHER, "renderers",
                MOJANG_PLAYER,
                MOJANG_CLIENT_MANNEQUIN
            )) {
                vesselRendererNamesRegistered = true;
            }
        }
    }

    private void detachVesselSuiteReaders() {
        VesselSuite suite = VesselSuite.getInstance();
        synchronized (vesselLock) {
            if (suite != null) {
                if (vesselEntityReader != null && suite.entityAabbReader() == vesselEntityReader) {
                    suite.setEntityAabbReader(null);
                }
                if (vesselBeReader != null && suite.blockEntityPosReader() == vesselBeReader) {
                    suite.setBlockEntityPosReader(null);
                }
                if (vesselLightmapProvider != null && suite.lightmapKeyProvider() == vesselLightmapProvider) {
                    suite.setLightmapKeyProvider(null);
                }
                if (vesselServerTickKeyReader != null
                    && suite.serverTickKeyReader() == vesselServerTickKeyReader) {
                    suite.setServerTickKeyReader(null);
                }
                if (vesselTerrainGl != null && suite.terrainGl() == vesselTerrainGl) {
                    suite.setTerrainGl(null);
                }
                if (vesselSectionCompileDelegate != null
                    && suite.sectionCompileDelegate() == vesselSectionCompileDelegate) {
                    suite.setSectionCompileDelegate(null);
                }
            }
            HostCoreRuntime.detachVesselHudGl(suite, vesselHudGl, diag);
            HostCoreRuntime.detachVesselImmediateBatchSink(suite, vesselBatchSink, diag);
            if (vesselOpacityLookupOwner != null) {
                vesselOpacityLookupOwner.setOpacityLookup(null);
                vesselOpacityLookupOwner = null;
            }
            VesselCullBridge.ChunkIngestOpacityLookup prevLookup = vesselOpacityLookup;
            vesselOpacityLookup = null;
            if (prevLookup != null) {
                prevLookup.clear();
            }
            VesselSectionCompileDelegate prevScd = vesselSectionCompileDelegate;
            vesselSectionCompileDelegate = null;
            vesselSectionCompileAttempted = false;
            if (prevScd != null) {
                try {
                    prevScd.close();
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    diag.warn("VESSEL_SCD_CLOSE_FAIL", "VesselSectionCompileDelegate.close failed: " + t);
                }
            }
            vesselEntityReader = null;
            vesselBeReader = null;
            vesselLightmapProvider = null;
            vesselServerTickKeyReader = null;
            vesselTerrainGl = null;
            vesselHudGl = null;
            vesselBatchSink = null;
            runtime.clearVesselMmdl2Region(true);
            if (vesselRendererNamesRegistered) {
                vesselRendererNamesRegistered = false;
                HostCoreRuntime.resetVesselRendererMemberNames();
            }
        }
    }

    private void attachVesselSectionCompileDelegateLocked(ClassLoader cl, SymbolTable sym, VesselSuite suite) {
        if (vesselSectionCompileDelegate != null || vesselSectionCompileAttempted
            || sym == null || suite == null || !suite.isInitialized() || runtime.isDedicatedServer()) {
            return;
        }
        if (suite.sectionCompileDelegate() != null) {
            return;
        }
        long gen = suite.shutdownGeneration();
        vesselSectionCompileAttempted = true;
        try {
            BooleanSupplier owning = new BooleanSupplier() {
                @Override
                public boolean getAsBoolean() {
                    return VesselConfigBridge.isMdiTerrainEnabled();
                }
            };
            VesselSectionCompileDelegate bound =
                VesselSectionCompileDelegate.bind(sym, cl, owning, null, null, diag);
            if (bound != null && bound.isBound()) {
                if (suite.setSectionCompileDelegateIfAbsent(bound, gen)) {
                    vesselSectionCompileDelegate = bound;
                } else {
                    bound.close();
                }
            } else if (bound != null) {
                bound.close();
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("VESSEL_SCD_BIND_FAIL", "VesselSectionCompileDelegate.bind failed: " + t);
        }
    }

    private int readDesiredFancyLeaves21(Handles hnd, Object mc) {
        if (hnd == null || mc == null || hnd.gMcOptions == null || hnd.mOptInstanceGet == null) {
            return VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
        }
        try {
            Object opts = hnd.gMcOptions.invokeExact(mc);
            if (opts == null) {
                return VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
            }
            Class<?> optsCls = opts.getClass();
            Field f;
            if (optsCls == this.cachedGraphicsModeOptionsClass) {
                f = this.cachedGraphicsModeField;
            } else {
                f = findGraphicsModeOptionField(hnd, opts, optsCls);
                this.cachedGraphicsModeOptionsClass = optsCls;
                this.cachedGraphicsModeField = f;
            }
            if (f == null) {
                return VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
            }
            Object inst = f.get(opts);
            if (inst == null) {
                return VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
            }
            Object val = hnd.mOptInstanceGet.invokeExact(inst);
            if (val instanceof Enum<?>) {
                String name = ((Enum<?>) val).name();
                if ("FAST".equals(name)) {
                    return VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_FAST;
                }
                if ("FANCY".equals(name) || "FABULOUS".equals(name)) {
                    return VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_FANCY;
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            handleInvokeError("Options.graphicsMode", t);
        }
        return VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
    }

    private static Field findGraphicsModeOptionField(Handles hnd, Object opts, Class<?> optsCls) throws Throwable {
        if (hnd.symbols == null) {
            return null;
        }
        String obfOptInst = hnd.symbols.findClass(MOJANG_OPTION_INSTANCE);
        if (obfOptInst == null) {
            return null;
        }
        Class<?> clsOptInst;
        try {
            clsOptInst = Class.forName(obfOptInst.replace('/', '.'), false, optsCls.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
        Field[] fields = optsCls.getDeclaredFields();
        for (int i = 0; i < fields.length; i++) {
            Field cand = fields[i];
            if (Modifier.isStatic(cand.getModifiers()) || !clsOptInst.isAssignableFrom(cand.getType())) {
                continue;
            }
            cand.setAccessible(true);
            Object inst = cand.get(opts);
            if (inst == null) {
                continue;
            }
            Object val = hnd.mOptInstanceGet.invokeExact(inst);
            if (isGraphicsStatusEnum(val)) {
                return cand;
            }
        }
        return null;
    }

    private static boolean isGraphicsStatusEnum(Object val) {
        if (!(val instanceof Enum<?>)) {
            return false;
        }
        Object[] constants = val.getClass().getEnumConstants();
        if (constants == null || constants.length != 3) {
            return false;
        }
        boolean hasFast = false;
        boolean hasFancy = false;
        boolean hasFabulous = false;
        for (int i = 0; i < constants.length; i++) {
            String n = ((Enum<?>) constants[i]).name();
            if ("FAST".equals(n)) {
                hasFast = true;
            } else if ("FANCY".equals(n)) {
                hasFancy = true;
            } else if ("FABULOUS".equals(n)) {
                hasFabulous = true;
            }
        }
        return hasFast && hasFancy && hasFabulous;
    }

    private void maybeRefreshVesselMmdl2ForFancyLeaves(Handles hnd, Object mc) {
        if (mc == null || !runtime.isVesselTerrainDrawActive() || !runtime.isVesselMmdl2Published()) {
            return;
        }
        int publishedFancy = runtime.vesselMmdl2FancyLeaves();
        if (publishedFancy < 0) {
            return;
        }
        ClassLoader cl = mc.getClass().getClassLoader();
        if (hnd != null && hnd.gMcLevel != null) {
            Object level = null;
            try {
                level = hnd.gMcLevel.invoke(mc);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                handleInvokeError("Minecraft.level", t);
                return;
            }
            if (level == null) {
                int desired = readDesiredFancyLeaves21(hnd, mc);
                if (desired >= 0 && desired != publishedFancy) {
                    exportVesselMmdl2IfReady(cl, null);
                }
                return;
            }
        }
        SymbolTable sym = hnd != null ? hnd.symbols : runtime.symbolTable();
        int currentFancy = runtime.probeVesselFancyLeaves(HostAbi.MC_1_21_1, sym, cl, diag);
        if (currentFancy >= 0 && currentFancy != publishedFancy) {
            exportVesselMmdl2IfReady(cl, null);
        }
    }

    private void exportVesselMmdl2IfReady(ClassLoader cl, Object modelManagerHint) {
        if (!runtime.isVesselTerrainDrawActive()) {
            return;
        }
        boolean onRender = Thread.currentThread() == this.renderThread;
        long mmdl2StartNs = onRender ? System.nanoTime() : 0L;
        try {
            exportVesselMmdl2IfReadyInner(cl, modelManagerHint);
        } finally {
            if (onRender) {
                long dt = System.nanoTime() - mmdl2StartNs;
                if (dt > 0L) {
                    this.slowFrameMmdl2Ns += dt;
                    if (this.inOnTick) {
                        this.slowFrameTickNestedNs += dt;
                    }
                }
            }
        }
    }

    private void exportVesselMmdl2IfReadyInner(ClassLoader cl, Object modelManagerHint) {
        Object mm = modelManagerHint;
        if (mm == null) {
            Object mc = this.minecraftInstance;
            Handles hnd = this.handles;
            if (mc != null && hnd != null && hnd.mMcGetModelManager != null) {
                try {
                    mm = hnd.mMcGetModelManager.invokeExact(mc);
                } catch (Throwable t) {
                    handleInvokeError("Minecraft.getModelManager", t);
                }
            }
        }
        if (mm == null) {
            return;
        }
        SymbolTable sym = this.handles != null ? this.handles.symbols : runtime.symbolTable();
        Handles hnd = this.handles;
        Object mc = this.minecraftInstance;
        Object blockColors = null;
        Object level = null;
        if (mc != null && hnd != null) {
            if (hnd.mMcGetBlockColors != null) {
                try {
                    blockColors = hnd.mMcGetBlockColors.invoke(mc);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) throw (VirtualMachineError) t;
                }
            }
            if (hnd.gMcLevel != null) {
                try {
                    level = hnd.gMcLevel.invoke(mc);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) throw (VirtualMachineError) t;
                }
            }
        }
        List<Object> biomes = resolveBiomeList21(hnd, level);
        // Before LevelRenderer.allChanged runs on first world join (level == null),
        // ItemBlockRenderTypes still holds default false, so export with Options.graphicsMode
        // to avoid a second full re-export on join.
        int fancyOverride = level == null
            ? readDesiredFancyLeaves21(hnd, mc)
            : VesselMmdl2Exporter.ReflectiveModelExportSource.FANCY_LEAVES_UNKNOWN;
        boolean[] prevOpaque = runtime.vesselOpaqueByState();
        if (runtime.exportAndPublishVesselMmdl2(
            HostAbi.MC_1_21_1, sym, cl, mm, blockColors, biomes, fancyOverride, diag)) {
            if (level != null && !biomes.isEmpty()) {
                this.vesselMmdl2BiomeLevel = level;
            }
            boolean[] nextOpaque = runtime.vesselOpaqueByState();
            VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
            if (opLookup != null && prevOpaque != nextOpaque) {
                opLookup.clear();
            }
        }
    }

    private VesselSuite.EntityAabbReader buildVesselEntityReader(final Handles hnd) {
        final MethodHandle getCullBb = hnd.mEntGetBoundingBoxForCulling;
        final MethodHandle getBb = hnd.mEntGetBoundingBox;
        final MethodHandle minX = hnd.gAabbMinX;
        final MethodHandle minY = hnd.gAabbMinY;
        final MethodHandle minZ = hnd.gAabbMinZ;
        final MethodHandle maxX = hnd.gAabbMaxX;
        final MethodHandle maxY = hnd.gAabbMaxY;
        final MethodHandle maxZ = hnd.gAabbMaxZ;
        if ((getCullBb == null && getBb == null)
            || minX == null || minY == null || minZ == null
            || maxX == null || maxY == null || maxZ == null) {
            return null;
        }
        final Class<?> clsEntity = hnd.clsEntity;
        final MethodHandle noCulling = hnd.gEntNoCulling;
        final MethodHandle posX = adapt(hnd.mEntGetX, MT_D_O);
        final MethodHandle posY = adapt(hnd.mEntGetY, MT_D_O);
        final MethodHandle posZ = adapt(hnd.mEntGetZ, MT_D_O);
        return new VesselSuite.EntityAabbReader() {
            @Override
            public boolean readEntityAabb(Object entity, double[] outMinMax6) {
                if (entity == null || outMinMax6 == null || outMinMax6.length < 6
                    || (clsEntity != null && !clsEntity.isInstance(entity))) {
                    return false;
                }
                try {
                    if (noCulling != null && (boolean) noCulling.invokeExact(entity)) {
                        return false;
                    }
                    Object bb = getCullBb != null ? getCullBb.invokeExact(entity) : null;
                    if (bb == null && getBb != null) {
                        bb = getBb.invokeExact(entity);
                    }
                    if (bb != null && HostCoreRuntime.writeInflatedEntityAabb(
                        (double) minX.invokeExact(bb),
                        (double) minY.invokeExact(bb),
                        (double) minZ.invokeExact(bb),
                        (double) maxX.invokeExact(bb),
                        (double) maxY.invokeExact(bb),
                        (double) maxZ.invokeExact(bb),
                        outMinMax6
                    )) {
                        return true;
                    }
                    if (posX != null && posY != null && posZ != null) {
                        return HostCoreRuntime.writeFallbackEntityAabb(
                            (double) posX.invokeExact(entity),
                            (double) posY.invokeExact(entity),
                            (double) posZ.invokeExact(entity),
                            outMinMax6
                        );
                    }
                    return false;
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    handleInvokeError("vessel.entityAabb", t);
                    return false;
                }
            }

            @Override
            public int readCullFlags(Object entity) {
                if (entity == null || noCulling == null
                    || (clsEntity != null && !clsEntity.isInstance(entity))) {
                    return VesselPatchHooks.CULL_FLAG_NONE;
                }
                try {
                    return (boolean) noCulling.invokeExact(entity)
                        ? VesselPatchHooks.CULL_FLAG_ALWAYS_VISIBLE
                        : VesselPatchHooks.CULL_FLAG_NONE;
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    handleInvokeError("vessel.entityCullFlags", t);
                    return VesselPatchHooks.CULL_FLAG_NONE;
                }
            }
        };
    }

    private VesselSuite.BlockEntityPosReader buildVesselBeReader(final Handles hnd) {
        final MethodHandle getPos = hnd.mBeGetBlockPos;
        final MethodHandle asLong = adapt(hnd.mPosAsLong, MT_J_O);
        if (getPos == null || asLong == null) {
            return null;
        }
        final Class<?> clsBe = hnd.clsBlockEntity;
        return new VesselSuite.BlockEntityPosReader() {
            @Override
            public boolean readBlockEntityPos(Object blockEntity, int[] outXyz3) {
                if (blockEntity == null || outXyz3 == null || outXyz3.length < 3
                    || (clsBe != null && !clsBe.isInstance(blockEntity))) {
                    return false;
                }
                try {
                    Object pos = getPos.invokeExact(blockEntity);
                    if (pos == null) {
                        return false;
                    }
                    long packed = (long) asLong.invokeExact(pos);
                    HostCoreRuntime.unpackBlockPosLong(packed, outXyz3);
                    return true;
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    handleInvokeError("vessel.bePos", t);
                    return false;
                }
            }
        };
    }

    private VesselSuite.LightmapKeyProvider buildVesselLightmapProvider(final Handles hnd) {
        final MethodHandle getLevel = adapt(hnd.gMcLevel, MT_O_O);
        final MethodHandle getPlayer = adapt(hnd.gMcPlayer, MT_O_O);
        final MethodHandle getOptions = hnd.gMcOptions;
        final MethodHandle getDim = adapt(hnd.mLevelDimension, MT_O_O);
        final MethodHandle getRkLoc = adapt(hnd.mRkLocation, MT_O_O);
        final MethodHandle getDayTime = adapt(hnd.mLevelDayTime, MT_J_O);
        final MethodHandle getRain = adapt(hnd.mLevelRain, MT_F_OF);
        final MethodHandle getThunder = adapt(hnd.mLevelThunder, MT_F_OF);
        final MethodHandle getGammaOpt = hnd.mOptGamma;
        final MethodHandle getOptVal = hnd.mOptInstanceGet;
        final MethodHandle getNvHolder = adapt(hnd.gMobEffectsNightVision, MT_O_);
        final MethodHandle getDarkHolder = hnd.gMobEffectsDarkness;
        final MethodHandle hasEffect = adapt(hnd.mLivingHasEffect, MT_Z_OO);
        final MethodHandle getEffect = adapt(hnd.mLivingGetEffect, MT_O_OO);
        final MethodHandle getEffectDur = adapt(hnd.mEffectGetDuration, MT_I_O);
        final MethodHandle getNvScale = adapt(hnd.mGrNightVisionScale, MT_F_OF);
        final MethodHandle getBlendFactor = hnd.mEffectGetBlendFactor;
        final MethodHandle getSkyFlash = hnd.mClientLevelSkyFlashTime;
        final MethodHandle getGameRenderer = hnd.gMcGameRenderer;
        final MethodHandle getLightTexture = hnd.mGrLightTexture;
        final MethodHandle getLtUpdateNeeded = hnd.gLtUpdateNeeded;
        final MethodHandle getScreen = hnd.gMcScreen;
        final Class<?> clsReceivingScreen = hnd.clsReceivingLevelScreen;
        final boolean ready = getLevel != null && getPlayer != null && getOptions != null
            && getDim != null && getRkLoc != null && getDayTime != null
            && getRain != null && getThunder != null && getGammaOpt != null && getOptVal != null
            && getNvHolder != null && getDarkHolder != null && hasEffect != null && getSkyFlash != null
            && getGameRenderer != null && getLightTexture != null && getLtUpdateNeeded != null;
        return new VesselSuite.LightmapKeyProvider() {
            private volatile CachedDimId cachedDim;

            @Override
            public boolean readLightmapEnvKey(float partialTick, long[] outEnvKey1) {
                if (!ready || !Float.isFinite(partialTick) || outEnvKey1 == null || outEnvKey1.length < 1) {
                    return false;
                }
                if (lastWasReceivingScreen) {
                    return false;
                }
                Object mc = minecraftInstance;
                if (mc == null) {
                    return false;
                }
                try {
                    // Fail open when LightTexture.updateLightTexture is false so HEAD_VETO never
                    // caches an env key ahead of vanilla's early return and latches the initial
                    // 0xFFFFFFFF lightmap (or a pre-pause/pre-tick state).
                    Object gr = getGameRenderer.invokeExact(mc);
                    Object lt = gr != null ? getLightTexture.invokeExact(gr) : null;
                    if (lt == null || !(boolean) getLtUpdateNeeded.invokeExact(lt)) {
                        return false;
                    }
                    if (clsReceivingScreen != null && getScreen != null) {
                        Object screen = getScreen.invokeExact(mc);
                        if (screen != null && clsReceivingScreen.isInstance(screen)) {
                            return false;
                        }
                    }
                    Object lvl = getLevel.invokeExact(mc);
                    Object player = getPlayer.invokeExact(mc);
                    Object opts = getOptions.invokeExact(mc);
                    if (lvl == null || player == null || opts == null) {
                        return false;
                    }
                    int skyFlash = (int) getSkyFlash.invokeExact(lvl);
                    if (skyFlash > 0) {
                        return false;
                    }
                    Object rk = getDim.invokeExact(lvl);
                    if (rk == null) {
                        return false;
                    }
                    final int dim;
                    CachedDimId cd = cachedDim;
                    if (cd != null && cd.key == rk) {
                        dim = cd.dimId;
                    } else {
                        Object loc = getRkLoc.invokeExact(rk);
                        if (loc == null) {
                            return false;
                        }
                        dim = encodeDimId(loc.toString());
                        cachedDim = new CachedDimId(rk, dim);
                    }
                    long worldTime = (long) getDayTime.invokeExact(lvl);
                    float pt = Math.max(0.0f, Math.min(1.0f, partialTick));
                    float rain = (float) getRain.invokeExact(lvl, pt);
                    float thunder = (float) getThunder.invokeExact(lvl, pt);
                    Object gammaInst = getGammaOpt.invokeExact(opts);
                    Object gammaObj = gammaInst != null ? getOptVal.invokeExact(gammaInst) : null;
                    if (!(gammaObj instanceof Number)) {
                        return false;
                    }
                    float gamma = ((Number) gammaObj).floatValue();
                    Object nvHolder = getNvHolder.invokeExact();
                    Object darkHolder = getDarkHolder.invokeExact();
                    if (nvHolder == null || darkHolder == null) {
                        return false;
                    }
                    float nightVision = 0.0f;
                    if ((boolean) hasEffect.invokeExact(player, nvHolder)) {
                        nightVision = 1.0f;
                        if (getNvScale != null) {
                            float s = (float) getNvScale.invokeExact(player, pt);
                            if (Float.isFinite(s)) {
                                nightVision = Math.max(0.0f, Math.min(1.0f, s));
                            }
                        } else if (getEffect != null && getEffectDur != null) {
                            Object eff = getEffect.invokeExact(player, nvHolder);
                            if (eff != null) {
                                nightVision = nightVisionFromDuration((int) getEffectDur.invokeExact(eff), pt);
                            }
                        }
                    }
                    float darkness = 0.0f;
                    if ((boolean) hasEffect.invokeExact(player, darkHolder)) {
                        darkness = 1.0f;
                        if (getEffect != null && getBlendFactor != null) {
                            Object eff = getEffect.invokeExact(player, darkHolder);
                            if (eff != null) {
                                float bf = (float) getBlendFactor.invokeExact(eff, player, pt);
                                if (Float.isFinite(bf)) {
                                    darkness = Math.max(0.0f, Math.min(1.0f, bf));
                                }
                            }
                        }
                    }
                    return HostCoreRuntime.computeLightmapEnvKey(
                        dim, worldTime, rain, thunder, gamma, nightVision, darkness, skyFlash, outEnvKey1);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    handleInvokeError("vessel.lightmapKey", t);
                    return false;
                }
            }
        };
    }

    void setShadowGlForTest(ShaderShadowPassDriver.ShadowGl gl) {
        synchronized (shadowLock) {
            this.shadowGl = gl;
            this.shadowGlTestOverride = (gl != null);
            this.shadowGlProbed = (gl != null);
            this.shadowGlLoader = null;
        }
    }

    ShaderShadowPassDriver shadowPassDriverForTest() {
        return this.shadowDriver;
    }

    private boolean hasManagedShadowTarget() {
        ShaderShadowPassDriver d = this.shadowDriver;
        return d != null && d.target().isValid();
    }

    private void maybeRunShadowPass(
        Object levelRenderer,
        double camX,
        double camY,
        double camZ,
        Object frustumMat,
        Object projMat
    ) {
        if (inShadowPass) {
            return;
        }
        ShaderGbufferBridge gb = runtime.shaderGbufferBridge();
        if (gb == null || !gb.isEnabled() || !ShaderShadowPassDriver.hasShadowProgram(gb)) {
            if (shadowDestroyPending || hasManagedShadowTarget()) {
                requestDestroyShadowResources(false);
            }
            return;
        }
        if (shadowDestroyPending) {
            requestDestroyShadowResources(false);
        }
        long curFrame = runtime.frameCount();
        if (shadowPassRanThisFrame && (curFrame == 0L || lastShadowPassFrame == curFrame)) {
            return;
        }
        if (levelRenderer == null) {
            return;
        }
        ClassLoader cl = levelRenderer.getClass().getClassLoader();
        if (cl == null) {
            cl = resolveGameClassLoader();
        }
        ShaderShadowPassDriver.ShadowGl gl = resolveShadowGl(cl);
        if (gl == null) {
            return;
        }
        ShaderShadowPassDriver.Mc21ChunkDrawer drawer = resolveShadowDrawer(cl);
        if (drawer == null) {
            return;
        }
        ShaderShadowPassDriver driver = ensureShadowTarget(gb, gl);
        if (driver == null) {
            return;
        }
        this.renderThread = Thread.currentThread();
        shadowPassRanThisFrame = true;
        lastShadowPassFrame = curFrame;
        inShadowPass = true;
        try {
            drawer.execute(driver, gb, gl, levelRenderer, camX, camY, camZ, frustumMat, projMat, null);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            handleInvokeError("ShaderShadowPassDriver.execute", t);
        } finally {
            inShadowPass = false;
        }
    }

    private ShaderShadowPassDriver.ShadowGl resolveShadowGl(ClassLoader cl) {
        synchronized (shadowLock) {
            if (shadowGlTestOverride) {
                return shadowGl;
            }
            if (shadowGlProbed && shadowGlLoader == cl) {
                return shadowGl;
            }
            shadowGlLoader = cl;
            shadowGlProbed = true;
            shadowGl = ShaderShadowPassDriver.Lwjgl3ShadowGl.bind(HostAbi.MC_1_21_1, cl, diag);
            return shadowGl;
        }
    }

    private ShaderShadowPassDriver.Mc21ChunkDrawer resolveShadowDrawer(ClassLoader cl) {
        synchronized (shadowLock) {
            if (shadowDrawerProbed && shadowDrawerLoader == cl) {
                return shadowDrawer;
            }
            SymbolTable st = runtime.symbolTable();
            if (st == null || cl == null) {
                return null;
            }
            shadowDrawerLoader = cl;
            shadowDrawerProbed = true;
            shadowDrawer = ShaderShadowPassDriver.ChunkDrawFactory.bind21(st, cl, diag);
            return shadowDrawer;
        }
    }

    private ShaderShadowPassDriver ensureShadowTarget(
        ShaderGbufferBridge gb,
        ShaderShadowPassDriver.ShadowGl gl
    ) {
        synchronized (shadowLock) {
            ShaderShadowPassDriver driver = this.shadowDriver;
            if (driver == null) {
                driver = new ShaderShadowPassDriver(diag);
                driver.setFastHostStateRestore(true);
                this.shadowDriver = driver;
            }
            gb.setFastHostStateRestore(true);
            int res = gb.getShadowResolution();
            if (res <= 0) {
                res = ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION;
            }
            int extFbo = runtime.gbufferShadowFbo();
            if (extFbo <= 0) {
                OffHeapRegion frame = runtime.hostFrame();
                if (frame != null && frame.address() != 0L) {
                    extFbo = Math.max(0, frame.getInt(HostAbi.HF_SHADOW_FBO));
                }
            }
            if (extFbo > 0) {
                if (driver.target().isValid()) {
                    destroyTargetSafely(driver, gl);
                }
                driver.setExternalShadowTarget(extFbo, 0, res, true);
            } else if (!driver.ensureTarget(gl, res)) {
                return null;
            }
            return driver;
        }
    }

    private void requestDestroyShadowResources(boolean resetBindings) {
        if (!resetBindings && shadowDriver == null && !shadowDestroyPending) {
            return;
        }
        Thread rtThread = this.renderThread;
        if (!resetBindings && rtThread != null && rtThread != Thread.currentThread()) {
            shadowDestroyPending = true;
            return;
        }
        synchronized (shadowLock) {
            shadowDestroyPending = false;
            ShaderShadowPassDriver driver = this.shadowDriver;
            if (driver != null) {
                if (driver.target().isValid() && shadowGl != null) {
                    if (rtThread == null || rtThread == Thread.currentThread()) {
                        destroyTargetSafely(driver, shadowGl);
                    } else {
                        shadowDestroyPending = true;
                        driver.clearExternalShadowTarget();
                        return;
                    }
                }
                driver.clearExternalShadowTarget();
                driver.resetPassInterval();
                if (resetBindings) {
                    this.shadowDriver = null;
                }
            }
            if (resetBindings) {
                if (!shadowGlTestOverride) {
                    this.shadowGl = null;
                }
                this.shadowGlProbed = false;
                this.shadowGlLoader = null;
                this.shadowDrawer = null;
                this.shadowDrawerProbed = false;
                this.shadowDrawerLoader = null;
            }
            this.shadowPassRanThisFrame = false;
            this.lastShadowPassFrame = Long.MIN_VALUE;
        }
    }

    private void destroyTargetSafely(ShaderShadowPassDriver driver, ShaderShadowPassDriver.ShadowGl gl) {
        try {
            driver.destroyTarget(gl);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("SHADOW_TARGET_DESTROY_FAIL", "Failed destroying shadow target: " + t);
        }
    }

    private static final class SectionCompilerHandles {
        final SymbolTable symbols;
        final ClassLoader loader;
        final Class<?> dispatcherClass;
        final Class<?> bufferBuilderClass;
        final MethodHandle mRenderLiquid;
        final MethodHandle mRenderBatched;
        final MethodHandle mBufferBuild;
        final MethodHandle gBufferVertices;
        final MethodHandle mFluidCreateLegacyBlock;
        final MethodHandle mIdMapGetId;
        final MethodHandle gBlockStateRegistry;
        volatile Object cachedBlockStateRegistry;

        SectionCompilerHandles(
            SymbolTable symbols,
            ClassLoader loader,
            Class<?> dispatcherClass,
            Class<?> bufferBuilderClass,
            MethodHandle mRenderLiquid,
            MethodHandle mRenderBatched,
            MethodHandle mBufferBuild,
            MethodHandle gBufferVertices,
            MethodHandle mFluidCreateLegacyBlock,
            MethodHandle mIdMapGetId,
            MethodHandle gBlockStateRegistry,
            Object initialBlockStateRegistry
        ) {
            this.symbols = symbols;
            this.loader = loader;
            this.dispatcherClass = dispatcherClass;
            this.bufferBuilderClass = bufferBuilderClass;
            this.mRenderLiquid = mRenderLiquid;
            this.mRenderBatched = mRenderBatched;
            this.mBufferBuild = mBufferBuild;
            this.gBufferVertices = gBufferVertices;
            this.mFluidCreateLegacyBlock = mFluidCreateLegacyBlock;
            this.mIdMapGetId = mIdMapGetId;
            this.gBlockStateRegistry = gBlockStateRegistry;
            this.cachedBlockStateRegistry = initialBlockStateRegistry;
        }
    }

    /** Installs a test {@link VanillaChunkEntityAttrib21.SidecarGl} override (pass {@code null} to clear). */
    void setChunkEntityGlForTest(VanillaChunkEntityAttrib21.SidecarGl gl) {
        synchronized (chunkEntityLock) {
            this.chunkEntityGl = gl;
            this.chunkEntityGlTestOverride = (gl != null);
            this.chunkEntityGlProbed = (gl != null);
            this.chunkEntityGlLoader = null;
        }
    }

    /** Returns the active {@link VanillaChunkEntityAttrib21} instance, or {@code null} if not yet created. */
    VanillaChunkEntityAttrib21 chunkEntityAttribForTest() {
        return this.chunkEntityAttrib;
    }

    /** Exposes the installed {@link MarrowBridge.ChunkEntityHook21} for deterministic unit tests. */
    MarrowBridge.ChunkEntityHook21 chunkEntityHookForTest() {
        return this.chunkEntityHook21;
    }

    private ClassLoader resolveActiveClientClassLoader() {
        Object mc = this.minecraftInstance;
        return mc != null ? mc.getClass().getClassLoader() : null;
    }

    private VanillaChunkEntityAttrib21.SidecarGl resolveChunkEntityGlLocked(ClassLoader cl) {
        if (chunkEntityGlTestOverride) {
            return chunkEntityGl;
        }
        if (cl == null) {
            return null;
        }
        if (chunkEntityGlProbed && chunkEntityGlLoader == cl) {
            return chunkEntityGl;
        }
        chunkEntityGlLoader = cl;
        chunkEntityGlProbed = true;
        chunkEntityGl = VanillaChunkEntityAttrib21.Lwjgl3SidecarGl.bind(cl, diag);
        return chunkEntityGl;
    }

    private VanillaChunkEntityAttrib21 ensureChunkEntityAttribLocked(ClassLoader cl) {
        SymbolTable sym = runtime.symbolTable();
        VanillaChunkEntityAttrib21 existing = this.chunkEntityAttrib;
        if (existing != null && !existing.isClosed()) {
            ensureChunkEntityVaoGetterLocked(existing, sym, cl);
            return existing;
        }
        VanillaChunkEntityAttrib21.SidecarGl gl = resolveChunkEntityGlLocked(cl);
        if (gl == null) {
            return null;
        }
        VanillaChunkEntityAttrib21 created = new VanillaChunkEntityAttrib21(gl, diag);
        this.chunkEntityVaoGetterSymbols = null;
        this.chunkEntityVaoGetterLoader = null;
        ClassLoader bindCl = cl != null ? cl : (chunkEntityGlTestOverride ? MinecraftAdapter21.class.getClassLoader() : null);
        ensureChunkEntityVaoGetterLocked(created, sym, bindCl);
        this.chunkEntityAttrib = created;
        return created;
    }

    private void ensureChunkEntityVaoGetterLocked(
        VanillaChunkEntityAttrib21 mgr, SymbolTable sym, ClassLoader cl
    ) {
        if (mgr == null || sym == null || cl == null) {
            return;
        }
        if (this.chunkEntityVaoGetterSymbols == sym && this.chunkEntityVaoGetterLoader == cl) {
            return;
        }
        MethodHandle vaoGetter = VanillaChunkEntityAttrib21.bindArrayObjectIdGetter(sym, cl, diag);
        if (vaoGetter != null) {
            mgr.setArrayObjectIdGetter(vaoGetter);
        }
        this.chunkEntityVaoGetterSymbols = sym;
        this.chunkEntityVaoGetterLoader = cl;
    }

    private void ensureChunkEntityVaoGetterForOwner(VanillaChunkEntityAttrib21 mgr, Object vertexBuffer) {
        if (mgr == null || vertexBuffer == null) {
            return;
        }
        SymbolTable sym = runtime.symbolTable();
        ClassLoader cl = vertexBuffer.getClass().getClassLoader();
        if (sym == null || cl == null) {
            return;
        }
        if (this.chunkEntityVaoGetterSymbols == sym && this.chunkEntityVaoGetterLoader == cl) {
            return;
        }
        synchronized (chunkEntityLock) {
            if (this.chunkEntityAttrib == mgr && !mgr.isClosed()) {
                ensureChunkEntityVaoGetterLocked(mgr, sym, cl);
            }
        }
    }

    private void syncChunkEntityUploadActiveLocked() {
        VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
        boolean hasLut = this.pendingChunkEntityLut != null && this.pendingChunkEntityLut.length > 0;
        boolean active = mgr != null && !mgr.isClosed()
            && (hasLut
                || this.chunkEntityReleasePending
                || this.chunkEntityHasTrackedOrPending
                || !this.deferredChunkEntityReleases.isEmpty());
        if (MarrowBridge.chunkEntityHook21 == this.chunkEntityHook21) {
            MarrowBridge.setChunkEntityUploadActive(active);
        }
    }

    void applyBlockEntityLutUpdate(int epoch, short[] lut) {
        boolean nonEmpty = (lut != null && lut.length > 0);
        short[] snapshot = nonEmpty ? lut.clone() : null;
        boolean runMaintenanceNow = false;
        boolean runReleaseNow = false;
        synchronized (chunkEntityLock) {
            boolean prevHadLut = (this.pendingChunkEntityLut != null && this.pendingChunkEntityLut.length > 0);
            this.pendingChunkEntityLutEpoch = epoch;
            this.pendingChunkEntityLut = snapshot;
            VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
            if (nonEmpty) {
                if (mgr == null || mgr.isClosed()) {
                    mgr = ensureChunkEntityAttribLocked(resolveActiveClientClassLoader());
                }
                if (mgr != null && !mgr.isClosed()) {
                    mgr.setStateEntityLut(epoch, snapshot);
                    if (prevHadLut) {
                        this.chunkEntityClearPending = true;
                        Thread rt = this.renderThread;
                        if (rt == null || rt == Thread.currentThread()) {
                            runMaintenanceNow = true;
                        }
                    }
                }
            } else if (mgr != null && !mgr.isClosed()) {
                mgr.setStateEntityLut(epoch, null);
                this.chunkEntityReleasePending = true;
                Thread rt = this.renderThread;
                if (rt == null || rt == Thread.currentThread()) {
                    runReleaseNow = true;
                }
            }
            syncChunkEntityUploadActiveLocked();
        }
        if (runReleaseNow) {
            requestReleaseChunkEntitySidecars(false);
        } else if (runMaintenanceNow) {
            flushPendingChunkEntityMaintenance(this.minecraftInstance, false);
        }
    }

    private void enqueueDeferredChunkEntityRelease(Object vertexBuffer) {
        if (vertexBuffer == null) {
            return;
        }
        if (deferredChunkEntityReleaseCount.incrementAndGet() <= MAX_DEFERRED_CHUNK_ENTITY_RELEASES) {
            deferredChunkEntityReleases.offer(vertexBuffer);
        } else {
            deferredChunkEntityReleaseCount.decrementAndGet();
        }
    }

    private void drainDeferredChunkEntityReleasesOnRenderThread(VanillaChunkEntityAttrib21 mgr) {
        Object vb;
        while ((vb = deferredChunkEntityReleases.poll()) != null) {
            deferredChunkEntityReleaseCount.decrementAndGet();
            if (mgr != null && !mgr.isClosed()) {
                try {
                    mgr.release(vb);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    diag.warn("MC_ENTITY_RELEASE_FAIL", "Deferred sidecar release failed: " + t);
                }
            }
        }
    }

    private void flushPendingChunkEntityMaintenance(Object mc, boolean drainStale) {
        if (this.chunkEntityClosePending) {
            requestReleaseChunkEntitySidecars(true);
            return;
        }
        if (this.chunkEntityReleasePending) {
            requestReleaseChunkEntitySidecars(false);
            return;
        }
        VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
        short[] pendingLut = this.pendingChunkEntityLut;
        boolean hasPendingLut = (pendingLut != null && pendingLut.length > 0);
        if (mgr == null || mgr.isClosed()) {
            if (!hasPendingLut) {
                return;
            }
            ClassLoader cl = mc != null ? mc.getClass().getClassLoader() : resolveActiveClientClassLoader();
            if (cl == null && !this.chunkEntityGlTestOverride) {
                return;
            }
            if (!this.chunkEntityGlTestOverride && this.chunkEntityGlProbed && this.chunkEntityGlLoader == cl) {
                return;
            }
            synchronized (chunkEntityLock) {
                short[] lockedLut = this.pendingChunkEntityLut;
                if (lockedLut != null && lockedLut.length > 0) {
                    VanillaChunkEntityAttrib21 created = ensureChunkEntityAttribLocked(cl);
                    if (created != null && !created.isClosed()) {
                        created.setStateEntityLut(this.pendingChunkEntityLutEpoch, lockedLut);
                        syncChunkEntityUploadActiveLocked();
                    }
                }
            }
            return;
        }
        if (this.chunkEntityClearPending) {
            this.chunkEntityClearPending = false;
            try {
                mgr.clearPending();
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.warn("MC_ENTITY_CLEAR_FAIL", "clearPending failed: " + t);
            }
        }
        if (!deferredChunkEntityReleases.isEmpty()) {
            drainDeferredChunkEntityReleasesOnRenderThread(mgr);
        }
        if (drainStale && (this.chunkEntityHasTrackedOrPending || mgr.trackedCount() > 0)) {
            try {
                mgr.drainStaleOwners();
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.warn("MC_ENTITY_DRAIN_FAIL", "drainStaleOwners failed: " + t);
            }
        }
        this.chunkEntityHasTrackedOrPending = (mgr.trackedCount() > 0 || mgr.pendingMeshCount() > 0);
        if (!hasPendingLut && !this.chunkEntityHasTrackedOrPending
                && !this.chunkEntityReleasePending && deferredChunkEntityReleases.isEmpty()) {
            synchronized (chunkEntityLock) {
                syncChunkEntityUploadActiveLocked();
            }
        }
    }

    private void requestReleaseChunkEntitySidecars(boolean closeAndReset) {
        VanillaChunkEntityAttrib21 cur = this.chunkEntityAttrib;
        if (!closeAndReset
                && !this.chunkEntityReleasePending
                && !this.chunkEntityClosePending
                && !this.chunkEntityClearPending
                && (cur == null || (!this.chunkEntityHasTrackedOrPending && deferredChunkEntityReleases.isEmpty()))) {
            return;
        }
        Thread rtThread = this.renderThread;
        boolean onRenderThread = (rtThread == null || rtThread == Thread.currentThread());
        if (!closeAndReset && !onRenderThread) {
            synchronized (chunkEntityLock) {
                this.chunkEntityReleasePending = true;
                syncChunkEntityUploadActiveLocked();
            }
            return;
        }
        synchronized (chunkEntityLock) {
            VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
            if (closeAndReset) {
                this.pendingChunkEntityLut = null;
                this.pendingChunkEntityLutEpoch = 0;
                this.sectionCompilerHandles = null;
                this.chunkEntityVaoGetterSymbols = null;
                this.chunkEntityVaoGetterLoader = null;
                if (!this.chunkEntityGlTestOverride) {
                    this.chunkEntityGl = null;
                    this.chunkEntityGlProbed = false;
                }
                this.chunkEntityGlLoader = null;
            }
            while (deferredChunkEntityReleases.poll() != null) {
                deferredChunkEntityReleaseCount.decrementAndGet();
            }
            if (mgr != null && !mgr.isClosed()) {
                if (closeAndReset) {
                    mgr.setStateEntityLut(0, null);
                    if (onRenderThread) {
                        try {
                            mgr.close();
                        } catch (Throwable t) {
                            if (t instanceof VirtualMachineError) {
                                throw (VirtualMachineError) t;
                            }
                            diag.warn("MC_ENTITY_CLOSE_FAIL", "Failed closing VanillaChunkEntityAttrib21: " + t);
                        }
                    } else {
                        this.chunkEntityClosePending = false;
                    }
                    this.chunkEntityAttrib = null;
                } else {
                    try {
                        mgr.releaseAll();
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        diag.warn("MC_ENTITY_RELEASE_ALL_FAIL", "Failed releasing sidecar VBOs: " + t);
                    }
                }
            } else if (closeAndReset) {
                this.chunkEntityAttrib = null;
            }
            this.chunkEntityReleasePending = false;
            this.chunkEntityClearPending = false;
            if (closeAndReset) {
                this.chunkEntityClosePending = false;
                this.chunkEntityHasTrackedOrPending = false;
                if (MarrowBridge.chunkEntityHook21 == this.chunkEntityHook21) {
                    MarrowBridge.setChunkEntityUploadActive(false);
                }
            } else {
                VanillaChunkEntityAttrib21 after = this.chunkEntityAttrib;
                this.chunkEntityHasTrackedOrPending = (after != null && !after.isClosed()
                    && (after.trackedCount() > 0 || after.pendingMeshCount() > 0));
                syncChunkEntityUploadActiveLocked();
            }
        }
    }

    private Class<?> resolveMappedClassOptional(ClassLoader cl, SymbolTable sym, String mojangInternal) {
        String rt = sym.findClass(mojangInternal);
        if (rt == null || rt.isEmpty()) {
            return null;
        }
        try {
            return Class.forName(rt.replace('/', '.'), false, cl);
        } catch (ClassNotFoundException | LinkageError e) {
            logOnceInfo("MC21_CLASS_MISSING", mojangInternal + " (" + rt + "): " + e);
            return null;
        }
    }

    private SectionCompilerHandles ensureSectionCompilerHandles(Object dispatcher, Object bufferBuilder) {
        SymbolTable sym = runtime.symbolTable();
        ClassLoader cl = dispatcher != null
            ? dispatcher.getClass().getClassLoader()
            : (bufferBuilder != null ? bufferBuilder.getClass().getClassLoader() : null);
        SectionCompilerHandles cur = this.sectionCompilerHandles;
        if (cur != null && cur.symbols == sym && cur.loader == cl) {
            return cur;
        }
        synchronized (chunkEntityLock) {
            cur = this.sectionCompilerHandles;
            if (cur != null && cur.symbols == sym && cur.loader == cl) {
                return cur;
            }
            if (sym == null || cl == null) {
                return cur;
            }
            Class<?> dispCls = resolveMappedClassOptional(cl, sym, Mc21PatchPlan.MOJANG_BLOCK_RENDER_DISPATCHER);
            Class<?> bbCls = resolveMappedClassOptional(cl, sym, Mc21PatchPlan.MOJANG_BUFFER_BUILDER);
            MethodHandle mLiq = adapt(
                bindMethod(cl, sym, Mc21PatchPlan.MOJANG_BLOCK_RENDER_DISPATCHER,
                    "renderLiquid", Mc21PatchPlan.DESC_RENDER_LIQUID, false),
                MT_V_6O);
            MethodHandle mBat = adapt(
                bindMethod(cl, sym, Mc21PatchPlan.MOJANG_BLOCK_RENDER_DISPATCHER,
                    "renderBatched", Mc21PatchPlan.DESC_RENDER_BATCHED, false),
                MT_V_6OZO);
            MethodHandle mBuild = adapt(
                bindMethod(cl, sym, Mc21PatchPlan.MOJANG_BUFFER_BUILDER,
                    "build", Mc21PatchPlan.DESC_BUFFER_BUILDER_BUILD, false),
                MT_O_O);
            MethodHandle gVerts = VanillaChunkEntityAttrib21.bindBufferBuilderVerticesGetter(sym, cl, diag);
            MethodHandle mLegacy = adapt(
                bindMethod(cl, sym, Mc21PatchPlan.MOJANG_FLUID_STATE,
                    "createLegacyBlock", Mc21PatchPlan.DESC_FLUID_CREATE_LEGACY_BLOCK, false),
                MT_O_O);
            MethodHandle mGetId = adapt(
                bindMethod(cl, sym, MOJANG_ID_MAP, "getId", "(Ljava/lang/Object;)I", false),
                MT_I_OO);
            if (mGetId == null) {
                mGetId = adapt(
                    bindMethod(cl, sym, "net/minecraft/core/IdMapper", "getId", "(Ljava/lang/Object;)I", false),
                    MT_I_OO);
            }
            MethodHandle gReg = adapt(
                bindFieldGetter(cl, sym, MOJANG_BLOCK, "BLOCK_STATE_REGISTRY", true),
                MT_O_);
            Object reg = null;
            if (gReg != null) {
                try {
                    reg = gReg.invokeExact();
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                }
            }
            SectionCompilerHandles bound = new SectionCompilerHandles(
                sym, cl, dispCls, bbCls, mLiq, mBat, mBuild, gVerts, mLegacy, mGetId, gReg, reg);
            this.sectionCompilerHandles = bound;
            if (mLiq != null || mBat != null || mBuild != null) {
                MarrowBridge.setSectionCompilerFallback21(new MarrowBridge.SectionCompilerFallback21(
                    dispCls, bbCls, mLiq, mBat, mBuild));
            }
            return bound;
        }
    }

    private int readBufferVerticesSafe(MethodHandle gVerts, Object bufferBuilder) {
        try {
            return (int) gVerts.invokeExact(bufferBuilder);
        } catch (Throwable t) {
            handleInvokeError("BufferBuilder.vertices", t);
            return -1;
        }
    }

    private int resolveBlockStateIdForMcEntity(SectionCompilerHandles h, Object state) throws Throwable {
        if (state == null || h.mIdMapGetId == null) {
            return -1;
        }
        Object reg = h.cachedBlockStateRegistry;
        if (reg == null && h.gBlockStateRegistry != null) {
            reg = h.gBlockStateRegistry.invokeExact();
            if (reg != null) {
                h.cachedBlockStateRegistry = reg;
            }
        }
        if (reg == null) {
            return -1;
        }
        return (int) h.mIdMapGetId.invokeExact(reg, state);
    }

    private void handleSectionRenderLiquid(
        Object dispatcher, Object pos, Object level, Object consumer, Object blockState, Object fluidState
    ) throws Throwable {
        SectionCompilerHandles h = ensureSectionCompilerHandles(dispatcher, consumer);
        if (h == null || h.mRenderLiquid == null) {
            return;
        }
        VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
        if (mgr == null || !mgr.hasActiveLut() || h.gBufferVertices == null || consumer == null
                || (h.bufferBuilderClass != null && !h.bufferBuilderClass.isInstance(consumer))) {
            h.mRenderLiquid.invokeExact(dispatcher, pos, level, consumer, blockState, fluidState);
            return;
        }
        int v0 = readBufferVerticesSafe(h.gBufferVertices, consumer);
        h.mRenderLiquid.invokeExact(dispatcher, pos, level, consumer, blockState, fluidState);
        if (v0 < 0) {
            return;
        }
        try {
            int v1 = (int) h.gBufferVertices.invokeExact(consumer);
            if (v1 > v0) {
                Object targetState = blockState;
                if (fluidState != null && h.mFluidCreateLegacyBlock != null) {
                    Object legacy = h.mFluidCreateLegacyBlock.invokeExact(fluidState);
                    if (legacy != null) {
                        targetState = legacy;
                    }
                }
                int stateId = resolveBlockStateIdForMcEntity(h, targetState);
                mgr.recordVertexSpan(consumer, stateId, v0, v1);
            }
        } catch (Throwable t) {
            handleInvokeError("VanillaChunkEntityAttrib21.renderLiquid", t);
        }
    }

    private void handleSectionRenderBatched(
        Object dispatcher, Object blockState, Object pos, Object level,
        Object poseStack, Object consumer, boolean checkSides, Object random
    ) throws Throwable {
        SectionCompilerHandles h = ensureSectionCompilerHandles(dispatcher, consumer);
        if (h == null || h.mRenderBatched == null) {
            return;
        }
        VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
        if (mgr == null || !mgr.hasActiveLut() || h.gBufferVertices == null || consumer == null
                || (h.bufferBuilderClass != null && !h.bufferBuilderClass.isInstance(consumer))) {
            h.mRenderBatched.invokeExact(
                dispatcher, blockState, pos, level, poseStack, consumer, checkSides, random);
            return;
        }
        int v0 = readBufferVerticesSafe(h.gBufferVertices, consumer);
        h.mRenderBatched.invokeExact(
            dispatcher, blockState, pos, level, poseStack, consumer, checkSides, random);
        if (v0 < 0) {
            return;
        }
        try {
            int v1 = (int) h.gBufferVertices.invokeExact(consumer);
            if (v1 > v0) {
                int stateId = resolveBlockStateIdForMcEntity(h, blockState);
                mgr.recordVertexSpan(consumer, stateId, v0, v1);
            }
        } catch (Throwable t) {
            handleInvokeError("VanillaChunkEntityAttrib21.renderBatched", t);
        }
    }

    private Object handleSectionBuildMesh(Object bufferBuilder) throws Throwable {
        SectionCompilerHandles h = ensureSectionCompilerHandles(null, bufferBuilder);
        if (h == null || h.mBufferBuild == null) {
            VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
            if (mgr != null && bufferBuilder != null) {
                mgr.discardBuilder(bufferBuilder);
            }
            return null;
        }
        Object mesh;
        try {
            mesh = h.mBufferBuild.invokeExact(bufferBuilder);
        } catch (Throwable t) {
            VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
            if (mgr != null && bufferBuilder != null) {
                mgr.discardBuilder(bufferBuilder);
            }
            throw t;
        }
        VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
        if (mgr == null || bufferBuilder == null) {
            return mesh;
        }
        try {
            if (mesh != null && mgr.hasActiveLut()) {
                int totalVerts = (h.gBufferVertices != null
                        && (h.bufferBuilderClass == null || h.bufferBuilderClass.isInstance(bufferBuilder)))
                    ? (int) h.gBufferVertices.invokeExact(bufferBuilder)
                    : -1;
                if (mgr.finishBuilder(bufferBuilder, mesh, totalVerts) > 0) {
                    this.chunkEntityHasTrackedOrPending = true;
                }
            } else {
                mgr.discardBuilder(bufferBuilder);
            }
        } catch (Throwable t) {
            handleInvokeError("VanillaChunkEntityAttrib21.buildMesh", t);
            mgr.discardBuilder(bufferBuilder);
        }
        return mesh;
    }

    private void handleVertexBufferUploadHead(Object vertexBuffer, Object meshData) {
        if (vertexBuffer == null) {
            return;
        }
        Thread rt = this.renderThread;
        if (rt != null && rt != Thread.currentThread()) {
            return;
        }
        if (this.chunkEntityClosePending || this.chunkEntityReleasePending || this.chunkEntityClearPending
                || !deferredChunkEntityReleases.isEmpty()) {
            flushPendingChunkEntityMaintenance(this.minecraftInstance, false);
        }
        VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
        if (mgr == null || mgr.isClosed()) {
            return;
        }
        ensureChunkEntityVaoGetterForOwner(mgr, vertexBuffer);
        mgr.beginUpload(vertexBuffer, meshData);
    }

    private void handleVertexBufferUploadTail(Object vertexBuffer) {
        if (vertexBuffer == null) {
            return;
        }
        Thread rt = this.renderThread;
        if (rt != null && rt != Thread.currentThread()) {
            return;
        }
        VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
        if (mgr == null || mgr.isClosed()) {
            return;
        }
        if (mgr.endUpload(vertexBuffer)) {
            this.chunkEntityHasTrackedOrPending = true;
        } else {
            this.chunkEntityHasTrackedOrPending = (mgr.trackedCount() > 0 || mgr.pendingMeshCount() > 0);
        }
    }

    private void handleVertexBufferClose(Object vertexBuffer) {
        if (vertexBuffer == null) {
            return;
        }
        Thread rt = this.renderThread;
        if (rt != null && rt != Thread.currentThread()) {
            enqueueDeferredChunkEntityRelease(vertexBuffer);
            return;
        }
        VanillaChunkEntityAttrib21 mgr = this.chunkEntityAttrib;
        if (mgr == null || mgr.isClosed()) {
            return;
        }
        mgr.release(vertexBuffer);
        if (mgr.trackedCount() == 0 && !this.chunkEntityReleasePending && deferredChunkEntityReleases.isEmpty()) {
            this.chunkEntityHasTrackedOrPending = (mgr.pendingMeshCount() > 0);
        }
    }

    /** Notification fired after {@code LevelRenderer.setSectionDirty(int, int, int)}. */
    public void onSectionDirty(Object levelRenderer, int sx, int sy, int sz, int versionTag) {
        boolean onRender = Thread.currentThread() == this.renderThread;
        long dirtyStartNs = onRender ? System.nanoTime() : 0L;
        try {
            dirtySectionEvents++;
            boolean vesselOn = VesselPatchHooks.ENABLED;
            boolean wantIngest = vesselOn || (runtime.activeHooksMask() & TERRAIN_INGEST_HOOK_MASK) != 0L;
            if (!markDirtySection(sx, sy, sz)) {
                if (wantIngest) {
                    // Defer duplicate same-tick dirties so post-light-update snapshots are not lost.
                    enqueueIngestRetry(sx, sy, sz);
                }
                return;
            }
            runtime.hostFrame().putInt(HostAbi.HF_CHUNK_DIRTY, 1);
            if (wantIngest) {
                if (onRender && this.slowFrameDirtyNs >= PENDING_INGEST_BUDGET_NS) {
                    if (vesselOn) {
                        OffHeapRegion frame = runtime.hostFrame();
                        runtime.onSectionDirty(frame != null ? frame.getInt(HostAbi.HF_DIMENSION_ID) : 0, sx, sy, sz);
                    }
                    enqueueIngestRetry(sx, sy, sz);
                } else if (!ingestDirtySection(levelRenderer, sx, sy, sz, vesselOn)) {
                    enqueueIngestRetry(sx, sy, sz);
                }
            }
        } finally {
            if (onRender) {
                long dirtyElapsed = System.nanoTime() - dirtyStartNs;
                if (dirtyElapsed > 0L) {
                    this.slowFrameDirtyNs += dirtyElapsed;
                    if (this.inOnTick) {
                        this.slowFrameTickNestedNs += dirtyElapsed;
                    }
                }
            }
        }
    }

    private void resetDirtySectionDedup() {
        synchronized (dirtyDedupKeys) {
            if (dirtyDedupCount != 0) {
                Arrays.fill(dirtyDedupKeys, DIRTY_DEDUP_EMPTY);
                dirtyDedupCount = 0;
            }
        }
    }

    private static long packDirtySectionKey(int sx, int sy, int sz) {
        if (sx < -(1 << 21) || sx >= (1 << 21)
            || sz < -(1 << 21) || sz >= (1 << 21)
            || sy < -(1 << 18) || sy >= (1 << 18)) {
            return DIRTY_DEDUP_EMPTY;
        }
        // 22 + 22 + 19 = 63 bits with bit 63 always clear, so DIRTY_DEDUP_EMPTY is never collided with.
        return (((long) sx & 0x3FFFFFL) << 41)
            | (((long) sz & 0x3FFFFFL) << 19)
            | ((long) sy & 0x7FFFFL);
    }

    private static int unpackDirtySx(long key) {
        int v = (int) ((key >>> 41) & 0x3FFFFFL);
        return (v << 10) >> 10;
    }

    private static int unpackDirtySz(long key) {
        int v = (int) ((key >>> 19) & 0x3FFFFFL);
        return (v << 10) >> 10;
    }

    private static int unpackDirtySy(long key) {
        int v = (int) (key & 0x7FFFFL);
        return (v << 13) >> 13;
    }

    private void enqueueIngestRetry(int sx, int sy, int sz) {
        long key = packDirtySectionKey(sx, sy, sz);
        if (key == DIRTY_DEDUP_EMPTY) {
            return;
        }
        synchronized (pendingIngestRetry) {
            if (pendingIngestRetry.size() < PENDING_INGEST_RETRY_MAX) {
                pendingIngestRetry.add(Long.valueOf(key));
                pendingIngestRetryNonEmpty = true;
            }
        }
    }

    private void clearPendingIngestRetry() {
        synchronized (pendingIngestRetry) {
            pendingIngestRetry.clear();
            pendingIngestRetryNonEmpty = false;
        }
    }

    private void clearIngestRetryColumn(int cx, int cz) {
        if (!pendingIngestRetryNonEmpty) {
            return;
        }
        synchronized (pendingIngestRetry) {
            Iterator<Long> it = pendingIngestRetry.iterator();
            while (it.hasNext()) {
                long k = it.next().longValue();
                if (unpackDirtySx(k) == cx && unpackDirtySz(k) == cz) {
                    it.remove();
                }
            }
            pendingIngestRetryNonEmpty = !pendingIngestRetry.isEmpty();
        }
    }

    private static long packLightRetryState(int attempt, long dueTick) {
        long clampedTick = dueTick < 0L ? 0L : (dueTick & 0x00FF_FFFF_FFFF_FFFFL);
        return ((long) (attempt & 0xFF) << 56) | clampedTick;
    }

    private static int unpackLightRetryAttempt(long packed) {
        return (int) ((packed >>> 56) & 0xFFL);
    }

    private static long unpackLightRetryDueTick(long packed) {
        return packed & 0x00FF_FFFF_FFFF_FFFFL;
    }

    /**
     * Returns {@code true} when a section's light layer warrants a delayed retry. Deep underground
     * Overworld sections ({@code sy < 0}) legitimately omit sky {@code DataLayer}s, while
     * {@code sy >= 0} retry when the {@code DataLayer} is {@code null}. Empty homogenous-zero sky
     * {@code DataLayer}s ({@link #LIGHT_LAYER_EMPTY}) retry only at {@code sy >= 3} when the chunk
     * is not marked {@code isLightCorrect()}. Present (allocated or non-zero) layers never retry.
     */
    static boolean shouldRetrySectionLight(int dim, int sy, int skyState, int blkState) {
        return shouldRetrySectionLight(dim, sy, skyState, blkState, false);
    }

    static boolean shouldRetrySectionLight(int dim, int sy, int skyState, int blkState, boolean lightCorrect) {
        if (dim == 0) {
            if (skyState == LIGHT_LAYER_MISSING) {
                return sy >= OVERWORLD_SKY_RETRY_MIN_SECTION_Y;
            }
            if (skyState == LIGHT_LAYER_EMPTY) {
                return !lightCorrect && sy >= OVERWORLD_SKY_EMPTY_RETRY_MIN_SECTION_Y;
            }
            return false;
        }
        return blkState == LIGHT_LAYER_MISSING && skyState != LIGHT_LAYER_PRESENT;
    }

    private static boolean readChunkLightCorrect(Handles hnd, Object chunk) {
        if (hnd == null || chunk == null || hnd.mChunkIsLightCorrect == null) {
            return false;
        }
        try {
            return (boolean) hnd.mChunkIsLightCorrect.invoke(chunk);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    private void scheduleLightRetryIfAbsent(int sx, int sy, int sz) {
        long key = packDirtySectionKey(sx, sy, sz);
        if (key == DIRTY_DEDUP_EMPTY) {
            return;
        }
        long due = runtime.clientTickCount() + LIGHT_RETRY_DELAY_TICKS[0];
        Long boxedKey = Long.valueOf(key);
        synchronized (pendingLightRetry) {
            if (!pendingLightRetry.containsKey(boxedKey) && pendingLightRetry.size() < PENDING_LIGHT_RETRY_MAX) {
                pendingLightRetry.put(boxedKey, Long.valueOf(packLightRetryState(0, due)));
                pendingLightRetryNonEmpty = true;
            }
        }
    }

    private void clearLightRetry(int sx, int sy, int sz) {
        if (!pendingLightRetryNonEmpty) {
            return;
        }
        long key = packDirtySectionKey(sx, sy, sz);
        if (key == DIRTY_DEDUP_EMPTY) {
            return;
        }
        synchronized (pendingLightRetry) {
            if (pendingLightRetry.remove(Long.valueOf(key)) != null) {
                pendingLightRetryNonEmpty = !pendingLightRetry.isEmpty();
            }
        }
    }

    private void clearLightRetryColumn(int cx, int cz) {
        if (!pendingLightRetryNonEmpty) {
            return;
        }
        synchronized (pendingLightRetry) {
            Iterator<Long> it = pendingLightRetry.keySet().iterator();
            while (it.hasNext()) {
                long k = it.next().longValue();
                if (unpackDirtySx(k) == cx && unpackDirtySz(k) == cz) {
                    it.remove();
                }
            }
            pendingLightRetryNonEmpty = !pendingLightRetry.isEmpty();
        }
    }

    private void clearPendingLightRetry() {
        synchronized (pendingLightRetry) {
            pendingLightRetry.clear();
            pendingLightRetryNonEmpty = false;
        }
    }

    private void flushPendingLightRetry(Object mc, int budget) {
        if (!pendingLightRetryNonEmpty || budget <= 0 || runtime.isShutdown()) {
            return;
        }
        if (!VesselPatchHooks.ENABLED && (runtime.activeHooksMask() & TERRAIN_INGEST_HOOK_MASK) == 0L) {
            return;
        }
        long lightStartNs = System.nanoTime();
        try {
        long nowTick = runtime.clientTickCount();
        long[] dueKeys = null;
        int[] dueAttempts = null;
        int count = 0;
        synchronized (pendingLightRetry) {
            if (pendingLightRetry.isEmpty()) {
                pendingLightRetryNonEmpty = false;
                return;
            }
            int cap = Math.min(budget, pendingLightRetry.size());
            Iterator<Map.Entry<Long, Long>> it = pendingLightRetry.entrySet().iterator();
            while (count < cap && it.hasNext()) {
                Map.Entry<Long, Long> entry = it.next();
                long st = entry.getValue().longValue();
                if (unpackLightRetryDueTick(st) <= nowTick) {
                    if (dueKeys == null) {
                        dueKeys = new long[cap];
                        dueAttempts = new int[cap];
                    }
                    dueKeys[count] = entry.getKey().longValue();
                    dueAttempts[count] = unpackLightRetryAttempt(st);
                    count++;
                    it.remove();
                }
            }
            pendingLightRetryNonEmpty = !pendingLightRetry.isEmpty();
        }
        if (count == 0) {
            return;
        }
        Object activeMc = mc != null ? mc : minecraftInstance;
        Handles hnd = ensureHandles(activeMc);
        if (hnd == null || activeMc == null || hnd.gMcLevel == null || hnd.mChunkGetSections == null) {
            return;
        }
        try {
            Object level = hnd.gMcLevel.invoke(activeMc);
            if (level == null) {
                return;
            }
            int dim = readDimensionId(hnd, level);
            Object lightEngine = hnd.mLevelGetLightEngine != null ? hnd.mLevelGetLightEngine.invoke(level) : null;
            Object skyListener = (lightEngine != null && hnd.mLightGetLayerListener != null && hnd.gLightLayerSky != null)
                ? hnd.mLightGetLayerListener.invoke(lightEngine, hnd.gLightLayerSky.invoke()) : null;
            Object blkListener = (lightEngine != null && hnd.mLightGetLayerListener != null && hnd.gLightLayerBlock != null)
                ? hnd.mLightGetLayerListener.invoke(lightEngine, hnd.gLightLayerBlock.invoke()) : null;
            if (skyListener == null && blkListener == null) {
                return;
            }
            int lastCx = Integer.MIN_VALUE;
            int lastCz = Integer.MIN_VALUE;
            Object lastChunk = null;
            Object[] lastSections = null;
            int lastMinSection = 0;
            boolean lastLightCorrect = false;
            for (int i = 0; i < count; i++) {
                long key = dueKeys[i];
                int sx = unpackDirtySx(key);
                int sy = unpackDirtySy(key);
                int sz = unpackDirtySz(key);
                int attempt = dueAttempts[i];
                if (sx != lastCx || sz != lastCz) {
                    lastCx = sx;
                    lastCz = sz;
                    lastChunk = getChunkNow(hnd, level, sx, sz);
                    lastSections = null;
                    lastLightCorrect = false;
                    if (lastChunk != null) {
                        lastLightCorrect = readChunkLightCorrect(hnd, lastChunk);
                        Object sectionsObj = hnd.mChunkGetSections.invoke(lastChunk);
                        if (sectionsObj instanceof Object[]) {
                            lastSections = (Object[]) sectionsObj;
                            lastMinSection = readMinSection(hnd, lastChunk, level, lastSections.length);
                        }
                    }
                }
                if (lastSections == null) {
                    continue;
                }
                int idx = sy - lastMinSection;
                if (idx < 0 || idx >= lastSections.length) {
                    continue;
                }
                Object section = lastSections[idx];
                if (section == null) {
                    continue;
                }
                Object sectionPos = hnd.mSectionPosOf3 != null ? hnd.mSectionPosOf3.invoke(sx, sy, sz) : null;
                boolean stillMissing;
                synchronized (chunkIngestLock) {
                    readDataLayer(hnd, skyListener, sectionPos, lightFillScratch);
                    int skyState = lightFillScratch[1];
                    readDataLayer(hnd, blkListener, sectionPos, lightFillScratch);
                    int blkState = lightFillScratch[1];
                    stillMissing = shouldRetrySectionLight(dim, sy, skyState, blkState, lastLightCorrect);
                }
                if (!stillMissing) {
                    if (!ingestSection(hnd, dim, sx, sy, sz, section, skyListener, blkListener, true, false, lastLightCorrect)) {
                        enqueueIngestRetry(sx, sy, sz);
                    }
                } else if (attempt + 1 < LIGHT_RETRY_DELAY_TICKS.length) {
                    int nextAttempt = attempt + 1;
                    long nextDue = nowTick + LIGHT_RETRY_DELAY_TICKS[nextAttempt];
                    Long boxedKey = Long.valueOf(key);
                    synchronized (pendingLightRetry) {
                        if (!pendingLightRetry.containsKey(boxedKey) && pendingLightRetry.size() < PENDING_LIGHT_RETRY_MAX) {
                            pendingLightRetry.put(boxedKey, Long.valueOf(packLightRetryState(nextAttempt, nextDue)));
                            pendingLightRetryNonEmpty = true;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_LIGHT_RETRY_ERR", "flushPendingLightRetry failed: " + t.getMessage());
        }
        } finally {
            long lightElapsed = System.nanoTime() - lightStartNs;
            if (lightElapsed > 0L && Thread.currentThread() == this.renderThread) {
                this.slowFrameLightNs += lightElapsed;
                if (this.inOnTick) {
                    this.slowFrameTickNestedNs += lightElapsed;
                }
            }
        }
    }

    private void flushPendingIngestRetry(int budget) {
        if (!pendingIngestRetryNonEmpty || budget <= 0 || runtime.isShutdown()) {
            return;
        }
        if (!VesselPatchHooks.ENABLED && (runtime.activeHooksMask() & TERRAIN_INGEST_HOOK_MASK) == 0L) {
            return;
        }
        long ingestStartNs = System.nanoTime();
        try {
        int camCx = 0;
        int camCy = 4;
        int camCz = 0;
        if (hasLastCamPos) {
            camCx = ((int) Math.floor(lastCamX)) >> 4;
            camCy = ((int) Math.floor(lastCamY)) >> 4;
            camCz = ((int) Math.floor(lastCamZ)) >> 4;
        } else {
            OffHeapRegion frame = runtime.hostFrame();
            if (frame != null && frame.address() != 0L) {
                camCx = frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS) >> 4;
                camCy = frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L) >> 4;
                camCz = frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 8L) >> 4;
            }
        }
        final long[] batch;
        final int count;
        synchronized (pendingIngestRetry) {
            if (pendingIngestRetry.isEmpty()) {
                pendingIngestRetryNonEmpty = false;
                return;
            }
            int take = Math.min(budget, pendingIngestRetry.size());
            batch = WorldLoadAccel.selectClosestSectionKeys(pendingIngestRetry, camCx, camCy, camCz, take);
            count = batch.length;
            for (int k = 0; k < count; k++) {
                pendingIngestRetry.remove(Long.valueOf(batch[k]));
            }
            pendingIngestRetryNonEmpty = !pendingIngestRetry.isEmpty();
        }
        int processed = WorldLoadAccel.drainOrderedBudgeted(
            batch,
            count,
            Math.min(PENDING_INGEST_MIN_PER_DRAIN, count),
            PENDING_INGEST_BUDGET_NS,
            System::nanoTime,
            new WorldLoadAccel.SectionKeyConsumer() {
                @Override
                public boolean accept(long key) {
                    return ingestDirtySection(
                        null, unpackDirtySx(key), unpackDirtySy(key), unpackDirtySz(key), false, false
                    );
                }
            }
        );
        if (processed < count) {
            synchronized (pendingIngestRetry) {
                for (int i = processed; i < count; i++) {
                    if (pendingIngestRetry.size() < PENDING_INGEST_RETRY_MAX) {
                        pendingIngestRetry.add(Long.valueOf(batch[i]));
                    }
                }
                pendingIngestRetryNonEmpty = !pendingIngestRetry.isEmpty();
            }
        }
        } finally {
            long ingestElapsed = System.nanoTime() - ingestStartNs;
            if (ingestElapsed > 0L && Thread.currentThread() == this.renderThread) {
                this.slowFrameIngestNs += ingestElapsed;
                if (this.inOnTick) {
                    this.slowFrameTickNestedNs += ingestElapsed;
                }
            }
        }
    }

    private boolean markDirtySection(int sx, int sy, int sz) {
        long key = packDirtySectionKey(sx, sy, sz);
        if (key == DIRTY_DEDUP_EMPTY) {
            return true;
        }
        long h = key * 0x9E3779B97F4A7C15L;
        h ^= h >>> 30;
        h *= 0xBF58476D1CE4E5B9L;
        int slot = ((int) (h ^ (h >>> 27))) & DIRTY_DEDUP_MASK;
        synchronized (dirtyDedupKeys) {
            for (int probe = 0; probe < DIRTY_DEDUP_SIZE; probe++) {
                long cur = dirtyDedupKeys[slot];
                if (cur == key) {
                    return false;
                }
                if (cur == DIRTY_DEDUP_EMPTY) {
                    if (dirtyDedupCount < DIRTY_DEDUP_MAX_LOAD) {
                        dirtyDedupKeys[slot] = key;
                        dirtyDedupCount++;
                    }
                    return true;
                }
                slot = (slot + 1) & DIRTY_DEDUP_MASK;
            }
        }
        return true;
    }

    /** Applies {@link MarrowBridge#fogOverrideRgba} to {@code FogRenderer}'s RGB channels and {@code RenderSystem.clearColor}. */
    public void applyFogOverride(int rgba) {
        if ((rgba & 0xFF) == 0) {
            return;
        }
        Handles hnd = ensureHandles(minecraftInstance);
        if (hnd == null || hnd.gFogRed == null || hnd.gFogGreen == null || hnd.gFogBlue == null
            || hnd.sFogRed == null || hnd.sFogGreen == null || hnd.sFogBlue == null) {
            return;
        }
        try {
            float r = MarrowBridge.blendFog((float) hnd.gFogRed.invoke(), rgba, 24);
            float g = MarrowBridge.blendFog((float) hnd.gFogGreen.invoke(), rgba, 16);
            float b = MarrowBridge.blendFog((float) hnd.gFogBlue.invoke(), rgba, 8);
            hnd.sFogRed.invoke(r);
            hnd.sFogGreen.invoke(g);
            hnd.sFogBlue.invoke(b);
            if (hnd.mRsClearColor != null) {
                hnd.mRsClearColor.invoke(r, g, b, 0.0f);
            }
        } catch (Throwable t) {
            handleInvokeError("FogRenderer.applyFogOverride", t);
        }
    }

    // -------------------------------------------------------------------------
    // Input hooks (EV_KEY, EV_CHAR, EV_MOUSE_BTN, EV_SCROLL)
    // -------------------------------------------------------------------------

    private boolean isForeignWindow(long window) {
        long active = this.windowHandle;
        return window != 0L && active != 0L && window != active;
    }

    /** Handles {@code KeyboardHandler.keyPress(long, int, int, int, int)}. Returns {@code true} to veto vanilla. */
    public boolean onKey(long window, int key, int scancode, int action, int mods) {
        if (dispatchingSyntheticKey || isForeignWindow(window)) {
            return false;
        }
        boolean vanillaOpen = clearMarrowScreenIfVanillaOpen();
        boolean wasOpen = marrowScreenOpen;
        InputDpiNormalizer norm = runtime.inputNormalizer();
        norm.setKeyModsMask(mods);
        if (key >= 0 && key < HostAbi.KEY_COUNT) {
            int wordIdx = key >>> 6;
            long bit = 1L << (key & 63);
            if (action == InputDpiNormalizer.KEY_ACTION_PRESS
                || action == InputDpiNormalizer.KEY_ACTION_REPEAT) {
                prevKeys[wordIdx] |= bit;
            } else {
                prevKeys[wordIdx] &= ~bit;
            }
            runtime.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) wordIdx * 8L, prevKeys[wordIdx]);
        }
        if (InputDpiNormalizer.encodeKeyEvent(key, action, scancode, mods, clientEventScratch, 0)) {
            runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        }
        runtime.hostFrame().putByte(HostAbi.HF_KEY_MODS_MASK, (byte) norm.getKeyModsMask());
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        if (out != 0) {
            runtime.syncClientOutputs(out);
            applyClientControlOutputs(minecraftInstance, out);
        }
        boolean cancel = (out & HostAbi.OUT_CANCEL_EVENT) != 0;
        boolean vanillaAfter = clearMarrowScreenIfVanillaOpen();
        boolean screenOpen = (wasOpen || marrowScreenOpen) && !vanillaOpen && !vanillaAfter;
        if (key == InputDpiNormalizer.KEY_ESCAPE) {
            if (action == InputDpiNormalizer.KEY_ACTION_RELEASE) {
                norm.onEscapeKeyEvent(action);
                return cancel;
            }
            if (action == InputDpiNormalizer.KEY_ACTION_PRESS && screenOpen && !cancel) {
                norm.onEscapeKeyEvent(action);
                if (marrowScreenOpen) {
                    onOpenScreen(0, 0, 0, 0L, false);
                }
                return true;
            }
            if (cancel || (marrowScreenOpen && !vanillaOpen && !vanillaAfter)) {
                norm.onEscapeKeyEvent(action);
                return true;
            }
            return norm.shouldSuppressVanillaEscape(action);
        }
        return cancel || (screenOpen && action != InputDpiNormalizer.KEY_ACTION_RELEASE);
    }

    /** Handles {@code KeyboardHandler.charTyped(long, int, int)}. Returns {@code true} to veto vanilla. */
    public boolean onChar(long window, int codepoint, int mods) {
        if (isForeignWindow(window)) {
            return false;
        }
        boolean vanillaOpen = clearMarrowScreenIfVanillaOpen();
        boolean wasOpen = marrowScreenOpen;
        InputDpiNormalizer norm = runtime.inputNormalizer();
        norm.setKeyModsMask(mods);
        if (!InputDpiNormalizer.encodeCharEvent(codepoint, mods, clientEventScratch, 0)) {
            return false;
        }
        runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        if (out != 0) {
            runtime.syncClientOutputs(out);
            applyClientControlOutputs(minecraftInstance, out);
        }
        boolean vanillaAfter = clearMarrowScreenIfVanillaOpen();
        return ((out & HostAbi.OUT_CANCEL_EVENT) != 0) || ((wasOpen || marrowScreenOpen) && !vanillaOpen && !vanillaAfter);
    }

    /** Handles {@code MouseHandler.onMove(long, double, double)}. */
    public void onMouseMove(long window, double xpos, double ypos) {
        if (HostWorldActions.isCurrentThreadDispatchingSyntheticMouse() || isForeignWindow(window)) {
            return;
        }
        InputDpiNormalizer.MousePos pos = runtime.inputNormalizer().updateGlfwMouse(xpos, ypos);
        OffHeapRegion frame = runtime.hostFrame();
        frame.putFloat(HostAbi.HF_MOUSE_X, pos.x);
        frame.putFloat(HostAbi.HF_MOUSE_Y, pos.y);
        ensureCursorReleasedWhileScreenOpen();
    }

    /** Handles {@code MouseHandler.onPress(long, int, int, int)}. Returns {@code true} to veto vanilla. */
    public boolean onMouseButton(long window, int button, int action, int mods) {
        if (HostWorldActions.isCurrentThreadDispatchingSyntheticMouse() || isForeignWindow(window)) {
            return false;
        }
        boolean vanillaOpen = clearMarrowScreenIfVanillaOpen();
        boolean wasOpen = marrowScreenOpen;
        if (!vanillaOpen) {
            this.cancelledVanillaMouseMask = 0;
        }
        InputDpiNormalizer norm = runtime.inputNormalizer();
        norm.setKeyModsMask(mods);
        if (button >= 0 && button <= MAX_TRACKED_MOUSE_BUTTON) {
            if (action == InputDpiNormalizer.KEY_ACTION_PRESS) {
                mouseButtonsMask |= (1 << button);
            } else if (action == InputDpiNormalizer.KEY_ACTION_RELEASE) {
                mouseButtonsMask &= ~(1 << button);
            }
            runtime.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, mouseButtonsMask);
        }
        if (InputDpiNormalizer.encodeMouseButtonEvent(button, action, mods, clientEventScratch, 0)) {
            runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        }
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        if (out != 0) {
            runtime.syncClientOutputs(out);
            applyClientControlOutputs(minecraftInstance, out);
        }
        boolean cancel = (out & HostAbi.OUT_CANCEL_EVENT) != 0;
        boolean vanillaAfter = clearMarrowScreenIfVanillaOpen();
        if (button >= 0 && button <= MAX_TRACKED_MOUSE_BUTTON) {
            int bit = 1 << button;
            if (action == InputDpiNormalizer.KEY_ACTION_PRESS) {
                if (cancel && (vanillaOpen || vanillaAfter)) {
                    this.cancelledVanillaMouseMask |= bit;
                } else {
                    this.cancelledVanillaMouseMask &= ~bit;
                }
            } else if (action == InputDpiNormalizer.KEY_ACTION_RELEASE) {
                boolean wasCancelledPress = (this.cancelledVanillaMouseMask & bit) != 0;
                this.cancelledVanillaMouseMask &= ~bit;
                if (wasCancelledPress && (vanillaOpen || vanillaAfter)) {
                    return true;
                }
            }
        }
        return cancel
            || ((wasOpen || marrowScreenOpen) && !vanillaAfter
                && action != InputDpiNormalizer.KEY_ACTION_RELEASE);
    }

    /** Handles {@code MouseHandler.onScroll(long, double, double)}. Returns {@code true} to veto vanilla. */
    public boolean onScroll(long window, double dx, double dy) {
        if (isForeignWindow(window)) {
            return false;
        }
        boolean vanillaOpen = clearMarrowScreenIfVanillaOpen();
        boolean wasOpen = marrowScreenOpen;
        int mods = runtime.inputNormalizer().getKeyModsMask();
        if (!InputDpiNormalizer.encodeScrollEvent((float) dx, (float) dy, mods, clientEventScratch, 0)) {
            return false;
        }
        runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        if (out != 0) {
            runtime.syncClientOutputs(out);
            applyClientControlOutputs(minecraftInstance, out);
        }
        boolean vanillaAfter = clearMarrowScreenIfVanillaOpen();
        return ((out & HostAbi.OUT_CANCEL_EVENT) != 0) || ((wasOpen || marrowScreenOpen) && !vanillaOpen && !vanillaAfter);
    }

    // -------------------------------------------------------------------------
    // Server lifecycle, multi-player PlayerInvSync, networking, world events
    // -------------------------------------------------------------------------

    private void clearPendingDrops() {
        hasPendingDrops = false;
        HostWorldActions hwa = this.worldActions;
        if (hwa != null) {
            hwa.onWorldUnload();
        }
    }

    @Override
    public void onServerTick(Object server) {
        WorldEventGate gate = runtime.worldEventGate();
        while (gate.isInPlayerDestroy()) {
            diag.warn("AD21_DESTROY_DEPTH_RECOVER", "Draining unbalanced WorldEventGate destroyDepth at tick boundary");
            gate.exitPlayerDestroy();
        }
        ensureServerRuntimeInit();
        if (server != null) {
            Object prev = this.serverInstance;
            if (prev != null && prev != server) {
                clearPendingDrops();
            }
            this.serverInstance = server;
            Handles hnd = ensureHandles(server);
            if (hnd != null) {
                syncAllPlayers(hnd, server);
            }
            HostWorldActions hwa = this.worldActions;
            if (hwa != null) {
                if (hasPendingDrops) {
                    hwa.flushPendingDrops(server);
                    hasPendingDrops = hwa.pendingDropCount() > 0;
                }
                hwa.flushPendingChunkForces(server);
            }
            pollMirroredVanillaContainers(server);
        }
        runtime.onServerTick(server);
    }

    @Override
    public synchronized void onRegisterContent(int tag) {
        runtime.setSoundPlayer(soundPlayer);
        ClassLoader regCl = null;
        if (!contentRegistered) {
            regCl = resolveGameClassLoader();
            if (regCl != null) {
                ensureHandlesForLoader(regCl);
            }
            if (registerClotContent(regCl)) {
                contentRegistered = true;
            }
        }
        if (runtime.isDedicatedServer()) {
            ensureServerRuntimeInit();
        }
        runtime.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT);
        if (creativeTabsDirty) {
            populateCreativeTabs(regCl != null ? regCl : resolveGameClassLoader());
        }
        Object activeMc = this.minecraftInstance;
        if (activeMc != null && !runtime.isDedicatedServer()) {
            ClassLoader useCl = regCl != null ? regCl : resolveGameClassLoader();
            maybeRegisterKeybinds(handles != null ? handles : ensureHandles(activeMc), activeMc, useCl);
            maybeRegisterBlockColors(activeMc, useCl);
            publishBlockStateRegistryIfNeeded(useCl);
        }
    }

    @Override
    public void onBeforeWorldLoad(Object server, int versionTag) {
        Object prevServer = this.serverInstance;
        if (server != null) {
            if (prevServer != null && prevServer != server) {
                clearPendingDrops();
                clearComponentCaches();
                playersById.clear();
                runtime.playerInvSync().clearAll();
                if (!runtime.isShutdown()) {
                    publishPrimaryPlayerInv(runtime.playerInvSync(), 0L, true);
                    OffHeapRegion frame = runtime.hostFrame();
                    if (frame != null && frame.address() != 0L) {
                        frame.putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, 0L);
                    }
                }
                runtime.onServerStop();
            }
            this.serverInstance = server;
        }
        standingChunkIngestedThisWorld = false;
        firstWorldFrameMarkedThisWorld = false;
        lastWasReceivingScreen = false;
        receivingScreenTicks = 0;
        hasLastCamPos = false;
        clearPendingIngestRetry();
        clearPendingLightRetry();
        runtime.worldLoadPhases().ensureWorldLoadStarted();
        runtime.worldLoadPhases().markOnce(WorldLoadAccel.PHASE_RESOURCES_READY);
        runtime.onBeforeWorldLoad();
        if (!runtime.isDedicatedServer()) {
            clearMarrowScreenOnWorldBoundary();
        }
    }

    @Override
    public void onWorldEvent(int hookBitIdx, Object server, int tag) {
        ensureServerRuntimeInit();
        if (server != null && this.serverInstance != server) {
            this.serverInstance = server;
        }
        Object srv = server != null ? server : this.serverInstance;
        if (hookBitIdx == HOOK_BIT_WORLD_LOAD) {
            if (!runtime.isDedicatedServer()) {
                clearMarrowScreenOnWorldBoundary();
            }
            requestDestroyShadowResources(false);
            requestReleaseChunkEntitySidecars(false);
            Path prevWorldDir = runtime.worldDir();
            Path worldDir = resolveWorldRoot(srv);
            if (worldDir != null && prevWorldDir != null && !worldDir.equals(prevWorldDir)) {
                clearPendingDrops();
            }
            if (worldDir != null) {
                runtime.onWorldLoad(worldDir);
            } else {
                runtime.onWorldLoad(server);
            }
            runtime.worldLoadPhases().ensureWorldLoadStarted();
            runtime.worldLoadPhases().markOnce(WorldLoadAccel.PHASE_RESOURCES_READY);
            ClassLoader wlCl = srv != null ? srv.getClass().getClassLoader() : resolveGameClassLoader();
            publishVanillaRegistryCatalogIfNeeded(wlCl, true);
            publishVanillaRecipesAndTagsIfNeeded(srv);
            if (!runtime.isDedicatedServer()) {
                publishBlockStateRegistryIfNeeded(wlCl);
            }
        } else if (hookBitIdx == HOOK_BIT_WORLD_SAVE) {
            Path worldDir = resolveWorldRoot(srv);
            if (worldDir != null) {
                if (!worldDir.equals(runtime.worldDir()) && runtime.backend().isBound()) {
                    runtime.backend().setConfig(0L, "world_dir", worldDir.toString());
                }
                runtime.onWorldSave(worldDir);
            } else {
                runtime.onWorldSave();
            }
        } else {
            runtime.dispatchIfActive(1L << (hookBitIdx & 63));
        }
    }

    private Path resolveWorldRoot(Object server) {
        if (server == null) {
            return null;
        }
        Handles hnd = ensureHandles(server);
        if (hnd == null) {
            return null;
        }
        try {
            if (hnd.mSrvGetWorldPath != null && hnd.gLevelResourceRoot != null) {
                Object root = hnd.gLevelResourceRoot.invoke();
                if (root != null) {
                    Object p = hnd.mSrvGetWorldPath.invoke(server, root);
                    if (p instanceof Path) {
                        return ((Path) p).toAbsolutePath().normalize();
                    }
                }
            }
            if (hnd.gSrvStorageSource != null) {
                Object storage = hnd.gSrvStorageSource.invoke(server);
                if (storage != null) {
                    if (hnd.mStorageGetLevelPath != null && hnd.gLevelResourceRoot != null) {
                        Object root = hnd.gLevelResourceRoot.invoke();
                        if (root != null) {
                            Object p = hnd.mStorageGetLevelPath.invoke(storage, root);
                            if (p instanceof Path) {
                                return ((Path) p).toAbsolutePath().normalize();
                            }
                        }
                    }
                    if (hnd.gStorageLevelDirectory != null) {
                        Object levelDir = hnd.gStorageLevelDirectory.invoke(storage);
                        if (levelDir != null) {
                            Object p = hnd.mLevelDirPath != null
                                ? hnd.mLevelDirPath.invoke(levelDir)
                                : (hnd.gLevelDirPath != null ? hnd.gLevelDirPath.invoke(levelDir) : null);
                            if (p instanceof Path) {
                                return ((Path) p).toAbsolutePath().normalize();
                            }
                        }
                    }
                }
            }
            logOnceInfo("MC21_WORLD_DIR_UNAVAILABLE", "Could not resolve world directory from " + server.getClass().getName());
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_WORLD_DIR_ERR", "Failed resolving world directory: " + t.getMessage());
        }
        return null;
    }

    @Override
    public void onChunkEvent(int kind, Object level, Object chunkOrPos, int tag) {
        boolean onRender = Thread.currentThread() == this.renderThread;
        long chunkStartNs = onRender ? System.nanoTime() : 0L;
        long excludedMmdl2Ns = 0L;
        try {
        Handles hnd = ensureHandles(level != null ? level : chunkOrPos);
        int cx = 0;
        int cz = 0;
        int dim = 0;
        if (level == null && chunkOrPos != null && hnd != null && hnd.mChunkGetLevel != null
            && (hnd.clsChunkPos == null || !hnd.clsChunkPos.isInstance(chunkOrPos))
            && hnd.mChunkGetLevel.type().parameterType(0).isInstance(chunkOrPos)) {
            try {
                level = hnd.mChunkGetLevel.invoke(chunkOrPos);
            } catch (Throwable t) {
                handleInvokeError("LevelChunk.getLevel", t);
            }
        }
        boolean clientSide = isClientSide(hnd, level);
        if (!clientSide && hnd != null && level != null && hnd.clsClientLevel != null && hnd.clsClientLevel.isInstance(level)) {
            clientSide = true;
        }
        boolean terrainDrawActive = runtime.isVesselTerrainDrawActive();
        if (clientSide && !terrainDrawActive && !VesselPatchHooks.ENABLED) {
            return;
        }
        if (hnd != null) {
            dim = readDimensionId(hnd, level);
            Object pos = chunkOrPos;
            if (pos != null && hnd.clsChunkPos != null && !hnd.clsChunkPos.isInstance(pos) && hnd.mChunkGetPos != null) {
                try {
                    pos = hnd.mChunkGetPos.invoke(pos);
                } catch (Throwable t) {
                    handleInvokeError("ChunkAccess.getPos", t);
                    pos = null;
                }
            }
            if (pos != null && hnd.gChunkPosX != null && hnd.gChunkPosZ != null) {
                try {
                    cx = (int) hnd.gChunkPosX.invoke(pos);
                    cz = (int) hnd.gChunkPosZ.invoke(pos);
                } catch (Throwable t) {
                    handleInvokeError("ChunkPos.x/z", t);
                }
            }
            boolean allowIngest = terrainDrawActive && !runtime.isDedicatedServer() && clientSide;
            if (kind == HostAbi.EV_CHUNK_LOAD) {
                if (allowIngest) {
                    if (level != null && level != this.vesselMmdl2BiomeLevel && runtime.isVesselTerrainDrawActive()
                        && resolveBiomeRegistry21(hnd, level) != null) {
                        this.vesselMmdl2BiomeLevel = level;
                        long mStart = onRender ? System.nanoTime() : 0L;
                        exportVesselMmdl2IfReady(level.getClass().getClassLoader(), null);
                        if (onRender) {
                            long mDt = System.nanoTime() - mStart;
                            if (mDt > 0L) {
                                excludedMmdl2Ns += mDt;
                            }
                        }
                    }
                    boolean isStanding = false;
                    int prioritySy = 4;
                    if (hasLastCamPos) {
                        int pCx = ((int) Math.floor(lastCamX)) >> 4;
                        int pCz = ((int) Math.floor(lastCamZ)) >> 4;
                        prioritySy = ((int) Math.floor(lastCamY)) >> 4;
                        isStanding = (cx == pCx && cz == pCz);
                    }
                    if (isStanding) {
                        long deadlineNs = onRender ? (System.nanoTime() + PENDING_INGEST_BUDGET_NS) : 0L;
                        ingestChunk(hnd, level, chunkOrPos, dim, cx, cz, prioritySy, deadlineNs);
                        standingChunkIngestedThisWorld = true;
                    } else {
                        enqueueChunkNonEmptySections(hnd, level, chunkOrPos, cx, cz);
                    }
                }
            } else if (kind == HostAbi.EV_CHUNK_UNLOAD) {
                if (terrainDrawActive || VesselPatchHooks.ENABLED) {
                    runtime.onChunkUnload(dim, cx, cz);
                }
                if (allowIngest) {
                    clearIngestRetryColumn(cx, cz);
                    clearLightRetryColumn(cx, cz);
                    emitUnloadColumn(dim, cx, cz);
                }
            }
        }
        // Filter out client-side chunks before encoding into the single-producer serverEvent ring.
        if (clientSide) {
            return;
        }
        if (kind == HostAbi.EV_CHUNK_LOAD) {
            scanChunkVanillaContainersAdjacentToMods(hnd, level, chunkOrPos, dim, cx, cz);
        } else if (kind == HostAbi.EV_CHUNK_UNLOAD) {
            untrackVanillaContainersInChunk(dim, cx, cz);
        }
        ensureServerRuntimeInit();
        if (!pushServerEvent(kind, 0, cx, cz, dim)) {
            return;
        }
        long bit = kind == HostAbi.EV_CHUNK_LOAD ? HostAbi.HOOK_CHUNK_LOAD : HostAbi.HOOK_CHUNK_UNLOAD;
        runtime.dispatchIfActive(bit);
        } finally {
            if (onRender) {
                long chunkElapsed = System.nanoTime() - chunkStartNs - excludedMmdl2Ns;
                if (chunkElapsed > 0L) {
                    this.slowFrameIngestNs += chunkElapsed;
                    if (this.inOnTick) {
                        this.slowFrameTickNestedNs += chunkElapsed;
                    }
                }
            }
        }
    }

    @Override
    public void onPlayerJoin(Object player) {
        if (player == null) {
            return;
        }
        WorldLoadAccel.markPlayerJoin();
        runtime.worldLoadPhases().markOnce(WorldLoadAccel.PHASE_PLAYER_JOIN);
        ensureServerRuntimeInit();
        Handles hnd = ensureHandles(player);
        long entityId = readEntityId(hnd, player);
        if (entityId != 0L) {
            playersById.put(Long.valueOf(entityId), player);
            if (hnd != null) {
                syncSinglePlayer(hnd, entityId, player);
            } else {
                runtime.playerInvSync().registerPlayer(entityId);
            }
            publishPrimaryPlayerInv(runtime.playerInvSync(), entityId, true);
            pushServerEvent(HostAbi.EV_PLAYER_JOIN, 0, (int) entityId, 0, 0);
        }
        runtime.dispatchIfActive(HostAbi.HOOK_PLAYER_JOIN);
    }

    @Override
    public void onPlayerLeave(Object player) {
        if (player == null) {
            return;
        }
        Handles hnd = ensureHandles(player);
        long entityId = readEntityId(hnd, player);
        if (entityId != 0L) {
            playersById.remove(Long.valueOf(entityId));
            boolean removed = runtime.playerInvSync().removePlayer(entityId);
            publishPrimaryPlayerInv(runtime.playerInvSync(), 0L, removed);
            pushServerEvent(HostAbi.EV_PLAYER_LEAVE, 0, (int) entityId, 0, 0);
        }
        runtime.dispatchIfActive(HostAbi.HOOK_PLAYER_LEAVE);
    }

    @Override
    public void onNetC2S(Object packet) {
        onNetC2SWithListener(null, packet);
    }

    @Override
    public void onNetC2SWithListener(Object listener, Object packet) {
        netC2sCount++;
        lastNetPacket = packet;
        Object seed = packet != null ? packet : listener;
        Handles hnd = seed != null ? ensureHandles(seed) : this.handles;
        Object player = null;
        if (listener != null && hnd != null && hnd.gSgplPlayer != null
                && hnd.gSgplPlayer.type().parameterType(0).isInstance(listener)) {
            try {
                player = hnd.gSgplPlayer.invoke(listener);
            } catch (Throwable t) {
                handleInvokeError("ServerGamePacketListenerImpl.player", t);
            }
        }
        long senderEntityId = player != null ? readEntityId(hnd, player) : 0L;
        if (packet != null) {
            HostNetPayloadBridge bridge = ensureNetPayloadBridge(packet.getClass().getClassLoader());
            HostNetPayloadBridge.DecodedPayload dec = bridge != null ? bridge.unwrapPacket(packet) : null;
            if (dec != null) {
                String channel = dec.channelId();
                byte[] data = dec.data();
                if (VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL.equals(channel)
                        || VanillaJeiTransferBridge.UTILITY_CHANNEL.equals(channel)) {
                    handleJeiCustomPayloadWithSender(player, senderEntityId, player != null, channel, data, 0, data.length);
                } else {
                    runtime.decodeAndEnqueueRemotePayload(false, senderEntityId, channel, data);
                }
                dispatchNetC2sOnServerThread(hnd);
                return;
            }
            if (hnd != null && hnd.mPktCustomPayload != null
                && hnd.mPktCustomPayload.type().parameterType(0).isInstance(packet)
                && hnd.mCustomPayloadType != null && hnd.mCustomPayloadTypeId != null) {
                try {
                    Object payload = hnd.mPktCustomPayload.invoke(packet);
                    if (payload != null) {
                        Object typeObj = hnd.mCustomPayloadType.invoke(payload);
                        Object idObj = typeObj != null ? hnd.mCustomPayloadTypeId.invoke(typeObj) : null;
                        String channel = idObj != null ? idObj.toString() : null;
                        if (VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL.equals(channel)
                            || VanillaJeiTransferBridge.UTILITY_CHANNEL.equals(channel)) {
                            byte[] raw = extractPayloadBytes21(hnd, payload);
                            if (raw != null) {
                                handleJeiCustomPayloadWithSender(player, senderEntityId, player != null, channel, raw, 0, raw.length);
                            }
                        }
                    }
                } catch (Throwable t) {
                    handleInvokeError("onNetC2S.jei", t);
                }
            }
        }
        dispatchNetC2sOnServerThread(hnd);
    }

    private void dispatchNetC2sOnServerThread(Handles hnd) {
        Object srv = hnd != null ? activeServer(hnd) : this.serverInstance;
        if (srv != null && hnd != null && !isSameServerThread(hnd, srv) && srv instanceof Executor) {
            ((Executor) srv).execute(new Runnable() {
                @Override
                public void run() {
                    runtime.dispatchIfActive(HostAbi.HOOK_NET_C2S);
                    runtime.drainServerCommands();
                    runtime.drainJeiC2sPackets();
                }
            });
            return;
        }
        runtime.dispatchIfActive(HostAbi.HOOK_NET_C2S);
        runtime.drainServerCommands();
        runtime.drainJeiC2sPackets();
    }

    @Override
    public boolean onNetS2C(Object listener, Object packet) {
        if (packet == null || runtime.isDedicatedServer()) {
            return false;
        }
        HostNetPayloadBridge bridge = ensureNetPayloadBridge(packet.getClass().getClassLoader());
        if (bridge == null) {
            return false;
        }
        HostNetPayloadBridge.DecodedPayload dec = bridge.unwrapPacket(packet);
        if (dec == null) {
            return false;
        }
        runtime.decodeAndEnqueueRemotePayload(true, 0L, dec.channelId(), dec.data());
        return true;
    }

    private byte[] extractPayloadBytes21(Handles hnd, Object payload) {
        byte[] direct = HostCoreRuntime.extractRawPayloadBytes(payload);
        if (direct != null) {
            return direct;
        }
        if (hnd != null && hnd.mDiscardedPayloadData != null
            && hnd.mDiscardedPayloadData.type().parameterType(0).isInstance(payload)) {
            try {
                return HostCoreRuntime.extractRawPayloadBytes(hnd.mDiscardedPayloadData.invoke(payload));
            } catch (Throwable t) {
                handleInvokeError("DiscardedPayload.data", t);
            }
        }
        return null;
    }

    /** Routes a decoded vanilla JEI custom payload for {@code player} on the server thread. */
    public boolean handleJeiCustomPayload(Object player, String channel, byte[] payload, int off, int len) {
        return handleJeiCustomPayloadWithSender(player, 0L, player != null, channel, payload, off, len);
    }

    private boolean handleJeiCustomPayloadWithSender(
        Object player, long senderPlayerId, boolean hasAuthoritativeSender,
        String channel, byte[] payload, int off, int len
    ) {
        if (payload == null) {
            return false;
        }
        if (VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL.equals(channel)) {
            handleJeiTransferWithSender(player, senderPlayerId, hasAuthoritativeSender, payload, off, len);
            return true;
        }
        if (VanillaJeiTransferBridge.UTILITY_CHANNEL.equals(channel)) {
            handleJeiUtilityWithSender(player, senderPlayerId, hasAuthoritativeSender, payload, off, len);
            return true;
        }
        return false;
    }

    /** Executes a v1/v2 JEI recipe transfer payload on the server thread (defers if called off-thread). */
    public VanillaJeiTransferBridge.TransferResult handleJeiTransferPayload(
        final Object player, byte[] payload, int off, int len
    ) {
        return handleJeiTransferWithSender(player, 0L, player != null, payload, off, len);
    }

    private VanillaJeiTransferBridge.TransferResult handleJeiTransferWithSender(
        Object player, long senderPlayerId, boolean hasAuthoritativeSender, byte[] payload, int off, int len
    ) {
        if (payload == null) {
            return null;
        }
        final Object resolvedPlayer = player != null
            ? player
            : (hasAuthoritativeSender
                ? resolveJeiPlayer21(senderPlayerId, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL)
                : resolveLocalJeiPlayer21());
        Handles hnd = ensureHandles(resolvedPlayer != null ? resolvedPlayer : activeServerOrMc());
        long capturedPid = senderPlayerId;
        if (capturedPid == 0L && resolvedPlayer != null) {
            capturedPid = readEntityId(hnd, resolvedPlayer);
        }
        final long authPid = capturedPid;
        Object srv = activeServer(hnd);
        if (srv != null && !isSameServerThread(hnd, srv) && srv instanceof Executor) {
            if (off < 0 || len < 0 || off > payload.length - len) {
                return null;
            }
            final byte[] copy = Arrays.copyOfRange(payload, off, off + len);
            runOnServer(hnd, srv, new Runnable() {
                @Override
                public void run() {
                    executeJeiTransfer21(resolvedPlayer, authPid, copy, 0, copy.length);
                }
            });
            return null;
        }
        return executeJeiTransfer21(resolvedPlayer, authPid, payload, off, len);
    }

    /** Executes a {@code JUT1}/{@code JUP1} JEI utility payload on the server thread (defers if called off-thread). */
    public VanillaJeiTransferBridge.UtilityResult handleJeiUtilityPayload(
        final Object player, byte[] payload, int off, int len
    ) {
        return handleJeiUtilityWithSender(player, 0L, player != null, payload, off, len);
    }

    private VanillaJeiTransferBridge.UtilityResult handleJeiUtilityWithSender(
        Object player, long senderPlayerId, boolean hasAuthoritativeSender, byte[] payload, int off, int len
    ) {
        if (payload == null) {
            return null;
        }
        final Object resolvedPlayer = player != null
            ? player
            : (hasAuthoritativeSender
                ? resolveJeiPlayer21(senderPlayerId, VanillaJeiTransferBridge.UTILITY_CHANNEL)
                : resolveLocalJeiPlayer21());
        Handles hnd = ensureHandles(resolvedPlayer != null ? resolvedPlayer : activeServerOrMc());
        Object srv = activeServer(hnd);
        if (srv != null && !isSameServerThread(hnd, srv) && srv instanceof Executor) {
            if (off < 0 || len < 0 || off > payload.length - len) {
                return null;
            }
            final byte[] copy = Arrays.copyOfRange(payload, off, off + len);
            runOnServer(hnd, srv, new Runnable() {
                @Override
                public void run() {
                    executeJeiUtility21(resolvedPlayer, copy, 0, copy.length);
                }
            });
            return null;
        }
        return executeJeiUtility21(resolvedPlayer, payload, off, len);
    }

    private VanillaJeiTransferBridge.TransferResult executeJeiTransfer21(
        Object player, long capturedAuthPid, byte[] payload, int off, int len
    ) {
        Object resolved = player;
        ClassLoader cl = resolved != null ? resolved.getClass().getClassLoader() : resolveGameClassLoader();
        Handles hnd = ensureHandles(resolved != null ? resolved : activeServerOrMc());
        long livePid = resolved != null ? readEntityId(hnd, resolved) : 0L;
        if (resolved != null && capturedAuthPid != 0L && livePid != 0L && livePid != capturedAuthPid) {
            diag.warn(
                "MC21_JEI_SENDER_CHANGED",
                "Rejected deferred JEI transfer: sender ID changed from " + capturedAuthPid + " to " + livePid
            );
            resolved = null;
        }
        long authPid = capturedAuthPid != 0L ? capturedAuthPid : livePid;
        Object invMenu = null;
        Object menu = null;
        boolean canReach = false;
        if (resolved != null && hnd != null) {
            try {
                invMenu = hnd.gPlayerInvMenu != null ? hnd.gPlayerInvMenu.invoke(resolved) : null;
                menu = activeMenu(hnd, resolved);
                if (menu != null) {
                    if (menu == invMenu) {
                        canReach = true;
                    } else if (hnd.mMenuStillValid != null) {
                        canReach = (boolean) hnd.mMenuStillValid.invoke(menu, resolved);
                    } else {
                        logOnceInfo("MC21_JEI_STILL_VALID_UNMAPPED",
                            "AbstractContainerMenu.stillValid unmapped; failing closed for JEI transfer");
                    }
                }
            } catch (Throwable t) {
                handleInvokeError("executeJeiTransfer21.menu", t);
            }
        }
        Integer revObj = menu != null ? jeiMenuRevisions.get(menu) : null;
        int curRev = revObj != null ? revObj.intValue() : 0;
        VanillaJeiTransferBridge.TransferResult res = runtime.dispatchJeiTransfer(
            payload, off, len, resolved, authPid, menu, jeiItemResolver21, curRev, canReach, cl
        );
        if (res != null && res.changed && menu != null) {
            jeiMenuRevisions.put(menu, Integer.valueOf(res.newRev));
            if (resolved != null && hnd != null && authPid != 0L) {
                boolean invChanged = syncSinglePlayer(hnd, authPid, resolved);
                publishPrimaryPlayerInv(runtime.playerInvSync(), authPid, invChanged);
            }
        }
        return res;
    }

    private VanillaJeiTransferBridge.UtilityResult executeJeiUtility21(Object player, byte[] payload, int off, int len) {
        ClassLoader cl = player != null ? player.getClass().getClassLoader() : resolveGameClassLoader();
        Handles hnd = ensureHandles(player != null ? player : activeServerOrMc());
        Object menu = null;
        if (player != null && hnd != null) {
            try {
                menu = activeMenu(hnd, player);
            } catch (Throwable t) {
                handleInvokeError("executeJeiUtility21.menu", t);
            }
        }
        return runtime.dispatchJeiUtility(payload, off, len, player, menu, jeiItemResolver21, cl);
    }

    private Object resolveLocalJeiPlayer21() {
        if (runtime.isDedicatedServer()) {
            return null;
        }
        OffHeapRegion frame = runtime.hostFrame();
        long localPid = frame != null ? frame.getLong(HostAbi.HF_LOCAL_PLAYER_ENTITY) : 0L;
        if (localPid != 0L) {
            return playersById.get(Long.valueOf(localPid));
        }
        if (playersById.size() == 1) {
            return playersById.values().iterator().next();
        }
        return null;
    }

    private boolean isLocalPrimaryPlayer21(long playerEntityId) {
        if (runtime.isDedicatedServer()) {
            return false;
        }
        OffHeapRegion frame = runtime.hostFrame();
        long localPid = frame != null ? frame.getLong(HostAbi.HF_LOCAL_PLAYER_ENTITY) : 0L;
        return playerEntityId == 0L || (localPid != 0L && playerEntityId == localPid);
    }

    private JeiDefaultHandles21 ensureJeiDefaultHandles21(ClassLoader cl) {
        SymbolTable syms = runtime.symbolTable();
        if (syms == null || cl == null) {
            return null;
        }
        JeiDefaultHandles21 existing = this.jeiDefaultHandles;
        if (existing != null && existing.symbols == syms && existing.loader == cl) {
            return existing;
        }
        synchronized (jeiDefaultHandlesLock) {
            existing = this.jeiDefaultHandles;
            if (existing != null && existing.symbols == syms && existing.loader == cl) {
                return existing;
            }
            JeiDefaultHandles21 created = new JeiDefaultHandles21(this, cl, syms);
            this.jeiDefaultHandles = created;
            return created;
        }
    }

    private boolean sendPlayerNetS2c21(long playerEntityId, String channel, byte[] payload, int off, int len) {
        if (isLocalPrimaryPlayer21(playerEntityId)) {
            return runtime.enqueueNetS2cLocal(playerEntityId, channel, payload, off, len);
        }
        Object player = playersById.get(Long.valueOf(playerEntityId));
        if (player == null) {
            diag.warn("MC21_NET_S2C_NO_PLAYER", "Dropped S2C payload channel='" + channel + "': player " + playerEntityId + " not found");
            return false;
        }
        ClassLoader playerCl = player.getClass().getClassLoader();
        JeiDefaultHandles21 jh = ensureJeiDefaultHandles21(playerCl);
        if (jh == null || jh.gSpConnection == null) {
            diag.warn("MC21_NET_S2C_UNBOUND", "Dropped S2C payload channel='" + channel + "': server custom-payload handles unmapped");
            return false;
        }
        try {
            Object conn = jh.gSpConnection.invoke(player);
            if (conn == null) {
                diag.warn("MC21_NET_S2C_NO_CONN", "Dropped S2C payload channel='" + channel + "': player " + playerEntityId + " has null connection");
                return false;
            }
            byte[] copy = Arrays.copyOfRange(payload, off, off + len);
            HostNetPayloadBridge bridge = ensureNetPayloadBridge(playerCl);
            if (bridge != null) {
                Object pkt = bridge.wrapClientboundPacket(channel, copy);
                if (pkt == null) {
                    diag.warn("MC21_NET_S2C_BAD_CHANNEL", "Dropped S2C payload channel='" + channel + "': failed to wrap custom payload");
                    return false;
                }
                return bridge.sendPacket(conn, pkt);
            }
            if (jh.mConnSend == null || jh.mRlParse == null
                || jh.cDiscardedPayload == null || jh.cClientboundCustomPayload == null) {
                diag.warn("MC21_NET_S2C_UNBOUND", "Dropped S2C payload channel='" + channel + "': server custom-payload handles unmapped");
                return false;
            }
            Object id = jh.mRlParse.invoke(channel);
            if (id == null) {
                diag.warn("MC21_NET_S2C_BAD_CHANNEL", "Dropped S2C payload channel='" + channel + "': invalid ResourceLocation");
                return false;
            }
            Object disc = jh.cDiscardedPayload.invoke(id, copy);
            Object pkt = jh.cClientboundCustomPayload.invoke(disc);
            jh.mConnSend.invoke(conn, pkt);
            return true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("MC21_NET_S2C_SEND_FAIL", "Failed sending S2C payload channel='" + channel + "' to player " + playerEntityId + ": " + t);
            return false;
        }
    }

    /** Returns the lazily bound {@link HostNetPayloadBridge} for {@code cl}, or {@code null} when symbols are missing. */
    HostNetPayloadBridge ensureNetPayloadBridge(ClassLoader cl) {
        SymbolTable syms = runtime.symbolTable();
        ClassLoader useCl = cl != null ? cl : resolveGameClassLoader();
        if (syms == null || useCl == null) {
            return null;
        }
        HostNetPayloadBridge existing = this.netPayloadBridge;
        if (existing != null && existing.isBoundToLoader(useCl)) {
            WeakReference<SymbolTable> symRef = this.netPayloadBridgeSymbols;
            if (symRef != null && symRef.get() == syms) {
                return existing;
            }
        }
        synchronized (netPayloadBridgeLock) {
            WeakReference<SymbolTable> symRef = this.netPayloadBridgeSymbols;
            WeakReference<ClassLoader> clRef = this.netPayloadBridgeLoader;
            if (this.netPayloadBridgeProbed
                && symRef != null && symRef.get() == syms
                && clRef != null && clRef.get() == useCl) {
                return this.netPayloadBridge;
            }
            this.netPayloadBridgeProbed = true;
            this.netPayloadBridgeSymbols = new WeakReference<SymbolTable>(syms);
            this.netPayloadBridgeLoader = new WeakReference<ClassLoader>(useCl);
            HostNetPayloadBridge bound = HostNetPayloadBridge.bind(HostAbi.MC_1_21_1, syms, useCl, diag);
            this.netPayloadBridge = bound;
            return bound;
        }
    }

    private void resetNetPayloadBridge() {
        synchronized (netPayloadBridgeLock) {
            this.netPayloadBridge = null;
            this.netPayloadBridgeSymbols = null;
            this.netPayloadBridgeLoader = null;
            this.netPayloadBridgeProbed = false;
        }
    }

    private boolean handleCmdNetSendServer() {
        boolean dedicated = runtime.isDedicatedServer();
        ClassLoader remoteCl = null;
        boolean hasRemote = false;
        for (Map.Entry<Long, Object> e : playersById.entrySet()) {
            Long pidObj = e.getKey();
            Object pl = e.getValue();
            if (pidObj == null || pl == null) {
                continue;
            }
            if (dedicated || !isLocalPrimaryPlayer21(pidObj.longValue())) {
                hasRemote = true;
                if (remoteCl == null) {
                    remoteCl = pl.getClass().getClassLoader();
                }
            }
        }
        if (!hasRemote) {
            return !dedicated;
        }
        HostNetPayloadBridge bridge = ensureNetPayloadBridge(remoteCl);
        if (bridge == null) {
            return false;
        }
        long[] meta = new long[3];
        for (int i = 0; i < 64; i++) {
            if (!runtime.peekPacketArenaMeta(true, meta)) {
                break;
            }
            int targetRaw = (int) meta[0];
            long targetId = meta[0];
            long chanHash = meta[2];
            boolean isBroadcast = (targetRaw == 0 || targetRaw == HostCoreRuntime.NET_TARGET_BROADCAST);
            if (!dedicated && !isBroadcast && targetRaw != HostCoreRuntime.NET_TARGET_TRACKING
                && isLocalPrimaryPlayer21(targetId)) {
                break;
            }
            byte[] body = runtime.popAnyPacketArena(true, meta);
            if (body == null) {
                break;
            }
            if (targetRaw == HostCoreRuntime.NET_TARGET_TRACKING) {
                logOnceInfo("MC21_NET_S2C_TRACKING_UNSUPPORTED",
                    "Skipped CMD_NET_SEND tracking-chunk packet: chunk watcher bitset unbound");
                continue;
            }
            String channel = HostCoreRuntime.resolvePacketChannelName(chanHash);
            byte[] wireData = HostCoreRuntime.CHANNEL_MARROW_RAW.equals(channel)
                ? HostCoreRuntime.encodeMarrowRawFrame(chanHash, targetRaw, body)
                : body;
            if (wireData == null) {
                diag.warn("MC21_NET_S2C_OVERSIZE", "Dropped oversized S2C packet channel='" + channel + "' len=" + body.length);
                continue;
            }
            Object pkt = bridge.wrapClientboundPacket(channel, wireData);
            if (pkt == null) {
                continue;
            }
            if (isBroadcast) {
                for (Map.Entry<Long, Object> e : playersById.entrySet()) {
                    Long pidObj = e.getKey();
                    Object pl = e.getValue();
                    if (pidObj == null || pl == null || (!dedicated && isLocalPrimaryPlayer21(pidObj.longValue()))) {
                        continue;
                    }
                    sendWrappedToServerPlayer21(bridge, pl, pkt);
                }
                if (!dedicated) {
                    // Deliver the local copy to the separate inbound queue so later flushes do not resend it.
                    runtime.enqueueNetS2cLocalRaw(chanHash, 0, body);
                }
            } else {
                Object pl = playersById.get(Long.valueOf(targetId));
                if (pl != null) {
                    sendWrappedToServerPlayer21(bridge, pl, pkt);
                }
            }
        }
        return true;
    }

    private void sendWrappedToServerPlayer21(HostNetPayloadBridge bridge, Object player, Object pkt) {
        JeiDefaultHandles21 jh = ensureJeiDefaultHandles21(player.getClass().getClassLoader());
        if (jh == null || jh.gSpConnection == null) {
            return;
        }
        try {
            Object conn = jh.gSpConnection.invoke(player);
            if (conn != null) {
                bridge.sendPacket(conn, pkt);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            handleInvokeError("ServerPlayer.connection", t);
        }
    }

    private boolean handleCmdNetSendClient() {
        if (runtime.isDedicatedServer()) {
            return false;
        }
        Object mc = minecraftInstance;
        if (mc == null) {
            return false;
        }
        Handles hnd = ensureHandles(mc);
        if (activeServer(hnd) != null) {
            return true;
        }
        if (hnd == null || hnd.mMcGetConnection == null) {
            return false;
        }
        Object conn;
        try {
            conn = hnd.mMcGetConnection.invoke(mc);
        } catch (Throwable t) {
            handleInvokeError("Minecraft.getConnection", t);
            return false;
        }
        if (conn == null) {
            return false;
        }
        HostNetPayloadBridge bridge = ensureNetPayloadBridge(conn.getClass().getClassLoader());
        if (bridge == null) {
            return false;
        }
        long[] meta = new long[3];
        for (int i = 0; i < 64; i++) {
            byte[] body = runtime.popAnyPacketArena(false, meta);
            if (body == null) {
                break;
            }
            long chanHash = meta[2];
            String channel = HostCoreRuntime.resolvePacketChannelName(chanHash);
            byte[] wireData = HostCoreRuntime.CHANNEL_MARROW_RAW.equals(channel)
                ? HostCoreRuntime.encodeMarrowRawFrame(chanHash, 0, body)
                : body;
            if (wireData == null) {
                diag.warn("MC21_NET_C2S_OVERSIZE", "Dropped oversized C2S packet channel='" + channel + "' len=" + body.length);
                continue;
            }
            Object pkt = bridge.wrapServerboundPacket(channel, wireData);
            if (pkt != null) {
                bridge.sendPacket(conn, pkt);
            }
        }
        return true;
    }

    private HostCoreRuntime.ResolvedJeiRecipe resolveRecipeManagerRecipe21(
        int recipeId, long categoryHash, VanillaJeiTransferBridge.VanillaMenuLayout layout
    ) {
        if (layout == null || (categoryHash != 0L && layout.defaultCategoryHash() != categoryHash)) {
            return null;
        }
        Object srv = activeServer(handles);
        if (srv == null) {
            return null;
        }
        JeiDefaultHandles21 jh = ensureJeiDefaultHandles21(srv.getClass().getClassLoader());
        if (jh == null || jh.mSrvGetRecipeManager == null || jh.mRmGetRecipes == null
            || jh.mHolderId == null || jh.mHolderValue == null || jh.mRecipeGetIngredients == null
            || jh.mIngredientGetItems == null) {
            return null;
        }
        try {
            Object mgr = jh.mSrvGetRecipeManager.invoke(srv);
            Object recsObj = mgr != null ? jh.mRmGetRecipes.invoke(mgr) : null;
            if (!(recsObj instanceof Iterable)) {
                return null;
            }
            for (Object holder : (Iterable<?>) recsObj) {
                if (holder == null) {
                    continue;
                }
                Object idObj = jh.mHolderId.invoke(holder);
                String idStr = canonicalRegistryName(idObj != null ? idObj.toString() : null);
                if (idStr == null || (int) Xxh64.hash(idStr) != recipeId) {
                    continue;
                }
                Object rec = jh.mHolderValue.invoke(holder);
                if (rec == null) {
                    return null;
                }
                int mrcpType = jh.classifyRecipeType(rec);
                if (!HostCoreRuntime.layoutMatchesMrcpType(layout, mrcpType)) {
                    return null;
                }
                Object ingsObj = jh.mRecipeGetIngredients.invoke(rec);
                if (!(ingsObj instanceof List)) {
                    return null;
                }
                List<?> ings = (List<?>) ingsObj;
                if (ings.isEmpty() || ings.size() > 64) {
                    return null;
                }
                int gw = 0;
                int gh = 0;
                if (mrcpType == 0) {
                    if (jh.mShapedW == null || jh.mShapedH == null) {
                        return null;
                    }
                    gw = ((Number) jh.mShapedW.invoke(rec)).intValue();
                    gh = ((Number) jh.mShapedH.invoke(rec)).intValue();
                    if (gw < 1 || gw > 3 || gh < 1 || gh > 3 || ings.size() < gw * gh) {
                        return null;
                    }
                }
                int count = mrcpType == 0 ? (gw * gh) : ings.size();
                VanillaJeiTransferBridge.RecipeSlot[] slots = new VanillaJeiTransferBridge.RecipeSlot[count];
                for (int i = 0; i < count; i++) {
                    Object ing = ings.get(i);
                    if (ing == null) {
                        slots[i] = VanillaJeiTransferBridge.RecipeSlot.empty(i);
                        continue;
                    }
                    Object itemsArr = jh.mIngredientGetItems.invoke(ing);
                    if (itemsArr == null || !itemsArr.getClass().isArray()) {
                        return null;
                    }
                    int n = Array.getLength(itemsArr);
                    if (n == 0) {
                        slots[i] = VanillaJeiTransferBridge.RecipeSlot.empty(i);
                        continue;
                    }
                    long[] tmp = new long[n];
                    int valid = 0;
                    for (int k = 0; k < n; k++) {
                        long ih = jeiItemResolver21.itemHash(Array.get(itemsArr, k));
                        if (ih != 0L) {
                            tmp[valid++] = ih;
                        }
                    }
                    if (valid == 0) {
                        return null;
                    }
                    slots[i] = valid == 1
                        ? VanillaJeiTransferBridge.RecipeSlot.exact(i, tmp[0], 1)
                        : VanillaJeiTransferBridge.RecipeSlot.anyOf(i, Arrays.copyOf(tmp, valid), 1);
                }
                return new HostCoreRuntime.ResolvedJeiRecipe(slots, gw, gh);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            handleInvokeError("resolveRecipeManagerRecipe21", t);
        }
        return null;
    }

    private static final class JeiDefaultHandles21 {
        final SymbolTable symbols;
        final ClassLoader loader;
        final MethodHandle gSpConnection;
        final MethodHandle mConnSend;
        final MethodHandle mRlParse;
        final MethodHandle cDiscardedPayload;
        final MethodHandle cClientboundCustomPayload;
        final MethodHandle mSrvGetRecipeManager;
        final MethodHandle mRmGetRecipes;
        final MethodHandle mHolderId;
        final MethodHandle mHolderValue;
        final Class<?> clsShaped;
        final Class<?> clsShapeless;
        final Class<?> clsSmelting;
        final Class<?> clsBlasting;
        final Class<?> clsSmoking;
        final Class<?> clsCampfire;
        final Class<?> clsStonecutter;
        final Class<?> clsAbstractCooking;
        final MethodHandle mShapedW;
        final MethodHandle mShapedH;
        final MethodHandle mRecipeGetIngredients;
        final MethodHandle mIngredientGetItems;
        final MethodHandle mSrvRegistryAccess;
        final MethodHandle mRecipeGetResultItem;
        final MethodHandle mCookingTime;
        final MethodHandle mCookingExp;
        final MethodHandle mRegGetTags;
        final MethodHandle mTagKeyLocation;
        final MethodHandle mHolderVal;
        final MethodHandle mHolderSetStream;
        final Class<?> clsPair;
        final MethodHandle mPairFirst;
        final MethodHandle mPairSecond;
        final Class<?> clsHolderSetNamed;
        final MethodHandle mNamedKey;

        JeiDefaultHandles21(MinecraftAdapter21 a, ClassLoader cl, SymbolTable s) {
            this.symbols = s;
            this.loader = cl;
            String clsPkt = "net/minecraft/network/protocol/Packet";
            String clsCpp = "net/minecraft/network/protocol/common/custom/CustomPacketPayload";
            String clsDisc = "net/minecraft/network/protocol/common/custom/DiscardedPayload";
            String clsCb = "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket";
            String clsScpl = "net/minecraft/server/network/ServerCommonPacketListenerImpl";
            String clsRm = "net/minecraft/world/item/crafting/RecipeManager";
            String clsRh = "net/minecraft/world/item/crafting/RecipeHolder";
            String clsRec = "net/minecraft/world/item/crafting/Recipe";
            String clsIng = "net/minecraft/world/item/crafting/Ingredient";
            String clsSh = "net/minecraft/world/item/crafting/ShapedRecipe";
            this.gSpConnection = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER, "connection", false);
            this.mConnSend = a.bindMethod(cl, s, clsScpl, "send", "(L" + clsPkt + ";)V", false);
            MethodHandle rl = a.bindMethod(cl, s, MOJANG_RESOURCE_LOCATION, "tryParse",
                "(Ljava/lang/String;)L" + MOJANG_RESOURCE_LOCATION + ";", true);
            if (rl == null) {
                rl = a.bindMethod(cl, s, MOJANG_RESOURCE_LOCATION, "parse",
                    "(Ljava/lang/String;)L" + MOJANG_RESOURCE_LOCATION + ";", true);
            }
            this.mRlParse = rl;
            this.cDiscardedPayload = a.bindMethod(cl, s, clsDisc, "<init>",
                "(L" + MOJANG_RESOURCE_LOCATION + ";[B)V", false);
            this.cClientboundCustomPayload = a.bindMethod(cl, s, clsCb, "<init>",
                "(L" + clsCpp + ";)V", false);
            this.mSrvGetRecipeManager = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER,
                "getRecipeManager", "()L" + clsRm + ";", false);
            this.mRmGetRecipes = a.bindMethod(cl, s, clsRm, "getRecipes", "()Ljava/util/Collection;", false);
            this.mHolderId = a.bindMethod(cl, s, clsRh, "id", "()L" + MOJANG_RESOURCE_LOCATION + ";", false);
            this.mHolderValue = a.bindMethod(cl, s, clsRh, "value", "()L" + clsRec + ";", false);
            this.clsShaped = a.resolveClass(cl, s, clsSh);
            this.clsShapeless = a.resolveClass(cl, s, "net/minecraft/world/item/crafting/ShapelessRecipe");
            this.clsSmelting = a.resolveClass(cl, s, "net/minecraft/world/item/crafting/SmeltingRecipe");
            this.clsBlasting = a.resolveClass(cl, s, "net/minecraft/world/item/crafting/BlastingRecipe");
            this.clsSmoking = a.resolveClass(cl, s, "net/minecraft/world/item/crafting/SmokingRecipe");
            this.clsCampfire = a.resolveClass(cl, s, "net/minecraft/world/item/crafting/CampfireCookingRecipe");
            this.clsStonecutter = a.resolveClass(cl, s, "net/minecraft/world/item/crafting/StonecutterRecipe");
            String clsCook = "net/minecraft/world/item/crafting/AbstractCookingRecipe";
            this.clsAbstractCooking = a.resolveClass(cl, s, clsCook);
            this.mShapedW = a.bindMethod(cl, s, clsSh, "getWidth", "()I", false);
            this.mShapedH = a.bindMethod(cl, s, clsSh, "getHeight", "()I", false);
            MethodHandle ings = a.bindMethod(cl, s, clsRec, "getIngredients",
                "()Lnet/minecraft/core/NonNullList;", false);
            if (ings == null) {
                ings = a.bindMethod(cl, s, clsRec, "getIngredients", "()Ljava/util/List;", false);
            }
            this.mRecipeGetIngredients = ings;
            this.mIngredientGetItems = a.bindMethod(cl, s, clsIng, "getItems",
                "()[L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);
            MethodHandle ra = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER,
                "registryAccess", "()Lnet/minecraft/core/RegistryAccess$Frozen;", false);
            if (ra == null) {
                ra = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER,
                    "registryAccess", "()Lnet/minecraft/core/RegistryAccess;", false);
            }
            this.mSrvRegistryAccess = ra;
            this.mRecipeGetResultItem = a.bindMethod(cl, s, clsRec, "getResultItem",
                "(Lnet/minecraft/core/HolderLookup$Provider;)L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);
            this.mCookingTime = a.bindMethod(cl, s, clsCook, "getCookingTime", "()I", false);
            this.mCookingExp = a.bindMethod(cl, s, clsCook, "getExperience", "()F", false);
            this.mRegGetTags = a.bindMethod(cl, s, MOJANG_REGISTRY, "getTags", "()Ljava/util/stream/Stream;", false);
            this.mTagKeyLocation = a.bindMethod(cl, s, "net/minecraft/tags/TagKey",
                "location", "()L" + MOJANG_RESOURCE_LOCATION + ";", false);
            this.mHolderVal = a.bindMethod(cl, s, "net/minecraft/core/Holder", "value", "()Ljava/lang/Object;", false);
            this.mHolderSetStream = a.bindMethod(cl, s, "net/minecraft/core/HolderSet",
                "stream", "()Ljava/util/stream/Stream;", false);
            Class<?> pairC = null;
            MethodHandle pf = null;
            MethodHandle ps = null;
            try {
                pairC = Class.forName("com.mojang.datafixers.util.Pair", false, cl);
                pf = a.lookup.findVirtual(pairC, "getFirst", MethodType.methodType(Object.class));
                ps = a.lookup.findVirtual(pairC, "getSecond", MethodType.methodType(Object.class));
            } catch (ReflectiveOperationException | LinkageError e) {
                pairC = null;
            }
            this.clsPair = pairC;
            this.mPairFirst = pf;
            this.mPairSecond = ps;
            String clsNamed = "net/minecraft/core/HolderSet$Named";
            this.clsHolderSetNamed = a.resolveClass(cl, s, clsNamed);
            this.mNamedKey = a.bindMethod(cl, s, clsNamed, "key", "()Lnet/minecraft/tags/TagKey;", false);
        }

        int classifyRecipeType(Object rec) {
            if (clsShaped != null && clsShaped.isInstance(rec)) {
                return 0;
            }
            if (clsShapeless != null && clsShapeless.isInstance(rec)) {
                return 1;
            }
            if (clsSmelting != null && clsSmelting.isInstance(rec)) {
                return 2;
            }
            if (clsBlasting != null && clsBlasting.isInstance(rec)) {
                return 3;
            }
            if (clsSmoking != null && clsSmoking.isInstance(rec)) {
                return 4;
            }
            if (clsCampfire != null && clsCampfire.isInstance(rec)) {
                return 5;
            }
            if (clsStonecutter != null && clsStonecutter.isInstance(rec)) {
                return 6;
            }
            return -1;
        }
    }

    private Object resolveJeiPlayer21(long entityId, String channel) {
        if (entityId != 0L) {
            return playersById.get(Long.valueOf(entityId));
        }
        return null;
    }

    private void clearUseOnTargetListener21() {
        if (useOnTargetListenerInstalled) {
            useOnTargetListenerInstalled = false;
            ProxyItemFactory.setUseOnTargetListener(null);
        }
    }

    private void clearPlacementHandler21() {
        if (placementHandlerInstalled) {
            placementHandlerInstalled = false;
            ProxyBlockFactory.setPlacementHandler(null);
        }
    }

    private static int extractDirection3d(Handles hnd, Object dir) {
        if (dir == null) {
            return -1;
        }
        if (hnd != null && hnd.mDir3d != null) {
            try {
                int v = (int) hnd.mDir3d.invoke(dir);
                return (v >= 0 && v <= 5) ? v : -1;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
            }
        }
        if (dir instanceof Enum<?>) {
            int ord = ((Enum<?>) dir).ordinal();
            return (ord >= 0 && ord <= 5) ? ord : -1;
        }
        return -1;
    }

    private static long offsetBlockPos64(long pos64, int face) {
        int x = WorldEventGate.unpackX(pos64);
        int y = WorldEventGate.unpackY(pos64);
        int z = WorldEventGate.unpackZ(pos64);
        switch (face) {
            case PortMirrorContainer.FACE_DOWN: y--; break;
            case PortMirrorContainer.FACE_UP: y++; break;
            case PortMirrorContainer.FACE_NORTH: z--; break;
            case PortMirrorContainer.FACE_SOUTH: z++; break;
            case PortMirrorContainer.FACE_WEST: x--; break;
            case PortMirrorContainer.FACE_EAST: x++; break;
            default: break;
        }
        return WorldEventGate.packBlockPos(x, y, z);
    }

    private void recordPlacementFaceFromContext(Object ctx) {
        Handles hnd = ensureHandles(ctx);
        if (hnd == null || hnd.mUocClickedFace == null || hnd.mUocPos == null || hnd.mUocLevel == null) {
            return;
        }
        try {
            Object level = hnd.mUocLevel.invoke(ctx);
            Object pos = hnd.mUocPos.invoke(ctx);
            Object dir = hnd.mUocClickedFace.invoke(ctx);
            int face = extractDirection3d(hnd, dir);
            if (level != null && pos != null && face >= 0) {
                boolean clientSide = isClientSide(hnd, level);
                int dim = readDimensionId(hnd, level);
                long pos64 = readBlockPos64(hnd, pos);
                recordPlacementFace(clientSide, dim, pos64, face,
                    Thread.currentThread().getId(), runtime.serverTickCount());
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            handleInvokeError("recordPlacementFaceFromContext", t);
        }
    }

    private void recordPlacementFace(boolean clientSide, int dim, long pos64, int face, long threadId, long tick) {
        if (face < 0 || face > 5) {
            return;
        }
        synchronized (pendingFaceLock) {
            for (int i = 0; i < PENDING_PLACEMENT_FACE_CAP; i++) {
                if (pendingFaceVal[i] >= 0 && pendingFaceClient[i] == clientSide
                        && pendingFaceDim[i] == dim && pendingFacePos[i] == pos64
                        && pendingFaceThread[i] == threadId) {
                    pendingFaceVal[i] = face;
                    pendingFaceTick[i] = tick;
                    return;
                }
            }
            int slot = pendingFaceCursor;
            pendingFaceCursor = (slot + 1) % PENDING_PLACEMENT_FACE_CAP;
            pendingFaceClient[slot] = clientSide;
            pendingFaceDim[slot] = dim;
            pendingFacePos[slot] = pos64;
            pendingFaceVal[slot] = face;
            pendingFaceThread[slot] = threadId;
            pendingFaceTick[slot] = tick;
        }
    }

    private int consumePlacementFace(boolean clientSide, int dim, long pos64, long threadId, long tick) {
        synchronized (pendingFaceLock) {
            for (int i = 0; i < PENDING_PLACEMENT_FACE_CAP; i++) {
                int v = pendingFaceVal[i];
                if (v >= 0 && pendingFaceClient[i] == clientSide
                        && pendingFaceDim[i] == dim && pendingFacePos[i] == pos64
                        && pendingFaceThread[i] == threadId) {
                    long age = tick - pendingFaceTick[i];
                    pendingFaceVal[i] = -1;
                    if (age >= -1L && age <= 2L) {
                        return v;
                    }
                    return -1;
                }
            }
            return -1;
        }
    }

    private void clearPendingPlacementFaces() {
        synchronized (pendingFaceLock) {
            Arrays.fill(pendingFaceVal, -1);
            pendingFaceCursor = 0;
        }
    }

    private void registerModAnchorAndProbeNeighbors(int dim, int x, int y, int z) {
        synchronized (vanillaPortWatchLock) {
            if (watchedModAnchors.size() < MAX_WATCHED_MOD_ANCHORS) {
                watchedModAnchors.add(new PortMirrorContainer.PortKey(dim, x, y, z, PortMirrorContainer.FACE_NONE));
            }
            enqueueNeighborProbesLocked(dim, x, y, z);
        }
    }

    private void unregisterModAnchor(int dim, int x, int y, int z) {
        synchronized (vanillaPortWatchLock) {
            watchedModAnchors.remove(new PortMirrorContainer.PortKey(dim, x, y, z, PortMirrorContainer.FACE_NONE));
        }
    }

    private void enqueueAdjacentIfNearModAnchor(int dim, int x, int y, int z) {
        synchronized (vanillaPortWatchLock) {
            if (watchedModAnchors.isEmpty()) {
                return;
            }
            for (int face = 0; face < 6; face++) {
                long npos = offsetBlockPos64(WorldEventGate.packBlockPos(x, y, z), face);
                PortMirrorContainer.PortKey ak = new PortMirrorContainer.PortKey(
                    dim, WorldEventGate.unpackX(npos), WorldEventGate.unpackY(npos),
                    WorldEventGate.unpackZ(npos), PortMirrorContainer.FACE_NONE);
                if (watchedModAnchors.contains(ak) && pendingVanillaPortProbes.size() < MAX_PENDING_PORT_PROBES) {
                    pendingVanillaPortProbes.add(new VanillaPortBusBridge.EndpointKey(dim, x, y, z, face));
                }
            }
        }
    }

    private void enqueueNeighborProbesLocked(int dim, int x, int y, int z) {
        long basePos = WorldEventGate.packBlockPos(x, y, z);
        for (int dir = 0; dir < 6; dir++) {
            if (pendingVanillaPortProbes.size() >= MAX_PENDING_PORT_PROBES) {
                return;
            }
            long npos = offsetBlockPos64(basePos, dir);
            int opp = VanillaPortBusBridge.oppositeFace(dir);
            pendingVanillaPortProbes.add(new VanillaPortBusBridge.EndpointKey(
                dim, WorldEventGate.unpackX(npos), WorldEventGate.unpackY(npos), WorldEventGate.unpackZ(npos), opp));
        }
    }

    private void clearVanillaPortWatches() {
        synchronized (vanillaPortWatchLock) {
            watchedModAnchors.clear();
            pendingVanillaPortProbes.clear();
        }
    }

    private void clearVanillaPortWatchesForDim(int dim) {
        synchronized (vanillaPortWatchLock) {
            Iterator<PortMirrorContainer.PortKey> ait = watchedModAnchors.iterator();
            while (ait.hasNext()) {
                if (ait.next().dim == dim) {
                    ait.remove();
                }
            }
            Iterator<VanillaPortBusBridge.EndpointKey> pit = pendingVanillaPortProbes.iterator();
            while (pit.hasNext()) {
                if (pit.next().dim == dim) {
                    pit.remove();
                }
            }
        }
        VanillaPortBusBridge pb = this.portBusBridge;
        if (pb != null) {
            pb.clearDimension(dim);
        }
    }

    private void untrackVanillaContainersInChunk(int dim, int cx, int cz) {
        synchronized (vanillaPortWatchLock) {
            Iterator<PortMirrorContainer.PortKey> ait = watchedModAnchors.iterator();
            while (ait.hasNext()) {
                PortMirrorContainer.PortKey k = ait.next();
                if (k.dim == dim && (k.x >> 4) == cx && (k.z >> 4) == cz) {
                    ait.remove();
                }
            }
            Iterator<VanillaPortBusBridge.EndpointKey> pit = pendingVanillaPortProbes.iterator();
            while (pit.hasNext()) {
                VanillaPortBusBridge.EndpointKey k = pit.next();
                if (k.dim == dim && (k.x >> 4) == cx && (k.z >> 4) == cz) {
                    pit.remove();
                }
            }
        }
        VanillaPortBusBridge pb = this.portBusBridge;
        if (pb != null) {
            pb.untrackChunk(dim, cx, cz);
        }
    }

    private boolean isChunkLoaded21(Handles hnd, Object level, int x, int z) {
        if (hnd == null || level == null || hnd.mLevelHasChunk == null) {
            return true;
        }
        try {
            return (boolean) hnd.mLevelHasChunk.invoke(level, x >> 4, z >> 4);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return true;
        }
    }

    private void scanChunkVanillaContainersAdjacentToMods(
        Handles hnd, Object level, Object chunkOrPos, int dim, int cx, int cz
    ) {
        if (hnd == null || level == null || chunkOrPos == null
                || hnd.mChunkGetBlockEntities == null || hnd.mLevelGetBlockState == null
                || hnd.mStateGetBlock == null || hnd.cBlockPos == null) {
            return;
        }
        if (hnd.clsChunkPos != null && hnd.clsChunkPos.isInstance(chunkOrPos)) {
            return;
        }
        try {
            Object mapObj = hnd.mChunkGetBlockEntities.invoke(chunkOrPos);
            if (!(mapObj instanceof Map)) {
                return;
            }
            Map<?, ?> beMap = (Map<?, ?>) mapObj;
            if (beMap.isEmpty()) {
                return;
            }
            for (Map.Entry<?, ?> e : beMap.entrySet()) {
                Object bePos = e.getKey();
                Object be = e.getValue();
                if (bePos == null || be == null || VanillaPortBusBridge.isMarrowProxy(be)) {
                    continue;
                }
                if (hnd.clsContainer != null && !hnd.clsContainer.isInstance(be)) {
                    continue;
                }
                long pos64 = readBlockPos64(hnd, bePos);
                int bx = WorldEventGate.unpackX(pos64);
                int by = WorldEventGate.unpackY(pos64);
                int bz = WorldEventGate.unpackZ(pos64);
                for (int face = 0; face < 6; face++) {
                    long npos = offsetBlockPos64(pos64, face);
                    int nx = WorldEventGate.unpackX(npos);
                    int ny = WorldEventGate.unpackY(npos);
                    int nz = WorldEventGate.unpackZ(npos);
                    if (!isChunkLoaded21(hnd, level, nx, nz)) {
                        continue;
                    }
                    Object bp = hnd.cBlockPos.invoke(nx, ny, nz);
                    Object st = bp != null ? hnd.mLevelGetBlockState.invoke(level, bp) : null;
                    Object blk = st != null ? hnd.mStateGetBlock.invoke(st) : null;
                    if (blk != null && VanillaPortBusBridge.isMarrowProxy(blk)) {
                        registerModAnchorAndProbeNeighbors(dim, nx, ny, nz);
                        synchronized (vanillaPortWatchLock) {
                            if (pendingVanillaPortProbes.size() < MAX_PENDING_PORT_PROBES) {
                                pendingVanillaPortProbes.add(
                                    new VanillaPortBusBridge.EndpointKey(dim, bx, by, bz, face));
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_SCAN_CHUNK_BE_ERR", "Chunk container scan failed (" + cx + "," + cz + "): " + t.getMessage());
        }
    }

    private void pollMirroredVanillaContainers(Object server) {
        VanillaPortBusBridge pb = this.portBusBridge;
        boolean hasTracked = pb != null && pb.trackedCount() > 0;
        List<VanillaPortBusBridge.EndpointKey> batch = null;
        synchronized (vanillaPortWatchLock) {
            if (!pendingVanillaPortProbes.isEmpty()) {
                int take = Math.min(MAX_PORT_PROBES_PER_TICK, pendingVanillaPortProbes.size());
                batch = new ArrayList<VanillaPortBusBridge.EndpointKey>(take);
                Iterator<VanillaPortBusBridge.EndpointKey> it = pendingVanillaPortProbes.iterator();
                while (it.hasNext() && batch.size() < take) {
                    batch.add(it.next());
                    it.remove();
                }
            }
        }
        if (!hasTracked && (batch == null || batch.isEmpty())) {
            return;
        }
        final Handles hnd = ensureHandles(server);
        if (hnd == null) {
            return;
        }
        final VanillaPortBusBridge bridge = pb != null ? pb : ensurePortBusBridge(server.getClass().getClassLoader());
        if (bridge == null) {
            return;
        }
        if (batch != null) {
            for (int i = 0; i < batch.size(); i++) {
                VanillaPortBusBridge.EndpointKey key = batch.get(i);
                Object level = resolveLevel(hnd, server, key.dim);
                if (level != null && isChunkLoaded21(hnd, level, key.x, key.z)) {
                    bridge.pollWorldEndpoint(level, key);
                }
            }
        }
        if (hasTracked) {
            bridge.pollAllTracked(new VanillaPortBusBridge.ContainerResolver() {
                @Override
                public Object resolve(VanillaPortBusBridge.EndpointKey key) {
                    Object level = resolveLevel(hnd, server, key.dim);
                    if (level == null || !isChunkLoaded21(hnd, level, key.x, key.z)) {
                        return null;
                    }
                    return bridge.resolveContainer(level, key.x, key.y, key.z);
                }
            });
        }
    }

    private void reconcileVanillaPortAfterTransfer(
        VanillaPortBusBridge bridge, Object level,
        VanillaPortBusBridge.StorageTransferRequest req,
        VanillaPortBusBridge.TransferResult res
    ) {
        VanillaPortBusBridge.EndpointKey key = req.toEndpointKey();
        if (key == null) {
            return;
        }
        Object cont = bridge.resolveContainer(level, req.x, req.y, req.z);
        boolean diverged = (res == null || res.rejectReason != VanillaPortBusBridge.RejectReason.NONE || res.remaining != 0L || res.indeterminate);
        if (diverged) {
            bridge.forceRepublishEndpoint(key, cont);
        } else if (!bridge.isTracked(key) && cont != null) {
            bridge.pollEndpoint(key, cont);
        }
        List<VanillaPortBusBridge.EndpointKey> siblings = bridge.trackedEndpointsAt(req.dim, req.x, req.y, req.z, req.face);
        for (int i = 0; i < siblings.size(); i++) {
            bridge.pollEndpoint(siblings.get(i), cont);
        }
    }

    private boolean allowsVanillaRecipeTransfer21(long senderPlayerId) {
        boolean dedicated = runtime.isDedicatedServer();
        if (!dedicated && this.marrowScreenOpen) {
            return false;
        }
        Object player = senderPlayerId != 0L
            ? resolveJeiPlayer21(senderPlayerId, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL)
            : resolveLocalJeiPlayer21();
        if (player == null) {
            return true;
        }
        Handles hnd = ensureHandles(player);
        if (hnd == null) {
            return true;
        }
        try {
            Object invMenu = hnd.gPlayerInvMenu != null ? hnd.gPlayerInvMenu.invoke(player) : null;
            Object menu = activeMenu(hnd, player);
            boolean checkScreen = !dedicated && this.minecraftInstance != null;
            return VanillaJeiTransferBridge.VanillaMenuLayout.isGenuineVanillaContainerMenu(
                menu, invMenu, !dedicated && this.marrowScreenOpen, isVanillaScreenOpen(),
                checkScreen, runtime.symbolTable());
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    private void publishVanillaRecipesAndTagsIfNeeded(Object server) {
        if (server == null || runtime.isShutdown()) {
            return;
        }
        NativeBackend backend = runtime.backend();
        if (backend == null || !backend.isBound()) {
            return;
        }
        Handles hnd = ensureHandles(server);
        JeiDefaultHandles21 jh = ensureJeiDefaultHandles21(server.getClass().getClassLoader());
        if (hnd == null || jh == null) {
            return;
        }
        final byte[] mrcp2 = exportVanillaRecipes21(hnd, jh, server);
        final byte[] mtag = exportVanillaItemTags21(hnd, jh);
        if (mrcp2 == null && mtag == null) {
            return;
        }
        final long seq = vanillaRecipesPublishSeq.incrementAndGet();
        if (!WorldLoadAccel.isFastWorldLoadEnabled()) {
            runtime.publishVanillaRecipesAndTags(mrcp2, mtag);
            return;
        }
        WorldLoadAccel.submitAsyncPublish(new Runnable() {
            @Override
            public void run() {
                if (runtime.isShutdown() || vanillaRecipesPublishSeq.get() != seq) {
                    return;
                }
                try {
                    runtime.publishVanillaRecipesAndTags(mrcp2, mtag);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    diag.warn("VANILLA_RECIPES_ASYNC_ERR", "Async vanilla recipes/tags publish failed: " + t);
                }
            }
        });
    }

    private byte[] exportVanillaRecipes21(Handles hnd, JeiDefaultHandles21 jh, Object server) {
        if (jh.mSrvGetRecipeManager == null || jh.mRmGetRecipes == null
                || jh.mHolderId == null || jh.mHolderValue == null
                || jh.mRecipeGetIngredients == null || jh.mIngredientGetItems == null
                || jh.mSrvRegistryAccess == null || jh.mRecipeGetResultItem == null) {
            return null;
        }
        try {
            Object mgr = jh.mSrvGetRecipeManager.invoke(server);
            Object regAccess = jh.mSrvRegistryAccess.invoke(server);
            Object recsObj = mgr != null ? jh.mRmGetRecipes.invoke(mgr) : null;
            if (regAccess == null || !(recsObj instanceof Iterable)) {
                return null;
            }
            List<HostCoreRuntime.ExportedRecipe> out = new ArrayList<HostCoreRuntime.ExportedRecipe>();
            for (Object holder : (Iterable<?>) recsObj) {
                if (holder == null) {
                    continue;
                }
                Object idObj = jh.mHolderId.invoke(holder);
                String idStr = canonicalRegistryName(idObj != null ? idObj.toString() : null);
                if (idStr == null) {
                    continue;
                }
                Object rec = jh.mHolderValue.invoke(holder);
                if (rec == null) {
                    continue;
                }
                int kind = jh.classifyRecipeType(rec);
                if (kind < 0 || kind > 6) {
                    continue;
                }
                Object resStack = jh.mRecipeGetResultItem.invoke(rec, regAccess);
                if (resStack == null) {
                    continue;
                }
                long outHash = jeiItemResolver21.itemHash(resStack);
                int outCount = hnd.mStackGetCount != null ? Math.max(0, (int) hnd.mStackGetCount.invoke(resStack)) : 1;
                if (outHash == 0L || outCount <= 0) {
                    continue;
                }
                Object ingsObj = jh.mRecipeGetIngredients.invoke(rec);
                if (!(ingsObj instanceof List)) {
                    continue;
                }
                List<?> ings = (List<?>) ingsObj;
                if (ings.isEmpty() || ings.size() > 64) {
                    continue;
                }
                int gw = 0;
                int gh = 0;
                int[] pattern = null;
                if (kind == 0) {
                    if (jh.mShapedW == null || jh.mShapedH == null) {
                        continue;
                    }
                    gw = ((Number) jh.mShapedW.invoke(rec)).intValue();
                    gh = ((Number) jh.mShapedH.invoke(rec)).intValue();
                    if (gw < 1 || gw > 3 || gh < 1 || gh > 3 || ings.size() < gw * gh) {
                        continue;
                    }
                    pattern = new int[gw * gh];
                }
                int count = kind == 0 ? (gw * gh) : ings.size();
                long[][] slotAtoms = new long[count][];
                boolean anyNonEmpty = false;
                boolean invalid = false;
                for (int i = 0; i < count; i++) {
                    Object ing = ings.get(i);
                    if (ing == null) {
                        slotAtoms[i] = null;
                        if (pattern != null) {
                            pattern[i] = -1;
                        }
                        continue;
                    }
                    Object itemsArr = jh.mIngredientGetItems.invoke(ing);
                    if (itemsArr == null || !itemsArr.getClass().isArray()) {
                        invalid = true;
                        break;
                    }
                    int n = Array.getLength(itemsArr);
                    if (n == 0) {
                        slotAtoms[i] = null;
                        if (pattern != null) {
                            pattern[i] = -1;
                        }
                        continue;
                    }
                    long[] tmp = new long[n];
                    int valid = 0;
                    for (int k = 0; k < n; k++) {
                        long ih = jeiItemResolver21.itemHash(Array.get(itemsArr, k));
                        if (ih != 0L) {
                            tmp[valid++] = ih;
                        }
                    }
                    if (valid == 0) {
                        invalid = true;
                        break;
                    }
                    slotAtoms[i] = valid == n ? tmp : Arrays.copyOf(tmp, valid);
                    anyNonEmpty = true;
                    if (pattern != null) {
                        pattern[i] = i;
                    }
                }
                if (invalid || !anyNonEmpty) {
                    continue;
                }
                int dur = 0;
                float exp = 0.0f;
                if (jh.clsAbstractCooking != null && jh.clsAbstractCooking.isInstance(rec)) {
                    if (jh.mCookingTime != null) {
                        dur = Math.max(0, ((Number) jh.mCookingTime.invoke(rec)).intValue());
                    }
                    if (jh.mCookingExp != null) {
                        exp = ((Number) jh.mCookingExp.invoke(rec)).floatValue();
                    }
                }
                out.add(new HostCoreRuntime.ExportedRecipe(
                    Xxh64.hash(idStr),
                    HostCoreRuntime.vanillaRecipeCategoryHash(kind),
                    kind, gw, gh, dur, exp, slotAtoms, pattern, outHash, outCount
                ));
            }
            return out.isEmpty() ? null : HostCoreRuntime.encodeCompactMrcp2(HostAbi.MC_1_21_1, out);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_EXPORT_RECIPES_ERR", "Vanilla recipe export failed: " + t.getMessage());
            return null;
        }
    }

    private byte[] exportVanillaItemTags21(Handles hnd, JeiDefaultHandles21 jh) {
        if (hnd.gRegItem == null || jh.mRegGetTags == null || jh.mTagKeyLocation == null || jh.mHolderVal == null) {
            return null;
        }
        try {
            Object reg = hnd.gRegItem.invoke();
            Object streamObj = reg != null ? jh.mRegGetTags.invoke(reg) : null;
            if (!(streamObj instanceof java.util.stream.Stream)) {
                return null;
            }
            Object[] entries;
            try (java.util.stream.Stream<?> st = (java.util.stream.Stream<?>) streamObj) {
                entries = st.toArray();
            }
            if (entries.length == 0) {
                return null;
            }
            Map<Long, long[]> tags = new LinkedHashMap<Long, long[]>();
            for (int i = 0; i < entries.length; i++) {
                Object entry = entries[i];
                if (entry == null) {
                    continue;
                }
                Object tagKey = null;
                Object holderSet = null;
                if (jh.clsPair != null && jh.clsPair.isInstance(entry)
                        && jh.mPairFirst != null && jh.mPairSecond != null) {
                    tagKey = jh.mPairFirst.invoke(entry);
                    holderSet = jh.mPairSecond.invoke(entry);
                } else if (jh.clsHolderSetNamed != null && jh.clsHolderSetNamed.isInstance(entry)
                        && jh.mNamedKey != null) {
                    tagKey = jh.mNamedKey.invoke(entry);
                    holderSet = entry;
                }
                if (tagKey == null || holderSet == null) {
                    continue;
                }
                Object locObj = jh.mTagKeyLocation.invoke(tagKey);
                String tagId = canonicalRegistryName(locObj != null ? locObj.toString() : null);
                if (tagId == null) {
                    continue;
                }
                List<Long> members = new ArrayList<Long>();
                if (holderSet instanceof Iterable) {
                    for (Object hObj : (Iterable<?>) holderSet) {
                        Object item = hObj != null ? jh.mHolderVal.invoke(hObj) : null;
                        long ih = item != null ? resolveItemHash(hnd, item) : 0L;
                        if (ih != 0L) {
                            members.add(Long.valueOf(ih));
                        }
                    }
                } else if (jh.mHolderSetStream != null) {
                    Object msObj = jh.mHolderSetStream.invoke(holderSet);
                    if (msObj instanceof java.util.stream.Stream) {
                        Object[] hs;
                        try (java.util.stream.Stream<?> ms = (java.util.stream.Stream<?>) msObj) {
                            hs = ms.toArray();
                        }
                        for (int k = 0; k < hs.length; k++) {
                            Object item = hs[k] != null ? jh.mHolderVal.invoke(hs[k]) : null;
                            long ih = item != null ? resolveItemHash(hnd, item) : 0L;
                            if (ih != 0L) {
                                members.add(Long.valueOf(ih));
                            }
                        }
                    }
                }
                if (!members.isEmpty()) {
                    long[] arr = new long[members.size()];
                    for (int k = 0; k < members.size(); k++) {
                        arr[k] = members.get(k).longValue();
                    }
                    tags.put(Long.valueOf(Xxh64.hash(tagId)), arr);
                }
            }
            return tags.isEmpty() ? null : HostCoreRuntime.encodeMtagV1(tags);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_EXPORT_TAGS_ERR", "Vanilla item tag export failed: " + t.getMessage());
            return null;
        }
    }

    private void publishBlockStateRegistryIfNeeded(ClassLoader cl) {
        if (runtime.isDedicatedServer() || runtime.isShutdown()) {
            return;
        }
        NativeBackend backend = runtime.backend();
        SymbolTable syms = runtime.symbolTable();
        if (backend == null || !backend.isBound() || syms == null) {
            return;
        }
        ClassLoader useCl = cl != null ? cl : resolveGameClassLoader();
        Handles hnd = this.handles != null ? this.handles : (useCl != null ? ensureHandlesForLoader(useCl) : null);
        try {
            Object reg = (hnd != null && hnd.gBlockStateRegistry != null)
                ? hnd.gBlockStateRegistry.invoke()
                : (useCl != null ? readStaticField(useCl, syms, MOJANG_BLOCK, "BLOCK_STATE_REGISTRY") : null);
            if (reg == null) {
                return;
            }
            MethodHandle mSize = hnd != null ? hnd.mIdMapperSize : null;
            MethodHandle mById = hnd != null ? (hnd.mIdMapperById != null ? hnd.mIdMapperById : hnd.mIdMapById) : null;
            if ((mSize == null || mById == null) && useCl != null) {
                String clsIm = "net/minecraft/core/IdMapper";
                if (mSize == null) {
                    mSize = bindMethod(useCl, syms, clsIm, "size", "()I", false);
                }
                if (mById == null) {
                    mById = bindMethod(useCl, syms, clsIm, "byId", "(I)Ljava/lang/Object;", false);
                }
            }
            if (mSize == null || mById == null) {
                return;
            }
            int size = ((Number) mSize.invoke(reg)).intValue();
            if (size <= 0 || size > MAX_BLOCK_STATE_REGISTRY_SIZE) {
                return;
            }
            if (reg == this.publishedBlockStatesRegistry && size == this.publishedBlockStatesSize) {
                return;
            }
            synchronized (blockStatesPublishLock) {
                if (runtime.isDedicatedServer() || runtime.isShutdown() || !backend.isBound()) {
                    return;
                }
                if (reg == this.publishedBlockStatesRegistry && size == this.publishedBlockStatesSize) {
                    return;
                }
                Object blockReg = (hnd != null && hnd.gRegBlock != null) ? hnd.gRegBlock.invoke() : null;
                ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(size * 32, 4 * 1024 * 1024));
                for (int i = 0; i < size; i++) {
                    if (i > 0) {
                        baos.write('\n');
                    }
                    Object state = mById.invoke(reg, i);
                    String line = formatBlockStateString21(hnd, blockReg, state);
                    if (!line.isEmpty()) {
                        baos.write(line.getBytes(StandardCharsets.UTF_8));
                    }
                }
                byte[] bytes = baos.toByteArray();
                if (bytes.length > 0 && runtime.publishShaderBlockStatesRegion(bytes)) {
                    this.publishedBlockStatesRegistry = reg;
                    this.publishedBlockStatesSize = size;
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_BLOCK_STATES_PUBLISH_ERR", "Failed publishing Block.BLOCK_STATE_REGISTRY: " + t.getMessage());
        }
    }

    static String formatBlockStateStringRaw(String resolvedBlockId, String stateToString) {
        String raw = stateToString != null ? stateToString : "";
        String props = null;
        int lb = raw.indexOf('[');
        int rb = raw.lastIndexOf(']');
        if (lb >= 0 && rb > lb) {
            props = raw.substring(lb, rb + 1);
        }
        String id = resolvedBlockId;
        if (id == null || id.isEmpty()) {
            if (raw.startsWith("Block{")) {
                int close = raw.indexOf('}', 6);
                if (close > 6) {
                    id = raw.substring(6, close);
                }
            } else if (lb >= 0) {
                id = raw.substring(0, lb);
            } else {
                id = raw;
            }
        }
        if (id == null) {
            id = "";
        }
        String combined = props != null ? (id + props) : id;
        if (combined.indexOf('\n') >= 0 || combined.indexOf('\r') >= 0) {
            combined = combined.replace("\r", "").replace("\n", "");
        }
        return combined;
    }

    private String formatBlockStateString21(Handles hnd, Object blockReg, Object state) {
        if (state == null) {
            return "";
        }
        String blockId = null;
        if (hnd != null && blockReg != null && hnd.mStateGetBlock != null && hnd.mRegGetKey != null) {
            try {
                Object blk = hnd.mStateGetBlock.invoke(state);
                Object key = blk != null ? hnd.mRegGetKey.invoke(blockReg, blk) : null;
                if (key != null) {
                    blockId = canonicalRegistryName(key.toString());
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                blockId = null;
            }
        }
        return formatBlockStateStringRaw(blockId, state.toString());
    }

    @Override
    public void onCommandExec(Object source, String cmd, int tag) {
        onCommandExecVeto(source, cmd);
    }

    @Override
    public boolean onCommandExecVeto(Object source, String command) {
        long senderId = 0L;
        if (source != null) {
            Handles hnd = ensureHandles(source);
            if (hnd != null) {
                Object css = unwrapCommandSourceStack(source, hnd);
                Object entity = null;
                if (css != null && hnd.clsCommandSourceStack != null
                    && hnd.clsCommandSourceStack.isInstance(css) && hnd.mCssGetEntity != null) {
                    try {
                        entity = hnd.mCssGetEntity.invoke(css);
                    } catch (Throwable t) {
                        handleInvokeError("CommandSourceStack.getEntity", t);
                    }
                } else if (hnd.clsEntity != null && hnd.clsEntity.isInstance(source)) {
                    entity = source;
                }
                if (entity != null) {
                    senderId = readEntityId(hnd, entity);
                }
            }
        }
        return runtime.dispatchCommandExec(senderId, command);
    }

    @Override
    public boolean onCombatDamage(Object victim, Object damageSource, float amount) {
        return handleCombatDamage(victim, null, damageSource, amount);
    }

    @Override
    public boolean onCombatDamageServer(Object victim, Object serverLevel, Object damageSource, float amount) {
        return handleCombatDamage(victim, serverLevel, damageSource, amount);
    }

    private boolean handleCombatDamage(Object victim, Object serverLevel, Object damageSource, float amount) {
        if (victim == null) {
            return false;
        }
        Handles hnd = ensureHandles(victim);
        if (hnd == null && serverLevel != null) {
            hnd = ensureHandles(serverLevel);
        }
        if (hnd == null && damageSource != null) {
            hnd = ensureHandles(damageSource);
        }
        Object level = serverLevel;
        if (level == null && hnd != null && hnd.mEntLevel != null
            && hnd.mEntLevel.type().parameterType(0).isInstance(victim)) {
            try {
                level = hnd.mEntLevel.invoke(victim);
            } catch (Throwable t) {
                handleInvokeError("Entity.level", t);
            }
        }
        if (level != null
            && (isClientSide(hnd, level)
                || (hnd != null && hnd.clsClientLevel != null && hnd.clsClientLevel.isInstance(level)))) {
            return false;
        }
        long victimId = hnd != null ? readEntityId(hnd, victim) : 0L;
        Object attacker = null;
        if (damageSource != null && hnd != null && hnd.mDamageSourceGetEntity != null
            && hnd.mDamageSourceGetEntity.type().parameterType(0).isInstance(damageSource)) {
            try {
                attacker = hnd.mDamageSourceGetEntity.invoke(damageSource);
            } catch (Throwable t) {
                handleInvokeError("DamageSource.getEntity", t);
            }
        }
        long attackerId = 0L;
        long weaponHash = 0L;
        int flags = 0;
        if (attacker != null && hnd != null) {
            attackerId = readEntityId(hnd, attacker);
            if (hnd.mLivingMainHand != null
                && (hnd.clsLivingEntity == null || hnd.clsLivingEntity.isInstance(attacker))
                && hnd.mLivingMainHand.type().parameterType(0).isInstance(attacker)) {
                try {
                    Object stack = hnd.mLivingMainHand.invoke(attacker);
                    weaponHash = readStackItemHash(hnd, stack);
                    if (stack != null && weaponHash != 0L) {
                        flags = readCustomEnchantLevel(hnd, stack);
                    }
                } catch (Throwable t) {
                    handleInvokeError("LivingEntity.getMainHandItem", t);
                }
            }
        }
        return runtime.dispatchCombatDamage(attackerId, victimId, weaponHash, amount, flags);
    }

    private int readCustomEnchantLevel(Handles hnd, Object stack) {
        if (hnd == null || stack == null || hnd.mStackGetEnchantments == null
            || hnd.mEnchantmentsEntrySet == null || hnd.mHolderUnwrapKey == null || hnd.mRkLocation == null) {
            return 0;
        }
        if (!hnd.mStackGetEnchantments.type().parameterType(0).isInstance(stack)) {
            return 0;
        }
        try {
            Object enchs = hnd.mStackGetEnchantments.invoke(stack);
            if (enchs == null || !hnd.mEnchantmentsEntrySet.type().parameterType(0).isInstance(enchs)) {
                return 0;
            }
            Object setObj = hnd.mEnchantmentsEntrySet.invoke(enchs);
            if (!(setObj instanceof Iterable<?>)) {
                return 0;
            }
            int maxLevel = 0;
            for (Object entryObj : (Iterable<?>) setObj) {
                if (!(entryObj instanceof Map.Entry<?, ?>)) {
                    continue;
                }
                Map.Entry<?, ?> entry = (Map.Entry<?, ?>) entryObj;
                Object holder = entry.getKey();
                Object val = entry.getValue();
                if (holder == null || !(val instanceof Number)
                    || !hnd.mHolderUnwrapKey.type().parameterType(0).isInstance(holder)) {
                    continue;
                }
                Object optObj = hnd.mHolderUnwrapKey.invoke(holder);
                if (!(optObj instanceof Optional<?>) || !((Optional<?>) optObj).isPresent()) {
                    continue;
                }
                Object rk = ((Optional<?>) optObj).get();
                Object loc = hnd.mRkLocation.invoke(rk);
                String id = loc != null ? loc.toString() : null;
                if (id != null && id.indexOf(':') > 0 && !id.startsWith("minecraft:")) {
                    int lvl = ((Number) val).intValue();
                    if (lvl > maxLevel) {
                        maxLevel = lvl;
                    }
                }
            }
            return Math.max(0, Math.min(255, maxLevel));
        } catch (Throwable t) {
            handleInvokeError("readCustomEnchantLevel", t);
            return 0;
        }
    }

    private boolean isPlayerCreative(Handles hnd, Object player, Object gameMode) {
        if (hnd == null) {
            return false;
        }
        try {
            if (player != null) {
                if (hnd.mPlayerIsCreative != null
                    && hnd.mPlayerIsCreative.type().parameterType(0).isInstance(player)) {
                    return (boolean) hnd.mPlayerIsCreative.invoke(player);
                }
                if (hnd.mSpIsCreative != null
                    && hnd.mSpIsCreative.type().parameterType(0).isInstance(player)) {
                    return (boolean) hnd.mSpIsCreative.invoke(player);
                }
                if (hnd.mPlayerGetAbilities != null && hnd.gAbInstabuild != null
                    && hnd.mPlayerGetAbilities.type().parameterType(0).isInstance(player)) {
                    Object ab = hnd.mPlayerGetAbilities.invoke(player);
                    if (ab != null && hnd.gAbInstabuild.type().parameterType(0).isInstance(ab)) {
                        return (boolean) hnd.gAbInstabuild.invoke(ab);
                    }
                }
            }
            if (gameMode != null && hnd.mSpgmIsCreative != null
                && hnd.mSpgmIsCreative.type().parameterType(0).isInstance(gameMode)) {
                return (boolean) hnd.mSpgmIsCreative.invoke(gameMode);
            }
        } catch (Throwable t) {
            handleInvokeError("isPlayerCreative", t);
        }
        return false;
    }

    private Object unwrapCommandSourceStack(Object source, Handles hnd) {
        if (hnd.clsCommandSourceStack != null && hnd.clsCommandSourceStack.isInstance(source)) {
            return source;
        }
        if (source.getClass().getName().endsWith("ParseResults")) {
            try {
                Method getCtx = source.getClass().getMethod("getContext");
                Object ctx = getCtx.invoke(source);
                if (ctx != null) {
                    Method getSrc = ctx.getClass().getMethod("getSource");
                    return getSrc.invoke(ctx);
                }
            } catch (ReflectiveOperationException e) {
                logOnceInfo("MC21_CMD_SRC_UNWRAP", "ParseResults source lookup failed: " + e);
                return null;
            }
        }
        return source;
    }

    @Override
    public byte[] queryAsset(long pathHash) {
        return runtime.queryBytes(HostAbi.QUERY_ASSET_BYTES, pathHash);
    }

    @Override
    public byte[] queryClotSection(long sectionId) {
        return runtime.queryBytes(HostAbi.QUERY_CLOT_SECTION, sectionId);
    }

    @Override
    public double[] getBlockShapeBox(int defId) {
        double[][] boxes = runtime.shapeReader().lookupOutline(defId, Msh2ShapeReader.STATE_DEFAULT);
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
    public int getBlockRenderLayer(Object block) {
        if (block == null) {
            return 0;
        }
        Integer rl = blockRenderLayers.get(block);
        return rl != null ? rl.intValue() : 0;
    }

    @Override
    public void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {
        if (level == null || pos == null) {
            return;
        }
        Handles hnd = ensureHandles(level);
        if (hnd == null) {
            return;
        }
        boolean clientSide = isClientSide(hnd, level);
        long playerId = readEntityId(hnd, placer);
        int dim = readDimensionId(hnd, level);
        long pos64 = readBlockPos64(hnd, pos);
        int x = WorldEventGate.unpackX(pos64);
        int y = WorldEventGate.unpackY(pos64);
        int z = WorldEventGate.unpackZ(pos64);
        int face = consumePlacementFace(clientSide, dim, pos64, Thread.currentThread().getId(), runtime.serverTickCount());
        if (face < 0) {
            face = 0;
        }
        int wireDefId = state != null ? resolveBlockDefId(hnd, state) : 0;
        if (wireDefId == 0 && defId >= 0 && defId < WorldEventGate.DEF_ID_MASK) {
            wireDefId = defId + 1;
        }
        if (wireDefId > 0) {
            WorldEventGate.DefIdResolver resolver = runtime.blockDefIdResolver();
            int stateMeta = (resolver != null && state != null) ? (resolver.resolveStateMeta(state) & 0xFFFF) : 0;
            runtime.onBlockEvent(clientSide, false, HostAbi.EV_BLOCK_PLACE, playerId, dim,
                pos64, face, wireDefId, stateMeta, 0, false, stack);
        } else {
            runtime.onBlockEvent(clientSide, false, HostAbi.EV_BLOCK_PLACE, playerId, dim,
                x, y, z, face, state, 0, false, stack);
        }
        if (!clientSide) {
            registerModAnchorAndProbeNeighbors(dim, x, y, z);
        }
    }

    @Override
    public void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {
        if (level == null || pos == null || moved) {
            return;
        }
        Handles hnd = ensureHandles(level);
        if (hnd == null) {
            return;
        }
        boolean clientSide = isClientSide(hnd, level);
        int dim = readDimensionId(hnd, level);
        long pos64 = readBlockPos64(hnd, pos);
        boolean fromPassive = runtime.worldEventGate().isInPlayerDestroy();
        int bx = WorldEventGate.unpackX(pos64);
        int by = WorldEventGate.unpackY(pos64);
        int bz = WorldEventGate.unpackZ(pos64);
        int wireDefId = state != null ? resolveBlockDefId(hnd, state) : 0;
        if (wireDefId == 0 && defId >= 0 && defId < WorldEventGate.DEF_ID_MASK) {
            wireDefId = defId + 1;
        }
        int out;
        if (wireDefId > 0) {
            WorldEventGate.DefIdResolver resolver = runtime.blockDefIdResolver();
            int stateMeta = (resolver != null && state != null) ? (resolver.resolveStateMeta(state) & 0xFFFF) : 0;
            out = runtime.onBlockEvent(clientSide, fromPassive, HostAbi.EV_BLOCK_BREAK, 0L, dim,
                pos64, 0, wireDefId, stateMeta, 0, false, null, WorldEventGate.EV_FLAG_COMMITTED);
        } else {
            out = runtime.onBlockEvent(clientSide, fromPassive, HostAbi.EV_BLOCK_BREAK, 0L, dim,
                bx, by, bz, 0, state, 0, false, null, WorldEventGate.EV_FLAG_COMMITTED);
        }
        if (!clientSide) {
            unregisterModAnchor(dim, bx, by, bz);
        }
        if (WorldEventGate.isVetoed(out)) {
            diag.warn("MC21_BLOCK_REMOVE_VETOED",
                "EV_BLOCK_BREAK vetoed during passive Block.onRemove (defId=" + defId
                    + ", dim=" + dim + ", pos64=0x" + Long.toHexString(pos64)
                    + ", out=0x" + Integer.toHexString(out) + "); onRemove cannot cancel vanilla removal");
        }
    }

    @Override
    public int onBlockUse(int defId, Object state, Object level, Object pos, Object player, Object hit, int tag) {
        return onBlockInteract(defId, null, state, level, pos, player, null, hit, tag);
    }

    @Override
    public int onBlockInteract(
        int defId, Object stack, Object state, Object level, Object pos,
        Object player, Object hand, Object hit, int tag
    ) {
        if (level == null) {
            return 0;
        }
        Handles hnd = ensureHandles(level);
        if (hnd == null) {
            return 0;
        }
        Object effectivePos = pos;
        if (effectivePos == null && hit != null && hnd.mHitPos != null) {
            try {
                effectivePos = hnd.mHitPos.invoke(hit);
            } catch (Throwable t) {
                handleInvokeError("BlockHitResult.getBlockPos", t);
            }
        }
        if (effectivePos == null) {
            return 0;
        }
        boolean clientSide = isClientSide(hnd, level);
        long playerId = readEntityId(hnd, player);
        int dim = readDimensionId(hnd, level);
        long pos64 = readBlockPos64(hnd, effectivePos);
        int face = 0;
        if (hit != null && hnd.mHitDir != null && hnd.mDir3d != null) {
            try {
                Object dir = hnd.mHitDir.invoke(hit);
                if (dir != null) {
                    face = (int) hnd.mDir3d.invoke(dir);
                }
            } catch (Throwable t) {
                handleInvokeError("BlockHitResult.getDirection", t);
            }
        }
        int handOrd = enumOrdinal(hand) & 1;
        boolean sneaking = readSneaking(hnd, player);
        if (player != null) {
            syncHeldItem(hnd, player, stack, runtime.hostFrame());
        }
        Object effectiveState = (state != null) ? state : readBlockState(hnd, level, effectivePos);
        return dispatchBlockInteractEvent(
            hnd, clientSide, playerId, dim, pos64, face, defId, effectiveState, handOrd, sneaking, stack);
    }

    private int dispatchBlockInteractEvent(
        Handles hnd, boolean clientSide, long playerId, int dim, long pos64, int face,
        int defId, Object state, int handOrd, boolean sneaking, Object stack
    ) {
        int x = WorldEventGate.unpackX(pos64);
        int y = WorldEventGate.unpackY(pos64);
        int z = WorldEventGate.unpackZ(pos64);
        WorldEventGate.DefIdResolver resolver = runtime.blockDefIdResolver();
        int effectiveDefId = 0;
        if (state != null) {
            if (resolver != null) {
                effectiveDefId = resolver.resolveDefId(state);
            }
            if (effectiveDefId == 0) {
                effectiveDefId = resolveBlockDefId(hnd, state);
            }
        }
        if (effectiveDefId == 0 && defId >= 0 && defId < WorldEventGate.DEF_ID_MASK) {
            effectiveDefId = defId + 1;
        }
        int out;
        if (effectiveDefId > 0) {
            int stateMeta = (resolver != null && state != null) ? (resolver.resolveStateMeta(state) & 0xFFFF) : 0;
            out = runtime.onBlockEvent(clientSide, false, HostAbi.EV_BLOCK_INTERACT, playerId, dim,
                WorldEventGate.packBlockPos(x, y, z), face, effectiveDefId, stateMeta, handOrd, sneaking, stack);
        } else {
            out = runtime.onBlockEvent(clientSide, false, HostAbi.EV_BLOCK_INTERACT, playerId, dim,
                x, y, z, face, state, handOrd, sneaking, stack);
        }
        if (!clientSide) {
            long tick = runtime.serverTickCount();
            int cancelBits = out & (HostAbi.OUT_CANCEL_INTERACT | HostAbi.OUT_CANCEL_EVENT);
            if (cancelBits != 0) {
                lastInteractCancelTick = tick;
                lastInteractCancelDim = dim;
                lastInteractCancelPos64 = pos64;
                lastInteractCancelBits = cancelBits;
            } else if (out == 0 && lastInteractCancelBits != 0
                && lastInteractCancelTick == tick
                && lastInteractCancelDim == dim
                && lastInteractCancelPos64 == pos64) {
                out = lastInteractCancelBits;
            }
        }
        return out;
    }

    @Override
    public Object[] wrapPackSources(Object[] sources, int tag) {
        if (sources == null) {
            return null;
        }
        final VirtualPackV2 vpack = runtime.getVirtualPack();
        if (vpack == null) {
            return sources;
        }
        if (vpack.mountedSlotCount() == 0 && runtime.mountedClotCount() == 0 && runtime.discoveredClotCount() == 0
            && vpack.getNamespaces(false).isEmpty() && vpack.getNamespaces(true).isEmpty()) {
            return sources;
        }
        for (int i = 0; i < sources.length; i++) {
            if (sources[i] != null && Proxy.isProxyClass(sources[i].getClass())
                && Proxy.getInvocationHandler(sources[i]) instanceof MarrowPackSourceHandler) {
                return sources;
            }
        }
        try {
            Class<?> srcIf = sources.getClass().getComponentType();
            if (srcIf == null || !srcIf.isInterface()) {
                return sources;
            }
            final ClassLoader cl = srcIf.getClassLoader() != null ? srcIf.getClassLoader() : resolveGameClassLoader();
            final SymbolTable sym = runtime.symbolTable();
            if (sym == null) {
                return sources;
            }
            Class<?> ptCls = resolveClass(cl, sym, "net/minecraft/server/packs/PackType");
            if (ptCls == null) {
                return sources;
            }
            Object clientPt = readStaticField(cl, sym, "net/minecraft/server/packs/PackType", "CLIENT_RESOURCES");
            Object detected = detectPackType(sources, ptCls);
            final Object packType = detected != null ? detected : clientPt;
            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[] { srcIf },
                new MarrowPackSourceHandler(cl, sym, vpack, packType));
            Object[] out = (Object[]) Array.newInstance(srcIf, sources.length + 1);
            System.arraycopy(sources, 0, out, 0, sources.length);
            out[sources.length] = proxy;
            return out;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.error("MC21_WRAP_PACKS_FAIL", "wrapPackSources failed: " + t);
            return sources;
        }
    }

    /** Enters a player-initiated destroy scope on {@link WorldEventGate} to suppress nested passive removals. */
    public void enterPlayerDestroy() {
        runtime.worldEventGate().enterPlayerDestroy();
    }

    /** Exits the active player-initiated destroy scope on {@link WorldEventGate}. */
    public void exitPlayerDestroy() {
        runtime.worldEventGate().exitPlayerDestroy();
    }

    /** Routes a passive block removal through {@link WorldEventGate} so breaks nested in {@code destroyBlock} drop. */
    public int onPassiveBlockRemove(Object blockState, Object level, Object blockPos) {
        Handles hnd = ensureHandles(level != null ? level : blockPos);
        boolean clientSide = isClientSide(hnd, level);
        int dim = readDimensionId(hnd, level);
        long pos64 = readBlockPos64(hnd, blockPos);
        return runtime.onBlockEvent(
            clientSide,
            true,
            WorldEventGate.EV_BLOCK_BREAK,
            0L,
            dim,
            WorldEventGate.unpackX(pos64),
            WorldEventGate.unpackY(pos64),
            WorldEventGate.unpackZ(pos64),
            0,
            blockState,
            0,
            false,
            null
        );
    }

    @Override
    public int onBlockEvent(int kind, Object a, Object b, Object c, Object d0, int tag) {
        Object seed = a != null ? a : (b != null ? b : (c != null ? c : d0));
        Handles hnd = ensureHandles(seed);
        if (hnd == null) {
            return 0;
        }
        Object level = null;
        Object player = null;
        Object blockPos = null;
        int face = 0;
        int handOrdinal = 0;

        try {
            if (kind == HostAbi.EV_BLOCK_BREAK) {
                // a = ServerPlayerGameMode, b = BlockPos
                blockPos = b;
                if (a != null) {
                    if (hnd.gSpgmLevel != null) {
                        level = hnd.gSpgmLevel.invoke(a);
                    }
                    if (hnd.gSpgmPlayer != null) {
                        player = hnd.gSpgmPlayer.invoke(a);
                    }
                }
            } else if (kind == HostAbi.EV_BLOCK_PLACE) {
                // a = BlockItem, b = BlockPlaceContext (extends UseOnContext)
                if (b != null) {
                    if (hnd.mUocLevel != null) {
                        level = hnd.mUocLevel.invoke(b);
                    }
                    if (hnd.mUocPlayer != null) {
                        player = hnd.mUocPlayer.invoke(b);
                    }
                    if (hnd.mUocPos != null) {
                        blockPos = hnd.mUocPos.invoke(b);
                    }
                    if (hnd.mUocHand != null) {
                        handOrdinal = enumOrdinal(hnd.mUocHand.invoke(b));
                    }
                    if (hnd.mUocClickedFace != null) {
                        Object dir = hnd.mUocClickedFace.invoke(b);
                        int extracted = extractDirection3d(hnd, dir);
                        if (extracted >= 0) {
                            face = extracted;
                        }
                    }
                }
            } else if (kind == HostAbi.EV_BLOCK_INTERACT) {
                // a = Level, b = BlockHitResult, c = ServerPlayer, d0 = InteractionHand
                level = a;
                player = c;
                handOrdinal = enumOrdinal(d0);
                if (b != null) {
                    if (hnd.mHitPos != null) {
                        blockPos = hnd.mHitPos.invoke(b);
                    }
                    if (hnd.mHitDir != null) {
                        Object dir = hnd.mHitDir.invoke(b);
                        if (dir != null && hnd.mDir3d != null) {
                            face = (int) hnd.mDir3d.invoke(dir);
                        }
                    }
                }
            } else {
                return 0;
            }
        } catch (Throwable t) {
            handleInvokeError("onBlockEvent.extract(" + kind + ")", t);
            return 0;
        }

        boolean clientSide = isClientSide(hnd, level);
        int dim = readDimensionId(hnd, level);
        long pos64 = readBlockPos64(hnd, blockPos);
        long playerId = readEntityId(hnd, player);
        boolean sneaking = readSneaking(hnd, player);
        Object blockState = readBlockState(hnd, level, blockPos);
        Object heldStack = readHeldStack(hnd, player, handOrdinal);

        int ex = WorldEventGate.unpackX(pos64);
        int ey = WorldEventGate.unpackY(pos64);
        int ez = WorldEventGate.unpackZ(pos64);
        if (kind == HostAbi.EV_BLOCK_PLACE && blockPos != null && face >= 0 && face <= 5) {
            recordPlacementFace(clientSide, dim, pos64, face, Thread.currentThread().getId(), runtime.serverTickCount());
            if (!clientSide) {
                enqueueAdjacentIfNearModAnchor(dim, ex, ey, ez);
            }
        } else if (kind == HostAbi.EV_BLOCK_INTERACT && !clientSide && blockPos != null && face >= 0 && face <= 5) {
            recordPlacementFace(false, dim, offsetBlockPos64(pos64, face), face,
                Thread.currentThread().getId(), runtime.serverTickCount());
        }
        int out;
        if (kind == HostAbi.EV_BLOCK_INTERACT) {
            if (player != null) {
                syncHeldItem(hnd, player, heldStack, runtime.hostFrame());
            }
            out = dispatchBlockInteractEvent(
                hnd, clientSide, playerId, dim, pos64, face, -1, blockState, handOrdinal, sneaking, heldStack);
        } else {
            int extraFlags = (kind == HostAbi.EV_BLOCK_BREAK && isPlayerCreative(hnd, player, a))
                ? WorldEventGate.EV_FLAG_CREATIVE
                : 0;
            out = runtime.onBlockEvent(
                clientSide,
                false,
                kind,
                playerId,
                dim,
                ex,
                ey,
                ez,
                face,
                blockState,
                handOrdinal,
                sneaking,
                heldStack,
                extraFlags
            );
        }
        if (kind == HostAbi.EV_BLOCK_BREAK) {
            boolean suppress = runtime.consumeLastBlockBreakSuppressVanillaDrops();
            // HEAD_VETO on destroyBlock branches on any non-zero value; only forward actual cancel bits.
            if (WorldEventGate.isVetoed(out)) {
                return HostAbi.OUT_CANCEL_EVENT;
            }
            if (!clientSide) {
                runtime.worldEventGate().enterPlayerDestroy();
                runtime.enterPlayerDestroyScope(level, pos64, suppress);
            }
            return 0;
        }
        return out;
    }

    @Override
    public void onDestroyBlockTail(int versionTag) {
        WorldEventGate gate = runtime.worldEventGate();
        if (gate.isInPlayerDestroy()) {
            gate.exitPlayerDestroy();
        }
        runtime.exitPlayerDestroyScope();
    }

    @Override
    public boolean shouldSuppressPlayerDestroy(Object level, Object pos, int versionTag) {
        if (level == null || pos == null) {
            return false;
        }
        Handles hnd = ensureHandles(pos);
        return runtime.shouldSuppressPlayerDestroyDrops(level, readBlockPos64(hnd, pos));
    }

    // -------------------------------------------------------------------------
    // ServerCommandListener & ClientCommandListener
    // -------------------------------------------------------------------------

    @Override
    public void onValidatedInventoryCommand(PlayerInvSync.ValidatedCommand command) {
        onApplyInventoryCommand(command);
    }

    @Override
    public boolean onApplyInventoryCommand(PlayerInvSync.ValidatedCommand command) {
        if (command == null || !command.isAccepted()) {
            return false;
        }
        final Object player = playersById.get(Long.valueOf(command.playerEntityId()));
        if (player == null) {
            diag.warn("MC21_INV_UNKNOWN_PLAYER", "Validated inventory command for untracked player=" + command.playerEntityId());
            return false;
        }
        final Handles hnd = ensureHandles(player);
        if (hnd == null) {
            return false;
        }
        Object srv = activeServer(hnd);
        if (srv == null || isSameServerThread(hnd, srv) || !(srv instanceof Executor)) {
            return applyInventoryCommand(hnd, player, command);
        }
        ((Executor) srv).execute(new Runnable() {
            @Override
            public void run() {
                applyInventoryCommand(hnd, player, command);
            }
        });
        return false;
    }

    @Override
    public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        switch (opcode) {
            case HostAbi.CMD_SET_BLOCK:
                return handleSetBlock(flags, payload, offset, length);
            case HostAbi.CMD_BLOCK_BATCH:
                return handleBlockBatch(payload, offset, length);
            case HostAbi.CMD_STORAGE_TRANSFER:
                return handleStorageTransfer(flags, payload, offset, length);
            case HostAbi.CMD_PORT_MIRROR_SYNC:
                return handlePortMirrorSync(flags, payload, offset, length);
            case HostAbi.CMD_EXEC:
                return handleExecCommand(payload, offset, length);
            case HostAbi.CMD_DROP_ITEMS:
                return handleDropItems(payload, offset, length);
            case HostAbi.CMD_TELEPORT:
                return handleTeleport(flags, payload, offset, length);
            case HostAbi.CMD_EFFECT_SYNC:
                return handleEffectSync(payload, offset, length);
            case HostAbi.CMD_NET_SEND:
                return handleCmdNetSendServer();
            case HostAbi.CMD_ENTITY_SPAWN:
                return handleEntitySpawn(payload, offset, length);
            case HostAbi.CMD_ENTITY_DESPAWN:
                return handleEntityDespawn(payload, offset, length);
            case HostAbi.CMD_ENTITY_SYNC:
                return handleEntitySync(payload, offset, length);
            case HostAbi.CMD_CHUNK_FORCE:
                return handleChunkForce(payload, offset, length);
            default:
                return false;
        }
    }

    /** Registers a custom 1.21.1 {@code EntityType} instance for {@link HostAbi#CMD_ENTITY_SPAWN}. */
    void registerCustomEntityType(int defId, Object entityType) {
        if (entityType != null) {
            registeredEntityTypesByDefId.put(Integer.valueOf(defId), entityType);
        }
    }

    /** Registers a custom 1.21.1 {@code MobEffect} or {@code Holder<MobEffect>} for {@link HostAbi#CMD_EFFECT_SYNC}. */
    void registerCustomEffect(int wireId, Object effectOrHolder) {
        if (wireId >= ProxyEntityFactory.EFFECT_WIRE_ID_BASE && effectOrHolder != null) {
            registeredEffectsByWireId.put(Integer.valueOf(wireId), effectOrHolder);
        }
    }

    private boolean handleEffectSync(byte[] payload, int offset, int length) {
        if (payload == null || offset < 0 || length < HostCoreRuntime.CMD_EFFECT_SYNC_BYTES
            || offset > payload.length - length) {
            diag.warn("MC21_EFFECT_SYNC_SHORT", "CMD_EFFECT_SYNC too short: " + length);
            return false;
        }
        final long entityId = Integer.toUnsignedLong(Xxh64.le32(payload, offset));
        final int effectId = (payload[offset + 4] & 0xFF) | ((payload[offset + 5] & 0xFF) << 8);
        final int amplifier = payload[offset + 6] & 0xFF;
        final int effFlags = payload[offset + 7] & 0xFF;
        final boolean ambient = (effFlags & 1) != 0;
        final boolean showParticles = (effFlags & 2) != 0;
        final int durationTicks = Xxh64.le32(payload, offset + 8);
        Object seed = activeServerOrMc();
        if (seed == null) {
            seed = playersById.get(Long.valueOf(entityId));
        }
        final Handles hnd = ensureHandles(seed);
        final Object srv = activeServer(hnd);
        if (hnd == null) {
            logOnceInfo("MC21_EFFECT_SYNC_UNBOUND", "CMD_EFFECT_SYNC skipped: handles unavailable");
            return true;
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                applyEffectSync(hnd, srv, entityId, effectId, amplifier, ambient, showParticles, durationTicks);
            }
        };
        if (srv != null) {
            runOnServer(hnd, srv, task);
        } else {
            task.run();
        }
        return true;
    }

    private void applyEffectSync(
        Handles hnd, Object srv, long entityId, int effectId, int amplifier,
        boolean ambient, boolean showParticles, int durationTicks
    ) {
        if (hnd.clsLivingEntity == null) {
            logOnceInfo("MC21_EFFECT_SYNC_UNBOUND", "CMD_EFFECT_SYNC skipped: LivingEntity class unbound");
            return;
        }
        Object entity = findLivingEntityById(hnd, srv, entityId);
        if (entity == null) {
            logOnceInfo("MC21_EFFECT_ENTITY_MISS_" + entityId, "CMD_EFFECT_SYNC target LivingEntity missing: " + entityId);
            return;
        }
        Object holder = resolveEffectHolder(hnd, effectId);
        if (holder == null) {
            logOnceInfo("MC21_EFFECT_MISS_" + effectId, "CMD_EFFECT_SYNC unresolved MobEffect id=" + effectId);
            return;
        }
        try {
            if (durationTicks > 0) {
                if (hnd.mLivingAddEffect == null || (hnd.mEffectCtor5 == null && hnd.mEffectCtor3 == null)) {
                    logOnceInfo("MC21_EFFECT_ADD_UNBOUND", "CMD_EFFECT_SYNC skipped: addEffect/MobEffectInstance ctor unbound");
                    return;
                }
                Object inst = hnd.mEffectCtor5 != null
                    ? hnd.mEffectCtor5.invoke(holder, durationTicks, amplifier, ambient, showParticles)
                    : hnd.mEffectCtor3.invoke(holder, durationTicks, amplifier);
                if (inst != null) {
                    hnd.mLivingAddEffect.invoke(entity, inst);
                }
            } else {
                if (hnd.mLivingRemoveEffect == null) {
                    logOnceInfo("MC21_EFFECT_REM_UNBOUND", "CMD_EFFECT_SYNC skipped: removeEffect unbound");
                    return;
                }
                hnd.mLivingRemoveEffect.invoke(entity, holder);
            }
        } catch (Throwable t) {
            handleInvokeError("applyEffectSync", t);
        }
    }

    private Object findLivingEntityById(Handles hnd, Object srv, long entityId) {
        if (entityId == 0L) {
            return null;
        }
        Object target = playersById.get(Long.valueOf(entityId));
        if (target == null && srv != null) {
            try {
                if (hnd.mSrvPlayerList != null && hnd.mPlGetPlayers != null) {
                    Object plist = hnd.mSrvPlayerList.invoke(srv);
                    Object listObj = plist != null ? hnd.mPlGetPlayers.invoke(plist) : null;
                    if (listObj instanceof List<?>) {
                        List<?> list = (List<?>) listObj;
                        for (int i = 0; i < list.size(); i++) {
                            Object p = list.get(i);
                            if (p != null && readEntityId(hnd, p) == entityId) {
                                target = p;
                                break;
                            }
                        }
                    }
                }
                if (target == null && hnd.mLevelGetEntity != null) {
                    int id32 = (int) entityId;
                    if (hnd.mSrvAllLevels != null) {
                        Object all = hnd.mSrvAllLevels.invoke(srv);
                        if (all instanceof Iterable<?>) {
                            for (Object lvl : (Iterable<?>) all) {
                                if (lvl != null) {
                                    target = hnd.mLevelGetEntity.invoke(lvl, id32);
                                    if (target != null) {
                                        break;
                                    }
                                }
                            }
                        }
                    } else if (hnd.mSrvOverworld != null) {
                        Object ow = hnd.mSrvOverworld.invoke(srv);
                        if (ow != null) {
                            target = hnd.mLevelGetEntity.invoke(ow, id32);
                        }
                    }
                }
            } catch (Throwable t) {
                handleInvokeError("findLivingEntityById", t);
                return null;
            }
        }
        return (target != null && hnd.clsLivingEntity.isInstance(target)) ? target : null;
    }

    private Object resolveEffectHolder(Handles hnd, int effectId) {
        try {
            Object reg = hnd.gMobEffectRegistry != null ? hnd.gMobEffectRegistry.invoke() : null;
            if (effectId >= ProxyEntityFactory.EFFECT_WIRE_ID_BASE) {
                Object custom;
                if (customEffectsFromMcnt) {
                    custom = registeredEffectsByWireId.get(Integer.valueOf(effectId));
                } else {
                    custom = ProxyEntityFactory.registeredEffect(effectId);
                    if (custom == null) {
                        custom = registeredEffectsByWireId.get(Integer.valueOf(effectId));
                    }
                }
                return wrapEffectHolder(hnd, reg, custom);
            }
            String resourceKey = HostCoreRuntime.canonicalVanillaEffectId(effectId);
            if (resourceKey == null || reg == null || hnd.mRlTryParse == null) {
                return null;
            }
            Object rl = hnd.mRlTryParse.invokeExact(resourceKey);
            if (rl == null) {
                return null;
            }
            if (hnd.mRegGetHolderByRl != null) {
                Object opt = hnd.mRegGetHolderByRl.invoke(reg, rl);
                if (opt instanceof Optional<?> && ((Optional<?>) opt).isPresent()) {
                    return ((Optional<?>) opt).get();
                }
            }
            if (hnd.mRegGet != null) {
                if (hnd.mRegContains != null && !(boolean) hnd.mRegContains.invoke(reg, rl)) {
                    return null;
                }
                Object eff = hnd.mRegGet.invoke(reg, rl);
                return wrapEffectHolder(hnd, reg, eff);
            }
        } catch (Throwable t) {
            handleInvokeError("resolveEffectHolder", t);
        }
        return null;
    }

    private static Object wrapEffectHolder(Handles hnd, Object reg, Object eff) throws Throwable {
        if (eff == null) {
            return null;
        }
        if (hnd.clsHolder != null && hnd.clsHolder.isInstance(eff)) {
            return eff;
        }
        if (reg != null && hnd.mRegWrapAsHolder != null) {
            return hnd.mRegWrapAsHolder.invoke(reg, eff);
        }
        if (hnd.mHolderDirect != null) {
            return hnd.mHolderDirect.invoke(eff);
        }
        return null;
    }

    @Override
    public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        switch (opcode) {
            case HostAbi.CMD_CHAT:
                return handleChatCommand(payload, offset, length);
            case HostAbi.CMD_EXEC:
                return handleExecCommand(payload, offset, length);
            case HostAbi.CMD_MARK_SECTION_DIRTY:
                return handleMarkSectionDirty(payload, offset, length);
            case HostAbi.CMD_DIRTY_CHUNK:
                return handleDirtyChunk(payload, offset, length);
            case HostAbi.CMD_CURSOR:
                return handleCursor(flags);
            case HostAbi.CMD_OPEN_SCREEN:
                return handleOpenScreen(flags, payload, offset, length);
            case HostAbi.CMD_SELECT_HOTBAR:
                return handleSelectHotbar(flags, payload, offset, length);
            case HostAbi.CMD_SYNTH_MOUSE:
                return handleSynthMouse(payload, offset, length);
            case HostAbi.CMD_NET_SEND:
                return handleCmdNetSendClient();
            default:
                return false;
        }
    }

    private boolean handleDropItems(byte[] payload, int offset, int length) {
        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
        if (hwa == null) {
            return false;
        }
        final HostWorldActions.DropItemsCommand cmd = HostWorldActions.decodeDropItems(payload, offset, length);
        if (cmd == null) {
            return hwa.handleDropItems(srv, payload, offset, length);
        }
        if (srv != null && !isSameServerThread(hnd, srv) && srv instanceof Executor) {
            runOnServer(hnd, srv, new Runnable() {
                @Override
                public void run() {
                    hwa.handleDropItems(srv, cmd);
                    if (hwa.pendingDropCount() > 0) {
                        hasPendingDrops = true;
                    }
                }
            });
            return true;
        }
        boolean ok = hwa.handleDropItems(srv, cmd);
        if (hwa.pendingDropCount() > 0) {
            hasPendingDrops = true;
        }
        return ok;
    }

    private boolean handleTeleport(int flags, byte[] payload, int offset, int length) {
        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
        if (hwa == null) {
            return false;
        }
        final HostWorldActions.TeleportCommand cmd = HostWorldActions.decodeTeleport(flags, payload, offset, length);
        if (cmd == null) {
            return hwa.handleTeleport(srv, flags, payload, offset, length);
        }
        if (srv != null && !isSameServerThread(hnd, srv) && srv instanceof Executor) {
            runOnServer(hnd, srv, new Runnable() {
                @Override
                public void run() {
                    hwa.handleTeleport(srv, cmd);
                }
            });
            return true;
        }
        return hwa.handleTeleport(srv, cmd);
    }

    private boolean handleEntitySpawn(byte[] payload, int offset, int length) {
        final HostWorldActions.EntitySpawnCommand cmd =
            HostWorldActions.EntitySpawnCommand.decode(payload, offset, length);
        if (cmd == null) {
            diag.warn("MC21_ENTITY_SPAWN_INVALID", "Invalid CMD_ENTITY_SPAWN length=" + length);
            return false;
        }
        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
        if (hwa == null) {
            return false;
        }
        if (srv != null && !isSameServerThread(hnd, srv) && srv instanceof Executor) {
            runOnServer(hnd, srv, new Runnable() {
                @Override
                public void run() {
                    hwa.executeEntitySpawn(srv, cmd, entityTypeResolver21);
                }
            });
            return true;
        }
        return hwa.executeEntitySpawn(srv, cmd, entityTypeResolver21) > 0;
    }

    private boolean handleEntityDespawn(byte[] payload, int offset, int length) {
        final HostWorldActions.EntityDespawnCommand cmd =
            HostWorldActions.EntityDespawnCommand.decode(payload, offset, length);
        if (cmd == null) {
            diag.warn("MC21_ENTITY_DESPAWN_INVALID", "Invalid CMD_ENTITY_DESPAWN length=" + length);
            return false;
        }
        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
        if (hwa == null) {
            return false;
        }
        if (srv != null && !isSameServerThread(hnd, srv) && srv instanceof Executor) {
            runOnServer(hnd, srv, new Runnable() {
                @Override
                public void run() {
                    hwa.executeEntityDespawn(srv, cmd);
                }
            });
            return true;
        }
        return hwa.executeEntityDespawn(srv, cmd);
    }

    private boolean handleEntitySync(byte[] payload, int offset, int length) {
        final HostWorldActions.EntitySyncCommand cmd =
            HostWorldActions.EntitySyncCommand.decode(payload, offset, length);
        if (cmd == null) {
            diag.warn("MC21_ENTITY_SYNC_INVALID", "Invalid CMD_ENTITY_SYNC length=" + length);
            return false;
        }
        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
        if (hwa == null) {
            return false;
        }
        if (srv != null && !isSameServerThread(hnd, srv) && srv instanceof Executor) {
            runOnServer(hnd, srv, new Runnable() {
                @Override
                public void run() {
                    hwa.executeEntitySync(srv, cmd);
                }
            });
            return true;
        }
        return hwa.executeEntitySync(srv, cmd);
    }

    private boolean handleChunkForce(byte[] payload, int offset, int length) {
        HostWorldActions.ChunkForceCommand cmd =
            HostWorldActions.ChunkForceCommand.decode(payload, offset, length);
        if (cmd == null) {
            diag.warn("MC21_CHUNK_FORCE_INVALID", "Invalid CMD_CHUNK_FORCE length=" + length);
            return false;
        }
        HostWorldActions hwa = ensureWorldActions(activeServerOrMc());
        return hwa != null && hwa.enqueueChunkForce(cmd);
    }

    private boolean handleSynthMouse(byte[] payload, int offset, int length) {
        Object mc = minecraftInstance;
        HostWorldActions hwa = ensureWorldActions(mc);
        return hwa != null && hwa.handleSynthMouse(mc, payload, offset, length);
    }

    private boolean handleSetBlock(int flags, byte[] payload, int offset, int length) {
        if (length < CMD_SET_BLOCK_HEADER_BYTES) {
            diag.warn("MC21_SET_BLOCK_SHORT", "CMD_SET_BLOCK payload too short: " + length);
            return true;
        }
        final int dim = Xxh64.le32(payload, offset);
        final int x = Xxh64.le32(payload, offset + 4);
        final int y = Xxh64.le32(payload, offset + 8);
        final int z = Xxh64.le32(payload, offset + 12);
        final int stateId = Xxh64.le32(payload, offset + 16);
        final int stateMeta = flags & 0xFFFF;
        final String blockId = length > CMD_SET_BLOCK_HEADER_BYTES
            ? trimNull(new String(payload, offset + CMD_SET_BLOCK_HEADER_BYTES,
                length - CMD_SET_BLOCK_HEADER_BYTES, StandardCharsets.UTF_8))
            : "";

        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        if (hnd == null || srv == null) {
            diag.warn("MC21_SET_BLOCK_NO_SERVER", "CMD_SET_BLOCK ignored: no active server for dim=" + dim);
            return true;
        }
        blocksSetCount++;
        runOnServer(hnd, srv, new Runnable() {
            @Override
            public void run() {
                applySingleBlock(hnd, srv, dim, x, y, z, stateId, stateMeta, blockId, false);
            }
        });
        return true;
    }

    private boolean handleBlockBatch(byte[] payload, int offset, int length) {
        if (length < CMD_BLOCK_BATCH_HEADER_BYTES) {
            diag.warn("MC21_BLOCK_BATCH_SHORT", "CMD_BLOCK_BATCH payload too short: " + length);
            return true;
        }
        final int dim = Xxh64.le32(payload, offset);
        int rawCount = Xxh64.le32(payload, offset + 4);
        int batchFlags = Xxh64.le32(payload, offset + 8);
        int available = (length - CMD_BLOCK_BATCH_HEADER_BYTES) / CMD_BLOCK_EDIT_BYTES;
        if (rawCount <= 0 || available <= 0) {
            return true;
        }
        final int count = Math.min(rawCount, available);
        final boolean visualOnly = (batchFlags & 1) != 0;
        final int[] xs = new int[count];
        final int[] ys = new int[count];
        final int[] zs = new int[count];
        final int[] ids = new int[count];
        final int[] metas = new int[count];
        for (int i = 0; i < count; i++) {
            int eo = offset + CMD_BLOCK_BATCH_HEADER_BYTES + i * CMD_BLOCK_EDIT_BYTES;
            long pos64 = Xxh64.le64(payload, eo);
            xs[i] = WorldEventGate.unpackX(pos64);
            ys[i] = WorldEventGate.unpackY(pos64);
            zs[i] = WorldEventGate.unpackZ(pos64);
            ids[i] = Xxh64.le32(payload, eo + 8);
            metas[i] = (payload[eo + 12] & 0xFF) | ((payload[eo + 13] & 0xFF) << 8);
        }
        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        if (hnd == null || srv == null) {
            diag.warn("MC21_BLOCK_BATCH_NO_SERVER", "CMD_BLOCK_BATCH ignored: no active server for dim=" + dim);
            return true;
        }
        blocksSetCount += count;
        runOnServer(hnd, srv, new Runnable() {
            @Override
            public void run() {
                applyBlockBatch(hnd, srv, dim, xs, ys, zs, ids, metas, visualOnly);
            }
        });
        return true;
    }

    private boolean handleMarkSectionDirty(byte[] payload, int offset, int length) {
        if (length < CMD_MARK_SECTION_DIRTY_BYTES) {
            diag.warn("MC21_DIRTY_SECTION_SHORT", "CMD_MARK_SECTION_DIRTY payload too short: " + length);
            return true;
        }
        int sx = Xxh64.le32(payload, offset);
        int sy = Xxh64.le32(payload, offset + 4);
        int sz = Xxh64.le32(payload, offset + 8);
        markSectionDirty(sx, sy, sz, false);
        return true;
    }

    private boolean handleDirtyChunk(byte[] payload, int offset, int length) {
        if (length < CMD_DIRTY_CHUNK_BYTES) {
            diag.warn("MC21_DIRTY_CHUNK_SHORT", "CMD_DIRTY_CHUNK payload too short: " + length);
            return true;
        }
        int bx = Xxh64.le32(payload, offset + 4);
        int by = Xxh64.le32(payload, offset + 8);
        int bz = Xxh64.le32(payload, offset + 12);
        markSectionDirty(bx >> 4, by >> 4, bz >> 4, true);
        return true;
    }

    private void markSectionDirty(int sx, int sy, int sz, boolean withNeighbors) {
        Object mc = minecraftInstance;
        Handles hnd = ensureHandles(mc);
        if (mc == null || hnd == null || hnd.gMcLevelRenderer == null) {
            return;
        }
        MethodHandle mh = withNeighbors ? hnd.mLrSetSectionDirtyNeighbors : hnd.mLrSetSectionDirty;
        if (mh == null) {
            mh = hnd.mLrSetSectionDirty;
        }
        if (mh == null) {
            return;
        }
        try {
            Object lr = hnd.gMcLevelRenderer.invoke(mc);
            if (lr != null) {
                mh.invoke(lr, sx, sy, sz);
                dirtySectionCommands++;
            }
        } catch (Throwable t) {
            handleInvokeError("LevelRenderer.setSectionDirty", t);
        }
    }

    /**
     * Handles a Marrow screen open or close transition, releasing or re-grabbing the cursor
     * and clearing held movement and attack keys.
     */
    @Override
    public void onOpenScreen(int player, int screenId, int dim, long pos64, boolean open) {
        if (open) {
            pendingMarrowScreenWorldClose = false;
            marrowScreenOpen = true;
            marrowScreenId = screenId;
            if (virtualInputActive) {
                releaseVirtualInput();
            } else {
                releaseHeldGameKeys();
            }
            setCursorGrab(false);
            OffHeapRegion frame = runtime.hostFrame();
            if (frame != null && frame.address() != 0L) {
                frame.putInt(HostAbi.HF_MC_SCREEN_OPEN, 1);
            }
        } else {
            boolean wasOpen = marrowScreenOpen;
            marrowScreenOpen = false;
            marrowScreenId = 0;
            if (wasOpen) {
                OffHeapRegion f = runtime.hostFrame();
                if (f != null && f.address() != 0L) {
                    prevSynthKeyEsc = synthKey(InputDpiNormalizer.KEY_ESCAPE);
                    prevSynthKeyE = synthKey(GLFW_KEY_E);
                    int mb = f.getInt(HostAbi.HF_MOUSE_BUTTONS) & ~mouseButtonsMask;
                    prevBotAtk = (mb & 1) != 0;
                    prevBotUse = (mb & 2) != 0;
                }
            }
            releaseHeldGameKeys();
            boolean vanillaOpen = isVanillaScreenOpen();
            if (!vanillaOpen) {
                setCursorGrab(true);
            } else if (wasOpen) {
                runtime.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, 0);
            }
            OffHeapRegion frame = runtime.hostFrame();
            if (frame != null && frame.address() != 0L) {
                frame.putInt(HostAbi.HF_MC_SCREEN_OPEN, vanillaOpen ? 1 : 0);
            }
        }
    }

    private boolean handleOpenScreen(int flags, byte[] payload, int offset, int length) {
        if (payload == null || length < CMD_OPEN_SCREEN_BYTES) {
            diag.warn("MC21_OPEN_SCREEN_SHORT", "CMD_OPEN_SCREEN payload too short: " + length);
            return true;
        }
        int player = (payload[offset] & 0xFF) | ((payload[offset + 1] & 0xFF) << 8);
        int screenId = (payload[offset + 2] & 0xFF) | ((payload[offset + 3] & 0xFF) << 8);
        int dim = Xxh64.le32(payload, offset + 4);
        long pos64 = Xxh64.le64(payload, offset + 8);
        onOpenScreen(player, screenId, dim, pos64, (flags & 1) != 0);
        return true;
    }

    private boolean handleCursor(int flags) {
        setCursorGrab((flags & 1) == 0);
        return true;
    }

    private boolean isVanillaScreenOpen() {
        Object mc = minecraftInstance;
        if (mc == null) {
            return false;
        }
        Handles hnd = handles != null ? handles : ensureHandles(mc);
        return hnd != null && readScreen(hnd, mc) != null;
    }

    private boolean hasLoadedClientLevel() {
        Object mc = minecraftInstance;
        Handles hnd = handles != null ? handles : (mc != null ? ensureHandles(mc) : null);
        if (mc == null || hnd == null || hnd.gMcLevel == null) {
            return false;
        }
        try {
            return hnd.gMcLevel.invoke(mc) != null;
        } catch (Throwable t) {
            handleInvokeError("Minecraft.level", t);
            return false;
        }
    }

    private void clearMarrowScreenOnWorldBoundary() {
        if (!marrowScreenOpen) {
            return;
        }
        Thread rtThread = this.renderThread;
        if (rtThread != null && rtThread != Thread.currentThread()) {
            marrowScreenOpen = false;
            marrowScreenId = 0;
            pendingMarrowScreenWorldClose = true;
            return;
        }
        applyMarrowScreenWorldBoundaryClose(hasLoadedClientLevel());
    }

    private void flushPendingMarrowScreenWorldClose() {
        if (!pendingMarrowScreenWorldClose) {
            return;
        }
        pendingMarrowScreenWorldClose = false;
        if (marrowScreenOpen) {
            return;
        }
        applyMarrowScreenWorldBoundaryClose(hasLoadedClientLevel());
    }

    private void applyMarrowScreenWorldBoundaryClose(boolean inWorld) {
        pendingMarrowScreenWorldClose = false;
        boolean vanillaOpen = isVanillaScreenOpen();
        if (vanillaOpen) {
            // Preserve genuine vanilla screens without grabbing the cursor or closing mc.screen.
            marrowScreenOpen = false;
            marrowScreenId = 0;
            OffHeapRegion frame = runtime.hostFrame();
            if (frame != null) {
                frame.putInt(HostAbi.HF_CURSOR_GRABBED, 0);
                frame.putInt(HostAbi.HF_MC_SCREEN_OPEN, 1);
            }
            return;
        }
        if (inWorld) {
            onOpenScreen(0, 0, 0, 0L, false);
        } else {
            marrowScreenOpen = false;
            marrowScreenId = 0;
            releaseHeldGameKeys();
        }
        OffHeapRegion frame = runtime.hostFrame();
        if (frame != null) {
            frame.putInt(HostAbi.HF_MC_SCREEN_OPEN, 0);
        }
    }

    private boolean clearMarrowScreenIfVanillaOpen() {
        if (!isVanillaScreenOpen()) {
            return false;
        }
        if (marrowScreenOpen) {
            marrowScreenOpen = false;
            marrowScreenId = 0;
        }
        return true;
    }

    private void ensureCursorReleasedWhileScreenOpen() {
        if (clearMarrowScreenIfVanillaOpen() || !marrowScreenOpen) {
            return;
        }
        Object mc = minecraftInstance;
        Handles hnd = handles;
        if (mc == null || hnd == null || hnd.gMcMouse == null || hnd.mMouseGrabbed == null) {
            return;
        }
        try {
            Object mouse = hnd.gMcMouse.invokeExact(mc);
            if (mouse != null && (boolean) hnd.mMouseGrabbed.invokeExact(mouse)) {
                setCursorGrab(false);
            }
        } catch (Throwable t) {
            handleInvokeError("MouseHandler.isMouseGrabbed", t);
        }
    }

    private void releaseHeldGameKeys() {
        Object mc = minecraftInstance;
        Handles hnd = handles;
        if (mc == null || hnd == null || hnd.gMcOptions == null || hnd.mKeySetDown == null) {
            return;
        }
        try {
            Object options = hnd.gMcOptions.invokeExact(mc);
            if (options == null) {
                return;
            }
            for (int i = 0; i < hnd.movementKeyGetters.length; i++) {
                MethodHandle getter = hnd.movementKeyGetters[i];
                if (getter == null) {
                    continue;
                }
                Object mapping = getter.invoke(options);
                if (mapping != null) {
                    hnd.mKeySetDown.invoke(mapping, false);
                }
            }
        } catch (Throwable t) {
            handleInvokeError("KeyMapping.setDown", t);
        }
    }

    private void setCursorGrab(boolean grab) {
        if (grab && runtime.isHeadless()) {
            runtime.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, 1);
            return;
        }
        boolean applied = false;
        Object mc = minecraftInstance;
        Handles hnd = ensureHandles(mc);
        if (mc != null && hnd != null && hnd.gMcMouse != null) {
            try {
                Object mouse = hnd.gMcMouse.invokeExact(mc);
                if (mouse != null) {
                    if (!grab) {
                        if (hnd.mMouseRelease != null) {
                            hnd.mMouseRelease.invoke(mouse);
                            applied = true;
                        }
                    } else if (hnd.mMouseGrab != null) {
                        if (hnd.mMouseSetIgnoreFirstMove != null) {
                            hnd.mMouseSetIgnoreFirstMove.invoke(mouse);
                        }
                        hnd.mMouseGrab.invoke(mouse);
                        applied = true;
                    }
                }
            } catch (Throwable t) {
                handleInvokeError("MouseHandler.cursor", t);
            }
        }
        if (!applied) {
            applyGlfwCursorMode(grab);
        }
        runtime.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, grab ? 1 : 0);
    }

    private long resolveWindowHandle() {
        long win = this.windowHandle;
        if (win != 0L) {
            return win;
        }
        Object mc = minecraftInstance;
        Handles hnd = handles;
        if (mc != null && hnd != null && hnd.mMcWindow != null && hnd.mWinHandle != null) {
            try {
                Object winObj = hnd.mMcWindow.invokeExact(mc);
                if (winObj != null) {
                    win = (long) hnd.mWinHandle.invokeExact(winObj);
                    if (win != 0L) {
                        this.windowHandle = win;
                    }
                }
            } catch (Throwable t) {
                handleInvokeError("Window.getWindow", t);
            }
        }
        return win;
    }

    private boolean applyGlfwCursorMode(boolean grab) {
        if (grab && runtime.isHeadless()) {
            return false;
        }
        long win = resolveWindowHandle();
        if (win == 0L) {
            return false;
        }
        MethodHandle mh = resolveGlfwSetInputMode();
        if (mh == null) {
            return false;
        }
        try {
            mh.invokeExact(win, GLFW_CURSOR, grab ? GLFW_CURSOR_DISABLED : GLFW_CURSOR_NORMAL);
            return true;
        } catch (Throwable t) {
            handleInvokeError("GLFW.glfwSetInputMode", t);
            return false;
        }
    }

    private MethodHandle resolveGlfwSetInputMode() {
        MethodHandle cached = glfwSetInputModeHandle;
        if (cached != null) {
            return cached;
        }
        ClassLoader primary = resolveGameClassLoader();
        if (glfwSetInputModeProbed && glfwSetInputModeLoader == primary) {
            return null;
        }
        ClassLoader[] loaders = new ClassLoader[] {
            primary,
            Thread.currentThread().getContextClassLoader(),
            ClassLoader.getSystemClassLoader()
        };
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        MethodType mt = MethodType.methodType(void.class, long.class, int.class, int.class);
        for (int i = 0; i < loaders.length; i++) {
            ClassLoader cl = loaders[i];
            if (cl == null) {
                continue;
            }
            try {
                Class<?> glfw = Class.forName("org.lwjgl.glfw.GLFW", false, cl);
                MethodHandle mh = pub.findStatic(glfw, "glfwSetInputMode", mt);
                glfwSetInputModeHandle = mh;
                glfwSetInputModeLoader = primary;
                glfwSetInputModeProbed = true;
                return mh;
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException | LinkageError e) {
                if (i == loaders.length - 1) {
                    logOnceInfo("MC21_GLFW_CURSOR_ABSENT",
                        "GLFW.glfwSetInputMode unavailable: " + e.getClass().getSimpleName());
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logOnceInfo("MC21_GLFW_CURSOR_FAIL", "GLFW.glfwSetInputMode lookup failed: " + t.getMessage());
                break;
            }
        }
        glfwSetInputModeLoader = primary;
        glfwSetInputModeProbed = true;
        return null;
    }

    private boolean handleExecCommand(byte[] payload, int offset, int length) {
        if (payload == null || length <= 0) {
            return true;
        }
        String raw = trimNull(new String(payload, offset, length, StandardCharsets.UTF_8));
        final String cmd = raw.startsWith("/") ? raw.substring(1) : raw;
        if (cmd.isEmpty()) {
            return true;
        }
        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        if (srv != null && hnd != null && hnd.mSrvGetCommands != null
            && hnd.mSrvCreateCmdSource != null && hnd.mCmdPerformPrefixed != null) {
            runOnServer(hnd, srv, new Runnable() {
                @Override
                public void run() {
                    executeServerCommand(hnd, srv, cmd);
                }
            });
            return true;
        }
        if (sendClientConnectionMessage(cmd, true)) {
            return true;
        }
        diag.warn("MC21_EXEC_NO_TARGET", "CMD_EXEC skipped: no server command dispatcher or client connection");
        return true;
    }

    private boolean handleChatCommand(byte[] payload, int offset, int length) {
        if (payload == null || length <= 0) {
            return true;
        }
        String text = trimNull(new String(payload, offset, length, StandardCharsets.UTF_8));
        if (text.isEmpty()) {
            return true;
        }
        if (!sendClientConnectionMessage(text, false)) {
            diag.warn("MC21_CHAT_NO_CONN", "CMD_CHAT skipped: no active client connection");
        }
        return true;
    }

    private void executeServerCommand(Handles hnd, Object srv, String cmd) {
        try {
            Object commands = hnd.mSrvGetCommands.invoke(srv);
            Object src = hnd.mSrvCreateCmdSource.invoke(srv);
            if (src != null && hnd.mCssWithSuppressed != null) {
                Object suppressed = hnd.mCssWithSuppressed.invoke(src);
                if (suppressed != null) {
                    src = suppressed;
                }
            }
            if (commands != null && src != null) {
                hnd.mCmdPerformPrefixed.invoke(commands, src, cmd);
            }
        } catch (Throwable t) {
            handleInvokeError("Commands.performPrefixedCommand", t);
        }
    }

    private boolean sendClientConnectionMessage(String text, boolean command) {
        Object mc = minecraftInstance;
        Handles hnd = ensureHandles(mc);
        if (mc == null || hnd == null || hnd.mMcGetConnection == null) {
            return false;
        }
        MethodHandle send = command ? hnd.mConnSendCommand : hnd.mConnSendChat;
        if (send == null) {
            return false;
        }
        try {
            Object conn = hnd.mMcGetConnection.invoke(mc);
            if (conn == null) {
                return false;
            }
            send.invoke(conn, text);
            return true;
        } catch (Throwable t) {
            handleInvokeError(command ? "ClientPacketListener.sendCommand" : "ClientPacketListener.sendChat", t);
            return false;
        }
    }

    private boolean handleSelectHotbar(int flags, byte[] payload, int offset, int length) {
        int slot = length >= 4 ? Xxh64.le32(payload, offset)
            : (length >= 1 ? (payload[offset] & 0xFF) : (flags & 0xFF));
        selectHotbarSlot(slot);
        return true;
    }

    private void selectHotbarSlot(int slot) {
        if (slot < 0 || slot > MAX_HOTBAR_SLOT) {
            return;
        }
        Object mc = minecraftInstance;
        Handles hnd = ensureHandles(mc);
        if (mc == null || hnd == null || hnd.gMcPlayer == null || hnd.mPlayerGetInv == null || hnd.sInvSelected == null) {
            return;
        }
        try {
            Object player = hnd.gMcPlayer.invoke(mc);
            if (player != null) {
                Object inv = hnd.mPlayerGetInv.invoke(player);
                if (inv != null) {
                    hnd.sInvSelected.invoke(inv, slot);
                    syncHeldItem(hnd, player, null, runtime.hostFrame());
                }
            }
        } catch (Throwable t) {
            handleInvokeError("Inventory.selected", t);
        }
    }

    private long readStackItemHash(Handles hnd, Object stack) throws Throwable {
        if (stack == null || hnd == null || hnd.mStackGetItem == null) {
            return 0L;
        }
        if (hnd.mStackEmpty != null && (boolean) hnd.mStackEmpty.invoke(stack)) {
            return 0L;
        }
        if (hnd.mStackGetCount != null && (int) hnd.mStackGetCount.invoke(stack) <= 0) {
            return 0L;
        }
        Object item = hnd.mStackGetItem.invoke(stack);
        return item != null ? resolveItemHash(hnd, item) : 0L;
    }

    private long syncHeldItem(Handles hnd, Object player, Object explicitStack, OffHeapRegion frame) {
        if (frame == null || frame.address() == 0L || hnd == null || player == null) {
            return 0L;
        }
        int slot = 0;
        long hash = 0L;
        int count = 0;
        try {
            Object inv = hnd.mPlayerGetInv != null ? hnd.mPlayerGetInv.invoke(player) : null;
            if (inv != null && hnd.gInvSelected != null) {
                int s = (int) hnd.gInvSelected.invoke(inv);
                if (s >= 0 && s <= MAX_HOTBAR_SLOT) {
                    slot = s;
                }
            }
            Object stack = explicitStack;
            if (stack == null && hnd.mLivingMainHand != null) {
                stack = hnd.mLivingMainHand.invoke(player);
            }
            if (stack == null && inv != null && hnd.mInvGetItem != null) {
                stack = hnd.mInvGetItem.invoke(inv, slot);
            }
            if (stack != null && hnd.mStackGetItem != null) {
                boolean empty = hnd.mStackEmpty != null && (boolean) hnd.mStackEmpty.invoke(stack);
                if (!empty) {
                    int rawCount = hnd.mStackGetCount != null ? (int) hnd.mStackGetCount.invoke(stack) : 1;
                    if (rawCount > 0) {
                        Object item = hnd.mStackGetItem.invoke(stack);
                        if (item != null) {
                            long h = resolveItemHash(hnd, item);
                            if (h != 0L) {
                                hash = h;
                                count = rawCount;
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            handleInvokeError("syncHeldItem", t);
            return 0L;
        }
        frame.putLong(HostAbi.HF_HELD_ITEM_HASH, hash);
        frame.putInt(HostAbi.HF_HELD_ITEM_COUNT, count);
        frame.putInt(HostAbi.HF_HELD_SLOT_FLAGS, slot);
        return hash;
    }

    private boolean syncHeldItemForItemAction(OffHeapRegion frame) {
        Object player = null;
        Handles hnd = null;
        Thread rt = this.renderThread;
        Object mc = this.minecraftInstance;
        if (mc != null && (rt == null || rt == Thread.currentThread())) {
            hnd = ensureHandles(mc);
            if (hnd != null && hnd.gMcPlayer != null) {
                try {
                    player = hnd.gMcPlayer.invoke(mc);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    handleInvokeError("syncHeldItemForItemAction.player", t);
                }
            }
        }
        if (player == null && playersById.size() == 1) {
            Object candidate = playersById.values().iterator().next();
            if (candidate != null) {
                player = candidate;
                hnd = ensureHandles(candidate);
            }
        }
        if (player == null || hnd == null) {
            return false;
        }
        long hash = syncHeldItem(hnd, player, null, frame);
        if (hash == 0L && hnd.mLivingOffhand != null) {
            try {
                long offhandHash = readStackItemHash(hnd, hnd.mLivingOffhand.invoke(player));
                if (offhandHash != 0L) {
                    frame.putLong(HostAbi.HF_HELD_ITEM_HASH, offhandHash);
                    return true;
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                handleInvokeError("syncHeldItemForItemAction.offhand", t);
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Render, texture, camera, and input extraction
    // -------------------------------------------------------------------------

    private void syncFrameTargetsAndInput(Handles hnd, Object mc) {
        syncViewport(hnd, mc);
        RenderFrameSync rfs = runtime.renderFrameSync();
        OffHeapRegion frame = runtime.hostFrame();
        try {
            if (hnd.mMcMainRt != null) {
                Object rt = hnd.mMcMainRt.invokeExact(mc);
                if (rt != null) {
                    if (hnd.gRtFboId != null) {
                        rfs.setMainFboId((int) hnd.gRtFboId.invokeExact(rt));
                    }
                    if (hnd.mRtColorTex != null) {
                        frame.putInt(HostAbi.HF_MAIN_COLOR_TEX, (int) hnd.mRtColorTex.invokeExact(rt));
                    }
                    if (hnd.mRtDepthTex != null) {
                        frame.putInt(HostAbi.HF_MAIN_DEPTH_TEX, (int) hnd.mRtDepthTex.invokeExact(rt));
                    }
                    if (frame.getInt(HostAbi.HF_FB_WIDTH) <= 0 && hnd.gRtWidth != null && hnd.gRtHeight != null) {
                        int rw = (int) hnd.gRtWidth.invokeExact(rt);
                        int rh = (int) hnd.gRtHeight.invokeExact(rt);
                        if (rw > 0 && rh > 0) {
                            InputDpiNormalizer.Viewport curVp = runtime.inputNormalizer().getCurrentViewport();
                            int fallbackScale = resolveFallbackGuiScale(hnd, mc);
                            int curWinW = (curVp.fbWidth == rw && curVp.rawWindowWidth > 0) ? curVp.rawWindowWidth : rw;
                            int curWinH = (curVp.fbHeight == rh && curVp.rawWindowHeight > 0) ? curVp.rawWindowHeight : rh;
                            runtime.inputNormalizer().updateGlfwViewport(rw, rh, curWinW, curWinH, fallbackScale);
                        }
                    }
                }
            }
            Object screen = hnd.gMcScreen != null ? hnd.gMcScreen.invokeExact(mc) : null;
            frame.putInt(HostAbi.HF_MC_SCREEN_OPEN, (screen != null || isMarrowScreenOpen()) ? 1 : 0);
            syncMcPauseScreen(hnd, screen);
            pollResourceReloadAndSplash(hnd, mc, screen);
            if (hnd.gMcMouse != null && hnd.mMouseGrabbed != null) {
                Object mouse = hnd.gMcMouse.invokeExact(mc);
                if (mouse != null) {
                    frame.putInt(HostAbi.HF_CURSOR_GRABBED, ((boolean) hnd.mMouseGrabbed.invokeExact(mouse)) ? 1 : 0);
                }
            }
            if (hnd.gMcOptions != null && hnd.gOptHideGui != null) {
                Object options = hnd.gMcOptions.invokeExact(mc);
                if (options != null) {
                    boolean hidden = (boolean) hnd.gOptHideGui.invokeExact(options);
                    int state = hidden ? 1 : 0;
                    if (state != this.lastHideGui) {
                        NativeBackend backend = runtime.backend();
                        if (backend.isBound() && !runtime.isShutdown()) {
                            if (backend.setConfig(0L, "hud.hidden", hidden ? "1" : "0") == 0) {
                                this.lastHideGui = state;
                            }
                        }
                    }
                }
            }
            syncTextures(hnd, mc, rfs);
        } catch (Throwable t) {
            handleInvokeError("syncFrameTargetsAndInput", t);
        }
    }

    private void syncMcScreenTypeFlags(Handles hnd, Object screen) {
        int container = 0;
        int creative = 0;
        int creativeSearch = 0;
        int title = 0;
        if (screen != null && hnd != null) {
            if (hnd.clsTitleScreen != null && hnd.clsTitleScreen.isInstance(screen)) {
                title = 1;
                ensureTitleModsButton(hnd, screen);
            }
            if (hnd.clsAbstractContainerScreen != null && hnd.clsAbstractContainerScreen.isInstance(screen)) {
                container = 1;
            }
            if (hnd.clsCreativeModeInventoryScreen != null && hnd.clsCreativeModeInventoryScreen.isInstance(screen)) {
                creative = 1;
                if (isCreativeSearchActive(hnd, screen)) {
                    creativeSearch = 1;
                }
            }
        }
        publishMcScreenTypeFlags(container, creative, creativeSearch, title);
    }

    private boolean isCreativeSearchActive(Handles hnd, Object screen) {
        if (hnd == null || screen == null || hnd.gCreativeSearchBox == null) {
            return false;
        }
        try {
            Object box = hnd.gCreativeSearchBox.invokeExact(screen);
            if (box == null) {
                return false;
            }
            boolean hasVisible = false;
            boolean visible = true;
            if (hnd.mEditBoxIsVisible != null) {
                hasVisible = true;
                visible = (boolean) hnd.mEditBoxIsVisible.invokeExact(box);
                if (!visible) {
                    return false;
                }
            }
            if (hnd.mEditBoxIsFocused != null) {
                return (boolean) hnd.mEditBoxIsFocused.invokeExact(box);
            }
            if (hnd.mScreenGetFocused != null) {
                return hnd.mScreenGetFocused.invokeExact(screen) == box;
            }
            return hasVisible && visible;
        } catch (ClassCastException e) {
            return false;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            handleInvokeError("CreativeModeInventoryScreen.searchBox", t);
            return false;
        }
    }

    /** Keeps the vanilla {@code Mods} button on the title screen. */
    private void ensureTitleModsButton(Handles hnd, Object screen) {
        TitleModsButton mods = this.titleModsButton;
        if (mods == null) {
            TitleModsButton.Handles th = hnd.titleMods;
            if (th == null) {
                return;
            }
            mods = new TitleModsButton(th, new Runnable() {
                @Override
                public void run() {
                    NativeBackend backend = runtime.backend();
                    if (backend != null && backend.isBound() && !runtime.isShutdown()) {
                        backend.setConfig(0L, CFG_UI_MODS_MENU_OPEN, "1");
                    }
                }
            });
            this.titleModsButton = mods;
        }
        try {
            mods.ensure(screen);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            handleInvokeError("TitleScreen.mods", t);
        }
    }

    private void publishMcScreenTypeFlags(int container, int creative, int creativeSearch, int title) {
        if (runtime.isDedicatedServer() || runtime.isShutdown()) {
            return;
        }
        NativeBackend backend = runtime.backend();
        if (backend == null || !backend.isBound()) {
            return;
        }
        if (this.lastScreenFlagsBackend != backend) {
            this.lastScreenFlagsBackend = backend;
            this.lastMcContainerScreen = -1;
            this.lastMcCreativeScreen = -1;
            this.lastMcCreativeSearch = -1;
            this.lastMcTitleScreen = -1;
        }
        if (container != this.lastMcContainerScreen
            && backend.setConfig(0L, CFG_UI_MC_CONTAINER_SCREEN, container != 0 ? "1" : "0") == 0) {
            this.lastMcContainerScreen = container;
        }
        if (creative != this.lastMcCreativeScreen
            && backend.setConfig(0L, CFG_UI_MC_CREATIVE_SCREEN, creative != 0 ? "1" : "0") == 0) {
            this.lastMcCreativeScreen = creative;
        }
        if (creativeSearch != this.lastMcCreativeSearch
            && backend.setConfig(0L, CFG_UI_MC_CREATIVE_SEARCH, creativeSearch != 0 ? "1" : "0") == 0) {
            this.lastMcCreativeSearch = creativeSearch;
        }
        if (title != this.lastMcTitleScreen
            && backend.setConfig(0L, CFG_UI_MC_TITLE_SCREEN, title != 0 ? "1" : "0") == 0) {
            this.lastMcTitleScreen = title;
        }
    }

    private void resetMcScreenTypeFlagsOnInit() {
        if (runtime.isDedicatedServer() || runtime.isShutdown()) {
            return;
        }
        NativeBackend backend = runtime.backend();
        if (backend == null || !backend.isBound()) {
            this.lastScreenFlagsBackend = null;
            this.lastMcContainerScreen = -1;
            this.lastMcCreativeScreen = -1;
            this.lastMcCreativeSearch = -1;
            this.lastMcTitleScreen = -1;
            return;
        }
        publishMcScreenTypeFlags(0, 0, 0, 0);
    }

    private void resetMcScreenTypeFlagsOnTeardown() {
        if (this.lastScreenFlagsBackend != null) {
            publishMcScreenTypeFlags(0, 0, 0, 0);
        }
        this.lastScreenFlagsBackend = null;
        this.lastMcContainerScreen = -1;
        this.lastMcCreativeScreen = -1;
        this.lastMcCreativeSearch = -1;
        this.lastMcTitleScreen = -1;
    }

    private void syncMcPauseScreen(Handles hnd, Object screen) {
        if (screen != null && marrowScreenOpen) {
            marrowScreenOpen = false;
            marrowScreenId = 0;
        }
        syncMcScreenTypeFlags(hnd, screen);
        if (hnd == null || hnd.mScreenIsPause == null) {
            return;
        }
        boolean paused = false;
        if (screen != null) {
            try {
                paused = (boolean) hnd.mScreenIsPause.invokeExact(screen);
            } catch (ClassCastException e) {
                return;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                handleInvokeError("Screen.isPauseScreen", t);
                return;
            }
        }
        int state = paused ? 1 : 0;
        if (state != this.lastMcPauseScreen) {
            NativeBackend backend = runtime.backend();
            if (backend.isBound() && !runtime.isShutdown()) {
                if (backend.setConfig(0L, CFG_UI_MC_PAUSE_SCREEN, paused ? "1" : "0") == 0) {
                    this.lastMcPauseScreen = state;
                }
            }
        }
    }

    private int resolveFallbackGuiScale(Handles hnd, Object mc) {
        if (hnd != null && mc != null && hnd.mMcWindow != null && hnd.mWinGuiScale != null) {
            try {
                Object win = hnd.mMcWindow.invokeExact(mc);
                if (win != null) {
                    int scale = (int) Math.round((double) hnd.mWinGuiScale.invokeExact(win));
                    if (scale >= InputDpiNormalizer.MIN_GUI_SCALE) {
                        return scale;
                    }
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                handleInvokeError("Window.getGuiScale", t);
            }
        }
        int prev = runtime.inputNormalizer().getCurrentViewport().intGuiScale;
        return prev >= InputDpiNormalizer.MIN_GUI_SCALE ? prev : InputDpiNormalizer.MIN_GUI_SCALE;
    }

    private void syncViewport(Handles hnd, Object mc) {
        if (hnd.mMcWindow == null) {
            return;
        }
        try {
            Object win = hnd.mMcWindow.invokeExact(mc);
            if (win == null) {
                return;
            }
            if (hnd.mWinHandle != null) {
                this.windowHandle = (long) hnd.mWinHandle.invokeExact(win);
            }
            if (hnd.mWinWidth != null && hnd.mWinHeight != null
                && hnd.mWinScreenWidth != null && hnd.mWinScreenHeight != null) {
                int fbW = (int) hnd.mWinWidth.invokeExact(win);
                int fbH = (int) hnd.mWinHeight.invokeExact(win);
                int winW = (int) hnd.mWinScreenWidth.invokeExact(win);
                int winH = (int) hnd.mWinScreenHeight.invokeExact(win);
                int scale = hnd.mWinGuiScale != null
                    ? (int) Math.max(0L, Math.round((double) hnd.mWinGuiScale.invokeExact(win)))
                    : 0;
                if (fbW > 0 && fbH > 0) {
                    runtime.inputNormalizer().updateGlfwViewport(fbW, fbH, winW > 0 ? winW : fbW, winH > 0 ? winH : fbH, scale);
                }
            }
        } catch (Throwable t) {
            handleInvokeError("Window.syncViewport", t);
        }
    }

    private void syncTextures(Handles hnd, Object mc, RenderFrameSync rfs) {
        try {
            Object texMgr = (hnd.mMcTextureManager != null) ? hnd.mMcTextureManager.invokeExact(mc) : null;
            if (texMgr != null && hnd.mTmGetTexture != null && hnd.mTexGetId != null) {
                Object atlasLoc = resolveBlocksAtlasLocation(hnd);
                if (atlasLoc != null) {
                    Object atlasTex = hnd.mTmGetTexture.invokeExact(texMgr, atlasLoc);
                    if (atlasTex != null) {
                        rfs.setTerrainAtlasTexId((int) hnd.mTexGetId.invokeExact(atlasTex));
                    }
                }
            }
            Object gr = hnd.gMcGameRenderer != null ? hnd.gMcGameRenderer.invokeExact(mc) : null;
            if (gr != null && hnd.mGrLightTexture != null) {
                Object lt = hnd.mGrLightTexture.invokeExact(gr);
                if (lt != null) {
                    int lmId = readLightmapTexId(hnd, texMgr, lt);
                    if (lmId >= 0) {
                        rfs.setLightmapTexId(lmId);
                    }
                }
            }
        } catch (Throwable t) {
            handleInvokeError("syncTextures", t);
        }
    }

    private Object resolveBlocksAtlasLocation(Handles hnd) throws Throwable {
        Object cached = cachedBlocksAtlasLoc;
        if (cached != null) {
            return cached;
        }
        Object loc = null;
        if (hnd.gAtlasLocationBlocks != null) {
            loc = hnd.gAtlasLocationBlocks.invokeExact();
        }
        if (loc == null && hnd.mRlTryParse != null) {
            loc = hnd.mRlTryParse.invokeExact(BLOCKS_ATLAS_ID);
        }
        if (loc != null) {
            cachedBlocksAtlasLoc = loc;
        }
        return loc;
    }

    private int readLightmapTexId(Handles hnd, Object texMgr, Object lightTexture) throws Throwable {
        if (hnd.gLtDynamicTex != null && hnd.mTexGetId != null) {
            Object dynTex = hnd.gLtDynamicTex.invokeExact(lightTexture);
            if (dynTex != null) {
                return (int) hnd.mTexGetId.invokeExact(dynTex);
            }
        }
        if (texMgr != null && hnd.gLtTexLoc != null && hnd.mTmGetTexture != null && hnd.mTexGetId != null) {
            Object loc = hnd.gLtTexLoc.invokeExact(lightTexture);
            if (loc != null) {
                Object tex = hnd.mTmGetTexture.invokeExact(texMgr, loc);
                if (tex != null) {
                    return (int) hnd.mTexGetId.invokeExact(tex);
                }
            }
        }
        return -1;
    }

    private void syncWorldAndCamera(Handles hnd, Object mc, Object hookTarget, float partialTick, boolean force) {
        long curFrame = runtime.frameCount();
        if (!force && curFrame == lastWorldSyncFrame) {
            return;
        }
        lastWorldSyncFrame = curFrame;
        RenderFrameSync rfs = runtime.renderFrameSync();
        OffHeapRegion frame = runtime.hostFrame();
        rfs.setPartialTick(partialTick);
        try {
            Object lvl = (mc != null && hnd.gMcLevel != null) ? hnd.gMcLevel.invoke(mc) : null;
            if (mc != null && hnd.gMcLevel != null) {
                WeakReference<Object> prevRef = this.lastObservedClientLevel;
                Object prevLvl = prevRef != null ? prevRef.get() : null;
                if (lvl != prevLvl) {
                    this.lastObservedClientLevel = lvl != null ? new WeakReference<Object>(lvl) : null;
                    VesselPatchHooks.invalidateRenderFactorCaches();
                    if (prevLvl != null || lvl == null) {
                        standingChunkIngestedThisWorld = false;
                        firstWorldFrameMarkedThisWorld = false;
                        lastWasReceivingScreen = false;
                        receivingScreenTicks = 0;
                        hasLastCamPos = false;
                        clearPendingIngestRetry();
                        clearPendingLightRetry();
                        if (marrowScreenOpen) {
                            applyMarrowScreenWorldBoundaryClose(lvl != null);
                        }
                    }
                }
            }
            if (lvl == null && mc != null && hnd.gMcLevel != null) {
                requestDestroyShadowResources(false);
                requestReleaseChunkEntitySidecars(false);
            }
            boolean hasWorldTime = false;
            long worldTime = 0L;
            if (lvl != null) {
                if (hnd.mLevelDayTime != null) {
                    worldTime = (long) hnd.mLevelDayTime.invoke(lvl);
                    hasWorldTime = true;
                    frame.putLong(HostAbi.HF_WORLD_TIME_TICKS, worldTime);
                }
                if (hnd.mLevelRain != null) {
                    frame.putFloat(HostAbi.HF_RAIN_STRENGTH, (float) hnd.mLevelRain.invoke(lvl, partialTick));
                }
                if (hnd.mLevelThunder != null) {
                    frame.putFloat(HostAbi.HF_THUNDER_STRENGTH, (float) hnd.mLevelThunder.invoke(lvl, partialTick));
                }
                frame.putInt(HostAbi.HF_DIMENSION_ID, readDimensionId(hnd, lvl));
            }
            Object player = (mc != null && hnd.gMcPlayer != null) ? hnd.gMcPlayer.invoke(mc) : null;
            if (player != null) {
                long eid = readEntityId(hnd, player);
                if (eid != 0L) {
                    frame.putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, eid);
                }
                if (hnd.mLivingHealth != null) {
                    frame.putFloat(HostAbi.HF_PLAYER_HEALTH, (float) hnd.mLivingHealth.invoke(player));
                }
                syncHeldItem(hnd, player, null, frame);
            } else if (mc != null && hnd.gMcPlayer != null) {
                frame.putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, 0L);
            }
            boolean hasCamPos = false;
            float rdBlocks = 0.0f;
            Object gr = (mc != null && hnd.gMcGameRenderer != null) ? hnd.gMcGameRenderer.invokeExact(mc) : null;
            if (gr == null && hookTarget != null && hnd.clsGameRenderer != null && hnd.clsGameRenderer.isInstance(hookTarget)) {
                gr = hookTarget;
            }
            if (gr != null) {
                if (hnd.mGrRenderDistance != null) {
                    float rd = (float) hnd.mGrRenderDistance.invoke(gr);
                    if (Float.isFinite(rd) && rd > 0.0f) {
                        rdBlocks = rd;
                        rfs.setRenderDistanceBlocks(rd);
                        frame.putFloat(HostAbi.HF_RENDER_DISTANCE, rd);
                    }
                }
                if (hnd.mGrDepthFar != null) {
                    float df = (float) hnd.mGrDepthFar.invoke(gr);
                    if (df > DEFAULT_NEAR_PLANE) {
                        rfs.setDepthRange(DEFAULT_NEAR_PLANE, df);
                    }
                } else if (rdBlocks > DEFAULT_NEAR_PLANE) {
                    rfs.setDepthRange(DEFAULT_NEAR_PLANE, rdBlocks * 4.0f);
                }
                if (hnd.mGrMainCamera != null) {
                    Object cam = hnd.mGrMainCamera.invoke(gr);
                    if (cam != null) {
                        hasCamPos = syncCamera(hnd, cam, rfs, frame);
                    }
                }
            }
            if (rdBlocks <= 0.0f && mc != null && hnd.gMcOptions != null && hnd.mOptEffectiveRenderDistance != null) {
                Object opts = hnd.gMcOptions.invokeExact(mc);
                if (opts != null) {
                    int chunks = (int) hnd.mOptEffectiveRenderDistance.invokeExact(opts);
                    if (chunks > 0) {
                        float blocks = (float) chunks * 16.0f;
                        rfs.setRenderDistanceBlocks(blocks);
                        frame.putFloat(HostAbi.HF_RENDER_DISTANCE, blocks);
                    }
                }
            }
            if (force && lvl != null && player != null && runtime.isShaderPackActive()) {
                syncShaderEnvironment(hnd, lvl, player, worldTime, hasWorldTime, partialTick, hasCamPos, frame);
            }
        } catch (Throwable t) {
            handleInvokeError("syncWorldAndCamera", t);
        }
    }

    private void syncShaderEnvironment(
        Handles hnd,
        Object lvl,
        Object player,
        long worldTime,
        boolean hasWorldTime,
        float partialTick,
        boolean hasCamPos,
        OffHeapRegion frame
    ) {
        shaderEnvSyncedThisFrame = true;
        float clampedPt = Float.isFinite(partialTick) ? Math.max(0.0f, Math.min(1.0f, partialTick)) : 0.0f;
        try {
            if (hnd.mLevelSunAngle != null) {
                float rad = (float) hnd.mLevelSunAngle.invoke(lvl, clampedPt);
                if (Float.isFinite(rad)) {
                    frame.putFloat(HostAbi.HF_SUN_ANGLE_RAD, rad);
                }
            } else if (hnd.mLevelTimeOfDay != null) {
                float frac = (float) hnd.mLevelTimeOfDay.invoke(lvl, clampedPt);
                if (Float.isFinite(frac)) {
                    frame.putFloat(HostAbi.HF_SUN_ANGLE_RAD, (float) (frac * (Math.PI * 2.0d)));
                }
            } else if (hasWorldTime) {
                frame.putFloat(HostAbi.HF_SUN_ANGLE_RAD, computeSunAngleRad(worldTime, clampedPt));
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_SUN_ANGLE_ERR", "Failed reading sun angle: " + t.getMessage());
        }

        if (hnd.cBlockPos != null && hnd.mLevelGetLightEngine != null
            && hnd.mLightGetLayerListener != null && hnd.mLayerLightGetLightValue != null) {
            try {
                boolean hasEye = hasCamPos;
                double ex = camPosScratch[0];
                double ey = camPosScratch[1];
                double ez = camPosScratch[2];
                if (!hasEye && hnd.mEntGetX != null && hnd.mEntGetY != null && hnd.mEntGetZ != null) {
                    ex = (double) hnd.mEntGetX.invoke(player);
                    ey = hnd.mEntGetEyeY != null
                        ? (double) hnd.mEntGetEyeY.invoke(player)
                        : ((double) hnd.mEntGetY.invoke(player) + DEFAULT_PLAYER_EYE_HEIGHT);
                    ez = (double) hnd.mEntGetZ.invoke(player);
                    hasEye = true;
                }
                if (hasEye) {
                    Object lightEngine = hnd.mLevelGetLightEngine.invoke(lvl);
                    if (lightEngine != null) {
                        int bx = (int) Math.floor(ex);
                        int by = (int) Math.floor(ey);
                        int bz = (int) Math.floor(ez);
                        Object pos = cachedEyeBlockPos;
                        if (pos == null || cachedEyeBlockPosLoader != hnd.loader
                            || bx != lastEyeBx || by != lastEyeBy || bz != lastEyeBz) {
                            pos = hnd.cBlockPos.invoke(bx, by, bz);
                            cachedEyeBlockPos = pos;
                            cachedEyeBlockPosLoader = hnd.loader;
                            lastEyeBx = bx;
                            lastEyeBy = by;
                            lastEyeBz = bz;
                        }
                        if (pos != null) {
                            int blk = 0;
                            int sky = 0;
                            if (hnd.gLightLayerBlock != null) {
                                Object blkLayer = hnd.gLightLayerBlock.invoke();
                                if (blkLayer != null) {
                                    Object listener = hnd.mLightGetLayerListener.invoke(lightEngine, blkLayer);
                                    if (listener != null) {
                                        blk = (int) hnd.mLayerLightGetLightValue.invoke(listener, pos);
                                    }
                                }
                            }
                            if (hnd.gLightLayerSky != null) {
                                Object skyLayer = hnd.gLightLayerSky.invoke();
                                if (skyLayer != null) {
                                    Object listener = hnd.mLightGetLayerListener.invoke(lightEngine, skyLayer);
                                    if (listener != null) {
                                        sky = (int) hnd.mLayerLightGetLightValue.invoke(listener, pos);
                                    }
                                }
                            }
                            // OptiFine/Iris eyeBrightness lightmap scale: 0..15 -> 0..240 (level << 4).
                            frame.putInt(HostAbi.HF_EYE_BLOCK_LIGHT, clampLight15(blk) << 4);
                            frame.putInt(HostAbi.HF_EYE_SKY_LIGHT, clampLight15(sky) << 4);
                        }
                    }
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logOnceInfo("MC21_EYE_LIGHT_ERR", "Failed reading eye light: " + t.getMessage());
            }
        }

        float nightVision = 0.0f;
        if (hnd.gMobEffectsNightVision != null && hnd.mLivingHasEffect != null) {
            try {
                Object nvHolder = hnd.gMobEffectsNightVision.invoke();
                if (nvHolder != null && (boolean) hnd.mLivingHasEffect.invoke(player, nvHolder)) {
                    nightVision = 1.0f;
                    if (hnd.mGrNightVisionScale != null) {
                        float scale = (float) hnd.mGrNightVisionScale.invoke(player, clampedPt);
                        if (Float.isFinite(scale)) {
                            nightVision = Math.max(0.0f, Math.min(1.0f, scale));
                        }
                    } else if (hnd.mLivingGetEffect != null && hnd.mEffectGetDuration != null) {
                        Object eff = hnd.mLivingGetEffect.invoke(player, nvHolder);
                        if (eff != null) {
                            int dur = (int) hnd.mEffectGetDuration.invoke(eff);
                            nightVision = nightVisionFromDuration(dur, clampedPt);
                        }
                    }
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logOnceInfo("MC21_NIGHT_VISION_ERR", "Failed reading night vision: " + t.getMessage());
            }
        }
        frame.putFloat(HostAbi.HF_NIGHT_VISION, nightVision);
    }

    private static float computeSunAngleRad(long worldTimeTicks, float partialTick) {
        double d0 = (((double) worldTimeTicks + partialTick) / 24000.0d) - 0.25d;
        double d = d0 - Math.floor(d0);
        double e = 0.5d - Math.cos(d * Math.PI) * 0.5d;
        return (float) (((d * 2.0d + e) / 3.0d) * (Math.PI * 2.0d));
    }

    private static float nightVisionFromDuration(int duration, float partialTick) {
        if (duration < 0 || duration > 200) {
            return 1.0f;
        }
        float v = 0.7f + (float) Math.sin(((double) duration - partialTick) * Math.PI * 0.2d) * 0.3f;
        return Math.max(0.0f, Math.min(1.0f, v));
    }

    private static int clampLight15(int v) {
        return v < 0 ? 0 : (v > 15 ? 15 : v);
    }

    private boolean syncCamera(Handles hnd, Object cam, RenderFrameSync rfs, OffHeapRegion frame) throws Throwable {
        boolean hasPos = false;
        if (hnd.mCamPos != null && hnd.gVecX != null && hnd.gVecY != null && hnd.gVecZ != null) {
            Object v = hnd.mCamPos.invoke(cam);
            if (v != null) {
                double x = (double) hnd.gVecX.invoke(v);
                double y = (double) hnd.gVecY.invoke(v);
                double z = (double) hnd.gVecZ.invoke(v);
                camPosScratch[0] = x;
                camPosScratch[1] = y;
                camPosScratch[2] = z;
                lastCamX = x;
                lastCamY = y;
                lastCamZ = z;
                hasLastCamPos = true;
                hasPos = true;
                float pitch = hnd.mCamXRot != null ? (float) hnd.mCamXRot.invoke(cam) : 0.0f;
                float yaw = hnd.mCamYRot != null ? (float) hnd.mCamYRot.invoke(cam) : 0.0f;
                rfs.setCamera(x, y, z, yaw, pitch);
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS, (int) Math.floor(x));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L, (int) Math.floor(y));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 8L, (int) Math.floor(z));
            }
        }
        if (hnd.mCamFluidInCamera != null) {
            rfs.setEyeInWater(mapFogType(hnd.mCamFluidInCamera.invoke(cam)));
        }
        return hasPos;
    }

    private void syncWorldMatrices(Object mv, Object proj) {
        RenderFrameSync rfs = runtime.renderFrameSync();
        OffHeapRegion frame = runtime.hostFrame();
        boolean shadersOn = runtime.shaderGbufferBridge().isEnabled();
        if (mv != null && readMatrix4f(mv, mvScratch)) {
            rfs.setModelView(mvScratch);
            if (shadersOn && invertMatrix4f(mv, invScratch)) {
                writeFloatArray(frame, HostAbi.HF_GBUFFER_MV_INV, invScratch);
            }
        }
        if (proj != null && readMatrix4f(proj, projScratch)) {
            rfs.setProjection(projScratch);
            if (shadersOn && invertMatrix4f(proj, invScratch)) {
                writeFloatArray(frame, HostAbi.HF_GBUFFER_PROJ_INV, invScratch);
            }
        }
        if (shadersOn || runtime.isShaderPackActive()) {
            syncShaderEnvironmentColors();
        }
    }

    private void syncShaderEnvironmentColors() {
        Handles hnd = handles;
        if (hnd == null && minecraftInstance != null) {
            hnd = ensureHandles(minecraftInstance);
        }
        if (hnd == null) {
            return;
        }
        ShaderGbufferBridge.ShaderFrameUniforms u = runtime.shaderGbufferBridge().getUniforms();
        float fogR = u.fogColor[0];
        float fogG = u.fogColor[1];
        float fogB = u.fogColor[2];
        float skyR = u.skyColor[0];
        float skyG = u.skyColor[1];
        float skyB = u.skyColor[2];
        float fogStart = u.fogStart;
        float fogEnd = u.fogEnd;
        boolean anyRead = false;
        try {
            boolean readFog = false;
            if (hnd.mRsGetShaderFogColor != null) {
                float[] fc = (float[]) hnd.mRsGetShaderFogColor.invokeExact();
                if (fc != null && fc.length >= 3) {
                    fogR = fc[0];
                    fogG = fc[1];
                    fogB = fc[2];
                    readFog = true;
                    anyRead = true;
                }
            }
            if (!readFog && hnd.gFogRed != null && hnd.gFogGreen != null && hnd.gFogBlue != null) {
                fogR = (float) hnd.gFogRed.invoke();
                fogG = (float) hnd.gFogGreen.invoke();
                fogB = (float) hnd.gFogBlue.invoke();
                anyRead = true;
            }
            if (hnd.mRsGetShaderFogStart != null) {
                fogStart = (float) hnd.mRsGetShaderFogStart.invokeExact();
                anyRead = true;
            }
            if (hnd.mRsGetShaderFogEnd != null) {
                fogEnd = (float) hnd.mRsGetShaderFogEnd.invokeExact();
                anyRead = true;
            }
            Object mc = minecraftInstance;
            if (mc != null && hnd.mClientLevelGetSkyColor != null && hnd.gMcLevel != null
                && hnd.gMcGameRenderer != null && hnd.mGrMainCamera != null && hnd.mCamPos != null
                && hnd.gVecX != null && hnd.gVecY != null && hnd.gVecZ != null) {
                Object lvl = hnd.gMcLevel.invoke(mc);
                if (lvl != null && (hnd.clsClientLevel == null || hnd.clsClientLevel.isInstance(lvl))) {
                    Object gr = hnd.gMcGameRenderer.invokeExact(mc);
                    Object cam = gr != null ? hnd.mGrMainCamera.invoke(gr) : null;
                    Object camPos = cam != null ? hnd.mCamPos.invoke(cam) : null;
                    if (camPos != null) {
                        float pt = runtime.renderFrameSync().getPartialTick();
                        float clampedPt = Float.isFinite(pt) ? Math.max(0.0f, Math.min(1.0f, pt)) : 0.0f;
                        Object skyVec = hnd.mClientLevelGetSkyColor.invoke(lvl, camPos, clampedPt);
                        if (skyVec != null) {
                            skyR = (float) (double) hnd.gVecX.invoke(skyVec);
                            skyG = (float) (double) hnd.gVecY.invoke(skyVec);
                            skyB = (float) (double) hnd.gVecZ.invoke(skyVec);
                            anyRead = true;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_SHADER_ENV_COLOR_ERR", "Failed reading shader fog/sky colors: " + t.getMessage());
        }
        if (anyRead) {
            runtime.setShaderEnvironmentColors(fogR, fogG, fogB, skyR, skyG, skyB, fogStart, fogEnd);
        }
    }

    private boolean readMatrix4f(Object mat, float[] dst) {
        try {
            Class<?> cls = mat.getClass();
            if (cls != boundMatClass) {
                Method mGet = cls.getMethod("get", float[].class);
                mhMatGet = lookup.unreflect(mGet)
                    .asType(MethodType.methodType(Object.class, Object.class, float[].class));
                Method mInv = null;
                try {
                    mInv = cls.getMethod("invert", cls);
                } catch (NoSuchMethodException e) {
                    diag.info("MC21_MAT_NO_INVERT", "Matrix class " + cls.getName() + " lacks invert(self): " + e.getMessage());
                }
                mhMatInvert = mInv != null
                    ? lookup.unreflect(mInv)
                        .asType(MethodType.methodType(Object.class, Object.class, Object.class))
                    : null;
                invMatrixTmp = mInv != null ? cls.getConstructor().newInstance() : null;
                boundMatClass = cls;
            }
            if (mhMatGet == null) {
                return false;
            }
            Object ignored = mhMatGet.invokeExact(mat, dst);
            return true;
        } catch (Throwable t) {
            handleInvokeError("Matrix4f.get", t);
            return false;
        }
    }

    private boolean invertMatrix4f(Object mat, float[] dst) {
        if (mhMatInvert == null || invMatrixTmp == null || mhMatGet == null) {
            return false;
        }
        try {
            Object inv = mhMatInvert.invokeExact(mat, invMatrixTmp);
            if (inv == null) {
                return false;
            }
            Object ignored = mhMatGet.invokeExact(inv, dst);
            return true;
        } catch (Throwable t) {
            handleInvokeError("Matrix4f.invert", t);
            return false;
        }
    }

    private static void writeFloatArray(OffHeapRegion frame, long baseOffset, float[] src) {
        for (int i = 0; i < src.length; i++) {
            frame.putFloat(baseOffset + (i * 4L), src[i]);
        }
    }

    private float readPartialTick(Handles hnd, Object mc, float fallback) {
        if (hnd == null || mc == null || hnd.mMcTimer == null || hnd.mDeltaPartial == null) {
            return fallback;
        }
        try {
            Object timer = hnd.mMcTimer.invoke(mc);
            if (timer != null) {
                return (float) hnd.mDeltaPartial.invoke(timer, Boolean.FALSE);
            }
        } catch (Throwable t) {
            handleInvokeError("Minecraft.getTimer", t);
        }
        return fallback;
    }

    private int consumeFrameOut() {
        OffHeapRegion frame = runtime.hostFrame();
        int cur = frame.getInt(HostAbi.HF_OUT_FLAGS);
        int bits = cur & (HostAbi.OUT_MOVEMENT_OVERRIDE | HostAbi.OUT_SET_ANGLES);
        if (bits != 0) {
            frame.putInt(HostAbi.HF_OUT_FLAGS, cur & ~bits);
        }
        return bits;
    }

    private boolean synthKey(int code) {
        int w = code >>> 6;
        return ((runtime.hostFrame().getLong(HostAbi.HF_KEY_BITMAP + (long) w * 8L) & ~prevKeys[w])
            & (1L << (code & 63))) != 0L;
    }

    private void applyVirtualMovement(Handles hnd, Object mc, int mf, boolean suppressSyntheticInput) {
        if (suppressSyntheticInput || marrowScreenOpen) {
            if (virtualInputActive) {
                releaseVirtualInput();
            }
            OffHeapRegion f = runtime.hostFrame();
            if (f != null && f.address() != 0L) {
                prevSynthKeyE = synthKey(GLFW_KEY_E);
                prevSynthKeyEsc = synthKey(InputDpiNormalizer.KEY_ESCAPE);
                prevSynthKeyF1 = synthKey(GLFW_KEY_F1);
                int mb = f.getInt(HostAbi.HF_MOUSE_BUTTONS) & ~mouseButtonsMask;
                prevBotAtk = (mb & 1) != 0;
                prevBotUse = (mb & 2) != 0;
            } else {
                prevSynthKeyE = false;
                prevSynthKeyEsc = false;
                prevSynthKeyF1 = false;
            }
            return;
        }
        OffHeapRegion frame = runtime.hostFrame();
        try {
            Object pl = hnd.gMcPlayer != null ? hnd.gMcPlayer.invoke(mc) : null;
            if (pl != null) {
                float fs = frame.getFloat(HostAbi.HF_OUT_MOVE_FLY_SPEED);
                if (((mf & (MOVE_ALLOW_FLIGHT | MOVE_FLYING)) != 0 || fs > 0.0f) && hnd.mPlayerGetAbilities != null) {
                    Object ab = hnd.mPlayerGetAbilities.invoke(pl);
                    if (ab != null) {
                        if ((mf & MOVE_ALLOW_FLIGHT) != 0 && hnd.sAbMayfly != null) {
                            hnd.sAbMayfly.invoke(ab, true);
                        }
                        if ((mf & MOVE_FLYING) != 0 && hnd.sAbFlying != null) {
                            hnd.sAbFlying.invoke(ab, true);
                        }
                        if (fs > 0.0f && Float.isFinite(fs) && hnd.mAbSetFlySpeed != null) {
                            hnd.mAbSetFlySpeed.invoke(ab, fs);
                        }
                    }
                }
                if ((mf & MOVE_SET_THRUST) != 0 && hnd.mEntSetDelta != null) {
                    float tx = frame.getFloat(HostAbi.HF_OUT_MOVE_THRUST);
                    float ty = frame.getFloat(HostAbi.HF_OUT_MOVE_THRUST + 4L);
                    float tz = frame.getFloat(HostAbi.HF_OUT_MOVE_THRUST + 8L);
                    if (Float.isFinite(tx) && Float.isFinite(ty) && Float.isFinite(tz)) {
                        hnd.mEntSetDelta.invoke(pl, (double) tx, (double) ty, (double) tz);
                    }
                }
            }
            int mb = frame.getInt(HostAbi.HF_MOUSE_BUTTONS) & ~mouseButtonsMask;
            int mask = (((mf & MOVE_FORWARD) != 0 || synthKey(87)) ? 1 : 0)
                | (((mf & MOVE_BACK) != 0 || synthKey(83)) ? 2 : 0)
                | (((mf & MOVE_LEFT) != 0 || synthKey(65)) ? 4 : 0)
                | (((mf & MOVE_RIGHT) != 0 || synthKey(68)) ? 8 : 0)
                | (((mf & MOVE_JUMP) != 0 || synthKey(32)) ? 16 : 0)
                | (((mf & MOVE_SNEAK) != 0 || synthKey(340)) ? 32 : 0)
                | (((mf & MOVE_SPRINT) != 0 || synthKey(341)) ? 64 : 0)
                | (((mf & MOVE_ATTACK) != 0 || (mb & 1) != 0) ? 128 : 0)
                | (((mf & MOVE_USE) != 0 || (mb & 2) != 0) ? 256 : 0);
            if (mask != 0 || virtualInputActive) {
                setBotKeys(hnd, mc, mask, pl);
                virtualInputActive = (mask != 0);
            }
            for (int s = 0; s < 9; s++) {
                if (synthKey(49 + s)) {
                    selectHotbarSlot(s);
                    break;
                }
            }
            boolean synthE = synthKey(GLFW_KEY_E);
            boolean synthEsc = synthKey(InputDpiNormalizer.KEY_ESCAPE);
            boolean synthF1 = synthKey(GLFW_KEY_F1);
            if (synthE && !prevSynthKeyE) {
                dispatchSyntheticKeyTap(hnd, mc, GLFW_KEY_E, pl);
            }
            if (synthEsc && !prevSynthKeyEsc) {
                dispatchSyntheticKeyTap(hnd, mc, InputDpiNormalizer.KEY_ESCAPE, pl);
            }
            if (synthF1 && !prevSynthKeyF1) {
                dispatchSyntheticKeyTap(hnd, mc, GLFW_KEY_F1, pl);
            }
            prevSynthKeyE = synthE;
            prevSynthKeyEsc = synthEsc;
            prevSynthKeyF1 = synthF1;
        } catch (Throwable t) {
            handleInvokeError("applyVirtualMovement", t);
        }
    }

    private void setBotKeys(Handles hnd, Object mc, int mask, Object pl) throws Throwable {
        if (hnd.gMcOptions != null && hnd.mKeySetDown != null) {
            Object options = hnd.gMcOptions.invokeExact(mc);
            if (options != null) {
                for (int i = 0; i < hnd.movementKeyGetters.length; i++) {
                    MethodHandle getter = hnd.movementKeyGetters[i];
                    if (getter == null) {
                        continue;
                    }
                    Object mapping = getter.invoke(options);
                    if (mapping != null) {
                        hnd.mKeySetDown.invoke(mapping, (mask & (1 << i)) != 0);
                    }
                }
            }
        }
        boolean atk = (mask & 128) != 0;
        boolean use = (mask & 256) != 0;
        if (pl != null && readScreen(hnd, mc) == null) {
            if (((atk && !prevBotAtk) || (use && !prevBotUse)) && hnd.gMcGameRenderer != null && hnd.mGrPick != null) {
                Object gr = hnd.gMcGameRenderer.invokeExact(mc);
                if (gr != null) {
                    hnd.mGrPick.invoke(gr, 1.0f);
                }
            }
            if (atk && !prevBotAtk && hnd.mMcStartAttack != null) {
                hnd.mMcStartAttack.invoke(mc);
            }
            if (use && !prevBotUse && hnd.mMcStartUse != null) {
                hnd.mMcStartUse.invoke(mc);
            }
        }
        prevBotAtk = atk;
        prevBotUse = use;
    }

    private void dispatchSyntheticKeyTap(Handles hnd, Object mc, int key, Object pl) throws Throwable {
        if (hnd.gMcKeyboard == null || hnd.mKbKeyPress == null) {
            return;
        }
        if (pl == null && readScreen(hnd, mc) == null) {
            return;
        }
        Object kb = hnd.gMcKeyboard.invoke(mc);
        if (kb == null) {
            return;
        }
        long win = this.windowHandle;
        if (win == 0L && hnd.mMcWindow != null && hnd.mWinHandle != null) {
            Object winObj = hnd.mMcWindow.invokeExact(mc);
            if (winObj != null) {
                win = (long) hnd.mWinHandle.invokeExact(winObj);
                if (win != 0L) {
                    this.windowHandle = win;
                }
            }
        }
        if (win == 0L) {
            return;
        }
        dispatchingSyntheticKey = true;
        try {
            hnd.mKbKeyPress.invoke(kb, win, key, 0, InputDpiNormalizer.KEY_ACTION_PRESS, 0);
            hnd.mKbKeyPress.invoke(kb, win, key, 0, InputDpiNormalizer.KEY_ACTION_RELEASE, 0);
        } finally {
            dispatchingSyntheticKey = false;
        }
    }

    private void releaseVirtualInput() {
        virtualInputActive = false;
        prevBotAtk = false;
        prevBotUse = false;
        prevSynthKeyE = false;
        prevSynthKeyEsc = false;
        prevSynthKeyF1 = false;
        releaseHeldGameKeys();
        OffHeapRegion frame = runtime.hostFrame();
        for (int i = 0; i < 8; i++) {
            frame.putLong(HostAbi.HF_KEY_BITMAP + (long) i * 8L, prevKeys[i]);
        }
        frame.putInt(HostAbi.HF_MOUSE_BUTTONS, mouseButtonsMask);
    }

    private void applyPlayerAngles(Handles hnd, Object mc, float yaw, float pitch) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch) || hnd.gMcPlayer == null) {
            return;
        }
        float clampedPitch = Math.max(-90.0f, Math.min(90.0f, pitch));
        try {
            Object player = hnd.gMcPlayer.invoke(mc);
            if (player != null) {
                if (hnd.mEntSetYRot != null) {
                    hnd.mEntSetYRot.invoke(player, yaw);
                }
                if (hnd.mEntSetXRot != null) {
                    hnd.mEntSetXRot.invoke(player, clampedPitch);
                }
                if (hnd.mEntSetYHeadRot != null) {
                    hnd.mEntSetYHeadRot.invoke(player, yaw);
                }
                if (hnd.sEntYRotO != null) {
                    hnd.sEntYRotO.invoke(player, yaw);
                }
                if (hnd.sEntXRotO != null) {
                    hnd.sEntXRotO.invoke(player, clampedPitch);
                }
            }
        } catch (Throwable t) {
            handleInvokeError("applyPlayerAngles", t);
        }
    }

    private void applyClientControlOutputs(Object mc, int outFlags) {
        applyClientControlOutputs(mc, outFlags, false);
    }

    private void applyClientControlOutputs(Object mc, int outFlags, boolean suppressSyntheticInput) {
        Object inst = mc != null ? mc : minecraftInstance;
        Handles hnd = handles != null ? handles : ensureHandles(inst);
        if (inst == null || hnd == null) {
            return;
        }
        mc = inst;
        applyCameraOverrideIfActive(hnd, mc, outFlags);
        if ((outFlags & HostAbi.OUT_GRAB_CURSOR) != 0) {
            handleCursor(0);
        } else if ((outFlags & HostAbi.OUT_UNGRAB_CURSOR) != 0) {
            handleCursor(1);
        }
        boolean moveOvr = (outFlags & HostAbi.OUT_MOVEMENT_OVERRIDE) != 0;
        int mf = moveOvr ? runtime.hostFrame().getInt(HostAbi.HF_OUT_MOVE_FLAGS) : 0;
        if (!runtime.renderFrameSync().isCameraOverrideActive()
            && ((outFlags & HostAbi.OUT_SET_ANGLES) != 0 || (mf & MOVE_SET_ANGLES) != 0)) {
            OffHeapRegion frame = runtime.hostFrame();
            applyPlayerAngles(
                hnd,
                mc,
                frame.getFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH),
                frame.getFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH + 4L));
        }
        if (moveOvr) {
            applyVirtualMovement(hnd, mc, mf, suppressSyntheticInput);
        }
        int quitBits = outFlags | runtime.hostFrame().getInt(HostAbi.HF_OUT_FLAGS);
        if ((quitBits & HostAbi.OUT_QUIT) != 0 && !quitRequested && hnd.mMcStop != null) {
            quitRequested = true;
            try {
                hnd.mMcStop.invoke(mc);
            } catch (Throwable t) {
                handleInvokeError("Minecraft.stop", t);
            }
        }
    }

    private void applyCameraOverrideIfActive(Handles hnd, Object mc, int outFlags) {
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (!rfs.isCameraOverrideActive() || hnd == null || mc == null) {
            return;
        }
        RenderFrameSync.CameraOverride ov = rfs.getActiveOverride();
        if (!ov.active || !ov.isValid()) {
            return;
        }
        try {
            if (hnd.gMcGameRenderer != null && hnd.mGrMainCamera != null) {
                Object gr = hnd.gMcGameRenderer.invokeExact(mc);
                Object cam = gr != null ? hnd.mGrMainCamera.invoke(gr) : null;
                if (cam != null) {
                    if (hnd.mCamSetPos != null) {
                        hnd.mCamSetPos.invoke(cam, ov.x, ov.y, ov.z);
                    }
                    if (hnd.mCamSetRot != null) {
                        // Camera.setRotation takes (yRot, xRot) = (yaw, pitch).
                        hnd.mCamSetRot.invoke(cam, ov.yaw, ov.pitch);
                    }
                }
            }
            if ((outFlags & HostAbi.OUT_SET_ANGLES) != 0 && hnd.gMcPlayer != null) {
                Object player = hnd.gMcPlayer.invoke(mc);
                if (player != null) {
                    if (hnd.mEntSetYRot != null) {
                        hnd.mEntSetYRot.invoke(player, ov.yaw);
                    }
                    if (hnd.mEntSetXRot != null) {
                        hnd.mEntSetXRot.invoke(player, ov.pitch);
                    }
                    if (hnd.mEntSetYHeadRot != null) {
                        hnd.mEntSetYHeadRot.invoke(player, ov.yaw);
                    }
                }
            }
        } catch (Throwable t) {
            handleInvokeError("applyCameraOverride", t);
        }
    }

    // -------------------------------------------------------------------------
    // Multi-player PlayerInvSync & inventory command helpers
    // -------------------------------------------------------------------------

    private void syncAllPlayers(Handles hnd, Object server) {
        if (hnd.mSrvPlayerList == null || hnd.mPlGetPlayers == null) {
            return;
        }
        try {
            Object plist = hnd.mSrvPlayerList.invoke(server);
            if (plist == null) {
                return;
            }
            Object listObj = hnd.mPlGetPlayers.invoke(plist);
            if (!(listObj instanceof List<?>)) {
                return;
            }
            List<?> players = (List<?>) listObj;
            seenOnlineIds.clear();
            boolean anyChanged = false;
            long firstSeen = 0L;
            for (int i = 0; i < players.size(); i++) {
                Object player = players.get(i);
                if (player == null) {
                    continue;
                }
                long eid = readEntityId(hnd, player);
                if (eid == 0L) {
                    continue;
                }
                if (firstSeen == 0L) {
                    firstSeen = eid;
                }
                Long key = Long.valueOf(eid);
                seenOnlineIds.add(key);
                playersById.put(key, player);
                if (syncSinglePlayer(hnd, eid, player)) {
                    anyChanged = true;
                }
            }
            Iterator<Long> it = playersById.keySet().iterator();
            while (it.hasNext()) {
                Long id = it.next();
                if (!seenOnlineIds.contains(id)) {
                    it.remove();
                    if (runtime.playerInvSync().removePlayer(id.longValue())) {
                        anyChanged = true;
                    }
                }
            }
            publishPrimaryPlayerInv(runtime.playerInvSync(), firstSeen, anyChanged);
        } catch (Throwable t) {
            handleInvokeError("syncAllPlayers", t);
        }
    }

    private boolean syncSinglePlayer(final Handles hnd, long entityId, final Object player) {
        try {
            long uuidHi = 0L;
            long uuidLo = 0L;
            if (hnd.mEntGetUuid != null) {
                Object u = hnd.mEntGetUuid.invoke(player);
                if (u instanceof UUID) {
                    UUID uuid = (UUID) u;
                    uuidHi = uuid.getMostSignificantBits();
                    uuidLo = uuid.getLeastSignificantBits();
                }
            }
            String name = "";
            if (hnd.mPlayerGameProfile != null && hnd.mProfileGetName != null) {
                Object gp = hnd.mPlayerGameProfile.invoke(player);
                if (gp != null) {
                    Object n = hnd.mProfileGetName.invoke(gp);
                    if (n != null) {
                        name = n.toString();
                    }
                }
            }
            Object level = hnd.mEntLevel != null ? hnd.mEntLevel.invoke(player) : null;
            int dim = readDimensionId(hnd, level);
            double x = hnd.mEntGetX != null ? (double) hnd.mEntGetX.invoke(player) : 0.0d;
            double y = hnd.mEntGetY != null ? (double) hnd.mEntGetY.invoke(player) : 0.0d;
            double z = hnd.mEntGetZ != null ? (double) hnd.mEntGetZ.invoke(player) : 0.0d;
            float yaw = hnd.mEntGetYRot != null ? (float) hnd.mEntGetYRot.invoke(player) : 0.0f;
            float pitch = hnd.mEntGetXRot != null ? (float) hnd.mEntGetXRot.invoke(player) : 0.0f;
            final Object inv = hnd.mPlayerGetInv != null ? hnd.mPlayerGetInv.invoke(player) : null;
            int selected = (inv != null && hnd.gInvSelected != null) ? (int) hnd.gInvSelected.invoke(inv) : 0;
            int gameMode = readGameMode(hnd, player);

            PlayerInvSync sync = runtime.playerInvSync();
            sync.upsertPlayer(entityId, uuidHi, uuidLo, name, dim, x, y, z, yaw, pitch, selected, gameMode);

            if (inv == null || hnd.mInvGetItem == null) {
                return false;
            }
            final int invSize = hnd.mInvSize != null
                ? Math.min(PlayerInvSync.PLAYER_INV_SLOTS, Math.max(0, (int) hnd.mInvSize.invoke(inv)))
                : PlayerInvSync.PLAYER_INV_SLOTS;
            final Object menu = activeMenu(hnd, player);
            final Object carried = (menu != null && hnd.mMenuGetCarried != null) ? hnd.mMenuGetCarried.invoke(menu) : null;

            return sync.syncInventory(entityId, new PlayerInvSync.SlotReader() {
                @Override
                public void read(int slot, PlayerInvSync.MutableSlot out) {
                    if (slot == PlayerInvSync.PLAYER_CARRIED_SLOT) {
                        fillMutableSlot(hnd, carried, out);
                    } else if (slot < invSize) {
                        try {
                            fillMutableSlot(hnd, hnd.mInvGetItem.invoke(inv, slot), out);
                        } catch (Throwable t) {
                            handleInvokeError("Inventory.getItem", t);
                            out.clear();
                        }
                    } else {
                        out.clear();
                    }
                }
            });
        } catch (Throwable t) {
            handleInvokeError("syncSinglePlayer(" + entityId + ")", t);
            return false;
        }
    }

    private void fillMutableSlot(Handles hnd, Object stack, PlayerInvSync.MutableSlot out) {
        if (stack == null) {
            out.clear();
            return;
        }
        try {
            if (hnd.mStackEmpty != null && (boolean) hnd.mStackEmpty.invoke(stack)) {
                out.clear();
                return;
            }
            Object item = hnd.mStackGetItem != null ? hnd.mStackGetItem.invoke(stack) : null;
            int count = hnd.mStackGetCount != null ? (int) hnd.mStackGetCount.invoke(stack) : 0;
            if (item == null || count <= 0) {
                out.clear();
                return;
            }
            long hash = resolveItemHash(hnd, item);
            if (hash == 0L) {
                out.clear();
                return;
            }
            int maxStack = hnd.mStackMaxSize != null
                ? (int) hnd.mStackMaxSize.invoke(stack)
                : PlayerInvSync.DEFAULT_MAX_STACK;
            int metaId = ComponentInternBridge.META_ID_EMPTY;
            if (hnd.mStackPatch != null) {
                Object patch = hnd.mStackPatch.invoke(stack);
                if (patch != null && (hnd.mPatchEmpty == null || !(boolean) hnd.mPatchEmpty.invoke(patch))) {
                    metaId = internComponentPatch(patch);
                }
            }
            out.set(hash, count, maxStack > 0 ? maxStack : PlayerInvSync.DEFAULT_MAX_STACK, metaId);
        } catch (Throwable t) {
            handleInvokeError("fillMutableSlot", t);
            out.clear();
        }
    }

    private boolean applyInventoryCommand(Handles hnd, Object player, PlayerInvSync.ValidatedCommand cmd) {
        try {
            Object stack = buildItemStack(
                hnd, cmd.itemHash(), cmd.isEmptyStack() ? 0 : cmd.count(),
                cmd.isEmptyStack() ? ComponentInternBridge.META_ID_EMPTY : cmd.metaId());
            if (stack == null) {
                if (cmd.isEmptyStack()) {
                    diag.error("MC21_ITEMSTACK_EMPTY_MISSING",
                        "Rejecting empty inventory write: ItemStack.EMPTY unavailable for player="
                            + cmd.playerEntityId());
                }
                syncSinglePlayer(hnd, cmd.playerEntityId(), player);
                return false;
            }
            int op = cmd.opcode();
            boolean mutated = false;
            if (op == HostAbi.CMD_SET_PLAYER_SLOT) {
                Object inv = hnd.mPlayerGetInv != null ? hnd.mPlayerGetInv.invoke(player) : null;
                if (inv == null || hnd.mInvSetItem == null) {
                    diag.error("MC21_CMD_SET_SLOT_UNBOUND", "Inventory.setItem unavailable");
                    syncSinglePlayer(hnd, cmd.playerEntityId(), player);
                    return false;
                }
                if (hnd.mInvSize != null) {
                    int sz = (int) hnd.mInvSize.invoke(inv);
                    if (cmd.slot() < 0 || cmd.slot() >= sz) {
                        diag.error("MC21_CMD_SET_SLOT_OOB", "Slot " + cmd.slot() + " out of bounds (size=" + sz + ")");
                        syncSinglePlayer(hnd, cmd.playerEntityId(), player);
                        return false;
                    }
                }
                hnd.mInvSetItem.invoke(inv, cmd.slot(), stack);
                broadcastMenu(hnd, player);
                mutated = true;
            } else if (op == HostAbi.CMD_SET_CARRIED) {
                Object menu = activeMenu(hnd, player);
                if (menu == null || hnd.mMenuSetCarried == null) {
                    diag.error("MC21_CMD_SET_CARRIED_UNBOUND", "AbstractContainerMenu.setCarried unavailable");
                    syncSinglePlayer(hnd, cmd.playerEntityId(), player);
                    return false;
                }
                hnd.mMenuSetCarried.invoke(menu, stack);
                broadcastMenu(hnd, player);
                mutated = true;
            } else if (op == HostAbi.CMD_DROP_ITEM) {
                if (!cmd.isEmptyStack() && hnd.mPlayerDrop != null) {
                    hnd.mPlayerDrop.invoke(player, stack, Boolean.FALSE);
                    mutated = true;
                } else if (!cmd.isEmptyStack()) {
                    diag.error("MC21_CMD_DROP_UNBOUND", "Player.drop unavailable");
                }
            }
            if (mutated) {
                syncSinglePlayer(hnd, cmd.playerEntityId(), player);
                publishPrimaryPlayerInv(runtime.playerInvSync(), cmd.playerEntityId(), true);
            }
            return mutated;
        } catch (Throwable t) {
            handleInvokeError("applyInventoryCommand(" + cmd.opcode() + ")", t);
            return false;
        }
    }

    private Object buildItemStack(Handles hnd, long itemHash, int count, int metaId) throws Throwable {
        if (count <= 0 || itemHash == 0L) {
            return hnd.gStackEmpty != null ? hnd.gStackEmpty.invoke() : null;
        }
        Object item = itemsByHash.get(Long.valueOf(itemHash));
        if (item == null) {
            ensureItemIndex(hnd);
            item = itemsByHash.get(Long.valueOf(itemHash));
        }
        if (item == null) {
            diag.error("MC21_ITEM_HASH_MISS",
                "Rejecting non-empty item write: unknown item hash 0x" + Long.toHexString(itemHash));
            return null;
        }
        if (metaId != ComponentInternBridge.META_ID_EMPTY) {
            if (metaId == ComponentInternBridge.META_ID_INVALID) {
                diag.error("INV_META_REJECT",
                    "MC21 rejecting item write: invalid metaId=0x" + Integer.toHexString(metaId));
                return null;
            }
            if (runtime.hasModernComponentPatchBridge()) {
                try {
                    McComponentSerializers.ModernStack decoded = runtime.decodeModernStack(itemHash, count, metaId);
                    if (decoded != null) {
                        if (decoded.hostStack() != null) {
                            return decoded.hostStack();
                        }
                        if (decoded.hostPatch() != null) {
                            Object st = instantiateBareStack(hnd, item, count);
                            if (st == null) {
                                diag.error("INV_META_REJECT",
                                    "MC21 rejecting item write: ItemStack constructor unavailable for metaId=0x"
                                        + Integer.toHexString(metaId));
                                return null;
                            }
                            if (applyPatchToStack(hnd, st, decoded.hostPatch())) {
                                return st;
                            }
                            diag.error("INV_META_REJECT",
                                "MC21 rejecting item write: failed applying decoded component patch for metaId=0x"
                                    + Integer.toHexString(metaId));
                            return null;
                        }
                    }
                } catch (RuntimeException e) {
                    diag.warn("MC21_PATCH_DECODE_WARN",
                        "ModernComponentSerializer decode failed for metaId=0x" + Integer.toHexString(metaId)
                            + ": " + e.getMessage());
                }
            }
            Object cachedPatch;
            synchronized (patchCacheEpochLock) {
                syncComponentPatchCacheEpochLocked(runtime.componentBridge());
                cachedPatch = hostPatchByMetaId.get(Integer.valueOf(metaId));
            }
            if (cachedPatch != null) {
                Object st = instantiateBareStack(hnd, item, count);
                if (st == null) {
                    diag.error("INV_META_REJECT",
                        "MC21 rejecting item write: ItemStack constructor unavailable for metaId=0x"
                            + Integer.toHexString(metaId));
                    return null;
                }
                if (applyPatchToStack(hnd, st, cachedPatch)) {
                    return st;
                }
                diag.error("INV_META_REJECT",
                    "MC21 rejecting item write: failed applying cached component patch for metaId=0x"
                        + Integer.toHexString(metaId));
                return null;
            }
            diag.error("INV_META_REJECT",
                "MC21 rejecting item write: unresolved metaId=0x" + Integer.toHexString(metaId)
                    + " (bridge=" + runtime.hasModernComponentPatchBridge()
                    + ", applyHandle=" + (hnd.mStackApplyPatch != null) + ")");
            return null;
        }
        Object st = instantiateBareStack(hnd, item, count);
        if (st == null) {
            diag.error("MC21_ITEMSTACK_CTOR_MISSING",
                "Rejecting non-empty item write: ItemStack constructor unavailable");
            return null;
        }
        return st;
    }

    private Object instantiateBareStack(Handles hnd, Object item, int count) throws Throwable {
        if (hnd.cItemStack != null) {
            return hnd.cItemStack.invoke(item, count);
        }
        if (hnd.mItemDefaultStack != null && hnd.mStackSetCount != null) {
            Object st = hnd.mItemDefaultStack.invoke(item);
            if (st != null) {
                hnd.mStackSetCount.invoke(st, count);
            }
            return st;
        }
        return null;
    }

    private boolean applyPatchToStack(Handles hnd, Object stack, Object hostPatch) {
        if (hnd == null || stack == null || hostPatch == null) {
            return false;
        }
        try {
            if (hnd.mPatchEmpty != null && (boolean) hnd.mPatchEmpty.invoke(hostPatch)) {
                return true;
            }
            if (hnd.mStackApplyPatch != null) {
                hnd.mStackApplyPatch.invoke(stack, hostPatch);
                return true;
            }
            return false;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("MC21_PATCH_APPLY_FAIL", "applyComponentsAndValidate threw: " + t);
            return false;
        }
    }

    private void ensureItemIndex(Handles hnd) {
        if (itemIndexBuilt || hnd.gRegItem == null || hnd.mRegGetKey == null) {
            return;
        }
        try {
            Object reg = hnd.gRegItem.invoke();
            if (!(reg instanceof Iterable<?>)) {
                return;
            }
            for (Object item : (Iterable<?>) reg) {
                if (item == null) {
                    continue;
                }
                Object key = hnd.mRegGetKey.invoke(reg, item);
                if (key != null) {
                    String name = key.toString();
                    long h = Xxh64.hash(name);
                    itemsByHash.putIfAbsent(Long.valueOf(h), item);
                    itemHashCache.putIfAbsent(item, Long.valueOf(h));
                    itemNameByObj.putIfAbsent(item, name);
                }
            }
            itemIndexBuilt = true;
        } catch (Throwable t) {
            handleInvokeError("ensureItemIndex", t);
        }
    }

    private long resolveItemHash(Handles hnd, Object item) throws Throwable {
        Long cached = itemHashCache.get(item);
        if (cached != null) {
            return cached.longValue();
        }
        if (hnd.gRegItem != null && hnd.mRegGetKey != null) {
            Object reg = hnd.gRegItem.invoke();
            if (reg != null) {
                Object key = hnd.mRegGetKey.invoke(reg, item);
                if (key != null) {
                    String name = key.toString();
                    long h = Xxh64.hash(name);
                    itemHashCache.putIfAbsent(item, Long.valueOf(h));
                    itemsByHash.putIfAbsent(Long.valueOf(h), item);
                    itemNameByObj.putIfAbsent(item, name);
                    return h;
                }
            }
        }
        return 0L;
    }

    private Object activeMenu(Handles hnd, Object player) throws Throwable {
        Object menu = hnd.gPlayerContainerMenu != null ? hnd.gPlayerContainerMenu.invoke(player) : null;
        if (menu == null && hnd.gPlayerInvMenu != null) {
            menu = hnd.gPlayerInvMenu.invoke(player);
        }
        return menu;
    }

    private void broadcastMenu(Handles hnd, Object player) throws Throwable {
        Object menu = activeMenu(hnd, player);
        if (menu != null && hnd.mMenuBroadcast != null) {
            hnd.mMenuBroadcast.invoke(menu);
        }
    }

    // -------------------------------------------------------------------------
    // World mutation helpers (CMD_SET_BLOCK, CMD_BLOCK_BATCH)
    // -------------------------------------------------------------------------

    private void applySingleBlock(
        Handles hnd, Object server, int dim, int x, int y, int z,
        int stateId, int stateMeta, String blockId, boolean visualOnly
    ) {
        Object level = resolveLevel(hnd, server, dim);
        if (level == null || hnd.cBlockPos == null) {
            return;
        }
        try {
            Object pos = hnd.cBlockPos.invoke(x, y, z);
            String norm = normalizeBlockId(blockId);
            if ((norm != null && "minecraft:air".equals(norm)) || (norm == null && stateId == 0)) {
                if (hnd.mLevelRemoveBlock != null) {
                    hnd.mLevelRemoveBlock.invoke(level, pos, Boolean.FALSE);
                }
                return;
            }
            Object state = resolveBlockState(hnd, stateId, stateMeta, norm);
            if (state != null && hnd.mLevelSetBlock != null) {
                hnd.mLevelSetBlock.invoke(level, pos, state,
                    visualOnly ? SET_BLOCK_CLIENT_ONLY : SET_BLOCK_NOTIFY_AND_CLIENT);
            }
        } catch (Throwable t) {
            handleInvokeError("applySingleBlock", t);
        }
    }

    private void applyBlockBatch(
        Handles hnd, Object server, int dim,
        int[] xs, int[] ys, int[] zs, int[] ids, int[] metas, boolean visualOnly
    ) {
        Object level = resolveLevel(hnd, server, dim);
        if (level == null || hnd.cBlockPos == null) {
            return;
        }
        int setFlags = visualOnly ? SET_BLOCK_CLIENT_ONLY : SET_BLOCK_NOTIFY_AND_CLIENT;
        try {
            for (int i = 0; i < xs.length; i++) {
                Object pos = hnd.cBlockPos.invoke(xs[i], ys[i], zs[i]);
                if (ids[i] == 0) {
                    if (hnd.mLevelRemoveBlock != null) {
                        hnd.mLevelRemoveBlock.invoke(level, pos, Boolean.FALSE);
                    }
                    continue;
                }
                Object state = resolveBlockState(hnd, ids[i], metas[i], null);
                if (state != null && hnd.mLevelSetBlock != null) {
                    hnd.mLevelSetBlock.invoke(level, pos, state, setFlags);
                }
            }
        } catch (Throwable t) {
            handleInvokeError("applyBlockBatch", t);
        }
    }

    private Object resolveBlockState(Handles hnd, int stateId, int stateMeta, String normId) throws Throwable {
        if (normId != null) {
            Object blk = registeredBlocksById.get(normId);
            if (blk == null) {
                if (hnd.gRegBlock == null || hnd.mRlTryParse == null || hnd.mRegContains == null || hnd.mRegGet == null) {
                    return null;
                }
                Object reg = hnd.gRegBlock.invoke();
                Object rl = hnd.mRlTryParse.invokeExact(normId);
                if (reg == null || rl == null || !(boolean) hnd.mRegContains.invoke(reg, rl)) {
                    diag.warn("MC21_BLOCK_ID_MISS", "Unknown block id: " + normId);
                    return null;
                }
                blk = hnd.mRegGet.invoke(reg, rl);
            }
            if (blk == null || hnd.mBlockDefaultState == null) {
                return null;
            }
            Object base = hnd.mBlockDefaultState.invoke(blk);
            return stateMeta != 0 ? applyStateMeta(hnd, blk, base, stateMeta) : base;
        }
        BlockStateResolver custom = blockStateResolver;
        if (custom != null) {
            Object resolved = custom.resolve(stateId, stateMeta);
            if (resolved != null) {
                return resolved;
            }
        }
        Object customBlk = stateId > 0 ? registeredBlocksByDef.get(Integer.valueOf(stateId - 1)) : null;
        if (customBlk != null && hnd.mBlockDefaultState != null) {
            Object base = hnd.mBlockDefaultState.invoke(customBlk);
            return stateMeta != 0 ? applyStateMeta(hnd, customBlk, base, stateMeta) : base;
        }
        if (hnd.mBlockStateById != null) {
            Object st = hnd.mBlockStateById.invoke(stateId);
            if (st != null) {
                if (stateMeta != 0 && hnd.mStateGetBlock != null) {
                    Object blk = hnd.mStateGetBlock.invoke(st);
                    return applyStateMeta(hnd, blk, st, stateMeta);
                }
                return st;
            }
        }
        if (stateId > 0 && hnd.gRegBlock != null && hnd.mIdMapById != null && hnd.mBlockDefaultState != null) {
            Object reg = hnd.gRegBlock.invoke();
            Object blk = reg != null ? hnd.mIdMapById.invoke(reg, stateId) : null;
            if (blk != null) {
                Object base = hnd.mBlockDefaultState.invoke(blk);
                return stateMeta != 0 ? applyStateMeta(hnd, blk, base, stateMeta) : base;
            }
        }
        return null;
    }

    private Object applyStateMeta(Handles hnd, Object block, Object baseState, int stateMeta) throws Throwable {
        if (block == null || stateMeta == 0) {
            return baseState;
        }
        StateMetaMapper mapper = stateMetaMapper;
        if (mapper != null) {
            Object mapped = mapper.apply(block, baseState, stateMeta);
            if (mapped != null) {
                return mapped;
            }
        }
        if (hnd.mBlockStateDef != null && hnd.mStateDefPossible != null) {
            Object def = hnd.mBlockStateDef.invoke(block);
            if (def != null) {
                Object possible = hnd.mStateDefPossible.invoke(def);
                if (possible instanceof List<?>) {
                    List<?> list = (List<?>) possible;
                    if (stateMeta >= 0 && stateMeta < list.size()) {
                        Object chosen = list.get(stateMeta);
                        if (chosen != null) {
                            return chosen;
                        }
                    }
                }
            }
        }
        return baseState;
    }

    private Object resolveLevel(Handles hnd, Object server, int dim) {
        if (server == null) {
            return null;
        }
        try {
            if (dim == 0 && hnd.mSrvOverworld != null) {
                return hnd.mSrvOverworld.invoke(server);
            }
            if (hnd.mSrvAllLevels != null) {
                Object all = hnd.mSrvAllLevels.invoke(server);
                if (all instanceof Iterable<?>) {
                    for (Object lvl : (Iterable<?>) all) {
                        if (readDimensionId(hnd, lvl) == dim) {
                            return lvl;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            handleInvokeError("resolveLevel(" + dim + ")", t);
        }
        return null;
    }

    private boolean isSameServerThread(Handles hnd, Object server) {
        if (hnd == null || server == null || hnd.mLoopIsSameThread == null) {
            return false;
        }
        try {
            return (boolean) hnd.mLoopIsSameThread.invoke(server);
        } catch (Throwable t) {
            handleInvokeError("BlockableEventLoop.isSameThread", t);
            return false;
        }
    }

    private void runOnServer(Handles hnd, Object server, Runnable task) {
        if (server == null) {
            return;
        }
        if (!isSameServerThread(hnd, server) && server instanceof Executor) {
            ((Executor) server).execute(task);
        } else {
            task.run();
        }
    }

    private Object activeServer(Handles hnd) {
        Object mc = minecraftInstance;
        if (mc != null && hnd != null && hnd.mMcSingleplayer != null) {
            try {
                Object sp = hnd.mMcSingleplayer.invoke(mc);
                if (sp != null) {
                    return sp;
                }
            } catch (Throwable t) {
                handleInvokeError("Minecraft.getSingleplayerServer", t);
            }
        }
        return serverInstance;
    }

    private Object activeServerOrMc() {
        Object srv = serverInstance;
        return srv != null ? srv : minecraftInstance;
    }

    // -------------------------------------------------------------------------
    // Small entity/level/event readers
    // -------------------------------------------------------------------------

    private boolean pushServerEvent(int kind, int mods, int a, int b, int c) {
        HostCoreRuntime.encodeEventRecord(serverEventScratch, 0, kind, mods, a, b, c);
        if (!runtime.tryPushServerEvent(serverEventScratch, 0, serverEventScratch.length)) {
            diag.warn("MC21_SERVER_EVENT_FULL", "Dropped server event kind=" + kind + " dropped=" + runtime.rings().serverEvent.dropped());
            return false;
        }
        return true;
    }

    private long readEntityId(Handles hnd, Object entity) {
        if (hnd == null || entity == null || hnd.mEntGetId == null) {
            return 0L;
        }
        try {
            return Integer.toUnsignedLong((int) hnd.mEntGetId.invoke(entity));
        } catch (Throwable t) {
            handleInvokeError("Entity.getId", t);
            return 0L;
        }
    }

    private boolean readSneaking(Handles hnd, Object entity) {
        if (hnd == null || entity == null || hnd.mEntShiftDown == null) {
            return false;
        }
        try {
            return (boolean) hnd.mEntShiftDown.invoke(entity);
        } catch (Throwable t) {
            handleInvokeError("Entity.isShiftKeyDown", t);
            return false;
        }
    }

    private int readGameMode(Handles hnd, Object player) {
        if (hnd.gSpGameMode == null || hnd.mSpgmGameMode == null || hnd.mGameTypeId == null) {
            return PlayerInvSync.GAME_MODE_SURVIVAL;
        }
        try {
            Object gm = hnd.gSpGameMode.invoke(player);
            Object gt = gm != null ? hnd.mSpgmGameMode.invoke(gm) : null;
            return gt != null ? (int) hnd.mGameTypeId.invoke(gt) : PlayerInvSync.GAME_MODE_SURVIVAL;
        } catch (Throwable t) {
            handleInvokeError("ServerPlayerGameMode.getGameModeForPlayer", t);
            return PlayerInvSync.GAME_MODE_SURVIVAL;
        }
    }

    private int readDimensionId(Handles hnd, Object level) {
        if (hnd == null || level == null || hnd.mLevelDimension == null || hnd.mRkLocation == null) {
            return 0;
        }
        try {
            Object rk = hnd.mLevelDimension.invoke(level);
            Object loc = rk != null ? hnd.mRkLocation.invoke(rk) : null;
            return encodeDimId(loc != null ? loc.toString() : null);
        } catch (Throwable t) {
            handleInvokeError("Level.dimension", t);
            return 0;
        }
    }

    private boolean isClientSide(Handles hnd, Object level) {
        if (hnd == null || level == null) {
            return false;
        }
        if (hnd.gLevelClientSide != null) {
            try {
                return (boolean) hnd.gLevelClientSide.invoke(level);
            } catch (Throwable t) {
                handleInvokeError("Level.isClientSide", t);
            }
        }
        if (hnd.clsClientLevel != null && hnd.clsClientLevel.isInstance(level)) {
            return true;
        }
        if (hnd.clsServerLevel != null && hnd.clsServerLevel.isInstance(level)) {
            return false;
        }
        return false;
    }

    private long readBlockPos64(Handles hnd, Object blockPos) {
        if (hnd == null || blockPos == null || hnd.mPosAsLong == null) {
            return 0L;
        }
        try {
            return (long) hnd.mPosAsLong.invoke(blockPos);
        } catch (Throwable t) {
            handleInvokeError("BlockPos.asLong", t);
            return 0L;
        }
    }

    private Object readBlockState(Handles hnd, Object level, Object blockPos) {
        if (hnd == null || level == null || blockPos == null || hnd.mLevelGetBlockState == null) {
            return null;
        }
        try {
            return hnd.mLevelGetBlockState.invoke(level, blockPos);
        } catch (Throwable t) {
            handleInvokeError("Level.getBlockState", t);
            return null;
        }
    }

    private Object readHeldStack(Handles hnd, Object player, int handOrdinal) {
        if (hnd == null || player == null) {
            return null;
        }
        MethodHandle mh = handOrdinal == 1 ? hnd.mLivingOffhand : hnd.mLivingMainHand;
        if (mh == null) {
            return null;
        }
        try {
            return mh.invoke(player);
        } catch (Throwable t) {
            handleInvokeError("LivingEntity.getHandItem", t);
            return null;
        }
    }

    private static int enumOrdinal(Object enumObj) {
        return (enumObj instanceof Enum<?>) ? ((Enum<?>) enumObj).ordinal() : 0;
    }

    private static String trimNull(String s) {
        int z = s.indexOf('\0');
        return (z >= 0 ? s.substring(0, z) : s).trim();
    }

    private static String normalizeBlockId(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return raw.indexOf(':') < 0 ? ("minecraft:" + raw) : raw;
    }

    private void handleInvokeError(String site, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        diag.error("MC21_INVOKE_FAIL", site + ": " + t);
    }

    private static boolean isPrewarmMenuScreen(Handles hnd, Object screen) {
        if (hnd == null || screen == null) {
            return false;
        }
        return (hnd.clsTitleScreen != null && hnd.clsTitleScreen.isInstance(screen))
            || (hnd.clsSelectWorldScreen != null && hnd.clsSelectWorldScreen.isInstance(screen));
    }

    private void maybeTriggerWorldStemPrewarm(Handles hnd, ClassLoader cl, Object screen) {
        if (!splashDone || reloadOverlayActive || quitRequested) {
            return;
        }
        if (!isPrewarmMenuScreen(hnd, screen)) {
            this.lastPrewarmScreenRef = null;
            return;
        }
        WeakReference<Object> prevRef = this.lastPrewarmScreenRef;
        if (prevRef == null || prevRef.get() != screen) {
            this.lastPrewarmScreenRef = new WeakReference<Object>(screen);
            WorldLoadAccel.requestWorldStemPrewarm(cl);
        }
    }

    private Object handleWorldLoadScreen(Handles hnd, Object mc, Object screen, boolean isTick) {
        if (hnd == null || mc == null) {
            return screen;
        }
        if (screen != null) {
            if (hnd.clsTitleScreen != null && hnd.clsTitleScreen.isInstance(screen)) {
                runtime.worldLoadPhases().markOnce(WorldLoadAccel.PHASE_TITLE_SCREEN);
                prewarmChunkIngestRing();
            }
            if (hnd.clsSelectWorldScreen != null && hnd.clsSelectWorldScreen.isInstance(screen)) {
                WeakReference<Object> prevRef = this.lastSelectWorldScreenRef;
                if (prevRef == null || prevRef.get() != screen) {
                    this.lastSelectWorldScreenRef = new WeakReference<Object>(screen);
                    WorldLoadAccel.prefetchSavesPageCache(runtime.gameDir());
                }
            }
            maybeTriggerWorldStemPrewarm(hnd, mc.getClass().getClassLoader(), screen);
            if (hnd.clsReceivingLevelScreen != null && hnd.clsReceivingLevelScreen.isInstance(screen)) {
                this.lastWasReceivingScreen = true;
                if (isTick) {
                    this.receivingScreenTicks++;
                }
                if (WorldLoadAccel.isFastWorldLoadEnabled()
                        && hnd.mMcSetScreen != null && hnd.gMcPlayer != null && hnd.gMcLevel != null) {
                    try {
                        Object pl = hnd.gMcPlayer.invoke(mc);
                        Object lvl = hnd.gMcLevel.invoke(mc);
                        if (pl != null && lvl != null) {
                            WorldLoadAccel.markPlayerJoin();
                            runtime.worldLoadPhases().markOnce(WorldLoadAccel.PHASE_PLAYER_JOIN);
                        }
                        if (pl != null && lvl != null && (standingChunkIngestedThisWorld || this.receivingScreenTicks >= 1)) {
                            try {
                                hnd.mMcSetScreen.invoke(mc, (Object) null);
                            } catch (IllegalStateException disconnecting) {
                                return screen;
                            }
                            this.lastWasReceivingScreen = false;
                            this.receivingScreenTicks = 0;
                            VesselPatchHooks.invalidateRenderFactorCaches();
                            String line = runtime.worldLoadPhases().markReceivingScreenClosedAndFormat();
                            if (line != null) {
                                System.out.println(line);
                            }
                            return null;
                        }
                    } catch (Throwable t) {
                        handleInvokeError("Minecraft.setScreen(ReceivingLevelScreen)", t);
                    }
                }
                return screen;
            }
        } else {
            this.lastPrewarmScreenRef = null;
        }
        if (this.lastWasReceivingScreen) {
            this.lastWasReceivingScreen = false;
            this.receivingScreenTicks = 0;
            VesselPatchHooks.invalidateRenderFactorCaches();
            String line = runtime.worldLoadPhases().markReceivingScreenClosedAndFormat();
            if (line != null) {
                System.out.println(line);
            }
        }
        return screen;
    }

    private void maybeMarkFirstWorldFrame(Handles hnd, Object mc) {
        if (firstWorldFrameMarkedThisWorld || hnd == null || mc == null
                || hnd.gMcLevel == null || hnd.gMcPlayer == null) {
            return;
        }
        try {
            if (hnd.gMcLevel.invoke(mc) != null && hnd.gMcPlayer.invoke(mc) != null) {
                firstWorldFrameMarkedThisWorld = true;
                WorldLoadAccel.markPlayerJoin();
                runtime.worldLoadPhases().markOnce(WorldLoadAccel.PHASE_PLAYER_JOIN);
                String line = runtime.worldLoadPhases().markFirstWorldFrameAndFormat();
                if (line != null) {
                    System.out.println(line);
                }
            }
        } catch (Throwable t) {
            handleInvokeError("Minecraft.level/player(firstWorldFrame)", t);
        }
    }

    private Object readScreen(Handles hnd, Object mc) {
        if (hnd == null || mc == null || hnd.gMcScreen == null) {
            return null;
        }
        try {
            return hnd.gMcScreen.invokeExact(mc);
        } catch (Throwable t) {
            handleInvokeError("Minecraft.screen", t);
            return null;
        }
    }

    private void pollResourceReloadAndSplash(Handles hnd, Object mc, Object screen) {
        if (hnd == null || mc == null || (hnd.mMcGetOverlay == null && hnd.gMcOverlay == null)) {
            return;
        }
        try {
            Object overlay = hnd.mMcGetOverlay != null ? hnd.mMcGetOverlay.invokeExact(mc) : hnd.gMcOverlay.invokeExact(mc);
            if (overlay != null) {
                if (!reloadOverlayActive) {
                    reloadOverlayActive = true;
                    if (!runtime.isVesselReloadActive()) {
                        runtime.beginResourceReload();
                    }
                }
                return;
            }
            boolean endedReload = false;
            if (reloadOverlayActive) {
                reloadOverlayActive = false;
                creativeTabsSyncedConn = null;
                runtime.endResourceReload();
                endedReload = true;
                ClassLoader reloadCl = mc.getClass().getClassLoader();
                exportVesselMmdl2IfReady(reloadCl, null);
                publishVanillaRegistryCatalogIfNeeded(reloadCl);
                WorldLoadAccel.invalidateWorldStemPrewarmer();
                this.lastPrewarmScreenRef = null;
                maybeTriggerWorldStemPrewarm(hnd, reloadCl, screen);
                diag.info("MC21_RESOURCE_RELOAD_END", "Resource reload completed");
            }
            if (!splashDone && screen != null) {
                splashDone = true;
                OffHeapRegion frame = runtime.hostFrame();
                frame.putInt(HostAbi.HF_HOST_FLAGS, frame.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_SPLASH_DONE);
                creativeTabsSyncedConn = null;
                if (!endedReload) {
                    runtime.endResourceReload();
                }
                ClassLoader splashCl = mc.getClass().getClassLoader();
                exportVesselMmdl2IfReady(splashCl, null);
                publishVanillaRegistryCatalogIfNeeded(splashCl);
                this.lastPrewarmScreenRef = null;
                maybeTriggerWorldStemPrewarm(hnd, splashCl, screen);
                diag.info("MC21_SPLASH_DONE", "screen=" + screen.getClass().getName());
            }
        } catch (Throwable t) {
            handleInvokeError("Minecraft.overlay", t);
        }
    }

    private void logOnceInfo(String code, String message) {
        if (loggedOnce.add(code + ":" + message)) {
            diag.info(code, message);
        }
    }

    // -------------------------------------------------------------------------
    // Hooks17 bridge for MarrowBridge.onFogColor
    // -------------------------------------------------------------------------

    private Object readStaticField(ClassLoader cl, SymbolTable sym, String owner, String name) {
        MethodHandle g = bindFieldGetter(cl, sym, owner, name, true);
        if (g == null) {
            return null;
        }
        try {
            return g.invoke();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_STATIC_READ_FAIL", owner + "." + name + ": " + t);
            return null;
        }
    }

    private ClassLoader resolveGameClassLoader() {
        Object src = serverInstance != null ? serverInstance : minecraftInstance;
        if (src != null && src.getClass().getClassLoader() != null) {
            return src.getClass().getClassLoader();
        }
        Handles hnd = handles;
        if (hnd != null && hnd.loader != null) {
            return hnd.loader;
        }
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null) {
            return tccl;
        }
        return MinecraftAdapter21.class.getClassLoader();
    }

    private void applyHeadlessWindowHint() {
        ClassLoader[] loaders = new ClassLoader[] {
            Thread.currentThread().getContextClassLoader(),
            MinecraftAdapter21.class.getClassLoader(),
            ClassLoader.getSystemClassLoader()
        };
        for (int i = 0; i < loaders.length; i++) {
            ClassLoader cl = loaders[i];
            if (cl == null) {
                continue;
            }
            try {
                Class<?> glfw = Class.forName("org.lwjgl.glfw.GLFW", false, cl);
                MethodHandle hint = MethodHandles.publicLookup().findStatic(
                    glfw, "glfwWindowHint", MethodType.methodType(void.class, int.class, int.class));
                hint.invokeExact(GLFW_VISIBLE, GLFW_FALSE);
                hint.invokeExact(GLFW_FOCUSED, GLFW_FALSE);
                hint.invokeExact(GLFW_FOCUS_ON_SHOW, GLFW_FALSE);
                hint.invokeExact(GLFW_AUTO_ICONIFY, GLFW_FALSE);
                return;
            } catch (ClassNotFoundException e) {
                if (i == loaders.length - 1) {
                    diag.warn("MC21_GLFW_HINT_MISS", "GLFW class not found for headless window hint");
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.warn("MC21_GLFW_HINT_FAIL", "GLFW.glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE) failed: " + t);
                return;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Content registration (MCNT -> ProxyBlockFactory / ProxyItemFactory)
    // -------------------------------------------------------------------------

    private List<byte[]> readAllClotSectionBytes(int sectIdx) {
        if (runtime.isInitialized() || runtime.backend().isBound()) {
            byte[] queried = runtime.queryBytes(HostAbi.QUERY_CLOT_SECTION, sectIdx);
            if (queried != null && queried.length > 0) {
                return Collections.singletonList(queried);
            }
        }
        List<Path> clots = runtime.activeClotPaths();
        if (clots.isEmpty()) {
            return Collections.emptyList();
        }
        List<byte[]> out = new ArrayList<byte[]>(clots.size());
        for (int i = 0; i < clots.size(); i++) {
            Path clot = clots.get(i);
            try {
                byte[] sec = HostCoreRuntime.ClotReader.readSection(clot, sectIdx);
                if (sec != null && sec.length > 0) {
                    out.add(sec);
                }
            } catch (IOException | IllegalArgumentException e) {
                diag.warn("MC21_CLOT_SECT_READ_FAIL",
                    "Failed reading section " + sectIdx + " from " + clot + ": " + e.getMessage());
            }
        }
        return out;
    }

    private static String canonicalRegistryName(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            return null;
        }
        int colon = s.indexOf(':');
        if (colon < 0) {
            return "minecraft:" + s;
        }
        if (colon == 0 || colon == s.length() - 1 || s.indexOf(':', colon + 1) >= 0) {
            return null;
        }
        return s;
    }

    private static ItemDef88 rebaseItemDef(ItemDef88 it, int defId, int blockId) {
        if (it.defId == defId && it.blockId == blockId) {
            return it;
        }
        return new ItemDef88(
            defId, it.id, it.idHash, it.nameOff, it.nameLen,
            it.maxStack, it.enchantability, it.durability, it.rarity, it.category,
            it.harvestTier, it.armorSlot, it.attackDamage, it.attackSpeed, it.miningSpeed,
            it.armorDefense, it.armorToughness, it.knockbackRes, it.nutrition, it.reserved54,
            it.saturation, it.flags, it.energyCap, blockId, it.modelId, it.tabId, it.reserved84);
    }

    private void registerBlockMetaForRow(
        BlockDef b, int localIdx, Msh2ShapeReader msh2, ProxyBlockFactory.StatePropTable stateTable
    ) {
        if (b == null || b.id.isEmpty()) {
            return;
        }
        if (b.shapeBox != null && b.shapeBox.length >= 6
            && (msh2 == null || !msh2.hasShape(localIdx, Msh2ShapeReader.STATE_DEFAULT, Msh2ShapeReader.OUTLINE))) {
            MarrowBridge.registerBlockShape(
                b.defId, b.shapeBox[0], b.shapeBox[1], b.shapeBox[2],
                b.shapeBox[3], b.shapeBox[4], b.shapeBox[5]);
        }
        int sb = normalizeStateBits(b.stateBits
            | ((b.flags & ProxyBlockFactory.BLK_WATERLOGGABLE) != 0 ? ProxyBlockFactory.STATE_WATERLOGGED : 0));
        if (ProxyBlockFactory.getBlockStateSpec(b.defId) == null
            && (sb != 0 || b.flags != 0 || b.renderLayer != ProxyBlockFactory.RENDER_SOLID || !b.id.isEmpty())) {
            ProxyBlockFactory.StatePropDef[] propsArr =
                (stateTable != null && localIdx >= 0 && localIdx < stateTable.blockCount())
                    ? stateTable.propertiesForBlock(localIdx)
                    : new ProxyBlockFactory.StatePropDef[0];
            ProxyBlockFactory.registerBlockState(
                new ProxyBlockFactory.BlockStateSpec(b.defId, sb, b.flags, propsArr, b.id, b.renderLayer));
        }
    }

    private boolean registerClotContent(ClassLoader cl) {
        List<byte[]> rawSections = readAllClotSectionBytes(HostCoreRuntime.SECT_CONTENT_DEFS);
        List<byte[]> validMcnts = new ArrayList<byte[]>(rawSections.size());
        for (int i = 0; i < rawSections.size(); i++) {
            byte[] sec = rawSections.get(i);
            if (sec != null && sec.length >= ItemDef88.MCNT_HEADER_BYTES
                && Xxh64.le32(sec, 0) == ItemDef88.MCNT_MAGIC) {
                validMcnts.add(sec);
            }
        }
        BlockDef[] blocks;
        ItemDef88[] items;
        Set<Integer> blocksWithMsh2 = new HashSet<Integer>();
        if (validMcnts.isEmpty()) {
            blocks = new BlockDef[0];
            items = runtime.itemDefs();
        } else {
            Map<String, BlockDef> mergedBlocks = new LinkedHashMap<String, BlockDef>();
            Map<String, ItemDef88> mergedItems = new LinkedHashMap<String, ItemDef88>();
            int anonItem = 0;
            int blockDefOffset = 0;
            int itemDefOffset = 0;
            for (int i = 0; i < validMcnts.size(); i++) {
                byte[] sec = validMcnts.get(i);
                Msh2ShapeReader secShapes = null;
                ProxyBlockFactory.StatePropTable secProps = null;
                if (i == 0) {
                    runtime.loadContentDefs(sec);
                    secShapes = runtime.shapeReader();
                    secProps = runtime.blockStateProps();
                } else {
                    try {
                        secShapes = Msh2ShapeReader.parseFromMcnt(sec);
                    } catch (IllegalArgumentException e) {
                        diag.warn("MC21_MCNT_SHAPE_ERR", "Invalid MCNT shapes in section " + i + ": " + e.getMessage());
                    }
                    try {
                        secProps = ProxyBlockFactory.parseStatePropsFromMcnt(sec);
                    } catch (IllegalArgumentException e) {
                        diag.warn("MC21_MCNT_STATE_ERR", "Invalid MCNT state props in section " + i + ": " + e.getMessage());
                    }
                }
                BlockDef[] partBlocks = parseMcntBlocks(sec, blockDefOffset);
                for (int j = 0; j < partBlocks.length; j++) {
                    BlockDef b = partBlocks[j];
                    if (b == null || b.id.isEmpty()) {
                        continue;
                    }
                    String key = canonicalRegistryName(b.id);
                    if (key == null) {
                        key = b.id;
                    }
                    BlockDef existing = mergedBlocks.get(key);
                    if (existing != null) {
                        diag.error("MCNT_DUP_NAME",
                            "Duplicate block registry name '" + key + "' in MCNT section " + i
                                + " (defId=" + b.defId + "); keeping defId=" + existing.defId);
                        continue;
                    }
                    mergedBlocks.put(key, b);
                    if (secShapes != null && secShapes.hasShape(j, Msh2ShapeReader.STATE_DEFAULT, Msh2ShapeReader.OUTLINE)) {
                        blocksWithMsh2.add(Integer.valueOf(b.defId));
                    }
                    registerBlockMetaForRow(b, j, secShapes, secProps);
                }
                int partItemCount = 0;
                try {
                    ItemDef88[] partItems = ItemDef88.decodeTableFromMcnt(sec);
                    partItemCount = partItems.length;
                    for (int j = 0; j < partItems.length; j++) {
                        ItemDef88 it = partItems[j];
                        if (it == null) {
                            continue;
                        }
                        int baseDef = it.defId >= 0 ? it.defId : j;
                        int newDefId = itemDefOffset + baseDef;
                        int newBlockId = (it.category == ItemDef88.ITEM_BLOCK_ITEM
                            && partBlocks.length > 0 && it.blockId >= 0 && it.blockId < partBlocks.length)
                            ? (blockDefOffset + it.blockId)
                            : it.blockId;
                        ItemDef88 rebased = rebaseItemDef(it, newDefId, newBlockId);
                        String norm = canonicalRegistryName(rebased.id);
                        String key = norm != null
                            ? norm
                            : ((rebased.id != null && !rebased.id.isEmpty()) ? rebased.id : ("#" + (anonItem++)));
                        ItemDef88 existing = mergedItems.get(key);
                        if (existing != null) {
                            diag.error("MCNT_DUP_NAME",
                                "Duplicate item registry name '" + key + "' in MCNT section " + i
                                    + " (defId=" + rebased.defId + "); keeping defId=" + existing.defId);
                            continue;
                        }
                        mergedItems.put(key, rebased);
                    }
                } catch (IllegalArgumentException e) {
                    diag.warn("MC21_MCNT_ITEM_ERR", "Invalid MCNT item table: " + e.getMessage());
                }
                blockDefOffset += partBlocks.length;
                itemDefOffset += partItemCount;
            }
            blocks = mergedBlocks.values().toArray(new BlockDef[mergedBlocks.size()]);
            items = mergedItems.isEmpty()
                ? runtime.itemDefs()
                : mergedItems.values().toArray(new ItemDef88[mergedItems.size()]);
            if (!mergedItems.isEmpty()) {
                runtime.loadItemDefs(items);
            }
            if (validMcnts.size() > 1) {
                diag.info("MC21_MCNT_MERGED",
                    "Merged " + validMcnts.size() + " MCNT sections: blocks=" + blocks.length + " items=" + items.length);
            }
        }
        List<ProxyEntityFactory.EntityDef> entities =
            HostCoreRuntime.mergeMcntEntities(validMcnts, diag, "MC21_MCNT_ENT_ERR");
        List<ProxyEntityFactory.EffectDef> effects =
            HostCoreRuntime.mergeMcntEffectsInRuntimeOrder(validMcnts, diag, "MC21_MCNT_EFF_ERR");
        this.mcntKeybinds = HostCoreRuntime.mergeMcntKeybinds(validMcnts, diag, "MC21_MCNT_KB_ERR");
        this.mcntKeybindsFromClot = true;
        runtime.syncProxyFactories();
        installProxyBlockCallbacks();
        if (blocks.length == 0 && items.length == 0 && entities.isEmpty() && effects.isEmpty()) {
            if (customEffectsFromMcnt) {
                registeredEffectsByWireId.clear();
                customEffectsFromMcnt = false;
            }
            if (customEntitiesFromMcnt) {
                registeredEntityTypesByDefId.clear();
                customEntitiesFromMcnt = false;
            }
            return true;
        }
        SymbolTable sym = runtime.symbolTable();
        if (cl == null || sym == null) {
            diag.warn("MC21_REG_UNREADY", "Deferring content registration: ClassLoader or SymbolTable unavailable");
            return false;
        }
        Set<String> namespaces = new LinkedHashSet<String>();
        for (int i = 0; i < blocks.length; i++) {
            addNamespace(namespaces, blocks[i].id);
        }
        for (int i = 0; i < items.length; i++) {
            if (items[i] != null) {
                addNamespace(namespaces, items[i].id);
            }
        }
        for (int i = 0; i < entities.size(); i++) {
            addNamespace(namespaces, entities.get(i).id);
        }
        for (int i = 0; i < effects.size(); i++) {
            addNamespace(namespaces, effects.get(i).id);
        }
        VirtualPackV2 vpack = runtime.getVirtualPack();
        if (vpack != null && !namespaces.isEmpty()) {
            vpack.setExtraNamespaces(false, namespaces);
            vpack.setExtraNamespaces(true, namespaces);
        }
        registerEntitiesAndEffects(cl, sym, entities, effects);
        if (blocks.length == 0 && items.length == 0) {
            return true;
        }

        Object blkReg = readStaticField(cl, sym, Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "BLOCK");
        Object itmReg = readStaticField(cl, sym, Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM");
        if (blkReg == null || itmReg == null) {
            diag.warn("MC21_REG_UNREADY", "Deferring content registration: BuiltInRegistries.BLOCK/ITEM unavailable");
            return false;
        }
        String clsBp = "net/minecraft/world/level/block/state/BlockBehaviour$Properties";
        String clsIp = MOJANG_ITEM + "$Properties";
        String clsSh = "net/minecraft/world/level/block/state/StateHolder";
        String clsProp = "net/minecraft/world/level/block/state/properties/Property";
        String clsBsp = "net/minecraft/world/level/block/state/properties/BlockStateProperties";
        String clsIdMapper = "net/minecraft/core/IdMapper";

        Class<?> blkCls = resolveClass(cl, sym, MOJANG_BLOCK);
        Class<?> bpCls = resolveClass(cl, sym, clsBp);
        Class<?> ipCls = resolveClass(cl, sym, clsIp);
        if (blkCls == null || bpCls == null || ipCls == null) {
            diag.warn("MC21_REG_CLASSES_MISSING", "Deferring content registration: Block/Item classes absent");
            return false;
        }
        MethodHandle mIdParse = bindMethod(cl, sym, MOJANG_RESOURCE_LOCATION, "parse",
            "(Ljava/lang/String;)L" + MOJANG_RESOURCE_LOCATION + ";", true);
        if (mIdParse == null) {
            mIdParse = bindMethod(cl, sym, MOJANG_RESOURCE_LOCATION, "tryParse",
                "(Ljava/lang/String;)L" + MOJANG_RESOURCE_LOCATION + ";", true);
        }
        MethodHandle mHas = bindMethod(cl, sym, MOJANG_REGISTRY, "containsKey",
            "(L" + MOJANG_RESOURCE_LOCATION + ";)Z", false);
        MethodHandle mRegRl = bindMethod(cl, sym, MOJANG_REGISTRY, "register",
            "(L" + MOJANG_REGISTRY + ";L" + MOJANG_RESOURCE_LOCATION + ";Ljava/lang/Object;)Ljava/lang/Object;", true);
        MethodHandle mRegKey = bindMethod(cl, sym, MOJANG_REGISTRY, "register",
            "(L" + MOJANG_REGISTRY + ";L" + MOJANG_RESOURCE_KEY + ";Ljava/lang/Object;)Ljava/lang/Object;", true);
        MethodHandle mRkCreate = bindMethod(cl, sym, MOJANG_RESOURCE_KEY, "create",
            "(L" + MOJANG_RESOURCE_KEY + ";L" + MOJANG_RESOURCE_LOCATION + ";)L" + MOJANG_RESOURCE_KEY + ";", true);
        Object rkBlocks = readStaticField(cl, sym, "net/minecraft/core/registries/Registries", "BLOCK");
        Object rkItems = readStaticField(cl, sym, "net/minecraft/core/registries/Registries", "ITEM");
        boolean useRk = (mRegKey != null && mRkCreate != null && rkBlocks != null && rkItems != null);
        if (mIdParse == null || mHas == null || (mRegRl == null && !useRk)) {
            diag.warn("MC21_REG_HANDLES_MISSING",
                "Deferring content registration: Registry/ResourceLocation handles unavailable");
            return false;
        }

        Object stMap = readStaticField(cl, sym, MOJANG_BLOCK, "BLOCK_STATE_REGISTRY");
        MethodHandle mBpOf = bindMethod(cl, sym, clsBp, "of", "()L" + clsBp + ";", true);
        MethodHandle mBpStrength = bindMethod(cl, sym, clsBp, "strength", "(FF)L" + clsBp + ";", false);
        MethodHandle mBpLight = bindMethod(cl, sym, clsBp, "lightLevel",
            "(Ljava/util/function/ToIntFunction;)L" + clsBp + ";", false);
        MethodHandle mBpNoOcc = bindMethod(cl, sym, clsBp, "noOcclusion", "()L" + clsBp + ";", false);
        MethodHandle mBpReqTool = bindMethod(cl, sym, clsBp, "requiresCorrectToolForDrops", "()L" + clsBp + ";", false);
        MethodHandle mDefState = bindMethod(cl, sym, MOJANG_BLOCK, "defaultBlockState",
            "()L" + MOJANG_BLOCK_STATE + ";", false);
        MethodHandle mGetSd = bindMethod(cl, sym, MOJANG_BLOCK, "getStateDefinition",
            "()L" + MOJANG_STATE_DEFINITION + ";", false);
        MethodHandle mPoss = bindMethod(cl, sym, MOJANG_STATE_DEFINITION, "getPossibleStates",
            "()Lcom/google/common/collect/ImmutableList;", false);
        MethodHandle mInitCache = bindMethod(cl, sym, MOJANG_BLOCK_STATE_BASE, "initCache", "()V", false);
        final MethodHandle mGetVal = bindMethod(cl, sym, clsSh, "getValue",
            "(L" + clsProp + ";)Ljava/lang/Comparable;", false);
        MethodHandle mStGetId = bindMethod(cl, sym, MOJANG_ID_MAP, "getId", "(Ljava/lang/Object;)I", false);
        MethodHandle mStAdd = bindMethod(cl, sym, clsIdMapper, "add", "(Ljava/lang/Object;)V", false);
        if (mStAdd == null && stMap != null) {
            mStAdd = findUniqueVoidSingleObjectMethod(stMap.getClass());
        }
        MethodHandle mIpCtor = bindMethod(cl, sym, clsIp, "<init>", "()V", false);

        final Object propLit = readStaticField(cl, sym, clsBsp, "LIT");

        int nBlk = 0;
        int nItm = 0;
        int failedBlk = 0;
        int failedItm = 0;
        int rowFailures = 0;
        boolean missingFactory = false;
        Msh2ShapeReader msh2 = runtime.shapeReader();
        try {
            if (proxyClassLoader == null || proxyClassLoader.getParent() != cl) {
                proxyClassLoader = new ProxyBlockFactory.ProxyChildClassLoader(
                    cl, MinecraftAdapter21.class.getClassLoader());
                proxyBlockClass = null;
                proxyBlockWaterloggedClass = null;
                proxyItemClass = null;
                proxyBlockItemClass = null;
                proxyArmorItemClass = null;
            }

            if (blocks.length > 0 && mBpOf == null) {
                diag.warn("MC21_REG_BLK_FACTORY_MISSING",
                    "BlockBehaviour$Properties.of() unavailable for " + blocks.length + " blocks");
                missingFactory = true;
            } else if (blocks.length > 0) {
                ProxyBlockFactory.BlockSymbols bSyms = ProxyBlockFactory.BlockSymbols.forVersion(HostAbi.MC_1_21_1, sym);
                Constructor<?> cBlk = null;
                Constructor<?> cBlkWl = null;
                boolean cBlkFailed = false;
                boolean cBlkWlFailed = false;
                for (int i = 0; i < blocks.length; i++) {
                    BlockDef b = blocks[i];
                    if (b == null || b.id.isEmpty()) {
                        continue;
                    }
                    try {
                    Object rid = mIdParse.invoke(b.id);
                    if (rid == null) {
                        failedBlk++;
                        rowFailures++;
                        diag.warn("MCNT_REG_ROW_FAIL",
                            "MC21 block " + b.id + " (defId=" + b.defId + "): ResourceLocation.tryParse returned null");
                        continue;
                    }
                    if ((boolean) mHas.invoke(blkReg, rid)) {
                        continue;
                    }
                    boolean waterlogged = (b.flags & ProxyBlockFactory.BLK_WATERLOGGABLE) != 0
                        || (b.stateBits & ProxyBlockFactory.STATE_WATERLOGGED) != 0;
                    Constructor<?> ctor;
                    if (waterlogged) {
                        if (cBlkWl == null && !cBlkWlFailed) {
                            try {
                                if (proxyBlockWaterloggedClass == null) {
                                    String name = ProxyBlockFactory.defaultClassName(HostAbi.MC_1_21_1) + "_WL";
                                    byte[] bytes = ProxyBlockFactory.generate(ProxyBlockFactory.BlockSpec.builder(HostAbi.MC_1_21_1)
                                        .className(name).waterlogged(true).symbols(bSyms).build());
                                    proxyBlockWaterloggedClass = proxyClassLoader.define(name.replace('/', '.'), bytes);
                                }
                                cBlkWl = proxyBlockWaterloggedClass.getConstructor(bpCls, int.class);
                            } catch (Throwable t) {
                                if (t instanceof VirtualMachineError) {
                                    throw (VirtualMachineError) t;
                                }
                                cBlkWlFailed = true;
                                missingFactory = true;
                                diag.warn("MC21_REG_BLK_FACTORY_FAIL", "Waterlogged ProxyBlock factory failed: " + t);
                            }
                        }
                        ctor = cBlkWl;
                    } else {
                        if (cBlk == null && !cBlkFailed) {
                            try {
                                if (proxyBlockClass == null) {
                                    String name = ProxyBlockFactory.defaultClassName(HostAbi.MC_1_21_1);
                                    byte[] bytes = ProxyBlockFactory.generate(ProxyBlockFactory.BlockSpec.builder(HostAbi.MC_1_21_1)
                                        .className(name).waterlogged(false).symbols(bSyms).build());
                                    proxyBlockClass = proxyClassLoader.define(name.replace('/', '.'), bytes);
                                }
                                cBlk = proxyBlockClass.getConstructor(bpCls, int.class);
                            } catch (Throwable t) {
                                if (t instanceof VirtualMachineError) {
                                    throw (VirtualMachineError) t;
                                }
                                cBlkFailed = true;
                                missingFactory = true;
                                diag.warn("MC21_REG_BLK_FACTORY_FAIL", "ProxyBlock factory failed: " + t);
                            }
                        }
                        ctor = cBlk;
                    }
                    if (ctor == null) {
                        failedBlk++;
                        rowFailures++;
                        missingFactory = true;
                        diag.warn("MCNT_REG_ROW_FAIL",
                            "MC21 block " + b.id + " (defId=" + b.defId + "): ProxyBlock constructor unavailable");
                        continue;
                    }
                    Object props = mBpOf.invoke();
                    if (mBpStrength != null) {
                        props = mBpStrength.invoke(props, b.hardness, b.blastRes);
                    }
                    int sb = normalizeStateBits(b.stateBits
                        | (waterlogged ? ProxyBlockFactory.STATE_WATERLOGGED : 0));
                    int effectiveLayer = ProxyBlockFactory.resolveClientRenderLayer(b.renderLayer, b.id);
                    boolean nonSolid = effectiveLayer == RENDER_CUTOUT || effectiveLayer == RENDER_TRANSLUCENT;
                    if (b.lightLevel > 0 && mBpLight != null) {
                        final int lv = Math.min(15, b.lightLevel);
                        ToIntFunction<Object> fn;
                        if ((sb & ProxyBlockFactory.STATE_LIT) != 0 && propLit != null && mGetVal != null) {
                            fn = new ToIntFunction<Object>() {
                                @Override
                                public int applyAsInt(Object s) {
                                    try {
                                        return Boolean.TRUE.equals(mGetVal.invoke(s, propLit)) ? lv : 0;
                                    } catch (Throwable t) {
                                        if (t instanceof VirtualMachineError) {
                                            throw (VirtualMachineError) t;
                                        }
                                        logOnceInfo("MC21_LIGHT_FN_ERR", "lightLevel predicate failed: " + t);
                                        return 0;
                                    }
                                }
                            };
                        } else {
                            fn = new ToIntFunction<Object>() {
                                @Override
                                public int applyAsInt(Object s) {
                                    return lv;
                                }
                            };
                        }
                        props = mBpLight.invoke(props, fn);
                    }
                    boolean hasMsh2 = blocksWithMsh2.contains(Integer.valueOf(b.defId))
                        || (validMcnts.size() <= 1 && msh2 != null
                            && msh2.hasShape(b.defId, Msh2ShapeReader.STATE_DEFAULT, Msh2ShapeReader.OUTLINE));
                    if (((b.flags & ProxyBlockFactory.BLK_OPAQUE) == 0
                        || (b.flags & ProxyBlockFactory.BLK_SUB_BOX_SHAPE) != 0
                        || nonSolid || hasMsh2) && mBpNoOcc != null) {
                        props = mBpNoOcc.invoke(props);
                    }
                    if ((b.flags & ProxyBlockFactory.BLK_REQUIRES_TOOL) != 0 && mBpReqTool != null) {
                        props = mBpReqTool.invoke(props);
                    }
                    Object blk;
                    ProxyBlockFactory.beginBlockInit(b.defId);
                    try {
                        blk = ctor.newInstance(props, Integer.valueOf(b.defId));
                    } finally {
                        ProxyBlockFactory.endBlockInit();
                    }
                    if (mRegRl != null) {
                        mRegRl.invoke(blkReg, rid, blk);
                    } else {
                        mRegKey.invoke(blkReg, mRkCreate.invoke(rkBlocks, rid), blk);
                    }
                    if (stMap != null && mStGetId != null && mStAdd != null && mInitCache != null) {
                        Object sd = mGetSd != null ? mGetSd.invoke(blk) : null;
                        Object allObj = (sd != null && mPoss != null) ? mPoss.invoke(sd) : null;
                        if (allObj instanceof Iterable<?>) {
                            for (Object st : (Iterable<?>) allObj) {
                                if (st != null) {
                                    if ((int) mStGetId.invoke(stMap, st) < 0) {
                                        mStAdd.invoke(stMap, st);
                                    }
                                    mInitCache.invoke(st);
                                }
                            }
                        } else if (mDefState != null) {
                            Object ds = mDefState.invoke(blk);
                            if (ds != null) {
                                if ((int) mStGetId.invoke(stMap, ds) < 0) {
                                    mStAdd.invoke(stMap, ds);
                                }
                                mInitCache.invoke(ds);
                            }
                        }
                    }
                    if (nonSolid) {
                        blockRenderLayers.put(blk, Integer.valueOf(effectiveLayer));
                    }
                    registeredBlocksByDef.put(Integer.valueOf(b.defId), blk);
                    registeredBlocksById.put(b.id, blk);
                    defIdByBlock.put(blk, Integer.valueOf(b.defId));
                    recordBlockTint(b.defId, b.mapColor);
                    nBlk++;
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        failedBlk++;
                        rowFailures++;
                        diag.warn("MCNT_REG_ROW_FAIL",
                            "MC21 block " + b.id + " (defId=" + b.defId + "): " + t);
                    }
                }
            }
            if (nBlk > 0 && !runtime.isDedicatedServer()) {
                applyClientRenderLayersIfNeeded(cl);
            }

            if (items.length > 0 && mIpCtor == null) {
                diag.warn("MC21_REG_ITEM_FACTORY_MISSING",
                    "Item$Properties.<init>() unavailable for " + items.length + " items");
                missingFactory = true;
            } else if (items.length > 0) {
                Class<?> itmCls = resolveClass(cl, sym, MOJANG_ITEM);
                Class<?> biCls = resolveClass(cl, sym, "net/minecraft/world/item/BlockItem");
                Map<?, ?> byBlockMap = resolveItemByBlockMap(cl, sym, itmCls);
                MethodHandle mBiRegisterBlocks = resolveBlockItemRegisterBlocks(cl, sym, biCls, itmCls);
                Constructor<?> cItm = null;
                Constructor<?> cBi = null;
                Constructor<?> cArmor = null;
                boolean cItmFailed = false;
                boolean cBiFailed = false;
                Object armorMatHolder = null;
                Object[] armorTypes = null;
                boolean armorChecked = false;
                for (int i = 0; i < items.length; i++) {
                    ItemDef88 it = items[i];
                    if (it == null || it.id == null || it.id.isEmpty()) {
                        continue;
                    }
                    try {
                    Object rid = mIdParse.invoke(it.id);
                    if (rid == null) {
                        failedItm++;
                        rowFailures++;
                        diag.warn("MCNT_REG_ROW_FAIL",
                            "MC21 item " + it.id + " (defId=" + it.defId + "): ResourceLocation.tryParse returned null");
                        continue;
                    }
                    if ((boolean) mHas.invoke(itmReg, rid)) {
                        continue;
                    }
                    Object props = mIpCtor.invoke();
                    ProxyItemFactory.BoundItemSpec bound = ProxyItemFactory.applyProperties(props, it, HostAbi.MC_1_21_1, cl);
                    Object blk = null;
                    if (it.category == ItemDef88.ITEM_BLOCK_ITEM) {
                        blk = registeredBlocksById.get(it.id);
                        if (blk == null) {
                            blk = registeredBlocksByDef.get(Integer.valueOf(it.blockId));
                        }
                    }
                    Object item = null;
                    boolean isBlockItem = false;
                    if (blk != null) {
                        if (cBi == null && !cBiFailed) {
                            try {
                                if (proxyBlockItemClass == null) {
                                    String name = ProxyItemFactory.defaultBlockItemClassName(HostAbi.MC_1_21_1);
                                    byte[] bytes = ProxyItemFactory.generateBlockItem(HostAbi.MC_1_21_1, sym);
                                    proxyBlockItemClass = proxyClassLoader.define(name.replace('/', '.'), bytes);
                                }
                                cBi = proxyBlockItemClass.getConstructor(blkCls, ipCls, int.class);
                            } catch (Throwable t) {
                                if (t instanceof VirtualMachineError) {
                                    throw (VirtualMachineError) t;
                                }
                                cBiFailed = true;
                                missingFactory = true;
                                diag.warn("MC21_REG_BLOCKITEM_FACTORY_FAIL", "ProxyBlockItem factory failed: " + t);
                            }
                        }
                        if (cBi != null) {
                            item = cBi.newInstance(blk, props, Integer.valueOf(it.defId));
                            isBlockItem = true;
                        } else {
                            failedItm++;
                            rowFailures++;
                            missingFactory = true;
                            diag.warn("MCNT_REG_ROW_FAIL",
                                "MC21 block item " + it.id + " (defId=" + it.defId + "): ProxyBlockItem constructor unavailable");
                            continue;
                        }
                    } else if (bound.usesArmorSubclass && bound.armorSlot >= ItemDef88.ARMOR_HEAD
                        && bound.armorSlot <= ItemDef88.ARMOR_FEET) {
                        if (!armorChecked) {
                            armorChecked = true;
                            Class<?> holderCls = resolveClass(cl, sym, "net/minecraft/core/Holder");
                            Class<?> armorTypeCls = resolveClass(cl, sym, "net/minecraft/world/item/ArmorItem$Type");
                            armorMatHolder = readStaticField(cl, sym, "net/minecraft/world/item/ArmorMaterials", "IRON");
                            armorTypes = armorTypeCls != null ? armorTypeCls.getEnumConstants() : null;
                            if (holderCls != null && armorTypeCls != null && armorMatHolder != null && armorTypes != null
                                && armorTypes.length >= 4) {
                                try {
                                    if (proxyArmorItemClass == null) {
                                        String name = ProxyItemFactory.defaultArmorClassName(HostAbi.MC_1_21_1);
                                        byte[] bytes = ProxyItemFactory.generateArmorItem(HostAbi.MC_1_21_1, sym);
                                        proxyArmorItemClass = proxyClassLoader.define(name.replace('/', '.'), bytes);
                                    }
                                    cArmor = proxyArmorItemClass.getConstructor(holderCls, armorTypeCls, ipCls, int.class);
                                } catch (Throwable t) {
                                    if (t instanceof VirtualMachineError) {
                                        throw (VirtualMachineError) t;
                                    }
                                    logOnceInfo("MC21_ARMOR_PROXY_MISS",
                                        "ProxyArmorItem unavailable; registering armor as ProxyItem: " + t.getMessage());
                                }
                            }
                        }
                        if (cArmor != null) {
                            Object at = armorTypes[bound.armorSlot - 1];
                            item = cArmor.newInstance(armorMatHolder, at, props, Integer.valueOf(it.defId));
                        }
                    }
                    if (item == null) {
                        if (cItm == null && !cItmFailed) {
                            try {
                                if (proxyItemClass == null) {
                                    String name = ProxyItemFactory.defaultClassName(HostAbi.MC_1_21_1);
                                    byte[] bytes = ProxyItemFactory.generate(HostAbi.MC_1_21_1, sym);
                                    proxyItemClass = proxyClassLoader.define(name.replace('/', '.'), bytes);
                                }
                                cItm = proxyItemClass.getConstructor(ipCls, int.class);
                            } catch (Throwable t) {
                                if (t instanceof VirtualMachineError) {
                                    throw (VirtualMachineError) t;
                                }
                                cItmFailed = true;
                                missingFactory = true;
                                diag.warn("MC21_REG_ITEM_FACTORY_FAIL", "ProxyItem factory failed: " + t);
                            }
                        }
                        if (cItm == null) {
                            failedItm++;
                            rowFailures++;
                            missingFactory = true;
                            diag.warn("MCNT_REG_ROW_FAIL",
                                "MC21 item " + it.id + " (defId=" + it.defId + "): ProxyItem constructor unavailable");
                            continue;
                        }
                        item = cItm.newInstance(props, Integer.valueOf(it.defId));
                    }
                    if (mRegRl != null) {
                        mRegRl.invoke(itmReg, rid, item);
                    } else {
                        mRegKey.invoke(itmReg, mRkCreate.invoke(rkItems, rid), item);
                    }
                    if (isBlockItem) {
                        registerBlockItemInByBlock(byBlockMap, mBiRegisterBlocks, blk, item, it.id);
                        recordBlockItemTint(blk, it.blockId, item);
                    }
                    registeredItemsById.put(it.id, item);
                    HostWorldActions.ReflectiveItemStackResolver waResolver = this.worldActionsResolver;
                    if (waResolver != null) {
                        waResolver.registerItem(it.id, item);
                    }
                    recordCreativeItem(item);
                    long ih = Xxh64.hash(it.id);
                    itemsByHash.put(Long.valueOf(ih), item);
                    itemHashCache.put(item, Long.valueOf(ih));
                    itemNameByObj.put(item, it.id);
                    nItm++;
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        failedItm++;
                        rowFailures++;
                        diag.warn("MCNT_REG_ROW_FAIL",
                            "MC21 item " + it.id + " (defId=" + it.defId + "): " + t);
                    }
                }
            }
            registeredBlockCount += nBlk;
            registeredItemCount += nItm;
            boolean complete = !missingFactory && rowFailures == 0 && failedBlk == 0 && failedItm == 0;
            if (nBlk + nItm > 0 || rowFailures > 0 || missingFactory) {
                diag.info("MC21_CONTENT_REGISTERED",
                    "Registered content: blocks=" + nBlk + " items=" + nItm
                        + " failedBlocks=" + failedBlk + " failedItems=" + failedItm
                        + " rowFailures=" + rowFailures + " missingFactory=" + missingFactory);
            }
            return complete;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.error("MC21_CONTENT_REG_FAIL", "Content registration failed: " + t);
            return false;
        }
    }

    private void recordCreativeItem(Object item) {
        if (item == null) {
            return;
        }
        synchronized (registeredCreativeItems) {
            registeredCreativeItems.add(item);
            creativeTabsDirty = true;
            creativeTabsSyncedConn = null;
        }
    }

    private void populateCreativeTabs(ClassLoader cl) {
        List<Object> snapshot;
        synchronized (registeredCreativeItems) {
            creativeTabsDirty = false;
            if (registeredCreativeItems.isEmpty()) {
                return;
            }
            snapshot = new ArrayList<Object>(registeredCreativeItems);
        }
        SymbolTable syms = runtime.symbolTable();
        if (syms == null) {
            return;
        }
        try {
            if (cl != null) {
                CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_21_1, syms, snapshot, runtime.diagnostics(), cl);
            } else {
                CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_21_1, syms, snapshot, runtime.diagnostics());
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_CREATIVE_TAB_ERR", "CreativeTabBridge failed: " + t.getMessage());
        }
    }

    private void refreshKeybindsFromMcntIfNeeded() {
        if (mcntKeybindsFromClot || !runtime.keybindDefs().isEmpty()) {
            return;
        }
        List<byte[]> rawSections = readAllClotSectionBytes(HostCoreRuntime.SECT_CONTENT_DEFS);
        if (rawSections.isEmpty()) {
            return;
        }
        List<byte[]> validMcnts = new ArrayList<byte[]>(rawSections.size());
        for (int i = 0; i < rawSections.size(); i++) {
            byte[] sec = rawSections.get(i);
            if (sec != null && sec.length >= ItemDef88.MCNT_HEADER_BYTES
                && Xxh64.le32(sec, 0) == ItemDef88.MCNT_MAGIC) {
                validMcnts.add(sec);
            }
        }
        if (!validMcnts.isEmpty()) {
            this.mcntKeybinds = HostCoreRuntime.mergeMcntKeybinds(validMcnts, diag, "MC21_MCNT_KB_ERR");
            this.mcntKeybindsFromClot = true;
        }
    }

    private void maybeRegisterKeybinds(Handles hnd, Object mc, ClassLoader cl) {
        if (mc == null || hnd == null || hnd.gMcOptions == null || runtime.isDedicatedServer()) {
            return;
        }
        List<HostKeybindBridge.KeybindSpec> specs = this.mcntKeybinds;
        if (specs.isEmpty()) {
            specs = runtime.keybindDefs();
            if (specs.isEmpty()) {
                return;
            }
        }
        SymbolTable syms = runtime.symbolTable();
        if (syms == null) {
            return;
        }
        Object opts;
        try {
            opts = hnd.gMcOptions.invokeExact(mc);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_KEYBIND_OPTS_ERR", "Failed reading Minecraft.options for keybinds: " + t.getMessage());
            return;
        }
        if (opts == null) {
            return;
        }
        synchronized (keybindsLock) {
            Object prevOpts = keybindsRegisteredOptions != null ? keybindsRegisteredOptions.get() : null;
            SymbolTable prevSyms = keybindsRegisteredSymbols != null ? keybindsRegisteredSymbols.get() : null;
            if (prevOpts == opts && prevSyms == syms && keybindsRegisteredSpecs == specs) {
                return;
            }
            keybindsRegisteredOptions = new WeakReference<Object>(opts);
            keybindsRegisteredSymbols = new WeakReference<SymbolTable>(syms);
            keybindsRegisteredSpecs = specs;
        }
        try {
            ClassLoader useCl = cl != null ? cl : resolveGameClassLoader();
            int added = HostKeybindBridge.registerKeybinds(HostAbi.MC_1_21_1, opts, specs, syms, useCl, diag);
            if (added > 0) {
                diag.info("MC21_KEYBINDS_REGISTERED", "Registered keybinds into Options: count=" + added);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_KEYBIND_ERR", "HostKeybindBridge failed: " + t.getMessage());
        }
    }

    private void resetKeybindRegistrationState() {
        synchronized (keybindsLock) {
            keybindsRegisteredOptions = null;
            keybindsRegisteredSymbols = null;
            keybindsRegisteredSpecs = null;
        }
    }

    private static int rgbaToOpaqueArgb(int rgba) {
        return 0xFF000000 | ((rgba >>> 8) & 0x00FFFFFF);
    }

    private void recordBlockTint(int defId, int mapColor) {
        if (mapColor == 0) {
            return;
        }
        blockMapColorsByDef.put(Integer.valueOf(defId), Integer.valueOf(mapColor));
        markBlockColorsDirty();
    }

    private void recordBlockItemTint(Object blk, int fallbackBlockId, Object item) {
        if (item == null) {
            return;
        }
        Integer blkDef = blk != null ? defIdByBlock.get(blk) : null;
        if (blkDef == null) {
            blkDef = Integer.valueOf(fallbackBlockId);
        }
        if (blockMapColorsByDef.containsKey(blkDef)) {
            blockItemByBlockDef.put(blkDef, item);
            markBlockColorsDirty();
        }
    }

    private void markBlockColorsDirty() {
        synchronized (blockColorsLock) {
            blockColorsGeneration++;
            blockColorsDirty = true;
        }
    }

    private void resetBlockColorRegistrationState() {
        synchronized (blockColorsLock) {
            blockColorsAppliedTarget = null;
            blockColorsUnmappedSymbols = null;
            appliedBlockColorBlocks.clear();
            itemColorsAppliedTarget = null;
            itemColorsUnmappedSymbols = null;
            appliedItemColorItems.clear();
            blockColorsLastSymbols = null;
            blockColorsGeneration++;
            blockColorsDirty = !blockMapColorsByDef.isEmpty();
        }
    }

    private void maybeRegisterBlockColors(Object mc, ClassLoader cl) {
        if (mc == null || blockMapColorsByDef.isEmpty() || runtime.isDedicatedServer()) {
            return;
        }
        SymbolTable sym = runtime.symbolTable();
        if (sym == null || (!blockColorsDirty && blockColorsLastSymbols == sym)) {
            return;
        }
        ClassLoader useCl = cl != null ? cl : mc.getClass().getClassLoader();
        if (useCl == null) {
            useCl = resolveGameClassLoader();
        }
        if (useCl == null) {
            return;
        }
        synchronized (blockColorsLock) {
            if (blockMapColorsByDef.isEmpty() || (!blockColorsDirty && blockColorsLastSymbols == sym)) {
                return;
            }
            int gen = blockColorsGeneration;
            boolean blocksDone = registerPendingBlockColors21Locked(mc, sym, useCl);
            boolean itemsDone = registerPendingItemColors21Locked(mc, sym, useCl);
            if (blocksDone && itemsDone && blockColorsGeneration == gen && runtime.symbolTable() == sym) {
                blockColorsDirty = false;
                blockColorsLastSymbols = sym;
            }
        }
    }

    private boolean registerPendingBlockColors21Locked(Object mc, SymbolTable sym, ClassLoader cl) {
        if (blockColorsUnmappedSymbols != null && blockColorsUnmappedSymbols.get() == sym) {
            return true;
        }
        if (sym.findClass(MOJANG_BLOCK_COLORS) == null
            || sym.findClass(MOJANG_BLOCK_COLOR) == null
            || sym.findClass(MOJANG_BLOCK) == null) {
            blockColorsUnmappedSymbols = new WeakReference<SymbolTable>(sym);
            return true;
        }
        String getBcDesc = "()L" + MOJANG_BLOCK_COLORS + ";";
        MethodHandle mGetBc = sym.findMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getBlockColors", getBcDesc) != null
            ? bindMethod(cl, sym, Mc21PatchPlan.MOJANG_MINECRAFT, "getBlockColors", getBcDesc, false)
            : null;
        if (mGetBc == null && sym.findField(Mc21PatchPlan.MOJANG_MINECRAFT, "blockColors") != null) {
            mGetBc = bindFieldGetter(cl, sym, Mc21PatchPlan.MOJANG_MINECRAFT, "blockColors", false);
        }
        String regDesc = "(L" + MOJANG_BLOCK_COLOR + ";[L" + MOJANG_BLOCK + ";)V";
        MethodHandle mReg = sym.findMethod(MOJANG_BLOCK_COLORS, "register", regDesc) != null
            ? bindMethod(cl, sym, MOJANG_BLOCK_COLORS, "register", regDesc, false)
            : null;
        Class<?> blkCls = resolveClass(cl, sym, MOJANG_BLOCK);
        Class<?> bcIf = resolveClass(cl, sym, MOJANG_BLOCK_COLOR);
        if (mGetBc == null || mReg == null || blkCls == null || bcIf == null || !bcIf.isInterface()) {
            blockColorsUnmappedSymbols = new WeakReference<SymbolTable>(sym);
            return true;
        }
        Object bc;
        try {
            bc = mGetBc.asType(MT_O_O).invokeExact(mc);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_BLOCK_COLORS_GET_ERR", "Failed reading Minecraft.blockColors: " + t.getMessage());
            return true;
        }
        if (bc == null) {
            return false;
        }
        if (blockColorsAppliedTarget == null || blockColorsAppliedTarget.get() != bc) {
            appliedBlockColorBlocks.clear();
            blockColorsAppliedTarget = new WeakReference<Object>(bc);
        }
        Map<Integer, List<Object>> byColor = new LinkedHashMap<Integer, List<Object>>();
        for (Map.Entry<Integer, Object> e : registeredBlocksByDef.entrySet()) {
            Integer defId = e.getKey();
            Object blk = e.getValue();
            if (defId == null || blk == null || !blkCls.isInstance(blk) || appliedBlockColorBlocks.contains(blk)) {
                continue;
            }
            Integer rgba = blockMapColorsByDef.get(defId);
            if (rgba == null || rgba.intValue() == 0) {
                continue;
            }
            Integer argb = Integer.valueOf(rgbaToOpaqueArgb(rgba.intValue()));
            List<Object> bucket = byColor.get(argb);
            if (bucket == null) {
                bucket = new ArrayList<Object>();
                byColor.put(argb, bucket);
            }
            bucket.add(blk);
        }
        if (byColor.isEmpty()) {
            return true;
        }
        SymbolTable.Entry eGetColor = sym.findMethod(MOJANG_BLOCK_COLOR, "getColor", DESC_BLOCK_COLOR_GET);
        final String getColorName = eGetColor != null ? eGetColor.name() : null;
        ClassLoader proxyCl = bcIf.getClassLoader() != null ? bcIf.getClassLoader() : cl;
        MethodHandle mRegFixed = mReg.asFixedArity().asType(MT_V_OOO);
        int registered = 0;
        try {
            for (Map.Entry<Integer, List<Object>> entry : byColor.entrySet()) {
                final int colorArgb = entry.getKey().intValue();
                List<Object> bucket = entry.getValue();
                Object proxy = Proxy.newProxyInstance(proxyCl, new Class<?>[] { bcIf }, new InvocationHandler() {
                    @Override
                    public Object invoke(Object p, Method method, Object[] args) {
                        if (method.getDeclaringClass() == Object.class) {
                            return invokeObjectMethod(p, method, args, "MarrowBlockColor");
                        }
                        if (getColorName != null && !getColorName.equals(method.getName())) {
                            return Integer.valueOf(-1);
                        }
                        int tint = (args != null && args.length >= 4 && args[3] instanceof Integer)
                            ? ((Integer) args[3]).intValue()
                            : 0;
                        return Integer.valueOf(tint == 0 ? colorArgb : -1);
                    }
                });
                Object arr = Array.newInstance(blkCls, bucket.size());
                for (int i = 0; i < bucket.size(); i++) {
                    Array.set(arr, i, bucket.get(i));
                }
                mRegFixed.invokeExact(bc, proxy, arr);
                appliedBlockColorBlocks.addAll(bucket);
                registered += bucket.size();
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_BLOCK_COLORS_REG_ERR", "BlockColors.register failed: " + t.getMessage());
            return true;
        }
        if (registered > 0) {
            diag.info("MC21_BLOCK_COLORS_REGISTERED",
                "Registered block tint callbacks: blocks=" + registered + " colors=" + byColor.size());
        }
        return true;
    }

    private boolean registerPendingItemColors21Locked(Object mc, SymbolTable sym, ClassLoader cl) {
        if (itemColorsUnmappedSymbols != null && itemColorsUnmappedSymbols.get() == sym) {
            return true;
        }
        if (sym.findClass(MOJANG_ITEM_COLORS) == null
            || sym.findClass(MOJANG_ITEM_COLOR) == null
            || sym.findClass(MOJANG_ITEM_LIKE) == null) {
            itemColorsUnmappedSymbols = new WeakReference<SymbolTable>(sym);
            return true;
        }
        MethodHandle mGetIc = sym.findField(Mc21PatchPlan.MOJANG_MINECRAFT, "itemColors") != null
            ? bindFieldGetter(cl, sym, Mc21PatchPlan.MOJANG_MINECRAFT, "itemColors", false)
            : null;
        String getIcDesc = "()L" + MOJANG_ITEM_COLORS + ";";
        if (mGetIc == null && sym.findMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getItemColors", getIcDesc) != null) {
            mGetIc = bindMethod(cl, sym, Mc21PatchPlan.MOJANG_MINECRAFT, "getItemColors", getIcDesc, false);
        }
        String regDesc = "(L" + MOJANG_ITEM_COLOR + ";[L" + MOJANG_ITEM_LIKE + ";)V";
        MethodHandle mReg = sym.findMethod(MOJANG_ITEM_COLORS, "register", regDesc) != null
            ? bindMethod(cl, sym, MOJANG_ITEM_COLORS, "register", regDesc, false)
            : null;
        Class<?> itemLikeCls = resolveClass(cl, sym, MOJANG_ITEM_LIKE);
        Class<?> icIf = resolveClass(cl, sym, MOJANG_ITEM_COLOR);
        if (mGetIc == null || mReg == null || itemLikeCls == null || icIf == null || !icIf.isInterface()) {
            itemColorsUnmappedSymbols = new WeakReference<SymbolTable>(sym);
            return true;
        }
        Object ic;
        try {
            ic = mGetIc.asType(MT_O_O).invokeExact(mc);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_ITEM_COLORS_GET_ERR", "Failed reading Minecraft.itemColors: " + t.getMessage());
            return true;
        }
        if (ic == null) {
            return false;
        }
        if (itemColorsAppliedTarget == null || itemColorsAppliedTarget.get() != ic) {
            appliedItemColorItems.clear();
            itemColorsAppliedTarget = new WeakReference<Object>(ic);
        }
        Map<Integer, List<Object>> byColor = new LinkedHashMap<Integer, List<Object>>();
        for (Map.Entry<Integer, Integer> e : blockMapColorsByDef.entrySet()) {
            Integer defId = e.getKey();
            Integer rgba = e.getValue();
            if (defId == null || rgba == null || rgba.intValue() == 0) {
                continue;
            }
            Object candidate = blockItemByBlockDef.get(defId);
            if (candidate == null) {
                candidate = registeredBlocksByDef.get(defId);
            }
            if (candidate == null || !itemLikeCls.isInstance(candidate) || appliedItemColorItems.contains(candidate)) {
                continue;
            }
            Integer argb = Integer.valueOf(rgbaToOpaqueArgb(rgba.intValue()));
            List<Object> bucket = byColor.get(argb);
            if (bucket == null) {
                bucket = new ArrayList<Object>();
                byColor.put(argb, bucket);
            }
            bucket.add(candidate);
        }
        if (byColor.isEmpty()) {
            return true;
        }
        SymbolTable.Entry eGetColor = sym.findMethod(MOJANG_ITEM_COLOR, "getColor", DESC_ITEM_COLOR_GET);
        final String getColorName = eGetColor != null ? eGetColor.name() : null;
        ClassLoader proxyCl = icIf.getClassLoader() != null ? icIf.getClassLoader() : cl;
        MethodHandle mRegFixed = mReg.asFixedArity().asType(MT_V_OOO);
        int registered = 0;
        try {
            for (Map.Entry<Integer, List<Object>> entry : byColor.entrySet()) {
                final int colorArgb = entry.getKey().intValue();
                List<Object> bucket = entry.getValue();
                Object proxy = Proxy.newProxyInstance(proxyCl, new Class<?>[] { icIf }, new InvocationHandler() {
                    @Override
                    public Object invoke(Object p, Method method, Object[] args) {
                        if (method.getDeclaringClass() == Object.class) {
                            return invokeObjectMethod(p, method, args, "MarrowItemColor");
                        }
                        if (getColorName != null && !getColorName.equals(method.getName())) {
                            return Integer.valueOf(-1);
                        }
                        int tint = (args != null && args.length >= 2 && args[1] instanceof Integer)
                            ? ((Integer) args[1]).intValue()
                            : 0;
                        return Integer.valueOf(tint == 0 ? colorArgb : -1);
                    }
                });
                Object arr = Array.newInstance(itemLikeCls, bucket.size());
                for (int i = 0; i < bucket.size(); i++) {
                    Array.set(arr, i, bucket.get(i));
                }
                mRegFixed.invokeExact(ic, proxy, arr);
                appliedItemColorItems.addAll(bucket);
                registered += bucket.size();
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_ITEM_COLORS_REG_ERR", "ItemColors.register failed: " + t.getMessage());
            return true;
        }
        if (registered > 0) {
            diag.info("MC21_ITEM_COLORS_REGISTERED",
                "Registered item tint callbacks: items=" + registered + " colors=" + byColor.size());
        }
        return true;
    }

    private void maybePopulateCreativeTabsOnTick(Handles hnd, Object mc) {
        if (mc == null || hnd == null || hnd.mMcGetConnection == null || runtime.isDedicatedServer()) {
            return;
        }
        try {
            Object conn = hnd.mMcGetConnection.invoke(mc);
            if (conn == null) {
                creativeTabsSyncedConn = null;
                requestDestroyShadowResources(false);
                requestReleaseChunkEntitySidecars(false);
                return;
            }
            if (creativeTabsSyncedConn == conn) {
                return;
            }
            creativeTabsSyncedConn = conn;
            CreativeTabBridge.markConnectionSynced();
            populateCreativeTabs(mc.getClass().getClassLoader());
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_CREATIVE_CONN_ERR", "Failed reading client connection for Creative tabs: " + t.getMessage());
        }
    }

    /**
     * Applies client render layers for a single late-registered dynamic proxy block via
     * {@link ProxyBlockFactory#applyClientRenderLayer}. No-op on dedicated servers.
     */
    public synchronized boolean applyClientRenderLayer(Object block, int defId, ClassLoader cl) {
        if (runtime.isDedicatedServer() || block == null) {
            return false;
        }
        ClassLoader use = cl != null ? cl : resolveGameClassLoader();
        SymbolTable sym = runtime.symbolTable();
        if (use == null || sym == null) {
            return false;
        }
        boolean applied = ProxyBlockFactory.applyClientRenderLayer(block, defId, HostAbi.MC_1_21_1, sym, use, diag);
        if (applied || ProxyBlockFactory.resolveClientRenderLayer(defId) == ProxyBlockFactory.RENDER_SOLID) {
            appliedRenderLayerDefs.add(Integer.valueOf(defId));
        }
        return applied;
    }

    private void registerEntitiesAndEffects(
        ClassLoader cl,
        SymbolTable sym,
        List<ProxyEntityFactory.EntityDef> entities,
        List<ProxyEntityFactory.EffectDef> effects
    ) {
        if (!entities.isEmpty()) {
            ProxyEntityFactory.RegisteredEntity[] regEnt =
                ProxyEntityFactory.registerEntitiesModern(HostAbi.MC_1_21_1, sym, cl, entities);
            Map<String, Object> entById = HostCoreRuntime.indexRegisteredEntitiesById();
            registeredEntityTypesByDefId.clear();
            for (int i = 0; i < entities.size(); i++) {
                ProxyEntityFactory.EntityDef def = entities.get(i);
                if (def == null) {
                    continue;
                }
                String norm = HostCoreRuntime.normalizeContentId(def.id);
                Object entType = norm != null ? entById.get(norm) : null;
                if (entType != null) {
                    registeredEntityTypesByDefId.put(Integer.valueOf(def.defId), entType);
                }
            }
            for (int i = 0; i < regEnt.length; i++) {
                ProxyEntityFactory.RegisteredEntity re = regEnt[i];
                if (re != null && re.def != null && re.entityType != null) {
                    registeredEntityTypesByDefId.putIfAbsent(Integer.valueOf(re.def.defId), re.entityType);
                }
            }
            customEntitiesFromMcnt = true;
            if (regEnt.length > 0) {
                diag.info("MC21_ENTITIES_REGISTERED", "Registered custom entities: count=" + regEnt.length);
            }
        } else if (customEntitiesFromMcnt) {
            registeredEntityTypesByDefId.clear();
            customEntitiesFromMcnt = false;
        }
        if (effects.isEmpty()) {
            if (customEffectsFromMcnt) {
                registeredEffectsByWireId.clear();
                customEffectsFromMcnt = false;
            }
            return;
        }
        Map<Integer, Object> newlyReg =
            ProxyEntityFactory.registerMobEffectsModern(HostAbi.MC_1_21_1, sym, cl, effects);
        Map<String, Object> byId = HostCoreRuntime.indexRegisteredEffectsById();
        registeredEffectsByWireId.clear();
        int mapped = 0;
        for (int i = 0; i < effects.size(); i++) {
            ProxyEntityFactory.EffectDef def = effects.get(i);
            if (def == null) {
                continue;
            }
            int wireId = ProxyEntityFactory.EFFECT_WIRE_ID_BASE + i;
            if (wireId > ProxyEntityFactory.EFFECT_WIRE_ID_MAX) {
                break;
            }
            String norm = HostCoreRuntime.normalizeContentId(def.id);
            Object eff = norm != null ? byId.get(norm) : null;
            if (eff == null) {
                eff = newlyReg.get(Integer.valueOf(wireId));
            }
            if (eff != null) {
                registeredEffectsByWireId.put(Integer.valueOf(wireId), eff);
                mapped++;
            }
        }
        customEffectsFromMcnt = true;
        if (mapped > 0 || !newlyReg.isEmpty()) {
            diag.info("MC21_EFFECTS_REGISTERED",
                "Registered custom mob effects: registered=" + newlyReg.size() + " mapped=" + mapped);
        }
    }

    private synchronized void registerEntityClientRenderersIfNeeded(ClassLoader cl) {
        if (entityRenderersRegistered || runtime.isDedicatedServer()) {
            return;
        }
        Map<Object, ProxyEntityFactory.EntityDef> registered = ProxyEntityFactory.registeredEntityMap();
        if (registered.isEmpty()) {
            return;
        }
        ClassLoader use = cl != null ? cl : resolveGameClassLoader();
        SymbolTable sym = runtime.symbolTable();
        if (use == null || sym == null) {
            return;
        }
        int added = ProxyEntityFactory.registerNoopClientRenderersModern(HostAbi.MC_1_21_1, sym, use, registered);
        entityRenderersRegistered = true;
        if (added > 0) {
            diag.info("MC21_ENTITY_RENDERERS_REGISTERED", "Registered noop entity renderers: count=" + added);
        }
    }

    private synchronized void applyClientRenderLayersIfNeeded(ClassLoader cl) {
        if (runtime.isDedicatedServer() || registeredBlocksByDef.isEmpty()) {
            return;
        }
        ClassLoader use = cl != null ? cl : resolveGameClassLoader();
        SymbolTable sym = runtime.symbolTable();
        if (use == null || sym == null) {
            return;
        }
        if (!renderLayersApplied) {
            boolean hasNonSolid = hasNonSolidRegisteredBlock21();
            int applied = ProxyBlockFactory.applyAllClientRenderLayers(
                registeredBlocksByDef, HostAbi.MC_1_21_1, sym, use, diag);
            if (!hasNonSolid || applied > 0) {
                renderLayersApplied = true;
                appliedRenderLayerDefs.addAll(registeredBlocksByDef.keySet());
            }
            return;
        }
        for (Map.Entry<Integer, Object> e : registeredBlocksByDef.entrySet()) {
            Integer defId = e.getKey();
            Object blk = e.getValue();
            if (defId != null && blk != null && !appliedRenderLayerDefs.contains(defId)) {
                applyClientRenderLayer(blk, defId.intValue(), use);
            }
        }
    }

    private boolean hasNonSolidRegisteredBlock21() {
        for (Integer defId : registeredBlocksByDef.keySet()) {
            if (defId != null && ProxyBlockFactory.resolveClientRenderLayer(defId.intValue()) != ProxyBlockFactory.RENDER_SOLID) {
                return true;
            }
        }
        return false;
    }

    private Map<?, ?> resolveItemByBlockMap(ClassLoader cl, SymbolTable sym, Class<?> itmCls) {
        Object raw = readStaticField(cl, sym, MOJANG_ITEM, "BY_BLOCK");
        if (raw instanceof Map<?, ?>) {
            return (Map<?, ?>) raw;
        }
        if (itmCls == null) {
            return null;
        }
        Field found = null;
        Field[] fields = itmCls.getDeclaredFields();
        for (int i = 0; i < fields.length; i++) {
            Field f = fields[i];
            if (Modifier.isStatic(f.getModifiers()) && Map.class.isAssignableFrom(f.getType())) {
                if (found != null) {
                    return null;
                }
                found = f;
            }
        }
        if (found == null) {
            return null;
        }
        try {
            found.setAccessible(true);
            Object val = found.get(null);
            return (val instanceof Map<?, ?>) ? (Map<?, ?>) val : null;
        } catch (IllegalAccessException | SecurityException e) {
            logOnceInfo("MC21_BY_BLOCK_ACCESS_FAIL", "Could not read Item.BY_BLOCK: " + e);
            return null;
        }
    }

    private MethodHandle resolveBlockItemRegisterBlocks(
        ClassLoader cl, SymbolTable sym, Class<?> biCls, Class<?> itmCls
    ) {
        MethodHandle mh = bindMethod(cl, sym, "net/minecraft/world/item/BlockItem", "registerBlocks",
            "(Ljava/util/Map;L" + MOJANG_ITEM + ";)V", false);
        if (mh != null || biCls == null || itmCls == null) {
            return mh;
        }
        Method found = null;
        Method[] methods = biCls.getDeclaredMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (!Modifier.isStatic(m.getModifiers()) && Modifier.isPublic(m.getModifiers())
                && m.getReturnType() == void.class) {
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length == 2 && ps[0] == Map.class && ps[1] == itmCls) {
                    if (found != null) {
                        return null;
                    }
                    found = m;
                }
            }
        }
        if (found == null) {
            return null;
        }
        try {
            found.setAccessible(true);
            return lookup.unreflect(found);
        } catch (ReflectiveOperationException | SecurityException e) {
            logOnceInfo("MC21_BI_REGBLK_FAIL", "Could not unreflect BlockItem.registerBlocks: " + e);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private void registerBlockItemInByBlock(
        Map<?, ?> byBlockMap, MethodHandle mBiRegisterBlocks, Object blk, Object item, String id
    ) {
        if (blk == null || item == null) {
            return;
        }
        if (byBlockMap == null) {
            logOnceInfo("MC21_BY_BLOCK_MISSING", "Item.BY_BLOCK map unavailable; Block.asItem() may return air");
            return;
        }
        if (mBiRegisterBlocks != null) {
            try {
                mBiRegisterBlocks.invoke(item, byBlockMap, item);
                return;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.warn("MC21_BY_BLOCK_REG_FAIL",
                    "BlockItem.registerBlocks failed for " + id + "; falling back to map.put: " + t);
            }
        }
        try {
            ((Map<Object, Object>) byBlockMap).put(blk, item);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("MC21_BY_BLOCK_PUT_FAIL", "Item.BY_BLOCK.put failed for " + id + ": " + t);
        }
    }

    private MethodHandle findUniqueVoidSingleObjectMethod(Class<?> cls) {
        Method found = null;
        Method[] methods = cls.getDeclaredMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (!Modifier.isStatic(m.getModifiers()) && Modifier.isPublic(m.getModifiers())
                && m.getReturnType() == void.class) {
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length == 1 && ps[0] == Object.class) {
                    if (found != null) {
                        return null;
                    }
                    found = m;
                }
            }
        }
        if (found == null) {
            return null;
        }
        try {
            found.setAccessible(true);
            return lookup.unreflect(found);
        } catch (ReflectiveOperationException | SecurityException e) {
            return null;
        }
    }

    private static final class CachedDimId {
        final Object key;
        final int dimId;

        CachedDimId(Object key, int dimId) {
            this.key = key;
            this.dimId = dimId;
        }
    }

    private static int normalizeStateBits(int sb) {
        int m = sb & (ProxyBlockFactory.STATE_FACING
            | ProxyBlockFactory.STATE_LIT
            | ProxyBlockFactory.STATE_TIER
            | ProxyBlockFactory.STATE_AXIS
            | ProxyBlockFactory.STATE_OPEN
            | ProxyBlockFactory.STATE_POWERED
            | ProxyBlockFactory.STATE_WATERLOGGED
            | ProxyBlockFactory.STATE_ACTIVE
            | ProxyBlockFactory.STATE_FACING_6);
        return (m & ProxyBlockFactory.STATE_FACING_6) != 0 ? (m & ~ProxyBlockFactory.STATE_FACING) : m;
    }

    private static void addNamespace(Set<String> out, String id) {
        if (id == null) {
            return;
        }
        int c = id.indexOf(':');
        if (c > 0) {
            String ns = id.substring(0, c);
            if (VirtualPackV2.isSafeNamespace(ns)) {
                out.add(ns);
            }
        }
    }

    // -------------------------------------------------------------------------
    // VirtualPackV2 PackRepository source injection
    // -------------------------------------------------------------------------

    private Object detectPackType(Object[] sources, Class<?> ptCls) {
        for (int i = 0; i < sources.length; i++) {
            Object s = sources[i];
            if (s == null) {
                continue;
            }
            for (Class<?> k = s.getClass(); k != null; k = k.getSuperclass()) {
                Field[] fields = k.getDeclaredFields();
                for (int j = 0; j < fields.length; j++) {
                    Field f = fields[j];
                    if (f.getType() == ptCls) {
                        try {
                            f.setAccessible(true);
                            Object v = Modifier.isStatic(f.getModifiers()) ? f.get(null) : f.get(s);
                            if (v != null) {
                                return v;
                            }
                        } catch (ReflectiveOperationException | RuntimeException e) {
                            logOnceInfo("MC21_PACKTYPE_DETECT_ERR", "Could not inspect PackType field: " + e.getMessage());
                        }
                    }
                }
            }
        }
        return null;
    }

    private final class MarrowPackSourceHandler implements InvocationHandler {
        private final ClassLoader cl;
        private final SymbolTable sym;
        private final VirtualPackV2 vpack;
        private final Object packType;

        MarrowPackSourceHandler(ClassLoader cl, SymbolTable sym, VirtualPackV2 vpack, Object packType) {
            this.cl = cl;
            this.sym = sym;
            this.vpack = vpack;
            this.packType = packType;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getDeclaringClass() == Object.class) {
                return invokeObjectMethod(proxy, method, args, "MarrowRepositorySource");
            }
            if (args != null && args.length == 1 && args[0] instanceof Consumer<?>) {
                vpack.invalidateIndex();
                Object pack = buildVirtualPack(cl, sym, vpack, packType);
                if (pack != null) {
                    acceptConsumer((Consumer<?>) args[0], pack);
                }
                return null;
            }
            return null;
        }
    }

    private Object buildVirtualPack(ClassLoader cl, SymbolTable sym, final VirtualPackV2 vpack, final Object packType) {
        try {
            Class<?> compC = resolveClass(cl, sym, "net/minecraft/network/chat/Component");
            Class<?> psC = resolveClass(cl, sym, "net/minecraft/server/packs/repository/PackSource");
            Class<?> locC = resolveClass(cl, sym, "net/minecraft/server/packs/PackLocationInfo");
            Class<?> supIf = resolveClass(cl, sym, "net/minecraft/server/packs/repository/Pack$ResourcesSupplier");
            Class<?> posC = resolveClass(cl, sym, "net/minecraft/server/packs/repository/Pack$Position");
            Class<?> selC = resolveClass(cl, sym, "net/minecraft/server/packs/PackSelectionConfig");
            Class<?> ptC = resolveClass(cl, sym, "net/minecraft/server/packs/PackType");
            Class<?> pkC = resolveClass(cl, sym, "net/minecraft/server/packs/repository/Pack");
            if (compC == null || psC == null || locC == null || supIf == null || posC == null
                || selC == null || ptC == null || pkC == null) {
                return null;
            }
            MethodHandle mLit = bindMethod(cl, sym, "net/minecraft/network/chat/Component", "literal",
                "(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;", true);
            if (mLit == null) {
                return null;
            }
            Object title = mLit.invoke(VirtualPackV2.DEFAULT_DESCRIPTION);
            Object builtIn = readStaticField(cl, sym, "net/minecraft/server/packs/repository/PackSource", "BUILT_IN");
            Object loc = locC.getConstructor(String.class, compC, psC, Optional.class)
                .newInstance(VIRTUAL_PACK_ID, title, builtIn, ProxyEntityFactory.createKnownPack(sym, cl));
            final Object resources = buildVirtualPackResources(cl, sym, vpack, loc, title, packType, ptC, locC);
            if (resources == null) {
                return null;
            }
            Object supplier = Proxy.newProxyInstance(cl, new Class<?>[] { supIf }, new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if (method.getDeclaringClass() == Object.class) {
                        return invokeObjectMethod(proxy, method, args, "MarrowResourcesSupplier");
                    }
                    return (args != null && args.length >= 1) ? resources : null;
                }
            });
            Object top = readStaticField(cl, sym, "net/minecraft/server/packs/repository/Pack$Position", "TOP");
            Object sel = selC.getConstructor(boolean.class, posC, boolean.class)
                .newInstance(Boolean.TRUE, top, Boolean.TRUE);
            MethodHandle mCreate = bindMethod(cl, sym, "net/minecraft/server/packs/repository/Pack",
                "readMetaAndCreate",
                "(Lnet/minecraft/server/packs/PackLocationInfo;Lnet/minecraft/server/packs/repository/Pack$ResourcesSupplier;"
                    + "Lnet/minecraft/server/packs/PackType;Lnet/minecraft/server/packs/PackSelectionConfig;)"
                    + "Lnet/minecraft/server/packs/repository/Pack;",
                true);
            if (mCreate == null) {
                return null;
            }
            return mCreate.invoke(loc, supplier, packType, sel);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.error("MC21_VPACK_BUILD_FAIL", "Failed building virtual Pack: " + t);
            return null;
        }
    }

    private Object buildVirtualPackResources(
        final ClassLoader cl,
        final SymbolTable sym,
        final VirtualPackV2 vpack,
        final Object loc,
        final Object title,
        final Object defaultPackType,
        final Class<?> ptC,
        final Class<?> locC
    ) {
        final Class<?> prIf = resolveClass(cl, sym, "net/minecraft/server/packs/PackResources");
        final Class<?> ioIf = resolveClass(cl, sym, "net/minecraft/server/packs/resources/IoSupplier");
        if (prIf == null || ioIf == null) {
            return null;
        }
        final MethodHandle mNs = bindMethod(cl, sym, MOJANG_RESOURCE_LOCATION, "getNamespace", "()Ljava/lang/String;", false);
        final MethodHandle mPath = bindMethod(cl, sym, MOJANG_RESOURCE_LOCATION, "getPath", "()Ljava/lang/String;", false);
        final MethodHandle mIdNsPath = bindMethod(cl, sym, MOJANG_RESOURCE_LOCATION, "fromNamespaceAndPath",
            "(Ljava/lang/String;Ljava/lang/String;)L" + MOJANG_RESOURCE_LOCATION + ";", true);
        final MethodHandle mDir = bindMethod(cl, sym, "net/minecraft/server/packs/PackType",
            "getDirectory", "()Ljava/lang/String;", false);
        final Object serverPt = readStaticField(cl, sym, "net/minecraft/server/packs/PackType", "SERVER_DATA");
        final Optional<Object> knownPackOpt = ProxyEntityFactory.createKnownPack(sym, cl);

        return Proxy.newProxyInstance(cl, new Class<?>[] { prIf }, new InvocationHandler() {
            private boolean isServerData(Object pt) throws Throwable {
                if (pt == null) {
                    return false;
                }
                if (serverPt != null && pt == serverPt) {
                    return true;
                }
                return mDir != null && "data".equals(mDir.invoke(pt));
            }

            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                if (method.getDeclaringClass() == Object.class) {
                    return invokeObjectMethod(proxy, method, args, "MarrowVirtualPack");
                }
                if ("close".equals(method.getName())) {
                    return null;
                }
                Class<?>[] pts = method.getParameterTypes();
                int pc = pts.length;
                if (pc == 0) {
                    Class<?> rt = method.getReturnType();
                    if (rt == locC) {
                        return loc;
                    }
                    if (rt == String.class) {
                        return VIRTUAL_PACK_ID;
                    }
                    if (rt == Optional.class) {
                        return knownPackOpt;
                    }
                    return null;
                }
                if (pc == 1 && pts[0] == String[].class) {
                    return wrapIoSupplier(cl, ioIf, vpack.getRootResource((String[]) args[0]));
                }
                if (pc == 1 && pts[0] == ptC) {
                    return args[0] == null ? Collections.emptySet() : vpack.getNamespaces(isServerData(args[0]));
                }
                if (pc == 1) {
                    return readPackMetadata(cl, sym, args[0], title, defaultPackType);
                }
                if (pc == 2 && mNs != null && mPath != null) {
                    if (args[0] == null || args[1] == null) {
                        return null;
                    }
                    boolean data = isServerData(args[0]);
                    String ns = (String) mNs.invoke(args[1]);
                    String path = (String) mPath.invoke(args[1]);
                    return wrapIoSupplier(cl, ioIf, vpack.getResource(data, ns, path));
                }
                if (pc == 4 && args[0] != null && args[1] instanceof String
                    && args[3] instanceof BiConsumer<?, ?> && mIdNsPath != null) {
                    final boolean data = isServerData(args[0]);
                    final String ns = (String) args[1];
                    final String prefix = args[2] instanceof String ? (String) args[2] : "";
                    final BiConsumer<?, ?> out = (BiConsumer<?, ?>) args[3];
                    vpack.listResources(data, ns, prefix, new BiConsumer<String, byte[]>() {
                        @Override
                        public void accept(String rel, byte[] bytes) {
                            if (bytes == null) {
                                return;
                            }
                            try {
                                Object rid = mIdNsPath.invoke(ns, rel);
                                if (rid != null) {
                                    acceptBiConsumer(out, rid, wrapIoSupplier(cl, ioIf, bytes));
                                }
                            } catch (Throwable t) {
                                if (t instanceof VirtualMachineError) {
                                    throw (VirtualMachineError) t;
                                }
                                logOnceInfo("MC21_VPACK_LIST_ERR", "listResources emit failed: " + t.getMessage());
                            }
                        }
                    });
                    return null;
                }
                return null;
            }
        });
    }

    private static Object wrapIoSupplier(ClassLoader cl, Class<?> ioIf, final byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        return Proxy.newProxyInstance(cl, new Class<?>[] { ioIf }, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                if (method.getDeclaringClass() == Object.class) {
                    return invokeObjectMethod(proxy, method, args, "MarrowIoSupplier");
                }
                return new ByteArrayInputStream(bytes);
            }
        });
    }

    private Object readPackMetadata(ClassLoader cl, SymbolTable sym, Object sec, Object title, Object packType) {
        if (sec == null) {
            return null;
        }
        try {
            String pms = "net/minecraft/server/packs/metadata/pack/PackMetadataSection";
            Object type = readStaticField(cl, sym, pms, "TYPE");
            if (sec != type) {
                return null;
            }
            Class<?> pmsC = resolveClass(cl, sym, pms);
            Class<?> compC = resolveClass(cl, sym, "net/minecraft/network/chat/Component");
            if (pmsC == null || compC == null) {
                return null;
            }
            int fmt = VirtualPackV2.PACK_FORMAT_1_21_1;
            MethodHandle mVer = bindMethod(cl, sym, "net/minecraft/SharedConstants",
                "getCurrentVersion", "()Lnet/minecraft/WorldVersion;", true);
            MethodHandle mPf = bindMethod(cl, sym, "net/minecraft/WorldVersion",
                "getPackVersion", "(Lnet/minecraft/server/packs/PackType;)I", false);
            if (mVer != null && mPf != null && packType != null) {
                Object wv = mVer.invoke();
                if (wv != null) {
                    fmt = (int) mPf.invoke(wv, packType);
                }
            }
            return pmsC.getConstructor(compC, int.class, Optional.class)
                .newInstance(title, Integer.valueOf(fmt), Optional.empty());
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_VPACK_META_ERR", "readPackMetadata failed: " + t.getMessage());
            return null;
        }
    }

    private static Object invokeObjectMethod(Object proxy, Method method, Object[] args, String label) {
        String name = method.getName();
        if ("toString".equals(name)) {
            return label;
        }
        if ("hashCode".equals(name)) {
            return Integer.valueOf(System.identityHashCode(proxy));
        }
        if ("equals".equals(name)) {
            return Boolean.valueOf(args != null && args.length == 1 && proxy == args[0]);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T> void acceptConsumer(Consumer<?> c, Object value) {
        ((Consumer<T>) c).accept((T) value);
    }

    @SuppressWarnings("unchecked")
    private static <K, V> void acceptBiConsumer(BiConsumer<?, ?> c, Object k, Object v) {
        ((BiConsumer<K, V>) c).accept((K) k, (V) v);
    }

    // -------------------------------------------------------------------------
    // PlayerInvSync off-heap mirror & DataComponentPatch bridge
    // -------------------------------------------------------------------------

    private OffHeapRegion ensurePlayerInvRegion() {
        OffHeapRegion region = this.localPlayerInvRegion;
        if (region == null) {
            synchronized (playerInvRegionLock) {
                region = this.localPlayerInvRegion;
                if (region == null && !runtime.isShutdown()) {
                    region = runtime.backend().allocAligned(
                        PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES, HostAbi.ALIGNMENT);
                    this.localPlayerInvRegion = region;
                    runtime.hostFrame().putLong(HostAbi.HF_PLAYER_INV_ADDR, region.address());
                }
            }
        } else if (runtime.hostFrame().getLong(HostAbi.HF_PLAYER_INV_ADDR) != region.address()) {
            runtime.hostFrame().putLong(HostAbi.HF_PLAYER_INV_ADDR, region.address());
        }
        return region;
    }

    private long selectPrimaryPlayerId(PlayerInvSync invSync, long hintId) {
        long localId = runtime.hostFrame().getLong(HostAbi.HF_LOCAL_PLAYER_ENTITY);
        if (localId != 0L && invSync.hasPlayer(localId)) {
            return localId;
        }
        if (hintId != 0L && invSync.hasPlayer(hintId)) {
            return hintId;
        }
        long[] ids = new long[PlayerInvSync.MAX_PLAYERS];
        int n = invSync.listPlayerIds(ids);
        return n > 0 ? ids[0] : 0L;
    }

    private void publishPrimaryPlayerInv(PlayerInvSync invSync, long hintId, boolean bumpIfChanged) {
        OffHeapRegion region = ensurePlayerInvRegion();
        if (region == null || !bumpIfChanged) {
            return;
        }
        long primaryId = selectPrimaryPlayerId(invSync, hintId);
        synchronized (playerInvRegionLock) {
            if (primaryId != 0L) {
                int written = invSync.encodeInventorySnapshot(primaryId, invSnapScratch, 0);
                if (written != PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES) {
                    Arrays.fill(invSnapScratch, (byte) 0);
                }
            } else {
                Arrays.fill(invSnapScratch, (byte) 0);
            }
            region.putBytes(0L, invSnapScratch, 0, PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES);
            runtime.backend().releaseFence();
            runtime.hostFrame().putInt(HostAbi.HF_PLAYER_INV_GEN, globalInvGen.incrementAndGet());
        }
    }

    private void syncComponentPatchCacheEpoch() {
        ComponentInternBridge bridge = runtime.componentBridge();
        if (this.lastComponentBridgeEpoch == bridge.clearEpoch()) {
            return;
        }
        synchronized (patchCacheEpochLock) {
            syncComponentPatchCacheEpochLocked(bridge);
        }
    }

    private long syncComponentPatchCacheEpochLocked(ComponentInternBridge bridge) {
        long epoch = bridge.clearEpoch();
        if (this.lastComponentBridgeEpoch != epoch) {
            hostPatchByMetaId.clear();
            metaIdByHostPatch.clear();
            HostWorldActions.ReflectiveItemStackResolver waResolver = this.worldActionsResolver;
            if (waResolver != null) {
                waResolver.clearHostPatches();
            }
            this.lastComponentBridgeEpoch = epoch;
        }
        return epoch;
    }

    private void cacheHostPatch(int metaId, Object patch, long expectedEpoch) {
        if (patch == null
            || metaId == ComponentInternBridge.META_ID_EMPTY
            || metaId == ComponentInternBridge.META_ID_INVALID) {
            return;
        }
        ComponentInternBridge bridge = runtime.componentBridge();
        synchronized (patchCacheEpochLock) {
            long epoch = syncComponentPatchCacheEpochLocked(bridge);
            if (epoch != expectedEpoch) {
                return;
            }
            Integer key = Integer.valueOf(metaId);
            Object prev = hostPatchByMetaId.put(key, patch);
            if (prev != null && prev != patch) {
                metaIdByHostPatch.remove(prev, key);
            }
            metaIdByHostPatch.put(patch, key);
            HostWorldActions.ReflectiveItemStackResolver waResolver = this.worldActionsResolver;
            if (waResolver != null) {
                waResolver.registerHostPatch(metaId, patch, expectedEpoch);
            }
        }
    }

    private void clearComponentCaches() {
        VanillaPortBusBridge pb = this.portBusBridge;
        if (pb != null) {
            pb.clearTracked();
        }
        clearVanillaPortWatches();
        clearPendingPlacementFaces();
        synchronized (patchCacheEpochLock) {
            hostPatchByMetaId.clear();
            metaIdByHostPatch.clear();
            HostWorldActions.ReflectiveItemStackResolver waResolver = this.worldActionsResolver;
            if (waResolver != null) {
                waResolver.clearHostPatches();
            }
            this.lastComponentBridgeEpoch = runtime.componentBridge().clearEpoch();
        }
    }

    private static byte[] invalidComponentBytes() {
        return new byte[] { 0 };
    }

    private byte[] encodeComponentPatchReadOnly(Object patch) {
        if (patch == null) {
            return null;
        }
        ComponentInternBridge bridge = runtime.componentBridge();
        long epoch;
        Integer cached;
        synchronized (patchCacheEpochLock) {
            epoch = syncComponentPatchCacheEpochLocked(bridge);
            cached = metaIdByHostPatch.get(patch);
        }
        if (cached != null) {
            int cachedId = cached.intValue();
            if (cachedId != ComponentInternBridge.META_ID_EMPTY
                && cachedId != ComponentInternBridge.META_ID_INVALID) {
                byte[] bytes = bridge.lookupBytes(cachedId);
                if (bytes != null && bridge.clearEpoch() == epoch) {
                    return bytes;
                }
                synchronized (patchCacheEpochLock) {
                    if (syncComponentPatchCacheEpochLocked(bridge) == epoch) {
                        metaIdByHostPatch.remove(patch, cached);
                        hostPatchByMetaId.remove(cached, patch);
                    }
                }
            }
        }
        ComponentMetaCodec codec = componentMetaCodec;
        if (codec != null) {
            try {
                ComponentInternBridge scratch = new ComponentInternBridge(bridge.maxEntries(), bridge.maxBytes());
                int mid = codec.internPatch(patch, scratch);
                if (mid == ComponentInternBridge.META_ID_INVALID) {
                    return null;
                }
                if (mid != ComponentInternBridge.META_ID_EMPTY) {
                    byte[] bytes = scratch.lookupBytes(mid);
                    if (bytes == null) {
                        bytes = bridge.lookupBytes(mid);
                    }
                    return (bytes != null && bytes.length > ComponentInternBridge.PATCH_HEADER_BYTES) ? bytes : null;
                }
            } catch (RuntimeException e) {
                logOnceInfo("MC21_PATCH_CODEC_FALLBACK",
                    "ComponentMetaCodec failed; caching opaque entry: " + e.getMessage());
            }
        } else if (runtime.hasModernComponentPatchBridge()) {
            try {
                byte[] canonical = runtime.encodeHostComponentPatch(patch);
                if (canonical != null && canonical.length > ComponentInternBridge.PATCH_HEADER_BYTES) {
                    return canonical;
                }
            } catch (RuntimeException e) {
                logOnceInfo("MC21_PATCH_ENCODE_FALLBACK",
                    "ModernComponentSerializer could not encode patch directly; caching opaque entry: " + e.getMessage());
            }
        }
        byte[] payload = patch.toString().getBytes(StandardCharsets.UTF_8);
        return ComponentInternBridge.encodePatchChecked(Collections.singletonList(
            ComponentInternBridge.ComponentEntry.present(OPAQUE_PATCH_KEY, payload)));
    }

    private int internComponentPatch(Object patch) {
        if (patch == null) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        ComponentInternBridge bridge = runtime.componentBridge();
        long epoch;
        Integer cached;
        synchronized (patchCacheEpochLock) {
            epoch = syncComponentPatchCacheEpochLocked(bridge);
            cached = metaIdByHostPatch.get(patch);
        }
        if (cached != null) {
            int cachedId = cached.intValue();
            if (cachedId != ComponentInternBridge.META_ID_EMPTY
                && cachedId != ComponentInternBridge.META_ID_INVALID
                && bridge.containsMetaId(cachedId)
                && bridge.clearEpoch() == epoch) {
                return cachedId;
            }
            synchronized (patchCacheEpochLock) {
                if (syncComponentPatchCacheEpochLocked(bridge) == epoch) {
                    metaIdByHostPatch.remove(patch, cached);
                    hostPatchByMetaId.remove(cached, patch);
                }
            }
        }
        ComponentMetaCodec codec = componentMetaCodec;
        int metaId = ComponentInternBridge.META_ID_EMPTY;
        long[] epochOut = new long[1];
        boolean hasEpoch = false;
        if (codec != null) {
            try {
                long beforeEpoch = bridge.clearEpoch();
                metaId = codec.internPatch(patch, bridge);
                long afterEpoch = bridge.clearEpoch();
                if (beforeEpoch == afterEpoch) {
                    epochOut[0] = afterEpoch;
                    hasEpoch = true;
                }
            } catch (RuntimeException e) {
                logOnceInfo("MC21_PATCH_CODEC_FALLBACK",
                    "ComponentMetaCodec failed; caching opaque entry: " + e.getMessage());
            }
        } else if (runtime.hasModernComponentPatchBridge()) {
            try {
                byte[] canonical = runtime.encodeHostComponentPatch(patch);
                if (canonical != null && canonical.length > ComponentInternBridge.PATCH_HEADER_BYTES) {
                    metaId = bridge.internCanonicalAtEpoch(canonical, 0, canonical.length, epochOut);
                    hasEpoch = true;
                }
            } catch (RuntimeException e) {
                logOnceInfo("MC21_PATCH_ENCODE_FALLBACK",
                    "ModernComponentSerializer could not encode patch directly; caching opaque entry: " + e.getMessage());
            }
        }
        if (metaId == ComponentInternBridge.META_ID_EMPTY) {
            byte[] payload = patch.toString().getBytes(StandardCharsets.UTF_8);
            metaId = bridge.internPatchAtEpoch(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present(OPAQUE_PATCH_KEY, payload)), epochOut);
            hasEpoch = true;
        }
        if (hasEpoch) {
            cacheHostPatch(metaId, patch, epochOut[0]);
        }
        return metaId;
    }

    private void bindModernPatchBridgeOnce(final Handles hnd) {
        if (hnd == null || hnd.loader == null || boundPatchBridgeLoader == hnd.loader) {
            return;
        }
        boundPatchBridgeLoader = hnd.loader;
        if (hnd.gRegDataComponentType == null || hnd.clsDataComponentPatch == null
            || hnd.mStackPatch == null || hnd.mPatchEmpty == null) {
            return;
        }
        Object dctReg;
        try {
            dctReg = hnd.gRegDataComponentType.invoke();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return;
        }
        if (dctReg == null) {
            return;
        }
        final McComponentSerializers.HostStackFactory stackFactory = new McComponentSerializers.HostStackFactory() {
            @Override
            public Object createStack(long itemHash, int count, Object hostPatch) {
                try {
                    Object item = itemsByHash.get(Long.valueOf(itemHash));
                    if (item == null) {
                        ensureItemIndex(hnd);
                        item = itemsByHash.get(Long.valueOf(itemHash));
                    }
                    if (item == null) {
                        return null;
                    }
                    Object st = instantiateBareStack(hnd, item, count);
                    if (st == null) {
                        return null;
                    }
                    if (hostPatch != null && !applyPatchToStack(hnd, st, hostPatch)) {
                        return null;
                    }
                    return st;
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    diag.error("MC21_PATCH_STACK_CREATE", "HostStackFactory.createStack failed: " + t);
                    return null;
                }
            }
        };
        try {
            McComponentSerializers.ComponentTypeResolver resolver =
                McComponentSerializers.SymbolTableComponentTypeResolver.bind121(
                    hnd.symbols, hnd.loader, MethodHandles.publicLookup(), dctReg, diag);
            McComponentSerializers.HostPatchBridge bridge;
            try {
                bridge = McComponentSerializers.SymbolTablePatchBridge.bind(
                    hnd.symbols, hnd.loader, MethodHandles.publicLookup(), resolver, stackFactory, diag);
            } catch (RuntimeException missingSym) {
                bridge = buildStructuralPatchBridge(hnd, resolver, stackFactory);
            }
            if (bridge != null) {
                runtime.bindModernComponentPatchBridge(McComponentSerializers.NbtOpsCodec.DEFAULT, bridge);
                diag.info("MC21_PATCH_BRIDGE_BOUND", "Bound ModernComponentSerializer HostPatchBridge for 1.21.1");
            }
        } catch (RuntimeException e) {
            logOnceInfo("MC21_PATCH_BRIDGE_MISS",
                "Optional DataComponentPatch bridge unavailable on loader: " + e.getMessage());
        }
    }

    private McComponentSerializers.HostPatchBridge buildStructuralPatchBridge(
        final Handles hnd,
        final McComponentSerializers.ComponentTypeResolver resolver,
        final McComponentSerializers.HostStackFactory stackFactory
    ) {
        Class<?> dcpCls = hnd.clsDataComponentPatch;
        Object emptyPatch = null;
        if (hnd.gPatchEmpty != null) {
            try {
                emptyPatch = hnd.gPatchEmpty.invoke();
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return null;
            }
        }
        if (emptyPatch == null) {
            return null;
        }
        Method mEntrySet = null;
        Method mBuilder = null;
        Method[] dcpMethods = dcpCls.getDeclaredMethods();
        for (int i = 0; i < dcpMethods.length; i++) {
            Method m = dcpMethods[i];
            if (!Modifier.isPublic(m.getModifiers()) || m.getParameterCount() != 0) {
                continue;
            }
            if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == Set.class) {
                mEntrySet = m;
            } else if (Modifier.isStatic(m.getModifiers()) && !m.getReturnType().isPrimitive()
                && m.getReturnType() != dcpCls) {
                Class<?> ret = m.getReturnType();
                Method[] bm = ret.getDeclaredMethods();
                for (int j = 0; j < bm.length; j++) {
                    if (Modifier.isPublic(bm[j].getModifiers()) && !Modifier.isStatic(bm[j].getModifiers())
                        && bm[j].getParameterCount() == 0 && bm[j].getReturnType() == dcpCls) {
                        mBuilder = m;
                        break;
                    }
                }
            }
        }
        if (mEntrySet == null || mBuilder == null) {
            return null;
        }
        Class<?> bldCls = mBuilder.getReturnType();
        Method mSet = null;
        Method mRemove = null;
        Method mBuild = null;
        Method[] bm = bldCls.getDeclaredMethods();
        for (int i = 0; i < bm.length; i++) {
            Method m = bm[i];
            if (!Modifier.isPublic(m.getModifiers()) || Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            int pc = m.getParameterCount();
            if (pc == 0 && m.getReturnType() == dcpCls) {
                mBuild = m;
            } else if (pc == 2 && m.getReturnType() == bldCls && m.getParameterTypes()[1] == Object.class) {
                mSet = m;
            }
        }
        if (mBuild == null || mSet == null) {
            return null;
        }
        Class<?> dctCls = mSet.getParameterTypes()[0];
        for (int i = 0; i < bm.length; i++) {
            Method m = bm[i];
            if (Modifier.isPublic(m.getModifiers()) && !Modifier.isStatic(m.getModifiers())
                && m.getParameterCount() == 1 && m.getReturnType() == bldCls
                && m.getParameterTypes()[0] == dctCls) {
                mRemove = m;
                break;
            }
        }
        if (mRemove == null) {
            return null;
        }
        try {
            mEntrySet.setAccessible(true);
            mBuilder.setAccessible(true);
            mSet.setAccessible(true);
            mRemove.setAccessible(true);
            mBuild.setAccessible(true);
            final MethodHandle mhEntrySet = lookup.unreflect(mEntrySet);
            final MethodHandle mhBuilder = lookup.unreflect(mBuilder);
            final MethodHandle mhSet = lookup.unreflect(mSet);
            final MethodHandle mhRemove = lookup.unreflect(mRemove);
            final MethodHandle mhBuild = lookup.unreflect(mBuild);
            final Object emptyRef = emptyPatch;
            return new McComponentSerializers.HostPatchBridge() {
                @Override
                public Object getComponentsPatch(Object hostStack) {
                    try {
                        return hnd.mStackPatch.invoke(hostStack);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        throw new IllegalStateException("getComponentsPatch failed", t);
                    }
                }

                @Override
                public boolean isPatchEmpty(Object hostPatch) {
                    if (hostPatch == null || hostPatch == emptyRef) {
                        return true;
                    }
                    try {
                        return (boolean) hnd.mPatchEmpty.invoke(hostPatch);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        throw new IllegalStateException("isPatchEmpty failed", t);
                    }
                }

                @Override
                public Map<String, Optional<Object>> readPatchEntries(Object hostPatch) {
                    Map<String, Optional<Object>> out = new LinkedHashMap<String, Optional<Object>>();
                    if (hostPatch == null || hostPatch == emptyRef) {
                        return out;
                    }
                    try {
                        Object raw = mhEntrySet.invoke(hostPatch);
                        if (!(raw instanceof Set<?>)) {
                            return out;
                        }
                        for (Object o : (Set<?>) raw) {
                            Map.Entry<?, ?> e = (Map.Entry<?, ?>) o;
                            String key = resolver.keyForType(e.getKey());
                            if (key == null || key.isEmpty()) {
                                continue;
                            }
                            Object v = e.getValue();
                            if (v instanceof Optional<?>) {
                                Optional<?> opt = (Optional<?>) v;
                                out.put(key, opt.isPresent() ? Optional.<Object>of(opt.get()) : Optional.<Object>empty());
                            }
                        }
                        return out;
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        throw new IllegalStateException("readPatchEntries failed", t);
                    }
                }

                @Override
                public Object buildPatch(Map<String, Optional<Object>> entries) {
                    if (entries == null || entries.isEmpty()) {
                        return emptyRef;
                    }
                    try {
                        Object b = mhBuilder.invoke();
                        for (Map.Entry<String, Optional<Object>> e : entries.entrySet()) {
                            Object type = resolver.typeForKey(e.getKey());
                            if (type == null) {
                                throw new IllegalArgumentException("Unknown DataComponentType key: " + e.getKey());
                            }
                            Optional<Object> opt = e.getValue();
                            if (opt == null || !opt.isPresent()) {
                                b = mhRemove.invoke(b, type);
                            } else {
                                b = mhSet.invoke(b, type, opt.get());
                            }
                        }
                        return mhBuild.invoke(b);
                    } catch (RuntimeException re) {
                        throw re;
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        throw new IllegalStateException("buildPatch failed", t);
                    }
                }

                @Override
                public Object createStack(long itemHash, int count, Object hostPatch) {
                    return stackFactory.createStack(itemHash, count, hostPatch);
                }
            };
        } catch (ReflectiveOperationException | SecurityException e) {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // ProxyBlock callbacks, CMD_STORAGE_TRANSFER, CMD_PORT_MIRROR_SYNC
    // -------------------------------------------------------------------------

    private int resolveBlockDefId(Handles hnd, Object blockStateOrBlock) {
        if (blockStateOrBlock == null) {
            return 0;
        }
        Integer direct = defIdByBlock.get(blockStateOrBlock);
        if (direct != null) {
            int raw = direct.intValue();
            return (raw >= 0 && raw < WorldEventGate.DEF_ID_MASK) ? (raw + 1) : 0;
        }
        int directField = HostCoreRuntime.readProxyDefIdField(blockStateOrBlock);
        if (directField >= 0) {
            defIdByBlock.put(blockStateOrBlock, Integer.valueOf(directField));
            return directField < WorldEventGate.DEF_ID_MASK ? (directField + 1) : 0;
        }
        if (hnd != null && hnd.mStateGetBlock != null) {
            try {
                Object blk = hnd.mStateGetBlock.invoke(blockStateOrBlock);
                if (blk != null) {
                    Integer mapped = defIdByBlock.get(blk);
                    if (mapped != null) {
                        int raw = mapped.intValue();
                        return (raw >= 0 && raw < WorldEventGate.DEF_ID_MASK) ? (raw + 1) : 0;
                    }
                    int blkField = HostCoreRuntime.readProxyDefIdField(blk);
                    if (blkField >= 0) {
                        defIdByBlock.put(blk, Integer.valueOf(blkField));
                        return blkField < WorldEventGate.DEF_ID_MASK ? (blkField + 1) : 0;
                    }
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logOnceInfo("MC21_DEFID_RESOLVE_ERR", "DefIdResolver failed: " + t.getMessage());
            }
        }
        return 0;
    }

    private void installProxyBlockCallbacks() {
        runtime.setBlockDefIdResolver(new WorldEventGate.DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return resolveBlockDefId(handles, blockStateOrBlock);
            }
        });
        runtime.setHeldStackMetaResolver(heldStackMetaResolver21);
        proxyCallbacksInstalled = true;
        ProxyItemFactory.setUseOnTargetListener(useOnTargetListener21);
        useOnTargetListenerInstalled = true;
        ProxyBlockFactory.setPlacementHandler(placementHandler21);
        placementHandlerInstalled = true;
        ProxyBlockFactory.setPosResolver(new ProxyBlockFactory.PosResolver() {
            @Override
            public int[] resolve(Object level, Object posOrTile, int versionTag) {
                if (versionTag != HostAbi.MC_1_21_1 || posOrTile == null) {
                    return null;
                }
                Handles hnd = ensureHandles(level != null ? level : posOrTile);
                if (hnd == null) {
                    return null;
                }
                int dim = level != null ? readDimensionId(hnd, level) : 0;
                long pos64 = readBlockPos64(hnd, posOrTile);
                return new int[] {
                    dim, WorldEventGate.unpackX(pos64), WorldEventGate.unpackY(pos64), WorldEventGate.unpackZ(pos64)
                };
            }
        });
        ProxyBlockFactory.setStackCodec(new ProxyBlockFactory.StackCodec() {
            @Override
            public Object emptyStack(int versionTag) {
                Handles hnd = handles;
                if (versionTag != HostAbi.MC_1_21_1 || hnd == null || hnd.gStackEmpty == null) {
                    return null;
                }
                try {
                    return hnd.gStackEmpty.invoke();
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    return null;
                }
            }

            @Override
            public Object toStack(PortMirrorContainer.Slot slot, int versionTag) {
                if (versionTag != HostAbi.MC_1_21_1 || slot == null || slot.isEmpty()) {
                    return emptyStack(versionTag);
                }
                Handles hnd = handles;
                if (hnd == null) {
                    return null;
                }
                try {
                    return buildItemStack(hnd, slot.resourceHash, (int) Math.min(Integer.MAX_VALUE, slot.amount), slot.metaId);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logOnceInfo("MC21_STACK_CODEC_TO_ERR", "StackCodec.toStack failed: " + t.getMessage());
                    return null;
                }
            }

            @Override
            public long[] fromStack(Object stack, int versionTag) {
                if (versionTag != HostAbi.MC_1_21_1 || stack == null) {
                    return null;
                }
                Handles hnd = ensureHandles(stack);
                if (hnd == null || hnd.mStackGetItem == null || hnd.mStackGetCount == null) {
                    return null;
                }
                try {
                    if (hnd.mStackEmpty != null && (boolean) hnd.mStackEmpty.invoke(stack)) {
                        return null;
                    }
                    Object item = hnd.mStackGetItem.invoke(stack);
                    int cnt = (int) hnd.mStackGetCount.invoke(stack);
                    if (item == null || cnt <= 0) {
                        return null;
                    }
                    long hash = resolveItemHash(hnd, item);
                    if (hash == 0L) {
                        return null;
                    }
                    int metaId = ComponentInternBridge.META_ID_EMPTY;
                    if (hnd.mStackPatch != null) {
                        Object patch = hnd.mStackPatch.invoke(stack);
                        if (patch != null && (hnd.mPatchEmpty == null || !(boolean) hnd.mPatchEmpty.invoke(patch))) {
                            metaId = internComponentPatch(patch);
                        }
                    }
                    return new long[] { hash, Integer.toUnsignedLong(metaId), cnt };
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logOnceInfo("MC21_STACK_CODEC_FROM_ERR", "StackCodec.fromStack failed: " + t.getMessage());
                    return null;
                }
            }
        });
        runtime.portStore().setChangeListener(new PortMirrorContainer.ChangeListener() {
            @Override
            public void onSlotChanged(PortMirrorContainer container, int localIdx, PortMirrorContainer.Slot slot) {
                notifyPortBlockUpdated(container);
            }

            @Override
            public void onPortReplaced(PortMirrorContainer container) {
                notifyPortBlockUpdated(container);
            }
        });
    }

    private void notifyPortBlockUpdated(PortMirrorContainer container) {
        if (container == null) {
            return;
        }
        Handles hnd = handles;
        Object srv = hnd != null ? activeServer(hnd) : null;
        if (hnd == null || srv == null || hnd.cBlockPos == null) {
            return;
        }
        Object level = resolveLevel(hnd, srv, container.getDim());
        if (level == null || hnd.mLevelUpdateNeighbourSignal == null
            || hnd.mLevelGetBlockState == null || hnd.mStateGetBlock == null) {
            return;
        }
        try {
            Object pos = hnd.cBlockPos.invoke(container.getX(), container.getY(), container.getZ());
            Object st = hnd.mLevelGetBlockState.invoke(level, pos);
            Object blk = st != null ? hnd.mStateGetBlock.invoke(st) : null;
            if (blk != null) {
                hnd.mLevelUpdateNeighbourSignal.invoke(level, pos, blk);
            }
        } catch (Throwable t) {
            handleInvokeError("notifyPortBlockUpdated", t);
        }
    }

    /** Returns the lazily bound {@link VanillaPortBusBridge}, or {@code null} when not yet initialized. */
    public VanillaPortBusBridge vanillaPortBusBridge() {
        return ensurePortBusBridge(resolveGameClassLoader());
    }

    /** Queries the face-filtered vanilla container summary at {@code (dim, x, y, z, face)}. */
    public VanillaPortBusBridge.ContainerSummary queryVanillaPort(int dim, int x, int y, int z, int face) {
        Handles hnd = ensureHandles(activeServerOrMc());
        Object srv = activeServer(hnd);
        if (hnd == null || srv == null) {
            return VanillaPortBusBridge.ContainerSummary.absent(face, false);
        }
        Object level = resolveLevel(hnd, srv, dim);
        if (level == null) {
            return VanillaPortBusBridge.ContainerSummary.absent(face, false);
        }
        VanillaPortBusBridge bridge = ensurePortBusBridge(level.getClass().getClassLoader());
        return bridge != null
            ? bridge.queryWorldSummary(level, x, y, z, face)
            : VanillaPortBusBridge.ContainerSummary.absent(face, false);
    }

    private void publishVanillaRegistryCatalogIfNeeded(ClassLoader cl) {
        publishVanillaRegistryCatalogIfNeeded(cl, false);
    }

    private void publishVanillaRegistryCatalogIfNeeded(ClassLoader cl, boolean allowAsync) {
        if (vanillaCatalogPublished) {
            return;
        }
        NativeBackend backend = runtime.backend();
        SymbolTable syms = runtime.symbolTable();
        if (backend == null || !backend.isBound() || syms == null) {
            return;
        }
        ClassLoader useCl = cl != null ? cl : resolveGameClassLoader();
        try {
            List<VanillaRegistryCatalog.CatalogEntry> entries =
                VanillaRegistryCatalog.collectFromRegistries(HostAbi.MC_1_21_1, syms, useCl, diag);
            if (entries == null || entries.isEmpty()) {
                return;
            }
            if (!allowAsync || !WorldLoadAccel.isFastWorldLoadEnabled()) {
                String hex = VanillaRegistryCatalog.encodeHex(VanillaRegistryCatalog.encode(entries));
                int rc = backend.setConfig(0L, VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX, hex);
                if (rc == 0) {
                    vanillaCatalogPublished = true;
                } else {
                    diag.warn("VCAT_PUBLISH_REJECTED",
                        "MC21 setConfig rejected " + VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX + " rc=" + rc);
                }
                return;
            }
            if (!vanillaCatalogPublishInFlight.compareAndSet(false, true)) {
                return;
            }
            final List<VanillaRegistryCatalog.CatalogEntry> snapshot = entries;
            final NativeBackend targetBackend = backend;
            Future<?> fut = WorldLoadAccel.submitAsyncPublish(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (vanillaCatalogPublished || runtime.isShutdown() || !targetBackend.isBound()) {
                            return;
                        }
                        String hex = VanillaRegistryCatalog.encodeHex(VanillaRegistryCatalog.encode(snapshot));
                        int rc = targetBackend.setConfig(0L, VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX, hex);
                        if (rc == 0) {
                            vanillaCatalogPublished = true;
                        } else {
                            diag.warn("VCAT_PUBLISH_REJECTED",
                                "MC21 setConfig rejected " + VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX + " rc=" + rc);
                        }
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        diag.warn("VCAT_PUBLISH_ERR", "MC21 async failed publishing vanilla registry catalog: " + t);
                    } finally {
                        vanillaCatalogPublishInFlight.set(false);
                    }
                }
            });
            if (fut == null) {
                vanillaCatalogPublishInFlight.set(false);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("VCAT_PUBLISH_ERR", "MC21 failed publishing vanilla registry catalog: " + t);
        }
    }

    private final VanillaPortBusBridge.ItemResolver portBusItemResolver =
        new VanillaPortBusBridge.ItemResolver() {
            @Override
            public String getItemId(Object item) {
                if (item == null) {
                    return null;
                }
                String cached = itemNameByObj.get(item);
                if (cached != null) {
                    return cached;
                }
                Handles hnd = ensureHandles(item);
                if (hnd != null && hnd.gRegItem != null && hnd.mRegGetKey != null) {
                    try {
                        Object reg = hnd.gRegItem.invoke();
                        if (reg != null) {
                            Object key = hnd.mRegGetKey.invoke(reg, item);
                            if (key != null) {
                                String name = key.toString();
                                itemNameByObj.putIfAbsent(item, name);
                                long h = Xxh64.hash(name);
                                itemHashCache.putIfAbsent(item, Long.valueOf(h));
                                itemsByHash.putIfAbsent(Long.valueOf(h), item);
                                return name;
                            }
                        }
                    } catch (Throwable t) {
                        handleInvokeError("portBus.getItemId", t);
                    }
                }
                return null;
            }

            @Override
            public Object resolveItem(String itemId) {
                String norm = VanillaPortBusBridge.normalizeItemId(itemId);
                if (norm.isEmpty()) {
                    return null;
                }
                long hash = Xxh64.hash(norm);
                Object item = itemsByHash.get(Long.valueOf(hash));
                if (item == null) {
                    Handles hnd = handles != null ? handles : ensureHandlesForLoader(resolveGameClassLoader());
                    if (hnd != null) {
                        ensureItemIndex(hnd);
                        item = itemsByHash.get(Long.valueOf(hash));
                    }
                }
                if (item != null) {
                    itemNameByObj.putIfAbsent(item, norm);
                }
                return item;
            }

            @Override
            public Object createStack(Object item, String itemId, int count, int metaId, byte[] canonicalMcp1) {
                Handles hnd = handles != null ? handles : ensureHandlesForLoader(
                    item != null ? item.getClass().getClassLoader() : resolveGameClassLoader());
                if (hnd == null) {
                    return null;
                }
                String norm = VanillaPortBusBridge.normalizeItemId(itemId);
                if (norm.isEmpty()) {
                    return null;
                }
                try {
                    return buildItemStack(hnd, Xxh64.hash(norm), count, metaId);
                } catch (Throwable t) {
                    handleInvokeError("portBus.createStack", t);
                    return null;
                }
            }
        };

    private final ComponentInternBridge.StackSerializer<Object> portBusStackSerializer =
        new ComponentInternBridge.EpochStackSerializer<Object>() {
            @Override
            public byte[] encodeComponents(Object stack) {
                if (stack == null) {
                    return null;
                }
                Handles hnd = ensureHandles(stack);
                if (hnd == null || hnd.mStackPatch == null) {
                    return invalidComponentBytes();
                }
                try {
                    Object patch = hnd.mStackPatch.invoke(stack);
                    if (patch == null) {
                        return null;
                    }
                    if (hnd.mPatchEmpty != null) {
                        if ((boolean) hnd.mPatchEmpty.invoke(patch)) {
                            return null;
                        }
                    } else if (hnd.gPatchEmpty != null && patch == hnd.gPatchEmpty.invoke()) {
                        return null;
                    }
                    byte[] canonical = encodeComponentPatchReadOnly(patch);
                    return (canonical != null && canonical.length > ComponentInternBridge.PATCH_HEADER_BYTES)
                        ? canonical
                        : invalidComponentBytes();
                } catch (Throwable t) {
                    handleInvokeError("portBus.encodeComponents", t);
                    return invalidComponentBytes();
                }
            }

            @Override
            public Object decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
                Handles hnd = handles != null ? handles : ensureHandlesForLoader(resolveGameClassLoader());
                if (hnd == null) {
                    return null;
                }
                try {
                    return buildItemStack(hnd, itemHash, count, metaId);
                } catch (Throwable t) {
                    handleInvokeError("portBus.decodeStack", t);
                    return null;
                }
            }

            @Override
            public void onInterned(ComponentInternBridge bridge, Object stack, int metaId, long clearEpoch) {
                if (bridge != runtime.componentBridge() || stack == null) {
                    return;
                }
                Handles hnd = ensureHandles(stack);
                if (hnd == null || hnd.mStackPatch == null) {
                    return;
                }
                try {
                    Object patch = hnd.mStackPatch.invoke(stack);
                    if (patch == null) {
                        return;
                    }
                    if (hnd.mPatchEmpty != null) {
                        if ((boolean) hnd.mPatchEmpty.invoke(patch)) {
                            return;
                        }
                    } else if (hnd.gPatchEmpty != null && patch == hnd.gPatchEmpty.invoke()) {
                        return;
                    }
                    cacheHostPatch(metaId, patch, clearEpoch);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    handleInvokeError("portBus.onInterned", t);
                }
            }
        };

    private VanillaPortBusBridge ensurePortBusBridge(ClassLoader cl) {
        ClassLoader useCl = cl != null ? cl : resolveGameClassLoader();
        VanillaPortBusBridge cur = portBusBridge;
        if (cur != null && portBusBridgeLoader == useCl) {
            return cur;
        }
        SymbolTable syms = runtime.symbolTable();
        if (syms == null) {
            return null;
        }
        synchronized (portBusLock) {
            if (portBusBridge != null && portBusBridgeLoader == useCl) {
                return portBusBridge;
            }
            VanillaPortBusBridge created = VanillaPortBusBridge.createReflective(
                HostAbi.MC_1_21_1, syms, useCl, portBusItemResolver,
                runtime.componentBridge(), portBusStackSerializer, diag);
            created.setDeltaListener(portBusDeltaListener21);
            portBusBridge = created;
            portBusBridgeLoader = useCl;
            return created;
        }
    }

    private boolean handleStorageTransfer(int flags, byte[] payload, int offset, int length) {
        final VanillaPortBusBridge.StorageTransferRequest req =
            VanillaPortBusBridge.StorageTransferRequest.decode(payload, offset, length, flags);
        if (req == null) {
            diag.warn("MC21_CMD_STORAGE_SHORT",
                "CMD_STORAGE_TRANSFER length=" + length + " < " + VanillaPortBusBridge.CMD_STORAGE_TRANSFER_HEADER_BYTES);
            return true;
        }
        final Handles hnd = ensureHandles(activeServerOrMc());
        final Object srv = activeServer(hnd);
        if (hnd == null || srv == null) {
            diag.warn("MC21_CMD_STORAGE_NOSRV", "CMD_STORAGE_TRANSFER dropped: no active server");
            return true;
        }
        runOnServer(hnd, srv, new Runnable() {
            @Override
            public void run() {
                Object level = resolveLevel(hnd, srv, req.dim);
                if (level == null) {
                    diag.warn("MC21_CMD_STORAGE_NODIM", "CMD_STORAGE_TRANSFER unknown dim=" + req.dim);
                    lastStorageTransferMoved = 0L;
                    return;
                }
                VanillaPortBusBridge bridge = ensurePortBusBridge(level.getClass().getClassLoader());
                VanillaPortBusBridge.TransferResult res =
                    bridge != null ? bridge.executeStorageTransfer(level, req) : null;
                lastStorageTransferMoved = res != null ? res.signedDelta(req.delta >= 0L) : 0L;
                if (!req.simulate && bridge != null) {
                    reconcileVanillaPortAfterTransfer(bridge, level, req, res);
                }
            }
        });
        return true;
    }

    private Object resolveContainerAt(Handles hnd, Object level, int x, int y, int z) throws Throwable {
        if (hnd == null || level == null || hnd.cBlockPos == null) {
            return null;
        }
        Object pos = hnd.cBlockPos.invoke(x, y, z);
        if (pos == null) {
            return null;
        }
        if (hnd.mHopperGetContainerAt != null) {
            Object cont = hnd.mHopperGetContainerAt.invoke(level, pos);
            if (cont != null) {
                return cont;
            }
        }
        if (hnd.mLevelGetBlockEntity != null && hnd.clsContainer != null) {
            Object be = hnd.mLevelGetBlockEntity.invoke(level, pos);
            if (be != null && hnd.clsContainer.isInstance(be)) {
                return be;
            }
        }
        return null;
    }

    private boolean handlePortMirrorSync(int flags, byte[] payload, int offset, int length) {
        if (payload == null || length < HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES) {
            diag.warn("MC21_CMD_PORT_SHORT", "CMD_PORT_MIRROR_SYNC length=" + length);
            return true;
        }
        int dim = Xxh64.le32(payload, offset);
        int face = payload[offset + 4] & 0xFF;
        int slotCount = (payload[offset + 6] & 0xFF) | ((payload[offset + 7] & 0xFF) << 8);
        long pos64 = Xxh64.le64(payload, offset + 8);
        int x = WorldEventGate.unpackX(pos64);
        int y = WorldEventGate.unpackY(pos64);
        int z = WorldEventGate.unpackZ(pos64);
        int rem = length - HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES;
        if (!PortMirrorContainer.isValidSide(face) || slotCount > PortMirrorContainer.MAX_SLOTS_PER_PORT
            || (long) rem != (long) slotCount * PortMirrorContainer.PORT_SLOT_LE_BYTES) {
            diag.warn("MC21_CMD_PORT_BAD", "Invalid CMD_PORT_MIRROR_SYNC face=" + face + " slots=" + slotCount);
            return true;
        }
        if (slotCount == 0 && (flags & HostCoreRuntime.PORT_SYNC_FLAG_REMOVE) != 0) {
            runtime.portStore().removePort(dim, x, y, z, face);
            return true;
        }
        registerModAnchorAndProbeNeighbors(dim, x, y, z);
        final PortMirrorContainer updated = runtime.portStore().syncPortFromLe(
            dim, x, y, z, face, 0, payload, offset + HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES, slotCount);
        if (updated != null) {
            final Handles hnd = ensureHandles(activeServerOrMc());
            final Object srv = activeServer(hnd);
            if (hnd != null && srv != null) {
                runOnServer(hnd, srv, new Runnable() {
                    @Override
                    public void run() {
                        applyPortMirrorToContainer(hnd, srv, updated);
                        notifyPortBlockUpdated(updated);
                    }
                });
            }
        }
        return true;
    }

    private void applyPortMirrorToContainer(Handles hnd, Object srv, PortMirrorContainer port) {
        try {
            Object level = resolveLevel(hnd, srv, port.getDim());
            if (level == null || hnd.mContGetSize == null || hnd.mContSetItem == null) {
                return;
            }
            Object cont = resolveContainerAt(hnd, level, port.getX(), port.getY(), port.getZ());
            if (cont == null || ProxyBlockFactory.unwrapPortContainer(cont) != null) {
                return;
            }
            int size = (int) hnd.mContGetSize.invoke(cont);
            PortMirrorContainer.Slot[] slots = port.copySlots();
            boolean changed = false;
            Object emptyStk = hnd.gStackEmpty != null ? hnd.gStackEmpty.invoke() : null;
            for (int i = 0; i < slots.length; i++) {
                PortMirrorContainer.Slot s = slots[i];
                if (s == null || s.kind != PortMirrorContainer.PORT_KIND_ITEM) {
                    continue;
                }
                int idx = s.slotIndex;
                if (idx < 0 || idx >= size) {
                    continue;
                }
                Object stack = s.isEmpty()
                    ? emptyStk
                    : buildItemStack(hnd, s.resourceHash, (int) Math.min(Integer.MAX_VALUE, s.amount), s.metaId);
                if (stack != null) {
                    hnd.mContSetItem.invoke(cont, idx, stack);
                    changed = true;
                }
            }
            if (changed && hnd.mContSetChanged != null) {
                hnd.mContSetChanged.invoke(cont);
            }
        } catch (Throwable t) {
            handleInvokeError("applyPortMirrorToContainer", t);
        }
    }

    // -------------------------------------------------------------------------
    // ChunkIngestBridge live chunk & section streaming
    // -------------------------------------------------------------------------

    /** Pre-allocates the 32 MiB chunk ingest ring idempotently before world join. */
    OffHeapRegion prewarmChunkIngestRing() {
        return ensureChunkIngestRing();
    }

    /** Sets the per-frame dirty-section ingest accumulator (for unit tests). */
    void setSlowFrameDirtyNsForTest(long ns) {
        this.slowFrameDirtyNs = ns;
    }

    /** Sets the per-frame swap accumulator (for unit tests). */
    void setSlowFrameSwapNsForTest(long ns) {
        this.slowFrameSwapNs = ns;
    }

    /** Sets the render thread reference (for unit tests). */
    void setRenderThreadForTest(Thread t) {
        this.renderThread = t;
    }

    /** Returns the number of queued pending ingest retry sections (for unit tests). */
    int pendingIngestRetrySizeForTest() {
        synchronized (pendingIngestRetry) {
            return pendingIngestRetry.size();
        }
    }

    private OffHeapRegion ensureChunkIngestRing() {
        if (runtime.isShutdown()) {
            return null;
        }
        OffHeapRegion ring = runtime.chunkIngestRingIfAllocated();
        if (ring == null) {
            synchronized (chunkIngestLock) {
                ring = runtime.chunkIngestRingIfAllocated();
                if (ring == null && !chunkIngestRingInitAttempted && !runtime.isShutdown()) {
                    chunkIngestRingInitAttempted = true;
                    try {
                        ring = runtime.initChunkIngestRing(LIVE_CHUNK_INGEST_RING_BYTES);
                    } catch (IllegalStateException ignored) {
                        ring = runtime.chunkIngestRingIfAllocated();
                    }
                }
            }
        }
        if (ring != null) {
            long addr = ring.address();
            if (addr != 0L && runtime.hostFrame().getLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR) != addr) {
                runtime.hostFrame().putLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, addr);
            }
        }
        return ring;
    }

    private void emitUnloadColumn(int dim, int cx, int cz) {
        VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
        if (opLookup != null) {
            opLookup.unloadColumn(dim, cx, cz);
        }
        OffHeapRegion ring = ensureChunkIngestRing();
        if (ring == null) {
            return;
        }
        int gen = chunkIngestGen.incrementAndGet();
        synchronized (chunkIngestLock) {
            if (ChunkIngestBridge.writeUnloadColumn(ring, dim, cx, cz, gen)) {
                chunkUnloadsEmitted++;
            }
        }
    }

    private void emitUnloadSection(int dim, int sx, int sy, int sz) {
        VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
        if (opLookup != null) {
            opLookup.unloadSection(dim, sx, sy, sz);
        }
        OffHeapRegion ring = ensureChunkIngestRing();
        if (ring == null) {
            return;
        }
        int gen = chunkIngestGen.incrementAndGet();
        synchronized (chunkIngestLock) {
            if (ChunkIngestBridge.writeUnloadSection(ring, dim, sx, sy, sz, gen)) {
                chunkUnloadsEmitted++;
            }
        }
    }

    private boolean ingestDirtySection(Object levelRenderer, int sx, int sy, int sz, boolean notifyVessel) {
        return ingestDirtySection(levelRenderer, sx, sy, sz, notifyVessel, true);
    }

    private boolean ingestDirtySection(
        Object levelRenderer, int sx, int sy, int sz, boolean notifyVessel, boolean playerEdit
    ) {
        boolean vesselNotified = false;
        try {
            Handles hnd = ensureHandles(levelRenderer != null ? levelRenderer : minecraftInstance);
            if (hnd == null) {
                return true;
            }
            Object level = null;
            if (levelRenderer != null && hnd.gLrLevel != null) {
                level = hnd.gLrLevel.invoke(levelRenderer);
            }
            Object mc = minecraftInstance;
            if (level == null && mc != null && hnd.gMcLevel != null) {
                level = hnd.gMcLevel.invoke(mc);
            }
            if (level == null) {
                return true;
            }
            int dim = readDimensionId(hnd, level);
            if (notifyVessel) {
                runtime.onSectionDirty(dim, sx, sy, sz);
                vesselNotified = true;
            }
            if (hnd.mChunkGetSections == null) {
                return true;
            }
            Object chunk = getChunkNow(hnd, level, sx, sz);
            if (chunk == null) {
                return true;
            }
            Object sectionsObj = hnd.mChunkGetSections.invoke(chunk);
            if (!(sectionsObj instanceof Object[])) {
                return true;
            }
            Object[] sections = (Object[]) sectionsObj;
            int minSection = readMinSection(hnd, chunk, level, sections.length);
            int idx = sy - minSection;
            if (idx < 0 || idx >= sections.length) {
                return true;
            }
            Object section = sections[idx];
            if (section == null) {
                emitUnloadSection(dim, sx, sy, sz);
                return true;
            }
            Object lightEngine = hnd.mLevelGetLightEngine != null ? hnd.mLevelGetLightEngine.invoke(level) : null;
            Object skyListener = (lightEngine != null && hnd.mLightGetLayerListener != null && hnd.gLightLayerSky != null)
                ? hnd.mLightGetLayerListener.invoke(lightEngine, hnd.gLightLayerSky.invoke()) : null;
            Object blkListener = (lightEngine != null && hnd.mLightGetLayerListener != null && hnd.gLightLayerBlock != null)
                ? hnd.mLightGetLayerListener.invoke(lightEngine, hnd.gLightLayerBlock.invoke()) : null;
            boolean lightCorrect = readChunkLightCorrect(hnd, chunk);
            return ingestSection(hnd, dim, sx, sy, sz, section, skyListener, blkListener, playerEdit, true, lightCorrect);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_INGEST_DIRTY_ERR", "ingestDirtySection failed: " + t.getMessage());
            return true;
        } finally {
            if (notifyVessel && !vesselNotified) {
                OffHeapRegion frame = runtime.hostFrame();
                runtime.onSectionDirty(frame != null ? frame.getInt(HostAbi.HF_DIMENSION_ID) : 0, sx, sy, sz);
            }
        }
    }

    private void enqueueChunkNonEmptySections(Handles hnd, Object level, Object chunkOrPos, int cx, int cz) {
        if (hnd == null || level == null || hnd.mChunkGetSections == null) {
            return;
        }
        try {
            Object chunk = chunkOrPos;
            if (chunk == null || (hnd.clsChunkAccess != null && !hnd.clsChunkAccess.isInstance(chunk))) {
                chunk = getChunkNow(hnd, level, cx, cz);
                if (chunk == null) {
                    return;
                }
            }
            Object sectionsObj = hnd.mChunkGetSections.invoke(chunk);
            if (!(sectionsObj instanceof Object[])) {
                return;
            }
            Object[] sections = (Object[]) sectionsObj;
            int minSection = readMinSection(hnd, chunk, level, sections.length);
            for (int i = 0; i < sections.length; i++) {
                Object section = sections[i];
                if (section == null) {
                    continue;
                }
                if (hnd.mSectionHasOnlyAir != null && (boolean) hnd.mSectionHasOnlyAir.invoke(section)) {
                    continue;
                }
                enqueueIngestRetry(cx, minSection + i, cz);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_ENQUEUE_CHUNK_ERR", "enqueueChunkNonEmptySections failed: " + t.getMessage());
        }
    }

    private void ingestChunk(
        Handles hnd, Object level, Object chunkOrPos, int dim, int cx, int cz, int prioritySy, long budgetDeadlineNs
    ) {
        if (hnd == null || level == null || hnd.mChunkGetSections == null) {
            return;
        }
        try {
            Object chunk = chunkOrPos;
            if (chunk == null || (hnd.clsChunkAccess != null && !hnd.clsChunkAccess.isInstance(chunk))) {
                chunk = getChunkNow(hnd, level, cx, cz);
                if (chunk == null) {
                    return;
                }
            }
            Object sectionsObj = hnd.mChunkGetSections.invoke(chunk);
            if (!(sectionsObj instanceof Object[])) {
                return;
            }
            Object[] sections = (Object[]) sectionsObj;
            int minSection = readMinSection(hnd, chunk, level, sections.length);
            Object lightEngine = hnd.mLevelGetLightEngine != null ? hnd.mLevelGetLightEngine.invoke(level) : null;
            Object skyListener = (lightEngine != null && hnd.mLightGetLayerListener != null && hnd.gLightLayerSky != null)
                ? hnd.mLightGetLayerListener.invoke(lightEngine, hnd.gLightLayerSky.invoke()) : null;
            Object blkListener = (lightEngine != null && hnd.mLightGetLayerListener != null && hnd.gLightLayerBlock != null)
                ? hnd.mLightGetLayerListener.invoke(lightEngine, hnd.gLightLayerBlock.invoke()) : null;
            boolean lightCorrect = readChunkLightCorrect(hnd, chunk);
            int pri0 = prioritySy - minSection;
            int pri1 = pri0 - 1;
            for (int p = 0; p < 2; p++) {
                int idx = (p == 0) ? pri0 : pri1;
                if (idx >= 0 && idx < sections.length && sections[idx] != null) {
                    if (!ingestSection(hnd, dim, cx, minSection + idx, cz, sections[idx], skyListener, blkListener, false, true, lightCorrect)) {
                        enqueueIngestRetry(cx, minSection + idx, cz);
                    }
                }
            }
            boolean overBudget = false;
            for (int i = 0; i < sections.length; i++) {
                if (i == pri0 || i == pri1) {
                    continue;
                }
                Object section = sections[i];
                if (section == null) {
                    continue;
                }
                if (!overBudget && budgetDeadlineNs != 0L && System.nanoTime() >= budgetDeadlineNs) {
                    overBudget = true;
                }
                if (overBudget) {
                    if (hnd.mSectionHasOnlyAir == null || !(boolean) hnd.mSectionHasOnlyAir.invoke(section)) {
                        enqueueIngestRetry(cx, minSection + i, cz);
                    }
                    continue;
                }
                if (!ingestSection(hnd, dim, cx, minSection + i, cz, section, skyListener, blkListener, false, true, lightCorrect)) {
                    enqueueIngestRetry(cx, minSection + i, cz);
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("MC21_INGEST_CHUNK_ERR", "ingestChunk failed: " + t.getMessage());
        }
    }

    private Object getChunkNow(Handles hnd, Object level, int cx, int cz) throws Throwable {
        if (hnd.mLevelGetChunkSource != null && hnd.mChunkSourceGetChunkNow != null) {
            Object cs = hnd.mLevelGetChunkSource.invoke(level);
            if (cs != null) {
                return hnd.mChunkSourceGetChunkNow.invoke(cs, cx, cz);
            }
        }
        return null;
    }

    private int readMinSection(Handles hnd, Object chunk, Object level, int sectionCount) throws Throwable {
        if (hnd.mHeightMinSection != null) {
            return (int) hnd.mHeightMinSection.invoke(chunk);
        }
        if (hnd.mHeightMinBuildHeight != null) {
            return ((int) hnd.mHeightMinBuildHeight.invoke(chunk)) >> 4;
        }
        if (hnd.mHeightPairA != null && hnd.mHeightPairB != null) {
            Object target = chunk != null ? chunk : level;
            int a = (int) hnd.mHeightPairA.invoke(target);
            int b = (int) hnd.mHeightPairB.invoke(target);
            return Math.min(a, b) >> 4;
        }
        return sectionCount > 16 ? -4 : 0;
    }

    private int blockStateToGlobalId(Handles hnd, Object state) throws Throwable {
        if (state == null || hnd.gBlockStateRegistry == null || hnd.mIdMapGetId == null) {
            return 0;
        }
        Object reg = hnd.gBlockStateRegistry.invoke();
        if (reg == null) {
            return 0;
        }
        int id = (int) hnd.mIdMapGetId.invoke(reg, state);
        return (id > 0 && id <= ChunkIngestBridge.MAX_U16) ? id : 0;
    }

    private byte[] readDataLayer(Handles hnd, Object listener, Object sectionPos, int[] outFill) throws Throwable {
        outFill[0] = 0;
        outFill[1] = LIGHT_LAYER_UNAVAILABLE;
        if (listener == null || sectionPos == null || hnd.mLayerLightGetDataLayer == null) {
            return null;
        }
        Object layer = hnd.mLayerLightGetDataLayer.invoke(listener, sectionPos);
        if (layer == null) {
            outFill[1] = LIGHT_LAYER_MISSING;
            return null;
        }
        if (hnd.mDataLayerIsEmpty != null && (boolean) hnd.mDataLayerIsEmpty.invoke(layer)) {
            outFill[1] = LIGHT_LAYER_EMPTY;
            return null;
        }
        outFill[1] = LIGHT_LAYER_PRESENT;
        if (hnd.mDataLayerIsHomogenous != null && (boolean) hnd.mDataLayerIsHomogenous.invoke(layer)) {
            int fill = 0;
            if (hnd.mDataLayerGet != null) {
                fill = ((int) hnd.mDataLayerGet.invoke(layer, 0, 0, 0)) & 0xF;
            } else if (hnd.gDataLayerDefaultValue != null) {
                fill = ((int) hnd.gDataLayerDefaultValue.invoke(layer)) & 0xF;
            }
            outFill[0] = fill;
            if (fill == 0) {
                outFill[1] = LIGHT_LAYER_EMPTY;
            }
            return null;
        }
        byte[] raw = hnd.gDataLayerData != null
            ? (byte[]) hnd.gDataLayerData.invoke(layer)
            : (hnd.mDataLayerGetData != null ? (byte[]) hnd.mDataLayerGetData.invoke(layer) : null);
        if (raw != null && raw.length == ChunkIngestBridge.LIGHT_ARRAY_BYTES) {
            return raw;
        }
        return null;
    }

    private void recordIngestedSectionLightState(
        int dim, int sx, int sy, int sz, int skyState, int blkState, boolean trackLightRetry, boolean lightCorrect
    ) {
        if (shouldRetrySectionLight(dim, sy, skyState, blkState, lightCorrect)) {
            if (trackLightRetry) {
                scheduleLightRetryIfAbsent(sx, sy, sz);
            }
        } else {
            clearLightRetry(sx, sy, sz);
        }
    }

    private boolean ingestSection(
        Handles hnd, int dim, int sx, int sy, int sz, Object section,
        Object skyListener, Object blkListener, boolean playerEdit, boolean trackLightRetry, boolean lightCorrect
    ) throws Throwable {
        OffHeapRegion ring = ensureChunkIngestRing();
        if (ring == null) {
            return true;
        }
        Object sectionPos = ((skyListener != null || blkListener != null) && hnd.mSectionPosOf3 != null)
            ? hnd.mSectionPosOf3.invoke(sx, sy, sz) : null;
        int gen = chunkIngestGen.incrementAndGet();
        synchronized (chunkIngestLock) {
            byte[] skyArr = readDataLayer(hnd, skyListener, sectionPos, lightFillScratch);
            int skyFill = lightFillScratch[0];
            int skyState = lightFillScratch[1];
            byte[] blkArr = readDataLayer(hnd, blkListener, sectionPos, lightFillScratch);
            int blkFill = lightFillScratch[0];
            int blkState = lightFillScratch[1];

            if (hnd.mSectionHasOnlyAir != null && (boolean) hnd.mSectionHasOnlyAir.invoke(section)) {
                boolean wrote = ChunkIngestBridge.writeUniform(ring, dim, sx, sy, sz, gen, playerEdit, 0,
                    skyFill, blkFill, skyArr, blkArr, null);
                if (wrote) {
                    chunkSectionsIngested++;
                    recordIngestedSectionLightState(dim, sx, sy, sz, skyState, blkState, trackLightRetry, lightCorrect);
                }
                recordUniformOpacity21Locked(dim, sx, sy, sz, 0);
                return wrote;
            }
            if (hnd.mSectionGetStates == null || hnd.gPcData == null
                || hnd.mPcDataStorage == null || hnd.mPcDataPalette == null
                || hnd.mBitStorageGetBits == null || hnd.mBitStorageGetRaw == null) {
                return true;
            }
            Object states = hnd.mSectionGetStates.invoke(section);
            if (states == null) {
                return true;
            }
            Object data = hnd.gPcData.invoke(states);
            if (data == null) {
                return true;
            }
            Object storage = hnd.mPcDataStorage.invoke(data);
            Object palette = hnd.mPcDataPalette.invoke(data);
            if (storage == null || palette == null) {
                return true;
            }
            int bpe = (int) hnd.mBitStorageGetBits.invoke(storage);
            long[] rawLongs = (long[]) hnd.mBitStorageGetRaw.invoke(storage);
            if (bpe == 0 || (hnd.clsSingleValuePalette != null && hnd.clsSingleValuePalette.isInstance(palette))) {
                Object val = null;
                if (hnd.mPaletteValueFor != null) {
                    val = hnd.mPaletteValueFor.invoke(palette, 0);
                } else if (hnd.gSinglePaletteValue != null) {
                    val = hnd.gSinglePaletteValue.invoke(palette);
                }
                int gid = blockStateToGlobalId(hnd, val);
                int[] uniBiomes = gid != 0 ? readSectionBiomes64Locked(hnd, section) : null;
                boolean wrote = ChunkIngestBridge.writeUniform(ring, dim, sx, sy, sz, gen, playerEdit, gid,
                    skyFill, blkFill, skyArr, blkArr, uniBiomes);
                if (wrote) {
                    chunkSectionsIngested++;
                    recordIngestedSectionLightState(dim, sx, sy, sz, skyState, blkState, trackLightRetry, lightCorrect);
                }
                recordUniformOpacity21Locked(dim, sx, sy, sz, gid);
                return wrote;
            }
            if (bpe < 1 || bpe > ChunkIngestBridge.MAX_DIRECT_BPE) {
                logOnceInfo("MC21_INGEST_BAD_BPE", "Unsupported PalettedContainer bpe=" + bpe);
                return true;
            }
            int expectedLongs = ChunkIngestBridge.requiredLongCount(bpe);
            if (rawLongs == null || rawLongs.length != expectedLongs) {
                logOnceInfo("MC21_INGEST_BAD_LONGS",
                    "BitStorage long[] length mismatch: bpe=" + bpe + " expected=" + expectedLongs
                        + " got=" + (rawLongs != null ? rawLongs.length : -1));
                return true;
            }
            int[] biomes64 = readSectionBiomes64Locked(hnd, section);
            int flags = ChunkIngestBridge.packFlags(
                playerEdit, skyArr != null, blkArr != null, skyFill, blkFill, biomes64 != null);
            if (bpe <= ChunkIngestBridge.MAX_INDIRECT_BPE
                && (hnd.clsGlobalPalette == null || !hnd.clsGlobalPalette.isInstance(palette))) {
                int palSize = readPaletteIntoScratch(hnd, palette, bpe);
                if (palSize <= 0) {
                    boolean wrote = ChunkIngestBridge.writeUniform(ring, dim, sx, sy, sz, gen, playerEdit, 0,
                        skyFill, blkFill, skyArr, blkArr, biomes64);
                    if (wrote) {
                        chunkSectionsIngested++;
                        recordIngestedSectionLightState(dim, sx, sy, sz, skyState, blkState, trackLightRetry, lightCorrect);
                    }
                    recordUniformOpacity21Locked(dim, sx, sy, sz, 0);
                    return wrote;
                }
                boolean wrote = ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, bpe, flags,
                    dim, sx, sy, sz, gen, paletteScratch, palSize, rawLongs, expectedLongs, skyArr, blkArr, biomes64);
                if (wrote) {
                    chunkSectionsIngested++;
                    recordIngestedSectionLightState(dim, sx, sy, sz, skyState, blkState, trackLightRetry, lightCorrect);
                }
                recordSectionOpacity21Locked(dim, sx, sy, sz, ChunkIngestBridge.OP_INDIRECT_PALETTED, bpe,
                    paletteScratch, palSize, rawLongs, expectedLongs);
                return wrote;
            } else if (bpe >= ChunkIngestBridge.MIN_DIRECT_BPE) {
                boolean wrote = ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, bpe, flags,
                    dim, sx, sy, sz, gen, null, 0, rawLongs, expectedLongs, skyArr, blkArr, biomes64);
                if (wrote) {
                    chunkSectionsIngested++;
                    recordIngestedSectionLightState(dim, sx, sy, sz, skyState, blkState, trackLightRetry, lightCorrect);
                }
                recordSectionOpacity21Locked(dim, sx, sy, sz, ChunkIngestBridge.OP_DIRECT_GLOBAL, bpe,
                    null, 0, rawLongs, expectedLongs);
                return wrote;
            }
            return true;
        }
    }

    private Object resolveBiomeRegistry21(Handles hnd, Object level) {
        if (hnd == null || level == null) {
            return null;
        }
        if (level == this.cachedBiomeRegistryLevel && this.cachedBiomeRegistry != null) {
            return this.cachedBiomeRegistry;
        }
        if (hnd.mLevelRegistryAccess == null || hnd.mRegAccessRegistry == null || hnd.gRegistriesBiome == null) {
            return null;
        }
        try {
            Object ra = hnd.mLevelRegistryAccess.invoke(level);
            Object key = hnd.gRegistriesBiome.invoke();
            if (ra == null || key == null) {
                return null;
            }
            Object optObj = hnd.mRegAccessRegistry.invoke(ra, key);
            if (optObj instanceof java.util.Optional<?>) {
                java.util.Optional<?> opt = (java.util.Optional<?>) optObj;
                if (opt.isPresent()) {
                    Object reg = opt.get();
                    this.cachedBiomeRegistryLevel = level;
                    this.cachedBiomeRegistry = reg;
                    return reg;
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) throw (VirtualMachineError) t;
        }
        return null;
    }

    private List<Object> resolveBiomeList21(Handles hnd, Object level) {
        Object reg = resolveBiomeRegistry21(hnd, level);
        if (reg == null || hnd.mIdMapSize == null || hnd.mIdMapById == null) {
            return Collections.emptyList();
        }
        try {
            int size = (int) hnd.mIdMapSize.invoke(reg);
            if (size <= 0 || size > 4096) {
                return Collections.emptyList();
            }
            List<Object> out = new ArrayList<Object>(size);
            for (int i = 0; i < size; i++) {
                out.add(hnd.mIdMapById.invoke(reg, i));
            }
            return out;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) throw (VirtualMachineError) t;
        }
        return Collections.emptyList();
    }

    private int[] readSectionBiomes64Locked(Handles hnd, Object section) {
        Object reg = this.cachedBiomeRegistry;
        if (reg == null || section == null || hnd == null
            || hnd.mSectionGetBiomes == null || hnd.mPalRoGet == null
            || hnd.mHolderValue == null || hnd.mIdMapGetId == null) {
            return null;
        }
        try {
            Object bpc = hnd.mSectionGetBiomes.invoke(section);
            if (bpc == null) {
                return null;
            }
            if (hnd.gPcData != null && hnd.mPcDataStorage != null && hnd.mBitStorageGetBits != null
                && hnd.clsPalettedContainer != null && hnd.clsPalettedContainer.isInstance(bpc)) {
                Object bd = hnd.gPcData.invoke(bpc);
                if (bd != null) {
                    Object bs = hnd.mPcDataStorage.invoke(bd);
                    if (bs != null && (int) hnd.mBitStorageGetBits.invoke(bs) == 0) {
                        Object holder = hnd.mPalRoGet.invoke(bpc, 0, 0, 0);
                        Object biome = holder != null ? hnd.mHolderValue.invoke(holder) : null;
                        int id = biome != null ? (int) hnd.mIdMapGetId.invoke(reg, biome) : 0;
                        Arrays.fill(biomesScratch, Math.max(0, id));
                        return biomesScratch;
                    }
                }
            }
            for (int qy = 0; qy < 4; qy++) {
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        Object holder = hnd.mPalRoGet.invoke(bpc, qx, qy, qz);
                        Object biome = holder != null ? hnd.mHolderValue.invoke(holder) : null;
                        int id = biome != null ? (int) hnd.mIdMapGetId.invoke(reg, biome) : 0;
                        biomesScratch[(qy << 4) | (qz << 2) | qx] = Math.max(0, id);
                    }
                }
            }
            return biomesScratch;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) throw (VirtualMachineError) t;
        }
        return null;
    }

    private void recordUniformOpacity21Locked(int dim, int sx, int sy, int sz, int stateId) {
        VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
        if (opLookup == null) {
            return;
        }
        boolean[] opaque = runtime.vesselOpaqueByState();
        if (opaque != null) {
            uniformPaletteScratch1[0] = (short) stateId;
            opLookup.recordSection(dim, sx, sy, sz, ChunkIngestBridge.OP_UNIFORM, 0,
                uniformPaletteScratch1, 1, null, 0, opaque);
        } else if (opLookup.loadedSectionCount() > 0) {
            opLookup.unloadSection(dim, sx, sy, sz);
        }
    }

    private void recordSectionOpacity21Locked(
        int dim, int sx, int sy, int sz, int opMode, int bpe,
        short[] palette, int paletteLen, long[] longs, int longCount
    ) {
        VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
        if (opLookup == null) {
            return;
        }
        boolean[] opaque = runtime.vesselOpaqueByState();
        if (opaque != null) {
            opLookup.recordSection(dim, sx, sy, sz, opMode, bpe, palette, paletteLen, longs, longCount, opaque);
        } else if (opLookup.loadedSectionCount() > 0) {
            opLookup.unloadSection(dim, sx, sy, sz);
        }
    }

    private int readPaletteIntoScratch(Handles hnd, Object palette, int bpe) throws Throwable {
        int maxEntries = Math.min(ChunkIngestBridge.MAX_INDIRECT_PALETTE_LEN, 1 << bpe);
        if (hnd.clsLinearPalette != null && hnd.clsLinearPalette.isInstance(palette)
            && hnd.gLinearPaletteValues != null && hnd.gLinearPaletteSize != null) {
            int size = Math.min(maxEntries, Math.max(0, (int) hnd.gLinearPaletteSize.invoke(palette)));
            Object valsObj = hnd.gLinearPaletteValues.invoke(palette);
            if (valsObj instanceof Object[]) {
                Object[] vals = (Object[]) valsObj;
                int n = Math.min(size, vals.length);
                for (int i = 0; i < n; i++) {
                    paletteScratch[i] = (short) blockStateToGlobalId(hnd, vals[i]);
                }
                return n;
            }
        }
        if (hnd.mPaletteGetSize != null && hnd.mPaletteValueFor != null) {
            int size = Math.min(maxEntries, Math.max(0, (int) hnd.mPaletteGetSize.invoke(palette)));
            for (int i = 0; i < size; i++) {
                paletteScratch[i] = (short) blockStateToGlobalId(hnd, hnd.mPaletteValueFor.invoke(palette, i));
            }
            return size;
        }
        if (hnd.clsHashMapPalette != null && hnd.clsHashMapPalette.isInstance(palette)
            && hnd.mHashMapPaletteEntries != null) {
            Object listObj = hnd.mHashMapPaletteEntries.invoke(palette);
            if (listObj instanceof List<?>) {
                List<?> list = (List<?>) listObj;
                int n = Math.min(maxEntries, list.size());
                for (int i = 0; i < n; i++) {
                    paletteScratch[i] = (short) blockStateToGlobalId(hnd, list.get(i));
                }
                return n;
            }
        }
        return 0;
    }

    // -------------------------------------------------------------------------
    // CMD_SOUND client dispatch
    // -------------------------------------------------------------------------

    private void ensureSoundIndex(Handles hnd) {
        if (soundIndexBuilt || hnd == null || hnd.gRegSoundEvent == null || hnd.mRegGetKey == null) {
            return;
        }
        try {
            Object reg = hnd.gRegSoundEvent.invoke();
            if (!(reg instanceof Iterable<?>)) {
                return;
            }
            synchronized (soundEventsByHash) {
                if (soundIndexBuilt) {
                    return;
                }
                for (Object ev : (Iterable<?>) reg) {
                    if (ev == null) {
                        continue;
                    }
                    Object key = hnd.mRegGetKey.invoke(reg, ev);
                    if (key != null) {
                        soundEventsByHash.putIfAbsent(Long.valueOf(Xxh64.hash(key.toString())), ev);
                    }
                }
                soundIndexBuilt = true;
            }
        } catch (Throwable t) {
            handleInvokeError("ensureSoundIndex", t);
        }
    }

    private final class AdapterSoundPlayer implements SoundCommandQueue.SoundPlayer {
        @Override
        public void play(SoundCommandQueue.SoundCommand cmd) {
            if (cmd == null) {
                return;
            }
            Object mc = minecraftInstance;
            Handles hnd = handles;
            try {
                Object sm = (mc != null && hnd != null && hnd.mMcSoundManager != null)
                    ? hnd.mMcSoundManager.invoke(mc) : null;
                if (cmd.stop) {
                    if (cmd.isStopAll()) {
                        activeSoundVoices.clear();
                        if (sm != null && hnd.mSoundMgrStopAll != null) {
                            hnd.mSoundMgrStopAll.invoke(sm);
                        }
                    } else {
                        Object prev = activeSoundVoices.remove(Long.valueOf(cmd.voiceId));
                        if (prev != null && prev != Boolean.TRUE && sm != null && hnd.mSoundMgrStopInst != null) {
                            hnd.mSoundMgrStopInst.invoke(sm, prev);
                        }
                    }
                    return;
                }
                if (cmd.update) {
                    if (cmd.voiceId != 0L && activeSoundVoices.containsKey(Long.valueOf(cmd.voiceId))) {
                        soundsDispatched++;
                    }
                    return;
                }
                soundsDispatched++;
                Object soundEvent = null;
                if (hnd != null && cmd.soundHash != 0L) {
                    ensureSoundIndex(hnd);
                    soundEvent = soundEventsByHash.get(Long.valueOf(cmd.soundHash));
                }
                Object instance = null;
                if (sm != null && hnd.mSoundMgrPlay != null && soundEvent != null) {
                    if (cmd.relative && !cmd.loop && hnd.mSimpleSoundForUi != null) {
                        instance = hnd.mSimpleSoundForUi.invoke(soundEvent, cmd.pitch, cmd.volume);
                    } else if (hnd.mRandomCreateThreadSafe != null && hnd.soundSourceValues != null
                        && hnd.soundSourceValues.length > 0 && hnd.cSimpleSoundPos != null) {
                        Object rnd = hnd.mRandomCreateThreadSafe.invoke();
                        int cat = Math.max(0, Math.min(hnd.soundSourceValues.length - 1, cmd.category));
                        Object src = hnd.soundSourceValues[cat];
                        instance = hnd.cSimpleSoundPos.invoke(
                            soundEvent, src, cmd.volume, cmd.pitch, rnd,
                            (double) cmd.x, (double) cmd.y, (double) cmd.z);
                    }
                    if (instance != null) {
                        hnd.mSoundMgrPlay.invoke(sm, instance);
                    }
                } else if (soundEvent == null && cmd.soundHash != 0L && sm != null) {
                    logOnceInfo("MC21_SOUND_UNMAPPED",
                        "No SoundEvent registered for hash=0x" + Long.toHexString(cmd.soundHash));
                }
                if (cmd.voiceId != 0L && cmd.loop) {
                    if (!activeSoundVoices.containsKey(Long.valueOf(cmd.voiceId))
                        && activeSoundVoices.size() >= MAX_SOUND_VOICES) {
                        Long oldest = activeSoundVoices.keySet().iterator().next();
                        Object evicted = activeSoundVoices.remove(oldest);
                        if (evicted != null && evicted != Boolean.TRUE && sm != null && hnd.mSoundMgrStopInst != null) {
                            hnd.mSoundMgrStopInst.invoke(sm, evicted);
                        }
                    }
                    activeSoundVoices.put(Long.valueOf(cmd.voiceId), instance != null ? instance : Boolean.TRUE);
                }
            } catch (Throwable t) {
                handleInvokeError("AdapterSoundPlayer.play", t);
            }
        }
    }

    // -------------------------------------------------------------------------
    // MCNT v1 block table decoder (stride 48)
    // -------------------------------------------------------------------------

    private static final class BlockDef {
        final int defId;
        final String id;
        final float hardness;
        final float blastRes;
        final int lightLevel;
        final int renderLayer;
        final int stateBits;
        final int flags;
        final int mapColor;
        final double[] shapeBox;

        BlockDef(
            int defId, String id, float hardness, float blastRes, int lightLevel,
            int renderLayer, int stateBits, int flags, int mapColor, double[] shapeBox
        ) {
            this.defId = defId;
            this.id = id;
            this.hardness = hardness;
            this.blastRes = blastRes;
            this.lightLevel = lightLevel;
            this.renderLayer = renderLayer;
            this.stateBits = stateBits;
            this.flags = flags;
            this.mapColor = mapColor;
            this.shapeBox = shapeBox;
        }
    }

    private static BlockDef[] parseMcntBlocks(byte[] raw) {
        return parseMcntBlocks(raw, 0);
    }

    private static BlockDef[] parseMcntBlocks(byte[] raw, int defOffset) {
        if (raw == null || raw.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            return new BlockDef[0];
        }
        if (Xxh64.le32(raw, 0) != ItemDef88.MCNT_MAGIC
            || Xxh64.le32(raw, 4) != ItemDef88.MCNT_VERSION
            || Xxh64.le32(raw, 12) != ItemDef88.MCNT_TABLE_COUNT) {
            return new BlockDef[0];
        }
        int hdrFlags = Xxh64.le32(raw, 8);
        long total = Xxh64.le64(raw, 16);
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(raw, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(raw, 28));
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > raw.length) {
            return new BlockDef[0];
        }
        int dirBase = ItemDef88.MCNT_HEADER_BYTES;
        long blkOff = Integer.toUnsignedLong(Xxh64.le32(raw, dirBase));
        long blkCnt = Integer.toUnsignedLong(Xxh64.le32(raw, dirBase + 4));
        int stride = Xxh64.le32(raw, dirBase + 8);
        if (stride != ProxyBlockFactory.STRIDE_BLOCK || blkCnt == 0L || blkCnt > 1_000_000L) {
            return new BlockDef[0];
        }
        long byteLen = blkCnt * (long) stride;
        if (blkOff < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || blkOff > total || byteLen > total - blkOff) {
            return new BlockDef[0];
        }
        if (poolLen > 0L && (poolOff < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || poolOff > total || poolLen > total - poolOff)) {
            return new BlockDef[0];
        }
        int count = (int) blkCnt;
        double[][] shapes = new double[count][];
        if ((hdrFlags & MCNT_FLAG_SHAPES_V1) != 0) {
            long extOff = Integer.toUnsignedLong(Xxh64.le32(raw, ItemDef88.MCNT_HEADER_BYTES + 12));
            if (extOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && extOff + MSHP_HEADER_BYTES <= total
                && Xxh64.le32(raw, (int) extOff) == MSHP_MAGIC) {
                long sCnt = Integer.toUnsignedLong(Xxh64.le32(raw, (int) extOff + 4));
                int sStride = Xxh64.le32(raw, (int) extOff + 8);
                if (sStride == MSHP_STRIDE && sCnt <= count
                    && extOff + MSHP_HEADER_BYTES + sCnt * MSHP_STRIDE <= total) {
                    for (int i = 0; i < (int) sCnt; i++) {
                        int o = (int) extOff + MSHP_HEADER_BYTES + i * MSHP_STRIDE;
                        long defIdx = Integer.toUnsignedLong(Xxh64.le32(raw, o));
                        if (defIdx < count) {
                            long packed = Xxh64.le64(raw, o + 8);
                            int x0 = Math.min((int) (packed & 0xFFL), 16);
                            int y0 = Math.min((int) ((packed >>> 8) & 0xFFL), 16);
                            int z0 = Math.min((int) ((packed >>> 16) & 0xFFL), 16);
                            int x1 = 16 - Math.min((int) ((packed >>> 24) & 0xFFL), 16);
                            int y1 = 16 - Math.min((int) ((packed >>> 32) & 0xFFL), 16);
                            int z1 = 16 - Math.min((int) ((packed >>> 40) & 0xFFL), 16);
                            shapes[(int) defIdx] = new double[] {
                                Math.min(x0, x1), Math.min(y0, y1), Math.min(z0, z1),
                                Math.max(x0, x1), Math.max(y0, y1), Math.max(z0, z1)
                            };
                        }
                    }
                }
            }
        }
        int po = (int) poolOff;
        int pl = (int) poolLen;
        BlockDef[] out = new BlockDef[count];
        for (int i = 0; i < count; i++) {
            int a = (int) blkOff + i * ProxyBlockFactory.STRIDE_BLOCK;
            int nameOff = Xxh64.le32(raw, a + 8);
            int nameLen = Xxh64.le32(raw, a + 12);
            String id = (nameLen > 0 && nameOff >= 0 && nameOff <= pl && nameLen <= pl - nameOff)
                ? new String(raw, po + nameOff, nameLen, StandardCharsets.UTF_8)
                : "";
            int stateBits = (raw[a + 30] & 0xFF) | ((raw[a + 31] & 0xFF) << 8);
            out[i] = new BlockDef(
                defOffset + i, id,
                Float.intBitsToFloat(Xxh64.le32(raw, a + 16)),
                Float.intBitsToFloat(Xxh64.le32(raw, a + 20)),
                raw[a + 24] & 0xFF,
                raw[a + 26] & 0xFF,
                stateBits,
                Xxh64.le32(raw, a + 32),
                Xxh64.le32(raw, a + 44),
                shapes[i]);
        }
        return out;
    }

    private final class FogBridgeHooks implements MarrowBridge.Hooks17 {
        @Override public void onReloadResources(Object resourceManager, Object packList) {
            creativeTabsSyncedConn = null;
            runtime.endResourceReload();
            ClassLoader reloadCl = resourceManager != null ? resourceManager.getClass().getClassLoader() : resolveGameClassLoader();
            exportVesselMmdl2IfReady(reloadCl, null);
            publishVanillaRegistryCatalogIfNeeded(reloadCl);
        }
        @Override public void onRegisterBlocks(ClassLoader loader) { runtime.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT); }
        @Override public void onRegisterItems(ClassLoader loader) { runtime.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT); }
        @Override public void onWorldPre(Object entityRenderer, float partialTick) { runtime.dispatchIfActive(HostAbi.HOOK_WORLD_GBUFFER); }
        @Override public void onFogColor(Object entityRenderer, int rgba) { applyFogOverride(rgba); }
        @Override public void onBeforeDisplayCreate() { diag.info("MC21_BEFORE_DISPLAY", "Before display create"); }
        @Override public void onChunkLoad(Object chunk) { onChunkEvent(HostAbi.EV_CHUNK_LOAD, null, chunk, HostAbi.MC_1_21_1); }
        @Override public void onChunkUnload(Object chunk) { onChunkEvent(HostAbi.EV_CHUNK_UNLOAD, null, chunk, HostAbi.MC_1_21_1); }
    }

    // -------------------------------------------------------------------------
    // Pure SymbolTable -> MethodHandle binder
    // -------------------------------------------------------------------------

    private Handles ensureHandles(Object sample) {
        if (sample == null) {
            return handles;
        }
        return ensureHandlesForLoader(sample.getClass().getClassLoader());
    }

    private Handles ensureHandlesForLoader(ClassLoader cl) {
        SymbolTable symbols = runtime.symbolTable();
        if (symbols == null || cl == null) {
            return handles;
        }
        Handles cur = handles;
        if (cur != null && cur.loader == cl && cur.symbols == symbols) {
            return cur;
        }
        synchronized (this) {
            cur = handles;
            if (cur != null && cur.loader == cl && cur.symbols == symbols) {
                return cur;
            }
            Handles built = new Handles(cl, symbols, this);
            handles = built;
            cachedBlocksAtlasLoc = null;
            itemIndexBuilt = false;
            soundIndexBuilt = false;
            itemsByHash.clear();
            itemHashCache.clear();
            soundEventsByHash.clear();
            bindModernPatchBridgeOnce(built);
            return built;
        }
    }

    private Class<?> resolveClass(ClassLoader cl, SymbolTable symbols, String mojang) {
        String obf = symbols.findClass(mojang);
        if (obf == null || obf.isEmpty()) {
            logOnceInfo("MC21_CLASS_UNMAPPED", "Unmapped class: " + mojang);
            return null;
        }
        try {
            return Class.forName(obf.replace('/', '.'), false, cl);
        } catch (ClassNotFoundException | LinkageError e) {
            logOnceInfo("MC21_CLASS_LOAD_FAIL", "Cannot load " + mojang + " (" + obf + "): " + e);
            return null;
        }
    }

    private MethodHandle bindMethod(
        ClassLoader cl, SymbolTable symbols, String owner, String name, String mojangDesc, boolean isStatic
    ) {
        String obfOwner = symbols.findClass(owner);
        if (obfOwner == null || obfOwner.isEmpty()) {
            logOnceInfo("MC21_BIND_UNMAPPED", owner + "." + name);
            return null;
        }
        String obfName;
        String obfDesc;
        SymbolTable.Entry entry = symbols.findMethod(owner, name, mojangDesc);
        if (entry != null) {
            obfName = entry.name();
            obfDesc = (entry.desc() != null && !entry.desc().isEmpty())
                ? entry.desc()
                : Mc21PatchPlan.remapDescriptorStrict(mojangDesc, symbols);
        } else if ("<init>".equals(name)) {
            obfName = "<init>";
            obfDesc = Mc21PatchPlan.remapDescriptorStrict(mojangDesc, symbols);
        } else {
            logOnceInfo("MC21_BIND_UNMAPPED", owner + "." + name + mojangDesc);
            return null;
        }
        if (obfDesc == null) {
            logOnceInfo("MC21_BIND_UNMAPPED_DESC", owner + "." + name + mojangDesc);
            return null;
        }

        // Fast path via SymbolTable.bindMethod for public members.
        if (entry != null) {
            try {
                return symbols.bindMethod(cl, lookup, owner, name, mojangDesc, isStatic);
            } catch (IllegalStateException firstErr) {
                MethodHandle priv = unreflectMethod(cl, owner, name, obfOwner, obfName, obfDesc, isStatic);
                if (priv != null) {
                    return priv;
                }
                logOnceInfo("MC21_BIND_FAIL", firstErr.getMessage());
                return null;
            }
        }
        MethodHandle priv = unreflectMethod(cl, owner, name, obfOwner, obfName, obfDesc, isStatic);
        if (priv == null) {
            logOnceInfo("MC21_BIND_FAIL", "Cannot bind " + owner + "." + name + mojangDesc + " (" + obfOwner + "." + obfName + obfDesc + ")");
        }
        return priv;
    }

    private MethodHandle unreflectMethod(
        ClassLoader cl, String owner, String name, String obfOwner, String obfName, String obfDesc, boolean isStatic
    ) {
        try {
            Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, cl);
            MethodType mt = MethodType.fromMethodDescriptorString(obfDesc, cl);
            Class<?>[] params = mt.parameterArray();
            if ("<init>".equals(obfName)) {
                Constructor<?> ctor = cls.getDeclaredConstructor(params);
                ctor.setAccessible(true);
                return lookup.unreflectConstructor(ctor);
            }
            Method m = findDeclaredMethod(cls, obfName, params, isStatic);
            if (m == null) {
                return null;
            }
            m.setAccessible(true);
            return lookup.unreflect(m);
        } catch (ReflectiveOperationException | IllegalArgumentException | TypeNotPresentException | LinkageError | SecurityException e) {
            logOnceInfo("MC21_UNREFLECT_FAIL", owner + "." + name + ": " + e);
            return null;
        }
    }

    private MethodHandle bindExternalStaticMethod(ClassLoader cl, String internalOwner, String name, String desc) {
        try {
            Class<?> cls = Class.forName(internalOwner.replace('/', '.'), false, cl);
            MethodType mt = MethodType.fromMethodDescriptorString(desc, cl);
            Method m = findDeclaredMethod(cls, name, mt.parameterArray(), true);
            if (m == null) {
                return null;
            }
            m.setAccessible(true);
            return lookup.unreflect(m);
        } catch (ReflectiveOperationException | IllegalArgumentException | TypeNotPresentException | LinkageError | SecurityException e) {
            logOnceInfo("MC21_EXT_BIND_FAIL", internalOwner + "." + name + ": " + e);
            return null;
        }
    }

    private MethodHandle bindExternalVirtualMethod(ClassLoader cl, String internalOwner, String name, String desc) {
        try {
            Class<?> cls = Class.forName(internalOwner.replace('/', '.'), false, cl);
            MethodType mt = MethodType.fromMethodDescriptorString(desc, cl);
            Method m = findDeclaredMethod(cls, name, mt.parameterArray(), false);
            if (m == null) {
                return null;
            }
            m.setAccessible(true);
            return lookup.unreflect(m);
        } catch (ReflectiveOperationException | IllegalArgumentException | TypeNotPresentException | LinkageError | SecurityException e) {
            logOnceInfo("MC21_EXT_BIND_FAIL", internalOwner + "." + name + ": " + e);
            return null;
        }
    }

    private static MethodHandle adapt(MethodHandle mh, MethodType mt) {
        return mh != null ? mh.asType(mt) : null;
    }

    private MethodHandle bindFieldGetter(ClassLoader cl, SymbolTable symbols, String owner, String name, boolean isStatic) {
        return bindField(cl, symbols, owner, name, isStatic, true);
    }

    private MethodHandle bindFieldSetter(ClassLoader cl, SymbolTable symbols, String owner, String name, boolean isStatic) {
        return bindField(cl, symbols, owner, name, isStatic, false);
    }

    private MethodHandle bindField(
        ClassLoader cl, SymbolTable symbols, String owner, String name, boolean isStatic, boolean getter
    ) {
        String obfOwner = symbols.findClass(owner);
        SymbolTable.Entry entry = symbols.findField(owner, name);
        if (obfOwner == null || entry == null) {
            logOnceInfo("MC21_FIELD_UNMAPPED", owner + "." + name);
            return null;
        }
        try {
            return getter
                ? symbols.bindFieldGetter(cl, lookup, owner, name, isStatic)
                : symbols.bindFieldSetter(cl, lookup, owner, name, isStatic);
        } catch (IllegalStateException firstErr) {
            try {
                Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, cl);
                Field f = findDeclaredField(cls, entry.name(), isStatic);
                if (f != null) {
                    f.setAccessible(true);
                    return getter ? lookup.unreflectGetter(f) : lookup.unreflectSetter(f);
                }
            } catch (ReflectiveOperationException | LinkageError | SecurityException e) {
                logOnceInfo("MC21_FIELD_UNREFLECT_FAIL", owner + "." + name + ": " + e);
                return null;
            }
            logOnceInfo("MC21_FIELD_BIND_FAIL", firstErr.getMessage());
            return null;
        }
    }

    private static Method findDeclaredMethod(Class<?> cls, String name, Class<?>[] params, boolean isStatic) {
        for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
            try {
                Method m = cur.getDeclaredMethod(name, params);
                if (Modifier.isStatic(m.getModifiers()) == isStatic) {
                    return m;
                }
            } catch (NoSuchMethodException e) {
                // Walk superclass chain when not declared directly on cur.
            }
        }
        if (!isStatic) {
            try {
                Method m = cls.getMethod(name, params);
                if (!Modifier.isStatic(m.getModifiers())) {
                    return m;
                }
            } catch (NoSuchMethodException e) {
                return null;
            }
        }
        return null;
    }

    private static Field findDeclaredField(Class<?> cls, String name, boolean isStatic) {
        for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers()) == isStatic) {
                    return f;
                }
            } catch (NoSuchFieldException e) {
                // Walk superclass chain when not declared directly on cur.
            }
        }
        return null;
    }

    private static final class Handles {
        final ClassLoader loader;
        final SymbolTable symbols;

        final Class<?> clsGameRenderer;
        final Class<?> clsClientLevel;
        final Class<?> clsServerLevel;
        final Class<?> clsChunkPos;
        final Class<?> clsEntity;
        final Class<?> clsLivingEntity;
        final Class<?> clsCommandSourceStack;
        final Class<?> clsHolder;
        final Class<?> clsBlockEntity;

        // Minecraft
        final MethodHandle gMcLevelRenderer;
        final MethodHandle gMcGameRenderer;
        final MethodHandle gMcMouse;
        final MethodHandle gMcKeyboard;
        final MethodHandle gMcOptions;
        final MethodHandle gMcLevel;
        final MethodHandle gMcPlayer;
        final MethodHandle gMcScreen;
        final MethodHandle mMcSetScreen;
        final Class<?> clsReceivingLevelScreen;
        final Class<?> clsSelectWorldScreen;
        final Class<?> clsTitleScreen;
        /** {@code null} when a member the title-screen button needs is unmapped. */
        final TitleModsButton.Handles titleMods;
        final MethodHandle mScreenIsPause;
        final Class<?> clsAbstractContainerScreen;
        final Class<?> clsCreativeModeInventoryScreen;
        final MethodHandle gCreativeSearchBox;
        final MethodHandle mEditBoxIsVisible;
        final MethodHandle mEditBoxIsFocused;
        final MethodHandle mScreenGetFocused;
        final MethodHandle mGfxFlush;
        final MethodHandle gMcOverlay;
        final MethodHandle mMcGetOverlay;
        final MethodHandle mMcMainRt;
        final MethodHandle mMcWindow;
        final MethodHandle mMcStop;
        final MethodHandle mMcStartAttack;
        final MethodHandle mMcStartUse;
        final MethodHandle mMcGetConnection;
        final MethodHandle mConnSendCommand;
        final MethodHandle mConnSendChat;
        final MethodHandle mMcSingleplayer;
        final MethodHandle mMcTextureManager;
        final MethodHandle mMcGetModelManager;
        final MethodHandle mMcTimer;

        // RenderTarget & Window
        final MethodHandle gRtWidth;
        final MethodHandle gRtHeight;
        final MethodHandle gRtFboId;
        final MethodHandle mRtColorTex;
        final MethodHandle mRtDepthTex;
        final MethodHandle mWinHandle;
        final MethodHandle mWinWidth;
        final MethodHandle mWinHeight;
        final MethodHandle mWinScreenWidth;
        final MethodHandle mWinScreenHeight;
        final MethodHandle mWinGuiScale;

        // MouseHandler
        final MethodHandle mMouseGrabbed;
        final MethodHandle mMouseGrab;
        final MethodHandle mMouseRelease;
        final MethodHandle mMouseSetIgnoreFirstMove;
        final MethodHandle gOptHideGui;
        final MethodHandle mOptGamma;
        final MethodHandle mOptInstanceGet;
        final MethodHandle mOptEffectiveRenderDistance;
        final MethodHandle mClientLevelSkyFlashTime;
        final MethodHandle[] movementKeyGetters = new MethodHandle[MOVEMENT_KEY_FIELDS.length];
        final MethodHandle mKeySetDown;
        final MethodHandle mKbKeyPress;

        // GameRenderer, LevelRenderer, LightTexture, Textures, Camera, DeltaTracker, FogRenderer
        final MethodHandle mGrMainCamera;
        final MethodHandle mGrPick;
        final MethodHandle mGrLightTexture;
        final MethodHandle mGrDepthFar;
        final MethodHandle mGrRenderDistance;
        final MethodHandle mGrNightVisionScale;
        final MethodHandle mLrSetSectionDirty;
        final MethodHandle mLrSetSectionDirtyNeighbors;
        final MethodHandle mTmGetTexture;
        final MethodHandle mTexGetId;
        final MethodHandle gAtlasLocationBlocks;
        final MethodHandle gLtDynamicTex;
        final MethodHandle gLtTexLoc;
        final MethodHandle gLtUpdateNeeded;
        final MethodHandle mCamPos;
        final MethodHandle mCamXRot;
        final MethodHandle mCamYRot;
        final MethodHandle mCamSetPos;
        final MethodHandle mCamSetRot;
        final MethodHandle mCamFluidInCamera;
        final MethodHandle gVecX;
        final MethodHandle gVecY;
        final MethodHandle gVecZ;
        final MethodHandle mDeltaPartial;
        final MethodHandle gFogRed;
        final MethodHandle gFogGreen;
        final MethodHandle gFogBlue;
        final MethodHandle sFogRed;
        final MethodHandle sFogGreen;
        final MethodHandle sFogBlue;
        final MethodHandle mRsClearColor;
        final MethodHandle mRsGetShaderFogColor;
        final MethodHandle mRsGetShaderFogStart;
        final MethodHandle mRsGetShaderFogEnd;
        final MethodHandle mClientLevelGetSkyColor;

        // Server, PlayerList, Levels, Chunks
        final MethodHandle mSrvOverworld;
        final MethodHandle mSrvAllLevels;
        final MethodHandle mSrvGetWorldPath;
        final MethodHandle gLevelResourceRoot;
        final MethodHandle gSrvStorageSource;
        final MethodHandle mStorageGetLevelPath;
        final MethodHandle gStorageLevelDirectory;
        final MethodHandle gLevelDirPath;
        final MethodHandle mLevelDirPath;
        final MethodHandle mSrvPlayerList;
        final MethodHandle mSrvGetCommands;
        final MethodHandle mSrvCreateCmdSource;
        final MethodHandle mCssWithSuppressed;
        final MethodHandle mCssGetEntity;
        final MethodHandle mCmdPerformPrefixed;
        final MethodHandle mLoopIsSameThread;
        final MethodHandle mPlGetPlayers;
        final MethodHandle mLevelDayTime;
        final MethodHandle mLevelSunAngle;
        final MethodHandle mLevelTimeOfDay;
        final MethodHandle mLevelRain;
        final MethodHandle mLevelThunder;
        final MethodHandle mLevelDimension;
        final MethodHandle mLevelSetBlock;
        final MethodHandle mLevelRemoveBlock;
        final MethodHandle mLevelGetBlockState;
        final MethodHandle mLevelGetEntity;
        final MethodHandle gLevelClientSide;
        final MethodHandle mRkLocation;
        final MethodHandle mChunkGetPos;
        final MethodHandle mChunkGetLevel;
        final MethodHandle mDamageSourceGetEntity;
        final MethodHandle gChunkPosX;
        final MethodHandle gChunkPosZ;

        // Entity, Player, ServerPlayer, Inventory, Menu, ItemStack, Item
        final MethodHandle mEntGetId;
        final MethodHandle mEntGetUuid;
        final MethodHandle mEntLevel;
        final MethodHandle mEntGetX;
        final MethodHandle mEntGetY;
        final MethodHandle mEntGetZ;
        final MethodHandle mEntGetEyeY;
        final MethodHandle mEntGetYRot;
        final MethodHandle mEntGetXRot;
        final MethodHandle mEntSetYRot;
        final MethodHandle mEntSetXRot;
        final MethodHandle mEntSetYHeadRot;
        final MethodHandle sEntYRotO;
        final MethodHandle sEntXRotO;
        final MethodHandle mEntSetDelta;
        final MethodHandle mEntShiftDown;
        final MethodHandle gEntNoCulling;
        final MethodHandle mEntGetBoundingBox;
        final MethodHandle mEntGetBoundingBoxForCulling;
        final MethodHandle gAabbMinX;
        final MethodHandle gAabbMinY;
        final MethodHandle gAabbMinZ;
        final MethodHandle gAabbMaxX;
        final MethodHandle gAabbMaxY;
        final MethodHandle gAabbMaxZ;
        final MethodHandle mBeGetBlockPos;
        final MethodHandle mPlayerGetAbilities;
        final MethodHandle sAbMayfly;
        final MethodHandle sAbFlying;
        final MethodHandle mAbSetFlySpeed;
        final MethodHandle gAbInstabuild;
        final MethodHandle mPlayerIsCreative;
        final MethodHandle mSpIsCreative;
        final MethodHandle mSpgmIsCreative;
        final MethodHandle mLivingHealth;
        final MethodHandle gMobEffectsNightVision;
        final MethodHandle gMobEffectsDarkness;
        final MethodHandle mEffectGetBlendFactor;
        final MethodHandle mLivingHasEffect;
        final MethodHandle mLivingGetEffect;
        final MethodHandle mLivingAddEffect;
        final MethodHandle mLivingRemoveEffect;
        final MethodHandle mEffectGetDuration;
        final MethodHandle mEffectCtor5;
        final MethodHandle mEffectCtor3;
        final MethodHandle gMobEffectRegistry;
        final MethodHandle mRegGetHolderById;
        final MethodHandle mRegGetHolderByRl;
        final MethodHandle mRegWrapAsHolder;
        final MethodHandle mHolderDirect;
        final MethodHandle mHolderUnwrapKey;
        final MethodHandle mStackGetEnchantments;
        final MethodHandle mEnchantmentsEntrySet;
        final MethodHandle mLivingMainHand;
        final MethodHandle mLivingOffhand;
        final MethodHandle mPlayerGetInv;
        final MethodHandle mPlayerDrop;
        final MethodHandle mPlayerGameProfile;
        final MethodHandle mProfileGetName;
        final MethodHandle gPlayerInvMenu;
        final MethodHandle gPlayerContainerMenu;
        final MethodHandle gSpGameMode;
        final MethodHandle mSpgmGameMode;
        final MethodHandle gSpgmLevel;
        final MethodHandle gSpgmPlayer;
        final MethodHandle mGameTypeId;
        final MethodHandle gInvSelected;
        final MethodHandle sInvSelected;
        final MethodHandle mInvGetItem;
        final MethodHandle mInvSetItem;
        final MethodHandle mInvSize;
        final MethodHandle mMenuGetCarried;
        final MethodHandle mMenuSetCarried;
        final MethodHandle mMenuBroadcast;
        final MethodHandle mMenuStillValid;
        final MethodHandle gSgplPlayer;
        final MethodHandle mPktCustomPayload;
        final MethodHandle mCustomPayloadType;
        final MethodHandle mCustomPayloadTypeId;
        final MethodHandle mDiscardedPayloadData;
        final MethodHandle gStackEmpty;
        final MethodHandle cItemStack;
        final MethodHandle mStackEmpty;
        final MethodHandle mStackGetItem;
        final MethodHandle mStackGetCount;
        final MethodHandle mStackMaxSize;
        final MethodHandle mStackSetCount;
        final MethodHandle mStackPatch;
        final MethodHandle mPatchEmpty;
        final MethodHandle mItemDefaultStack;

        // Blocks, BlockPos, HitResult, UseOnContext, Registries, ResourceLocation
        final MethodHandle cBlockPos;
        final MethodHandle mPosAsLong;
        final MethodHandle mHitPos;
        final MethodHandle mHitDir;
        final MethodHandle mDir3d;
        final MethodHandle mUocPos;
        final MethodHandle mUocPlayer;
        final MethodHandle mUocHand;
        final MethodHandle mUocLevel;
        final MethodHandle mUocClickedFace;
        final MethodHandle gRegBlock;
        final MethodHandle gRegItem;
        final MethodHandle mRegContains;
        final MethodHandle mRegGet;
        final MethodHandle mRegGetKey;
        final MethodHandle mIdMapById;
        final MethodHandle mRlTryParse;
        final MethodHandle mBlockDefaultState;
        final MethodHandle mBlockStateDef;
        final MethodHandle mBlockStateById;
        final MethodHandle mStateGetBlock;
        final MethodHandle mStateDefPossible;

        // Chunk ingest, lighting, containers, components, and sound handles (all via SymbolTable).
        final Class<?> clsChunkAccess;
        final Class<?> clsSingleValuePalette;
        final Class<?> clsLinearPalette;
        final Class<?> clsHashMapPalette;
        final Class<?> clsGlobalPalette;
        final Class<?> clsContainer;
        final Class<?> clsWorldlyContainer;
        final Class<?> clsDataComponentPatch;
        final MethodHandle gLrLevel;
        final MethodHandle mLevelGetChunkSource;
        final MethodHandle mChunkSourceGetChunkNow;
        final MethodHandle mLevelGetLightEngine;
        final MethodHandle mLightGetLayerListener;
        final MethodHandle mLayerLightGetDataLayer;
        final MethodHandle mLayerLightGetLightValue;
        final MethodHandle mSectionPosOf3;
        final MethodHandle gLightLayerSky;
        final MethodHandle gLightLayerBlock;
        final MethodHandle mChunkGetSections;
        final MethodHandle mChunkIsLightCorrect;
        final MethodHandle mHeightMinSection;
        final MethodHandle mHeightMinBuildHeight;
        final MethodHandle mHeightPairA;
        final MethodHandle mHeightPairB;
        final MethodHandle mSectionHasOnlyAir;
        final MethodHandle mSectionGetStates;
        final MethodHandle mSectionGetBiomes;
        final Class<?> clsPalettedContainer;
        final MethodHandle mPalRoGet;
        final MethodHandle mHolderValue;
        final MethodHandle mLevelRegistryAccess;
        final MethodHandle mRegAccessRegistry;
        final MethodHandle gRegistriesBiome;
        final MethodHandle mIdMapSize;
        final MethodHandle mMcGetBlockColors;
        final MethodHandle gPcData;
        final MethodHandle mPcDataStorage;
        final MethodHandle mPcDataPalette;
        final MethodHandle mBitStorageGetBits;
        final MethodHandle mBitStorageGetRaw;
        final MethodHandle mPaletteGetSize;
        final MethodHandle mPaletteValueFor;
        final MethodHandle gSinglePaletteValue;
        final MethodHandle gLinearPaletteValues;
        final MethodHandle gLinearPaletteSize;
        final MethodHandle mHashMapPaletteEntries;
        final MethodHandle gDataLayerData;
        final MethodHandle gDataLayerDefaultValue;
        final MethodHandle mDataLayerGetData;
        final MethodHandle mDataLayerIsEmpty;
        final MethodHandle mDataLayerIsHomogenous;
        final MethodHandle mDataLayerGet;
        final MethodHandle gBlockStateRegistry;
        final MethodHandle mIdMapGetId;
        final MethodHandle mIdMapperSize;
        final MethodHandle mIdMapperById;
        final MethodHandle mLevelHasChunk;
        final MethodHandle mChunkGetBlockEntities;
        final MethodHandle gRegSoundEvent;
        final MethodHandle gRegDataComponentType;
        final MethodHandle gPatchEmpty;
        final MethodHandle mStackApplyPatch;
        final MethodHandle mStackSame;
        final MethodHandle mHopperGetContainerAt;
        final MethodHandle mLevelGetBlockEntity;
        final MethodHandle mLevelUpdateNeighbourSignal;
        final MethodHandle mDirFrom3d;
        final MethodHandle mContGetSize;
        final MethodHandle mContGetItem;
        final MethodHandle mContSetItem;
        final MethodHandle mContRemoveItem;
        final MethodHandle mContCanPlace;
        final MethodHandle mContMaxStackStack;
        final MethodHandle mContSetChanged;
        final MethodHandle mWContSlotsForFace;
        final MethodHandle mWContCanPlace;
        final MethodHandle mWContCanTake;
        final MethodHandle mMcSoundManager;
        final MethodHandle mSoundMgrPlay;
        final MethodHandle mSoundMgrStopInst;
        final MethodHandle mSoundMgrStopAll;
        final MethodHandle mSimpleSoundForUi;
        final MethodHandle cSimpleSoundPos;
        final MethodHandle mRandomCreateThreadSafe;
        final Object[] soundSourceValues;

        /** Binds the title-screen {@code Mods} button, or returns {@code null} when this table lacks it. */
        private static TitleModsButton.Handles bindTitleMods(MinecraftAdapter21 a, ClassLoader cl, SymbolTable s) {
            if (s.findClass(MOJANG_BUTTON) == null) {
                return null;
            }
            TitleModsButton.Handles t = new TitleModsButton.Handles();
            t.widget = a.resolveClass(cl, s, MOJANG_ABSTRACT_WIDGET);
            t.onPress = a.resolveClass(cl, s, MOJANG_BUTTON + "$OnPress");
            t.children = adapt(a.bindMethod(cl, s, MOJANG_SCREEN, "children", "()Ljava/util/List;", false), MT_O_O);
            t.add = adapt(a.bindMethod(cl, s, MOJANG_SCREEN, "addRenderableWidget", "(L" + MOJANG_GUI_EVENT_LISTENER + ";)L" + MOJANG_GUI_EVENT_LISTENER + ";", false), MT_O_OO);
            t.clearFocus = adapt(a.bindMethod(cl, s, MOJANG_SCREEN, "clearFocus", "()V", false), MT_V_O);
            t.x = adapt(a.bindMethod(cl, s, MOJANG_ABSTRACT_WIDGET, "getX", "()I", false), MT_I_O);
            t.y = adapt(a.bindMethod(cl, s, MOJANG_ABSTRACT_WIDGET, "getY", "()I", false), MT_I_O);
            t.width = adapt(a.bindMethod(cl, s, MOJANG_ABSTRACT_WIDGET, "getWidth", "()I", false), MT_I_O);
            t.height = adapt(a.bindMethod(cl, s, MOJANG_ABSTRACT_WIDGET, "getHeight", "()I", false), MT_I_O);
            t.literal = adapt(a.bindMethod(cl, s, "net/minecraft/network/chat/Component", "literal", "(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;", true), MT_O_O);
            t.builder = adapt(a.bindMethod(cl, s, MOJANG_BUTTON, "builder", "(Lnet/minecraft/network/chat/Component;L" + MOJANG_BUTTON + "$OnPress;)L" + MOJANG_BUTTON + "$Builder;", true), MT_O_OO);
            t.bounds = adapt(a.bindMethod(cl, s, MOJANG_BUTTON + "$Builder", "bounds", "(IIII)L" + MOJANG_BUTTON + "$Builder;", false), MT_O_OIIII);
            t.build = adapt(a.bindMethod(cl, s, MOJANG_BUTTON + "$Builder", "build", "()L" + MOJANG_BUTTON + ";", false), MT_O_O);
            return t.complete() ? t : null;
        }

        Handles(ClassLoader cl, SymbolTable s, MinecraftAdapter21 a) {
            this.loader = cl;
            this.symbols = s;

            clsGameRenderer = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER);
            clsClientLevel = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_CLIENT_LEVEL);
            clsServerLevel = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_SERVER_LEVEL);
            clsChunkPos = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_CHUNK_POS);
            clsEntity = a.resolveClass(cl, s, MOJANG_ENTITY);
            clsLivingEntity = a.resolveClass(cl, s, MOJANG_LIVING_ENTITY);
            clsCommandSourceStack = a.resolveClass(cl, s, MOJANG_COMMAND_SOURCE_STACK);
            clsBlockEntity = a.resolveClass(cl, s, MOJANG_BLOCK_ENTITY);

            gMcLevelRenderer = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "levelRenderer", false);
            gMcGameRenderer = adapt(a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "gameRenderer", false), MT_O_O);
            gMcMouse = adapt(a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "mouseHandler", false), MT_O_O);
            gMcKeyboard = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "keyboardHandler", false);
            gMcOptions = adapt(a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "options", false), MT_O_O);
            gMcLevel = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "level", false);
            gMcPlayer = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "player", false);
            gMcScreen = adapt(a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "screen", false), MT_O_O);
            mMcSetScreen = s.findMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "setScreen", "(L" + MOJANG_SCREEN + ";)V") != null
                ? a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "setScreen", "(L" + MOJANG_SCREEN + ";)V", false)
                : null;
            clsReceivingLevelScreen = s.findClass(WorldLoadAccel.MOJANG_RECEIVING_LEVEL_SCREEN) != null
                ? a.resolveClass(cl, s, WorldLoadAccel.MOJANG_RECEIVING_LEVEL_SCREEN) : null;
            clsSelectWorldScreen = s.findClass(WorldLoadAccel.MOJANG_SELECT_WORLD_SCREEN) != null
                ? a.resolveClass(cl, s, WorldLoadAccel.MOJANG_SELECT_WORLD_SCREEN) : null;
            clsTitleScreen = s.findClass(WorldLoadAccel.MOJANG_TITLE_SCREEN) != null
                ? a.resolveClass(cl, s, WorldLoadAccel.MOJANG_TITLE_SCREEN) : null;
            titleMods = bindTitleMods(a, cl, s);
            clsAbstractContainerScreen = a.resolveClass(cl, s, "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen");
            clsCreativeModeInventoryScreen = s.findClass(MOJANG_CREATIVE_SCREEN) != null
                ? a.resolveClass(cl, s, MOJANG_CREATIVE_SCREEN) : null;
            gCreativeSearchBox = (clsCreativeModeInventoryScreen != null
                && s.findField(MOJANG_CREATIVE_SCREEN, "searchBox") != null)
                ? adapt(a.bindFieldGetter(cl, s, MOJANG_CREATIVE_SCREEN, "searchBox", false), MT_O_O) : null;
            mEditBoxIsVisible = s.findMethod(MOJANG_EDIT_BOX, "isVisible", "()Z") != null
                ? adapt(a.bindMethod(cl, s, MOJANG_EDIT_BOX, "isVisible", "()Z", false), MT_Z_O) : null;
            MethodHandle ebFoc = s.findMethod(MOJANG_EDIT_BOX, "isFocused", "()Z") != null
                ? adapt(a.bindMethod(cl, s, MOJANG_EDIT_BOX, "isFocused", "()Z", false), MT_Z_O) : null;
            if (ebFoc == null && s.findMethod(MOJANG_ABSTRACT_WIDGET, "isFocused", "()Z") != null) {
                ebFoc = adapt(a.bindMethod(cl, s, MOJANG_ABSTRACT_WIDGET, "isFocused", "()Z", false), MT_Z_O);
            }
            mEditBoxIsFocused = ebFoc;
            String getFocDesc = "()L" + MOJANG_GUI_EVENT_LISTENER + ";";
            MethodHandle scrFoc = s.findMethod(MOJANG_ABSTRACT_CONTAINER_EVENT_HANDLER, "getFocused", getFocDesc) != null
                ? adapt(a.bindMethod(cl, s, MOJANG_ABSTRACT_CONTAINER_EVENT_HANDLER, "getFocused", getFocDesc, false), MT_O_O) : null;
            if (scrFoc == null && s.findMethod(MOJANG_SCREEN, "getFocused", getFocDesc) != null) {
                scrFoc = adapt(a.bindMethod(cl, s, MOJANG_SCREEN, "getFocused", getFocDesc, false), MT_O_O);
            }
            mScreenGetFocused = scrFoc;
            mGfxFlush = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GUI_GRAPHICS, "flush", "()V", false);
            mScreenIsPause = s.findMethod(MOJANG_SCREEN, "isPauseScreen", "()Z") != null
                ? adapt(a.bindMethod(cl, s, MOJANG_SCREEN, "isPauseScreen", "()Z", false), MT_Z_O)
                : null;
            gMcOverlay = adapt(a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "overlay", false), MT_O_O);
            mMcGetOverlay = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getOverlay",
                "()Lnet/minecraft/client/gui/screens/Overlay;", false), MT_O_O);
            mMcMainRt = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getMainRenderTarget",
                "()L" + Mc21PatchPlan.MOJANG_RENDER_TARGET + ";", false), MT_O_O);
            mMcWindow = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getWindow",
                "()L" + Mc21PatchPlan.MOJANG_WINDOW + ";", false), MT_O_O);
            mMcStop = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "stop", "()V", false);
            mMcStartAttack = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "startAttack", "()Z", false);
            mMcStartUse = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "startUseItem", "()V", false);
            mMcGetConnection = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getConnection",
                "()L" + MOJANG_CLIENT_PACKET_LISTENER + ";", false);
            mConnSendCommand = a.bindMethod(cl, s, MOJANG_CLIENT_PACKET_LISTENER, "sendCommand",
                "(Ljava/lang/String;)V", false);
            mConnSendChat = a.bindMethod(cl, s, MOJANG_CLIENT_PACKET_LISTENER, "sendChat",
                "(Ljava/lang/String;)V", false);
            mMcSingleplayer = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getSingleplayerServer",
                "()Lnet/minecraft/client/server/IntegratedServer;", false);
            mMcTextureManager = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getTextureManager",
                "()L" + MOJANG_TEXTURE_MANAGER + ";", false), MT_O_O);
            mMcGetModelManager = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getModelManager",
                "()L" + Mc21PatchPlan.MOJANG_MODEL_MANAGER + ";", false), MT_O_O);
            mMcTimer = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getTimer",
                "()L" + Mc21PatchPlan.MOJANG_DELTA_TRACKER + ";", false);

            gRtWidth = adapt(a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_RENDER_TARGET, "width", false), MT_I_O);
            gRtHeight = adapt(a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_RENDER_TARGET, "height", false), MT_I_O);
            gRtFboId = adapt(a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_RENDER_TARGET, "frameBufferId", false), MT_I_O);
            mRtColorTex = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_RENDER_TARGET, "getColorTextureId", "()I", false), MT_I_O);
            mRtDepthTex = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_RENDER_TARGET, "getDepthTextureId", "()I", false), MT_I_O);

            mWinHandle = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getWindow", "()J", false), MT_J_O);
            mWinWidth = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getWidth", "()I", false), MT_I_O);
            mWinHeight = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getHeight", "()I", false), MT_I_O);
            mWinScreenWidth = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getScreenWidth", "()I", false), MT_I_O);
            mWinScreenHeight = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getScreenHeight", "()I", false), MT_I_O);
            mWinGuiScale = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_WINDOW, "getGuiScale", "()D", false), MT_D_O);

            mMouseGrabbed = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "isMouseGrabbed", "()Z", false), MT_Z_O);
            mMouseGrab = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "grabMouse", "()V", false);
            mMouseRelease = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "releaseMouse", "()V", false);
            mMouseSetIgnoreFirstMove = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MOUSE_HANDLER,
                "setIgnoreFirstMove", "()V", false);
            gOptHideGui = adapt(a.bindFieldGetter(cl, s, MOJANG_OPTIONS, "hideGui", false), MT_Z_O);
            MethodHandle optGammaM = a.bindMethod(cl, s, MOJANG_OPTIONS, "gamma",
                "()L" + MOJANG_OPTION_INSTANCE + ";", false);
            mOptGamma = adapt(optGammaM != null
                ? optGammaM
                : a.bindFieldGetter(cl, s, MOJANG_OPTIONS, "gamma", false), MT_O_O);
            mOptInstanceGet = adapt(a.bindMethod(cl, s, MOJANG_OPTION_INSTANCE, "get",
                "()Ljava/lang/Object;", false), MT_O_O);
            mOptEffectiveRenderDistance = adapt(a.bindMethod(cl, s, MOJANG_OPTIONS,
                "getEffectiveRenderDistance", "()I", false), MT_I_O);
            mClientLevelSkyFlashTime = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CLIENT_LEVEL,
                "getSkyFlashTime", "()I", false), MT_I_O);
            for (int i = 0; i < MOVEMENT_KEY_FIELDS.length; i++) {
                movementKeyGetters[i] = a.bindFieldGetter(cl, s, MOJANG_OPTIONS, MOVEMENT_KEY_FIELDS[i], false);
            }
            mKeySetDown = a.bindMethod(cl, s, MOJANG_KEY_MAPPING, "setDown", "(Z)V", false);
            mKbKeyPress = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_KEYBOARD_HANDLER, "keyPress", "(JIIII)V", false);

            mGrMainCamera = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER, "getMainCamera",
                "()L" + Mc21PatchPlan.MOJANG_CAMERA + ";", false);
            mGrPick = s.findMethod(Mc21PatchPlan.MOJANG_GAME_RENDERER, "pick", "(F)V") != null
                ? a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER, "pick", "(F)V", false)
                : null;
            mGrLightTexture = adapt(a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER, "lightTexture",
                "()L" + Mc21PatchPlan.MOJANG_LIGHT_TEXTURE + ";", false), MT_O_O);
            mGrDepthFar = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER, "getDepthFar", "()F", false);
            mGrRenderDistance = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER, "getRenderDistance", "()F", false);
            mGrNightVisionScale = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_GAME_RENDERER, "getNightVisionScale",
                "(L" + MOJANG_LIVING_ENTITY + ";F)F", true);
            mLrSetSectionDirty = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "setSectionDirty", "(III)V", false);
            mLrSetSectionDirtyNeighbors = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL_RENDERER,
                "setSectionDirtyWithNeighbors", "(III)V", false);

            mTmGetTexture = adapt(a.bindMethod(cl, s, MOJANG_TEXTURE_MANAGER, "getTexture",
                "(L" + MOJANG_RESOURCE_LOCATION + ";)L" + MOJANG_ABSTRACT_TEXTURE + ";", false), MT_O_OO);
            mTexGetId = adapt(a.bindMethod(cl, s, MOJANG_ABSTRACT_TEXTURE, "getId", "()I", false), MT_I_O);
            gAtlasLocationBlocks = adapt(a.bindFieldGetter(cl, s, MOJANG_TEXTURE_ATLAS, "LOCATION_BLOCKS", true), MT_O_);
            gLtDynamicTex = adapt(a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, "lightTexture", false), MT_O_O);
            gLtTexLoc = adapt(a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, "lightTextureLocation", false), MT_O_O);
            MethodHandle ltUpdate = s.findField(Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, "updateLightTexture") != null
                ? a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, "updateLightTexture", false)
                : null;
            if (ltUpdate == null) {
                Class<?> ltCls = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_LIGHT_TEXTURE);
                if (ltCls != null) {
                    ltUpdate = findUniqueFieldGetterByType(a.lookup, ltCls, boolean.class, false);
                }
            }
            gLtUpdateNeeded = adapt(ltUpdate, MT_Z_O);

            mCamPos = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "getPosition", "()L" + MOJANG_VEC3 + ";", false);
            mCamXRot = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "getXRot", "()F", false);
            mCamYRot = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "getYRot", "()F", false);
            mCamSetPos = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "setPosition", "(DDD)V", false);
            mCamSetRot = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "setRotation", "(FF)V", false);
            mCamFluidInCamera = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CAMERA, "getFluidInCamera",
                "()L" + MOJANG_FOG_TYPE + ";", false);
            gVecX = a.bindFieldGetter(cl, s, MOJANG_VEC3, "x", false);
            gVecY = a.bindFieldGetter(cl, s, MOJANG_VEC3, "y", false);
            gVecZ = a.bindFieldGetter(cl, s, MOJANG_VEC3, "z", false);
            mDeltaPartial = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_DELTA_TRACKER,
                "getGameTimeDeltaPartialTick", "(Z)F", false);

            gFogRed = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogRed", true);
            gFogGreen = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogGreen", true);
            gFogBlue = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogBlue", true);
            sFogRed = a.bindFieldSetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogRed", true);
            sFogGreen = a.bindFieldSetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogGreen", true);
            sFogBlue = a.bindFieldSetter(cl, s, Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogBlue", true);
            MethodHandle rsClear = a.bindMethod(cl, s, MOJANG_RENDER_SYSTEM, "clearColor", "(FFFF)V", true);
            mRsClearColor = rsClear != null ? rsClear
                : a.bindExternalStaticMethod(cl, MOJANG_RENDER_SYSTEM, "clearColor", "(FFFF)V");
            mRsGetShaderFogColor = adapt(a.bindMethod(cl, s, MOJANG_RENDER_SYSTEM, "getShaderFogColor", "()[F", true), MT_FA_);
            mRsGetShaderFogStart = adapt(a.bindMethod(cl, s, MOJANG_RENDER_SYSTEM, "getShaderFogStart", "()F", true), MT_F_);
            mRsGetShaderFogEnd = adapt(a.bindMethod(cl, s, MOJANG_RENDER_SYSTEM, "getShaderFogEnd", "()F", true), MT_F_);
            mClientLevelGetSkyColor = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_CLIENT_LEVEL, "getSkyColor",
                "(L" + MOJANG_VEC3 + ";F)L" + MOJANG_VEC3 + ";", false);

            mSrvOverworld = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "overworld",
                "()L" + Mc21PatchPlan.MOJANG_SERVER_LEVEL + ";", false);
            mSrvAllLevels = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getAllLevels",
                "()Ljava/lang/Iterable;", false);
            MethodHandle srvGetWp = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getWorldPath",
                "(L" + MOJANG_LEVEL_RESOURCE + ";)Ljava/nio/file/Path;", false);
            MethodHandle lrRoot = a.bindFieldGetter(cl, s, MOJANG_LEVEL_RESOURCE, "ROOT", true);
            MethodHandle srvStorage = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "storageSource", false);
            MethodHandle stGetLp = a.bindMethod(cl, s, MOJANG_LEVEL_STORAGE_ACCESS, "getLevelPath",
                "(L" + MOJANG_LEVEL_RESOURCE + ";)Ljava/nio/file/Path;", false);
            MethodHandle stLvlDir = a.bindFieldGetter(cl, s, MOJANG_LEVEL_STORAGE_ACCESS, "levelDirectory", false);
            MethodHandle ldPathField = a.bindFieldGetter(cl, s, MOJANG_LEVEL_DIRECTORY, "path", false);
            MethodHandle ldPathMethod = a.bindMethod(cl, s, MOJANG_LEVEL_DIRECTORY, "path", "()Ljava/nio/file/Path;", false);
            Class<?> srvCls = (srvGetWp == null || lrRoot == null || srvStorage == null)
                ? a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER)
                : null;
            Class<?> levelResCls = null;
            if (srvCls != null && (srvGetWp == null || lrRoot == null)) {
                Method wpMtd = findUniqueWorldPathMethod(srvCls);
                if (wpMtd != null) {
                    levelResCls = wpMtd.getParameterTypes()[0];
                    MethodHandle foundRoot = lrRoot != null ? lrRoot : findLevelResourceRootGetter(a.lookup, levelResCls, a);
                    if (foundRoot != null) {
                        if (srvGetWp == null) {
                            try {
                                wpMtd.setAccessible(true);
                                srvGetWp = a.lookup.unreflect(wpMtd);
                            } catch (ReflectiveOperationException | SecurityException e) {
                                a.logOnceInfo("MC21_WP_STRUCT_FAIL", "MinecraftServer.getWorldPath lookup failed: " + e.getMessage());
                            }
                        }
                        lrRoot = foundRoot;
                    }
                }
            }
            if (srvCls != null && srvGetWp == null && (srvStorage == null || stLvlDir == null || (ldPathField == null && ldPathMethod == null))) {
                Field[] chain = findUniqueStoragePathChain(srvCls);
                if (chain != null) {
                    try {
                        chain[0].setAccessible(true);
                        chain[1].setAccessible(true);
                        chain[2].setAccessible(true);
                        if (srvStorage == null) {
                            srvStorage = a.lookup.unreflectGetter(chain[0]);
                        }
                        if (stLvlDir == null) {
                            stLvlDir = a.lookup.unreflectGetter(chain[1]);
                        }
                        if (ldPathField == null) {
                            ldPathField = a.lookup.unreflectGetter(chain[2]);
                        }
                        if (stGetLp == null && levelResCls != null) {
                            Method lpMtd = findUniqueSingleArgMethod(chain[0].getType(), Path.class, levelResCls);
                            if (lpMtd != null) {
                                lpMtd.setAccessible(true);
                                stGetLp = a.lookup.unreflect(lpMtd);
                            }
                        }
                    } catch (ReflectiveOperationException | SecurityException e) {
                        a.logOnceInfo("MC21_STORAGE_STRUCT_FAIL", "MinecraftServer.storageSource lookup failed: " + e.getMessage());
                    }
                }
            }
            mSrvGetWorldPath = srvGetWp;
            gLevelResourceRoot = lrRoot;
            gSrvStorageSource = srvStorage;
            mStorageGetLevelPath = stGetLp;
            gStorageLevelDirectory = stLvlDir;
            gLevelDirPath = ldPathField;
            mLevelDirPath = ldPathMethod;
            mSrvPlayerList = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getPlayerList",
                "()L" + Mc21PatchPlan.MOJANG_PLAYER_LIST + ";", false);
            mSrvGetCommands = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getCommands",
                "()L" + Mc21PatchPlan.MOJANG_COMMANDS + ";", false);
            mSrvCreateCmdSource = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT_SERVER,
                "createCommandSourceStack", "()L" + MOJANG_COMMAND_SOURCE_STACK + ";", false);
            mCssWithSuppressed = a.bindMethod(cl, s, MOJANG_COMMAND_SOURCE_STACK, "withSuppressedOutput",
                "()L" + MOJANG_COMMAND_SOURCE_STACK + ";", false);
            mCssGetEntity = a.bindMethod(cl, s, MOJANG_COMMAND_SOURCE_STACK, "getEntity",
                "()L" + MOJANG_ENTITY + ";", false);
            mCmdPerformPrefixed = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_COMMANDS, "performPrefixedCommand",
                "(L" + MOJANG_COMMAND_SOURCE_STACK + ";Ljava/lang/String;)V", false);
            mLoopIsSameThread = a.bindMethod(cl, s, MOJANG_BLOCKABLE_EVENT_LOOP, "isSameThread", "()Z", false);
            mPlGetPlayers = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_PLAYER_LIST, "getPlayers",
                "()Ljava/util/List;", false);

            mLevelDayTime = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getDayTime", "()J", false);
            mLevelSunAngle = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getSunAngle", "(F)F", false);
            mLevelTimeOfDay = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getTimeOfDay", "(F)F", false);
            mLevelRain = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getRainLevel", "(F)F", false);
            mLevelThunder = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getThunderLevel", "(F)F", false);
            mLevelDimension = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "dimension",
                "()L" + MOJANG_RESOURCE_KEY + ";", false);
            mLevelSetBlock = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "setBlock",
                "(L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";L" + MOJANG_BLOCK_STATE + ";I)Z", false);
            mLevelRemoveBlock = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "removeBlock",
                "(L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";Z)Z", false);
            MethodHandle lvlGetBs = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getBlockState",
                "(L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";)L" + MOJANG_BLOCK_STATE + ";", false);
            if (lvlGetBs == null) {
                lvlGetBs = a.bindMethod(cl, s, "net/minecraft/world/level/BlockGetter", "getBlockState",
                    "(L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";)L" + MOJANG_BLOCK_STATE + ";", false);
            }
            if (lvlGetBs == null) {
                Class<?> clsBg = a.resolveClass(cl, s, "net/minecraft/world/level/BlockGetter");
                Class<?> clsLvl = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_LEVEL);
                Class<?> clsBp = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_BLOCK_POS);
                Class<?> clsBs = a.resolveClass(cl, s, MOJANG_BLOCK_STATE);
                if (clsBp != null && clsBs != null) {
                    if (clsBg != null) {
                        lvlGetBs = findUniquePublicMethod(a.lookup, clsBg, false, false, clsBs, null, clsBp);
                    }
                    if (lvlGetBs == null && clsLvl != null) {
                        lvlGetBs = findUniquePublicMethod(a.lookup, clsLvl, false, false, clsBs, null, clsBp);
                    }
                }
            }
            mLevelGetBlockState = lvlGetBs;
            MethodHandle lvlEnt = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getEntity",
                "(I)L" + MOJANG_ENTITY + ";", false);
            mLevelGetEntity = lvlEnt != null ? lvlEnt
                : a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_SERVER_LEVEL, "getEntity",
                    "(I)L" + MOJANG_ENTITY + ";", false);
            gLevelClientSide = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "isClientSide", false);
            mRkLocation = a.bindMethod(cl, s, MOJANG_RESOURCE_KEY, "location",
                "()L" + MOJANG_RESOURCE_LOCATION + ";", false);
            mChunkGetPos = a.bindMethod(cl, s, MOJANG_CHUNK_ACCESS, "getPos",
                "()L" + Mc21PatchPlan.MOJANG_CHUNK_POS + ";", false);
            mChunkGetLevel = a.bindMethod(cl, s, MOJANG_LEVEL_CHUNK, "getLevel",
                "()L" + Mc21PatchPlan.MOJANG_LEVEL + ";", false);
            mDamageSourceGetEntity = a.bindMethod(cl, s, MOJANG_DAMAGE_SOURCE, "getEntity",
                "()L" + MOJANG_ENTITY + ";", false);
            gChunkPosX = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_CHUNK_POS, "x", false);
            gChunkPosZ = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_CHUNK_POS, "z", false);

            mEntGetId = a.bindMethod(cl, s, MOJANG_ENTITY, "getId", "()I", false);
            mEntGetUuid = a.bindMethod(cl, s, MOJANG_ENTITY, "getUUID", "()Ljava/util/UUID;", false);
            mEntLevel = a.bindMethod(cl, s, MOJANG_ENTITY, "level", "()L" + Mc21PatchPlan.MOJANG_LEVEL + ";", false);
            mEntGetX = a.bindMethod(cl, s, MOJANG_ENTITY, "getX", "()D", false);
            mEntGetY = a.bindMethod(cl, s, MOJANG_ENTITY, "getY", "()D", false);
            mEntGetZ = a.bindMethod(cl, s, MOJANG_ENTITY, "getZ", "()D", false);
            mEntGetEyeY = a.bindMethod(cl, s, MOJANG_ENTITY, "getEyeY", "()D", false);
            mEntGetYRot = a.bindMethod(cl, s, MOJANG_ENTITY, "getYRot", "()F", false);
            mEntGetXRot = a.bindMethod(cl, s, MOJANG_ENTITY, "getXRot", "()F", false);
            mEntSetYRot = a.bindMethod(cl, s, MOJANG_ENTITY, "setYRot", "(F)V", false);
            mEntSetXRot = a.bindMethod(cl, s, MOJANG_ENTITY, "setXRot", "(F)V", false);
            mEntSetYHeadRot = a.bindMethod(cl, s, MOJANG_ENTITY, "setYHeadRot", "(F)V", false);
            sEntYRotO = s.findField(MOJANG_ENTITY, "yRotO") != null
                ? a.bindFieldSetter(cl, s, MOJANG_ENTITY, "yRotO", false)
                : null;
            sEntXRotO = s.findField(MOJANG_ENTITY, "xRotO") != null
                ? a.bindFieldSetter(cl, s, MOJANG_ENTITY, "xRotO", false)
                : null;
            mEntSetDelta = a.bindMethod(cl, s, MOJANG_ENTITY, "setDeltaMovement", "(DDD)V", false);
            mEntShiftDown = a.bindMethod(cl, s, MOJANG_ENTITY, "isShiftKeyDown", "()Z", false);
            gEntNoCulling = adapt(a.bindFieldGetter(cl, s, MOJANG_ENTITY, "noCulling", false), MT_Z_O);
            mEntGetBoundingBox = adapt(a.bindMethod(cl, s, MOJANG_ENTITY, "getBoundingBox",
                "()L" + MOJANG_AABB + ";", false), MT_O_O);
            mEntGetBoundingBoxForCulling = adapt(a.bindMethod(cl, s, MOJANG_ENTITY, "getBoundingBoxForCulling",
                "()L" + MOJANG_AABB + ";", false), MT_O_O);
            gAabbMinX = adapt(a.bindFieldGetter(cl, s, MOJANG_AABB, "minX", false), MT_D_O);
            gAabbMinY = adapt(a.bindFieldGetter(cl, s, MOJANG_AABB, "minY", false), MT_D_O);
            gAabbMinZ = adapt(a.bindFieldGetter(cl, s, MOJANG_AABB, "minZ", false), MT_D_O);
            gAabbMaxX = adapt(a.bindFieldGetter(cl, s, MOJANG_AABB, "maxX", false), MT_D_O);
            gAabbMaxY = adapt(a.bindFieldGetter(cl, s, MOJANG_AABB, "maxY", false), MT_D_O);
            gAabbMaxZ = adapt(a.bindFieldGetter(cl, s, MOJANG_AABB, "maxZ", false), MT_D_O);
            mBeGetBlockPos = adapt(a.bindMethod(cl, s, MOJANG_BLOCK_ENTITY, "getBlockPos",
                "()L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";", false), MT_O_O);
            mPlayerGetAbilities = a.bindMethod(cl, s, MOJANG_PLAYER, "getAbilities",
                "()L" + MOJANG_ABILITIES + ";", false);
            sAbMayfly = a.bindFieldSetter(cl, s, MOJANG_ABILITIES, "mayfly", false);
            sAbFlying = a.bindFieldSetter(cl, s, MOJANG_ABILITIES, "flying", false);
            mAbSetFlySpeed = a.bindMethod(cl, s, MOJANG_ABILITIES, "setFlyingSpeed", "(F)V", false);
            gAbInstabuild = a.bindFieldGetter(cl, s, MOJANG_ABILITIES, "instabuild", false);
            mPlayerIsCreative = a.bindMethod(cl, s, MOJANG_PLAYER, "isCreative", "()Z", false);
            mSpIsCreative = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER, "isCreative", "()Z", false);
            mSpgmIsCreative = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "isCreative", "()Z", false);

            mLivingHealth = a.bindMethod(cl, s, MOJANG_LIVING_ENTITY, "getHealth", "()F", false);
            gMobEffectsNightVision = a.bindFieldGetter(cl, s, MOJANG_MOB_EFFECTS, "NIGHT_VISION", true);
            gMobEffectsDarkness = adapt(a.bindFieldGetter(cl, s, MOJANG_MOB_EFFECTS, "DARKNESS", true), MT_O_);
            mEffectGetBlendFactor = adapt(a.bindMethod(cl, s, MOJANG_MOB_EFFECT_INSTANCE, "getBlendFactor",
                "(L" + MOJANG_LIVING_ENTITY + ";F)F", false), MT_F_OOF);
            mLivingHasEffect = a.bindMethod(cl, s, MOJANG_LIVING_ENTITY, "hasEffect",
                "(L" + MOJANG_HOLDER + ";)Z", false);
            Class<?> resolvedHolder = a.resolveClass(cl, s, MOJANG_HOLDER);
            if (resolvedHolder == null && mLivingHasEffect != null && mLivingHasEffect.type().parameterCount() == 2) {
                resolvedHolder = mLivingHasEffect.type().parameterType(1);
            }
            if (resolvedHolder == null && gMobEffectsNightVision != null) {
                Class<?> rtCls = gMobEffectsNightVision.type().returnType();
                if (rtCls != Object.class && !rtCls.isPrimitive()) {
                    resolvedHolder = rtCls;
                }
            }
            clsHolder = resolvedHolder;
            Class<?> clsMei = a.resolveClass(cl, s, MOJANG_MOB_EFFECT_INSTANCE);
            Class<?> clsReg = a.resolveClass(cl, s, MOJANG_REGISTRY);
            mLivingGetEffect = a.bindMethod(cl, s, MOJANG_LIVING_ENTITY, "getEffect",
                "(L" + MOJANG_HOLDER + ";)L" + MOJANG_MOB_EFFECT_INSTANCE + ";", false);
            MethodHandle addEff = a.bindMethod(cl, s, MOJANG_LIVING_ENTITY, "addEffect",
                "(L" + MOJANG_MOB_EFFECT_INSTANCE + ";)Z", false);
            if (addEff == null && clsLivingEntity != null && clsMei != null) {
                addEff = findUniquePublicMethod(a.lookup, clsLivingEntity, false, true, boolean.class, null, clsMei);
                if (addEff == null) {
                    addEff = findUniquePublicMethod(a.lookup, clsLivingEntity, false, false, boolean.class, null, clsMei);
                }
            }
            mLivingAddEffect = addEff;
            MethodHandle remEff = a.bindMethod(cl, s, MOJANG_LIVING_ENTITY, "removeEffect",
                "(L" + MOJANG_HOLDER + ";)Z", false);
            if (remEff == null && clsLivingEntity != null && resolvedHolder != null) {
                SymbolTable.Entry hasEnt = s.findMethod(MOJANG_LIVING_ENTITY, "hasEffect",
                    "(L" + MOJANG_HOLDER + ";)Z");
                String excludeName = hasEnt != null ? hasEnt.name() : null;
                remEff = findUniquePublicMethod(
                    a.lookup, clsLivingEntity, false, false, boolean.class, excludeName, resolvedHolder);
            }
            mLivingRemoveEffect = remEff;
            mEffectGetDuration = a.bindMethod(cl, s, MOJANG_MOB_EFFECT_INSTANCE, "getDuration", "()I", false);
            MethodHandle ctor5 = a.bindMethod(cl, s, MOJANG_MOB_EFFECT_INSTANCE, "<init>",
                "(L" + MOJANG_HOLDER + ";IIZZ)V", false);
            if (ctor5 == null && clsMei != null && resolvedHolder != null) {
                ctor5 = findPublicCtor(a.lookup, clsMei, resolvedHolder, int.class, int.class, boolean.class, boolean.class);
            }
            mEffectCtor5 = ctor5;
            MethodHandle ctor3 = a.bindMethod(cl, s, MOJANG_MOB_EFFECT_INSTANCE, "<init>",
                "(L" + MOJANG_HOLDER + ";II)V", false);
            if (ctor3 == null && clsMei != null && resolvedHolder != null) {
                ctor3 = findPublicCtor(a.lookup, clsMei, resolvedHolder, int.class, int.class);
            }
            mEffectCtor3 = ctor3;
            gMobEffectRegistry = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "MOB_EFFECT", true);
            MethodHandle getHolderById = a.bindMethod(cl, s, MOJANG_REGISTRY, "getHolder", "(I)Ljava/util/Optional;", false);
            if (getHolderById == null && clsReg != null) {
                getHolderById = findUniquePublicMethod(a.lookup, clsReg, false, false, Optional.class, null, int.class);
            }
            mRegGetHolderById = getHolderById;
            mRegGetHolderByRl = a.bindMethod(cl, s, MOJANG_REGISTRY, "getHolder",
                "(L" + MOJANG_RESOURCE_LOCATION + ";)Ljava/util/Optional;", false);
            MethodHandle wrapHolder = a.bindMethod(cl, s, MOJANG_REGISTRY, "wrapAsHolder",
                "(Ljava/lang/Object;)L" + MOJANG_HOLDER + ";", false);
            if (wrapHolder == null && clsReg != null && resolvedHolder != null) {
                wrapHolder = findUniquePublicMethod(a.lookup, clsReg, false, false, resolvedHolder, null, Object.class);
            }
            mRegWrapAsHolder = wrapHolder;
            MethodHandle holderDir = a.bindMethod(cl, s, MOJANG_HOLDER, "direct",
                "(Ljava/lang/Object;)L" + MOJANG_HOLDER + ";", true);
            if (holderDir == null && resolvedHolder != null) {
                holderDir = findUniquePublicMethod(a.lookup, resolvedHolder, true, false, resolvedHolder, null, Object.class);
            }
            mHolderDirect = holderDir;
            mHolderUnwrapKey = a.bindMethod(cl, s, MOJANG_HOLDER, "unwrapKey", "()Ljava/util/Optional;", false);
            mStackGetEnchantments = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "getEnchantments",
                "()L" + MOJANG_ITEM_ENCHANTMENTS + ";", false);
            mEnchantmentsEntrySet = a.bindMethod(cl, s, MOJANG_ITEM_ENCHANTMENTS, "entrySet",
                "()Ljava/util/Set;", false);
            mLivingMainHand = a.bindMethod(cl, s, MOJANG_LIVING_ENTITY, "getMainHandItem",
                "()L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);
            mLivingOffhand = a.bindMethod(cl, s, MOJANG_LIVING_ENTITY, "getOffhandItem",
                "()L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);

            mPlayerGetInv = a.bindMethod(cl, s, MOJANG_PLAYER, "getInventory",
                "()L" + MOJANG_INVENTORY + ";", false);
            mPlayerDrop = a.bindMethod(cl, s, MOJANG_PLAYER, "drop",
                "(L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";Z)L" + MOJANG_ITEM_ENTITY + ";", false);
            mPlayerGameProfile = a.bindMethod(cl, s, MOJANG_PLAYER, "getGameProfile",
                "()L" + GAME_PROFILE_INTERNAL + ";", false);
            MethodHandle profName = null;
            if (mPlayerGameProfile != null) {
                Class<?> ret = mPlayerGameProfile.type().returnType();
                if (ret != void.class && !ret.isPrimitive()) {
                    profName = a.bindExternalVirtualMethod(cl, ret.getName().replace('.', '/'), "getName", "()Ljava/lang/String;");
                }
            }
            mProfileGetName = profName != null ? profName
                : a.bindExternalVirtualMethod(cl, GAME_PROFILE_INTERNAL, "getName", "()Ljava/lang/String;");
            gPlayerInvMenu = a.bindFieldGetter(cl, s, MOJANG_PLAYER, "inventoryMenu", false);
            gPlayerContainerMenu = a.bindFieldGetter(cl, s, MOJANG_PLAYER, "containerMenu", false);
            gSpGameMode = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER, "gameMode", false);
            mSpgmGameMode = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "getGameModeForPlayer",
                "()L" + MOJANG_GAME_TYPE + ";", false);
            gSpgmLevel = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "level", false);
            gSpgmPlayer = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "player", false);
            mGameTypeId = a.bindMethod(cl, s, MOJANG_GAME_TYPE, "getId", "()I", false);

            gInvSelected = a.bindFieldGetter(cl, s, MOJANG_INVENTORY, "selected", false);
            sInvSelected = a.bindFieldSetter(cl, s, MOJANG_INVENTORY, "selected", false);
            mInvGetItem = a.bindMethod(cl, s, MOJANG_INVENTORY, "getItem",
                "(I)L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);
            mInvSetItem = a.bindMethod(cl, s, MOJANG_INVENTORY, "setItem",
                "(IL" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";)V", false);
            mInvSize = a.bindMethod(cl, s, MOJANG_INVENTORY, "getContainerSize", "()I", false);

            mMenuGetCarried = a.bindMethod(cl, s, MOJANG_ABSTRACT_MENU, "getCarried",
                "()L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);
            mMenuSetCarried = a.bindMethod(cl, s, MOJANG_ABSTRACT_MENU, "setCarried",
                "(L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";)V", false);
            mMenuBroadcast = a.bindMethod(cl, s, MOJANG_ABSTRACT_MENU, "broadcastChanges", "()V", false);
            mMenuStillValid = a.bindMethod(cl, s, MOJANG_ABSTRACT_MENU, "stillValid",
                "(L" + MOJANG_PLAYER + ";)Z", false);
            gSgplPlayer = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_SERVER_GAME_PACKET_LISTENER, "player", false);
            String clsCpp = "net/minecraft/network/protocol/common/custom/CustomPacketPayload";
            mPktCustomPayload = a.bindMethod(cl, s,
                "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", "payload",
                "()L" + clsCpp + ";", false);
            mCustomPayloadType = a.bindMethod(cl, s, clsCpp, "type", "()L" + clsCpp + "$Type;", false);
            mCustomPayloadTypeId = a.bindMethod(cl, s, clsCpp + "$Type", "id",
                "()L" + MOJANG_RESOURCE_LOCATION + ";", false);
            MethodHandle discData = a.bindMethod(cl, s,
                "net/minecraft/network/protocol/common/custom/DiscardedPayload", "data",
                "()[B", false);
            mDiscardedPayloadData = discData;

            gStackEmpty = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "EMPTY", true);
            cItemStack = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "<init>",
                "(L" + MOJANG_ITEM_LIKE + ";I)V", false);
            mStackEmpty = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "isEmpty", "()Z", false);
            mStackGetItem = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "getItem",
                "()L" + MOJANG_ITEM + ";", false);
            mStackGetCount = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "getCount", "()I", false);
            mStackMaxSize = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "getMaxStackSize", "()I", false);
            mStackSetCount = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "setCount", "(I)V", false);
            mStackPatch = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "getComponentsPatch",
                "()L" + MOJANG_DATA_COMPONENT_PATCH + ";", false);
            mPatchEmpty = a.bindMethod(cl, s, MOJANG_DATA_COMPONENT_PATCH, "isEmpty", "()Z", false);
            mItemDefaultStack = a.bindMethod(cl, s, MOJANG_ITEM, "getDefaultInstance",
                "()L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);

            cBlockPos = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_BLOCK_POS, "<init>", "(III)V", false);
            mPosAsLong = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_BLOCK_POS, "asLong", "()J", false);
            mHitPos = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_BLOCK_HIT_RESULT, "getBlockPos",
                "()L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";", false);
            mHitDir = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_BLOCK_HIT_RESULT, "getDirection",
                "()L" + MOJANG_DIRECTION + ";", false);
            mDir3d = a.bindMethod(cl, s, MOJANG_DIRECTION, "get3DDataValue", "()I", false);
            mUocPos = a.bindMethod(cl, s, MOJANG_USE_ON_CONTEXT, "getClickedPos",
                "()L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";", false);
            mUocPlayer = a.bindMethod(cl, s, MOJANG_USE_ON_CONTEXT, "getPlayer",
                "()L" + MOJANG_PLAYER + ";", false);
            mUocHand = a.bindMethod(cl, s, MOJANG_USE_ON_CONTEXT, "getHand",
                "()L" + Mc21PatchPlan.MOJANG_INTERACTION_HAND + ";", false);
            mUocLevel = a.bindMethod(cl, s, MOJANG_USE_ON_CONTEXT, "getLevel",
                "()L" + Mc21PatchPlan.MOJANG_LEVEL + ";", false);
            mUocClickedFace = a.bindMethod(cl, s, MOJANG_USE_ON_CONTEXT, "getClickedFace",
                "()L" + MOJANG_DIRECTION + ";", false);

            gRegBlock = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "BLOCK", true);
            gRegItem = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM", true);
            mRegContains = a.bindMethod(cl, s, MOJANG_REGISTRY, "containsKey",
                "(L" + MOJANG_RESOURCE_LOCATION + ";)Z", false);
            mRegGet = a.bindMethod(cl, s, MOJANG_REGISTRY, "get",
                "(L" + MOJANG_RESOURCE_LOCATION + ";)Ljava/lang/Object;", false);
            mRegGetKey = a.bindMethod(cl, s, MOJANG_REGISTRY, "getKey",
                "(Ljava/lang/Object;)L" + MOJANG_RESOURCE_LOCATION + ";", false);
            mIdMapById = a.bindMethod(cl, s, MOJANG_ID_MAP, "byId", "(I)Ljava/lang/Object;", false);
            mRlTryParse = adapt(a.bindMethod(cl, s, MOJANG_RESOURCE_LOCATION, "tryParse",
                "(Ljava/lang/String;)L" + MOJANG_RESOURCE_LOCATION + ";", true), MT_O_S);
            mBlockDefaultState = a.bindMethod(cl, s, MOJANG_BLOCK, "defaultBlockState",
                "()L" + MOJANG_BLOCK_STATE + ";", false);
            mBlockStateDef = a.bindMethod(cl, s, MOJANG_BLOCK, "getStateDefinition",
                "()L" + MOJANG_STATE_DEFINITION + ";", false);
            mBlockStateById = a.bindMethod(cl, s, MOJANG_BLOCK, "stateById",
                "(I)L" + MOJANG_BLOCK_STATE + ";", true);
            mStateGetBlock = a.bindMethod(cl, s, MOJANG_BLOCK_STATE_BASE, "getBlock",
                "()L" + MOJANG_BLOCK + ";", false);
            mStateDefPossible = a.bindMethod(cl, s, MOJANG_STATE_DEFINITION, "getPossibleStates",
                "()Lcom/google/common/collect/ImmutableList;", false);

            String lcs = "net/minecraft/world/level/chunk/LevelChunkSection";
            String pc = "net/minecraft/world/level/chunk/PalettedContainer";
            String pcData = pc + "$Data";
            String bs = "net/minecraft/util/BitStorage";
            String pal = "net/minecraft/world/level/chunk/Palette";
            String svp = "net/minecraft/world/level/chunk/SingleValuePalette";
            String lp = "net/minecraft/world/level/chunk/LinearPalette";
            String hmp = "net/minecraft/world/level/chunk/HashMapPalette";
            String gp = "net/minecraft/world/level/chunk/GlobalPalette";
            String dl = "net/minecraft/world/level/chunk/DataLayer";
            String ll = "net/minecraft/world/level/LightLayer";
            String lle = "net/minecraft/world/level/lighting/LevelLightEngine";
            String llel = "net/minecraft/world/level/lighting/LayerLightEventListener";
            String spCls = "net/minecraft/core/SectionPos";
            String lvlAcc = "net/minecraft/world/level/LevelAccessor";
            String csCls = "net/minecraft/world/level/chunk/ChunkSource";
            String lcCls = Mc21PatchPlan.MOJANG_LEVEL_CHUNK;
            String bgCls = "net/minecraft/world/level/BlockGetter";
            String lhaCls = "net/minecraft/world/level/LevelHeightAccessor";
            String contCls = "net/minecraft/world/Container";
            String wContCls = "net/minecraft/world/WorldlyContainer";

            clsChunkAccess = a.resolveClass(cl, s, MOJANG_CHUNK_ACCESS);
            clsSingleValuePalette = a.resolveClass(cl, s, svp);
            clsLinearPalette = a.resolveClass(cl, s, lp);
            clsHashMapPalette = a.resolveClass(cl, s, hmp);
            clsGlobalPalette = a.resolveClass(cl, s, gp);
            clsContainer = a.resolveClass(cl, s, contCls);
            clsWorldlyContainer = a.resolveClass(cl, s, wContCls);
            clsDataComponentPatch = a.resolveClass(cl, s, MOJANG_DATA_COMPONENT_PATCH);

            MethodHandle lrLvl = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "level", false);
            if (lrLvl == null && clsClientLevel != null) {
                Class<?> lrCls = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_LEVEL_RENDERER);
                if (lrCls != null) {
                    lrLvl = findUniqueFieldGetterByType(a.lookup, lrCls, clsClientLevel, false);
                }
            }
            gLrLevel = lrLvl;

            MethodHandle getCs = a.bindMethod(cl, s, lvlAcc, "getChunkSource", "()L" + csCls + ";", false);
            MethodHandle csNow = a.bindMethod(cl, s, csCls, "getChunkNow", "(II)L" + lcCls + ";", false);
            if (getCs == null || csNow == null) {
                Class<?> laCls = a.resolveClass(cl, s, lvlAcc);
                Class<?> levelChunkClass = a.resolveClass(cl, s, lcCls);
                if (laCls != null && levelChunkClass != null) {
                    Method[] laMethods = laCls.getDeclaredMethods();
                    for (int i = 0; i < laMethods.length; i++) {
                        Method m = laMethods[i];
                        if (m.getParameterCount() == 0 && !Modifier.isStatic(m.getModifiers())
                            && AutoCloseable.class.isAssignableFrom(m.getReturnType())) {
                            Method nowM = findUniqueIntIntMethod(m.getReturnType(), levelChunkClass);
                            if (nowM != null) {
                                try {
                                    m.setAccessible(true);
                                    nowM.setAccessible(true);
                                    getCs = a.lookup.unreflect(m);
                                    csNow = a.lookup.unreflect(nowM);
                                    break;
                                } catch (ReflectiveOperationException | SecurityException e) {
                                    a.logOnceInfo("MC21_CS_STRUCT_FAIL", "ChunkSource lookup failed: " + e.getMessage());
                                }
                            }
                        }
                    }
                }
            }
            mLevelGetChunkSource = getCs;
            mChunkSourceGetChunkNow = csNow;

            mLevelGetLightEngine = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getLightEngine",
                "()L" + lle + ";", false);
            mLightGetLayerListener = a.bindMethod(cl, s, lle, "getLayerListener",
                "(L" + ll + ";)L" + llel + ";", false);
            mLayerLightGetDataLayer = a.bindMethod(cl, s, llel, "getDataLayerData",
                "(L" + spCls + ";)L" + dl + ";", false);
            mLayerLightGetLightValue = a.bindMethod(cl, s, llel, "getLightValue",
                "(L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";)I", false);
            mSectionPosOf3 = a.bindMethod(cl, s, spCls, "of", "(III)L" + spCls + ";", true);
            gLightLayerSky = a.bindFieldGetter(cl, s, ll, "SKY", true);
            gLightLayerBlock = a.bindFieldGetter(cl, s, ll, "BLOCK", true);
            mChunkGetSections = a.bindMethod(cl, s, MOJANG_CHUNK_ACCESS, "getSections", "()[L" + lcs + ";", false);
            mChunkIsLightCorrect = a.bindMethod(cl, s, MOJANG_CHUNK_ACCESS, "isLightCorrect", "()Z", false);

            MethodHandle hMinSec = a.bindMethod(cl, s, lhaCls, "getMinSection", "()I", false);
            MethodHandle hMinY = a.bindMethod(cl, s, lhaCls, "getMinBuildHeight", "()I", false);
            MethodHandle hPairA = null;
            MethodHandle hPairB = null;
            if (hMinSec == null && hMinY == null) {
                Class<?> bgClass = a.resolveClass(cl, s, bgCls);
                if (bgClass != null) {
                    Class<?>[] ifaces = bgClass.getInterfaces();
                    if (ifaces.length == 1) {
                        Method[] hm = ifaces[0].getDeclaredMethods();
                        Method first = null;
                        Method second = null;
                        for (int i = 0; i < hm.length; i++) {
                            Method m = hm[i];
                            if (Modifier.isAbstract(m.getModifiers()) && m.getParameterCount() == 0
                                && m.getReturnType() == int.class) {
                                if (first == null) {
                                    first = m;
                                } else if (second == null) {
                                    second = m;
                                }
                            }
                        }
                        if (first != null && second != null) {
                            try {
                                first.setAccessible(true);
                                second.setAccessible(true);
                                hPairA = a.lookup.unreflect(first);
                                hPairB = a.lookup.unreflect(second);
                            } catch (ReflectiveOperationException | SecurityException e) {
                                a.logOnceInfo("MC21_LHA_STRUCT_FAIL", "LevelHeightAccessor lookup failed: " + e.getMessage());
                            }
                        }
                    }
                }
            }
            mHeightMinSection = hMinSec;
            mHeightMinBuildHeight = hMinY;
            mHeightPairA = hPairA;
            mHeightPairB = hPairB;

            mSectionHasOnlyAir = a.bindMethod(cl, s, lcs, "hasOnlyAir", "()Z", false);
            mSectionGetStates = a.bindMethod(cl, s, lcs, "getStates", "()L" + pc + ";", false);
            gPcData = a.bindFieldGetter(cl, s, pc, "data", false);
            MethodHandle pds = a.bindMethod(cl, s, pcData, "storage", "()L" + bs + ";", false);
            mPcDataStorage = pds != null ? pds : a.bindFieldGetter(cl, s, pcData, "storage", false);
            MethodHandle pdp = a.bindMethod(cl, s, pcData, "palette", "()L" + pal + ";", false);
            mPcDataPalette = pdp != null ? pdp : a.bindFieldGetter(cl, s, pcData, "palette", false);
            mBitStorageGetBits = a.bindMethod(cl, s, bs, "getBits", "()I", false);
            mBitStorageGetRaw = a.bindMethod(cl, s, bs, "getRaw", "()[J", false);
            mPaletteGetSize = a.bindMethod(cl, s, pal, "getSize", "()I", false);
            mPaletteValueFor = a.bindMethod(cl, s, pal, "valueFor", "(I)Ljava/lang/Object;", false);
            gSinglePaletteValue = a.bindFieldGetter(cl, s, svp, "value", false);
            gLinearPaletteValues = a.bindFieldGetter(cl, s, lp, "values", false);
            gLinearPaletteSize = a.bindFieldGetter(cl, s, lp, "size", false);
            mHashMapPaletteEntries = a.bindMethod(cl, s, hmp, "getEntries", "()Ljava/util/List;", false);
            gDataLayerData = a.bindFieldGetter(cl, s, dl, "data", false);
            gDataLayerDefaultValue = a.bindFieldGetter(cl, s, dl, "defaultValue", false);
            mDataLayerGetData = a.bindMethod(cl, s, dl, "getData", "()[B", false);
            mDataLayerIsEmpty = a.bindMethod(cl, s, dl, "isEmpty", "()Z", false);
            mDataLayerIsHomogenous = a.bindMethod(cl, s, dl, "isDefinitelyHomogenous", "()Z", false);
            mDataLayerGet = a.bindMethod(cl, s, dl, "get", "(III)I", false);
            mSectionGetBiomes = a.bindMethod(cl, s, lcs, "getBiomes",
                "()Lnet/minecraft/world/level/chunk/PalettedContainerRO;", false);
            clsPalettedContainer = a.resolveClass(cl, s, "net/minecraft/world/level/chunk/PalettedContainer");
            mPalRoGet = a.bindMethod(cl, s, "net/minecraft/world/level/chunk/PalettedContainerRO", "get",
                "(III)Ljava/lang/Object;", false);
            mHolderValue = a.bindMethod(cl, s, "net/minecraft/core/Holder", "value",
                "()Ljava/lang/Object;", false);
            mLevelRegistryAccess = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "registryAccess",
                "()Lnet/minecraft/core/RegistryAccess;", false);
            mRegAccessRegistry = a.bindMethod(cl, s, "net/minecraft/core/RegistryAccess", "registry",
                "(Lnet/minecraft/resources/ResourceKey;)Ljava/util/Optional;", false);
            gRegistriesBiome = a.bindFieldGetter(cl, s, "net/minecraft/core/registries/Registries", "BIOME", true);
            mIdMapSize = a.bindMethod(cl, s, "net/minecraft/core/IdMap", "size", "()I", false);
            mMcGetBlockColors = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getBlockColors",
                "()L" + MOJANG_BLOCK_COLORS + ";", false);
            gBlockStateRegistry = a.bindFieldGetter(cl, s, MOJANG_BLOCK, "BLOCK_STATE_REGISTRY", true);
            mIdMapGetId = a.bindMethod(cl, s, MOJANG_ID_MAP, "getId", "(Ljava/lang/Object;)I", false);
            MethodHandle imSize = a.bindMethod(cl, s, "net/minecraft/core/IdMapper", "size", "()I", false);
            if (imSize == null) {
                imSize = a.bindMethod(cl, s, MOJANG_ID_MAP, "size", "()I", false);
            }
            mIdMapperSize = imSize;
            mIdMapperById = a.bindMethod(cl, s, "net/minecraft/core/IdMapper", "byId", "(I)Ljava/lang/Object;", false);
            MethodHandle hasCh = a.bindMethod(cl, s, "net/minecraft/world/level/LevelReader", "hasChunk", "(II)Z", false);
            if (hasCh == null) {
                hasCh = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "hasChunk", "(II)Z", false);
            }
            mLevelHasChunk = hasCh;
            mChunkGetBlockEntities = a.bindMethod(cl, s, "net/minecraft/world/level/chunk/LevelChunk",
                "getBlockEntities", "()Ljava/util/Map;", false);

            gRegSoundEvent = a.bindFieldGetter(cl, s, Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "SOUND_EVENT", true);
            gRegDataComponentType = a.bindFieldGetter(
                cl, s, Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "DATA_COMPONENT_TYPE", true);
            gPatchEmpty = a.bindFieldGetter(cl, s, MOJANG_DATA_COMPONENT_PATCH, "EMPTY", true);
            MethodHandle applyPatch = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK,
                "applyComponentsAndValidate", "(L" + MOJANG_DATA_COMPONENT_PATCH + ";)V", false);
            if (applyPatch == null) {
                applyPatch = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK,
                    "applyComponents", "(L" + MOJANG_DATA_COMPONENT_PATCH + ";)V", false);
            }
            if (applyPatch == null && clsDataComponentPatch != null) {
                Class<?> stkCls = a.resolveClass(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK);
                if (stkCls != null) {
                    applyPatch = findFirstVoidSingleParamMethod(a.lookup, stkCls, clsDataComponentPatch);
                }
            }
            mStackApplyPatch = applyPatch;
            mStackSame = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_ITEM_STACK, "isSameItemSameComponents",
                "(L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";)Z", true);

            mHopperGetContainerAt = a.bindMethod(cl, s, "net/minecraft/world/level/block/entity/HopperBlockEntity",
                "getContainerAt", "(L" + Mc21PatchPlan.MOJANG_LEVEL + ";L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";)L" + contCls + ";",
                true);
            mLevelGetBlockEntity = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL, "getBlockEntity",
                "(L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";)Lnet/minecraft/world/level/block/entity/BlockEntity;", false);
            mLevelUpdateNeighbourSignal = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_LEVEL,
                "updateNeighbourForOutputSignal", "(L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";L" + MOJANG_BLOCK + ";)V", false);
            mDirFrom3d = a.bindMethod(cl, s, MOJANG_DIRECTION, "from3DDataValue",
                "(I)L" + MOJANG_DIRECTION + ";", true);
            mContGetSize = a.bindMethod(cl, s, contCls, "getContainerSize", "()I", false);
            mContGetItem = a.bindMethod(cl, s, contCls, "getItem", "(I)L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);
            mContSetItem = a.bindMethod(cl, s, contCls, "setItem", "(IL" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";)V", false);
            mContRemoveItem = a.bindMethod(cl, s, contCls, "removeItem",
                "(II)L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";", false);
            mContCanPlace = a.bindMethod(cl, s, contCls, "canPlaceItem",
                "(IL" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";)Z", false);
            mContMaxStackStack = a.bindMethod(cl, s, contCls, "getMaxStackSize",
                "(L" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";)I", false);
            mContSetChanged = a.bindMethod(cl, s, contCls, "setChanged", "()V", false);
            mWContSlotsForFace = a.bindMethod(cl, s, wContCls, "getSlotsForFace",
                "(L" + MOJANG_DIRECTION + ";)[I", false);
            mWContCanPlace = a.bindMethod(cl, s, wContCls, "canPlaceItemThroughFace",
                "(IL" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";L" + MOJANG_DIRECTION + ";)Z", false);
            mWContCanTake = a.bindMethod(cl, s, wContCls, "canTakeItemThroughFace",
                "(IL" + Mc21PatchPlan.MOJANG_ITEM_STACK + ";L" + MOJANG_DIRECTION + ";)Z", false);

            String sndMgr = "net/minecraft/client/sounds/SoundManager";
            String sndInst = "net/minecraft/client/resources/sounds/SoundInstance";
            String simpleSnd = "net/minecraft/client/resources/sounds/SimpleSoundInstance";
            String sndEv = "net/minecraft/sounds/SoundEvent";
            String sndSrc = "net/minecraft/sounds/SoundSource";
            String rndSrc = "net/minecraft/util/RandomSource";
            mMcSoundManager = a.bindMethod(cl, s, Mc21PatchPlan.MOJANG_MINECRAFT, "getSoundManager",
                "()L" + sndMgr + ";", false);
            mSoundMgrPlay = a.bindMethod(cl, s, sndMgr, "play", "(L" + sndInst + ";)V", false);
            mSoundMgrStopInst = a.bindMethod(cl, s, sndMgr, "stop", "(L" + sndInst + ";)V", false);
            mSoundMgrStopAll = a.bindMethod(cl, s, sndMgr, "stop", "()V", false);
            mSimpleSoundForUi = a.bindMethod(cl, s, simpleSnd, "forUI", "(L" + sndEv + ";FF)L" + simpleSnd + ";", true);
            cSimpleSoundPos = a.bindMethod(cl, s, simpleSnd, "<init>",
                "(L" + sndEv + ";L" + sndSrc + ";FFL" + rndSrc + ";DDD)V", false);
            mRandomCreateThreadSafe = a.bindMethod(cl, s, rndSrc, "createThreadSafe", "()L" + rndSrc + ";", true);
            Class<?> sndSrcCls = a.resolveClass(cl, s, sndSrc);
            soundSourceValues = sndSrcCls != null ? sndSrcCls.getEnumConstants() : null;
        }

        private static MethodHandle findUniqueFieldGetterByType(
            MethodHandles.Lookup lk, Class<?> owner, Class<?> fieldType, boolean isStatic
        ) {
            Field found = null;
            Field[] fields = owner.getDeclaredFields();
            for (int i = 0; i < fields.length; i++) {
                Field f = fields[i];
                if (Modifier.isStatic(f.getModifiers()) == isStatic && f.getType() == fieldType) {
                    if (found != null) {
                        return null;
                    }
                    found = f;
                }
            }
            if (found == null) {
                return null;
            }
            try {
                found.setAccessible(true);
                return lk.unreflectGetter(found);
            } catch (ReflectiveOperationException | SecurityException e) {
                return null;
            }
        }

        private static Method findUniqueWorldPathMethod(Class<?> srvCls) {
            Method found = null;
            for (Class<?> c = srvCls; c != null && c != Object.class; c = c.getSuperclass()) {
                Method[] methods = c.getDeclaredMethods();
                for (int i = 0; i < methods.length; i++) {
                    Method m = methods[i];
                    int mod = m.getModifiers();
                    if (!Modifier.isPublic(mod) || Modifier.isStatic(mod) || m.getReturnType() != Path.class) {
                        continue;
                    }
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt.length != 1) {
                        continue;
                    }
                    Class<?> arg = pt[0];
                    if (arg.isPrimitive() || arg.isArray() || arg == String.class || arg == Path.class) {
                        continue;
                    }
                    if (found != null) {
                        return null;
                    }
                    found = m;
                }
                if (found != null) {
                    return found;
                }
            }
            return null;
        }

        private static MethodHandle findLevelResourceRootGetter(
            MethodHandles.Lookup lookup, Class<?> lrCls, MinecraftAdapter21 a
        ) {
            Field idField = null;
            int idFieldCount = 0;
            Field[] fields = lrCls.getDeclaredFields();
            for (int i = 0; i < fields.length; i++) {
                Field f = fields[i];
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                    idField = f;
                    idFieldCount++;
                }
            }
            Method idMethod = null;
            if (idFieldCount != 1) {
                idField = null;
                int idMtdCount = 0;
                Method[] methods = lrCls.getDeclaredMethods();
                for (int i = 0; i < methods.length; i++) {
                    Method m = methods[i];
                    if (!Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 0
                        && m.getReturnType() == String.class && !"toString".equals(m.getName())) {
                        idMethod = m;
                        idMtdCount++;
                    }
                }
                if (idMtdCount != 1) {
                    idMethod = null;
                }
            }
            if (idField == null && idMethod == null) {
                return null;
            }
            try {
                if (idField != null) {
                    idField.setAccessible(true);
                } else {
                    idMethod.setAccessible(true);
                }
                Field rootField = null;
                int rootCount = 0;
                for (int i = 0; i < fields.length; i++) {
                    Field f = fields[i];
                    int mod = f.getModifiers();
                    if (!Modifier.isStatic(mod) || !Modifier.isFinal(mod) || f.getType() != lrCls) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object val = f.get(null);
                    if (val == null) {
                        continue;
                    }
                    Object id = idField != null ? idField.get(val) : idMethod.invoke(val);
                    if (".".equals(id)) {
                        rootField = f;
                        rootCount++;
                    }
                }
                if (rootCount == 1 && rootField != null) {
                    return lookup.unreflectGetter(rootField);
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                a.logOnceInfo("MC21_LR_ROOT_STRUCT_FAIL", "LevelResource.ROOT probe failed: " + t.getMessage());
            }
            return null;
        }

        private static Field[] findUniqueStoragePathChain(Class<?> srvCls) {
            Field[] match = null;
            int count = 0;
            for (Class<?> c = srvCls; c != null && c != Object.class; c = c.getSuperclass()) {
                Field[] sFields = c.getDeclaredFields();
                for (int i = 0; i < sFields.length; i++) {
                    Field sf = sFields[i];
                    int smod = sf.getModifiers();
                    if (Modifier.isStatic(smod) || !Modifier.isFinal(smod)) {
                        continue;
                    }
                    Class<?> stCls = sf.getType();
                    if (stCls.isPrimitive() || stCls == Object.class || stCls == srvCls
                        || !AutoCloseable.class.isAssignableFrom(stCls)) {
                        continue;
                    }
                    Field dirField = null;
                    Field pathField = null;
                    int dirCount = 0;
                    Field[] stFields = stCls.getDeclaredFields();
                    for (int j = 0; j < stFields.length; j++) {
                        Field df = stFields[j];
                        int dmod = df.getModifiers();
                        if (Modifier.isStatic(dmod) || !Modifier.isFinal(dmod)) {
                            continue;
                        }
                        Class<?> ldCls = df.getType();
                        if (ldCls.isPrimitive() || !Modifier.isFinal(ldCls.getModifiers()) || ldCls == Path.class) {
                            continue;
                        }
                        Field pf = findUniqueFinalPathField(ldCls);
                        if (pf != null) {
                            dirField = df;
                            pathField = pf;
                            dirCount++;
                        }
                    }
                    if (dirCount == 1 && dirField != null && pathField != null) {
                        match = new Field[] { sf, dirField, pathField };
                        count++;
                    }
                }
            }
            return count == 1 ? match : null;
        }

        private static Field findUniqueFinalPathField(Class<?> cls) {
            Field found = null;
            int count = 0;
            Field[] fs = cls.getDeclaredFields();
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                int mod = f.getModifiers();
                if (!Modifier.isStatic(mod) && Modifier.isFinal(mod) && f.getType() == Path.class) {
                    found = f;
                    count++;
                }
            }
            return count == 1 ? found : null;
        }

        private static Method findUniqueSingleArgMethod(Class<?> owner, Class<?> retType, Class<?> argType) {
            Method found = null;
            Method[] methods = owner.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == retType) {
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt.length == 1 && pt[0] == argType) {
                        if (found != null) {
                            return null;
                        }
                        found = m;
                    }
                }
            }
            return found;
        }

        private static Method findUniqueIntIntMethod(Class<?> owner, Class<?> retType) {
            Method found = null;
            Method[] methods = owner.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!Modifier.isStatic(m.getModifiers()) && Modifier.isPublic(m.getModifiers())
                    && m.getReturnType() == retType) {
                    Class<?>[] ps = m.getParameterTypes();
                    if (ps.length == 2 && ps[0] == int.class && ps[1] == int.class) {
                        if (found != null) {
                            return null;
                        }
                        found = m;
                    }
                }
            }
            return found;
        }

        private static MethodHandle findFirstVoidSingleParamMethod(
            MethodHandles.Lookup lk, Class<?> owner, Class<?> paramType
        ) {
            Method[] methods = owner.getDeclaredMethods();
            Method best = null;
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!Modifier.isStatic(m.getModifiers()) && Modifier.isPublic(m.getModifiers())
                    && m.getReturnType() == void.class) {
                    Class<?>[] ps = m.getParameterTypes();
                    if (ps.length == 1 && ps[0] == paramType) {
                        if (best == null || m.getName().compareTo(best.getName()) < 0) {
                            best = m;
                        }
                    }
                }
            }
            if (best == null) {
                return null;
            }
            try {
                best.setAccessible(true);
                return lk.unreflect(best);
            } catch (ReflectiveOperationException | SecurityException e) {
                return null;
            }
        }

        private static MethodHandle findUniquePublicMethod(
            MethodHandles.Lookup lk,
            Class<?> owner,
            boolean isStatic,
            boolean requireFinal,
            Class<?> retType,
            String excludeName,
            Class<?>... params
        ) {
            if (owner == null || retType == null) {
                return null;
            }
            Map<String, Method> matches = new LinkedHashMap<String, Method>();
            for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
                collectUniquePublic(c.getDeclaredMethods(), isStatic, requireFinal, retType, excludeName, params, matches);
            }
            if (owner.isInterface()) {
                collectUniquePublic(owner.getMethods(), isStatic, requireFinal, retType, excludeName, params, matches);
            }
            if (matches.size() != 1) {
                return null;
            }
            Method target = matches.values().iterator().next();
            try {
                target.setAccessible(true);
                return lk.unreflect(target);
            } catch (ReflectiveOperationException | SecurityException e) {
                return null;
            }
        }

        private static void collectUniquePublic(
            Method[] methods,
            boolean isStatic,
            boolean requireFinal,
            Class<?> retType,
            String excludeName,
            Class<?>[] params,
            Map<String, Method> out
        ) {
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                int mod = m.getModifiers();
                if (m.isSynthetic() || m.isBridge()
                    || !Modifier.isPublic(mod)
                    || Modifier.isStatic(mod) != isStatic
                    || (requireFinal && !Modifier.isFinal(mod))
                    || m.getReturnType() != retType) {
                    continue;
                }
                if (excludeName != null && excludeName.equals(m.getName())) {
                    continue;
                }
                if (Arrays.equals(m.getParameterTypes(), params) && !out.containsKey(m.getName())) {
                    out.put(m.getName(), m);
                }
            }
        }

        private static MethodHandle findPublicCtor(MethodHandles.Lookup lk, Class<?> owner, Class<?>... params) {
            if (owner == null) {
                return null;
            }
            try {
                Constructor<?> c = owner.getConstructor(params);
                return lk.unreflectConstructor(c);
            } catch (ReflectiveOperationException | SecurityException e) {
                return null;
            }
        }
    }
}