package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.InputDpiNormalizer.Viewport;
import com.marrow.hostcore.McComponentSerializers.Legacy1710Serializer;
import com.marrow.hostcore.McComponentSerializers.LegacyStack;
import com.marrow.hostcore.PlayerInvSync.MutableSlot;
import com.marrow.hostcore.PlayerInvSync.SlotReader;
import com.marrow.hostcore.PlayerInvSync.ValidatedCommand;
import com.marrow.hostcore.RenderFrameSync.CameraOverride;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * Pure Java 8 {@link SymbolTable}-driven {@link MethodHandle} adapter wiring unmodified vanilla
 * Minecraft 1.7.10 (LWJGL 2.9.4, compatibility OpenGL) into {@link HostCoreRuntime}.
 *
 * <p>Every Minecraft class, field, method, and constructor is resolved via {@link SymbolTable}
 * ({@code MVMAP} v1) using canonical Mojang/MCP names. Zero obfuscated names or third-party
 * mod-loader dependencies are referenced.
 */
public final class MinecraftAdapter17 implements
    MarrowBridge.Dispatcher,
    MarrowBridge.Hooks17,
    MarrowBridge.ErrorSink,
    HostCoreRuntime.ServerCommandListener,
    HostCoreRuntime.ClientCommandListener {

    /** Canonical `.clot` section index for {@code SECT_RECIPE_GRAPH} ({@code MRCP} v2). */
    public static final int SECT_RECIPE_GRAPH = 11;
    /** Little-endian magic {@code "MRC2"} ({@code 0x3243524D}) for {@code MRCP} v2 blobs. */
    public static final int MRCP_MAGIC = 0x3243524D;
    /** Wire version for {@code MRCP} v2 blobs. */
    public static final int MRCP_VERSION = 2;
    /** Fixed {@code MRCP} v2 header size in bytes. */
    public static final int MRCP_HEADER_BYTES = 128;
    /** Byte alignment required for non-empty {@code MRCP} v2 sub-tables and total length. */
    public static final int MRCP_ALIGN_BYTES = 64;
    /** Serialized stride of one {@code MRCP} v2 recipe record. */
    public static final int MRCP_RECIPE_STRIDE = 64;
    /** Serialized stride of one {@code MRCP} v2 ingredient record. */
    public static final int MRCP_INGREDIENT_STRIDE = 32;
    /** Serialized stride of one {@code MRCP} v2 output record. */
    public static final int MRCP_OUTPUT_STRIDE = 24;
    /** Serialized stride of one {@code MRCP} v2 shaped pattern record. */
    public static final int MRCP_PATTERN_STRIDE = 80;
    /** Sentinel {@code pattern_idx} when a recipe has no shaped pattern. */
    public static final int MRCP_NO_PATTERN = 0xFFFFFFFF;
    /** Header flag indicating a BLAKE3-256 digest at bytes {@code 96..127}. */
    public static final int MRCP_FLAG_BLAKE3 = 1;
    /** Ingredient flag indicating {@code key_or_tag} is a tag identifier. */
    public static final int MRCP_ING_FLAG_IS_TAG = 1;
    /** Wire recipe type for {@code minecraft:crafting_shaped}. */
    public static final int MRCP_TYPE_SHAPED = 0;
    /** Wire recipe type for {@code minecraft:crafting_shapeless}. */
    public static final int MRCP_TYPE_SHAPELESS = 1;
    /** Wire recipe type for {@code minecraft:smelting}. */
    public static final int MRCP_TYPE_SMELTING = 2;
    /** Offset of the 32-byte BLAKE3 digest in an {@code MRCP} v2 header. */
    public static final int MRCP_DIGEST_OFF = 96;
    /** Fixed header byte size of compact {@code datapack} {@code MRC2} v2 blobs ({@code 64}). */
    public static final int MRCP_COMPACT_HEADER_BYTES = 64;
    /** Minimum byte size of compact {@code datapack} {@code MRC2} v2 blobs ({@code 72} when empty). */
    public static final int MRCP_COMPACT_MIN_BYTES = 72;
    /** Canonical {@code IResourcePack} display name for the injected {@link VirtualPackV2} proxy. */
    public static final String VIRTUAL_PACK_NAME = "marrow:clot";
    /** Canonical {@code TileEntity} registration ID for the passive 1.7.10 {@code ISidedInventory} tile. */
    public static final String PROXY_TILE_ENTITY_ID = "marrow:proxy_tile";

    private static final int MRCP_COMPACT_RECIPE_STRIDE = 56;
    private static final int MRCP_COMPACT_SLOT_STRIDE = 8;
    private static final int MRCP_COMPACT_ATOM_STRIDE = 16;
    private static final int MRCP_COMPACT_OUTPUT_STRIDE = 16;
    private static final int MRCP_COMPACT_SHAPED_STRIDE = 40;
    private static final int MRCP_COMPACT_ATOM_ITEM = 0;
    private static final int MRCP_COMPACT_EMPTY_SLOT = 0xFFFFFFFF;
    private static final int CMD_MARK_SECTION_DIRTY_BYTES = 12;
    private static final int CMD_DIRTY_CHUNK_BYTES = 16;
    private static final int CMD_OPEN_SCREEN_BYTES = 16;
    private static final long TERRAIN_INGEST_HOOK_MASK =
        HostAbi.HOOK_TERRAIN_REBUILD | HostAbi.HOOK_TERRAIN_DRAW | HostAbi.HOOK_ENTITY_CULL;
    private static final int CLIENT_ONLY_OUT_MASK =
        HostAbi.OUT_CAMERA_OVERRIDE
            | HostAbi.OUT_UNGRAB_CURSOR
            | HostAbi.OUT_GRAB_CURSOR
            | HostAbi.OUT_MOVEMENT_OVERRIDE
            | HostAbi.OUT_SET_ANGLES;
    private static final byte[] ZERO_NIBBLE_2048 = new byte[ChunkIngestBridge.LEGACY_META_BYTES];
    private static final MethodHandle PORT_STORE_MAP_GETTER = resolvePortStoreMapGetter();

    /** Legacy 1.7.10 {@code MCNT} v1 block table index and stride. */
    private static final int MCNT_TBL_BLOCK = 0;
    private static final int MCNT_BLOCK_STRIDE = 48;
    private static final int MCNT_CONTENT_FLAG_SHAPES_V1 = 1 << 1;
    private static final int MSHP_MAGIC = 0x4D534850;
    private static final int BLK_FLAG_OPAQUE = 1 << 1;
    private static final int RENDER_LAYER_TRANSLUCENT = 2;

    /** 1.7.10 movement override flags ({@code HostAbi.HF_OUT_MOVE_FLAGS}). */
    public static final int MOVE_ALLOW_FLIGHT = 1 << 0;
    public static final int MOVE_FLYING = 1 << 1;
    public static final int MOVE_SET_THRUST = 1 << 2;
    public static final int MOVE_FORWARD = 1 << 4;
    public static final int MOVE_BACK = 1 << 5;
    public static final int MOVE_LEFT = 1 << 6;
    public static final int MOVE_RIGHT = 1 << 7;
    public static final int MOVE_JUMP = 1 << 8;
    public static final int MOVE_SNEAK = 1 << 9;
    public static final int MOVE_SPRINT = 1 << 10;
    public static final int MOVE_ATTACK = 1 << 11;
    public static final int MOVE_USE = 1 << 12;
    public static final int MOVE_SET_ANGLES = 1 << 13;
    private static final int GLFW_KEY_E = 69;
    private static final int GLFW_KEY_F1 = 290;
    private static final int DIK_ESCAPE = 0x01;
    private static final int DIK_E = 0x12;

    private static final int FACE_NONE = 0xFF;
    private static final int INTERACT_FLAG_SNEAKING = 1 << 0;
    private static final int GL_MODELVIEW_MATRIX = 0x0BA6;
    private static final int GL_PROJECTION_MATRIX = 0x0BA7;
    private static final int MAX_RECIPE_STACK_COUNT = 64;

    // Canonical Mojang/MCP internal class names (100% resolved via SymbolTable).
    private static final String MC_MINECRAFT = Mc17PatchPlan.MC_MINECRAFT;
    private static final String MC_TIMER = "net/minecraft/util/Timer";
    private static final String MC_FRAMEBUFFER = "net/minecraft/client/shader/Framebuffer";
    private static final String MC_ENTITY_RENDERER = Mc17PatchPlan.MC_ENTITY_RENDERER;
    private static final String MC_GUI_SCREEN = Mc17PatchPlan.MC_GUI_SCREEN;
    private static final String MC_GAME_SETTINGS = "net/minecraft/client/settings/GameSettings";
    private static final String MC_KEY_BINDING = "net/minecraft/client/settings/KeyBinding";
    private static final String MC_BLOCK = Mc17PatchPlan.MC_BLOCK;
    private static final String MC_ITEM = Mc17PatchPlan.MC_ITEM;
    private static final String MC_ITEM_BLOCK = "net/minecraft/item/ItemBlock";
    private static final String MC_ITEM_STACK = "net/minecraft/item/ItemStack";
    private static final String MC_MATERIAL = "net/minecraft/block/material/Material";
    private static final String MC_CREATIVE_TABS = "net/minecraft/creativetab/CreativeTabs";
    private static final String MC_REGISTRY_NAMESPACED = "net/minecraft/util/RegistryNamespaced";
    private static final String MC_OBJECT_INT_MAP = "net/minecraft/util/ObjectIntIdentityMap";
    private static final String MC_TEXTURE_MAP = "net/minecraft/client/renderer/texture/TextureMap";
    private static final String MC_ABSTRACT_TEXTURE = "net/minecraft/client/renderer/texture/AbstractTexture";
    private static final String MC_ITEXTURE_OBJECT = "net/minecraft/client/renderer/texture/ITextureObject";
    private static final String MC_DYNAMIC_TEXTURE = "net/minecraft/client/renderer/texture/DynamicTexture";
    private static final String MC_MINECRAFT_SERVER = Mc17PatchPlan.MC_MINECRAFT_SERVER;
    private static final String MC_WORLD = "net/minecraft/world/World";
    private static final String MC_WORLD_PROVIDER = "net/minecraft/world/WorldProvider";
    private static final String MC_WORLD_SERVER = "net/minecraft/world/WorldServer";
    private static final String MC_SAVE_HANDLER = "net/minecraft/world/storage/ISaveHandler";
    private static final String MC_CHUNK = Mc17PatchPlan.MC_CHUNK;
    private static final String MC_SCM = Mc17PatchPlan.MC_SERVER_CONFIG_MANAGER;
    private static final String MC_IIWM = Mc17PatchPlan.MC_ITEM_IN_WORLD_MANAGER;
    private static final String MC_GAME_TYPE = "net/minecraft/world/WorldSettings$GameType";
    private static final String MC_NET_HANDLER = Mc17PatchPlan.MC_NET_HANDLER_PLAY_SERVER;
    private static final String MC_PACKET = "net/minecraft/network/Packet";
    private static final String MC_S3F_CUSTOM_PAYLOAD = "net/minecraft/network/play/server/S3FPacketCustomPayload";
    private static final String MC_VEC3 = "net/minecraft/util/Vec3";
    private static final String MC_DAMAGE_SOURCE = "net/minecraft/util/DamageSource";
    private static final String MC_ENCHANTMENT_HELPER = "net/minecraft/enchantment/EnchantmentHelper";
    private static final String MC_ENTITY = "net/minecraft/entity/Entity";
    private static final String MC_ENTITY_LIVING = "net/minecraft/entity/EntityLivingBase";
    private static final String MC_ENTITY_PLAYER = "net/minecraft/entity/player/EntityPlayer";
    private static final String MC_ENTITY_PLAYER_MP = "net/minecraft/entity/player/EntityPlayerMP";
    private static final String MC_ENTITY_PLAYER_SP = "net/minecraft/client/entity/EntityPlayerSP";
    private static final String MC_ENTITY_CLIENT_PLAYER_MP = "net/minecraft/client/entity/EntityClientPlayerMP";
    private static final String MC_INVENTORY_PLAYER = "net/minecraft/entity/player/InventoryPlayer";
    private static final String MC_CAPABILITIES = "net/minecraft/entity/player/PlayerCapabilities";
    private static final String MC_FOOD_STATS = "net/minecraft/util/FoodStats";
    private static final String MC_CHAT_TEXT = "net/minecraft/util/ChatComponentText";
    private static final String MC_ICHAT = "net/minecraft/util/IChatComponent";
    private static final String MC_CMD_MANAGER = "net/minecraft/command/ICommandManager";
    private static final String MC_CMD_SENDER = "net/minecraft/command/ICommandSender";
    private static final String MC_NBT_COMPOUND = "net/minecraft/nbt/NBTTagCompound";
    private static final String MC_NBT_TOOLS = "net/minecraft/nbt/CompressedStreamTools";
    private static final String MC_NBT_TRACKER = "net/minecraft/nbt/NBTSizeTracker";
    private static final String MC_CRAFTING_MANAGER = "net/minecraft/item/crafting/CraftingManager";
    private static final String MC_FURNACE_RECIPES = "net/minecraft/item/crafting/FurnaceRecipes";
    private static final String MC_SHAPED_RECIPES = "net/minecraft/item/crafting/ShapedRecipes";
    private static final String MC_SHAPELESS_RECIPES = "net/minecraft/item/crafting/ShapelessRecipes";
    private static final String MC_RENDER_GLOBAL = Mc17PatchPlan.MC_RENDER_GLOBAL;
    private static final String MC_SIMPLE_RELOADABLE_RESOURCE_MANAGER =
        Mc17PatchPlan.MC_SIMPLE_RELOADABLE_RESOURCE_MANAGER;
    private static final String MC_IRESOURCE_PACK = "net/minecraft/client/resources/IResourcePack";
    private static final String MC_IRESOURCE_MANAGER_RELOAD_LISTENER =
        "net/minecraft/client/resources/IResourceManagerReloadListener";
    private static final String MC_POTION = "net/minecraft/potion/Potion";
    private static final String MC_POTION_EFFECT = "net/minecraft/potion/PotionEffect";
    private static final String MC_ABSTRACT_RESOURCE_PACK = "net/minecraft/client/resources/AbstractResourcePack";
    private static final String MC_IMETADATA_SERIALIZER = "net/minecraft/client/resources/data/IMetadataSerializer";
    private static final String MC_IMETADATA_SECTION = "net/minecraft/client/resources/data/IMetadataSection";
    private static final String MC_RESOURCE_LOCATION = "net/minecraft/util/ResourceLocation";
    private static final String MC_TILE_ENTITY = "net/minecraft/tileentity/TileEntity";
    private static final String MC_AXIS_ALIGNED_BB = "net/minecraft/util/AxisAlignedBB";
    private static final String MC_RENDER_MANAGER = "net/minecraft/client/renderer/entity/RenderManager";
    private static final String MC_TILE_ENTITY_RENDERER_DISPATCHER =
        "net/minecraft/client/renderer/tileentity/TileEntityRendererDispatcher";
    private static final MethodType MT_O_ = MethodType.methodType(Object.class);
    private static final MethodType MT_O_O = MethodType.methodType(Object.class, Object.class);
    private static final MethodType MT_O_OO = MethodType.methodType(Object.class, Object.class, Object.class);
    private static final MethodType MT_I_O = MethodType.methodType(int.class, Object.class);
    private static final MethodType MT_J_O = MethodType.methodType(long.class, Object.class);
    private static final MethodType MT_F_O = MethodType.methodType(float.class, Object.class);
    private static final MethodType MT_F_OF = MethodType.methodType(float.class, Object.class, float.class);
    private static final MethodType MT_F_OOF = MethodType.methodType(float.class, Object.class, Object.class, float.class);
    private static final MethodType MT_D_O = MethodType.methodType(double.class, Object.class);
    private static final MethodType MT_Z_O = MethodType.methodType(boolean.class, Object.class);
    private static final MethodType MT_Z_OO = MethodType.methodType(boolean.class, Object.class, Object.class);
    private static final String MC_IINVENTORY = "net/minecraft/inventory/IInventory";
    private static final String MC_ISIDED_INVENTORY = "net/minecraft/inventory/ISidedInventory";
    private static final String MC_CONTAINER = "net/minecraft/inventory/Container";
    private static final String MC_EXTENDED_BLOCK_STORAGE = "net/minecraft/world/chunk/storage/ExtendedBlockStorage";
    private static final String MC_NIBBLE_ARRAY = "net/minecraft/world/chunk/NibbleArray";
    private static final String MC_ITEM_ARMOR_MATERIAL = "net/minecraft/item/ItemArmor$ArmorMaterial";

    private static final String[] BOT_KEY_FIELDS = {
        "keyBindForward", "keyBindBack", "keyBindLeft", "keyBindRight",
        "keyBindJump", "keyBindSneak", "keyBindSprint", "keyBindAttack", "keyBindUseItem"
    };

    private static final int[] LWJGL2_TO_GLFW = buildLwjgl2ToGlfw();

    /** Pluggable LWJGL 2 input/display provider (defaults to MethodHandles on {@code org.lwjgl.*}). */
    public interface Lwjgl2Backend {
        boolean isDisplayCreated();
        float getPixelScaleFactor();
        void setDisplayLocation(int x, int y);
        boolean isMouseCreated();
        int getMouseX();
        int getMouseY();
        int getDWheel();
        boolean isMouseButtonDown(int button);
        boolean isMouseGrabbed();
        void setMouseGrabbed(boolean grabbed);
        boolean isKeyboardCreated();
        boolean isKeyDown(int lwjglKey);
        boolean getEventKeyState();
        int getEventKey();
        char getEventCharacter();
        long getEventNanoseconds();
    }

    /** Pluggable 1.7.10 {@code NBTTagCompound} serializer (defaults to {@code CompressedStreamTools}). */
    public interface NbtCodec17 {
        byte[] writeCompound(Object nbtCompound) throws IOException;
        Object readCompound(byte[] bytes) throws IOException;
    }

    /** Pluggable recipe sink receiving decoded {@code MRCP} v2 shaped, shapeless, and smelting recipes. */
    public interface RecipeRegistrar17 {
        boolean addShaped(int recipeId, int width, int height, long[] cellItemHashes, long outItemHash, int outCount);
        boolean addShapeless(int recipeId, long[] inputItemHashes, long outItemHash, int outCount);
        boolean addSmelting(int recipeId, long inputItemHash, long outItemHash, int outCount, float experience);
    }

    /** Immutable summary returned after registering recipes from an {@code MRCP} v2 blob. */
    public static final class RecipeLoadResult {
        public final int totalRecipes;
        public final int shapedRegistered;
        public final int shapelessRegistered;
        public final int smeltingRegistered;
        public final int skipped;

        public RecipeLoadResult(
            int totalRecipes,
            int shapedRegistered,
            int shapelessRegistered,
            int smeltingRegistered,
            int skipped
        ) {
            this.totalRecipes = totalRecipes;
            this.shapedRegistered = shapedRegistered;
            this.shapelessRegistered = shapelessRegistered;
            this.smeltingRegistered = smeltingRegistered;
            this.skipped = skipped;
        }

        public int totalRegistered() {
            return shapedRegistered + shapelessRegistered + smeltingRegistered;
        }
    }

    /** Decoded block definition from an {@code MCNT} v1 section. */
    public static final class BlockDef17 {
        public final int defId;
        public final long idHash;
        public final String id;
        public final float hardness;
        public final float blastRes;
        public final int lightLevel;
        public final int renderLayer;
        public final int flags;
        public final double[] shapeBox;

        public BlockDef17(
            int defId, long idHash, String id, float hardness, float blastRes,
            int lightLevel, int renderLayer, int flags, double[] shapeBox
        ) {
            this.defId = defId;
            this.idHash = idHash;
            this.id = id;
            this.hardness = hardness;
            this.blastRes = blastRes;
            this.lightLevel = lightLevel;
            this.renderLayer = renderLayer;
            this.flags = flags;
            this.shapeBox = shapeBox;
        }
    }

    /** Pluggable item-object-to-registry-ID resolver (used for unit tests or custom item registries). */
    public interface ItemIdLookup {
        String idOf(Object item);
    }

    private interface ServerTask {
        void run(Object server);
    }

    private static final class RegisteredBinding {
        final int defId;
        final String name;
        final int numericId;
        final Object obj;

        RegisteredBinding(int defId, String name, int numericId, Object obj) {
            this.defId = defId;
            this.name = name;
            this.numericId = numericId;
            this.obj = obj;
        }
    }

    private final HostCoreRuntime rt;
    private final SymbolTable symbols;
    private final HostDiagRing diag;
    private final Object handlesLock = new Object();
    private final WeakHashMap<ClassLoader, SymHandles> handlesByLoader =
        new WeakHashMap<ClassLoader, SymHandles>();
    private volatile SymHandles h;

    private final Object initLock = new Object();
    private final Object serverEventLock = new Object();
    private final Object chunkIngestWriteLock = new Object();
    private final int[] biomeScratch64 = new int[ChunkIngestBridge.BIOME_COUNT];
    private final short[] uniformPaletteScratch1 = new short[1];
    private final AtomicInteger chunkIngestGen = new AtomicInteger();
    private final AtomicInteger pendingClientOutFlags = new AtomicInteger();

    private final long[] prevKeys = new long[8];
    private final long[] curKeysScratch = new long[8];
    private final byte[] clientEventScratch = new byte[InputDpiNormalizer.EVENT_RECORD_BYTES];
    private final byte[] serverEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final byte[] invSnapScratch = new byte[PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES];
    private final FloatBuffer mvGlBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer projGlBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final float[] mvArr = new float[16];
    private final float[] projArr = new float[16];
    private final float[] invArr = new float[16];
    private final ConcurrentLinkedQueue<ServerTask> serverTasks = new ConcurrentLinkedQueue<ServerTask>();

    // Runtime registries & lookup caches.
    private final Map<Integer, RegisteredBinding> blockBindings = new ConcurrentHashMap<Integer, RegisteredBinding>();
    private final Map<Integer, RegisteredBinding> blockItemBindings = new ConcurrentHashMap<Integer, RegisteredBinding>();
    private final Map<Integer, RegisteredBinding> itemBindings = new ConcurrentHashMap<Integer, RegisteredBinding>();
    private final Map<Object, Integer> blockObjToDefId =
        Collections.synchronizedMap(new IdentityHashMap<Object, Integer>());
    private final Map<Long, Object> itemHashToObj = new ConcurrentHashMap<Long, Object>();
    private final Map<Object, String> itemObjToName =
        Collections.synchronizedMap(new IdentityHashMap<Object, String>());
    private final Map<Long, Object> trackedPlayers = new ConcurrentHashMap<Long, Object>();
    private final Map<Integer, Object> registeredEffectsByWireId = new ConcurrentHashMap<Integer, Object>();
    private final Map<PortMirrorContainer.PortKey, Integer> appliedPortGenerations =
        new ConcurrentHashMap<PortMirrorContainer.PortKey, Integer>();
    private final Set<Long> seenPlayerIdsScratch = new HashSet<Long>();
    private final Set<String> loggedDiagKeys = ConcurrentHashMap.newKeySet();

    private volatile Object mc;
    private volatile Object serverRef;
    private volatile Thread clientThread;
    private volatile Thread serverThread;
    private final Map<Object, Integer> jeiMenuRevisions =
        Collections.synchronizedMap(new WeakHashMap<Object, Integer>());
    private final HostCoreRuntime.JeiPayloadHandler jeiPayloadHandler17 =
        new HostCoreRuntime.JeiPayloadHandler() {
            @Override
            public boolean onJeiPayload(long senderPlayerId, String channel, byte[] payload, int off, int len) {
                return handleJeiCustomPayloadWithSender(null, senderPlayerId, senderPlayerId != 0L, channel, payload, off, len);
            }
        };
    private final HostCoreRuntime.JeiRecipeResolver defaultJeiRecipeResolver17 =
        new HostCoreRuntime.JeiRecipeResolver() {
            @Override
            public HostCoreRuntime.ResolvedJeiRecipe resolveRecipe(
                int recipeId, long categoryHash, VanillaJeiTransferBridge.VanillaMenuLayout layout
            ) {
                HostCoreRuntime.ResolvedJeiRecipe fromClot = rt.resolveMrcpJeiRecipe(recipeId, categoryHash, layout);
                if (fromClot != null) {
                    return fromClot;
                }
                return resolveCraftingManagerRecipe17(recipeId, categoryHash, layout);
            }
        };
    private final HostCoreRuntime.NetS2cSender defaultNetS2cSender17 =
        new HostCoreRuntime.NetS2cSender() {
            @Override
            public boolean sendS2c(long playerEntityId, String channel, byte[] payload, int off, int len) {
                return sendPlayerNetS2c17(playerEntityId, channel, payload, off, len);
            }
        };
    private final VanillaJeiTransferBridge.ItemIdentityResolver jeiItemResolver17 =
        new VanillaJeiTransferBridge.ItemIdentityResolver() {
            @Override
            public long itemHash(Object hostStack) {
                if (hostStack == null) {
                    return 0L;
                }
                SymHandles sh = ensureHandles(hostStack.getClass().getClassLoader());
                Object item = invokeObj0(sh.stackGetItem, hostStack);
                if (item == null) {
                    item = readObjField(sh.stackItemField, hostStack);
                }
                if (item == null) {
                    return 0L;
                }
                String id = resolveItemId(item);
                if (id == null || id.isEmpty()) {
                    return 0L;
                }
                long h = Xxh64.hash(id);
                itemHashToObj.putIfAbsent(Long.valueOf(h), item);
                return h;
            }

            @Override
            public int metaId(Object hostStack) {
                if (hostStack == null) {
                    return ComponentInternBridge.META_ID_EMPTY;
                }
                int id = rt.componentBridge().internStack(hostStack, stackSerializer);
                return id == ComponentInternBridge.META_ID_INVALID ? ComponentInternBridge.META_ID_EMPTY : id;
            }

            @Override
            public Object createStack(long itemHash, int count, int metaId) {
                if (itemHash == 0L || count <= 0) {
                    return null;
                }
                return rt.componentBridge().decodeStack(itemHash, count, metaId, stackSerializer);
            }
        };
    private volatile ClassLoader loader;
    private volatile Lwjgl2Backend lwjgl;
    private volatile NbtCodec17 nbtCodecOverride;
    private volatile RecipeRegistrar17 recipeRegistrarOverride;
    private volatile ItemIdLookup itemIdLookupOverride;
    private volatile boolean installed;
    private volatile boolean blocksRegistered;
    private volatile boolean itemsRegistered;
    private volatile boolean itemRegistryIndexed;
    private volatile boolean worldLoadBookkeepingDone;
    private volatile boolean worldSaveBookkeepingDone;
    private volatile boolean defaultResourcePackInjected;
    private volatile boolean resourcePackLoadedInReload;
    private volatile Object registeredReloadListenerRm;
    private volatile boolean registeringReloadListener;
    private final List<Object> registeredCreativeItems = new ArrayList<Object>();
    private boolean inRegisterContentBatch;
    private boolean creativeTabsDirty;
    private volatile Object creativeTabsSyncedWorld;
    private volatile List<HostKeybindBridge.KeybindSpec> mcntKeybinds = Collections.emptyList();
    private final Object keybindsLock = new Object();
    private WeakReference<Object> keybindsRegisteredOptions;
    private WeakReference<SymbolTable> keybindsRegisteredSymbols;
    private List<HostKeybindBridge.KeybindSpec> keybindsRegisteredSpecs;
    private static final HostWorldActions.EntityTypeResolver EMPTY_ENTITY_TYPE_RESOLVER_17 =
        new HostWorldActions.EntityTypeResolver() {
            @Override
            public Object resolveEntityType(int defId) {
                return null;
            }
        };
    private volatile boolean useOnTargetListenerInstalled;
    private final Object shadowLock = new Object();
    private volatile ShaderShadowPassDriver shadowDriver;
    private ShaderShadowPassDriver.ShadowGl shadowGl;
    private boolean shadowGlProbed;
    private ClassLoader shadowGlLoader;
    private boolean shadowGlTestOverride;
    private ShaderShadowPassDriver.Mc17ChunkDrawer shadowDrawer;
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
    private boolean vesselRendererNamesRegistered;
    private boolean tooltip17WidthRegistered;
    private volatile boolean portChangeListenerInstalled;
    private volatile Path lastLoadedWorldDir;
    private volatile Path lastPreLoadedWorldDir;
    private volatile long lastLoadedMcntHash;
    private volatile boolean legacyEntitiesRegistered;
    private volatile long lastLegacyMcntHash;
    private volatile boolean legacyEntityRenderersRegistered;
    private volatile boolean customEffectsFromMcnt;
    private volatile boolean vanillaCatalogPublished;
    private final Object portBusLock = new Object();
    private volatile VanillaPortBusBridge portBusBridge;
    private volatile ClassLoader portBusBridgeLoader;
    private volatile long lastStorageTransferMoved;
    private volatile byte[] lastMrcpDigest;
    private volatile int activeScreenId;
    private volatile boolean marrowScreenOpen;
    private volatile int marrowScreenId;
    private volatile boolean cursorScreenShown;
    private volatile long localPlayerEntityId;
    private volatile long mirroredPlayerEntityId;
    private volatile int mirroredPlayerInvGen;
    private volatile OffHeapRegion localPlayerInvRegion;

    private Object cursorScreen;
    private Object virtualResourcePackProxy;
    private VirtualPackV2 virtualResourcePackBackedBy;
    private ProxyBlockFactory.ProxyChildClassLoader proxyChildLoader;
    private ClassLoader proxyChildLoaderParent;
    private Class<?> proxyBlockClass;
    private Class<?> proxyTileClass;
    private Class<?> proxyItemClass;
    private Class<?> proxyBlockItemClass;
    private Class<?> proxyArmorItemClass;
    private Class<?> cursorScreenClass;
    private boolean proxyBlockUsesFactory;
    private boolean proxyItemUsesFactory;
    private boolean tileEntityMapped;
    private boolean proxyCallbacksInstalled;
    private volatile MethodHandle resolvedBlkOpaqueSet;
    private volatile MethodHandle resolvedBlkIsContainerSet;
    private volatile boolean blockBoolFieldsProbed;

    private final Object worldActionsLock = new Object();
    private volatile HostWorldActions worldActions;
    private volatile HostWorldActions.ReflectiveItemStackResolver worldActionsResolver;
    private volatile boolean hasPendingDrops;
    private static final String CFG_UI_MC_PAUSE_SCREEN = "ui.mc_pause_screen";
    private int lastHideGui = -1;
    private int lastMcPauseScreen = -1;

    private boolean splashDone;
    private volatile boolean serverFlagSet;
    private boolean virtualInputActive;
    private boolean prevBotAtk;
    private boolean prevBotUse;
    private boolean prevSynthKeyE;
    private boolean prevSynthKeyEsc;
    private boolean prevSynthKeyF1;
    private boolean camOverrideApplied;
    private Object camOverrideEntity;
    private double savedCamX;
    private double savedCamY;
    private double savedCamZ;
    private double savedPrevCamX;
    private double savedPrevCamY;
    private double savedPrevCamZ;
    private float savedCamYaw;
    private float savedCamPitch;
    private float savedPrevCamYaw;
    private float savedPrevCamPitch;

    private int prevButtons;
    private int readyFrames;
    private volatile int lastFrameFog;
    private long lastFrameNs;
    private long lastWorldFrame;
    private long lastShaderEnvFrame;
    private long frameSeq;
    private long lastKeyEventNanos = Long.MIN_VALUE;
    private int lastKeyEventKey = -1;
    private char lastKeyEventChar;
    private boolean lastKeyEventState;
    private char pendingHighSurrogate;

    // Telemetry fields readable by diagnostics and unit tests.
    private volatile int explicitTerrainAtlasTexId = -1;
    private volatile int explicitLightmapTexId = -1;
    public volatile boolean quitRequested;
    public volatile int lastHotbarSlot = -1;
    public volatile int lastMoveFlags;
    public volatile int lastBotKeys;
    public volatile int lastClickedFace = -1;
    public volatile boolean lastInteractCancelled;
    public volatile int registeredBlockCount;
    public volatile int registeredItemCount;
    public volatile int blocksPlacedCount;
    public volatile int blockedUnboundPlacements;
    public volatile int sectionsIngestedCount;
    public volatile int portMirrorsAppliedCount;

    private final IntSupplier wheelSupplier = new IntSupplier() {
        @Override
        public int getAsInt() {
            Lwjgl2Backend in = lwjgl;
            return (in != null && in.isMouseCreated()) ? in.getDWheel() : 0;
        }
    };

    private final ReusableSlotReader slotReader = new ReusableSlotReader();
    private final ComponentInternBridge.StackSerializer<Object> stackSerializer =
        new ComponentInternBridge.StackSerializer<Object>() {
            @Override
            public byte[] encodeComponents(Object stack) {
                return encodeItemStackComponents(stack);
            }

            @Override
            public Object decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
                return decodeItemStack(itemHash, count, metaId, canonicalMcp1);
            }
        };

    private final HostCoreRuntime.HeldStackMetaResolver heldStackMetaResolver17 =
        new HostCoreRuntime.HeldStackMetaResolver() {
            @Override
            public int resolveStackMetaId(Object stack) {
                if (stack == null) {
                    return ComponentInternBridge.META_ID_EMPTY;
                }
                if (stack instanceof LegacyStack) {
                    LegacyStack ls = (LegacyStack) stack;
                    if (ls.count() <= 0) {
                        return ComponentInternBridge.META_ID_EMPTY;
                    }
                    int id = rt.internLegacyStack(ls);
                    return id == ComponentInternBridge.META_ID_INVALID ? ComponentInternBridge.META_ID_EMPTY : id;
                }
                SymHandles sh = ensureHandles(stack.getClass().getClassLoader());
                if (sh != null && sh.stackSize != null && readIntField(sh.stackSize, stack, 0) <= 0) {
                    return ComponentInternBridge.META_ID_EMPTY;
                }
                return jeiItemResolver17.metaId(stack);
            }
        };

    private final WorldEventGate.DefIdResolver blockDefIdResolver = new WorldEventGate.DefIdResolver() {
        @Override
        public int resolveDefId(Object blockObj) {
            return lookupBlockDefId(blockObj);
        }
    };

    private final ProxyBlockFactory.PosResolver posResolver17 = new ProxyBlockFactory.PosResolver() {
        @Override
        public int[] resolve(Object level, Object posOrTile, int versionTag) {
            if (posOrTile instanceof int[]) {
                int[] p = (int[]) posOrTile;
                if (p.length >= 3) {
                    return new int[] { readWorldDimId(level), p[0], p[1], p[2] };
                }
            }
            if (posOrTile == null) {
                return null;
            }
            SymHandles sh = ensureHandles(posOrTile.getClass().getClassLoader());
            Object world = sh.teWorldObj != null ? readObjField(sh.teWorldObj, posOrTile) : level;
            if (world == null) {
                world = level;
            }
            int x = sh.teXCoord != null ? readIntField(sh.teXCoord, posOrTile, 0) : 0;
            int y = sh.teYCoord != null ? readIntField(sh.teYCoord, posOrTile, 0) : 0;
            int z = sh.teZCoord != null ? readIntField(sh.teZCoord, posOrTile, 0) : 0;
            return new int[] { readWorldDimId(world), x, y, z };
        }
    };

    private final ProxyItemFactory.UseOnTargetListener useOnTargetListener17 =
        new ProxyItemFactory.UseOnTargetListener() {
            @Override
            public int onUseOn(
                int defId, long idHash, ProxyItemFactory.UseOnTarget target, Object useOnContext, int versionTag
            ) {
                if (versionTag != HostAbi.MC_1_7_10 || target == null) {
                    return 0;
                }
                long actorId = 0L;
                if (target.player != null) {
                    ensureHandles(target.player.getClass().getClassLoader());
                    actorId = readEntityId(target.player);
                }
                long itemHash = idHash;
                int count = 0;
                int metaId = ComponentInternBridge.META_ID_EMPTY;
                Object stack = target.itemStack;
                if (stack != null) {
                    SymHandles sh = ensureHandles(stack.getClass().getClassLoader());
                    count = Math.max(0, readIntField(sh.stackSize, stack, 0));
                    if (itemHash == 0L) {
                        itemHash = jeiItemResolver17.itemHash(stack);
                    }
                    metaId = jeiItemResolver17.metaId(stack);
                }
                if (target.hasHitPos) {
                    rt.writeUseOnTarget(
                        actorId, itemHash, target.pos64(), target.face, target.interactFlags(), count, metaId
                    );
                } else {
                    rt.writeUntargetedItemAction(actorId, itemHash, target.interactFlags(), count, metaId);
                }
                return 0;
            }
        };

    private final ProxyBlockFactory.StackCodec stackCodec17 = new ProxyBlockFactory.StackCodec() {
        @Override
        public Object emptyStack(int versionTag) {
            return null;
        }

        @Override
        public Object toStack(PortMirrorContainer.Slot slot, int versionTag) {
            if (slot == null || slot.isEmpty() || slot.kind != PortMirrorContainer.PORT_KIND_ITEM) {
                return null;
            }
            int count = (int) Math.min(64L, Math.max(0L, slot.amount));
            if (count <= 0) {
                return null;
            }
            return rt.componentBridge().decodeStack(slot.resourceHash, count, slot.metaId, stackSerializer);
        }

        @Override
        public long[] fromStack(Object stack, int versionTag) {
            if (stack == null) {
                return null;
            }
            SymHandles sh = ensureHandles(stack.getClass().getClassLoader());
            int count = readIntField(sh.stackSize, stack, 0);
            if (count <= 0) {
                return null;
            }
            Object item = invokeObj0(sh.stackGetItem, stack);
            if (item == null) {
                item = readObjField(sh.stackItemField, stack);
            }
            if (item == null) {
                return null;
            }
            String id = resolveItemId(item);
            if (id == null || id.isEmpty()) {
                return null;
            }
            long itemHash = Xxh64.hash(id);
            itemHashToObj.put(Long.valueOf(itemHash), item);
            int metaId = rt.componentBridge().internStack(stack, stackSerializer);
            if (metaId == ComponentInternBridge.META_ID_INVALID) {
                diag.warn("MC17_PORT_META_INTERN_FAIL", "Failed interning port stack metadata for " + id);
                metaId = ComponentInternBridge.META_ID_EMPTY;
            }
            return new long[] { itemHash, Integer.toUnsignedLong(metaId), count };
        }
    };

    private final PortMirrorContainer.ChangeListener portChangeListener = new PortMirrorContainer.ChangeListener() {
        @Override
        public void onSlotChanged(PortMirrorContainer container, int localIdx, PortMirrorContainer.Slot slot) {
            if (container != null) {
                appliedPortGenerations.put(container.getKey(), Integer.valueOf(container.getGeneration()));
                pushServerEvent(HostAbi.EV_INVENTORY_DELTA, 1, container.getX(), container.getY(), container.getZ());
            }
        }

        @Override
        public void onPortReplaced(PortMirrorContainer container) {
            if (container != null) {
                appliedPortGenerations.put(container.getKey(), Integer.valueOf(container.getGeneration()));
                pushServerEvent(HostAbi.EV_INVENTORY_DELTA, 1, container.getX(), container.getY(), container.getZ());
            }
        }
    };

    /** Creates a 1.7.10 adapter bound to {@code runtime} and its active {@link SymbolTable}. */
    public MinecraftAdapter17(HostCoreRuntime runtime) {
        this(runtime, Objects.requireNonNull(runtime, "runtime").symbolTable());
    }

    /** Creates a 1.7.10 adapter bound to {@code runtime} and an explicit {@link SymbolTable}. */
    public MinecraftAdapter17(HostCoreRuntime runtime, SymbolTable symbols) {
        this.rt = Objects.requireNonNull(runtime, "runtime");
        this.symbols = Objects.requireNonNull(symbols, "symbols");
        this.diag = runtime.diagnostics();
        this.h = new SymHandles(symbols, diag, loggedDiagKeys, null);
        this.nbtCodecOverride = null;
        this.recipeRegistrarOverride = null;
    }

    /** Returns the backing {@link HostCoreRuntime}. */
    public HostCoreRuntime runtime() {
        return rt;
    }

    /** Returns the active {@link SymbolTable}. */
    public SymbolTable symbols() {
        return symbols;
    }

    /** Returns the active {@link WorldIdMap17} owned by {@link HostCoreRuntime}. */
    public WorldIdMap17 worldIdMap() {
        return rt.worldIdMap17();
    }

    /** Returns the shared 1.7.10 {@link ComponentInternBridge.StackSerializer}. */
    public ComponentInternBridge.StackSerializer<Object> stackSerializer() {
        return stackSerializer;
    }

    /** Returns the signed count moved by the most recent {@code CMD_STORAGE_TRANSFER}. */
    public long lastStorageTransferMoved() {
        return lastStorageTransferMoved;
    }

    /** Returns the lazily bound {@link VanillaPortBusBridge}, or {@code null} when unavailable. */
    public VanillaPortBusBridge vanillaPortBusBridge() {
        ClassLoader cl = this.loader != null ? this.loader : MinecraftAdapter17.class.getClassLoader();
        return ensurePortBusBridge(cl);
    }

    /** Returns the lazily created {@link HostWorldActions} instance for 1.7.10 commands. */
    public HostWorldActions worldActions() {
        return ensureWorldActions(this.serverRef != null ? this.serverRef : this.mc);
    }

    private HostWorldActions ensureWorldActions(Object hint) {
        HostWorldActions existing = this.worldActions;
        if (existing != null) {
            return existing;
        }
        synchronized (worldActionsLock) {
            existing = this.worldActions;
            if (existing != null) {
                return existing;
            }
            ClassLoader cl = hint != null ? hint.getClass().getClassLoader() : this.loader;
            if (cl == null && this.mc != null) {
                cl = this.mc.getClass().getClassLoader();
            }
            if (cl == null && this.serverRef != null) {
                cl = this.serverRef.getClass().getClassLoader();
            }
            HostWorldActions.ReflectiveItemStackResolver resolver =
                new HostWorldActions.ReflectiveItemStackResolver(
                    HostAbi.MC_1_7_10, symbols, cl, rt.componentBridge(), null, rt.legacyComponentSerializer(), diag);
            for (Map.Entry<Long, Object> e : itemHashToObj.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    resolver.registerItemByHash(e.getKey().longValue(), e.getValue());
                }
            }
            for (RegisteredBinding b : itemBindings.values()) {
                if (b != null && b.name != null && b.obj != null) {
                    resolver.registerItem(b.name, b.obj);
                }
            }
            HostWorldActions created = new HostWorldActions(HostAbi.MC_1_7_10, symbols, cl, resolver, diag);
            this.worldActionsResolver = resolver;
            this.worldActions = created;
            return created;
        }
    }

    /** Queries the face-filtered vanilla container summary at {@code (dim, x, y, z, face)}. */
    public VanillaPortBusBridge.ContainerSummary queryVanillaPort(int dim, int x, int y, int z, int face) {
        Object srv = activeServer();
        if (srv == null || h.srvWorldForDim == null) {
            return VanillaPortBusBridge.ContainerSummary.absent(face, false);
        }
        Object world = invokeObjInt(h.srvWorldForDim, srv, dim);
        if (world == null) {
            return VanillaPortBusBridge.ContainerSummary.absent(face, false);
        }
        VanillaPortBusBridge bridge = ensurePortBusBridge(world.getClass().getClassLoader());
        return bridge != null
            ? bridge.queryWorldSummary(world, x, y, z, face)
            : VanillaPortBusBridge.ContainerSummary.absent(face, false);
    }

    /** Builds the resolved {@link Mc17PatchPlan} matching this runtime's mode and mappings. */
    public Mc17PatchPlan buildPatchPlan() {
        return Mc17PatchPlan.resolve(symbols, rt.isHeadless(), rt.isDedicatedServer(), diag);
    }

    /** Installs a custom {@link Lwjgl2Backend} (primarily for headless unit tests). */
    public void setLwjgl2Backend(Lwjgl2Backend backend) {
        this.lwjgl = backend;
    }

    /** Installs a custom {@link NbtCodec17} (defaults to {@code CompressedStreamTools} via {@link SymbolTable}). */
    public void setNbtCodec(NbtCodec17 codec) {
        this.nbtCodecOverride = codec;
    }

    /** Installs a custom {@link RecipeRegistrar17} (defaults to {@code CraftingManager}/{@code FurnaceRecipes}). */
    public void setRecipeRegistrar(RecipeRegistrar17 registrar) {
        this.recipeRegistrarOverride = registrar;
    }

    /** Installs a custom {@link ItemIdLookup} (defaults to {@code Item.itemRegistry} via {@link SymbolTable}). */
    public void setItemIdLookup(ItemIdLookup lookup) {
        this.itemIdLookupOverride = lookup;
    }

    /** Sets explicit {@code ClassLoader} for binding Minecraft classes before {@link #onInit} runs. */
    public void bindClassLoader(ClassLoader cl) {
        if (cl != null) {
            this.loader = cl;
            ensureHandles(cl);
        }
    }

    /** Overrides the reported terrain atlas and lightmap GL texture IDs (pass {@code -1} to clear override). */
    public void setExplicitTextureIds(int terrainAtlasTexId, int lightmapTexId) {
        this.explicitTerrainAtlasTexId = terrainAtlasTexId;
        this.explicitLightmapTexId = lightmapTexId;
    }

    /** Returns the currently active Marrow screen ID ({@code 0} when no Marrow screen is open). */
    public int activeScreenId() {
        return activeScreenId;
    }

    /** Returns {@code true} while a Marrow-owned GUI screen is open on this client. */
    public boolean isMarrowScreenOpen() {
        return marrowScreenOpen;
    }

    /** Returns the currently tracked Marrow screen ID ({@code 0} when closed). */
    public int marrowScreenId() {
        return marrowScreenId;
    }

    /** Sets the local player entity ID used to mirror the 42-slot inventory into {@code HF_PLAYER_INV_ADDR}. */
    public void setLocalPlayerEntityId(long entityId) {
        this.localPlayerEntityId = entityId;
    }

    /** Returns {@code true} if {@code OUT_CAMERA_OVERRIDE} is currently applied to the view entity. */
    public boolean isCameraOverrideApplied() {
        return camOverrideApplied;
    }

    /** Wires this adapter into {@link HostCoreRuntime} and the bootstrap {@link MarrowBridge}. */
    public synchronized void install() {
        rt.setBlockDefIdResolver(blockDefIdResolver);
        rt.setHeldStackMetaResolver(heldStackMetaResolver17);
        rt.setServerCommandListener(this);
        rt.setClientCommandListener(this);
        rt.setJeiPayloadHandler(jeiPayloadHandler17);
        rt.installDefaultJeiRecipeResolver(defaultJeiRecipeResolver17);
        rt.installDefaultNetS2cSender(defaultNetS2cSender17);
        rt.setShaderDisableListener(shadowDisableCallback);
        rt.installIntoBridge();
        installProxyCallbacks17();
        PortMirrorContainer.Store store = rt.portStore();
        if (store != null) {
            store.setChangeListener(portChangeListener);
            portChangeListenerInstalled = true;
        }
        OffHeapRegion existingRing = rt.chunkIngestRingIfAllocated();
        if (existingRing != null) {
            publishChunkIngestRingAddress(existingRing);
        }
        MarrowBridge.errorSink = this;
        MarrowBridge.dispatcher = this;
        MarrowBridge.hooks17 = this;
        SymbolTable.Entry guiWidth = symbols.findField(MC_GUI_SCREEN, "width");
        if (guiWidth != null && guiWidth.name() != null && !guiWidth.name().isEmpty()) {
            MarrowBridge.registerTooltip17WidthField(guiWidth.name());
            tooltip17WidthRegistered = true;
        }
        installed = true;
        syncBridgeState();
    }

    /** Detaches this adapter from {@link MarrowBridge} and {@link HostCoreRuntime}. */
    public synchronized void uninstall() {
        installed = false;
        restoreCameraOverrideIfActive();
        if (portChangeListenerInstalled) {
            PortMirrorContainer.Store store = rt.portStore();
            if (store != null) {
                store.setChangeListener(null);
            }
            portChangeListenerInstalled = false;
        }
        appliedPortGenerations.clear();
        uninstallProxyCallbacks17();
        virtualResourcePackProxy = null;
        virtualResourcePackBackedBy = null;
        defaultResourcePackInjected = false;
        resourcePackLoadedInReload = false;
        registeredReloadListenerRm = null;
        registeringReloadListener = false;
        creativeTabsSyncedWorld = null;
        resetKeybindRegistrationState();
        this.lastMcPauseScreen = -1;
        rt.setShaderDisableListener(null);
        requestDestroyShadowResources(true);
        clientThread = null;
        pendingClientOutFlags.set(0);
        virtualInputActive = false;
        prevBotAtk = false;
        prevBotUse = false;
        prevSynthKeyE = false;
        prevSynthKeyEsc = false;
        prevSynthKeyF1 = false;
        marrowScreenOpen = false;
        marrowScreenId = 0;
        activeScreenId = 0;
        cursorScreenShown = false;
        if (MarrowBridge.dispatcher == this) {
            MarrowBridge.dispatcher = null;
        }
        if (MarrowBridge.hooks17 == this) {
            MarrowBridge.hooks17 = null;
        }
        if (MarrowBridge.errorSink == this) {
            MarrowBridge.errorSink = null;
        }
        rt.setServerCommandListener(null);
        rt.setClientCommandListener(null);
        if (rt.heldStackMetaResolver() == heldStackMetaResolver17) {
            rt.setHeldStackMetaResolver(null);
        }
        if (rt.jeiPayloadHandler() == jeiPayloadHandler17) {
            rt.setJeiPayloadHandler(null);
        }
        rt.clearDefaultJeiRecipeResolver(defaultJeiRecipeResolver17);
        rt.clearDefaultNetS2cSender(defaultNetS2cSender17);
        serverThread = null;
        jeiMenuRevisions.clear();
        detachVesselSuiteReaders();
        if (tooltip17WidthRegistered) {
            tooltip17WidthRegistered = false;
            MarrowBridge.registerTooltip17WidthField(null);
        }
        rt.uninstallFromBridge();
    }

    /** Returns {@code true} when this adapter is actively installed on {@link MarrowBridge}. */
    public boolean isInstalled() {
        return installed;
    }

    @Override
    public void onHookError(String hook, Throwable error) {
        diag.error("MC17_BRIDGE_" + (hook != null ? hook : "UNKNOWN"), String.valueOf(error));
    }

    @Override
    public int onHook(long hookBit) {
        if (hookBit == HostAbi.HOOK_INPUT) {
            sampleKeyboardEventChar();
            if ((rt.activeHooksMask() & HostAbi.HOOK_INPUT) == 0L) {
                return 0;
            }
        } else if (hookBit == HostAbi.HOOK_ITEM_ACTION) {
            Object inst = this.mc;
            SymHandles sh = this.h;
            Thread ct = this.clientThread;
            if (inst != null && sh != null && sh.mcThePlayer != null && (ct == null || ct == Thread.currentThread())) {
                Object pl = readObjField(sh.mcThePlayer, inst);
                if (pl != null) {
                    syncHeldItem(pl, null);
                }
            }
        }
        int out = rt.dispatchIfActive(hookBit);
        if ((hookBit & HostAbi.HOOK_DOMAIN_SERVER_MASK) != 0L
            && (hookBit & HostAbi.HOOK_DOMAIN_CLIENT_MASK) == 0L) {
            return applyServerOut(out);
        }
        return applyOut(out);
    }

    @Override
    public void onModelReloadBegin() {
        rt.beginResourceReload();
    }

    @Override
    public void onInit(Object mcInst, int versionTag) {
        if (mcInst == null) {
            return;
        }
        this.clientThread = Thread.currentThread();
        this.mc = mcInst;
        this.lastHideGui = -1;
        this.lastMcPauseScreen = -1;
        rt.setClientInstance(mcInst);
        ClassLoader cl = mcInst.getClass().getClassLoader();
        this.loader = cl;
        SymHandles sh = ensureHandles(cl);

        OffHeapRegion frame = rt.hostFrame();
        int flags = frame.getInt(HostAbi.HF_HOST_FLAGS)
            | (rt.isHeadless() ? HostAbi.HOST_FLAG_HEADLESS : 0)
            | (rt.isAgentEnabled() ? HostAbi.HOST_FLAG_AGENT : 0)
            | (isMacOs() ? HostAbi.HOST_FLAG_MACOS : 0);
        // 1.7.10 runs compatibility OpenGL; never set HOST_FLAG_CORE_GL.
        flags &= ~HostAbi.HOST_FLAG_CORE_GL;
        frame.putInt(HostAbi.HF_MC_VERSION_ID, HostAbi.MC_1_7_10);
        frame.putInt(HostAbi.HF_HOST_FLAGS, flags);

        // Publish ChunkIngestRing and local PlayerInvSync mirror addresses before native init.
        ensureChunkIngestRingPublished();
        ensureLocalPlayerInvRegionPublished();

        // Ensure VirtualPackV2 IResourcePack is installed in Minecraft.defaultResourcePacks.
        syncVirtualPackNamespaces();
        injectDefaultResourcePacks(mcInst);
        Object initRm = sh.mcResourceManager != null ? readObjField(sh.mcResourceManager, mcInst) : null;
        if (initRm != null) {
            ensureReloadListenerRegistered(initRm, cl);
            if (!resourcePackLoadedInReload && virtualResourcePackProxy != null
                && sh.rmReloadResourcePack != null) {
                try {
                    sh.rmReloadResourcePack.invoke(initRm, virtualResourcePackProxy);
                    resourcePackLoadedInReload = true;
                    creativeTabsSyncedWorld = null;
                    rt.endResourceReload();
                } catch (Throwable t) {
                    reportInvokeErrorOnce("rmReloadResourcePack", t);
                }
            }
        }

        if (rt.isAgentEnabled()) {
            disablePauseOnLostFocus();
        }
        extractTarget(mcInst, null);
        rt.flushInputToHostFrame();
        rt.flushRenderToHostFrame();

        // Explicit gl_loader = 0L: gl_dispatch.c resolves wgl/glX/dlsym directly on 1.7.10.
        boolean justInitialized = false;
        synchronized (initLock) {
            if (rt.backend().isBound() && !rt.isInitialized()) {
                justInitialized = rt.init(0L);
            }
        }
        if (justInitialized) {
            rt.setClientInstance(mcInst);
        }
        registerLegacyEntitiesAndEffectsIfNeeded(cl);
        if (!rt.isDedicatedServer()) {
            registerLegacyEntityRenderersIfNeeded(cl);
            attachVesselSuiteReaders(cl, sh);
            maybeRegisterKeybindsForMinecraft(mcInst);
        }
        publishVanillaRegistryCatalogIfNeeded(cl);
        syncBridgeState();
        lastFrameNs = System.nanoTime();
    }

    @Override
    public void onTick(Object mcInst, int versionTag) {
        this.clientThread = Thread.currentThread();
        if (mc == null && mcInst != null) {
            onInit(mcInst, versionTag);
        }
        if (rt.isAgentEnabled()) {
            disablePauseOnLostFocus();
        }
        maybeRegisterKeybindsForMinecraft(mcInst);
        maybePopulateCreativeTabsOnTick(mcInst);
        if (!rt.isInitialized()) {
            return;
        }
        boolean wasMarrowScreenOpen = this.marrowScreenOpen;
        Object activeMc = mcInst != null ? mcInst : mc;
        if (activeMc != null && this.h != null && this.h.guiDoesPause != null) {
            syncMcPauseScreen(readObjField(this.h.mcCurrentScreen, activeMc));
        }
        pollInput();
        rt.flushInputToHostFrame();
        int pending = consumeFrameOut();
        int queued = pendingClientOutFlags.getAndSet(0);
        int out = pending | queued | rt.onClientTick(mcInst, HostAbi.MC_1_7_10) | consumeFrameOut();
        applyOut(out, wasMarrowScreenOpen);
        if ((out & HostAbi.OUT_MOVEMENT_OVERRIDE) == 0) {
            if (virtualInputActive) {
                releaseVirtualInput();
            }
            prevSynthKeyE = false;
            prevSynthKeyEsc = false;
            prevSynthKeyF1 = false;
        }
    }

    @Override
    public void onShutdown(Object mcInst) {
        restoreCameraOverrideIfActive();
        if (worldLoadBookkeepingDone && !worldSaveBookkeepingDone && !rt.isShutdown()) {
            Path dir = resolveWorldDirectory(serverRef);
            if (dir != null) {
                handleWorldSave(serverRef, dir);
            }
        }
        shaderEnvSyncedThisFrame = false;
        clearPortBusTracked();
        requestDestroyShadowResources(true);
        clearPendingDrops();
        this.lastHideGui = -1;
        this.lastMcPauseScreen = -1;
        clearUseOnTargetListener17();
        detachVesselSuiteReaders();
        rt.shutdown();
        rt.hostFrame().putLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, 0L);
        clientThread = null;
        pendingClientOutFlags.set(0);
        virtualInputActive = false;
        prevBotAtk = false;
        prevBotUse = false;
        prevSynthKeyE = false;
        prevSynthKeyEsc = false;
        prevSynthKeyF1 = false;
        marrowScreenOpen = false;
        marrowScreenId = 0;
        activeScreenId = 0;
        cursorScreenShown = false;
        creativeTabsSyncedWorld = null;
        resetKeybindRegistrationState();
    }

    @Override
    public void onResize(Object target, int width, int height) {
        int rawGuiScale = readRawGuiScale(mc);
        float pixelScale = readPixelScale();
        int dw = width > 0 ? width : readIntField(h.mcDisplayWidth, mc, 0);
        int dh = height > 0 ? height : readIntField(h.mcDisplayHeight, mc, 0);
        if (dw > 0 && dh > 0) {
            Viewport vp = rt.inputNormalizer().updateLwjgl2Viewport(dw, dh, pixelScale, rawGuiScale);
            rt.flushInputToHostFrame();
            rt.onResize(target, vp.fbWidth, vp.fbHeight);
            applyOut(rt.dispatchIfActive(HostAbi.HOOK_RESIZE));
        }
    }

    /**
     * Start-of-frame render hook.
     *
     * <p>Intentionally NEVER invokes {@code pollControl} so 1.7.10 cold HUD capture remains
     * deterministic (10/10) with {@code fboEnable:true}.
     */
    @Override
    public void onFrameBegin(Object mcInst) {
        this.clientThread = Thread.currentThread();
        if (mc == null && mcInst != null) {
            this.mc = mcInst;
            this.loader = mcInst.getClass().getClassLoader();
            ensureHandles(this.loader);
        }
        shadowPassRanThisFrame = false;
        shaderEnvSyncedThisFrame = false;
        if (shadowDestroyPending) {
            requestDestroyShadowResources(false);
        }
        frameSeq++;
        long now = System.nanoTime();
        float dt = lastFrameNs == 0L ? 0.0f : (float) ((now - lastFrameNs) * 1e-9d);
        lastFrameNs = now;
        rt.hostFrame().putFloat(HostAbi.HF_DT_SEC, dt);

        float pt = readPartialTick();
        if (pt >= 0.0f) {
            rt.renderFrameSync().setPartialTick(pt);
        }
        Object activeMc = mcInst != null ? mcInst : mc;
        extractTarget(activeMc, null);
        Object curScr = (activeMc != null && this.h != null) ? readObjField(this.h.mcCurrentScreen, activeMc) : null;
        rt.hostFrame().putInt(
            HostAbi.HF_MC_SCREEN_OPEN,
            ((curScr != null && curScr != cursorScreen) || isMarrowScreenOpen()) ? 1 : 0);
        syncHideGui(activeMc);
        syncMcPauseScreen(curScr);
        if (rt.isShaderPackActive()) {
            syncShaderEnvironment(activeMc, pt >= 0.0f ? pt : 0.0f);
        }
        if (shadowDriver != null && activeMc != null && this.h != null && this.h.mcTheWorld != null
            && readObjField(this.h.mcTheWorld, activeMc) == null) {
            requestDestroyShadowResources(false);
        }
        // HostCoreRuntime.onFrameBegin resets the per-frame wheel latch, flushes input/render,
        // dispatches HOOK_FRAME_BEGIN, syncs client outputs, and drains client commands
        // without calling backend.pollControl.
        boolean wasMarrowScreenOpen = this.marrowScreenOpen;
        int out = rt.onFrameBegin(mcInst);
        OffHeapRegion frame = rt.hostFrame();
        forwardVesselBeginFrame(frame);
        rt.onShaderFrameBegin(frame != null ? frame.address() : 0L);
        try {
            applyOut(out, wasMarrowScreenOpen);
        } catch (Throwable t) {
            rt.onShaderFrameEnd();
            throw t;
        }
    }

    @Override
    public void onFrameEnd(Object mcInst) {
        this.clientThread = Thread.currentThread();
        int out;
        try {
            out = rt.onFrameEnd(mcInst);
        } finally {
            shaderEnvSyncedThisFrame = false;
            rt.onShaderFrameEnd();
        }
        applyOut(out);
    }

    /** Releases any managed shadow framebuffer target and notifies Vessel on world unload. */
    public void onWorldUnload() {
        shaderEnvSyncedThisFrame = false;
        requestDestroyShadowResources(false);
        clearPendingDrops();
        jeiMenuRevisions.clear();
        OffHeapRegion frame = rt.hostFrame();
        int dim = frame != null ? frame.getInt(HostAbi.HF_DIMENSION_ID) : 0;
        VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
        if (opLookup != null) {
            opLookup.unloadWorld(dim);
        }
        rt.onWorldUnload(dim);
    }

    private void forwardVesselBeginFrame(OffHeapRegion frame) {
        RenderFrameSync rfs = rt.renderFrameSync();
        Viewport vp = rt.inputNormalizer().getCurrentViewport();
        float aspect = (vp.fbWidth > 0 && vp.fbHeight > 0)
            ? ((float) vp.fbWidth / (float) vp.fbHeight)
            : (16.0f / 9.0f);
        int dim = frame != null ? frame.getInt(HostAbi.HF_DIMENSION_ID) : 0;
        long frameIdx = frame != null ? frame.getLong(HostAbi.HF_FRAME_INDEX) : rt.frameCount();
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

    private static MethodHandle adaptOpt(MethodHandle mh, MethodType mt) {
        return mh != null ? mh.asType(mt) : null;
    }

    private void attachVesselSuiteReaders(ClassLoader cl, final SymHandles sh) {
        if (sh == null) {
            return;
        }
        VesselSuite suite = VesselSuite.getInstance();
        synchronized (vesselLock) {
            VesselSuite.EntityAabbReader nextEntity = buildVesselEntityReader(sh);
            if (suite != null && (suite.entityAabbReader() == null || suite.entityAabbReader() == vesselEntityReader)) {
                suite.setEntityAabbReader(nextEntity);
                vesselEntityReader = nextEntity;
            }
            VesselSuite.BlockEntityPosReader nextBe = buildVesselBeReader(sh);
            if (suite != null && (suite.blockEntityPosReader() == null || suite.blockEntityPosReader() == vesselBeReader)) {
                suite.setBlockEntityPosReader(nextBe);
                vesselBeReader = nextBe;
            }
            VesselSuite.LightmapKeyProvider nextLm = buildVesselLightmapProvider(sh);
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
                        return rt.serverTickCount();
                    }
                };
                try {
                    VesselLiveReaders.attachAllIfReady(
                        HostAbi.MC_1_7_10, symbols, cl, suite, null, tickSupplier, diag);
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
                vesselTerrainGl = HostCoreRuntime.attachVesselTerrainGl(
                    HostAbi.MC_1_7_10, cl, suite, vesselTerrainGl, diag);
                vesselHudGl = HostCoreRuntime.attachVesselHudGl(
                    HostAbi.MC_1_7_10, cl, suite, vesselHudGl, diag);
                vesselBatchSink = HostCoreRuntime.attachVesselImmediateBatchSink(
                    cl, suite, vesselBatchSink, diag);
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
                symbols,
                MC_ENTITY, null, null,
                MC_TILE_ENTITY, null, null,
                MC_RENDER_MANAGER, "entityRenderMap",
                MC_TILE_ENTITY_RENDERER_DISPATCHER, "mapSpecialRenderers",
                MC_ENTITY_PLAYER,
                null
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
            vesselEntityReader = null;
            vesselBeReader = null;
            vesselLightmapProvider = null;
            vesselServerTickKeyReader = null;
            vesselTerrainGl = null;
            vesselHudGl = null;
            vesselBatchSink = null;
            rt.clearVesselMmdl2Region(true);
            if (vesselRendererNamesRegistered) {
                vesselRendererNamesRegistered = false;
                HostCoreRuntime.resetVesselRendererMemberNames();
            }
        }
    }

    private VesselSuite.EntityAabbReader buildVesselEntityReader(final SymHandles sh) {
        final MethodHandle getBb = adaptOpt(sh.entBoundingBox, MT_O_O);
        final MethodHandle minX = adaptOpt(sh.aabbMinX, MT_D_O);
        final MethodHandle minY = adaptOpt(sh.aabbMinY, MT_D_O);
        final MethodHandle minZ = adaptOpt(sh.aabbMinZ, MT_D_O);
        final MethodHandle maxX = adaptOpt(sh.aabbMaxX, MT_D_O);
        final MethodHandle maxY = adaptOpt(sh.aabbMaxY, MT_D_O);
        final MethodHandle maxZ = adaptOpt(sh.aabbMaxZ, MT_D_O);
        if (getBb == null || minX == null || minY == null || minZ == null
            || maxX == null || maxY == null || maxZ == null) {
            return null;
        }
        final Class<?> clsEntity = sh.clsEntity;
        final MethodHandle ignoreFrustum = adaptOpt(sh.entIgnoreFrustumCheck, MT_Z_O);
        final MethodHandle posX = adaptOpt(sh.entPosX, MT_D_O);
        final MethodHandle posY = adaptOpt(sh.entPosY, MT_D_O);
        final MethodHandle posZ = adaptOpt(sh.entPosZ, MT_D_O);
        return new VesselSuite.EntityAabbReader() {
            @Override
            public boolean readEntityAabb(Object entity, double[] outMinMax6) {
                if (entity == null || outMinMax6 == null || outMinMax6.length < 6
                    || (clsEntity != null && !clsEntity.isInstance(entity))) {
                    return false;
                }
                try {
                    if (ignoreFrustum != null && (boolean) ignoreFrustum.invokeExact(entity)) {
                        return false;
                    }
                    Object bb = getBb.invokeExact(entity);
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
                    reportInvokeErrorOnce("vessel.entityAabb", t);
                    return false;
                }
            }

            @Override
            public int readCullFlags(Object entity) {
                if (entity == null || ignoreFrustum == null
                    || (clsEntity != null && !clsEntity.isInstance(entity))) {
                    return VesselPatchHooks.CULL_FLAG_NONE;
                }
                try {
                    return (boolean) ignoreFrustum.invokeExact(entity)
                        ? VesselPatchHooks.CULL_FLAG_ALWAYS_VISIBLE
                        : VesselPatchHooks.CULL_FLAG_NONE;
                } catch (Throwable t) {
                    reportInvokeErrorOnce("vessel.entityCullFlags", t);
                    return VesselPatchHooks.CULL_FLAG_NONE;
                }
            }
        };
    }

    private VesselSuite.BlockEntityPosReader buildVesselBeReader(final SymHandles sh) {
        final MethodHandle getX = adaptOpt(sh.teXCoord, MT_I_O);
        final MethodHandle getY = adaptOpt(sh.teYCoord, MT_I_O);
        final MethodHandle getZ = adaptOpt(sh.teZCoord, MT_I_O);
        if (getX == null || getY == null || getZ == null) {
            return null;
        }
        final Class<?> clsTe = sh.clsTileEntity;
        return new VesselSuite.BlockEntityPosReader() {
            @Override
            public boolean readBlockEntityPos(Object blockEntity, int[] outXyz3) {
                if (blockEntity == null || outXyz3 == null || outXyz3.length < 3
                    || (clsTe != null && !clsTe.isInstance(blockEntity))) {
                    return false;
                }
                try {
                    outXyz3[0] = (int) getX.invokeExact(blockEntity);
                    outXyz3[1] = (int) getY.invokeExact(blockEntity);
                    outXyz3[2] = (int) getZ.invokeExact(blockEntity);
                    return true;
                } catch (Throwable t) {
                    reportInvokeErrorOnce("vessel.bePos", t);
                    return false;
                }
            }
        };
    }

    private VesselSuite.LightmapKeyProvider buildVesselLightmapProvider(final SymHandles sh) {
        final MethodHandle getWorld = adaptOpt(sh.mcTheWorld, MT_O_O);
        final MethodHandle getPlayer = adaptOpt(sh.mcThePlayer, MT_O_O);
        final MethodHandle getSettings = adaptOpt(sh.mcGameSettings, MT_O_O);
        final MethodHandle getEr = adaptOpt(sh.mcEntityRenderer, MT_O_O);
        final MethodHandle getProvider = adaptOpt(sh.worldProvider, MT_O_O);
        final MethodHandle getDimId = adaptOpt(sh.providerDimId, MT_I_O);
        final MethodHandle getTime = adaptOpt(sh.worldGetTime, MT_J_O);
        final MethodHandle getRain = adaptOpt(sh.worldGetRain, MT_F_OF);
        final MethodHandle getThunder = adaptOpt(sh.worldGetThunder, MT_F_OF);
        final MethodHandle getGamma = adaptOpt(sh.optGamma, MT_F_O);
        final MethodHandle getNvPotion = adaptOpt(sh.potionNightVisionGet, MT_O_);
        final MethodHandle isPotionActive = adaptOpt(sh.livingIsPotionActive, MT_Z_OO);
        final MethodHandle getNvBrightness = adaptOpt(sh.erGetNightVisionBrightness, MT_F_OOF);
        final MethodHandle getActiveEffect = adaptOpt(sh.livingGetActivePotionEffect, MT_O_OO);
        final MethodHandle getEffectDur = adaptOpt(sh.potionEffectGetDuration, MT_I_O);
        final MethodHandle getSkyFlash = adaptOpt(sh.worldLastLightningBolt, MT_I_O);
        final boolean ready = getWorld != null && getPlayer != null && getSettings != null
            && getProvider != null && getDimId != null && getTime != null
            && getRain != null && getThunder != null && getGamma != null
            && getNvPotion != null && isPotionActive != null && getSkyFlash != null;
        return new VesselSuite.LightmapKeyProvider() {
            @Override
            public boolean readLightmapEnvKey(float partialTick, long[] outEnvKey1) {
                if (!ready || !Float.isFinite(partialTick) || outEnvKey1 == null || outEnvKey1.length < 1) {
                    return false;
                }
                Object inst = mc;
                if (inst == null) {
                    return false;
                }
                try {
                    Object world = getWorld.invokeExact(inst);
                    Object player = getPlayer.invokeExact(inst);
                    Object settings = getSettings.invokeExact(inst);
                    if (world == null || player == null || settings == null) {
                        return false;
                    }
                    int skyFlash = (int) getSkyFlash.invokeExact(world);
                    if (skyFlash > 0) {
                        return false;
                    }
                    Object provider = getProvider.invokeExact(world);
                    if (provider == null) {
                        return false;
                    }
                    int dim = (int) getDimId.invokeExact(provider);
                    long worldTime = (long) getTime.invokeExact(world);
                    float pt = Math.max(0.0f, Math.min(1.0f, partialTick));
                    float rain = (float) getRain.invokeExact(world, pt);
                    float thunder = (float) getThunder.invokeExact(world, pt);
                    float gamma = (float) getGamma.invokeExact(settings);
                    float nightVision = 0.0f;
                    Object nvPotion = getNvPotion.invokeExact();
                    if (nvPotion == null) {
                        return false;
                    }
                    if ((boolean) isPotionActive.invokeExact(player, nvPotion)) {
                        nightVision = 1.0f;
                        if (getEr != null && getNvBrightness != null) {
                            Object er = getEr.invokeExact(inst);
                            if (er != null) {
                                float f = (float) getNvBrightness.invokeExact(er, player, pt);
                                if (Float.isFinite(f)) {
                                    nightVision = Math.max(0.0f, Math.min(1.0f, f));
                                }
                            }
                        } else if (getActiveEffect != null && getEffectDur != null) {
                            Object eff = getActiveEffect.invokeExact(player, nvPotion);
                            if (eff != null) {
                                int dur = (int) getEffectDur.invokeExact(eff);
                                nightVision = nightVisionFromDuration(dur, pt);
                            }
                        }
                    }
                    // Darkness effect was introduced in 1.19 and does not exist in 1.7.10.
                    return HostCoreRuntime.computeLightmapEnvKey(
                        dim, worldTime, rain, thunder, gamma, nightVision, 0.0f, skyFlash, outEnvKey1);
                } catch (Throwable t) {
                    reportInvokeErrorOnce("vessel.lightmapKey", t);
                    return false;
                }
            }
        };
    }

    private void syncHideGui(Object mcInst) {
        SymHandles sh = this.h;
        if (mcInst == null || sh == null || sh.mcGameSettings == null || sh.optHideGui == null) {
            return;
        }
        Object opt = readObjField(sh.mcGameSettings, mcInst);
        if (opt == null) {
            return;
        }
        boolean hidden = readBoolField(sh.optHideGui, opt, false);
        int state = hidden ? 1 : 0;
        if (state != this.lastHideGui) {
            NativeBackend backend = rt.backend();
            if (backend.isBound() && !rt.isShutdown()) {
                if (backend.setConfig(0L, "hud.hidden", hidden ? "1" : "0") == 0) {
                    this.lastHideGui = state;
                }
            }
        }
    }

    private void syncMcPauseScreen(Object screen) {
        SymHandles sh = this.h;
        if (sh == null || sh.guiDoesPause == null) {
            return;
        }
        Object vanilla = (screen != null && screen != cursorScreen) ? screen : null;
        boolean paused = false;
        if (vanilla != null) {
            try {
                Object v = sh.guiDoesPause.invoke(vanilla);
                paused = v instanceof Boolean && ((Boolean) v).booleanValue();
            } catch (ClassCastException e) {
                return;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                reportInvokeErrorOnce("guiDoesPause", t);
                return;
            }
        }
        int state = paused ? 1 : 0;
        if (state != this.lastMcPauseScreen) {
            NativeBackend backend = rt.backend();
            if (backend.isBound() && !rt.isShutdown()) {
                if (backend.setConfig(0L, CFG_UI_MC_PAUSE_SCREEN, paused ? "1" : "0") == 0) {
                    this.lastMcPauseScreen = state;
                }
            }
        }
    }

    @Override
    public void onWorldPre(Object entityRenderer, float partialTick) {
        this.clientThread = Thread.currentThread();
        if (!rt.isInitialized()) {
            maybeRunShadowPass(partialTick);
            return;
        }
        rt.renderFrameSync().setPartialTick(partialTick);
        rt.syncClientOutputs(0);
        extractTarget(mc, entityRenderer);
        extractWorld(partialTick);
        applyActiveCameraOverrideFromFrame();
        captureGlMatrices();
        if (rt.isShaderPackActive()) {
            syncShaderEnvironmentColors17(entityRenderer, partialTick);
        }
        rt.flushRenderToHostFrame();
        rt.syncShaderUniforms();
        maybeRunShadowPass(partialTick);
        applyOut(rt.dispatchIfActive(HostAbi.HOOK_WORLD_GBUFFER));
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

    private void maybeRunShadowPass(float partialTick) {
        if (inShadowPass) {
            return;
        }
        ShaderGbufferBridge gb = rt.shaderGbufferBridge();
        if (gb == null || !gb.isEnabled() || !ShaderShadowPassDriver.hasShadowProgram(gb)) {
            if (shadowDestroyPending || hasManagedShadowTarget()) {
                requestDestroyShadowResources(false);
            }
            return;
        }
        if (shadowDestroyPending) {
            requestDestroyShadowResources(false);
        }
        long curFrame = rt.frameCount();
        if (shadowPassRanThisFrame && (curFrame == 0L || lastShadowPassFrame == curFrame)) {
            return;
        }
        Object activeMc = this.mc;
        SymHandles sh = this.h;
        Object rg = (activeMc != null && sh != null && sh.mcRenderGlobal != null)
            ? readObjField(sh.mcRenderGlobal, activeMc) : null;
        if (rg == null) {
            return;
        }
        ClassLoader cl = this.loader != null ? this.loader : rg.getClass().getClassLoader();
        ShaderShadowPassDriver.ShadowGl gl = resolveShadowGl(cl);
        if (gl == null) {
            return;
        }
        ShaderShadowPassDriver.Mc17ChunkDrawer drawer = resolveShadowDrawer(cl);
        if (drawer == null) {
            return;
        }
        ShaderShadowPassDriver driver = ensureShadowTarget(gb, gl);
        if (driver == null) {
            return;
        }
        shadowPassRanThisFrame = true;
        lastShadowPassFrame = curFrame;
        inShadowPass = true;
        try {
            drawer.execute(driver, gb, gl, rg, (double) partialTick, null);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportInvokeErrorOnce("ShaderShadowPassDriver.execute", t);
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
            shadowGl = ShaderShadowPassDriver.Lwjgl2ShadowGl.bind(cl, diag);
            return shadowGl;
        }
    }

    private ShaderShadowPassDriver.Mc17ChunkDrawer resolveShadowDrawer(ClassLoader cl) {
        synchronized (shadowLock) {
            if (shadowDrawerProbed && shadowDrawerLoader == cl) {
                return shadowDrawer;
            }
            SymbolTable st = rt.symbolTable();
            if (st == null || cl == null) {
                return null;
            }
            shadowDrawerLoader = cl;
            shadowDrawerProbed = true;
            shadowDrawer = ShaderShadowPassDriver.ChunkDrawFactory.bind17(st, cl, diag);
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
                this.shadowDriver = driver;
            }
            int res = gb.getShadowResolution();
            if (res <= 0) {
                res = ShaderGbufferBridge.DEFAULT_SHADOW_RESOLUTION;
            }
            int extFbo = rt.gbufferShadowFbo();
            if (extFbo <= 0) {
                OffHeapRegion frame = rt.hostFrame();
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
        Thread rtThread = this.clientThread;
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

    @Override
    public void onWorldPost(Object target, Object mv, Object proj, int versionTag) {
        this.clientThread = Thread.currentThread();
        if (!rt.isInitialized()) {
            return;
        }
        float pt = readPartialTick();
        if (pt >= 0.0f) {
            rt.renderFrameSync().setPartialTick(pt);
        }
        rt.syncClientOutputs(0);
        extractTarget(mc, target);
        extractWorld(pt >= 0.0f ? pt : 0.0f);
        applyActiveCameraOverrideFromFrame();
        captureGlMatrices();
        if (rt.isShaderPackActive()) {
            float safePt = pt >= 0.0f ? pt : 0.0f;
            if (!shaderEnvSyncedThisFrame) {
                syncShaderEnvironment(mc, safePt);
            }
            syncShaderEnvironmentColors17(target, safePt);
        }
        rt.flushRenderToHostFrame();
        rt.syncShaderUniforms();
        applyOut(rt.dispatchIfActive(HostAbi.HOOK_WORLD_RENDER_INSTANCED));
        int out = rt.onWorldPost(target, mv, proj, HostAbi.MC_1_7_10);
        applyOut(out);
    }

    private void syncShaderEnvironmentColors17(Object entityRendererHint, float partialTick) {
        SymHandles sh = this.h;
        if (sh == null) {
            return;
        }
        ShaderGbufferBridge.ShaderFrameUniforms u = rt.shaderGbufferBridge().getUniforms();
        float fogR = u.fogColor[0];
        float fogG = u.fogColor[1];
        float fogB = u.fogColor[2];
        float skyR = u.skyColor[0];
        float skyG = u.skyColor[1];
        float skyB = u.skyColor[2];
        float fogStart = u.fogStart;
        float fogEnd = u.fogEnd;
        float clampedPt = Float.isFinite(partialTick) ? Math.max(0.0f, Math.min(1.0f, partialTick)) : 0.0f;
        Object inst = this.mc;
        Object world = (inst != null && sh.mcTheWorld != null) ? readObjField(sh.mcTheWorld, inst) : null;
        boolean readFog = false;
        boolean readSky = false;
        try {
            Object er = entityRendererHint;
            if ((er == null || (sh.clsEntityRenderer != null && !sh.clsEntityRenderer.isInstance(er)))
                && inst != null && sh.mcEntityRenderer != null) {
                er = readObjField(sh.mcEntityRenderer, inst);
            }
            if (er != null && sh.erFogRGet != null && sh.erFogGGet != null && sh.erFogBGet != null
                && (sh.clsEntityRenderer == null || sh.clsEntityRenderer.isInstance(er))) {
                fogR = readFloatField(sh.erFogRGet, er, fogR);
                fogG = readFloatField(sh.erFogGGet, er, fogG);
                fogB = readFloatField(sh.erFogBGet, er, fogB);
                readFog = true;
            } else if (world != null && sh.worldGetFogColor != null
                && sh.vec3X != null && sh.vec3Y != null && sh.vec3Z != null) {
                Object fv = sh.worldGetFogColor.invoke(world, clampedPt);
                if (fv != null) {
                    fogR = (float) readDoubleField(sh.vec3X, fv, fogR);
                    fogG = (float) readDoubleField(sh.vec3Y, fv, fogG);
                    fogB = (float) readDoubleField(sh.vec3Z, fv, fogB);
                    readFog = true;
                }
            }
            if (world != null && inst != null && sh.worldGetSkyColor != null
                && sh.vec3X != null && sh.vec3Y != null && sh.vec3Z != null) {
                Object view = sh.mcRenderViewEntity != null ? readObjField(sh.mcRenderViewEntity, inst) : null;
                Object cam = view != null ? view : (sh.mcThePlayer != null ? readObjField(sh.mcThePlayer, inst) : null);
                if (cam != null) {
                    Object sv = sh.worldGetSkyColor.invoke(world, cam, clampedPt);
                    if (sv != null) {
                        skyR = (float) readDoubleField(sh.vec3X, sv, skyR);
                        skyG = (float) readDoubleField(sh.vec3Y, sv, skyG);
                        skyB = (float) readDoubleField(sh.vec3Z, sv, skyB);
                        readSky = true;
                    }
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportInvokeErrorOnce("syncShaderEnvironmentColors17", t);
        }
        if (readFog || readSky) {
            rt.setShaderEnvironmentColors(fogR, fogG, fogB, skyR, skyG, skyB, fogStart, fogEnd);
        }
    }

    @Override
    public void onFogColor(Object entityRenderer, int rgba) {
        if (entityRenderer == null || (rgba & 0xFF) == 0) {
            return;
        }
        ensureHandles(entityRenderer.getClass().getClassLoader());
        if (h.erFogRGet == null || h.erFogGGet == null || h.erFogBGet == null
            || h.erFogRSet == null || h.erFogGSet == null || h.erFogBSet == null) {
            return;
        }
        float r = MarrowBridge.blendFog(readFloatField(h.erFogRGet, entityRenderer, 0.0f), rgba, 24);
        float g = MarrowBridge.blendFog(readFloatField(h.erFogGGet, entityRenderer, 0.0f), rgba, 16);
        float b = MarrowBridge.blendFog(readFloatField(h.erFogBGet, entityRenderer, 0.0f), rgba, 8);
        writeFloatField(h.erFogRSet, entityRenderer, r);
        writeFloatField(h.erFogGSet, entityRenderer, g);
        writeFloatField(h.erFogBSet, entityRenderer, b);
        if (h.glClearColor != null) {
            try {
                h.glClearColor.invoke(r, g, b, 0.0f);
            } catch (Throwable t) {
                reportInvokeError("glClearColor", t);
            }
        }
    }

    @Override
    public void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int versionTag) {
        if (!rt.isInitialized()) {
            return;
        }
        rt.renderFrameSync().setPartialTick(pt);
        rt.hostFrame().putFloat(HostAbi.HF_PARTIAL_TICK, pt);
        Object scr = readObjField(h.mcCurrentScreen, mc);
        rt.hostFrame().putInt(
            HostAbi.HF_MC_SCREEN_OPEN,
            ((scr != null && scr != cursorScreen) || isMarrowScreenOpen()) ? 1 : 0);
        syncMcPauseScreen(scr);
        sampleKeyboardEventChar();
    }

    @Override
    public void onHud(Object target, float partialTick, int versionTag) {
        this.clientThread = Thread.currentThread();
        if (!rt.isInitialized()) {
            return;
        }
        float actualPt = partialTick > 0.0f ? partialTick : readPartialTick();
        if (actualPt >= 0.0f) {
            rt.renderFrameSync().setPartialTick(actualPt);
        }
        extractTarget(mc, null);
        if (lastWorldFrame != frameSeq) {
            extractWorld(actualPt >= 0.0f ? actualPt : 0.0f);
        }
        boolean wasMarrowScreenOpen = this.marrowScreenOpen;
        pollInput();
        rt.flushInputToHostFrame();
        rt.flushRenderToHostFrame();
        checkSplashDone();
        int out = rt.onHud2d(target, actualPt >= 0.0f ? actualPt : 0.0f, HostAbi.MC_1_7_10);
        applyOut(out, wasMarrowScreenOpen);
    }

    @Override
    public void onBeforeDisplayCreate() {
        if (!rt.isHeadless()) {
            return;
        }
        ClassLoader cl = loader != null ? loader : Thread.currentThread().getContextClassLoader();
        ensureHandles(cl);
        Lwjgl2Backend in = lwjgl;
        if (in != null) {
            in.setDisplayLocation(-10000, -10000);
        }
    }

    @Override
    public void onReloadResources(Object resourceManager, Object packList) {
        creativeTabsSyncedWorld = null;
        rt.beginResourceReload();
        try {
            ClassLoader cl = loader;
            if (cl == null && resourceManager != null) {
                cl = resourceManager.getClass().getClassLoader();
                loader = cl;
            }
            if (cl != null) {
                ensureHandles(cl);
            }
            if (resourceManager != null) {
                ensureReloadListenerRegistered(resourceManager, cl);
            }
            syncVirtualPackNamespaces();
            Object proxy = buildResourcePackProxy(cl);
            if (proxy != null) {
                if (packList != null && injectPackIntoList(packList, proxy)) {
                    resourcePackLoadedInReload = true;
                }
                if (injectDefaultResourcePacks(this.mc) && !resourcePackLoadedInReload && packList == null) {
                    resourcePackLoadedInReload = true;
                }
            }
        } finally {
            rt.endResourceReload();
            ClassLoader reloadCl = this.loader != null
                ? this.loader
                : (resourceManager != null ? resourceManager.getClass().getClassLoader() : null);
            exportVesselMmdl2IfReady(reloadCl);
            publishVanillaRegistryCatalogIfNeeded(reloadCl);
        }
    }

    private void exportVesselMmdl2IfReady(ClassLoader cl) {
        boolean[] prevOpaque = rt.vesselOpaqueByState();
        if (rt.exportAndPublishVesselMmdl2(HostAbi.MC_1_7_10, symbols, cl, null, diag)) {
            boolean[] nextOpaque = rt.vesselOpaqueByState();
            VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
            if (opLookup != null && prevOpaque != nextOpaque) {
                opLookup.clear();
            }
        }
    }

    private void ensureReloadListenerRegistered(Object resourceManager, ClassLoader cl) {
        if (resourceManager == null || registeredReloadListenerRm == resourceManager) {
            return;
        }
        SymHandles sh = this.h;
        if (sh == null || sh.clsReloadListener == null || !sh.clsReloadListener.isInterface()
            || sh.rmRegisterReloadListener == null) {
            return;
        }
        if (sh.rmRegisterReloadListener.type().parameterCount() < 1
            || !sh.rmRegisterReloadListener.type().parameterType(0).isInstance(resourceManager)) {
            return;
        }
        ClassLoader proxyCl = sh.clsReloadListener.getClassLoader();
        if (proxyCl == null) {
            proxyCl = cl != null ? cl : MinecraftAdapter17.class.getClassLoader();
        }
        registeredReloadListenerRm = resourceManager;
        try {
            Object listener = Proxy.newProxyInstance(
                proxyCl,
                new Class<?>[] { sh.clsReloadListener },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if (method.getDeclaringClass() == Object.class) {
                            String name = method.getName();
                            if ("toString".equals(name)) {
                                return "MarrowReloadListener17";
                            }
                            if ("hashCode".equals(name)) {
                                return Integer.valueOf(System.identityHashCode(proxy));
                            }
                            if ("equals".equals(name)) {
                                return Boolean.valueOf(args != null && args.length == 1 && proxy == args[0]);
                            }
                            return null;
                        }
                        if (!registeringReloadListener && method.getParameterCount() == 1
                            && method.getReturnType() == void.class) {
                            creativeTabsSyncedWorld = null;
                            rt.endResourceReload();
                            exportVesselMmdl2IfReady(MinecraftAdapter17.this.loader);
                        }
                        return null;
                    }
                });
            registeringReloadListener = true;
            try {
                sh.rmRegisterReloadListener.invoke(resourceManager, listener);
            } finally {
                registeringReloadListener = false;
            }
        } catch (Throwable t) {
            reportInvokeErrorOnce("rmRegisterReloadListener", t);
        }
    }

    @Override
    public Object[] wrapPackSources(Object[] sources, int tag) {
        if (sources == null) {
            return null;
        }
        Object proxy = buildResourcePackProxy(loader);
        if (proxy == null) {
            return sources;
        }
        Class<?> compType = sources.getClass().getComponentType();
        if (compType == null || !compType.isInstance(proxy)) {
            return sources;
        }
        for (int i = 0; i < sources.length; i++) {
            Object existing = sources[i];
            if (existing == proxy || (existing != null && VIRTUAL_PACK_NAME.equals(existing.toString()))) {
                return sources;
            }
        }
        Object[] extended = (Object[]) Array.newInstance(compType, sources.length + 1);
        System.arraycopy(sources, 0, extended, 0, sources.length);
        extended[sources.length] = proxy;
        return extended;
    }

    /** Returns {@code true} once the {@link VirtualPackV2} proxy has been injected into {@code defaultResourcePacks}. */
    public boolean isDefaultResourcePackInjected() {
        return defaultResourcePackInjected;
    }

    /**
     * Injects (or refreshes without duplicates) the {@link VirtualPackV2}-backed {@code IResourcePack}
     * proxy into {@code Minecraft.defaultResourcePacks}.
     */
    public synchronized boolean injectDefaultResourcePacks(Object mcInst) {
        Object inst = mcInst != null ? mcInst : (this.mc != null ? this.mc : lookupMinecraftInstance());
        if (inst == null) {
            return false;
        }
        ClassLoader cl = inst.getClass().getClassLoader();
        SymHandles sh = ensureHandles(cl);
        if (sh.mcDefaultResourcePacks == null) {
            logOnce("mcDefaultResourcePacks", "Minecraft.defaultResourcePacks not mapped in SymbolTable");
            return false;
        }
        Object listObj = readObjField(sh.mcDefaultResourcePacks, inst);
        if (!(listObj instanceof List<?>)) {
            return false;
        }
        Object proxy = buildResourcePackProxy(cl);
        if (proxy == null) {
            return false;
        }
        boolean present = injectPackIntoList(listObj, proxy);
        if (present) {
            defaultResourcePackInjected = true;
            if (loggedDiagKeys.add("vpack:injected")) {
                VirtualPackV2 vp = rt.getVirtualPack();
                diag.info(
                    "MC17_VPACK_INJECTED",
                    "Injected VirtualPackV2 IResourcePack into Minecraft.defaultResourcePacks (pack_format="
                        + (vp != null ? vp.packFormat() : 0) + ")");
            }
        }
        return present;
    }

    /**
     * Builds (or returns the cached) dynamic {@code IResourcePack} proxy backed by
     * {@link HostCoreRuntime#getVirtualPack()} ({@link VirtualPackV2}).
     */
    public synchronized Object buildResourcePackProxy(ClassLoader cl) {
        final VirtualPackV2 vp = rt.getVirtualPack();
        if (vp == null) {
            return null;
        }
        ClassLoader use = cl != null ? cl : (this.loader != null ? this.loader : MinecraftAdapter17.class.getClassLoader());
        final SymHandles sh = ensureHandles(use);
        if (sh.clsIResourcePack == null || !sh.clsIResourcePack.isInterface()) {
            logOnce("clsIResourcePack", "IResourcePack interface not mapped in SymbolTable");
            return null;
        }
        if (virtualResourcePackProxy != null && virtualResourcePackBackedBy == vp
            && sh.clsIResourcePack.isInstance(virtualResourcePackProxy)) {
            return virtualResourcePackProxy;
        }
        ClassLoader proxyLoader = sh.clsIResourcePack.getClassLoader();
        if (proxyLoader == null) {
            proxyLoader = use;
        }
        try {
            Object proxy = Proxy.newProxyInstance(
                proxyLoader,
                new Class<?>[] { sh.clsIResourcePack },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object p, Method m, Object[] args) throws Throwable {
                        if (m.getDeclaringClass() == Object.class) {
                            String on = m.getName();
                            if ("toString".equals(on)) {
                                return VIRTUAL_PACK_NAME;
                            }
                            if ("hashCode".equals(on)) {
                                return Integer.valueOf(System.identityHashCode(p));
                            }
                            if ("equals".equals(on)) {
                                return Boolean.valueOf(args != null && args.length == 1 && p == args[0]);
                            }
                            return null;
                        }
                        String name = m.getName();
                        int pc = args == null ? 0 : args.length;
                        if (pc == 1 && sh.clsResourceLocation != null && sh.clsResourceLocation.isInstance(args[0])) {
                            Object domObj = invokeObj0(sh.resLocGetDomain, args[0]);
                            Object pathObj = invokeObj0(sh.resLocGetPath, args[0]);
                            String domain = domObj instanceof String ? (String) domObj : null;
                            String path = pathObj instanceof String ? (String) pathObj : null;
                            if (matchesPackMethod(name, sh.packMtdGetInputStream, m.getReturnType() == InputStream.class)) {
                                byte[] data = resolveVirtualResourceBytes(vp, domain, path);
                                if (data == null) {
                                    throw new FileNotFoundException(domain + ":" + path);
                                }
                                return new ByteArrayInputStream(data);
                            }
                            if (matchesPackMethod(name, sh.packMtdResourceExists, m.getReturnType() == boolean.class)) {
                                return Boolean.valueOf(hasVirtualResource(vp, domain, path));
                            }
                        } else if (pc == 0) {
                            if (matchesPackMethod(name, sh.packMtdGetResourceDomains, Set.class.isAssignableFrom(m.getReturnType()))) {
                                return vp.getNamespaces(false);
                            }
                            if (matchesPackMethod(name, sh.packMtdGetPackName, m.getReturnType() == String.class)) {
                                return VIRTUAL_PACK_NAME;
                            }
                            if (matchesPackMethod(name, sh.packMtdGetPackImage,
                                "java.awt.image.BufferedImage".equals(m.getReturnType().getName()))) {
                                return null;
                            }
                        } else if (pc == 2 && sh.clsMetadataSerializer != null
                            && sh.clsMetadataSerializer.isInstance(args[0]) && args[1] instanceof String) {
                            if (sh.packMtdGetPackMetadata == null || sh.packMtdGetPackMetadata.equals(name)) {
                                if (sh.absPackReadMetadata == null) {
                                    return null;
                                }
                                byte[] meta = vp.getPackMcmeta();
                                if (meta == null || meta.length == 0) {
                                    meta = VirtualPackV2.synthesizePackMcmeta(HostAbi.MC_1_7_10);
                                }
                                try {
                                    return sh.absPackReadMetadata.invoke(
                                        args[0], (InputStream) new ByteArrayInputStream(meta), (String) args[1]);
                                } catch (Throwable t) {
                                    reportInvokeErrorOnce("getPackMetadata", t);
                                    return null;
                                }
                            }
                        }
                        Class<?> ret = m.getReturnType();
                        if (ret == boolean.class) {
                            return Boolean.FALSE;
                        }
                        if (ret == int.class) {
                            return Integer.valueOf(0);
                        }
                        return null;
                    }
                });
            virtualResourcePackProxy = proxy;
            virtualResourcePackBackedBy = vp;
            return proxy;
        } catch (IllegalArgumentException | SecurityException | LinkageError e) {
            diag.warn("MC17_VPACK_PROXY_FAIL", "Failed creating IResourcePack proxy: " + e);
            return null;
        }
    }

    private static boolean matchesPackMethod(String actualName, String mappedName, boolean returnTypeMatches) {
        if (mappedName != null && !mappedName.isEmpty()) {
            return mappedName.equals(actualName) && returnTypeMatches;
        }
        return returnTypeMatches;
    }

    @SuppressWarnings("unchecked")
    private boolean injectPackIntoList(Object listObj, Object proxy) {
        if (!(listObj instanceof List<?>) || proxy == null) {
            return false;
        }
        try {
            List<Object> list = (List<Object>) listObj;
            boolean foundSame = false;
            for (int i = list.size() - 1; i >= 0; i--) {
                Object existing = list.get(i);
                if (existing == null) {
                    continue;
                }
                if (existing == proxy) {
                    if (foundSame) {
                        list.remove(i);
                    } else {
                        foundSame = true;
                    }
                } else if (VIRTUAL_PACK_NAME.equals(existing.toString())) {
                    list.remove(i);
                }
            }
            if (!foundSame) {
                list.add(proxy);
            }
            return true;
        } catch (UnsupportedOperationException | ClassCastException e) {
            diag.warn("MC17_VPACK_LIST_IMMUTABLE", "Cannot inject virtual resource pack into list: " + e);
            return false;
        }
    }

    private Object lookupMinecraftInstance() {
        SymHandles sh = this.h;
        if (sh.mcGetMinecraft != null) {
            Object inst = readStaticObj(sh.mcGetMinecraft);
            if (inst != null) {
                return inst;
            }
        }
        if (sh.mcTheMinecraft != null) {
            return readStaticObj(sh.mcTheMinecraft);
        }
        return null;
    }

    private void syncVirtualPackNamespaces() {
        VirtualPackV2 vp = rt.getVirtualPack();
        if (vp == null) {
            return;
        }
        Set<String> ns = new LinkedHashSet<String>();
        for (RegisteredBinding b : blockBindings.values()) {
            addResourceNamespace(ns, b.name);
        }
        for (RegisteredBinding b : itemBindings.values()) {
            addResourceNamespace(ns, b.name);
        }
        ItemDef88[] defs = rt.itemDefs();
        for (int i = 0; i < defs.length; i++) {
            if (defs[i] != null) {
                addResourceNamespace(ns, defs[i].id);
            }
        }
        if (!ns.isEmpty()) {
            vp.setExtraNamespaces(false, ns);
        }
    }

    private static void addResourceNamespace(Set<String> out, String id) {
        if (id == null) {
            return;
        }
        int col = id.indexOf(':');
        if (col > 0) {
            String ns = id.substring(0, col);
            if (VirtualPackV2.isSafeNamespace(ns)) {
                out.add(ns);
            }
        }
    }

    /** Resolves a client resource from {@link VirtualPackV2}, translating modern {@code lang/*.json} to {@code .lang} on 1.7.10. */
    public static byte[] resolveVirtualResourceBytes(VirtualPackV2 vp, String domain, String path) {
        if (vp == null || !VirtualPackV2.isSafeNamespace(domain) || !VirtualPackV2.isSafePath(path)) {
            return null;
        }
        byte[] direct = vp.getResource(false, domain, path);
        if (direct != null) {
            return direct;
        }
        if (path.startsWith("lang/") && path.endsWith(".lang") && path.length() > 10) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (!lower.equals(path)) {
                byte[] lc = vp.getResource(false, domain, lower);
                if (lc != null) {
                    return lc;
                }
            }
            String jsonPath = lower.substring(0, lower.length() - 5) + ".json";
            byte[] json = vp.getResource(false, domain, jsonPath);
            if (json != null) {
                return translateJsonToLang17(json);
            }
        }
        return null;
    }

    private static boolean hasVirtualResource(VirtualPackV2 vp, String domain, String path) {
        if (vp == null || !VirtualPackV2.isSafeNamespace(domain) || !VirtualPackV2.isSafePath(path)) {
            return false;
        }
        if (vp.resourceExists(false, domain, path)) {
            return true;
        }
        if (path.startsWith("lang/") && path.endsWith(".lang") && path.length() > 10) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (!lower.equals(path) && vp.resourceExists(false, domain, lower)) {
                return true;
            }
            String jsonPath = lower.substring(0, lower.length() - 5) + ".json";
            return vp.resourceExists(false, domain, jsonPath);
        }
        return false;
    }

    /** Translates a flat modern {@code lang/*.json} object into 1.7.10 {@code key=value} {@code .lang} bytes. */
    public static byte[] translateJsonToLang17(byte[] jsonBytes) {
        if (jsonBytes == null || jsonBytes.length == 0) {
            return new byte[0];
        }
        String text = new String(jsonBytes, StandardCharsets.UTF_8);
        int n = text.length();
        int[] pos = new int[] { skipJsonWs(text, 0, n) };
        if (pos[0] >= n || text.charAt(pos[0]) != '{') {
            return new byte[0];
        }
        pos[0]++;
        StringBuilder sb = new StringBuilder(text.length());
        while (pos[0] < n) {
            pos[0] = skipJsonWs(text, pos[0], n);
            if (pos[0] >= n || text.charAt(pos[0]) != '"') {
                break;
            }
            String k = readJsonString(text, pos, n);
            if (k == null) {
                break;
            }
            pos[0] = skipJsonWs(text, pos[0], n);
            if (pos[0] >= n || text.charAt(pos[0]) != ':') {
                break;
            }
            pos[0] = skipJsonWs(text, pos[0] + 1, n);
            if (pos[0] >= n || text.charAt(pos[0]) != '"') {
                break;
            }
            String v = readJsonString(text, pos, n);
            if (v == null) {
                break;
            }
            if (!k.isEmpty()) {
                sb.append(mapLangKey17(k)).append('=').append(v.replace("\r", "").replace("\n", "\\n")).append('\n');
            }
            pos[0] = skipJsonWs(text, pos[0], n);
            if (pos[0] < n && text.charAt(pos[0]) == ',') {
                pos[0]++;
            } else {
                break;
            }
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String mapLangKey17(String key) {
        if (key.startsWith("block.")) {
            return "tile." + key.substring(6) + ".name";
        }
        if ((key.startsWith("item.") || key.startsWith("entity.") || key.startsWith("biome."))
            && !key.endsWith(".name")) {
            return key + ".name";
        }
        if (key.startsWith("effect.")) {
            return "potion." + key.substring(7);
        }
        return key;
    }

    private static int skipJsonWs(String s, int i, int n) {
        while (i < n) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n') {
                break;
            }
            i++;
        }
        return i;
    }

    private static String readJsonString(String s, int[] pos, int n) {
        int i = pos[0] + 1;
        StringBuilder sb = new StringBuilder();
        while (i < n) {
            char c = s.charAt(i++);
            if (c == '"') {
                pos[0] = i;
                return sb.toString();
            }
            if (c == '\\') {
                if (i >= n) {
                    return null;
                }
                char esc = s.charAt(i++);
                switch (esc) {
                    case '"': sb.append('"'); break;
                    case '\\': sb.append('\\'); break;
                    case '/': sb.append('/'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'n': sb.append('\n'); break;
                    case 'r': sb.append('\r'); break;
                    case 't': sb.append('\t'); break;
                    case 'u':
                        if (i + 4 > n) {
                            return null;
                        }
                        try {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        } catch (NumberFormatException e) {
                            return null;
                        }
                        break;
                    default:
                        sb.append(esc);
                        break;
                }
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    /** Extracts physical-pixel viewport, FBO handles, FOV, and terrain/lightmap texture IDs. */
    public void extractTarget(Object mcInst, Object entityRendererHint) {
        Object inst = mcInst != null ? mcInst : mc;
        RenderFrameSync rfs = rt.renderFrameSync();
        int fboId = 0;
        int colorTex = 0;
        int depthTex = 0;
        boolean useDepth = false;
        int dw = 0;
        int dh = 0;

        if (inst != null) {
            ensureHandles(inst.getClass().getClassLoader());
            dw = readIntField(h.mcDisplayWidth, inst, 0);
            dh = readIntField(h.mcDisplayHeight, inst, 0);

            Object fbo = readObjField(h.mcFramebuffer, inst);
            if (fbo != null) {
                fboId = Math.max(0, readIntField(h.fboId, fbo, 0));
                colorTex = Math.max(0, readIntField(h.fboColor, fbo, 0));
                depthTex = Math.max(0, readIntField(h.fboDepth, fbo, 0));
                useDepth = readBoolField(h.fboUseDepth, fbo, false);
                if (dw <= 0 || dh <= 0) {
                    dw = readIntField(h.fboWidth, fbo, dw);
                    dh = readIntField(h.fboHeight, fbo, dh);
                }
            }

            if (dw > 0 && dh > 0) {
                // Physical-pixel DPI via InputDpiNormalizer (fixes ScaledResolution double-division HJ-14).
                int rawGuiScale = readRawGuiScale(inst);
                float pixelScale = readPixelScale();
                rt.inputNormalizer().updateLwjgl2Viewport(dw, dh, pixelScale, rawGuiScale);
            }

            Object opt = readObjField(h.mcGameSettings, inst);
            if (opt != null) {
                float fov = readFloatField(h.optFov, opt, 0.0f);
                if (Float.isFinite(fov) && fov > 0.0f) {
                    rfs.setFovDeg(fov);
                }
                int rd = readIntField(h.optRenderDistance, opt, 0);
                if (rd > 0) {
                    float rdBlocks = (float) rd * 16.0f;
                    rfs.setDepthRange(
                        RenderFrameSync.DEFAULT_DEPTH_NEAR,
                        RenderFrameSync.computeDepthFarFromRenderDistance(rd));
                    rfs.setRenderDistanceBlocks(rdBlocks);
                    rt.hostFrame().putFloat(HostAbi.HF_RENDER_DISTANCE, rdBlocks);
                }
            }

            Object scr = readObjField(h.mcCurrentScreen, inst);
            rt.hostFrame().putInt(
                HostAbi.HF_MC_SCREEN_OPEN,
                ((scr != null && scr != cursorScreen) || isMarrowScreenOpen()) ? 1 : 0);
        }

        int terrainTex = explicitTerrainAtlasTexId >= 0
            ? explicitTerrainAtlasTexId
            : readTerrainAtlasTexId(inst);
        Object er = entityRendererHint != null ? entityRendererHint : readObjField(h.mcEntityRenderer, inst);
        int lightmapTex = explicitLightmapTexId >= 0
            ? explicitLightmapTexId
            : readLightmapTexId(er);

        rfs.setTargets(fboId, terrainTex, lightmapTex);
        OffHeapRegion frame = rt.hostFrame();
        frame.putInt(HostAbi.HF_MAIN_FBO_ID, fboId);
        frame.putInt(HostAbi.HF_MAIN_COLOR_TEX, colorTex);
        frame.putInt(HostAbi.HF_MAIN_DEPTH_TEX, depthTex);
        frame.putInt(HostAbi.HF_DEPTH_IS_RBO, (useDepth && depthTex > 0) ? 1 : 0);
        frame.putInt(HostAbi.HF_TERRAIN_ATLAS_TEX, Math.max(0, terrainTex));
        frame.putInt(HostAbi.HF_LIGHTMAP_TEX_ID, Math.max(0, lightmapTex));
    }

    private int readTerrainAtlasTexId(Object mcInst) {
        if (mcInst == null) {
            return 0;
        }
        Object texMap = readObjField(h.mcTextureMapBlocks, mcInst);
        return readGlTextureId(texMap);
    }

    private int readLightmapTexId(Object entityRenderer) {
        if (entityRenderer == null) {
            return 0;
        }
        Object lmTex = readObjField(h.erLightmapTexture, entityRenderer);
        return readGlTextureId(lmTex);
    }

    private int readGlTextureId(Object texObj) {
        if (texObj == null) {
            return 0;
        }
        if (h.texGetGlId != null) {
            try {
                Object v = h.texGetGlId.invoke(texObj);
                if (v instanceof Number) {
                    return Math.max(0, ((Number) v).intValue());
                }
            } catch (Throwable t) {
                reportInvokeErrorOnce("texGetGlId", t);
            }
        }
        if (h.texGlIdField != null) {
            return Math.max(0, readIntField(h.texGlIdField, texObj, 0));
        }
        return 0;
    }

    private void extractWorld(float pt) {
        if (frameSeq != 0L && lastWorldFrame == frameSeq) {
            return;
        }
        Object inst = mc;
        if (inst == null) {
            return;
        }
        Object world = readObjField(h.mcTheWorld, inst);
        if (world == null) {
            return;
        }
        lastWorldFrame = frameSeq;

        OffHeapRegion frame = rt.hostFrame();
        RenderFrameSync rfs = rt.renderFrameSync();
        long worldTime = invokeLong0(h.worldGetTime, world, 0L);
        frame.putLong(HostAbi.HF_WORLD_TIME_TICKS, worldTime);
        frame.putFloat(HostAbi.HF_RAIN_STRENGTH, invokeFloat1(h.worldGetRain, world, pt, 0.0f));
        frame.putFloat(HostAbi.HF_THUNDER_STRENGTH, invokeFloat1(h.worldGetThunder, world, pt, 0.0f));
        frame.putInt(HostAbi.HF_DIMENSION_ID, readWorldDimId(world));

        Object view = readObjField(h.mcRenderViewEntity, inst);
        Object player = readObjField(h.mcThePlayer, inst);
        Object cam = view != null ? view : player;
        if (cam != null) {
            if (!rfs.isCameraOverrideActive()) {
                double px = lerp(readDoubleField(h.entPrevX, cam, 0.0d), readDoubleField(h.entPosX, cam, 0.0d), pt);
                double py = lerp(readDoubleField(h.entPrevY, cam, 0.0d), readDoubleField(h.entPosY, cam, 0.0d), pt);
                double pz = lerp(readDoubleField(h.entPrevZ, cam, 0.0d), readDoubleField(h.entPosZ, cam, 0.0d), pt);
                float yaw = lerpF(readFloatField(h.entPrevYaw, cam, 0.0f), readFloatField(h.entYaw, cam, 0.0f), pt);
                float pitch = lerpF(readFloatField(h.entPrevPitch, cam, 0.0f), readFloatField(h.entPitch, cam, 0.0f), pt);
                rfs.setCamera(px, py, pz, yaw, pitch);
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS, (int) Math.floor(px));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L, (int) Math.floor(py));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 8L, (int) Math.floor(pz));
            }
            rfs.setEyeInWater(readEyeInWater(cam));
        }
        if (player != null) {
            long pid = readEntityId(player);
            if (pid != 0L) {
                this.localPlayerEntityId = pid;
            }
            frame.putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, pid);
            frame.putFloat(HostAbi.HF_PLAYER_HEALTH, invokeFloat0(h.livingGetHealth, player, 0.0f));
            Object fs = invokeObj0(h.playerGetFoodStats, player);
            if (fs != null) {
                frame.putFloat(HostAbi.HF_PLAYER_FOOD, (float) invokeInt0(h.foodGetLevel, fs, 0));
            }
            syncHeldItem(player, null);
        }
        if (player != null && rt.isShaderPackActive()) {
            syncShaderEnvironmentForWorld(world, player, view, inst, pt, worldTime, h.worldGetTime != null);
        }
    }

    private void syncShaderEnvironment(Object mcInst, float pt) {
        if (mcInst == null || !rt.isShaderPackActive()
            || (frameSeq != 0L && lastShaderEnvFrame == frameSeq)) {
            return;
        }
        SymHandles sh = this.h;
        if (sh == null) {
            return;
        }
        Object world = readObjField(sh.mcTheWorld, mcInst);
        Object player = readObjField(sh.mcThePlayer, mcInst);
        if (world == null || player == null) {
            return;
        }
        Object view = readObjField(sh.mcRenderViewEntity, mcInst);
        boolean hasWorldTime = sh.worldGetTime != null;
        long worldTime = hasWorldTime ? invokeLong0(sh.worldGetTime, world, 0L) : 0L;
        syncShaderEnvironmentForWorld(world, player, view, mcInst, pt, worldTime, hasWorldTime);
    }

    private void syncShaderEnvironmentForWorld(
        Object world, Object player, Object view, Object mcInst, float pt, long worldTime, boolean hasWorldTime
    ) {
        if (shaderEnvSyncedThisFrame && frameSeq != 0L && lastShaderEnvFrame == frameSeq) {
            return;
        }
        SymHandles sh = this.h;
        if (sh == null) {
            return;
        }
        lastShaderEnvFrame = frameSeq;
        shaderEnvSyncedThisFrame = true;
        OffHeapRegion frame = rt.hostFrame();
        float clampedPt = Float.isFinite(pt) ? Math.max(0.0f, Math.min(1.0f, pt)) : 0.0f;

        if (sh.worldGetCelestialAngleRad != null) {
            float rad = invokeFloat1(sh.worldGetCelestialAngleRad, world, clampedPt, Float.NaN);
            if (Float.isFinite(rad)) {
                frame.putFloat(HostAbi.HF_SUN_ANGLE_RAD, rad);
            }
        } else if (sh.worldGetCelestialAngle != null) {
            float frac = invokeFloat1(sh.worldGetCelestialAngle, world, clampedPt, Float.NaN);
            if (Float.isFinite(frac)) {
                frame.putFloat(HostAbi.HF_SUN_ANGLE_RAD, (float) (frac * (Math.PI * 2.0d)));
            }
        } else if (hasWorldTime) {
            frame.putFloat(HostAbi.HF_SUN_ANGLE_RAD, computeSunAngleRad(worldTime, clampedPt));
        }

        Object cam = view != null ? view : player;
        if (cam != null && sh.worldGetChunkFromChunkCoords != null
            && (sh.chunkGetStorageArrays != null || sh.chunkStorageArrays != null)
            && sh.entPosX != null && sh.entPosY != null && sh.entPosZ != null) {
            try {
                double ex = sh.entPrevX != null
                    ? lerp(readDoubleField(sh.entPrevX, cam, 0.0d), readDoubleField(sh.entPosX, cam, 0.0d), clampedPt)
                    : readDoubleField(sh.entPosX, cam, 0.0d);
                double ey = sh.entPrevY != null
                    ? lerp(readDoubleField(sh.entPrevY, cam, 0.0d), readDoubleField(sh.entPosY, cam, 0.0d), clampedPt)
                    : readDoubleField(sh.entPosY, cam, 0.0d);
                double ez = sh.entPrevZ != null
                    ? lerp(readDoubleField(sh.entPrevZ, cam, 0.0d), readDoubleField(sh.entPosZ, cam, 0.0d), clampedPt)
                    : readDoubleField(sh.entPosZ, cam, 0.0d);
                int bx = (int) Math.floor(ex);
                int by = (int) Math.floor(ey);
                int bz = (int) Math.floor(ez);
                int blk = 0;
                int sky = 0;
                boolean hasSky = !worldHasNoSky(sh, world);
                if (by >= 256) {
                    sky = hasSky ? 15 : 0;
                } else if (by >= 0) {
                    Object chunk = sh.worldGetChunkFromChunkCoords.invoke(world, bx >> 4, bz >> 4);
                    if (chunk != null) {
                        Object[] sections = readChunkStorageArrays(sh, chunk);
                        int sy = by >> 4;
                        Object ebs = (sections != null && sy < sections.length) ? sections[sy] : null;
                        if (ebs != null && readEbsSectionY(sh, ebs, sy) != sy) {
                            ebs = null;
                            for (int i = 0; i < sections.length; i++) {
                                if (sections[i] != null && readEbsSectionY(sh, sections[i], i) == sy) {
                                    ebs = sections[i];
                                    break;
                                }
                            }
                        }
                        if (ebs == null) {
                            sky = hasSky ? 15 : 0;
                        } else {
                            byte[] blkArr = readNibbleBytes(sh, readEbsBlockLight(sh, ebs));
                            byte[] skyArr = hasSky ? readNibbleBytes(sh, readEbsSkyLight(sh, ebs)) : null;
                            int lx = bx & 15;
                            int ly = by & 15;
                            int lz = bz & 15;
                            blk = blkArr != null ? sampleNibble17(blkArr, lx, ly, lz) : 0;
                            sky = hasSky ? (skyArr != null ? sampleNibble17(skyArr, lx, ly, lz) : 15) : 0;
                        }
                    }
                }
                // OptiFine/Iris eyeBrightness lightmap scale: 0..15 -> 0..240 (level << 4).
                frame.putInt(HostAbi.HF_EYE_BLOCK_LIGHT, clampLight15(blk) << 4);
                frame.putInt(HostAbi.HF_EYE_SKY_LIGHT, clampLight15(sky) << 4);
            } catch (Throwable t) {
                reportInvokeErrorOnce("syncEyeLight17", t);
            }
        }

        float nightVision = 0.0f;
        if (sh.potionNightVisionGet != null && sh.livingIsPotionActive != null) {
            Object nvPotion = readStaticObj(sh.potionNightVisionGet);
            if (nvPotion != null && invokeBool1(sh.livingIsPotionActive, player, nvPotion)) {
                nightVision = 1.0f;
                Object er = mcInst != null ? readObjField(sh.mcEntityRenderer, mcInst) : null;
                if (er != null && sh.erGetNightVisionBrightness != null) {
                    try {
                        Object val = sh.erGetNightVisionBrightness.invoke(er, player, clampedPt);
                        if (val instanceof Number) {
                            float f = ((Number) val).floatValue();
                            if (Float.isFinite(f)) {
                                nightVision = Math.max(0.0f, Math.min(1.0f, f));
                            }
                        }
                    } catch (Throwable t) {
                        reportInvokeErrorOnce("erGetNightVisionBrightness", t);
                    }
                } else if (sh.livingGetActivePotionEffect != null && sh.potionEffectGetDuration != null) {
                    Object eff = invokeObj1(sh.livingGetActivePotionEffect, player, nvPotion);
                    if (eff != null) {
                        int dur = invokeInt0(sh.potionEffectGetDuration, eff, 201);
                        nightVision = nightVisionFromDuration(dur, clampedPt);
                    }
                }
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

    private static int sampleNibble17(byte[] data, int x, int y, int z) {
        int idx = (y << 8) | (z << 4) | x;
        int b = data[idx >> 1] & 0xFF;
        return ((idx & 1) == 0) ? (b & 0x0F) : ((b >> 4) & 0x0F);
    }

    private static int clampLight15(int v) {
        return v < 0 ? 0 : (v > 15 ? 15 : v);
    }

    private int readEyeInWater(Object entity) {
        if (entity == null || h.entIsInsideMaterial == null) {
            return RenderFrameSync.EYE_IN_AIR;
        }
        try {
            if (h.matLava != null && Boolean.TRUE.equals(h.entIsInsideMaterial.invoke(entity, h.matLava))) {
                return RenderFrameSync.EYE_IN_LAVA;
            }
            if (h.matWater != null && Boolean.TRUE.equals(h.entIsInsideMaterial.invoke(entity, h.matWater))) {
                return RenderFrameSync.EYE_IN_WATER;
            }
        } catch (Throwable t) {
            reportInvokeErrorOnce("entIsInsideMaterial", t);
        }
        return RenderFrameSync.EYE_IN_AIR;
    }

    private void captureGlMatrices() {
        if (h.glGetFloat == null) {
            return;
        }
        try {
            mvGlBuf.clear();
            projGlBuf.clear();
            h.glGetFloat.invoke(GL_MODELVIEW_MATRIX, mvGlBuf);
            h.glGetFloat.invoke(GL_PROJECTION_MATRIX, projGlBuf);
            mvGlBuf.position(0);
            mvGlBuf.get(mvArr);
            projGlBuf.position(0);
            projGlBuf.get(projArr);
            RenderFrameSync rfs = rt.renderFrameSync();
            rfs.setModelView(mvArr);
            rfs.setProjection(projArr);
            OffHeapRegion frame = rt.hostFrame();
            boolean shadersOn = rt.shaderGbufferBridge().isEnabled();
            writeMat(frame, mvArr, HostAbi.HF_GBUFFER_MV, HostAbi.HF_UBO);
            if (shadersOn && invert4x4(mvArr, invArr)) {
                writeMat(frame, invArr, HostAbi.HF_GBUFFER_MV_INV, HostAbi.HF_UBO + 64L);
            }
            writeMat(frame, projArr, HostAbi.HF_GBUFFER_PROJ, HostAbi.HF_UBO + 128L);
            if (shadersOn && invert4x4(projArr, invArr)) {
                writeMat(frame, invArr, HostAbi.HF_GBUFFER_PROJ_INV, HostAbi.HF_UBO + 192L);
            }
            int w = Math.max(1, rfs.getMainFboId() >= 0 ? rt.inputNormalizer().getCurrentViewport().fbWidth : 1);
            int hh = Math.max(1, rt.inputNormalizer().getCurrentViewport().fbHeight);
            frame.putFloat(HostAbi.HF_UBO + 544L, (float) w);
            frame.putFloat(HostAbi.HF_UBO + 548L, (float) hh);
            frame.putFloat(HostAbi.HF_UBO + 552L, 1.0f / (float) w);
            frame.putFloat(HostAbi.HF_UBO + 556L, 1.0f / (float) hh);
        } catch (Throwable t) {
            reportInvokeErrorOnce("glGetFloat", t);
        }
    }

    private static void writeMat(OffHeapRegion frame, float[] m, long hfOff, long uboOff) {
        for (int i = 0; i < 16; i++) {
            float v = m[i];
            frame.putFloat(hfOff + i * 4L, v);
            frame.putFloat(uboOff + i * 4L, v);
        }
    }

    /**
     * Polls LWJGL 2 mouse position, buttons, single-sample wheel delta, keyboard state, modifiers,
     * and active keyboard event character into {@link InputDpiNormalizer} and {@code clientEvent}.
     */
    public void pollInput() {
        Lwjgl2Backend in = lwjgl;
        if (in == null) {
            return;
        }
        InputDpiNormalizer norm = rt.inputNormalizer();
        boolean kbReady = in.isKeyboardCreated();
        if (kbReady) {
            boolean shift = in.isKeyDown(0x2A) || in.isKeyDown(0x36);
            boolean ctrl = in.isKeyDown(0x1D) || in.isKeyDown(0x9D);
            boolean alt = in.isKeyDown(0x38) || in.isKeyDown(0xB8);
            boolean meta = in.isKeyDown(0xDB) || in.isKeyDown(0xDC);
            norm.setKeyMods(shift, ctrl, alt, meta);
        }
        int mods = norm.getKeyModsMask();

        if (in.isMouseCreated() && !HostWorldActions.isCurrentThreadDispatchingSyntheticMouse()) {
            norm.updateLwjgl2Mouse(in.getMouseX(), in.getMouseY());
            rt.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, in.isMouseGrabbed() ? 1 : 0);

            // Single-sample Mouse.getDWheel() / 120.0f per frame (fixes +121 scroll bug).
            float dy = norm.sampleLwjgl2WheelOnce(wheelSupplier);
            if (dy != 0.0f
                && InputDpiNormalizer.encodeScrollEvent(0.0f, dy, mods, clientEventScratch, 0)) {
                rt.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
            }

            int btns = 0;
            for (int b = 0; b < 5; b++) {
                if (in.isMouseButtonDown(b)) {
                    btns |= (1 << b);
                }
            }
            rt.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, btns);
            int diff = btns ^ prevButtons;
            for (int b = 0; b < 5; b++) {
                if ((diff & (1 << b)) != 0) {
                    int action = (btns >> b) & 1;
                    if (InputDpiNormalizer.encodeMouseButtonEvent(b, action, mods, clientEventScratch, 0)) {
                        rt.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
                    }
                }
            }
            prevButtons = btns;
        }

        boolean sawEscapePress = false;
        boolean closeFromEscape = false;
        if (kbReady) {
            Arrays.fill(curKeysScratch, 0L);
            for (int dik = 1; dik < LWJGL2_TO_GLFW.length; dik++) {
                int glfw = LWJGL2_TO_GLFW[dik];
                if (glfw <= 0 || glfw >= 512) {
                    continue;
                }
                if (in.isKeyDown(dik)) {
                    curKeysScratch[glfw >>> 6] |= (1L << (glfw & 63));
                }
            }
            OffHeapRegion frame = rt.hostFrame();
            for (int i = 0; i < 8; i++) {
                long diff = curKeysScratch[i] ^ prevKeys[i];
                if (diff != 0L) {
                    prevKeys[i] = curKeysScratch[i];
                    frame.putLong(HostAbi.HF_KEY_BITMAP + i * 8L, curKeysScratch[i]);
                    int base = i << 6;
                    for (int bit = 0; bit < 64; bit++) {
                        if ((diff & (1L << bit)) != 0L) {
                            int glfw = base + bit;
                            int action = (int) ((curKeysScratch[i] >>> bit) & 1L);
                            if (glfw == InputDpiNormalizer.KEY_ESCAPE
                                && (activeScreenId != 0 || marrowScreenOpen || action == InputDpiNormalizer.KEY_ACTION_RELEASE)) {
                                norm.onEscapeKeyEvent(action);
                            }
                            if (InputDpiNormalizer.encodeKeyEvent(glfw, action, 0, mods, clientEventScratch, 0)) {
                                rt.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
                            }
                            if (glfw == InputDpiNormalizer.KEY_ESCAPE
                                && action == InputDpiNormalizer.KEY_ACTION_PRESS) {
                                sawEscapePress = true;
                                if (marrowScreenOpen && !isVanillaScreenOpen()) {
                                    closeFromEscape = true;
                                }
                            }
                        }
                    }
                }
            }
            sampleKeyboardEventChar();
        }
        if (closeFromEscape) {
            rt.flushInputToHostFrame();
            int escOut = rt.dispatchIfActive(HostAbi.HOOK_INPUT);
            if (marrowScreenOpen && (escOut & HostAbi.OUT_CANCEL_EVENT) == 0) {
                onOpenScreen(0, 0, 0, 0L, false);
            }
        } else if (marrowScreenOpen && cursorScreenShown && !sawEscapePress) {
            SymHandles sh = this.h;
            Object cur = (mc != null && sh != null) ? readObjField(sh.mcCurrentScreen, mc) : null;
            if (cur != cursorScreen) {
                cursorScreenShown = false;
                if (cur == null) {
                    if (InputDpiNormalizer.encodeKeyEvent(
                        InputDpiNormalizer.KEY_ESCAPE, InputDpiNormalizer.KEY_ACTION_PRESS,
                        0, mods, clientEventScratch, 0)) {
                        rt.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
                    }
                    if (InputDpiNormalizer.encodeKeyEvent(
                        InputDpiNormalizer.KEY_ESCAPE, InputDpiNormalizer.KEY_ACTION_RELEASE,
                        0, mods, clientEventScratch, 0)) {
                        rt.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
                    }
                    rt.flushInputToHostFrame();
                    int escOut = rt.dispatchIfActive(HostAbi.HOOK_INPUT);
                    if ((escOut & HostAbi.OUT_CANCEL_EVENT) != 0) {
                        if (marrowScreenOpen) {
                            setCursorGrab(false);
                        }
                    } else if (marrowScreenOpen) {
                        onOpenScreen(0, 0, 0, 0L, false);
                    }
                } else {
                    marrowScreenOpen = false;
                    marrowScreenId = 0;
                    activeScreenId = 0;
                }
            }
        }
        if (marrowScreenOpen && !isVanillaScreenOpen()) {
            if (!cursorScreenShown) {
                releaseHeldGameKeys();
            }
            if (in.isMouseCreated() && in.isMouseGrabbed()) {
                setCursorGrab(false);
            }
        }
    }

    /**
     * Captures the active LWJGL 2 {@code Keyboard.getEventCharacter()} as an {@code EV_CHAR}
     * event without calling {@code Keyboard.next()} (preserving vanilla's input queue).
     * Deduplicates repeated observations of the same event via {@code Keyboard.getEventNanoseconds()}.
     */
    public boolean sampleKeyboardEventChar() {
        Lwjgl2Backend in = lwjgl;
        if (in == null || !in.isKeyboardCreated()) {
            return false;
        }
        boolean pressed = in.getEventKeyState();
        int key = in.getEventKey();
        char ch = in.getEventCharacter();
        long nanos = in.getEventNanoseconds();
        if (nanos != 0L && nanos == lastKeyEventNanos
            && key == lastKeyEventKey && ch == lastKeyEventChar && pressed == lastKeyEventState) {
            return false;
        }
        if (nanos == 0L && key == lastKeyEventKey && ch == lastKeyEventChar && pressed == lastKeyEventState) {
            return false;
        }
        lastKeyEventNanos = nanos;
        lastKeyEventKey = key;
        lastKeyEventChar = ch;
        lastKeyEventState = pressed;
        return onKeyChar(ch, pressed, rt.inputNormalizer().getKeyModsMask());
    }

    /**
     * Encodes a single typed UTF-16 character (combining surrogate pairs when supplied) as an
     * {@code EV_CHAR} record on {@code clientEvent}. Rejects release events and control characters.
     */
    public boolean onKeyChar(char ch, boolean pressed, int mods) {
        if (!pressed) {
            return false;
        }
        int codepoint;
        if (Character.isHighSurrogate(ch)) {
            pendingHighSurrogate = ch;
            return false;
        }
        if (Character.isLowSurrogate(ch)) {
            if (pendingHighSurrogate != 0) {
                codepoint = Character.toCodePoint(pendingHighSurrogate, ch);
                pendingHighSurrogate = 0;
            } else {
                return false;
            }
        } else {
            pendingHighSurrogate = 0;
            codepoint = ch;
        }
        if (!InputDpiNormalizer.encodeCharEvent(codepoint, mods, clientEventScratch, 0)) {
            return false;
        }
        return rt.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
    }

    private void checkSplashDone() {
        if (splashDone || mc == null) {
            return;
        }
        Object scr = readObjField(h.mcCurrentScreen, mc);
        if (scr != null && scr != cursorScreen && ++readyFrames >= 5) {
            splashDone = true;
            OffHeapRegion frame = rt.hostFrame();
            frame.putInt(HostAbi.HF_HOST_FLAGS, frame.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_SPLASH_DONE);
            diag.info("MC17_SPLASH_DONE", "screen=" + scr.getClass().getName() + " frame=" + frameSeq);
        }
    }

    private void disablePauseOnLostFocus() {
        Object opt = readObjField(h.mcGameSettings, mc);
        if (opt != null && h.optPauseSet != null) {
            writeBoolField(h.optPauseSet, opt, false);
        }
    }

    private float readPartialTick() {
        Object timer = readObjField(h.mcTimer, mc);
        if (timer == null || h.timerPartialTick == null) {
            return -1.0f;
        }
        return readFloatField(h.timerPartialTick, timer, -1.0f);
    }

    private int readRawGuiScale(Object mcInst) {
        Object opt = readObjField(h.mcGameSettings, mcInst);
        if (opt == null || h.optGuiScale == null) {
            return InputDpiNormalizer.GUI_SCALE_AUTO;
        }
        return readIntField(h.optGuiScale, opt, InputDpiNormalizer.GUI_SCALE_AUTO);
    }

    private float readPixelScale() {
        Lwjgl2Backend in = lwjgl;
        if (in != null && in.isDisplayCreated()) {
            float s = in.getPixelScaleFactor();
            if (Float.isFinite(s) && s > 0.0f) {
                return s;
            }
        }
        return 1.0f;
    }

    /**
     * Thread-safe output-flag handler for server-domain hooks.
     *
     * <p>Never touches client-only frame scratch, camera overrides, cursor grab, or virtual input
     * from the server thread; queues client-only {@code OUT_*} flags atomically for the next
     * client tick or render frame.
     */
    public int applyServerOut(int flags) {
        if (installed) {
            MarrowBridge.activeHooksMask = rt.activeHooksMask();
        }
        int clientBits = flags & CLIENT_ONLY_OUT_MASK;
        if ((flags & HostAbi.OUT_QUIT) != 0) {
            quitRequested = true;
            Object srv = serverRef;
            SymHandles sh = this.h;
            if (mc == null && srv != null && sh.srvInitiateShutdown != null) {
                invokeVoid0(sh.srvInitiateShutdown, srv, "srvInitiateShutdown");
            } else if (mc != null) {
                clientBits |= HostAbi.OUT_QUIT;
            }
        }
        if (clientBits != 0) {
            enqueueClientOutFlags(clientBits);
        }
        return flags;
    }

    private void enqueueClientOutFlags(int bits) {
        for (;;) {
            int cur = pendingClientOutFlags.get();
            int next = cur | bits;
            if ((bits & HostAbi.OUT_UNGRAB_CURSOR) != 0) {
                next &= ~HostAbi.OUT_GRAB_CURSOR;
            } else if ((bits & HostAbi.OUT_GRAB_CURSOR) != 0) {
                next &= ~HostAbi.OUT_UNGRAB_CURSOR;
            }
            if (pendingClientOutFlags.compareAndSet(cur, next)) {
                return;
            }
        }
    }

    /** Returns the currently queued client-only {@code OUT_*} flags awaiting the client thread. */
    public int pendingClientOutFlags() {
        return pendingClientOutFlags.get();
    }

    /** Applies native output flags (fog, cursor grab, {@code OUT_CAMERA_OVERRIDE}, movement, angles, quit). */
    public int applyOut(int flags) {
        return applyOut(flags, false);
    }

    private int applyOut(int flags, boolean suppressSyntheticInput) {
        Thread ct = this.clientThread;
        if (ct != null && Thread.currentThread() != ct) {
            return applyServerOut(flags);
        }
        int queued = pendingClientOutFlags.getAndSet(0);
        if ((flags & HostAbi.OUT_UNGRAB_CURSOR) != 0) {
            queued &= ~HostAbi.OUT_GRAB_CURSOR;
        } else if ((flags & HostAbi.OUT_GRAB_CURSOR) != 0) {
            queued &= ~HostAbi.OUT_UNGRAB_CURSOR;
        }
        int effective = flags | queued;
        OffHeapRegion frame = rt.hostFrame();
        int fog = frame.getInt(HostAbi.HF_OUT_FOG_RGBA);
        if (fog != lastFrameFog) {
            lastFrameFog = fog;
            if (installed) {
                MarrowBridge.fogOverrideRgba = fog;
            }
        }
        if (installed) {
            MarrowBridge.activeHooksMask = rt.activeHooksMask();
        }
        int combined = effective | frame.getInt(HostAbi.HF_OUT_FLAGS);
        if ((combined & HostAbi.OUT_CAMERA_OVERRIDE) != 0 || camOverrideApplied) {
            rt.syncClientOutputs(effective);
            applyActiveCameraOverrideFromFrame();
        }
        if ((effective & HostAbi.OUT_UNGRAB_CURSOR) != 0) {
            setCursorGrab(false);
        } else if ((effective & HostAbi.OUT_GRAB_CURSOR) != 0) {
            setCursorGrab(true);
        }
        boolean moveOvr = (effective & HostAbi.OUT_MOVEMENT_OVERRIDE) != 0;
        int mf = moveOvr ? frame.getInt(HostAbi.HF_OUT_MOVE_FLAGS) : 0;
        if (moveOvr) {
            applyVirtualMovement(mf, suppressSyntheticInput);
        }
        if ((effective & HostAbi.OUT_SET_ANGLES) != 0 || (mf & MOVE_SET_ANGLES) != 0) {
            applyPlayerAngles(
                frame.getFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH),
                frame.getFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH + 4L));
        }
        if ((effective & HostAbi.OUT_QUIT) != 0) {
            quitRequested = true;
            SymHandles sh = this.h;
            if (sh.mcShutdown != null && mc != null) {
                invokeVoid0(sh.mcShutdown, mc, "mcShutdown");
            } else if (sh.srvInitiateShutdown != null && serverRef != null) {
                invokeVoid0(sh.srvInitiateShutdown, serverRef, "srvInitiateShutdown");
            }
        }
        return flags;
    }

    private void applyActiveCameraOverrideFromFrame() {
        RenderFrameSync rfs = rt.renderFrameSync();
        CameraOverride ov = rfs.getActiveOverride();
        if (ov == null || !ov.active || !ov.isValid()) {
            restoreCameraOverrideIfActive();
            return;
        }
        Object inst = mc;
        Object cam = inst != null ? readObjField(h.mcRenderViewEntity, inst) : null;
        if (cam == null && inst != null) {
            cam = readObjField(h.mcThePlayer, inst);
        }
        if (cam == null) {
            return;
        }
        if (!camOverrideApplied || camOverrideEntity != cam) {
            restoreCameraOverrideIfActive();
            camOverrideEntity = cam;
            savedCamX = readDoubleField(h.entPosX, cam, 0.0d);
            savedCamY = readDoubleField(h.entPosY, cam, 0.0d);
            savedCamZ = readDoubleField(h.entPosZ, cam, 0.0d);
            savedPrevCamX = readDoubleField(h.entPrevX, cam, savedCamX);
            savedPrevCamY = readDoubleField(h.entPrevY, cam, savedCamY);
            savedPrevCamZ = readDoubleField(h.entPrevZ, cam, savedCamZ);
            savedCamYaw = readFloatField(h.entYaw, cam, 0.0f);
            savedCamPitch = readFloatField(h.entPitch, cam, 0.0f);
            savedPrevCamYaw = readFloatField(h.entPrevYaw, cam, savedCamYaw);
            savedPrevCamPitch = readFloatField(h.entPrevPitch, cam, savedCamPitch);
            camOverrideApplied = true;
        }
        writeDoubleField(h.entPosXSet, cam, ov.x);
        writeDoubleField(h.entPosYSet, cam, ov.y);
        writeDoubleField(h.entPosZSet, cam, ov.z);
        writeDoubleField(h.entPrevXSet, cam, ov.x);
        writeDoubleField(h.entPrevYSet, cam, ov.y);
        writeDoubleField(h.entPrevZSet, cam, ov.z);
        writeFloatField(h.entYawSet, cam, ov.yaw);
        writeFloatField(h.entPitchSet, cam, ov.pitch);
        writeFloatField(h.entPrevYawSet, cam, ov.yaw);
        writeFloatField(h.entPrevPitchSet, cam, ov.pitch);
    }

    /** Restores the original view-entity pose if {@code OUT_CAMERA_OVERRIDE} was applied. */
    public void restoreCameraOverrideIfActive() {
        if (!camOverrideApplied) {
            return;
        }
        Object cam = camOverrideEntity;
        camOverrideApplied = false;
        camOverrideEntity = null;
        if (cam == null) {
            return;
        }
        writeDoubleField(h.entPosXSet, cam, savedCamX);
        writeDoubleField(h.entPosYSet, cam, savedCamY);
        writeDoubleField(h.entPosZSet, cam, savedCamZ);
        writeDoubleField(h.entPrevXSet, cam, savedPrevCamX);
        writeDoubleField(h.entPrevYSet, cam, savedPrevCamY);
        writeDoubleField(h.entPrevZSet, cam, savedPrevCamZ);
        writeFloatField(h.entYawSet, cam, savedCamYaw);
        writeFloatField(h.entPitchSet, cam, savedCamPitch);
        writeFloatField(h.entPrevYawSet, cam, savedPrevCamYaw);
        writeFloatField(h.entPrevPitchSet, cam, savedPrevCamPitch);
    }

    private int consumeFrameOut() {
        OffHeapRegion frame = rt.hostFrame();
        int cur = frame.getInt(HostAbi.HF_OUT_FLAGS);
        int bits = cur & (HostAbi.OUT_MOVEMENT_OVERRIDE | HostAbi.OUT_SET_ANGLES);
        if (bits != 0) {
            frame.putInt(HostAbi.HF_OUT_FLAGS, cur & ~bits);
        }
        return bits;
    }

    private boolean synthKey(int glfw) {
        int w = glfw >>> 6;
        return ((rt.hostFrame().getLong(HostAbi.HF_KEY_BITMAP + w * 8L) & ~prevKeys[w])
            & (1L << (glfw & 63))) != 0L;
    }

    private void applyVirtualMovement(int mf, boolean suppressSyntheticInput) {
        if (suppressSyntheticInput || marrowScreenOpen) {
            if (virtualInputActive) {
                releaseVirtualInput();
            }
            prevSynthKeyE = false;
            prevSynthKeyEsc = false;
            prevSynthKeyF1 = false;
            lastMoveFlags = 0;
            return;
        }
        lastMoveFlags = mf;
        OffHeapRegion frame = rt.hostFrame();
        Object pl = readObjField(h.mcThePlayer, mc);
        if (pl != null) {
            float fs = frame.getFloat(HostAbi.HF_OUT_MOVE_FLY_SPEED);
            if ((mf & (MOVE_ALLOW_FLIGHT | MOVE_FLYING)) != 0 || fs > 0.0f) {
                Object cap = readObjField(h.playerCapabilities, pl);
                if (cap != null) {
                    if ((mf & MOVE_ALLOW_FLIGHT) != 0) {
                        writeBoolField(h.capAllowFlyingSet, cap, true);
                    }
                    if ((mf & MOVE_FLYING) != 0) {
                        writeBoolField(h.capIsFlyingSet, cap, true);
                    }
                    if (fs > 0.0f && Float.isFinite(fs) && h.capSetFlySpeed != null) {
                        invokeVoidFloat(h.capSetFlySpeed, cap, fs, "capSetFlySpeed");
                    }
                }
            }
            if ((mf & MOVE_SET_THRUST) != 0) {
                float tx = frame.getFloat(HostAbi.HF_OUT_MOVE_THRUST);
                float ty = frame.getFloat(HostAbi.HF_OUT_MOVE_THRUST + 4L);
                float tz = frame.getFloat(HostAbi.HF_OUT_MOVE_THRUST + 8L);
                if (Float.isFinite(tx) && Float.isFinite(ty) && Float.isFinite(tz)) {
                    writeDoubleField(h.entMotionXSet, pl, tx);
                    writeDoubleField(h.entMotionYSet, pl, ty);
                    writeDoubleField(h.entMotionZSet, pl, tz);
                }
            }
        }
        int mb = frame.getInt(HostAbi.HF_MOUSE_BUTTONS) & ~prevButtons;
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
            setBotKeys(mask, pl);
            virtualInputActive = (mask != 0);
        }
        for (int s = 0; s < 9; s++) {
            if (synthKey(49 + s)) {
                selectHotbar(mc, s);
                break;
            }
        }
        boolean synthE = synthKey(GLFW_KEY_E);
        boolean synthEsc = synthKey(InputDpiNormalizer.KEY_ESCAPE);
        boolean synthF1 = synthKey(GLFW_KEY_F1);
        if (synthE && !prevSynthKeyE) {
            dispatchSyntheticKeyTap(GLFW_KEY_E, pl);
        }
        if (synthEsc && !prevSynthKeyEsc) {
            dispatchSyntheticKeyTap(InputDpiNormalizer.KEY_ESCAPE, pl);
        }
        if (synthF1 && !prevSynthKeyF1) {
            dispatchSyntheticKeyTap(GLFW_KEY_F1, pl);
        }
        prevSynthKeyE = synthE;
        prevSynthKeyEsc = synthEsc;
        prevSynthKeyF1 = synthF1;
    }

    private void dispatchSyntheticKeyTap(int glfw, Object pl) {
        Object inst = mc;
        SymHandles sh = this.h;
        if (inst == null || sh == null) {
            return;
        }
        Object cur = readObjField(sh.mcCurrentScreen, inst);
        if (glfw == GLFW_KEY_E) {
            int invCode = DIK_E;
            Object opt = readObjField(sh.mcGameSettings, inst);
            if (opt != null && sh.optKeyInventory != null && sh.kbGetKeyCode != null) {
                Object kb = readObjField(sh.optKeyInventory, opt);
                int bound = invokeInt0(sh.kbGetKeyCode, kb, DIK_E);
                if (bound > 0) {
                    invCode = bound;
                }
            }
            if (cur != null && cur != cursorScreen) {
                if (sh.guiKeyTyped != null) {
                    try {
                        sh.guiKeyTyped.invoke(cur, 'e', invCode);
                    } catch (Throwable t) {
                        reportInvokeErrorOnce("guiKeyTyped.e", t);
                    }
                }
            } else if (cur == null && pl != null && sh.kbOnTick != null) {
                try {
                    if (sh.kbSetState != null) {
                        sh.kbSetState.invoke(invCode, true);
                    }
                    sh.kbOnTick.invoke(invCode);
                    if (sh.kbSetState != null) {
                        sh.kbSetState.invoke(invCode, false);
                    }
                } catch (Throwable t) {
                    reportInvokeErrorOnce("kbOnTick.inventory", t);
                }
            }
        } else if (glfw == InputDpiNormalizer.KEY_ESCAPE) {
            if (cur != null && cur != cursorScreen) {
                if (sh.guiKeyTyped != null) {
                    try {
                        sh.guiKeyTyped.invoke(cur, '\0', DIK_ESCAPE);
                    } catch (Throwable t) {
                        reportInvokeErrorOnce("guiKeyTyped.esc", t);
                    }
                }
            } else if (cur == null && pl != null && sh.mcDisplayInGameMenu != null) {
                invokeVoid0(sh.mcDisplayInGameMenu, inst, "mcDisplayInGameMenu");
            }
        } else if (glfw == GLFW_KEY_F1) {
            // 1.7.10 handles DIK_F1 (59) inside Minecraft.runTick when no screen is open by toggling hideGUI.
            if ((cur == null || cur == cursorScreen) && pl != null
                && sh.mcGameSettings != null && sh.optHideGui != null && sh.optHideGuiSet != null) {
                Object opt = readObjField(sh.mcGameSettings, inst);
                if (opt != null) {
                    boolean curHidden = readBoolField(sh.optHideGui, opt, false);
                    writeBoolField(sh.optHideGuiSet, opt, !curHidden);
                    syncHideGui(inst);
                }
            }
        }
    }

    private void setBotKeys(int mask, Object pl) {
        lastBotKeys = mask;
        Object opt = readObjField(h.mcGameSettings, mc);
        if (opt != null && h.kbPressedSet != null) {
            for (int i = 0; i < h.botKeyGetters.length; i++) {
                MethodHandle getter = h.botKeyGetters[i];
                if (getter == null) {
                    continue;
                }
                Object kb = readObjField(getter, opt);
                if (kb != null) {
                    writeBoolField(h.kbPressedSet, kb, (mask & (1 << i)) != 0);
                }
            }
        }
        boolean atk = (mask & 128) != 0;
        boolean use = (mask & 256) != 0;
        if (pl != null && readObjField(h.mcCurrentScreen, mc) == null) {
            if (atk && !prevBotAtk && h.mcClickMouse != null) {
                invokeVoid0(h.mcClickMouse, mc, "mcClickMouse");
            }
            if (use && !prevBotUse && h.mcRightClick != null) {
                invokeVoid0(h.mcRightClick, mc, "mcRightClick");
            }
        }
        prevBotAtk = atk;
        prevBotUse = use;
    }

    private void releaseVirtualInput() {
        virtualInputActive = false;
        prevSynthKeyE = false;
        prevSynthKeyEsc = false;
        prevSynthKeyF1 = false;
        setBotKeys(0, null);
        OffHeapRegion frame = rt.hostFrame();
        for (int i = 0; i < 8; i++) {
            frame.putLong(HostAbi.HF_KEY_BITMAP + i * 8L, prevKeys[i]);
        }
        frame.putInt(HostAbi.HF_MOUSE_BUTTONS, prevButtons);
    }

    private void applyPlayerAngles(float yaw, float pitch) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return;
        }
        float p = Math.max(-90.0f, Math.min(90.0f, pitch));
        Object pl = readObjField(h.mcThePlayer, mc);
        if (pl == null) {
            return;
        }
        writeFloatField(h.entYawSet, pl, yaw);
        writeFloatField(h.entPitchSet, pl, p);
        if (h.livingSetYawHead != null) {
            invokeVoidFloat(h.livingSetYawHead, pl, yaw, "livingSetYawHead");
        }
    }

    private boolean isVanillaScreenOpen() {
        Object inst = mc;
        SymHandles sh = this.h;
        if (inst == null || sh == null) {
            return false;
        }
        Object cur = readObjField(sh.mcCurrentScreen, inst);
        return cur != null && cur != cursorScreen;
    }

    private void releaseHeldGameKeys() {
        SymHandles sh = this.h;
        if (sh != null && sh.kbUnpressAll != null) {
            try {
                sh.kbUnpressAll.invoke();
            } catch (Throwable t) {
                reportInvokeErrorOnce("kbUnpressAll", t);
            }
        }
        if (mc != null && sh != null) {
            setBotKeys(0, null);
        }
    }

    /**
     * Handles a Marrow screen open or close transition, releasing or re-grabbing the cursor
     * and clearing held movement and attack keys when opening.
     */
    @Override
    public void onOpenScreen(int player, int screenId, int dim, long pos64, boolean open) {
        if (open) {
            marrowScreenOpen = true;
            marrowScreenId = screenId;
            activeScreenId = screenId;
            if (virtualInputActive) {
                releaseVirtualInput();
            } else {
                releaseHeldGameKeys();
            }
            setCursorGrab(false);
        } else {
            marrowScreenOpen = false;
            marrowScreenId = 0;
            activeScreenId = 0;
            releaseHeldGameKeys();
            if (!isVanillaScreenOpen()) {
                setCursorGrab(true);
            } else {
                cursorScreenShown = false;
            }
        }
    }

    private void setCursorGrab(boolean grab) {
        Object inst = mc;
        SymHandles sh = this.h;
        Lwjgl2Backend in = lwjgl;
        if (inst == null || sh == null) {
            if (in != null && in.isMouseCreated() && !(grab && rt.isHeadless())) {
                in.setMouseGrabbed(grab);
            }
            rt.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, grab ? 1 : 0);
            return;
        }
        Object cur = readObjField(sh.mcCurrentScreen, inst);
        if (!grab) {
            if (cur == null && readObjField(sh.mcTheWorld, inst) != null && sh.mcDisplayScreen != null) {
                Object screen = ensureCursorScreen();
                if (screen != null) {
                    invokeVoid1(sh.mcDisplayScreen, inst, screen, "mcDisplayScreen");
                    cursorScreenShown = (readObjField(sh.mcCurrentScreen, inst) == screen);
                    if (in != null && in.isMouseCreated()) {
                        in.setMouseGrabbed(false);
                    }
                    rt.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, 0);
                    return;
                }
            }
            if (sh.mcSetNoFocus != null && (sh.mcInGameHasFocus == null || readBoolField(sh.mcInGameHasFocus, inst, false))) {
                invokeVoid0(sh.mcSetNoFocus, inst, "mcSetNoFocus");
            }
            if (in != null && in.isMouseCreated()) {
                in.setMouseGrabbed(false);
            }
            rt.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, 0);
        } else if (cursorScreen != null && cur == cursorScreen && sh.mcDisplayScreen != null) {
            cursorScreenShown = false;
            invokeVoid1(sh.mcDisplayScreen, inst, null, "mcDisplayScreen");
            if (!rt.isHeadless()) {
                if (sh.mcSetFocus != null && readObjField(sh.mcTheWorld, inst) != null
                    && !readBoolField(sh.mcInGameHasFocus, inst, false)) {
                    invokeVoid0(sh.mcSetFocus, inst, "mcSetFocus");
                }
                if (in != null && in.isMouseCreated()) {
                    in.setMouseGrabbed(true);
                }
            }
            rt.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, 1);
        } else if (cur == null) {
            cursorScreenShown = false;
            if (!rt.isHeadless()) {
                if (sh.mcSetFocus != null && readObjField(sh.mcTheWorld, inst) != null) {
                    invokeVoid0(sh.mcSetFocus, inst, "mcSetFocus");
                }
                if (in != null && in.isMouseCreated()) {
                    in.setMouseGrabbed(true);
                }
            }
            rt.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, 1);
        }
    }

    private Object ensureCursorScreen() {
        if (cursorScreen != null) {
            return cursorScreen;
        }
        ClassLoader cl = loader;
        if (cl == null) {
            return null;
        }
        try {
            if (cursorScreenClass == null) {
                byte[] bytes = generateCursorScreen17(symbols);
                if (bytes == null) {
                    return null;
                }
                cursorScreenClass = defineClass(cl, "com.marrow.hostcore.MarrowCursorScreen17", bytes);
            }
            cursorScreen = cursorScreenClass.getConstructor().newInstance();
            return cursorScreen;
        } catch (Throwable t) {
            reportInvokeErrorOnce("ensureCursorScreen", t);
            return null;
        }
    }

    // -----------------------------------------------------------------------
    // Server lifecycle, chunks, players, PlayerInvSync (42 slots), WorldEventGate
    // -----------------------------------------------------------------------

    private void clearPendingDrops() {
        hasPendingDrops = false;
        HostWorldActions hwa = this.worldActions;
        if (hwa != null) {
            hwa.onWorldUnload();
        }
    }

    private void clearPortBusTracked() {
        VanillaPortBusBridge pb = this.portBusBridge;
        if (pb != null) {
            pb.clearTracked();
        }
    }

    private void resetForReplacedServer() {
        clearPendingDrops();
        clearPortBusTracked();
        if (rt.portStore() != null) {
            rt.portStore().clearAll();
        }
        this.appliedPortGenerations.clear();
        this.lastPreLoadedWorldDir = null;
        rt.onServerStop();
    }

    private void ensureDedicatedServerInitialized(Object server) {
        if (server != null) {
            Object prev = this.serverRef;
            if (prev != null && prev != server) {
                resetForReplacedServer();
            }
            this.serverRef = server;
            ClassLoader scl = server.getClass().getClassLoader();
            if (this.loader == null) {
                this.loader = scl;
            }
            ensureHandles(scl);
        }
        if (!serverFlagSet && (server != null || rt.isDedicatedServer())) {
            serverFlagSet = true;
            OffHeapRegion frame = rt.hostFrame();
            int flags = (frame.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_SERVER
                | (rt.isHeadless() ? HostAbi.HOST_FLAG_HEADLESS : 0)
                | (rt.isAgentEnabled() ? HostAbi.HOST_FLAG_AGENT : 0))
                & ~HostAbi.HOST_FLAG_CORE_GL;
            frame.putInt(HostAbi.HF_HOST_FLAGS, flags);
            if (frame.getInt(HostAbi.HF_MC_VERSION_ID) == 0) {
                frame.putInt(HostAbi.HF_MC_VERSION_ID, HostAbi.MC_1_7_10);
            }
        }
        ensureChunkIngestRingPublished();
        ensureLocalPlayerInvRegionPublished();
        if (!rt.isInitialized() && rt.backend().isBound() && (mc == null || rt.isDedicatedServer())) {
            synchronized (initLock) {
                if (!rt.isInitialized() && rt.backend().isBound() && (mc == null || rt.isDedicatedServer())) {
                    rt.init(0L);
                }
            }
            syncBridgeState();
        }
    }

    private void ensureWorldLoadBookkeeping(Object server) {
        if (server == null) {
            return;
        }
        Path dir = resolveWorldDirectory(server);
        Path prev = this.lastLoadedWorldDir;
        if (!worldLoadBookkeepingDone) {
            if (dir != null) {
                handleWorldLoad(server, dir);
            } else {
                worldLoadBookkeepingDone = true;
                registerMrcpRecipesFromClot();
            }
        } else if (dir != null && !dir.equals(prev)) {
            handleWorldLoad(server, dir);
        }
    }

    @Override
    public void onServerTick(Object server) {
        this.serverThread = Thread.currentThread();
        WorldEventGate gate = rt.worldEventGate();
        while (gate.isInPlayerDestroy()) {
            diag.warn("AD17_DESTROY_DEPTH_RECOVER", "Draining unbalanced WorldEventGate destroyDepth at tick boundary");
            gate.exitPlayerDestroy();
        }
        ensureDedicatedServerInitialized(server);
        ensureWorldLoadBookkeeping(server);
        syncAllPlayers(server);
        drainServerTasks(server);
        HostWorldActions hwa = this.worldActions;
        if (hwa != null && server != null) {
            if (hasPendingDrops) {
                hwa.flushPendingDrops(server);
                hasPendingDrops = hwa.pendingDropCount() > 0;
            }
            hwa.flushPendingChunkForces(server);
        }
        int out = rt.onServerTick(server);
        syncPortMirrorsToWorld(server);
        applyServerOut(out);
    }

    /** Synchronizes header pose and all 42 inventory slots for every online {@code EntityPlayerMP}. */
    public int syncAllPlayers(Object server) {
        if (server == null) {
            return 0;
        }
        List<?> players = readOnlinePlayers(server);
        PlayerInvSync invSync = rt.playerInvSync();
        seenPlayerIdsScratch.clear();
        int synced = 0;

        if (players != null) {
            for (int i = 0; i < players.size(); i++) {
                Object player = players.get(i);
                if (player == null) {
                    continue;
                }
                long entityId = readEntityId(player);
                if (entityId == 0L) {
                    continue;
                }
                seenPlayerIdsScratch.add(Long.valueOf(entityId));
                trackedPlayers.put(Long.valueOf(entityId), player);
                syncSinglePlayer(invSync, player, entityId);
                synced++;
            }
        }

        if (!trackedPlayers.isEmpty()) {
            List<Long> stale = null;
            for (Long id : trackedPlayers.keySet()) {
                if (!seenPlayerIdsScratch.contains(id)) {
                    if (stale == null) {
                        stale = new ArrayList<Long>(4);
                    }
                    stale.add(id);
                }
            }
            if (stale != null) {
                for (int i = 0; i < stale.size(); i++) {
                    Long id = stale.get(i);
                    trackedPlayers.remove(id);
                    invSync.removePlayer(id.longValue());
                }
            }
        }
        return synced;
    }

    /** Synchronizes one {@code EntityPlayerMP}'s header and all 42 slots (0..35 main, 36..39 armor, 40 empty, 41 carried). */
    public boolean syncSinglePlayer(PlayerInvSync invSync, Object player, long entityId) {
        if (invSync == null || player == null || entityId == 0L) {
            return false;
        }
        ensureHandles(player.getClass().getClassLoader());
        UUID uuid = readPlayerUuid(player);
        long uuidHi = uuid != null ? uuid.getMostSignificantBits() : 0L;
        long uuidLo = uuid != null ? uuid.getLeastSignificantBits() : entityId;
        String name = readPlayerName(player, entityId);
        int dim = readWorldDimId(readObjField(h.entWorldObj, player));
        double x = finiteOrZero(readDoubleField(h.entPosX, player, 0.0d));
        double y = finiteOrZero(readDoubleField(h.entPosY, player, 0.0d));
        double z = finiteOrZero(readDoubleField(h.entPosZ, player, 0.0d));
        float yaw = finiteOrZeroF(readFloatField(h.entYaw, player, 0.0f));
        float pitch = finiteOrZeroF(readFloatField(h.entPitch, player, 0.0f));
        Object inv = readObjField(h.playerInventory, player);
        int selectedSlot = inv != null ? readIntField(h.invCurrentItem, inv, 0) : 0;
        int gameMode = readPlayerGameMode(player);

        if (!invSync.upsertPlayer(entityId, uuidHi, uuidLo, name, dim, x, y, z, yaw, pitch, selectedSlot, gameMode)) {
            return false;
        }

        Object[] mainArr = inv != null ? asObjectArray(readObjField(h.invMain, inv)) : null;
        Object[] armorArr = inv != null ? asObjectArray(readObjField(h.invArmor, inv)) : null;
        Object carried = inv != null ? readObjField(h.invCarried, inv) : null;
        slotReader.bind(mainArr, armorArr, carried);
        boolean changed;
        try {
            changed = invSync.syncInventory(entityId, slotReader);
        } finally {
            slotReader.clear();
        }
        int curGen = invSync.getInvGen(entityId);
        if (entityId == localPlayerEntityId
            && (changed || mirroredPlayerEntityId != entityId || mirroredPlayerInvGen != curGen)) {
            mirrorLocalPlayerInventory(invSync, entityId);
        }
        if (changed) {
            pushServerEvent(HostAbi.EV_INVENTORY_DELTA, 0, (int) entityId, curGen, 0);
        }
        return changed;
    }

    private OffHeapRegion ensureLocalPlayerInvRegionPublished() {
        OffHeapRegion region = this.localPlayerInvRegion;
        if (region != null) {
            long addr = region.address();
            if (addr != 0L && rt.hostFrame().getLong(HostAbi.HF_PLAYER_INV_ADDR) != addr) {
                rt.hostFrame().putLong(HostAbi.HF_PLAYER_INV_ADDR, addr);
            }
            return region;
        }
        if (rt.isShutdown()) {
            return null;
        }
        synchronized (initLock) {
            region = this.localPlayerInvRegion;
            if (region == null && !rt.isShutdown()) {
                region = rt.backend().allocAligned(PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES, HostAbi.ALIGNMENT);
                this.localPlayerInvRegion = region;
            }
        }
        if (region != null && region.address() != 0L) {
            rt.hostFrame().putLong(HostAbi.HF_PLAYER_INV_ADDR, region.address());
        }
        return region;
    }

    private synchronized void mirrorLocalPlayerInventory(PlayerInvSync invSync, long entityId) {
        if (invSync == null || entityId == 0L) {
            return;
        }
        OffHeapRegion region = ensureLocalPlayerInvRegionPublished();
        if (region == null) {
            return;
        }
        int written = invSync.encodeInventorySnapshot(entityId, invSnapScratch, 0);
        if (written == PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES) {
            int gen = invSync.getInvGen(entityId);
            region.putBytes(0L, invSnapScratch, 0, written);
            rt.hostFrame().putInt(HostAbi.HF_PLAYER_INV_GEN, gen);
            this.mirroredPlayerEntityId = entityId;
            this.mirroredPlayerInvGen = gen;
        }
    }

    private final class ReusableSlotReader implements SlotReader {
        private Object[] main;
        private Object[] armor;
        private Object carried;

        void bind(Object[] main, Object[] armor, Object carried) {
            this.main = main;
            this.armor = armor;
            this.carried = carried;
        }

        void clear() {
            this.main = null;
            this.armor = null;
            this.carried = null;
        }

        @Override
        public void read(int slot, MutableSlot out) {
            Object stack = null;
            if (slot >= 0 && slot < 36) {
                if (main != null && slot < main.length) {
                    stack = main[slot];
                }
            } else if (slot >= 36 && slot < 40) {
                int idx = slot - 36;
                if (armor != null && idx < armor.length) {
                    stack = armor[idx];
                }
            } else if (slot == PlayerInvSync.PLAYER_CARRIED_SLOT) {
                stack = carried;
            }
            // Slot 40 is offhand: absent in Minecraft 1.7.10, stays cleared.
            if (stack == null) {
                out.clear();
                return;
            }
            int count = readIntField(h.stackSize, stack, 0);
            if (count <= 0) {
                out.clear();
                return;
            }
            Object item = invokeObj0(h.stackGetItem, stack);
            if (item == null) {
                item = readObjField(h.stackItemField, stack);
            }
            if (item == null) {
                out.clear();
                return;
            }
            String id = resolveItemId(item);
            if (id == null || id.isEmpty()) {
                out.clear();
                return;
            }
            long itemHash = Xxh64.hash(id);
            itemHashToObj.put(Long.valueOf(itemHash), item);
            int maxStack = readStackMaxSize(stack, itemHash);
            int metaId = rt.componentBridge().internStack(stack, stackSerializer);
            if (metaId == ComponentInternBridge.META_ID_INVALID) {
                diag.warn("MC17_META_INTERN_FAIL", "Failed interning stack metadata for " + id + " at slot=" + slot);
                metaId = ComponentInternBridge.META_ID_EMPTY;
            }
            out.set(itemHash, count, maxStack, metaId);
        }
    }

    private int readStackMaxSize(Object stack, long itemHash) {
        if (h.stackGetMaxStackSize != null) {
            int v = invokeInt0(h.stackGetMaxStackSize, stack, 0);
            if (v > 0 && v <= 64) {
                return v;
            }
        }
        ItemDef88[] defs = rt.itemDefs();
        for (int i = 0; i < defs.length; i++) {
            if (defs[i].idHash == itemHash && defs[i].maxStack > 0) {
                return Math.min(64, defs[i].maxStack);
            }
        }
        return PlayerInvSync.DEFAULT_MAX_STACK;
    }

    /**
     * Encodes a 1.7.10 {@code ItemStack}'s {@code itemDamage} and {@code stackTagCompound} into
     * canonical {@code MCP1} bytes using {@link Legacy1710Serializer} and {@code CompressedStreamTools}.
     */
    public byte[] encodeItemStackComponents(Object stack) {
        if (stack == null) {
            return null;
        }
        SymHandles sh = this.h;
        int damage = readIntField(sh.stackDamageGet, stack, 0);
        Object tag = readObjField(sh.stackTagGet, stack);
        if (damage == 0 && tag == null) {
            return null;
        }
        byte[] nbtBytes = null;
        if (tag != null) {
            nbtBytes = serializeNbtCompound(tag);
            if (nbtBytes != null && nbtBytes.length > ComponentInternBridge.MAX_PATCH_BYTES) {
                diag.warn("MC17_NBT_OVERSIZED", "Refusing oversized NBTTagCompound (" + nbtBytes.length + " B)");
                return null;
            }
        }
        byte[] canonical = Legacy1710Serializer.encodeLegacy1710(damage, nbtBytes);
        if (canonical != null) {
            return canonical.length > ComponentInternBridge.PATCH_HEADER_BYTES ? canonical : null;
        }
        // Preserve opaque non-NBT mock payloads (e.g. unit-test codecs) under KEY_CUSTOM_DATA.
        if (nbtBytes != null && nbtBytes.length > 0 && nbtBytes.length <= ComponentInternBridge.MAX_PAYLOAD_BYTES) {
            logOnce("nbtRawPassthrough", "Non-canonical NBT bytes preserved via KEY_CUSTOM_DATA passthrough");
            List<ComponentEntry> entries = new ArrayList<ComponentEntry>(2);
            if (damage != 0) {
                entries.add(ComponentEntry.present(
                    ComponentInternBridge.KEY_DAMAGE,
                    ComponentInternBridge.encodeI32Payload(damage)));
            }
            entries.add(ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, nbtBytes));
            return ComponentInternBridge.encodePatchChecked(entries);
        }
        return null;
    }

    /**
     * Reconstructs a 1.7.10 {@code ItemStack} with {@code itemDamage} and {@code stackTagCompound}
     * from canonical {@code MCP1} bytes using {@link Legacy1710Serializer} and {@code CompressedStreamTools}.
     */
    public Object decodeItemStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
        if (itemHash == 0L || count <= 0) {
            return null;
        }
        Object item = resolveItemByHash(itemHash);
        if (item == null) {
            diag.warn("MC17_ITEM_HASH_MISS", "Cannot decode ItemStack for unknown itemHash=0x" + Long.toHexString(itemHash));
            return null;
        }
        int damage = 0;
        Object tag = null;
        if (canonicalMcp1 != null && canonicalMcp1.length > ComponentInternBridge.PATCH_HEADER_BYTES) {
            Legacy1710Serializer serializer = rt.legacyComponentSerializer();
            LegacyStack decoded = serializer != null
                ? serializer.decodeStack(itemHash, count, metaId, canonicalMcp1)
                : Legacy1710Serializer.toLegacy1710(itemHash, count, canonicalMcp1);
            if (decoded == null) {
                diag.warn("MC17_MCP1_DECODE_FAIL", "Malformed canonical MCP1 payload for metaId=" + metaId);
                return null;
            }
            damage = decoded.damage();
            byte[] tagBytes = decoded.hasTag() ? decoded.tagNbt() : extractOpaqueCustomData(canonicalMcp1);
            if (tagBytes != null && tagBytes.length > 0) {
                tag = deserializeNbtCompound(tagBytes);
                if (tag == null) {
                    diag.warn("MC17_NBT_DECODE_FAIL", "Failed decoding NBTTagCompound for metaId=" + metaId);
                    return null;
                }
            }
        }
        Object stack = constructItemStack(item, count, damage);
        SymHandles sh = this.h;
        if (stack != null && tag != null && sh.stackTagSet != null) {
            writeObjField(sh.stackTagSet, stack, tag);
        }
        return stack;
    }

    private static byte[] extractOpaqueCustomData(byte[] canonicalMcp1) {
        List<ComponentEntry> entries = ComponentInternBridge.decodePatch(canonicalMcp1, 0, canonicalMcp1.length);
        if (entries == null) {
            return null;
        }
        for (int i = 0; i < entries.size(); i++) {
            ComponentEntry e = entries.get(i);
            if (!e.isRemoved() && ComponentInternBridge.KEY_CUSTOM_DATA.equals(e.keyId())) {
                byte[] pl = e.payload();
                if (pl == null || pl.length == 0) {
                    return null;
                }
                try {
                    JavaNbtMutf8.readNamedCompound(
                        pl, 0, pl.length, JavaNbtMutf8.DEFAULT_MAX_DEPTH, JavaNbtMutf8.DEFAULT_MAX_NODES);
                    return null;
                } catch (JavaNbtMutf8.NbtFormatException opaque) {
                    return pl;
                }
            }
        }
        return null;
    }

    private byte[] serializeNbtCompound(Object nbt) {
        NbtCodec17 override = this.nbtCodecOverride;
        if (override != null) {
            try {
                return override.writeCompound(nbt);
            } catch (IOException e) {
                diag.warn("MC17_NBT_ENCODE_IO", "NbtCodec17.writeCompound failed: " + e.getMessage());
                return null;
            }
        }
        if (h.nbtWriteDataOut == null) {
            logOnce("nbtWriteDataOut", "CompressedStreamTools.write(NBTTagCompound, DataOutput) not mapped in SymbolTable");
            return null;
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
            DataOutputStream dos = new DataOutputStream(baos);
            h.nbtWriteDataOut.invoke(nbt, (DataOutput) dos);
            dos.flush();
            return baos.toByteArray();
        } catch (Throwable t) {
            reportInvokeErrorOnce("nbtWriteDataOut", t);
            return null;
        }
    }

    private Object deserializeNbtCompound(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        NbtCodec17 override = this.nbtCodecOverride;
        if (override != null) {
            try {
                return override.readCompound(bytes);
            } catch (IOException e) {
                diag.warn("MC17_NBT_DECODE_IO", "NbtCodec17.readCompound failed: " + e.getMessage());
                return null;
            }
        }
        if (h.nbtReadDataIn == null) {
            logOnce("nbtReadDataIn", "CompressedStreamTools.read(DataInput, NBTSizeTracker) not mapped in SymbolTable");
            return null;
        }
        try {
            Object tracker = null;
            if (h.nbtTrackerCtor != null) {
                tracker = h.nbtTrackerCtor.invoke((long) ComponentInternBridge.MAX_PAYLOAD_BYTES);
            } else if (h.nbtTrackerInfinite != null) {
                tracker = h.nbtTrackerInfinite.invoke();
            }
            if (tracker == null) {
                logOnce("nbtTracker", "NBTSizeTracker unavailable in SymbolTable");
                return null;
            }
            DataInputStream dis = new DataInputStream(new ByteArrayInputStream(bytes));
            return h.nbtReadDataIn.invoke((DataInput) dis, tracker);
        } catch (Throwable t) {
            reportInvokeErrorOnce("nbtReadDataIn", t);
            return null;
        }
    }

    private Object constructItemStack(Object item, int count, int damage) {
        if (h.stackCtorItemIntInt != null) {
            try {
                return h.stackCtorItemIntInt.invoke(item, count, damage);
            } catch (Throwable t) {
                reportInvokeErrorOnce("stackCtorItemIntInt", t);
            }
        }
        if (h.stackCtorItemInt != null) {
            try {
                Object st = h.stackCtorItemInt.invoke(item, count);
                if (st != null && damage != 0 && h.stackDamageSet != null) {
                    writeIntField(h.stackDamageSet, st, damage);
                }
                return st;
            } catch (Throwable t) {
                reportInvokeErrorOnce("stackCtorItemInt", t);
            }
        }
        logOnce("stackCtor", "ItemStack(Item, int, int) constructor unavailable");
        return null;
    }

    @Override
    public void onPlayerJoin(Object player) {
        if (player != null) {
            ensureHandles(player.getClass().getClassLoader());
        }
        if (rt.isDedicatedServer() && !rt.isInitialized()) {
            ensureDedicatedServerInitialized(serverRef);
        }
        long pid = readEntityId(player);
        if (player != null && pid != 0L) {
            trackedPlayers.put(Long.valueOf(pid), player);
            syncSinglePlayer(rt.playerInvSync(), player, pid);
        }
        pushServerEvent(HostAbi.EV_PLAYER_JOIN, 0, (int) pid, 0, 0);
        applyServerOut(rt.dispatchIfActive(HostAbi.HOOK_PLAYER_JOIN));
    }

    @Override
    public void onPlayerLeave(Object player) {
        long pid = readEntityId(player);
        pushServerEvent(HostAbi.EV_PLAYER_LEAVE, 0, (int) pid, 0, 0);
        applyServerOut(rt.dispatchIfActive(HostAbi.HOOK_PLAYER_LEAVE));
        if (pid != 0L) {
            trackedPlayers.remove(Long.valueOf(pid));
            rt.playerInvSync().removePlayer(pid);
        }
    }

    @Override
    public void onNetC2S(Object packet) {
        dispatchNetC2s(null, 0L, false, packet);
    }

    @Override
    public void onCustomPayloadC2sWithHandler(Object handler, Object packet) {
        Object senderPlayer = null;
        long senderId = 0L;
        if (handler != null) {
            SymHandles sh = ensureHandles(handler.getClass().getClassLoader());
            if (sh.netPlayerEntity != null && sh.netPlayerEntity.type().parameterType(0).isInstance(handler)) {
                senderPlayer = readObjField(sh.netPlayerEntity, handler);
                if (senderPlayer != null) {
                    ensureHandles(senderPlayer.getClass().getClassLoader());
                    senderId = readEntityId(senderPlayer);
                }
            }
        }
        dispatchNetC2s(senderPlayer, senderId, senderPlayer != null, packet);
    }

    private void dispatchNetC2s(Object senderPlayer, long senderId, boolean hasAuthoritativeSender, Object packet) {
        if (packet != null) {
            SymHandles sh = ensureHandles(packet.getClass().getClassLoader());
            Object chObj = (sh.c17GetChannel != null && sh.c17GetChannel.type().parameterType(0).isInstance(packet))
                ? invokeObj0(sh.c17GetChannel, packet)
                : null;
            String rawChannel = chObj instanceof String ? (String) chObj : null;
            String channel = VanillaJeiTransferBridge.fromLegacy17WireChannel(rawChannel);
            if (VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL.equals(channel)
                || VanillaJeiTransferBridge.UTILITY_CHANNEL.equals(channel)) {
                Object dataObj = (sh.c17GetData != null && sh.c17GetData.type().parameterType(0).isInstance(packet))
                    ? invokeObj0(sh.c17GetData, packet)
                    : null;
                byte[] data = HostCoreRuntime.extractRawPayloadBytes(dataObj);
                if (data != null) {
                    if (!VanillaJeiTransferBridge.isValidLegacy17C2sFrame(rawChannel, data)) {
                        diag.warn(
                            "MC17_NET_C2S_INVALID_FRAME",
                            "Rejected C17 JEI payload channel='" + rawChannel + "' len=" + data.length
                        );
                    } else {
                        handleJeiCustomPayloadWithSender(
                            senderPlayer, senderId, hasAuthoritativeSender, channel, data, 0, data.length
                        );
                    }
                }
            }
        }
        applyServerOut(rt.dispatchIfActive(HostAbi.HOOK_NET_C2S));
        rt.drainServerCommands();
        rt.drainJeiC2sPackets();
    }

    @Override
    public void onCustomPayloadS2c17(Object handler, Object packet) {
        if (packet == null || rt.isDedicatedServer() || rt.isShutdown()) {
            return;
        }
        SymHandles sh = ensureHandles(packet.getClass().getClassLoader());
        Object chObj = (sh.s3fGetChannel != null && sh.s3fGetChannel.type().parameterType(0).isInstance(packet))
            ? invokeObj0(sh.s3fGetChannel, packet)
            : null;
        String rawChannel = chObj instanceof String ? (String) chObj : null;
        if (rawChannel == null || rawChannel.isEmpty()) {
            return;
        }
        Object dataObj = (sh.s3fGetData != null && sh.s3fGetData.type().parameterType(0).isInstance(packet))
            ? invokeObj0(sh.s3fGetData, packet)
            : null;
        byte[] data = HostCoreRuntime.extractRawPayloadBytes(dataObj);
        if (data == null) {
            return;
        }
        if (!VanillaJeiTransferBridge.isValidLegacy17S2cFrame(rawChannel, data)) {
            diag.warn(
                "MC17_NET_S2C_INVALID_FRAME",
                "Rejected S3F payload channel='" + rawChannel + "' len=" + data.length
            );
            return;
        }
        String channel = VanillaJeiTransferBridge.fromLegacy17WireChannel(rawChannel);
        if (channel == null || channel.isEmpty()) {
            return;
        }
        rt.enqueueNetS2cLocal(readLocalPlayerEntityId17(), channel, data, 0, data.length);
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
                ? resolveJeiPlayer17(senderPlayerId, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL)
                : resolveLocalJeiPlayer17(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL));
        long capturedPid = senderPlayerId;
        if (capturedPid == 0L && resolvedPlayer != null) {
            ensureHandles(resolvedPlayer.getClass().getClassLoader());
            capturedPid = readEntityId(resolvedPlayer);
        }
        final long authPid = capturedPid;
        Thread srvThread = this.serverThread;
        if (srvThread != null && srvThread != Thread.currentThread()) {
            if (off < 0 || len < 0 || off > payload.length - len) {
                return null;
            }
            final byte[] copy = Arrays.copyOfRange(payload, off, off + len);
            serverTasks.add(new ServerTask() {
                @Override
                public void run(Object server) {
                    executeJeiTransfer17(resolvedPlayer, authPid, copy, 0, copy.length);
                }
            });
            return null;
        }
        return executeJeiTransfer17(resolvedPlayer, authPid, payload, off, len);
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
                ? resolveJeiPlayer17(senderPlayerId, VanillaJeiTransferBridge.UTILITY_CHANNEL)
                : resolveLocalJeiPlayer17(VanillaJeiTransferBridge.UTILITY_CHANNEL));
        Thread srvThread = this.serverThread;
        if (srvThread != null && srvThread != Thread.currentThread()) {
            if (off < 0 || len < 0 || off > payload.length - len) {
                return null;
            }
            final byte[] copy = Arrays.copyOfRange(payload, off, off + len);
            serverTasks.add(new ServerTask() {
                @Override
                public void run(Object server) {
                    executeJeiUtility17(resolvedPlayer, copy, 0, copy.length);
                }
            });
            return null;
        }
        return executeJeiUtility17(resolvedPlayer, payload, off, len);
    }

    private VanillaJeiTransferBridge.TransferResult executeJeiTransfer17(
        Object player, long capturedAuthPid, byte[] payload, int off, int len
    ) {
        Object resolved = player;
        ClassLoader cl = resolved != null ? resolved.getClass().getClassLoader() : this.loader;
        SymHandles sh = cl != null ? ensureHandles(cl) : this.h;
        long livePid = resolved != null ? readEntityId(resolved) : 0L;
        if (resolved != null && capturedAuthPid != 0L && livePid != 0L && livePid != capturedAuthPid) {
            diag.warn(
                "MC17_JEI_SENDER_CHANGED",
                "Rejected deferred JEI transfer: sender ID changed from " + capturedAuthPid + " to " + livePid
            );
            resolved = null;
        }
        long authPid = capturedAuthPid != 0L ? capturedAuthPid : livePid;
        Object invMenu = (resolved != null && sh != null && sh.playerInvContainer != null)
            ? readObjField(sh.playerInvContainer, resolved) : null;
        Object openMenu = (resolved != null && sh != null && sh.playerOpenContainer != null)
            ? readObjField(sh.playerOpenContainer, resolved) : null;
        Object menu = openMenu != null ? openMenu : invMenu;
        boolean canReach = false;
        if (menu != null && resolved != null) {
            if (menu == invMenu) {
                canReach = true;
            } else if (sh != null && sh.containerCanInteractWith != null) {
                canReach = invokeBool1(sh.containerCanInteractWith, menu, resolved);
            } else {
                logOnce("containerCanInteractWith", "Container.canInteractWith unmapped; failing closed for JEI transfer");
            }
        }
        Integer revObj = menu != null ? jeiMenuRevisions.get(menu) : null;
        int curRev = revObj != null ? revObj.intValue() : 0;
        VanillaJeiTransferBridge.TransferResult res = rt.dispatchJeiTransfer(
            payload, off, len, resolved, authPid, menu, jeiItemResolver17, curRev, canReach, cl
        );
        if (res != null && res.changed && menu != null) {
            jeiMenuRevisions.put(menu, Integer.valueOf(res.newRev));
            if (resolved != null && authPid != 0L) {
                syncSinglePlayer(rt.playerInvSync(), resolved, authPid);
            }
        }
        return res;
    }

    private VanillaJeiTransferBridge.UtilityResult executeJeiUtility17(Object player, byte[] payload, int off, int len) {
        ClassLoader cl = player != null ? player.getClass().getClassLoader() : this.loader;
        SymHandles sh = cl != null ? ensureHandles(cl) : this.h;
        Object openMenu = (player != null && sh != null && sh.playerOpenContainer != null)
            ? readObjField(sh.playerOpenContainer, player) : null;
        Object invMenu = (player != null && sh != null && sh.playerInvContainer != null)
            ? readObjField(sh.playerInvContainer, player) : null;
        Object menu = openMenu != null ? openMenu : invMenu;
        return rt.dispatchJeiUtility(payload, off, len, player, menu, jeiItemResolver17, cl);
    }

    private Object resolveLocalJeiPlayer17(String channel) {
        if (rt.isDedicatedServer()) {
            return null;
        }
        long localPid = readLocalPlayerEntityId17();
        if (localPid != 0L) {
            return resolveJeiPlayer17(localPid, channel);
        }
        if (trackedPlayers.size() == 1) {
            return trackedPlayers.values().iterator().next();
        }
        return null;
    }

    private long readLocalPlayerEntityId17() {
        long localPid = this.localPlayerEntityId;
        if (localPid == 0L) {
            OffHeapRegion frame = rt.hostFrame();
            if (frame != null) {
                localPid = frame.getLong(HostAbi.HF_LOCAL_PLAYER_ENTITY);
            }
        }
        return localPid;
    }

    private boolean isLocalPrimaryPlayer17(long playerEntityId) {
        if (rt.isDedicatedServer()) {
            return false;
        }
        long localPid = readLocalPlayerEntityId17();
        return playerEntityId == 0L || (localPid != 0L && playerEntityId == localPid);
    }

    private boolean sendPlayerNetS2c17(long playerEntityId, String channel, byte[] payload, int off, int len) {
        if (isLocalPrimaryPlayer17(playerEntityId)) {
            return rt.enqueueNetS2cLocal(playerEntityId, channel, payload, off, len);
        }
        Object player = resolveJeiPlayer17(playerEntityId, channel);
        if (player == null) {
            diag.warn("MC17_NET_S2C_NO_PLAYER", "Dropped S2C payload channel='" + channel + "': player " + playerEntityId + " not found");
            return false;
        }
        SymHandles sh = ensureHandles(player.getClass().getClassLoader());
        if (sh == null || sh.mpNetHandler == null || sh.netSendPacket == null || sh.s3fCustomPayloadCtor == null) {
            diag.warn("MC17_NET_S2C_UNBOUND", "Dropped S2C payload channel='" + channel + "': NetHandlerPlayServer/S3FPacketCustomPayload handles unmapped");
            return false;
        }
        try {
            Object handler = sh.mpNetHandler.invoke(player);
            if (handler == null) {
                diag.warn("MC17_NET_S2C_NO_CONN", "Dropped S2C payload channel='" + channel + "': player " + playerEntityId + " has null net handler");
                return false;
            }
            String wireChannel = VanillaJeiTransferBridge.toLegacy17WireChannel(channel);
            if (wireChannel == null || payload == null || off < 0 || len < 0
                || off > payload.length - len
                || len > VanillaJeiTransferBridge.LEGACY_17_MAX_PAYLOAD_BYTES) {
                diag.warn(
                    "MC17_NET_S2C_INVALID_FRAME",
                    "Dropped S2C payload channel='" + channel + "' len=" + len + ": invalid 1.7.10 S3F frame"
                );
                return false;
            }
            byte[] copy = Arrays.copyOfRange(payload, off, off + len);
            if (!VanillaJeiTransferBridge.isValidLegacy17S2cFrame(wireChannel, copy)) {
                diag.warn(
                    "MC17_NET_S2C_INVALID_FRAME",
                    "Dropped S2C payload wireChannel='" + wireChannel + "' len=" + copy.length + ": invalid 1.7.10 S3F frame"
                );
                return false;
            }
            Object pkt = sh.s3fCustomPayloadCtor.invoke(wireChannel, copy);
            sh.netSendPacket.invoke(handler, pkt);
            return true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("MC17_NET_S2C_SEND_FAIL", "Failed sending S2C payload channel='" + channel + "' to player " + playerEntityId + ": " + t);
            return false;
        }
    }

    private HostCoreRuntime.ResolvedJeiRecipe resolveCraftingManagerRecipe17(
        int recipeId, long categoryHash, VanillaJeiTransferBridge.VanillaMenuLayout layout
    ) {
        if (recipeId < 0 || !HostCoreRuntime.layoutMatchesMrcpType(layout, MRCP_TYPE_SHAPED)) {
            return null;
        }
        if (categoryHash != 0L && layout != null && layout.defaultCategoryHash() != categoryHash) {
            return null;
        }
        ClassLoader cl = this.loader;
        SymHandles sh = cl != null ? ensureHandles(cl) : this.h;
        if (sh == null || sh.craftGetInstance == null || sh.craftGetRecipeList == null) {
            return null;
        }
        try {
            Object mgr = sh.craftGetInstance.invoke();
            Object listObj = mgr != null ? sh.craftGetRecipeList.invoke(mgr) : null;
            if (!(listObj instanceof List)) {
                return null;
            }
            List<?> list = (List<?>) listObj;
            if (recipeId >= list.size()) {
                return null;
            }
            Object rec = list.get(recipeId);
            if (rec == null) {
                return null;
            }
            if (sh.clsShapedRecipes != null && sh.clsShapedRecipes.isInstance(rec)
                && sh.shapedRecipeWidth != null && sh.shapedRecipeHeight != null && sh.shapedRecipeItems != null) {
                int gw = ((Number) sh.shapedRecipeWidth.invoke(rec)).intValue();
                int gh = ((Number) sh.shapedRecipeHeight.invoke(rec)).intValue();
                Object itemsArr = sh.shapedRecipeItems.invoke(rec);
                if (gw < 1 || gw > 3 || gh < 1 || gh > 3 || itemsArr == null || !itemsArr.getClass().isArray()) {
                    return null;
                }
                int cells = gw * gh;
                if (Array.getLength(itemsArr) < cells) {
                    return null;
                }
                VanillaJeiTransferBridge.RecipeSlot[] slots = new VanillaJeiTransferBridge.RecipeSlot[cells];
                for (int c = 0; c < cells; c++) {
                    Object stack = Array.get(itemsArr, c);
                    if (stack == null) {
                        slots[c] = VanillaJeiTransferBridge.RecipeSlot.empty(c);
                    } else {
                        long ih = jeiItemResolver17.itemHash(stack);
                        if (ih == 0L) {
                            return null;
                        }
                        slots[c] = VanillaJeiTransferBridge.RecipeSlot.exact(c, ih, 1);
                    }
                }
                return new HostCoreRuntime.ResolvedJeiRecipe(slots, gw, gh);
            }
            if (sh.clsShapelessRecipes != null && sh.clsShapelessRecipes.isInstance(rec)
                && sh.shapelessRecipeItems != null) {
                Object itemsObj = sh.shapelessRecipeItems.invoke(rec);
                if (!(itemsObj instanceof List)) {
                    return null;
                }
                List<?> items = (List<?>) itemsObj;
                if (items.isEmpty() || items.size() > 64) {
                    return null;
                }
                VanillaJeiTransferBridge.RecipeSlot[] slots = new VanillaJeiTransferBridge.RecipeSlot[items.size()];
                for (int i = 0; i < items.size(); i++) {
                    Object stack = items.get(i);
                    if (stack == null) {
                        return null;
                    }
                    long ih = jeiItemResolver17.itemHash(stack);
                    if (ih == 0L) {
                        return null;
                    }
                    slots[i] = VanillaJeiTransferBridge.RecipeSlot.exact(i, ih, 1);
                }
                return new HostCoreRuntime.ResolvedJeiRecipe(slots, 0, 0);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportInvokeErrorOnce("resolveCraftingManagerRecipe17", t);
        }
        return null;
    }

    private Object resolveJeiPlayer17(long entityId, String channel) {
        if (entityId != 0L) {
            Object p = trackedPlayers.get(Long.valueOf(entityId));
            if (p == null) {
                p = findOnlinePlayerById(activeServer(), entityId);
                if (p != null) {
                    trackedPlayers.put(Long.valueOf(entityId), p);
                }
            }
            return p;
        }
        return null;
    }

    @Override
    public void onChunkLoad(Object chunk) {
        emitChunk(HostAbi.EV_CHUNK_LOAD, HostAbi.HOOK_CHUNK_LOAD, chunk, true);
    }

    @Override
    public void onChunkUnload(Object chunk) {
        emitChunk(HostAbi.EV_CHUNK_UNLOAD, HostAbi.HOOK_CHUNK_UNLOAD, chunk, false);
    }

    @Override
    public void onChunkEvent(int kind, Object level, Object chunkOrPos, int tag) {
        if (level != null && isWorldRemote(level) && activeServer() != null) {
            return;
        }
        if (chunkOrPos != null && !(chunkOrPos instanceof int[])) {
            if (kind == HostAbi.EV_CHUNK_LOAD) {
                onChunkLoad(chunkOrPos);
            } else if (kind == HostAbi.EV_CHUNK_UNLOAD) {
                onChunkUnload(chunkOrPos);
            }
        }
    }

    private void emitChunk(int kind, long hookBit, Object chunk, boolean isLoad) {
        int cx = 0;
        int cz = 0;
        int dim = 0;
        Object world = null;
        if (chunk != null) {
            SymHandles sh = ensureHandles(chunk.getClass().getClassLoader());
            world = readObjField(sh.chunkWorldObj, chunk);
            cx = readIntField(sh.chunkX, chunk, 0);
            cz = readIntField(sh.chunkZ, chunk, 0);
            dim = readWorldDimId(world);
        }
        boolean isRemote = isWorldRemote(world);
        if (!isRemote || activeServer() == null) {
            if (isLoad) {
                ensureChunkIngestRingPublished();
                if (chunk != null) {
                    ingestChunk(chunk, false);
                }
            } else {
                rt.onChunkUnload(dim, cx, cz);
                VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
                if (opLookup != null) {
                    opLookup.unloadColumn(dim, cx, cz);
                }
                OffHeapRegion ring = rt.chunkIngestRingIfAllocated();
                if (ring != null) {
                    synchronized (chunkIngestWriteLock) {
                        ChunkIngestBridge.writeUnloadColumn(ring, dim, cx, cz, chunkIngestGen.incrementAndGet());
                    }
                }
            }
        }
        // Filter client-side chunk callbacks (World.isRemote == true) before touching the SPSC serverEvent ring.
        if (isRemote) {
            return;
        }
        pushServerEvent(kind, 0, cx, cz, dim);
        applyServerOut(rt.dispatchIfActive(hookBit));
    }

    /** Allocates (if needed) {@link HostCoreRuntime#chunkIngestRing()} and writes its address to {@code HF_MAIN_CHUNK_BUF_ADDR}. */
    public OffHeapRegion ensureChunkIngestRingPublished() {
        if (rt.isShutdown()) {
            return null;
        }
        OffHeapRegion ring = rt.chunkIngestRing();
        if (ring != null) {
            publishChunkIngestRingAddress(ring);
        }
        return ring;
    }

    private void publishChunkIngestRingAddress(OffHeapRegion ring) {
        long addr = ring.address();
        if (addr != 0L && rt.hostFrame().getLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR) != addr) {
            rt.hostFrame().putLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, addr);
        }
    }

    /**
     * Extracts all non-empty 1.7.10 {@code ExtendedBlockStorage} sections from {@code chunk} and
     * writes them into {@link HostCoreRuntime#chunkIngestRing()} via {@link ChunkIngestBridge#writeLegacy1710Section}.
     */
    public int ingestChunk(Object chunk, boolean playerEdit) {
        if (chunk == null || rt.isShutdown()) {
            return 0;
        }
        SymHandles sh = ensureHandles(chunk.getClass().getClassLoader());
        Object[] sections = readChunkStorageArrays(sh, chunk);
        if (sections == null || sections.length == 0) {
            return 0;
        }
        OffHeapRegion ring = ensureChunkIngestRingPublished();
        if (ring == null) {
            return 0;
        }
        Object world = readObjField(sh.chunkWorldObj, chunk);
        int dim = readWorldDimId(world);
        int cx = readIntField(sh.chunkX, chunk, 0);
        int cz = readIntField(sh.chunkZ, chunk, 0);
        boolean hasSky = !worldHasNoSky(sh, world);
        byte[] biomes256 = readChunkBiomes(sh, chunk);

        int written = 0;
        for (int i = 0; i < sections.length; i++) {
            Object ebs = sections[i];
            if (ebs == null) {
                continue;
            }
            if (!playerEdit && isEbsEmpty(sh, ebs)) {
                continue;
            }
            int sy = readEbsSectionY(sh, ebs, i);
            if (!writeEbsToRing(sh, ring, dim, cx, sy, cz, ebs, hasSky, biomes256, playerEdit)) {
                break;
            }
            written++;
        }
        return written;
    }

    /** Re-ingests a single dirty 16x16x16 section ({@code sy} in {@code 0..15}) from {@code chunk}. */
    public boolean onSectionDirty(Object chunk, int sy, boolean playerEdit) {
        if (chunk == null || sy < 0 || sy >= 16 || rt.isShutdown()) {
            return false;
        }
        boolean vesselOn = VesselPatchHooks.ENABLED;
        if (!vesselOn && (rt.activeHooksMask() & TERRAIN_INGEST_HOOK_MASK) == 0L) {
            return false;
        }
        SymHandles sh = ensureHandles(chunk.getClass().getClassLoader());
        Object world = readObjField(sh.chunkWorldObj, chunk);
        int dim = readWorldDimId(world);
        int cx = readIntField(sh.chunkX, chunk, 0);
        int cz = readIntField(sh.chunkZ, chunk, 0);
        if (vesselOn) {
            rt.onSectionDirty(dim, cx, sy, cz);
        }
        Object[] sections = readChunkStorageArrays(sh, chunk);
        if (sections == null) {
            return false;
        }
        OffHeapRegion ring = ensureChunkIngestRingPublished();
        if (ring == null) {
            return false;
        }
        boolean hasSky = !worldHasNoSky(sh, world);
        byte[] biomes256 = readChunkBiomes(sh, chunk);
        Object ebs = sy < sections.length ? sections[sy] : null;
        if (ebs != null && readEbsSectionY(sh, ebs, sy) != sy) {
            ebs = null;
            for (int i = 0; i < sections.length; i++) {
                if (sections[i] != null && readEbsSectionY(sh, sections[i], i) == sy) {
                    ebs = sections[i];
                    break;
                }
            }
        }
        if (ebs == null || isEbsEmpty(sh, ebs)) {
            int skyFill = hasSky ? ChunkIngestBridge.MAX_LIGHT_FILL : 0;
            byte[] sky = ebs != null ? readNibbleBytes(sh, readEbsSkyLight(sh, ebs)) : null;
            byte[] blk = ebs != null ? readNibbleBytes(sh, readEbsBlockLight(sh, ebs)) : null;
            boolean ok;
            synchronized (chunkIngestWriteLock) {
                int[] biomes64 = expandBiomes256To64(biomes256);
                ok = ChunkIngestBridge.writeUniform(
                    ring, dim, cx, sy, cz, chunkIngestGen.incrementAndGet(),
                    playerEdit, 0, sky != null ? 0 : skyFill, 0, sky, blk, biomes64);
                recordUniformOpacity17Locked(dim, cx, sy, cz, 0);
            }
            if (ok) {
                sectionsIngestedCount++;
            } else {
                logOnce("chunkIngestFull", "ChunkIngestRing full; dropped uniform section (" + cx + "," + sy + "," + cz + ")");
            }
            return ok;
        }
        return writeEbsToRing(sh, ring, dim, cx, sy, cz, ebs, hasSky, biomes256, playerEdit);
    }

    /** Looks up a chunk at {@code (sx, sz)} in {@code world} and ingests section {@code sy} when available. */
    public boolean ingestChunkSection(Object world, int sx, int sy, int sz, boolean playerEdit) {
        if (world == null || sy < 0 || sy >= 16 || rt.isShutdown()) {
            return false;
        }
        SymHandles sh = ensureHandles(world.getClass().getClassLoader());
        if (sh.worldGetChunkFromChunkCoords == null) {
            return false;
        }
        try {
            Object chunk = sh.worldGetChunkFromChunkCoords.invoke(world, sx, sz);
            return chunk != null && onSectionDirty(chunk, sy, playerEdit);
        } catch (Throwable t) {
            reportInvokeErrorOnce("worldGetChunkFromChunkCoords", t);
            return false;
        }
    }

    /**
     * Directly ingests one 1.7.10 {@code ExtendedBlockStorage} object via
     * {@link ChunkIngestBridge#writeLegacy1710Section}.
     */
    public boolean ingestChunkSection(
        int dim, int sx, int sy, int sz,
        Object extendedBlockStorage, boolean hasSky, byte[] biomeArray256, boolean playerEdit
    ) {
        if (extendedBlockStorage == null || rt.isShutdown()) {
            return false;
        }
        SymHandles sh = ensureHandles(extendedBlockStorage.getClass().getClassLoader());
        OffHeapRegion ring = ensureChunkIngestRingPublished();
        if (ring == null) {
            return false;
        }
        return writeEbsToRing(sh, ring, dim, sx, sy, sz, extendedBlockStorage, hasSky, biomeArray256, playerEdit);
    }

    private boolean writeEbsToRing(
        SymHandles sh, OffHeapRegion ring,
        int dim, int sx, int sy, int sz,
        Object ebs, boolean hasSky, byte[] biomes256, boolean playerEdit
    ) {
        byte[] lsb = readEbsLsb(sh, ebs);
        if (lsb == null || lsb.length < ChunkIngestBridge.LEGACY_LSB_BYTES) {
            logOnce("chunkBadLsb", "ExtendedBlockStorage blockLSBArray missing or shorter than 4096 B");
            return false;
        }
        byte[] msb = readNibbleBytes(sh, readEbsMsb(sh, ebs));
        byte[] meta = readNibbleBytes(sh, readEbsMeta(sh, ebs));
        if (meta == null) {
            meta = ZERO_NIBBLE_2048;
        }
        byte[] skyLight = readNibbleBytes(sh, readEbsSkyLight(sh, ebs));
        byte[] blockLight = readNibbleBytes(sh, readEbsBlockLight(sh, ebs));
        int skyFill = skyLight != null ? 0 : (hasSky ? ChunkIngestBridge.MAX_LIGHT_FILL : 0);
        boolean ok;
        synchronized (chunkIngestWriteLock) {
            int[] biomes64 = expandBiomes256To64(biomes256);
            ok = ChunkIngestBridge.writeLegacy1710Section(
                ring, dim, sx, sy, sz, chunkIngestGen.incrementAndGet(),
                playerEdit, lsb, msb, meta, skyFill, 0, skyLight, blockLight, biomes64);
            recordLegacyOpacity17Locked(dim, sx, sy, sz, lsb, msb, meta);
        }
        if (ok) {
            sectionsIngestedCount++;
        } else {
            logOnce("chunkIngestFull", "ChunkIngestRing full; dropped legacy section (" + sx + "," + sy + "," + sz + ")");
        }
        return ok;
    }

    private void recordUniformOpacity17Locked(int dim, int sx, int sy, int sz, int stateId) {
        VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
        if (opLookup == null) {
            return;
        }
        boolean[] opaque = rt.vesselOpaqueByState();
        if (opaque != null) {
            uniformPaletteScratch1[0] = (short) stateId;
            opLookup.recordSection(dim, sx, sy, sz, ChunkIngestBridge.OP_UNIFORM, 0,
                uniformPaletteScratch1, 1, null, 0, opaque);
        } else if (opLookup.loadedSectionCount() > 0) {
            opLookup.unloadSection(dim, sx, sy, sz);
        }
    }

    private void recordLegacyOpacity17Locked(
        int dim, int sx, int sy, int sz, byte[] lsb, byte[] msb, byte[] meta
    ) {
        VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
        if (opLookup == null) {
            return;
        }
        boolean[] opaque = rt.vesselOpaqueByState();
        if (opaque != null) {
            opLookup.recordLegacy1710Section(dim, sx, sy, sz, lsb, msb, meta, opaque);
        } else if (opLookup.loadedSectionCount() > 0) {
            opLookup.unloadSection(dim, sx, sy, sz);
        }
    }

    private Object[] readChunkStorageArrays(SymHandles sh, Object chunk) {
        Object raw = null;
        if (sh.chunkGetStorageArrays != null) {
            raw = invokeObj0(sh.chunkGetStorageArrays, chunk);
        }
        if (raw == null && sh.chunkStorageArrays != null) {
            raw = readObjField(sh.chunkStorageArrays, chunk);
        }
        return asObjectArray(raw);
    }

    private byte[] readChunkBiomes(SymHandles sh, Object chunk) {
        Object raw = null;
        if (sh.chunkGetBiomeArray != null) {
            raw = invokeObj0(sh.chunkGetBiomeArray, chunk);
        }
        if (raw == null && sh.chunkBiomeArray != null) {
            raw = readObjField(sh.chunkBiomeArray, chunk);
        }
        return (raw instanceof byte[] && ((byte[]) raw).length >= 256) ? (byte[]) raw : null;
    }

    private int[] expandBiomes256To64(byte[] biomes256) {
        if (biomes256 == null || biomes256.length < 256) {
            return null;
        }
        int[] out = this.biomeScratch64;
        for (int qy = 0; qy < 4; qy++) {
            int yBase = qy * 16;
            for (int qz = 0; qz < 4; qz++) {
                int bz = qz * 4;
                int zBase = yBase + qz * 4;
                for (int qx = 0; qx < 4; qx++) {
                    out[zBase + qx] = biomes256[(bz << 4) | (qx * 4)] & 0xFF;
                }
            }
        }
        return out;
    }

    private boolean isEbsEmpty(SymHandles sh, Object ebs) {
        if (sh.ebsIsEmpty == null) {
            return false;
        }
        try {
            Object v = sh.ebsIsEmpty.invoke(ebs);
            return (v instanceof Boolean) && ((Boolean) v).booleanValue();
        } catch (Throwable t) {
            reportInvokeErrorOnce("ebsIsEmpty", t);
            return false;
        }
    }

    private int readEbsSectionY(SymHandles sh, Object ebs, int fallbackIndex) {
        if (sh.ebsGetYLocation != null) {
            return invokeInt0(sh.ebsGetYLocation, ebs, fallbackIndex << 4) >> 4;
        }
        if (sh.ebsYBase != null) {
            return readIntField(sh.ebsYBase, ebs, fallbackIndex << 4) >> 4;
        }
        return fallbackIndex;
    }

    private byte[] readEbsLsb(SymHandles sh, Object ebs) {
        Object raw = sh.ebsGetLsb != null ? invokeObj0(sh.ebsGetLsb, ebs) : null;
        if (raw == null && sh.ebsLsb != null) {
            raw = readObjField(sh.ebsLsb, ebs);
        }
        return (raw instanceof byte[]) ? (byte[]) raw : null;
    }

    private Object readEbsMsb(SymHandles sh, Object ebs) {
        Object raw = sh.ebsGetMsb != null ? invokeObj0(sh.ebsGetMsb, ebs) : null;
        return (raw == null && sh.ebsMsb != null) ? readObjField(sh.ebsMsb, ebs) : raw;
    }

    private Object readEbsMeta(SymHandles sh, Object ebs) {
        Object raw = sh.ebsGetMeta != null ? invokeObj0(sh.ebsGetMeta, ebs) : null;
        return (raw == null && sh.ebsMeta != null) ? readObjField(sh.ebsMeta, ebs) : raw;
    }

    private Object readEbsSkyLight(SymHandles sh, Object ebs) {
        Object raw = sh.ebsGetSkyLight != null ? invokeObj0(sh.ebsGetSkyLight, ebs) : null;
        return (raw == null && sh.ebsSkyLight != null) ? readObjField(sh.ebsSkyLight, ebs) : raw;
    }

    private Object readEbsBlockLight(SymHandles sh, Object ebs) {
        Object raw = sh.ebsGetBlockLight != null ? invokeObj0(sh.ebsGetBlockLight, ebs) : null;
        return (raw == null && sh.ebsBlockLight != null) ? readObjField(sh.ebsBlockLight, ebs) : raw;
    }

    private byte[] readNibbleBytes(SymHandles sh, Object nibbleArray) {
        if (nibbleArray == null || sh.nibbleData == null) {
            return null;
        }
        Object raw = readObjField(sh.nibbleData, nibbleArray);
        if (raw instanceof byte[] && ((byte[]) raw).length >= ChunkIngestBridge.LIGHT_ARRAY_BYTES) {
            return (byte[]) raw;
        }
        return null;
    }

    private boolean worldHasNoSky(SymHandles sh, Object world) {
        if (world == null || sh.worldProvider == null || sh.providerHasNoSky == null) {
            return false;
        }
        Object provider = readObjField(sh.worldProvider, world);
        return provider != null && readBoolField(sh.providerHasNoSky, provider, false);
    }

    @Override
    public synchronized void onWorldBeforeChunksLoad(Object saveDirOrServer) {
        onWorldBeforeChunksLoad(saveDirOrServer, null);
    }

    @Override
    public synchronized void onWorldBeforeChunksLoad(Object serverOrDir, String folderName) {
        rt.onBeforeWorldLoad();
        Object srv = null;
        Path dir = null;
        if (serverOrDir instanceof Path) {
            dir = ((Path) serverOrDir).toAbsolutePath();
        } else if (serverOrDir instanceof File) {
            dir = ((File) serverOrDir).toPath().toAbsolutePath();
        } else if (serverOrDir instanceof String) {
            String s = ((String) serverOrDir).trim();
            if (!s.isEmpty()) {
                dir = java.nio.file.Paths.get(s).toAbsolutePath();
            }
        } else if (serverOrDir != null) {
            ClassLoader cl = serverOrDir.getClass().getClassLoader();
            if (cl != null) {
                ensureHandles(cl);
            }
            if (h.clsISaveHandler != null && h.clsISaveHandler.isInstance(serverOrDir)
                && h.saveHandlerGetWorldDir != null) {
                Object fileObj = invokeObj0(h.saveHandlerGetWorldDir, serverOrDir);
                if (fileObj instanceof File) {
                    dir = ((File) fileObj).toPath().toAbsolutePath();
                }
            } else {
                srv = serverOrDir;
                ensureDedicatedServerInitialized(srv);
                if (folderName != null && !folderName.isEmpty() && h.srvAnvilFile != null) {
                    Object base = readObjField(h.srvAnvilFile, srv);
                    if (base instanceof File) {
                        dir = new File((File) base, folderName).toPath().toAbsolutePath();
                    }
                }
                if (dir == null) {
                    dir = resolveWorldDirectory(srv);
                }
            }
        }
        if (dir == null && folderName != null && !folderName.isEmpty()) {
            Path existing = rt.worldDir();
            dir = existing != null ? existing.toAbsolutePath() : null;
        }
        if (dir != null) {
            Path normDir = dir.toAbsolutePath().normalize();
            handleWorldLoad(srv, normDir);
            this.lastPreLoadedWorldDir = normDir;
            if (!rt.isWorldIdMapLoadFailed()) {
                diag.info("MC17_WORLD_RECONCILED_PRE_CHUNK", "Reconciled WorldIdMap17 before chunks load: " + normDir);
            }
        }
    }

    @Override
    public void onWorldEvent(int hookBitIdx, Object server, int versionTag) {
        ensureDedicatedServerInitialized(server);
        if (hookBitIdx == 25) {
            Path rawDir = resolveWorldDirectory(server);
            Path dir = rawDir != null ? rawDir.toAbsolutePath().normalize() : null;
            Path pre = this.lastPreLoadedWorldDir;
            if (worldLoadBookkeepingDone && dir != null && dir.equals(pre)) {
                this.lastPreLoadedWorldDir = null;
                if (server != null) {
                    this.serverRef = server;
                }
                registerMrcpRecipesFromClot();
                publishVanillaRegistryCatalogIfNeeded(server != null ? server.getClass().getClassLoader() : this.loader);
                return;
            }
            this.lastPreLoadedWorldDir = null;
            handleWorldLoad(server, dir);
        } else if (hookBitIdx == 26) {
            handleWorldSave(server, resolveWorldDirectory(server));
        } else {
            applyServerOut(rt.dispatchIfActive(1L << (hookBitIdx & 63)));
        }
    }

    /**
     * Loads and reconciles {@code <world>/data/marrow/registry_remap.msav}, preserves runtime
     * {@code defId -> defToBlockObj} bindings across the reloaded {@link WorldIdMap17}, and
     * atomically writes the remap file when newly assigned IDs are present.
     */
    public int handleWorldLoad(Object server, Path explicitWorldDir) {
        requestDestroyShadowResources(false);
        Object prevServer = this.serverRef;
        Path prevDir = this.lastLoadedWorldDir;
        if (server != null) {
            if (prevServer != null && prevServer != server) {
                resetForReplacedServer();
            }
            this.serverRef = server;
        }
        Path dir = explicitWorldDir != null ? explicitWorldDir.toAbsolutePath() : rt.worldDir();
        if (dir != null && prevDir != null && !dir.equals(prevDir)) {
            clearPendingDrops();
            clearPortBusTracked();
            if (rt.portStore() != null) {
                rt.portStore().clearAll();
            }
        }
        int out = rt.onWorldLoad(dir);
        if (rt.isWorldIdMapLoadFailed()) {
            diag.warn("MC17_REMAP_RECONCILE_SKIPPED",
                "Skipping WorldIdMap17 reconciliation and write after load failure in " + dir);
            this.lastLoadedWorldDir = dir;
            this.worldLoadBookkeepingDone = true;
            this.worldSaveBookkeepingDone = false;
            this.appliedPortGenerations.clear();
            registerMrcpRecipesFromClot();
            publishVanillaRegistryCatalogIfNeeded(server != null ? server.getClass().getClassLoader() : this.loader);
            return applyServerOut(out);
        }
        WorldIdMap17 map = rt.worldIdMap17();

        boolean changed = false;
        if (!blockBindings.isEmpty()) {
            List<String> names = new ArrayList<String>(blockBindings.size());
            for (RegisteredBinding b : blockBindings.values()) {
                if (b.name != null && !b.name.isEmpty()) {
                    names.add(b.name);
                }
            }
            WorldIdMap17.Diff diff = map.reconcileBlocks(names);
            if (diff.added > 0) {
                changed = true;
            }
            if (diff.missing > 0 || diff.overflow > 0) {
                diag.warn(
                    "MC17_BLOCK_REMAP_DIFF",
                    "Block remap reconcile: preserved=" + diff.preserved + " added=" + diff.added
                        + " missing=" + diff.missing + " overflow=" + diff.overflow);
            }
            for (RegisteredBinding b : blockBindings.values()) {
                int numId = b.name != null ? map.blockId(b.name) : -1;
                int bindId = (numId >= 0 && numId <= WorldIdMap17.BLOCK_ID_MAX) ? numId : b.numericId;
                map.bindBlock(b.defId, bindId, b.obj);
            }
        }
        if (!blockItemBindings.isEmpty()) {
            for (RegisteredBinding b : blockItemBindings.values()) {
                int numId = b.name != null ? map.blockId(b.name) : -1;
                int bindId = (numId >= 0 && numId <= WorldIdMap17.BLOCK_ID_MAX) ? numId : b.numericId;
                if (!itemBindings.containsKey(Integer.valueOf(b.defId))) {
                    map.bindItem(b.defId, bindId, b.obj);
                }
            }
        }
        if (!itemBindings.isEmpty()) {
            Set<String> blockNames = new HashSet<String>(blockBindings.size() * 2 + 1);
            for (RegisteredBinding b : blockBindings.values()) {
                if (b.name != null && !b.name.isEmpty()) {
                    blockNames.add(b.name);
                }
            }
            List<String> names = new ArrayList<String>(itemBindings.size());
            for (RegisteredBinding b : itemBindings.values()) {
                if (b.name != null && !b.name.isEmpty() && !blockNames.contains(b.name)) {
                    names.add(b.name);
                }
            }
            if (!names.isEmpty()) {
                WorldIdMap17.Diff diff = map.reconcileItems(names);
                if (diff.added > 0) {
                    changed = true;
                }
                if (diff.missing > 0 || diff.overflow > 0) {
                    diag.warn(
                        "MC17_ITEM_REMAP_DIFF",
                        "Item remap reconcile: preserved=" + diff.preserved + " added=" + diff.added
                            + " missing=" + diff.missing + " overflow=" + diff.overflow);
                }
            }
            for (RegisteredBinding b : itemBindings.values()) {
                int numId = -1;
                if (b.name != null) {
                    numId = blockNames.contains(b.name) ? map.blockId(b.name) : map.itemId(b.name);
                }
                int bindId = (numId >= 0 && numId <= WorldIdMap17.ITEM_ID_MAX) ? numId : b.numericId;
                map.bindItem(b.defId, bindId, b.obj);
                if (blockNames.contains(b.name) && bindId != b.numericId) {
                    itemBindings.put(Integer.valueOf(b.defId), new RegisteredBinding(b.defId, b.name, bindId, b.obj));
                }
            }
        }

        if (dir != null) {
            Path remapPath = java.nio.file.Paths.get(WorldIdMap17.buildRemapPath(dir.toString()));
            if (changed || !Files.isRegularFile(remapPath)) {
                rt.saveWorldIdMap(dir);
            }
        }

        remapVanillaRegistryEntries17(map);
        this.lastLoadedWorldDir = dir;
        this.worldLoadBookkeepingDone = true;
        this.worldSaveBookkeepingDone = false;
        this.appliedPortGenerations.clear();
        registerMrcpRecipesFromClot();
        publishVanillaRegistryCatalogIfNeeded(server != null ? server.getClass().getClassLoader() : this.loader);
        return applyServerOut(out);
    }

    private void remapVanillaRegistryEntries17(WorldIdMap17 map) {
        if (map == null || h.regAddObject == null) {
            return;
        }
        Object blkReg = readStaticObj(h.blockRegistryGet);
        if (blkReg != null && !blockBindings.isEmpty()) {
            remapSingleRegistry17(blkReg, blockBindings, map, true);
        }
        Object itemReg = readStaticObj(h.itemRegistryGet);
        if (itemReg != null) {
            if (!blockItemBindings.isEmpty()) {
                remapSingleRegistry17(itemReg, blockItemBindings, map, true);
            }
            if (!itemBindings.isEmpty()) {
                remapSingleRegistry17(itemReg, itemBindings, map, false);
            }
        }
    }

    private void remapSingleRegistry17(
        Object reg, Map<Integer, RegisteredBinding> bindings, WorldIdMap17 map, boolean useBlockIds
    ) {
        Map<Integer, Object> oldById = null;
        Set<Integer> newIds = null;
        List<RegisteredBinding> updates = null;
        for (RegisteredBinding b : bindings.values()) {
            if (b == null || b.name == null || b.obj == null) {
                continue;
            }
            int targetId = useBlockIds ? map.blockId(b.name) : map.itemId(b.name);
            int maxId = useBlockIds ? WorldIdMap17.BLOCK_ID_MAX : WorldIdMap17.ITEM_ID_MAX;
            if (targetId < 0 || targetId > maxId || targetId == b.numericId) {
                continue;
            }
            if (oldById == null) {
                oldById = new LinkedHashMap<Integer, Object>();
                newIds = new HashSet<Integer>();
                updates = new ArrayList<RegisteredBinding>();
            }
            oldById.put(Integer.valueOf(b.numericId), b.obj);
            newIds.add(Integer.valueOf(targetId));
            updates.add(new RegisteredBinding(b.defId, b.name, targetId, b.obj));
        }
        if (updates == null) {
            return;
        }
        clearVacatedRegistrySlots17(reg, oldById, newIds);
        for (int i = 0; i < updates.size(); i++) {
            RegisteredBinding u = updates.get(i);
            try {
                h.regAddObject.invoke(reg, u.numericId, u.name, u.obj);
                bindings.put(Integer.valueOf(u.defId), u);
            } catch (Throwable t) {
                reportInvokeErrorOnce("remapSingleRegistry17", t);
            }
        }
        diag.info("MC17_REGISTRY_REMAPPED",
            "Remapped " + updates.size() + " 1.7.10 " + (useBlockIds ? "block" : "item") + " registry IDs");
    }

    @SuppressWarnings("unchecked")
    private void clearVacatedRegistrySlots17(Object reg, Map<Integer, Object> oldById, Set<Integer> newIds) {
        if (h.regUnderlyingIntMap == null || h.objIntObjectList == null || oldById.isEmpty()) {
            return;
        }
        Object idMap = readObjField(h.regUnderlyingIntMap, reg);
        Object listObj = idMap != null ? readObjField(h.objIntObjectList, idMap) : null;
        if (!(listObj instanceof List<?>)) {
            return;
        }
        List<Object> list = (List<Object>) listObj;
        for (Map.Entry<Integer, Object> e : oldById.entrySet()) {
            Integer oldId = e.getKey();
            if (newIds.contains(oldId)) {
                continue;
            }
            int idx = oldId.intValue();
            if (idx >= 0 && idx < list.size() && list.get(idx) == e.getValue()) {
                list.set(idx, null);
            }
        }
    }

    /** Atomically saves {@code <world>/data/marrow/registry_remap.msav} and dispatches {@code HOOK_WORLD_SAVE}. */
    public int handleWorldSave(Object server, Path explicitWorldDir) {
        if (server != null) {
            this.serverRef = server;
        }
        reconcilePendingBindings(rt.worldIdMap17());
        Path dir = explicitWorldDir != null ? explicitWorldDir.toAbsolutePath() : rt.worldDir();
        this.worldSaveBookkeepingDone = true;
        return applyServerOut(rt.onWorldSave(dir));
    }

    private void reconcilePendingBindings(WorldIdMap17 map) {
        if (map == null || rt.isWorldIdMapLoadFailed()) {
            return;
        }
        if (!blockBindings.isEmpty()) {
            boolean needs = false;
            List<String> names = new ArrayList<String>(blockBindings.size());
            for (RegisteredBinding b : blockBindings.values()) {
                if (b.name != null && !b.name.isEmpty()) {
                    names.add(b.name);
                    if (map.blockId(b.name) < 0) {
                        needs = true;
                    }
                }
            }
            if (needs) {
                map.reconcileBlocks(names);
            }
        }
        if (!itemBindings.isEmpty()) {
            boolean needs = false;
            List<String> names = new ArrayList<String>(itemBindings.size());
            for (RegisteredBinding b : itemBindings.values()) {
                if (b.name != null && !b.name.isEmpty()) {
                    names.add(b.name);
                    if (map.itemId(b.name) < 0) {
                        needs = true;
                    }
                }
            }
            if (needs) {
                map.reconcileItems(names);
            }
        }
    }

    private Path resolveWorldDirectory(Object server) {
        if (server == null) {
            return rt.worldDir();
        }
        if (h.srvWorldForDim != null) {
            try {
                Object overworld = h.srvWorldForDim.invoke(server, 0);
                if (overworld != null) {
                    Object saveHandler = h.worldGetSaveHandler != null
                        ? h.worldGetSaveHandler.invoke(overworld)
                        : readObjField(h.worldSaveHandlerField, overworld);
                    if (saveHandler != null && h.saveHandlerGetWorldDir != null) {
                        Object fileObj = h.saveHandlerGetWorldDir.invoke(saveHandler);
                        if (fileObj instanceof File) {
                            return ((File) fileObj).toPath().toAbsolutePath();
                        }
                    }
                }
            } catch (Throwable t) {
                reportInvokeErrorOnce("resolveWorldDirectory", t);
            }
        }
        return rt.worldDir();
    }

    @Override
    public void onCommandExec(Object source, String cmd, int versionTag) {
        onCommandExecVeto(source, cmd);
    }

    @Override
    public boolean onCommandExecVeto(Object source, String command) {
        if (source != null) {
            ensureHandles(source.getClass().getClassLoader());
        }
        SymHandles sh = this.h;
        long senderId = 0L;
        if (source != null && (sh.clsEntity == null || sh.clsEntity.isInstance(source))) {
            senderId = readEntityId(source);
        }
        int out = rt.dispatchCommandExecRaw(senderId, command);
        applyServerOut(out);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    @Override
    public boolean onCombatDamage(Object victim, Object damageSource, float amount) {
        if (victim == null) {
            return false;
        }
        SymHandles sh = ensureHandles(victim.getClass().getClassLoader());
        Object world = readObjField(sh.entWorldObj, victim);
        if (isWorldRemote(world)) {
            return false;
        }
        long victimId = readEntityId(victim);
        Object attacker = null;
        if (damageSource != null && sh.damageSourceGetEntity != null
            && sh.damageSourceGetEntity.type().parameterType(0).isInstance(damageSource)) {
            attacker = invokeObj0(sh.damageSourceGetEntity, damageSource);
        }
        long attackerId = 0L;
        long weaponHash = 0L;
        int flags = 0;
        if (attacker != null) {
            attackerId = readEntityId(attacker);
            if (sh.livingGetHeldItem != null
                && (sh.clsEntityLiving == null || sh.clsEntityLiving.isInstance(attacker))
                && sh.livingGetHeldItem.type().parameterType(0).isInstance(attacker)) {
                Object stack = invokeObj0(sh.livingGetHeldItem, attacker);
                if (stack != null) {
                    int count = readIntField(sh.stackSize, stack, 0);
                    if (count > 0 || sh.stackSize == null) {
                        weaponHash = jeiItemResolver17.itemHash(stack);
                        flags = readCustomEnchantLevel17(sh, stack);
                    }
                }
            }
        }
        int out = rt.dispatchCombatDamageRaw(attackerId, victimId, weaponHash, amount, flags);
        applyServerOut(out);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    private int readCustomEnchantLevel17(SymHandles sh, Object stack) {
        if (sh.enchantHelperGetLevel == null || stack == null) {
            return 0;
        }
        ProxyEntityFactory.RegisteredEnchantment[] regs = ProxyEntityFactory.registeredEnchantments17();
        if (regs == null || regs.length == 0) {
            return 0;
        }
        int maxLevel = 0;
        for (int i = 0; i < regs.length; i++) {
            ProxyEntityFactory.RegisteredEnchantment reg = regs[i];
            if (reg == null) {
                continue;
            }
            try {
                int lvl = (int) sh.enchantHelperGetLevel.invoke(reg.legacySlot, stack);
                if (lvl > maxLevel) {
                    maxLevel = lvl;
                }
            } catch (Throwable t) {
                reportInvokeErrorOnce("EnchantmentHelper.getEnchantmentLevel", t);
                break;
            }
        }
        return Math.max(0, Math.min(255, maxLevel));
    }

    private boolean isPlayerCreative17(Object player) {
        if (player == null) {
            return false;
        }
        SymHandles sh = ensureHandles(player.getClass().getClassLoader());
        if (sh.playerCapabilities != null && sh.capIsCreativeMode != null
            && sh.playerCapabilities.type().parameterType(0).isInstance(player)) {
            Object caps = readObjField(sh.playerCapabilities, player);
            if (caps != null && sh.capIsCreativeMode.type().parameterType(0).isInstance(caps)) {
                return readBoolField(sh.capIsCreativeMode, caps, false);
            }
        }
        if (sh.mpItemInWorldManager != null && sh.iiwmIsCreative != null
            && sh.mpItemInWorldManager.type().parameterType(0).isInstance(player)) {
            Object iiwm = readObjField(sh.mpItemInWorldManager, player);
            if (iiwm != null && sh.iiwmIsCreative.type().parameterType(0).isInstance(iiwm)) {
                try {
                    return (boolean) sh.iiwmIsCreative.invoke(iiwm);
                } catch (Throwable t) {
                    reportInvokeErrorOnce("ItemInWorldManager.isCreative", t);
                }
            }
        }
        return false;
    }

    @Override
    public int onBlockInteract(Object player, Object world, Object stack, int x, int y, int z, int face) {
        return onBlockInteractInternal(-1, player, world, null, stack, x, y, z, face);
    }

    private int onBlockInteractInternal(
        int defId, Object player, Object world, Object stateHint, Object stack, int x, int y, int z, int face
    ) {
        if (world != null) {
            ensureHandles(world.getClass().getClassLoader());
        } else if (player != null) {
            ensureHandles(player.getClass().getClassLoader());
        }
        boolean isClient = isWorldRemote(world);
        if (isClient && marrowScreenOpen && !isVanillaScreenOpen()) {
            return HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_CANCEL_INTERACT;
        }
        int validFace = (face >= 0 && face <= 5) ? face : -1;
        boolean sneaking = isSneaking(player);
        Object blockObj = readBlockAt(world, x, y, z);
        if (blockObj == null) {
            blockObj = stateHint;
        }

        syncHeldItem(player, stack);
        OffHeapRegion frame = rt.hostFrame();
        frame.putInt(HostAbi.HF_CLICKED_FACE, validFace);
        frame.putByte(HostAbi.HF_TARGET_BLOCK_FACE, (byte) (validFace >= 0 ? validFace : FACE_NONE));
        frame.putInt(HostAbi.HF_INTERACT_FLAGS, sneaking ? INTERACT_FLAG_SNEAKING : 0);
        lastClickedFace = validFace;

        int cancelMask = HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_CANCEL_INTERACT;
        int prevOut = frame.getInt(HostAbi.HF_OUT_FLAGS);
        if ((prevOut & cancelMask) != 0) {
            frame.putInt(HostAbi.HF_OUT_FLAGS, prevOut & ~cancelMask);
        }

        int effectiveDefId = 0;
        if (blockObj != null) {
            WorldEventGate.DefIdResolver resolver = rt.blockDefIdResolver();
            if (resolver != null) {
                effectiveDefId = resolver.resolveDefId(blockObj);
            }
            if (effectiveDefId == 0) {
                effectiveDefId = lookupBlockDefId(blockObj);
            }
        }
        if (effectiveDefId == 0 && defId >= 0 && defId < WorldEventGate.DEF_ID_MASK) {
            effectiveDefId = defId + 1;
        }
        int out;
        if (effectiveDefId > 0) {
            out = rt.onBlockEvent(
                isClient,
                false,
                WorldEventGate.EV_BLOCK_INTERACT,
                readEntityId(player),
                readWorldDimId(world),
                WorldEventGate.packBlockPos(x, y, z),
                validFace >= 0 ? validFace : 0,
                effectiveDefId,
                0,
                0,
                sneaking,
                stack);
        } else {
            out = rt.onBlockEvent(
                isClient,
                false,
                WorldEventGate.EV_BLOCK_INTERACT,
                readEntityId(player),
                readWorldDimId(world),
                x,
                y,
                z,
                validFace >= 0 ? validFace : 0,
                blockObj,
                0,
                sneaking,
                stack);
        }

        int postOut = frame.getInt(HostAbi.HF_OUT_FLAGS);
        int frameCancel = postOut & cancelMask;
        if (frameCancel != 0) {
            frame.putInt(HostAbi.HF_OUT_FLAGS, postOut & ~frameCancel);
            out |= frameCancel;
        }
        out = isClient ? applyOut(out) : applyServerOut(out);
        lastInteractCancelled = WorldEventGate.isVetoed(out);
        return out;
    }

    @Override
    public int onBlockInteract(
        int defId, Object stack, Object state, Object level, Object pos,
        Object player, Object hand, Object hit, int tag
    ) {
        int[] xyz = unpackPosArg(pos);
        int face = (hit instanceof Integer) ? ((Integer) hit).intValue() : -1;
        return onBlockInteractInternal(defId, player, level, state, stack, xyz[0], xyz[1], xyz[2], face);
    }

    @Override
    public int onBlockUse(int defId, Object state, Object level, Object pos, Object player, Object hit, int tag) {
        int[] xyz = unpackPosArg(pos);
        int face = (hit instanceof Integer) ? ((Integer) hit).intValue() : -1;
        return onBlockInteractInternal(defId, player, level, state, null, xyz[0], xyz[1], xyz[2], face);
    }

    @Override
    public void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {
        int[] xyz = unpackPosArg(pos);
        boolean isClient = isWorldRemote(level);
        long pos64 = WorldEventGate.packBlockPos(xyz[0], xyz[1], xyz[2]);
        int face = ProxyBlockFactory.consumePlacedSide17(defId, xyz[0], xyz[1], xyz[2]);
        int wireDefId = (defId >= 0 && defId < WorldEventGate.DEF_ID_MASK) ? (defId + 1) : 0;
        int out = rt.onBlockEvent(
            isClient,
            false,
            WorldEventGate.EV_BLOCK_PLACE,
            readEntityId(placer),
            readWorldDimId(level),
            pos64,
            face,
            wireDefId,
            0,
            0,
            false,
            stack);
        if (!isClient && level != null && this.h.worldGetChunkFromChunkCoords != null) {
            ingestChunkSection(level, xyz[0] >> 4, xyz[1] >> 4, xyz[2] >> 4, true);
        }
        applyServerOut(out);
    }

    @Override
    public void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {
        int[] xyz = unpackPosArg(pos);
        boolean isClient = isWorldRemote(level);
        long pos64 = WorldEventGate.packBlockPos(xyz[0], xyz[1], xyz[2]);
        boolean fromPassive = rt.worldEventGate().isInPlayerDestroy();
        int wireDefId = (defId >= 0 && defId < WorldEventGate.DEF_ID_MASK) ? (defId + 1) : 0;
        int out = rt.onBlockEvent(
            isClient,
            fromPassive,
            WorldEventGate.EV_BLOCK_BREAK,
            0L,
            readWorldDimId(level),
            pos64,
            0,
            wireDefId,
            0,
            0,
            false,
            null,
            WorldEventGate.EV_FLAG_COMMITTED);
        if (!isClient && level != null && this.h.worldGetChunkFromChunkCoords != null) {
            ingestChunkSection(level, xyz[0] >> 4, xyz[1] >> 4, xyz[2] >> 4, true);
        }
        applyServerOut(out);
    }

    /**
     * Fires an authoritative player-initiated block break while marking the {@link WorldEventGate}
     * destroy guard so nested passive {@link #onBlockBreak} callbacks are deduplicated cleanly.
     */
    public int onPlayerBlockBreak(Object player, Object world, int x, int y, int z, int defId) {
        WorldEventGate gate = rt.worldEventGate();
        gate.enterPlayerDestroy();
        long pos64 = WorldEventGate.packBlockPos(x, y, z);
        int extraFlags = isPlayerCreative17(player) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        int wireDefId = (defId >= 0 && defId < WorldEventGate.DEF_ID_MASK) ? (defId + 1) : 0;
        return applyServerOut(rt.onBlockEvent(
            isWorldRemote(world),
            false,
            WorldEventGate.EV_BLOCK_BREAK,
            readEntityId(player),
            readWorldDimId(world),
            pos64,
            0,
            wireDefId,
            0,
            0,
            false,
            null,
            extraFlags));
    }

    /** Exits the active player-destroy scope paired with {@link #onPlayerBlockBreak}. */
    public void exitPlayerBlockBreak() {
        rt.worldEventGate().exitPlayerDestroy();
    }

    @Override
    public boolean onTryHarvestBlock17Head(Object iiwm, int x, int y, int z) {
        if (iiwm == null) {
            return false;
        }
        ClassLoader cl = iiwm.getClass().getClassLoader();
        SymHandles sh = cl != null ? ensureHandles(cl) : this.h;
        Object world = sh != null ? readObjField(sh.iiwmTheWorld, iiwm) : null;
        Object player = sh != null ? readObjField(sh.iiwmThisPlayerMP, iiwm) : null;
        int wireDefId = 0;
        if (world != null) {
            Object blockObj = readBlockAt(world, x, y, z);
            if (blockObj != null) {
                WorldEventGate.DefIdResolver resolver = rt.blockDefIdResolver();
                if (resolver != null) {
                    wireDefId = resolver.resolveDefId(blockObj);
                }
                if (wireDefId == 0) {
                    wireDefId = lookupBlockDefId(blockObj);
                }
            }
        }
        int out = onPlayerBlockBreak(player, world, x, y, z, wireDefId > 0 ? (wireDefId - 1) : -1);
        boolean suppress = rt.consumeLastBlockBreakSuppressVanillaDrops();
        if (WorldEventGate.isVetoed(out)) {
            if (rt.worldEventGate().isInPlayerDestroy()) {
                exitPlayerBlockBreak();
            }
            return true;
        }
        rt.enterPlayerDestroyScope(world, WorldEventGate.packBlockPos(x, y, z), suppress);
        return false;
    }

    @Override
    public void onTryHarvestBlock17Tail() {
        if (rt.worldEventGate().isInPlayerDestroy()) {
            exitPlayerBlockBreak();
        }
        rt.exitPlayerDestroyScope();
    }

    @Override
    public boolean shouldSuppressBlockDrops17(Object world, int x, int y, int z) {
        return rt.shouldSuppressPlayerDestroyDrops(world, WorldEventGate.packBlockPos(x, y, z));
    }

    private void syncHeldItem(Object player, Object explicitStack) {
        int slot = 0;
        Object stack = explicitStack;
        if (player != null) {
            Object inv = readObjField(h.playerInventory, player);
            if (inv != null) {
                int s = readIntField(h.invCurrentItem, inv, 0);
                if (s >= 0 && s <= 8) {
                    slot = s;
                }
                if (stack == null && h.invGetCurrentItem != null) {
                    stack = invokeObj0(h.invGetCurrentItem, inv);
                }
            }
            if (stack == null && h.playerGetEquipped != null) {
                stack = invokeObj0(h.playerGetEquipped, player);
            }
            if (stack == null && h.livingGetHeldItem != null) {
                stack = invokeObj0(h.livingGetHeldItem, player);
            }
        }
        long hash = 0L;
        int count = 0;
        if (stack != null) {
            int rawCount = readIntField(h.stackSize, stack, 0);
            if (rawCount > 0) {
                Object item = invokeObj0(h.stackGetItem, stack);
                if (item == null) {
                    item = readObjField(h.stackItemField, stack);
                }
                String id = resolveItemId(item);
                if (id != null && !id.isEmpty()) {
                    hash = Xxh64.hash(id);
                    count = rawCount;
                }
            }
        }
        OffHeapRegion frame = rt.hostFrame();
        frame.putLong(HostAbi.HF_HELD_ITEM_HASH, hash);
        frame.putInt(HostAbi.HF_HELD_ITEM_COUNT, count);
        frame.putInt(HostAbi.HF_HELD_SLOT_FLAGS, slot);
    }

    // -----------------------------------------------------------------------
    // Content registration, WorldIdMap17 bindings, and defId -> defToBlockObj
    // -----------------------------------------------------------------------

    /**
     * Records a block binding in {@link WorldIdMap17} and reverse lookup tables so
     * {@code CMD_SET_BLOCK} resolves 0-based {@code defId} via {@code defToBlockObj} rather
     * than passing {@code defId} directly to {@code Block.blockRegistry.getObjectById}.
     */
    public void registerBlockBinding(int defId, String name, int numericId, Object blockObj) {
        Objects.requireNonNull(blockObj, "blockObj");
        String norm = normalizeResourceId(name);
        blockBindings.put(Integer.valueOf(defId), new RegisteredBinding(defId, norm, numericId, blockObj));
        if (norm != null) {
            List<String> all = new ArrayList<String>(blockBindings.size());
            for (RegisteredBinding b : blockBindings.values()) {
                if (b.name != null) {
                    all.add(b.name);
                }
            }
            rt.worldIdMap17().reconcileBlocks(all);
        }
        rt.worldIdMap17().bindBlock(defId, numericId, blockObj);
        blockObjToDefId.put(blockObj, Integer.valueOf(defId));
    }

    /** Records an item binding in {@link WorldIdMap17} and item-hash lookup tables. */
    public void registerItemBinding(int defId, String name, int numericId, Object itemObj) {
        Objects.requireNonNull(itemObj, "itemObj");
        String norm = normalizeResourceId(name);
        rt.worldIdMap17().bindItem(defId, numericId, itemObj);
        itemBindings.put(Integer.valueOf(defId), new RegisteredBinding(defId, norm, numericId, itemObj));
        if (norm != null) {
            itemHashToObj.put(Long.valueOf(Xxh64.hash(norm)), itemObj);
            itemObjToName.put(itemObj, norm);
            HostWorldActions.ReflectiveItemStackResolver resolver = this.worldActionsResolver;
            if (resolver != null) {
                resolver.registerItem(norm, itemObj);
            }
        }
    }

    /**
     * Resolves a {@code Block} object for placement from either an explicit {@code blockName}
     * or a 0-based Marrow {@code defId} via {@link WorldIdMap17#defToBlockObj()}.
     *
     * <p>Never passes a raw 0-based {@code defId} directly to {@code Block.blockRegistry.getObjectById}.
     * Returns {@code null} and records {@code MC17_UNBOUND_BLOCK_DEF} when unbound.
     */
    public Object resolveBlockForPlacement(int stateOrDefId, String blockName, ClassLoader cl) {
        if (cl != null) {
            ensureHandles(cl);
        }
        if (blockName != null && !blockName.isEmpty()) {
            Object reg = readStaticObj(h.blockRegistryGet);
            if (reg != null && h.regGetObject != null) {
                Object found = invokeObj1(h.regGetObject, reg, blockName);
                if (found != null) {
                    return found;
                }
            }
        }
        if (stateOrDefId > 0) {
            int rawDefId = stateOrDefId - 1;
            int maskedWire = stateOrDefId & 0xFFFFF;
            int maskedRaw = maskedWire > 0 ? (maskedWire - 1) : -1;
            WorldIdMap17 map = rt.worldIdMap17();
            Map<Integer, Object> byDef = map.defToBlockObj();
            Object bound = byDef.get(Integer.valueOf(rawDefId));
            if (bound != null) {
                return bound;
            }
            if (maskedRaw >= 0 && maskedRaw != rawDefId) {
                bound = byDef.get(Integer.valueOf(maskedRaw));
                if (bound != null) {
                    return bound;
                }
            }
            int numericId = map.getBlockNumericId(rawDefId);
            if (numericId < 0 && maskedRaw >= 0 && maskedRaw != rawDefId) {
                numericId = map.getBlockNumericId(maskedRaw);
            }
            if (numericId >= 0) {
                Object reg = readStaticObj(h.blockRegistryGet);
                if (reg != null && h.regGetObjectById != null) {
                    return invokeObjInt(h.regGetObjectById, reg, numericId);
                }
            }
        }
        blockedUnboundPlacements++;
        diag.warn(
            "MC17_UNBOUND_BLOCK_DEF",
            "Refusing raw Block.getObjectById lookup for unbound defId=" + stateOrDefId
                + (blockName != null ? " name=" + blockName : ""));
        return null;
    }

    /** Allocates the next free 1.7.10 block ID (skipping vanilla item IDs 256..422 and 2256..2267). */
    public static int allocateFreeBlockId(int preferred, Set<Integer> usedIds) {
        if (preferred >= WorldIdMap17.BLOCK_ID_MIN && preferred <= WorldIdMap17.BLOCK_ID_MAX
            && !isReservedVanillaItemId(preferred)
            && (usedIds == null || !usedIds.contains(Integer.valueOf(preferred)))) {
            return preferred;
        }
        int[][] ranges = { { 176, 255 }, { 423, 2255 }, { 2268, 4095 } };
        for (int r = 0; r < ranges.length; r++) {
            for (int id = ranges[r][0]; id <= ranges[r][1]; id++) {
                if (usedIds == null || !usedIds.contains(Integer.valueOf(id))) {
                    return id;
                }
            }
        }
        return -1;
    }

    /** Allocates the next free 1.7.10 standalone item ID ({@code 4096..31999}). */
    public static int allocateFreeItemId(int preferred, Set<Integer> usedIds) {
        if (preferred >= WorldIdMap17.ITEM_ID_MIN && preferred <= WorldIdMap17.ITEM_ID_MAX
            && (usedIds == null || !usedIds.contains(Integer.valueOf(preferred)))) {
            return preferred;
        }
        for (int id = WorldIdMap17.ITEM_ID_MIN; id <= WorldIdMap17.ITEM_ID_MAX; id++) {
            if (usedIds == null || !usedIds.contains(Integer.valueOf(id))) {
                return id;
            }
        }
        return -1;
    }

    private static boolean isReservedVanillaItemId(int id) {
        return (id >= 256 && id <= 422) || (id >= 2256 && id <= 2267);
    }

    /** Returns the generated 1.7.10 {@code ProxyTile_1_7_10} class if defined, or {@code null}. */
    public Class<?> proxyTileClass() {
        return proxyTileClass;
    }

    /** Returns {@code true} once {@code ProxyTile_1_7_10} has been registered via {@code TileEntity.addMapping}. */
    public boolean isTileEntityMapped() {
        return tileEntityMapped;
    }

    private void installProxyCallbacks17() {
        rt.syncProxyFactories();
        ProxyBlockFactory.setPosResolver(posResolver17);
        ProxyBlockFactory.setStackCodec(stackCodec17);
        ProxyItemFactory.setUseOnTargetListener(useOnTargetListener17);
        useOnTargetListenerInstalled = true;
        proxyCallbacksInstalled = true;
    }

    private void uninstallProxyCallbacks17() {
        clearUseOnTargetListener17();
        if (!proxyCallbacksInstalled) {
            return;
        }
        proxyCallbacksInstalled = false;
        ProxyBlockFactory.setPosResolver(null);
        ProxyBlockFactory.setStackCodec(null);
        ProxyBlockFactory.setTileEntityFactory17(null);
    }

    private void clearUseOnTargetListener17() {
        if (useOnTargetListenerInstalled) {
            useOnTargetListenerInstalled = false;
            ProxyItemFactory.setUseOnTargetListener(null);
        }
    }

    private List<byte[]> ensureAllContentDefsLoaded() {
        List<byte[]> sections = readAllClotSectionBytes(HostCoreRuntime.SECT_CONTENT_DEFS);
        List<byte[]> valid = new ArrayList<byte[]>(sections.size());
        long hash = 0x9E3779B97F4A7C15L;
        for (int i = 0; i < sections.size(); i++) {
            byte[] sec = sections.get(i);
            if (sec != null && sec.length >= ItemDef88.MCNT_HEADER_BYTES
                && Xxh64.le32(sec, 0) == ItemDef88.MCNT_MAGIC) {
                valid.add(sec);
                long sh = Xxh64.hash(sec, 0, sec.length, 0L);
                hash = Long.rotateLeft(hash ^ sh ^ (long) sec.length, 13) * 0xBF58476D1CE4E5B9L;
            }
        }
        if (!valid.isEmpty()) {
            if (hash == 0L) {
                hash = 1L;
            }
            if (hash != lastLoadedMcntHash) {
                Map<String, ItemDef88> mergedItems = new LinkedHashMap<String, ItemDef88>();
                int anonIdx = 0;
                int blockDefOffset = 0;
                int itemDefOffset = 0;
                for (int i = 0; i < valid.size(); i++) {
                    byte[] sec = valid.get(i);
                    if (i == 0) {
                        rt.loadContentDefs(sec);
                    }
                    int partBlockCount = parseMcntBlocks(sec).length;
                    int partItemCount = 0;
                    try {
                        ItemDef88[] decoded = ItemDef88.decodeTableFromMcnt(sec);
                        partItemCount = decoded.length;
                        for (int j = 0; j < decoded.length; j++) {
                            ItemDef88 it = decoded[j];
                            if (it == null) {
                                continue;
                            }
                            int baseDef = it.defId >= 0 ? it.defId : j;
                            int newDefId = itemDefOffset + baseDef;
                            int newBlockId = (it.category == ItemDef88.ITEM_BLOCK_ITEM
                                && partBlockCount > 0 && it.blockId >= 0 && it.blockId < partBlockCount)
                                ? (blockDefOffset + it.blockId)
                                : it.blockId;
                            ItemDef88 rebased = rebaseItemDef17(it, newDefId, newBlockId);
                            String norm = canonicalRegistryName17(rebased.id);
                            String key = norm != null
                                ? norm
                                : ((rebased.id != null && !rebased.id.isEmpty()) ? rebased.id : ("#" + (anonIdx++)));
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
                        diag.warn("MC17_MCNT_ITEM_ERR", "Invalid MCNT item table: " + e.getMessage());
                    }
                    blockDefOffset += partBlockCount;
                    itemDefOffset += partItemCount;
                }
                if (!mergedItems.isEmpty()) {
                    rt.loadItemDefs(mergedItems.values().toArray(new ItemDef88[mergedItems.size()]));
                }
                this.mcntKeybinds = HostCoreRuntime.mergeMcntKeybinds(valid, diag, "MC17_MCNT_KB_ERR");
                lastLoadedMcntHash = hash;
            }
        }
        installProxyCallbacks17();
        return valid;
    }

    private static String canonicalRegistryName17(String raw) {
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

    private static ItemDef88 rebaseItemDef17(ItemDef88 it, int defId, int blockId) {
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

    private static BlockDef17[] mergeMcntBlocks17(List<byte[]> sections) {
        return mergeMcntBlocks17(sections, null);
    }

    private static BlockDef17[] mergeMcntBlocks17(List<byte[]> sections, HostDiagRing diag) {
        if (sections == null || sections.isEmpty()) {
            return new BlockDef17[0];
        }
        Map<String, BlockDef17> merged = new LinkedHashMap<String, BlockDef17>();
        int blockDefOffset = 0;
        for (int i = 0; i < sections.size(); i++) {
            BlockDef17[] part = parseMcntBlocks(sections.get(i), blockDefOffset);
            for (int j = 0; j < part.length; j++) {
                BlockDef17 b = part[j];
                if (b == null || b.id == null || b.id.isEmpty()) {
                    continue;
                }
                String norm = canonicalRegistryName17(b.id);
                String key = norm != null ? norm : b.id;
                BlockDef17 existing = merged.get(key);
                if (existing != null) {
                    if (diag != null) {
                        diag.error("MCNT_DUP_NAME",
                            "Duplicate block registry name '" + key + "' in MCNT section " + i
                                + " (defId=" + b.defId + "); keeping defId=" + existing.defId);
                    }
                    continue;
                }
                merged.put(key, b);
            }
            blockDefOffset += part.length;
        }
        return merged.values().toArray(new BlockDef17[merged.size()]);
    }

    private ProxyBlockFactory.ProxyChildClassLoader ensureProxyClassLoader(ClassLoader parent) {
        if (proxyChildLoader == null || proxyChildLoaderParent != parent) {
            proxyChildLoader = new ProxyBlockFactory.ProxyChildClassLoader(
                parent, ProxyBlockFactory.class.getClassLoader());
            proxyChildLoaderParent = parent;
            proxyBlockClass = null;
            proxyTileClass = null;
            proxyItemClass = null;
            proxyBlockItemClass = null;
            proxyArmorItemClass = null;
            proxyBlockUsesFactory = false;
            proxyItemUsesFactory = false;
            tileEntityMapped = false;
        }
        return proxyChildLoader;
    }

    private static boolean canLoadInternal(ClassLoader cl, String internalName) {
        if (cl == null || internalName == null || internalName.isEmpty()) {
            return false;
        }
        try {
            Class.forName(internalName.replace('/', '.'), false, cl);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private void ensureProxyBlockAndTileClasses(ClassLoader use, SymHandles sh) throws IOException {
        ProxyBlockFactory.ProxyChildClassLoader pcl = ensureProxyClassLoader(use);
        if (proxyBlockClass != null) {
            return;
        }
        ProxyBlockFactory.BlockSymbols bsyms = ProxyBlockFactory.BlockSymbols.forVersion(HostAbi.MC_1_7_10, symbols);
        boolean fullFactoryReady = canLoadInternal(use, bsyms.block)
            && canLoadInternal(use, bsyms.material17)
            && canLoadInternal(use, bsyms.tileEntityProvider17)
            && canLoadInternal(use, bsyms.tileEntity17)
            && canLoadInternal(use, bsyms.sidedInventory17)
            && canLoadInternal(use, bsyms.world17)
            && canLoadInternal(use, bsyms.blockAccess17)
            && canLoadInternal(use, bsyms.aabb17)
            && canLoadInternal(use, bsyms.player)
            && canLoadInternal(use, bsyms.itemStack);
        if (fullFactoryReady) {
            try {
                if (proxyTileClass == null) {
                    String tileInternal = ProxyBlockFactory.defaultTileClassName17();
                    byte[] tileBytes = ProxyBlockFactory.generatePassiveTile17(tileInternal, bsyms);
                    proxyTileClass = pcl.define(tileInternal.replace('/', '.'), tileBytes);
                    registerTileEntityMapping(sh, proxyTileClass, PROXY_TILE_ENTITY_ID);
                    final Constructor<?> tileCtor = proxyTileClass.getConstructor(int.class);
                    ProxyBlockFactory.setTileEntityFactory17(new ProxyBlockFactory.TileEntityFactory17() {
                        @Override
                        public Object create(int defId, Object world, int meta, Class<?> tileBaseClass) {
                            try {
                                return tileCtor.newInstance(Integer.valueOf(defId));
                            } catch (ReflectiveOperationException e) {
                                diag.warn("MC17_TILE_NEW_FAIL", "Failed instantiating ProxyTile_1_7_10: " + e);
                                return null;
                            }
                        }
                    });
                }
                String blkInternal = ProxyBlockFactory.defaultClassName(HostAbi.MC_1_7_10);
                byte[] blkBytes = ProxyBlockFactory.generate(
                    ProxyBlockFactory.BlockSpec.builder(HostAbi.MC_1_7_10)
                        .className(blkInternal)
                        .symbols(bsyms)
                        .build());
                proxyBlockClass = pcl.define(blkInternal.replace('/', '.'), blkBytes);
                proxyBlockUsesFactory = true;
                return;
            } catch (Throwable t) {
                reportInvokeErrorOnce("proxyBlockFactory17", t);
                proxyBlockClass = null;
                proxyBlockUsesFactory = false;
            }
        }
        byte[] bytes = generateProxyBlock17(symbols);
        if (bytes != null) {
            logOnce("proxyBlockSimpleFallback", "Using MarrowProxyBlock17 fallback (tile/sided classes unavailable)");
            proxyBlockClass = pcl.define("com.marrow.hostcore.MarrowProxyBlock17", bytes);
            proxyBlockUsesFactory = false;
        }
    }

    private void registerTileEntityMapping(SymHandles sh, Class<?> tileCls, String mappingId) {
        if (tileEntityMapped || tileCls == null || mappingId == null || mappingId.isEmpty()) {
            return;
        }
        if (sh.teAddMapping == null) {
            logOnce("teAddMapping", "TileEntity.addMapping(Class, String) unavailable in SymbolTable");
            return;
        }
        try {
            sh.teAddMapping.invoke(tileCls, mappingId);
            tileEntityMapped = true;
            diag.info("MC17_TILE_MAPPED", "Registered TileEntity mapping " + mappingId + " -> " + tileCls.getName());
        } catch (IllegalArgumentException dup) {
            tileEntityMapped = true;
            diag.info("MC17_TILE_ALREADY_MAPPED", "TileEntity mapping already registered for " + mappingId);
        } catch (Throwable t) {
            reportInvokeErrorOnce("teAddMapping", t);
        }
    }

    private void ensureProxyItemClasses(ClassLoader use, boolean needBlockItem, boolean needItem, boolean needArmor)
        throws IOException {
        ProxyBlockFactory.ProxyChildClassLoader pcl = ensureProxyClassLoader(use);
        ProxyItemFactory.ItemSymbols isyms = ProxyItemFactory.ItemSymbols.forVersion(HostAbi.MC_1_7_10, symbols);
        boolean commonReady = canLoadInternal(use, isyms.item)
            && canLoadInternal(use, isyms.itemStack)
            && canLoadInternal(use, isyms.block)
            && canLoadInternal(use, isyms.world17)
            && canLoadInternal(use, isyms.player);
        if (needBlockItem && proxyBlockItemClass == null) {
            if (commonReady && canLoadInternal(use, isyms.blockItem)) {
                try {
                    String biInternal = ProxyItemFactory.defaultBlockItemClassName(HostAbi.MC_1_7_10);
                    byte[] bytes = ProxyItemFactory.generate(
                        ProxyItemFactory.ItemSpec.builder(HostAbi.MC_1_7_10)
                            .kind(ProxyItemFactory.ItemKind.BLOCK_ITEM)
                            .className(biInternal)
                            .symbols(isyms)
                            .build());
                    proxyBlockItemClass = pcl.define(biInternal.replace('/', '.'), bytes);
                } catch (Throwable t) {
                    reportInvokeErrorOnce("proxyBlockItemFactory17", t);
                    proxyBlockItemClass = null;
                }
            }
            if (proxyBlockItemClass == null) {
                byte[] bytes = generateProxyBlockItem17(symbols);
                if (bytes != null) {
                    proxyBlockItemClass = pcl.define("com.marrow.hostcore.MarrowProxyBlockItem17", bytes);
                }
            }
        }
        if (needItem && proxyItemClass == null) {
            if (commonReady) {
                try {
                    String itInternal = ProxyItemFactory.defaultClassName(HostAbi.MC_1_7_10);
                    byte[] bytes = ProxyItemFactory.generate(
                        ProxyItemFactory.ItemSpec.builder(HostAbi.MC_1_7_10)
                            .kind(ProxyItemFactory.ItemKind.ITEM)
                            .className(itInternal)
                            .symbols(isyms)
                            .build());
                    proxyItemClass = pcl.define(itInternal.replace('/', '.'), bytes);
                    proxyItemUsesFactory = true;
                } catch (Throwable t) {
                    reportInvokeErrorOnce("proxyItemFactory17", t);
                    proxyItemClass = null;
                    proxyItemUsesFactory = false;
                }
            }
            if (proxyItemClass == null) {
                byte[] bytes = generateProxyItem17(symbols);
                if (bytes != null) {
                    proxyItemClass = pcl.define("com.marrow.hostcore.MarrowProxyItem17", bytes);
                    proxyItemUsesFactory = false;
                }
            }
        }
        if (needArmor && proxyArmorItemClass == null
            && commonReady && canLoadInternal(use, isyms.armorItem17) && canLoadInternal(use, isyms.armorMaterial17)) {
            try {
                String arInternal = ProxyItemFactory.defaultArmorClassName(HostAbi.MC_1_7_10);
                byte[] bytes = ProxyItemFactory.generate(
                    ProxyItemFactory.ItemSpec.builder(HostAbi.MC_1_7_10)
                        .kind(ProxyItemFactory.ItemKind.ARMOR)
                        .className(arInternal)
                        .symbols(isyms)
                        .build());
                proxyArmorItemClass = pcl.define(arInternal.replace('/', '.'), bytes);
            } catch (Throwable t) {
                reportInvokeErrorOnce("proxyArmorItemFactory17", t);
                proxyArmorItemClass = null;
            }
        }
    }

    private void probeBlockBoolFieldsOnce(SymHandles sh, Object blkReg) {
        if (blockBoolFieldsProbed || sh.clsBlock == null || blkReg == null || sh.regGetObject == null) {
            return;
        }
        blockBoolFieldsProbed = true;
        Object stone = invokeObj1(sh.regGetObject, blkReg, "minecraft:stone");
        Object glass = invokeObj1(sh.regGetObject, blkReg, "minecraft:glass");
        Object furnace = invokeObj1(sh.regGetObject, blkReg, "minecraft:furnace");
        Object chest = invokeObj1(sh.regGetObject, blkReg, "minecraft:chest");
        if (stone == null || glass == null || furnace == null || chest == null) {
            return;
        }
        Field opaqueCandidate = null;
        int opaqueCount = 0;
        Field containerCandidate = null;
        int containerCount = 0;
        Field[] declared = sh.clsBlock.getDeclaredFields();
        for (int i = 0; i < declared.length; i++) {
            Field f = declared[i];
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != boolean.class) {
                continue;
            }
            try {
                f.setAccessible(true);
                boolean vs = f.getBoolean(stone);
                boolean vg = f.getBoolean(glass);
                boolean vf = f.getBoolean(furnace);
                boolean vc = f.getBoolean(chest);
                if (vs && vf && !vg && !vc) {
                    opaqueCandidate = f;
                    opaqueCount++;
                }
                if (vf && vc && !vs && !vg) {
                    containerCandidate = f;
                    containerCount++;
                }
            } catch (IllegalAccessException | SecurityException e) {
                diag.info("MC17_BLOCK_FIELD_PROBE", "Skipped probing " + f.getName() + ": " + e);
            }
        }
        try {
            if (sh.blkOpaqueSet == null && opaqueCount == 1 && opaqueCandidate != null) {
                resolvedBlkOpaqueSet = sh.lookup.unreflectSetter(opaqueCandidate);
            }
            if (sh.blkIsBlockContainerSet == null && containerCount == 1 && containerCandidate != null) {
                resolvedBlkIsContainerSet = sh.lookup.unreflectSetter(containerCandidate);
            }
        } catch (IllegalAccessException e) {
            diag.warn("MC17_BLOCK_FIELD_UNREFLECT", "Failed unreflecting Block boolean setter: " + e);
        }
    }

    private Object selectArmorMaterial17(SymHandles sh, ItemDef88 it, int[] outRenderIndex) {
        Class<?> matCls = sh.clsArmorMaterial;
        if (matCls == null) {
            return null;
        }
        Object[] constants = matCls.getEnumConstants();
        if (constants == null || constants.length == 0) {
            return null;
        }
        float def = Float.isFinite(it.armorDefense) ? it.armorDefense : 0.0f;
        int tier = it.harvestTier;
        String want;
        int renderIdx;
        if (tier >= 3 || def >= 7.0f) {
            want = "DIAMOND";
            renderIdx = 3;
        } else if (tier == 2 || def >= 5.0f) {
            want = "IRON";
            renderIdx = 2;
        } else if (tier == 1 || def >= 4.0f) {
            want = "CHAIN";
            renderIdx = 1;
        } else if (def >= 3.0f) {
            want = "GOLD";
            renderIdx = 4;
        } else {
            want = "CLOTH";
            renderIdx = 0;
        }
        for (int i = 0; i < constants.length; i++) {
            Object c = constants[i];
            if (c instanceof Enum<?> && want.equalsIgnoreCase(((Enum<?>) c).name())) {
                outRenderIndex[0] = renderIdx;
                return c;
            }
        }
        outRenderIndex[0] = 0;
        return constants[0];
    }

    @Override
    public synchronized void onRegisterContent(int tag) {
        ClassLoader cl = this.loader != null ? this.loader : Thread.currentThread().getContextClassLoader();
        boolean prevBatch = inRegisterContentBatch;
        inRegisterContentBatch = true;
        try {
            onRegisterBlocks(cl);
            onRegisterItems(cl);
            registerLegacyEntitiesAndEffectsIfNeeded(cl);
        } finally {
            inRegisterContentBatch = prevBatch;
        }
        if (!inRegisterContentBatch && creativeTabsDirty) {
            populateCreativeTabs(this.loader != null ? this.loader : cl);
        }
        if (this.mc != null && !rt.isDedicatedServer()) {
            maybeRegisterKeybindsForMinecraft(this.mc);
        }
    }

    @Override
    public synchronized void onRegisterBlocks(ClassLoader cl) {
        if (blocksRegistered) {
            return;
        }
        ClassLoader use = loader != null ? loader : cl;
        if (use == null) {
            use = MinecraftAdapter17.class.getClassLoader();
        }
        this.loader = use;
        SymHandles sh = ensureHandles(use);
        List<byte[]> mcnts = ensureAllContentDefsLoaded();
        BlockDef17[] blocks = mergeMcntBlocks17(mcnts, diag);
        if (blocks.length == 0) {
            blocksRegistered = true;
            return;
        }
        Object blkReg = readStaticObj(sh.blockRegistryGet);
        Object itemReg = readStaticObj(sh.itemRegistryGet);
        if (blkReg == null || itemReg == null || sh.regAddObject == null || sh.regContainsId == null) {
            diag.warn("MC17_REG_BLOCKS_SKIP", "Block/Item registry handles unavailable in SymbolTable");
            return;
        }
        try {
            ensureProxyBlockAndTileClasses(use, sh);
            if (proxyBlockClass == null) {
                diag.warn("MC17_PROXY_BLOCK_GEN_FAIL", "Could not generate 1.7.10 proxy block class");
                return;
            }
            Class<?> matCls = sh.clsMaterial;
            if (matCls == null) {
                return;
            }
            if (sh.blkOpaqueSet == null || sh.blkIsBlockContainerSet == null) {
                probeBlockBoolFieldsOnce(sh, blkReg);
            }
            Constructor<?> ctor = proxyBlockClass.getConstructor(matCls, int.class, boolean.class, int.class);
            Set<Integer> used = collectOccupiedIds(blkReg, itemReg, 176, 4095);
            WorldIdMap17 map = rt.worldIdMap17();
            List<String> names = new ArrayList<String>(blocks.length);
            for (int i = 0; i < blocks.length; i++) {
                String norm = normalizeResourceId(blocks[i].id);
                if (norm != null) {
                    names.add(norm);
                }
            }
            map.reconcileBlocks(names);

            for (int i = 0; i < blocks.length; i++) {
                BlockDef17 e = blocks[i];
                String norm = normalizeResourceId(e.id);
                if (norm == null || invokeBool1(sh.regContainsKey, blkReg, norm)) {
                    continue;
                }
                int numId = allocateFreeBlockId(map.blockId(norm), used);
                if (numId < 0) {
                    diag.error("MC17_BLOCK_ID_EXHAUSTED", "Exhausted 1.7.10 block IDs at " + norm);
                    break;
                }
                boolean opaque = (e.flags & BLK_FLAG_OPAQUE) != 0 && e.renderLayer == 0;
                int pass = e.renderLayer == RENDER_LAYER_TRANSLUCENT ? 1 : 0;
                Object mat = (e.renderLayer == RENDER_LAYER_TRANSLUCENT && sh.matGlass != null) ? sh.matGlass : sh.matRock;
                if (mat == null) {
                    diag.warn("MC17_MAT_MISSING", "Material.rock unavailable; skipping " + norm);
                    continue;
                }
                Object blk;
                ProxyBlockFactory.beginBlockInit(e.defId);
                try {
                    blk = ctor.newInstance(mat, Integer.valueOf(e.defId), Boolean.valueOf(opaque), Integer.valueOf(pass));
                } finally {
                    ProxyBlockFactory.endBlockInit();
                }
                configureProxyBlock(sh, blk, e, norm, opaque);
                sh.regAddObject.invoke(blkReg, numId, norm, blk);
                used.add(Integer.valueOf(numId));
                map.bindBlock(e.defId, numId, blk);
                blockBindings.put(Integer.valueOf(e.defId), new RegisteredBinding(e.defId, norm, numId, blk));
                blockObjToDefId.put(blk, Integer.valueOf(e.defId));
                recordCreativeItem(blk);
                registeredBlockCount++;
            }
            blocksRegistered = true;
            syncVirtualPackNamespaces();
            if (registeredBlockCount > 0) {
                diag.info(
                    "MC17_BLOCKS_REGISTERED",
                    "Registered " + registeredBlockCount + " proxy blocks (factory=" + proxyBlockUsesFactory
                        + " tileMapped=" + tileEntityMapped + ")");
            }
            if (!inRegisterContentBatch && creativeTabsDirty) {
                populateCreativeTabs(use);
            }
        } catch (Throwable t) {
            reportInvokeError("onRegisterBlocks", t);
        }
    }

    private void configureProxyBlock(SymHandles sh, Object blk, BlockDef17 e, String normId, boolean opaque)
        throws Throwable {
        if (Float.isFinite(e.hardness) && sh.blkSetHardness != null) {
            sh.blkSetHardness.invoke(blk, e.hardness);
        }
        if (Float.isFinite(e.blastRes) && sh.blkSetResistance != null) {
            sh.blkSetResistance.invoke(blk, e.blastRes);
        }
        if (sh.blkSetLightOpacity != null) {
            sh.blkSetLightOpacity.invoke(blk, opaque ? 255 : 0);
        }
        MethodHandle opaqueSet = sh.blkOpaqueSet != null ? sh.blkOpaqueSet : resolvedBlkOpaqueSet;
        if (opaqueSet != null) {
            writeBoolField(opaqueSet, blk, opaque);
        }
        if (proxyBlockUsesFactory) {
            MethodHandle containerSet = sh.blkIsBlockContainerSet != null
                ? sh.blkIsBlockContainerSet
                : resolvedBlkIsContainerSet;
            if (containerSet != null) {
                writeBoolField(containerSet, blk, true);
            }
        }
        if (e.lightLevel > 0 && sh.blkSetLightLevel != null) {
            sh.blkSetLightLevel.invoke(blk, Math.min(15, e.lightLevel) / 15.0f);
        }
        if (sh.blkSetBlockName != null) {
            sh.blkSetBlockName.invoke(blk, normId.replace(':', '.'));
        }
        if (sh.blkSetTexName != null) {
            VirtualPackV2 vp = rt.getVirtualPack();
            String vanillaTex = vp != null ? vp.resolveLegacy17VanillaTextureName(normId) : null;
            sh.blkSetTexName.invoke(blk, vanillaTex != null ? vanillaTex : normId);
        }
        double[] shape = getBlockShapeBox(e.defId);
        if (shape == null) {
            shape = e.shapeBox;
        }
        if (shape != null && shape.length == 6 && sh.blkSetBounds != null) {
            sh.blkSetBounds.invoke(
                blk,
                (float) (shape[0] / 16.0d), (float) (shape[1] / 16.0d), (float) (shape[2] / 16.0d),
                (float) (shape[3] / 16.0d), (float) (shape[4] / 16.0d), (float) (shape[5] / 16.0d));
            MarrowBridge.registerBlockShape(e.defId, shape[0], shape[1], shape[2], shape[3], shape[4], shape[5]);
        }
        ProxyBlockFactory.registerAnalogSignal(e.defId, (e.flags & ProxyBlockFactory.BLK_EMITS_REDSTONE) != 0);
        if (sh.tabBlock != null && sh.blkSetCreativeTab != null) {
            sh.blkSetCreativeTab.invoke(blk, sh.tabBlock);
        }
    }

    @Override
    public synchronized void onRegisterItems(ClassLoader cl) {
        if (itemsRegistered) {
            return;
        }
        ClassLoader use = loader != null ? loader : cl;
        if (use == null) {
            use = MinecraftAdapter17.class.getClassLoader();
        }
        this.loader = use;
        SymHandles sh = ensureHandles(use);
        ensureAllContentDefsLoaded();
        Object itemReg = readStaticObj(sh.itemRegistryGet);
        ItemDef88[] items = rt.itemDefs();
        if (itemReg != null && sh.regAddObject != null && sh.regContainsId != null
            && (!blockBindings.isEmpty() || items.length > 0)) {
            try {
                boolean hasArmor = false;
                boolean hasStandalone = false;
                Map<String, RegisteredBinding> blockBindingsByName = new LinkedHashMap<String, RegisteredBinding>();
                for (RegisteredBinding b : blockBindings.values()) {
                    if (b != null && b.name != null && !b.name.isEmpty()) {
                        blockBindingsByName.put(b.name, b);
                    }
                }
                Map<Integer, ItemDef88> blockItemDefByBlockId = new LinkedHashMap<Integer, ItemDef88>();
                Map<String, ItemDef88> blockItemDefByName = new LinkedHashMap<String, ItemDef88>();
                List<String> standaloneNames = new ArrayList<String>(items.length);
                for (int i = 0; i < items.length; i++) {
                    ItemDef88 it = items[i];
                    if (it == null) {
                        continue;
                    }
                    ProxyItemFactory.registerItemDef(it);
                    String norm = normalizeResourceId(it.id);
                    if (it.category == ItemDef88.ITEM_BLOCK_ITEM
                        && (blockBindings.containsKey(Integer.valueOf(it.blockId))
                            || (norm != null && blockBindingsByName.containsKey(norm)))) {
                        blockItemDefByBlockId.putIfAbsent(Integer.valueOf(it.blockId), it);
                        if (norm != null) {
                            blockItemDefByName.putIfAbsent(norm, it);
                        }
                        continue;
                    }
                    if (norm != null) {
                        standaloneNames.add(norm);
                    }
                    ProxyItemFactory.BoundItemSpec spec = ProxyItemFactory.bindSpec(it, HostAbi.MC_1_7_10);
                    if (spec.usesArmorSubclass && spec.equippable != null) {
                        hasArmor = true;
                    } else {
                        hasStandalone = true;
                    }
                }
                ensureProxyItemClasses(use, !blockBindings.isEmpty(), hasStandalone || hasArmor, hasArmor);

                WorldIdMap17 map = rt.worldIdMap17();
                int reusedBlockItems = 0;
                int replacedBlockItems = 0;
                if (!blockBindings.isEmpty()) {
                    Constructor<?> biCtor = (sh.clsBlock != null && proxyBlockItemClass != null)
                        ? proxyBlockItemClass.getConstructor(sh.clsBlock, int.class)
                        : null;
                    for (RegisteredBinding b : blockBindings.values()) {
                        if (b.name == null) {
                            continue;
                        }
                        try {
                            ItemDef88 blkItemDef = b.name != null ? blockItemDefByName.get(b.name) : null;
                            if (blkItemDef == null) {
                                blkItemDef = blockItemDefByBlockId.get(Integer.valueOf(b.defId));
                            }
                            int proxyDefId = blkItemDef != null ? blkItemDef.defId : b.defId;
                            boolean hasId = invokeBoolInt(sh.regContainsId, itemReg, b.numericId);
                            boolean hasKey = !hasId && invokeBool1(sh.regContainsKey, itemReg, b.name);
                            boolean replacingPlain = false;
                            Object existing = null;
                            if (hasId || hasKey) {
                                existing = hasId
                                    ? (sh.regGetObjectById != null ? invokeObjInt(sh.regGetObjectById, itemReg, b.numericId) : null)
                                    : (sh.regGetObject != null ? invokeObj1(sh.regGetObject, itemReg, b.name) : null);
                                boolean isPlainItemBlock = existing != null
                                    && sh.clsItemBlock != null
                                    && existing.getClass() == sh.clsItemBlock
                                    && (sh.itemBlockBlockField == null
                                        || readObjField(sh.itemBlockBlockField, existing) == b.obj);
                                if (isPlainItemBlock && biCtor != null) {
                                    replacingPlain = true;
                                } else {
                                    if (isPlainItemBlock && biCtor == null) {
                                        diag.warn("MC17_BLOCKITEM_REUSE_PLAIN",
                                            "ProxyBlockItem unavailable; keeping plain ItemBlock for " + b.name);
                                    }
                                    if (existing != null && !blockItemBindings.containsKey(Integer.valueOf(b.defId))) {
                                        if (!itemBindings.containsKey(Integer.valueOf(b.defId))) {
                                            map.bindItem(b.defId, b.numericId, existing);
                                        }
                                        blockItemBindings.put(
                                            Integer.valueOf(b.defId), new RegisteredBinding(b.defId, b.name, b.numericId, existing));
                                        itemHashToObj.put(Long.valueOf(Xxh64.hash(b.name)), existing);
                                        itemObjToName.put(existing, b.name);
                                        registeredItemCount++;
                                        reusedBlockItems++;
                                    }
                                    continue;
                                }
                            }
                            if (biCtor == null) {
                                continue;
                            }
                            Object bi = biCtor.newInstance(b.obj, Integer.valueOf(proxyDefId));
                            if (blkItemDef != null) {
                                configureProxyItem17(sh, bi, blkItemDef, b.name);
                            }
                            sh.regAddObject.invoke(itemReg, b.numericId, b.name, bi);
                            if (replacingPlain && existing != null) {
                                itemObjToName.remove(existing);
                                replacedBlockItems++;
                            }
                            if (!itemBindings.containsKey(Integer.valueOf(b.defId))) {
                                map.bindItem(b.defId, b.numericId, bi);
                            }
                            blockItemBindings.put(
                                Integer.valueOf(b.defId), new RegisteredBinding(b.defId, b.name, b.numericId, bi));
                            itemHashToObj.put(Long.valueOf(Xxh64.hash(b.name)), bi);
                            itemObjToName.put(bi, b.name);
                            recordCreativeItem(bi);
                            registeredItemCount++;
                        } catch (Throwable t) {
                            if (t instanceof VirtualMachineError) {
                                throw (VirtualMachineError) t;
                            }
                            diag.warn("MC17_REG_BLOCKITEM_FAIL",
                                "Failed binding block item " + b.name + " (defId=" + b.defId + "): " + t);
                        }
                    }
                }
                if (replacedBlockItems > 0) {
                    diag.info("MC17_BLOCKITEMS_REPLACED_PROXY",
                        "Replaced " + replacedBlockItems + " vanilla ItemBlock entries with ProxyBlockItem");
                }
                if (reusedBlockItems > 0) {
                    diag.info("MC17_BLOCKITEMS_BOUND_EXISTING",
                        "Bound " + reusedBlockItems + " existing ItemBlock registry entries");
                }
                if (items.length > 0 && (proxyItemClass != null || proxyArmorItemClass != null)) {
                    if (!standaloneNames.isEmpty()) {
                        map.reconcileItems(standaloneNames);
                    }
                    Constructor<?> itCtor = null;
                    if (proxyItemClass != null) {
                        itCtor = proxyItemUsesFactory
                            ? proxyItemClass.getConstructor(int.class)
                            : proxyItemClass.getConstructor(int.class, boolean.class);
                    }
                    Constructor<?> arCtor = (proxyArmorItemClass != null && sh.clsArmorMaterial != null)
                        ? proxyArmorItemClass.getConstructor(sh.clsArmorMaterial, int.class, int.class, int.class)
                        : null;
                    int[] renderIdxScratch = new int[1];
                    Set<Integer> used = collectOccupiedIds(null, itemReg, WorldIdMap17.ITEM_ID_MIN, WorldIdMap17.ITEM_ID_MAX);
                    for (int i = 0; i < items.length; i++) {
                        ItemDef88 it = items[i];
                        if (it == null) {
                            continue;
                        }
                        String norm = normalizeResourceId(it.id);
                        if (norm == null) {
                            continue;
                        }
                        if (it.category == ItemDef88.ITEM_BLOCK_ITEM
                            && (blockBindings.containsKey(Integer.valueOf(it.blockId))
                                || blockBindingsByName.containsKey(norm))) {
                            RegisteredBinding bb = null;
                            RegisteredBinding bMatch = blockBindingsByName.get(norm);
                            if (bMatch != null) {
                                bb = blockItemBindings.get(Integer.valueOf(bMatch.defId));
                            }
                            if (bb == null) {
                                bb = blockItemBindings.get(Integer.valueOf(it.blockId));
                            }
                            if (bb != null && bb.obj != null && !itemBindings.containsKey(Integer.valueOf(it.defId))) {
                                registerItemBinding(it.defId, norm, bb.numericId, bb.obj);
                            }
                            continue;
                        }
                        if (invokeBool1(sh.regContainsKey, itemReg, norm)) {
                            if (sh.regGetObject != null) {
                                Object existing = invokeObj1(sh.regGetObject, itemReg, norm);
                                if (existing != null) {
                                    boolean newlyTracked = !itemObjToName.containsKey(existing);
                                    if (!itemBindings.containsKey(Integer.valueOf(it.defId))) {
                                        int existingId = map.itemId(norm);
                                        if (existingId < 0) {
                                            existingId = map.blockId(norm);
                                        }
                                        if (existingId >= 0) {
                                            registerItemBinding(it.defId, norm, existingId, existing);
                                        }
                                    }
                                    itemHashToObj.put(Long.valueOf(Xxh64.hash(norm)), existing);
                                    itemObjToName.put(existing, norm);
                                    if (newlyTracked) {
                                        registeredItemCount++;
                                    }
                                }
                            }
                            continue;
                        }
                        int numId = allocateFreeItemId(map.itemId(norm), used);
                        if (numId < 0) {
                            diag.error("MC17_ITEM_ID_EXHAUSTED", "Exhausted 1.7.10 item IDs at " + norm);
                            break;
                        }
                        ProxyItemFactory.BoundItemSpec spec = ProxyItemFactory.bindSpec(it, HostAbi.MC_1_7_10);
                        Object obj = null;
                        if (spec.usesArmorSubclass && spec.equippable != null && arCtor != null) {
                            Object armorMat = selectArmorMaterial17(sh, it, renderIdxScratch);
                            if (armorMat != null) {
                                obj = arCtor.newInstance(
                                    armorMat,
                                    Integer.valueOf(renderIdxScratch[0]),
                                    Integer.valueOf(spec.equippable.armorType17),
                                    Integer.valueOf(it.defId));
                            }
                        }
                        if (obj == null && itCtor != null) {
                            obj = proxyItemUsesFactory
                                ? itCtor.newInstance(Integer.valueOf(it.defId))
                                : itCtor.newInstance(Integer.valueOf(it.defId), Boolean.valueOf(it.hasGlint()));
                        }
                        if (obj == null) {
                            continue;
                        }
                        configureProxyItem17(sh, obj, it, norm);
                        sh.regAddObject.invoke(itemReg, numId, norm, obj);
                        used.add(Integer.valueOf(numId));
                        registerItemBinding(it.defId, norm, numId, obj);
                        recordCreativeItem(obj);
                        registeredItemCount++;
                    }
                }
            } catch (Throwable t) {
                reportInvokeError("onRegisterItems", t);
            }
        }
        itemsRegistered = true;
        syncVirtualPackNamespaces();
        indexVanillaItemRegistry();
        registerMrcpRecipesFromClot();
        registerLegacyEntitiesAndEffectsIfNeeded(use);
        if (rt.isDedicatedServer() && !rt.isInitialized() && rt.backend().isBound()) {
            ensureDedicatedServerInitialized(serverRef);
        }
        applyServerOut(rt.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT));
        if (!inRegisterContentBatch && creativeTabsDirty) {
            populateCreativeTabs(use);
        }
    }

    private synchronized void registerLegacyEntitiesAndEffectsIfNeeded(ClassLoader cl) {
        List<byte[]> mcnts = ensureAllContentDefsLoaded();
        long curHash = lastLoadedMcntHash;
        if (legacyEntitiesRegistered && curHash == lastLegacyMcntHash) {
            return;
        }
        List<ProxyEntityFactory.EntityDef> entities =
            HostCoreRuntime.mergeMcntEntities(mcnts, diag, "MC17_MCNT_ENT_ERR");
        List<ProxyEntityFactory.EffectDef> effects =
            HostCoreRuntime.mergeMcntEffectsInRuntimeOrder(mcnts, diag, "MC17_MCNT_EFF_ERR");
        List<ProxyEntityFactory.EnchantmentDef> enchants =
            HostCoreRuntime.mergeMcntEnchantments(mcnts, diag, "MC17_MCNT_ENCH_ERR");
        if (entities.isEmpty() && effects.isEmpty() && enchants.isEmpty()) {
            if (customEffectsFromMcnt) {
                registeredEffectsByWireId.clear();
                customEffectsFromMcnt = false;
            }
            legacyEntitiesRegistered = true;
            lastLegacyMcntHash = curHash;
            return;
        }
        SymbolTable sym = rt.symbolTable();
        if (sym == null) {
            return;
        }
        ClassLoader use = loader != null ? loader : (cl != null ? cl : MinecraftAdapter17.class.getClassLoader());
        ProxyEntityFactory.Legacy17Registration reg =
            ProxyEntityFactory.registerLegacy17(sym, use, entities, effects, enchants);
        if (!effects.isEmpty()) {
            Map<String, Object> byId = HostCoreRuntime.indexRegisteredEffectsById();
            registeredEffectsByWireId.clear();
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
                if (eff != null) {
                    registeredEffectsByWireId.put(Integer.valueOf(wireId), eff);
                }
            }
            customEffectsFromMcnt = true;
        } else if (customEffectsFromMcnt) {
            registeredEffectsByWireId.clear();
            customEffectsFromMcnt = false;
        }
        legacyEntitiesRegistered = true;
        lastLegacyMcntHash = curHash;
        if (reg.entityCount > 0 || reg.effectCount > 0 || reg.enchantmentCount > 0) {
            diag.info("MC17_LEGACY_CONTENT_REGISTERED",
                "Registered legacy content: entities=" + reg.entityCount
                    + " effects=" + reg.effectCount + " enchantments=" + reg.enchantmentCount);
        }
    }

    private synchronized void registerLegacyEntityRenderersIfNeeded(ClassLoader cl) {
        if (legacyEntityRenderersRegistered || rt.isDedicatedServer()) {
            return;
        }
        ProxyEntityFactory.RegisteredEntity[] ents = ProxyEntityFactory.registeredEntities();
        if (ents.length == 0) {
            return;
        }
        SymbolTable sym = rt.symbolTable();
        if (sym == null) {
            return;
        }
        ClassLoader use = loader != null ? loader : (cl != null ? cl : MinecraftAdapter17.class.getClassLoader());
        int added = ProxyEntityFactory.registerNoopClientRenderers17(sym, use, Arrays.asList(ents));
        legacyEntityRenderersRegistered = true;
        if (added > 0) {
            diag.info("MC17_ENTITY_RENDERERS_REGISTERED", "Registered legacy noop entity renderers: count=" + added);
        }
    }

    private void recordCreativeItem(Object itemOrBlock) {
        if (itemOrBlock == null) {
            return;
        }
        synchronized (registeredCreativeItems) {
            registeredCreativeItems.add(itemOrBlock);
            creativeTabsDirty = true;
            creativeTabsSyncedWorld = null;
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
        SymbolTable syms = rt.symbolTable();
        if (syms == null) {
            return;
        }
        try {
            if (cl != null) {
                CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_7_10, syms, snapshot, rt.diagnostics(), cl);
            } else {
                CreativeTabBridge.populateCreativeTabs(HostAbi.MC_1_7_10, syms, snapshot, rt.diagnostics());
            }
        } catch (Throwable t) {
            reportInvokeErrorOnce("CreativeTabBridge.populateCreativeTabs", t);
        }
    }

    private void maybeRegisterKeybindsForMinecraft(Object mcInst) {
        if (mcInst == null || rt.isDedicatedServer()) {
            return;
        }
        List<HostKeybindBridge.KeybindSpec> specs = this.mcntKeybinds;
        if (specs.isEmpty()) {
            specs = rt.keybindDefs();
            if (specs.isEmpty()) {
                return;
            }
        }
        SymHandles sh = this.h;
        if (sh == null || sh.mcGameSettings == null) {
            return;
        }
        Object opts = readObjField(sh.mcGameSettings, mcInst);
        if (opts == null) {
            return;
        }
        SymbolTable syms = rt.symbolTable();
        if (syms == null) {
            syms = this.symbols;
        }
        if (syms == null) {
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
            ClassLoader cl = this.loader != null ? this.loader : mcInst.getClass().getClassLoader();
            int added = HostKeybindBridge.registerKeybinds(HostAbi.MC_1_7_10, opts, specs, syms, cl, diag);
            if (added > 0) {
                diag.info("MC17_KEYBINDS_REGISTERED", "Registered keybinds into GameSettings: count=" + added);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportInvokeErrorOnce("HostKeybindBridge.registerKeybinds", t);
        }
    }

    private void resetKeybindRegistrationState() {
        synchronized (keybindsLock) {
            keybindsRegisteredOptions = null;
            keybindsRegisteredSymbols = null;
            keybindsRegisteredSpecs = null;
        }
    }

    private void maybePopulateCreativeTabsOnTick(Object mcInst) {
        if (mcInst == null || rt.isDedicatedServer()) {
            return;
        }
        SymHandles sh = this.h;
        if (sh == null || sh.mcTheWorld == null || sh.mcThePlayer == null) {
            return;
        }
        Object world = readObjField(sh.mcTheWorld, mcInst);
        if (world == null) {
            creativeTabsSyncedWorld = null;
            requestDestroyShadowResources(false);
            return;
        }
        if (creativeTabsSyncedWorld == world) {
            return;
        }
        if (readObjField(sh.mcThePlayer, mcInst) == null) {
            return;
        }
        creativeTabsSyncedWorld = world;
        populateCreativeTabs(mcInst.getClass().getClassLoader());
    }

    private static void configureProxyItem17(SymHandles sh, Object itemObj, ItemDef88 it, String norm)
        throws Throwable {
        ProxyItemFactory.BoundItemSpec spec = ProxyItemFactory.bindSpec(it, HostAbi.MC_1_7_10);
        int maxStack = spec.effectiveMaxStack > 0 ? Math.min(64, spec.effectiveMaxStack) : 64;
        if (sh.itemSetMaxStack != null) {
            sh.itemSetMaxStack.invoke(itemObj, maxStack);
        }
        if (spec.effectiveMaxDamage > 0 && sh.itemSetMaxDamage != null) {
            sh.itemSetMaxDamage.invoke(itemObj, spec.effectiveMaxDamage);
        }
        if (sh.itemSetUnlocName != null) {
            sh.itemSetUnlocName.invoke(itemObj, norm.replace(':', '.'));
        }
        if (sh.itemSetTexName != null) {
            sh.itemSetTexName.invoke(itemObj, norm);
        }
        Object tab = chooseCreativeTab17(sh, it);
        if (tab != null && sh.itemSetCreativeTab != null) {
            sh.itemSetCreativeTab.invoke(itemObj, tab);
        }
    }

    private static Object chooseCreativeTab17(SymHandles sh, ItemDef88 it) {
        if ((it.category == ItemDef88.ITEM_ARMOR || it.category == ItemDef88.ITEM_WEAPON
            || it.category == ItemDef88.ITEM_BOW) && sh.tabCombat != null) {
            return sh.tabCombat;
        }
        if (it.category == ItemDef88.ITEM_TOOL && sh.tabTools != null) {
            return sh.tabTools;
        }
        return sh.tabMisc;
    }

    private Set<Integer> collectOccupiedIds(Object blkReg, Object itemReg, int min, int max) {
        Set<Integer> used = new HashSet<Integer>();
        for (int id = min; id <= max; id++) {
            if ((blkReg != null && invokeBoolInt(h.regContainsId, blkReg, id))
                || (itemReg != null && invokeBoolInt(h.regContainsId, itemReg, id))) {
                used.add(Integer.valueOf(id));
            }
        }
        return used;
    }

    /** Decodes block definitions from an {@code MCNT} v1 section buffer (stride 48). */
    public static BlockDef17[] parseMcntBlocks(byte[] raw) {
        return parseMcntBlocks(raw, 0);
    }

    /** Decodes block definitions from an {@code MCNT} v1 section buffer starting at {@code defOffset}. */
    public static BlockDef17[] parseMcntBlocks(byte[] raw, int defOffset) {
        if (raw == null || raw.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            return new BlockDef17[0];
        }
        if (Xxh64.le32(raw, 0) != ItemDef88.MCNT_MAGIC
            || Xxh64.le32(raw, 4) != ItemDef88.MCNT_VERSION
            || Xxh64.le32(raw, 12) != ItemDef88.MCNT_TABLE_COUNT) {
            return new BlockDef17[0];
        }
        int hdrFlags = Xxh64.le32(raw, 8);
        long total = Xxh64.le64(raw, 16);
        long poolOff = Integer.toUnsignedLong(Xxh64.le32(raw, 24));
        long poolLen = Integer.toUnsignedLong(Xxh64.le32(raw, 28));
        if (total < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || total > raw.length) {
            return new BlockDef17[0];
        }
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + MCNT_TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        long blkOff = Integer.toUnsignedLong(Xxh64.le32(raw, dirBase));
        long blkCnt = Integer.toUnsignedLong(Xxh64.le32(raw, dirBase + 4));
        int stride = Xxh64.le32(raw, dirBase + 8);
        if (stride != MCNT_BLOCK_STRIDE || blkCnt == 0L || blkCnt > 1_000_000L) {
            return new BlockDef17[0];
        }
        long byteLen = blkCnt * (long) stride;
        if (blkOff < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || blkOff > total || byteLen > total - blkOff) {
            return new BlockDef17[0];
        }
        if (poolLen > 0L && (poolOff < ItemDef88.MCNT_HEADER_AND_DIR_BYTES || poolOff > total || poolLen > total - poolOff)) {
            return new BlockDef17[0];
        }
        int count = (int) blkCnt;
        double[][] shapes = new double[count][];
        if ((hdrFlags & MCNT_CONTENT_FLAG_SHAPES_V1) != 0) {
            long extOff = Integer.toUnsignedLong(Xxh64.le32(raw, ItemDef88.MCNT_HEADER_BYTES + 12));
            if (extOff >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES && extOff + 16L <= total
                && Xxh64.le32(raw, (int) extOff) == MSHP_MAGIC) {
                long sCnt = Integer.toUnsignedLong(Xxh64.le32(raw, (int) extOff + 4));
                int sStride = Xxh64.le32(raw, (int) extOff + 8);
                if (sStride == 16 && sCnt <= count && extOff + 16L + sCnt * 16L <= total) {
                    for (int i = 0; i < (int) sCnt; i++) {
                        int o = (int) extOff + 16 + i * 16;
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
        BlockDef17[] out = new BlockDef17[count];
        for (int i = 0; i < count; i++) {
            int a = (int) blkOff + i * MCNT_BLOCK_STRIDE;
            int nameOff = Xxh64.le32(raw, a + 8);
            int nameLen = Xxh64.le32(raw, a + 12);
            String id = (nameLen > 0 && nameOff >= 0 && nameOff <= pl && nameLen <= pl - nameOff)
                ? new String(raw, po + nameOff, nameLen, StandardCharsets.UTF_8)
                : "";
            out[i] = new BlockDef17(
                defOffset + i,
                Xxh64.le64(raw, a),
                id,
                Float.intBitsToFloat(Xxh64.le32(raw, a + 16)),
                Float.intBitsToFloat(Xxh64.le32(raw, a + 20)),
                raw[a + 24] & 0xFF,
                raw[a + 26] & 0xFF,
                Xxh64.le32(raw, a + 32),
                shapes[i]);
        }
        return out;
    }

    // -----------------------------------------------------------------------
    // MRCP v2 recipe registration (CraftingManager / FurnaceRecipes)
    // -----------------------------------------------------------------------

    /**
     * Reads {@code SECT_RECIPE_GRAPH} ({@code 11}, {@code MRCP} v2) from the runtime or mounted
     * {@code .clot} files and registers shaped, shapeless, and smelting recipes.
     */
    public synchronized RecipeLoadResult registerMrcpRecipesFromClot() {
        byte[] raw = readClotSectionBytes(SECT_RECIPE_GRAPH);
        if (raw == null || raw.length == 0) {
            return new RecipeLoadResult(0, 0, 0, 0, 0);
        }
        byte[] digest = computeMrcpDedupDigest(raw);
        if (digest != null && lastMrcpDigest != null
            && Blake3.constantTimeEquals(lastMrcpDigest, 0, digest, 0, Blake3.DIGEST_LEN)) {
            return new RecipeLoadResult(0, 0, 0, 0, 0);
        }
        try {
            RecipeRegistrar17 registrar = recipeRegistrarOverride != null
                ? recipeRegistrarOverride
                : new VanillaRecipeRegistrar17();
            RecipeLoadResult res = registerMrcpRecipes(raw, registrar);
            lastMrcpDigest = digest;
            if (res.totalRecipes == 0) {
                diag.info("MC17_MRCP_EMPTY", "MRCP v2 section contains 0 recipes; skipping registration");
            } else {
                diag.info(
                    "MC17_MRCP_LOADED",
                    "MRCP v2 recipes=" + res.totalRecipes + " shaped=" + res.shapedRegistered
                        + " shapeless=" + res.shapelessRegistered + " smelting=" + res.smeltingRegistered
                        + " skipped=" + res.skipped);
            }
            return res;
        } catch (IllegalArgumentException e) {
            diag.error("MC17_MRCP_INVALID", "Rejected MRCP v2 section: " + e.getMessage());
            return new RecipeLoadResult(0, 0, 0, 0, 0);
        }
    }

    private static boolean isCompactMrcp2(byte[] raw) {
        return raw != null && raw.length >= MRCP_COMPACT_HEADER_BYTES
            && Xxh64.le32(raw, 0) == MRCP_MAGIC
            && Xxh64.le32(raw, 4) == MRCP_VERSION
            && Xxh64.le32(raw, 56) == MRCP_COMPACT_HEADER_BYTES;
    }

    private static byte[] computeMrcpDedupDigest(byte[] raw) {
        if (raw == null || raw.length < MRCP_COMPACT_HEADER_BYTES) {
            return null;
        }
        if (isCompactMrcp2(raw)) {
            Blake3.Hasher hasher = new Blake3.Hasher();
            hasher.update(raw, 0, raw.length);
            return hasher.digest();
        }
        if (raw.length >= MRCP_HEADER_BYTES) {
            return Arrays.copyOfRange(raw, MRCP_DIGEST_OFF, MRCP_DIGEST_OFF + Blake3.DIGEST_LEN);
        }
        return null;
    }

    /**
     * Validates an {@code MRCP} v2 ({@code "MRC2"}) blob in either the 128-byte signed format
     * ({@code packages/game/craft/mrcp_loader.blood}, verified via BLAKE3-256) or the 64-byte
     * compact {@code datapack} format ({@code packages/game/datapack/recipes.blood}) and registers
     * all 1.7.10-compatible shaped, shapeless, and smelting recipes through {@code registrar}.
     */
    public static RecipeLoadResult registerMrcpRecipes(byte[] raw, RecipeRegistrar17 registrar) {
        Objects.requireNonNull(registrar, "registrar");
        if (raw == null || raw.length < 8) {
            throw new IllegalArgumentException("MRCP v2 blob truncated (< 64 bytes)");
        }
        if (Xxh64.le32(raw, 0) != MRCP_MAGIC) {
            throw new IllegalArgumentException("MRCP v2 bad magic");
        }
        if (Xxh64.le32(raw, 4) != MRCP_VERSION) {
            throw new IllegalArgumentException("MRCP v2 bad version: " + Xxh64.le32(raw, 4));
        }
        if (raw.length < MRCP_COMPACT_HEADER_BYTES) {
            throw new IllegalArgumentException("MRCP v2 blob truncated (< 64 bytes)");
        }
        if (Xxh64.le32(raw, 56) == MRCP_COMPACT_HEADER_BYTES) {
            return registerCompactMrcpRecipes(raw, registrar);
        }
        if (raw.length < MRCP_HEADER_BYTES) {
            throw new IllegalArgumentException("MRCP v2 signed blob truncated (< 128 bytes)");
        }
        int recipesCnt = Xxh64.le32(raw, 8);
        int flags = Xxh64.le32(raw, 12);
        long total = Xxh64.le64(raw, 16);
        if (total < MRCP_HEADER_BYTES || (total & (MRCP_ALIGN_BYTES - 1L)) != 0L) {
            throw new IllegalArgumentException("MRCP v2 malformed total length: " + total);
        }
        if (raw.length < total) {
            throw new IllegalArgumentException("MRCP v2 truncated: have " + raw.length + ", need " + total);
        }
        if (raw.length > total) {
            throw new IllegalArgumentException("MRCP v2 trailing bytes: have " + raw.length + ", need " + total);
        }
        if (flags != MRCP_FLAG_BLAKE3 || Xxh64.le32(raw, 84) != 0 || Xxh64.le64(raw, 88) != 0L) {
            throw new IllegalArgumentException("MRCP v2 malformed flags or reserved header bytes");
        }
        Blake3.Hasher hasher = new Blake3.Hasher();
        hasher.update(raw, 0, MRCP_DIGEST_OFF);
        if (raw.length > MRCP_HEADER_BYTES) {
            hasher.update(raw, MRCP_HEADER_BYTES, raw.length - MRCP_HEADER_BYTES);
        }
        byte[] digest = hasher.digest();
        if (!Blake3.constantTimeEquals(digest, 0, raw, MRCP_DIGEST_OFF, Blake3.DIGEST_LEN)) {
            throw new IllegalArgumentException("MRCP v2 BLAKE3-256 digest mismatch");
        }

        long ingsCnt = Integer.toUnsignedLong(Xxh64.le32(raw, 24));
        long outsCnt = Integer.toUnsignedLong(Xxh64.le32(raw, 28));
        long recipesOff = Integer.toUnsignedLong(Xxh64.le32(raw, 32));
        long ingsOff = Integer.toUnsignedLong(Xxh64.le32(raw, 36));
        long outsOff = Integer.toUnsignedLong(Xxh64.le32(raw, 40));
        long patternsOff = Integer.toUnsignedLong(Xxh64.le32(raw, 44));
        long patternsCnt = Integer.toUnsignedLong(Xxh64.le32(raw, 48));
        long recCntU = Integer.toUnsignedLong(recipesCnt);

        checkMrcpSpan(recipesOff, recCntU, MRCP_RECIPE_STRIDE, total, "recipes");
        checkMrcpSpan(ingsOff, ingsCnt, MRCP_INGREDIENT_STRIDE, total, "ingredients");
        checkMrcpSpan(outsOff, outsCnt, MRCP_OUTPUT_STRIDE, total, "outputs");
        checkMrcpSpan(patternsOff, patternsCnt, MRCP_PATTERN_STRIDE, total, "patterns");

        int shaped = 0;
        int shapeless = 0;
        int smelting = 0;
        int skipped = 0;

        for (int i = 0; i < (int) recCntU; i++) {
            int ro = (int) recipesOff + i * MRCP_RECIPE_STRIDE;
            int recipeId = Xxh64.le32(raw, ro);
            int rtype = raw[ro + 14] & 0xFF;
            long inOff = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 32));
            int inLen = (raw[ro + 36] & 0xFF) | ((raw[ro + 37] & 0xFF) << 8);
            int outLen = (raw[ro + 38] & 0xFF) | ((raw[ro + 39] & 0xFF) << 8);
            long outOff = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 40));
            int patternIdx = Xxh64.le32(raw, ro + 44);
            long xpX1000 = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 56));

            if (outLen <= 0 || outOff + outLen > outsCnt || inOff + inLen > ingsCnt) {
                throw new IllegalArgumentException("MRCP v2 recipe " + i + " span out of bounds");
            }
            int oo = (int) outsOff + (int) outOff * MRCP_OUTPUT_STRIDE;
            long outKey = Xxh64.le64(raw, oo);
            long outCountL = Xxh64.le64(raw, oo + 8);
            if (outKey == 0L || outCountL <= 0L) {
                skipped++;
                continue;
            }
            int outCount = (int) Math.min((long) MAX_RECIPE_STACK_COUNT, outCountL);

            if (rtype == MRCP_TYPE_SHAPED) {
                long patIdxU = Integer.toUnsignedLong(patternIdx);
                if (patternIdx == MRCP_NO_PATTERN || patIdxU >= patternsCnt) {
                    skipped++;
                    continue;
                }
                int po = (int) patternsOff + patternIdx * MRCP_PATTERN_STRIDE;
                int gw = raw[po] & 0xFF;
                int gh = raw[po + 1] & 0xFF;
                int tagMask = (raw[po + 4] & 0xFF) | ((raw[po + 5] & 0xFF) << 8);
                if (gw < 1 || gw > 3 || gh < 1 || gh > 3) {
                    throw new IllegalArgumentException("MRCP v2 invalid shaped grid " + gw + "x" + gh);
                }
                int cellsN = gw * gh;
                boolean hasTag = false;
                long[] cells = new long[cellsN];
                for (int c = 0; c < cellsN; c++) {
                    if ((tagMask & (1 << c)) != 0) {
                        hasTag = true;
                        break;
                    }
                    cells[c] = Xxh64.le64(raw, po + 8 + c * 8);
                }
                if (!hasTag && registrar.addShaped(recipeId, gw, gh, cells, outKey, outCount)) {
                    shaped++;
                } else {
                    skipped++;
                }
            } else if (rtype == MRCP_TYPE_SHAPELESS) {
                if (inLen == 0) {
                    skipped++;
                    continue;
                }
                long[] inputs = new long[inLen];
                boolean ok = true;
                for (int k = 0; k < inLen; k++) {
                    int io = (int) ingsOff + ((int) inOff + k) * MRCP_INGREDIENT_STRIDE;
                    int iflags = raw[io + 16] & 0xFF;
                    if ((iflags & MRCP_ING_FLAG_IS_TAG) != 0) {
                        ok = false;
                        break;
                    }
                    long key = Xxh64.le64(raw, io);
                    if (key == 0L) {
                        ok = false;
                        break;
                    }
                    inputs[k] = key;
                }
                if (ok && registrar.addShapeless(recipeId, inputs, outKey, outCount)) {
                    shapeless++;
                } else {
                    skipped++;
                }
            } else if (rtype == MRCP_TYPE_SMELTING) {
                if (inLen <= 0) {
                    skipped++;
                    continue;
                }
                int io = (int) ingsOff + (int) inOff * MRCP_INGREDIENT_STRIDE;
                int iflags = raw[io + 16] & 0xFF;
                long inKey = Xxh64.le64(raw, io);
                if ((iflags & MRCP_ING_FLAG_IS_TAG) != 0 || inKey == 0L) {
                    skipped++;
                    continue;
                }
                float xp = (float) xpX1000 / 1000.0f;
                if (registrar.addSmelting(recipeId, inKey, outKey, outCount, xp)) {
                    smelting++;
                } else {
                    skipped++;
                }
            } else {
                skipped++;
            }
        }

        return new RecipeLoadResult((int) recCntU, shaped, shapeless, smelting, skipped);
    }

    private static RecipeLoadResult registerCompactMrcpRecipes(byte[] raw, RecipeRegistrar17 registrar) {
        long n = raw.length;
        if (n < MRCP_COMPACT_MIN_BYTES) {
            throw new IllegalArgumentException("MRCP v2 compact blob truncated (< 72 bytes)");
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

        long cur = MRCP_COMPACT_HEADER_BYTES;
        if (rn > 1_000_000L || rn > (n - cur) / MRCP_COMPACT_RECIPE_STRIDE) {
            throw new IllegalArgumentException("MRCP v2 compact recipes span out of bounds");
        }
        long slotsOff = cur + rn * MRCP_COMPACT_RECIPE_STRIDE;
        if (sln > (n - slotsOff) / MRCP_COMPACT_SLOT_STRIDE) {
            throw new IllegalArgumentException("MRCP v2 compact slots span out of bounds");
        }
        long atomsOff = slotsOff + sln * MRCP_COMPACT_SLOT_STRIDE;
        if (an > (n - atomsOff) / MRCP_COMPACT_ATOM_STRIDE) {
            throw new IllegalArgumentException("MRCP v2 compact atoms span out of bounds");
        }
        long outputsOff = atomsOff + an * MRCP_COMPACT_ATOM_STRIDE;
        if (on > (n - outputsOff) / MRCP_COMPACT_OUTPUT_STRIDE) {
            throw new IllegalArgumentException("MRCP v2 compact outputs span out of bounds");
        }
        long shapedOff = outputsOff + on * MRCP_COMPACT_OUTPUT_STRIDE;
        if (shn > (n - shapedOff) / MRCP_COMPACT_SHAPED_STRIDE) {
            throw new IllegalArgumentException("MRCP v2 compact shaped span out of bounds");
        }
        long okKeysOff = shapedOff + shn * MRCP_COMPACT_SHAPED_STRIDE;
        if (okn > (n - okKeysOff) / 8L) {
            throw new IllegalArgumentException("MRCP v2 compact output CSR keys out of bounds");
        }
        long okOffsOff = okKeysOff + okn * 8L;
        if (okn + 1L > (n - okOffsOff) / 4L) {
            throw new IllegalArgumentException("MRCP v2 compact output CSR offsets out of bounds");
        }
        long okEdgesOff = okOffsOff + (okn + 1L) * 4L;
        if (oen > (n - okEdgesOff) / 4L) {
            throw new IllegalArgumentException("MRCP v2 compact output CSR edges out of bounds");
        }
        long ikKeysOff = okEdgesOff + oen * 4L;
        if (ikn > (n - ikKeysOff) / 8L) {
            throw new IllegalArgumentException("MRCP v2 compact input CSR keys out of bounds");
        }
        long ikOffsOff = ikKeysOff + ikn * 8L;
        if (ikn + 1L > (n - ikOffsOff) / 4L) {
            throw new IllegalArgumentException("MRCP v2 compact input CSR offsets out of bounds");
        }
        long ikEdgesOff = ikOffsOff + (ikn + 1L) * 4L;
        if (ien > (n - ikEdgesOff) / 4L) {
            throw new IllegalArgumentException("MRCP v2 compact input CSR edges out of bounds");
        }
        long payloadOff = ikEdgesOff + ien * 4L;
        long declaredPayloadOff = Integer.toUnsignedLong(Xxh64.le32(raw, 60));
        if (declaredPayloadOff != payloadOff || pln != n - payloadOff) {
            throw new IllegalArgumentException(
                "MRCP v2 compact payload mismatch: declared=" + declaredPayloadOff
                    + " computed=" + payloadOff + " pln=" + pln + " len=" + n);
        }
        verifyCompactMrcpCsr(raw, okn, oen, rn, okKeysOff, okOffsOff, okEdgesOff, "output");
        verifyCompactMrcpCsr(raw, ikn, ien, rn, ikKeysOff, ikOffsOff, ikEdgesOff, "input");

        if (rn == 0L) {
            return new RecipeLoadResult(0, 0, 0, 0, 0);
        }

        for (long i = 0L; i < sln; i++) {
            int so = (int) (slotsOff + i * MRCP_COMPACT_SLOT_STRIDE);
            long ao = Integer.toUnsignedLong(Xxh64.le32(raw, so));
            long al = (raw[so + 4] & 0xFF) | ((raw[so + 5] & 0xFF) << 8);
            if (ao > an || al > an - ao) {
                throw new IllegalArgumentException("MRCP v2 compact slot " + i + " atom span out of bounds");
            }
        }
        for (long i = 0L; i < shn; i++) {
            int po = (int) (shapedOff + i * MRCP_COMPACT_SHAPED_STRIDE);
            int gw = raw[po] & 0xFF;
            int gh = raw[po + 1] & 0xFF;
            if (gw < 1 || gw > 3 || gh < 1 || gh > 3) {
                throw new IllegalArgumentException("MRCP v2 compact invalid shaped grid " + gw + "x" + gh);
            }
        }

        CharsetDecoder utf8 = null;
        long prevId = 0L;
        int shaped = 0;
        int shapeless = 0;
        int smelting = 0;
        int skipped = 0;

        for (int i = 0; i < (int) rn; i++) {
            int ro = (int) (MRCP_COMPACT_HEADER_BYTES + (long) i * MRCP_COMPACT_RECIPE_STRIDE);
            long recipeIdHash = Xxh64.le64(raw, ro);
            if (i > 0 && Long.compareUnsigned(recipeIdHash, prevId) <= 0) {
                throw new IllegalArgumentException("MRCP v2 compact recipe IDs not strictly sorted");
            }
            prevId = recipeIdHash;
            long inOff = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 16));
            long outOff = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 20));
            int shapedIdx = Xxh64.le32(raw, ro + 24);
            int expBits = Xxh64.le32(raw, ro + 36);
            long pOff = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 40));
            long pLen = Integer.toUnsignedLong(Xxh64.le32(raw, ro + 44));
            int kind = raw[ro + 48] & 0xFF;
            int inLen = raw[ro + 49] & 0xFF;
            int outLen = raw[ro + 50] & 0xFF;

            if (kind > 9 || inOff > sln || inLen > sln - inOff || outOff > on || outLen > on - outOff) {
                throw new IllegalArgumentException("MRCP v2 compact recipe " + i + " span out of bounds");
            }
            if (shapedIdx != MRCP_NO_PATTERN && Integer.toUnsignedLong(shapedIdx) >= shn) {
                throw new IllegalArgumentException("MRCP v2 compact recipe " + i + " shaped_idx out of bounds");
            }
            if (pOff > pln || pLen > pln - pOff) {
                throw new IllegalArgumentException("MRCP v2 compact recipe " + i + " payload out of bounds");
            }
            if (pLen > 0L) {
                if (utf8 == null) {
                    utf8 = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT);
                }
                try {
                    utf8.reset().decode(ByteBuffer.wrap(raw, (int) (payloadOff + pOff), (int) pLen));
                } catch (CharacterCodingException e) {
                    throw new IllegalArgumentException("MRCP v2 compact recipe " + i + " invalid UTF-8 payload");
                }
            }

            if (outLen <= 0) {
                skipped++;
                continue;
            }
            int oo = (int) (outputsOff + outOff * MRCP_COMPACT_OUTPUT_STRIDE);
            long outKey = Xxh64.le64(raw, oo);
            long outCountL = Integer.toUnsignedLong(Xxh64.le32(raw, oo + 8));
            int outKind = raw[oo + 14] & 0xFF;
            if (outKind != MRCP_COMPACT_ATOM_ITEM || outKey == 0L || outCountL <= 0L) {
                skipped++;
                continue;
            }
            int outCount = (int) Math.min((long) MAX_RECIPE_STACK_COUNT, outCountL);
            int recipeId = (int) recipeIdHash;

            if (kind == MRCP_TYPE_SHAPED) {
                if (shapedIdx == MRCP_NO_PATTERN) {
                    skipped++;
                    continue;
                }
                int po = (int) (shapedOff + Integer.toUnsignedLong(shapedIdx) * MRCP_COMPACT_SHAPED_STRIDE);
                int gw = raw[po] & 0xFF;
                int gh = raw[po + 1] & 0xFF;
                int cellsN = gw * gh;
                long[] cells = new long[cellsN];
                boolean ok = true;
                for (int c = 0; c < cellsN; c++) {
                    int localSlot = Xxh64.le32(raw, po + 4 + c * 4);
                    if (localSlot == MRCP_COMPACT_EMPTY_SLOT) {
                        cells[c] = 0L;
                    } else if (localSlot < 0 || localSlot >= inLen) {
                        ok = false;
                        break;
                    } else {
                        long itemHash = resolveCompactSingleItemSlot(raw, slotsOff, atomsOff, inOff + localSlot);
                        if (itemHash == 0L) {
                            ok = false;
                            break;
                        }
                        cells[c] = itemHash;
                    }
                }
                if (ok && registrar.addShaped(recipeId, gw, gh, cells, outKey, outCount)) {
                    shaped++;
                } else {
                    skipped++;
                }
            } else if (kind == MRCP_TYPE_SHAPELESS) {
                if (inLen == 0) {
                    skipped++;
                    continue;
                }
                long[] inputs = new long[inLen];
                boolean ok = true;
                for (int k = 0; k < inLen; k++) {
                    long itemHash = resolveCompactSingleItemSlot(raw, slotsOff, atomsOff, inOff + k);
                    if (itemHash == 0L) {
                        ok = false;
                        break;
                    }
                    inputs[k] = itemHash;
                }
                if (ok && registrar.addShapeless(recipeId, inputs, outKey, outCount)) {
                    shapeless++;
                } else {
                    skipped++;
                }
            } else if (kind == MRCP_TYPE_SMELTING) {
                if (inLen <= 0) {
                    skipped++;
                    continue;
                }
                long inKey = resolveCompactSingleItemSlot(raw, slotsOff, atomsOff, inOff);
                if (inKey == 0L) {
                    skipped++;
                    continue;
                }
                float xp = Float.intBitsToFloat(expBits);
                if (!Float.isFinite(xp) || xp < 0.0f) {
                    xp = 0.0f;
                }
                if (registrar.addSmelting(recipeId, inKey, outKey, outCount, xp)) {
                    smelting++;
                } else {
                    skipped++;
                }
            } else {
                skipped++;
            }
        }
        return new RecipeLoadResult((int) rn, shaped, shapeless, smelting, skipped);
    }

    private static long resolveCompactSingleItemSlot(byte[] raw, long slotsOff, long atomsOff, long globalSlotIdx) {
        int so = (int) (slotsOff + globalSlotIdx * MRCP_COMPACT_SLOT_STRIDE);
        long atomOff = Integer.toUnsignedLong(Xxh64.le32(raw, so));
        int atomLen = (raw[so + 4] & 0xFF) | ((raw[so + 5] & 0xFF) << 8);
        if (atomLen != 1) {
            return 0L;
        }
        int ao = (int) (atomsOff + atomOff * MRCP_COMPACT_ATOM_STRIDE);
        int atomKind = raw[ao + 8] & 0xFF;
        if (atomKind != MRCP_COMPACT_ATOM_ITEM) {
            return 0L;
        }
        return Xxh64.le64(raw, ao);
    }

    private static void verifyCompactMrcpCsr(
        byte[] raw, long kn, long en, long rn, long keysOff, long offsOff, long edgesOff, String label
    ) {
        if (Integer.toUnsignedLong(Xxh64.le32(raw, (int) offsOff)) != 0L) {
            throw new IllegalArgumentException("MRCP v2 compact " + label + " CSR offs[0] != 0");
        }
        long prevKey = 0L;
        long prevOff = 0L;
        for (long i = 0L; i < kn; i++) {
            long k = Xxh64.le64(raw, (int) (keysOff + i * 8L));
            if (i > 0L && Long.compareUnsigned(k, prevKey) <= 0) {
                throw new IllegalArgumentException("MRCP v2 compact " + label + " CSR keys unsorted");
            }
            prevKey = k;
            long nextOff = Integer.toUnsignedLong(Xxh64.le32(raw, (int) (offsOff + (i + 1L) * 4L)));
            if (nextOff < prevOff || nextOff > en) {
                throw new IllegalArgumentException("MRCP v2 compact " + label + " CSR offset out of range");
            }
            long prevEdge = 0L;
            for (long j = prevOff; j < nextOff; j++) {
                long e = Integer.toUnsignedLong(Xxh64.le32(raw, (int) (edgesOff + j * 4L)));
                if (e >= rn || (j > prevOff && e <= prevEdge)) {
                    throw new IllegalArgumentException("MRCP v2 compact " + label + " CSR edge invalid");
                }
                prevEdge = e;
            }
            prevOff = nextOff;
        }
        if (prevOff != en) {
            throw new IllegalArgumentException("MRCP v2 compact " + label + " CSR trailing edge count mismatch");
        }
    }

    private static void checkMrcpSpan(long off, long count, int stride, long total, String label) {
        if (count == 0L) {
            if (off != 0L && (off < MRCP_HEADER_BYTES || (off & (MRCP_ALIGN_BYTES - 1L)) != 0L || off > total)) {
                throw new IllegalArgumentException("MRCP v2 empty " + label + " offset invalid: " + off);
            }
            return;
        }
        if (count > 1_000_000L || off < MRCP_HEADER_BYTES || (off & (MRCP_ALIGN_BYTES - 1L)) != 0L) {
            throw new IllegalArgumentException("MRCP v2 " + label + " span misaligned or too large");
        }
        long bytes = count * (long) stride;
        if (off > total || bytes > total - off) {
            throw new IllegalArgumentException("MRCP v2 " + label + " span out of bounds");
        }
    }

    private final class VanillaRecipeRegistrar17 implements RecipeRegistrar17 {
        @Override
        @SuppressWarnings("unchecked")
        public boolean addShaped(int recipeId, int width, int height, long[] cellItemHashes, long outItemHash, int outCount) {
            if (h.craftGetInstance == null || h.craftGetRecipeList == null
                || h.shapedRecipeCtor == null || h.clsItemStack == null) {
                logOnce("craftShaped", "CraftingManager/ShapedRecipes handles not mapped in SymbolTable");
                return false;
            }
            Object outItem = resolveItemByHash(outItemHash);
            if (outItem == null) {
                return false;
            }
            Object outStack = constructItemStack(outItem, outCount, 0);
            if (outStack == null) {
                return false;
            }
            Object gridArr = Array.newInstance(h.clsItemStack, cellItemHashes.length);
            for (int i = 0; i < cellItemHashes.length; i++) {
                long ih = cellItemHashes[i];
                if (ih == 0L) {
                    continue;
                }
                Object inItem = resolveItemByHash(ih);
                if (inItem == null) {
                    return false;
                }
                Object inStack = constructItemStack(inItem, 1, 0);
                if (inStack == null) {
                    return false;
                }
                Array.set(gridArr, i, inStack);
            }
            try {
                Object mgr = h.craftGetInstance.invoke();
                Object listObj = mgr != null ? h.craftGetRecipeList.invoke(mgr) : null;
                if (!(listObj instanceof List)) {
                    return false;
                }
                Object recipe = h.shapedRecipeCtor.invoke(width, height, gridArr, outStack);
                ((List<Object>) listObj).add(recipe);
                return true;
            } catch (Throwable t) {
                reportInvokeErrorOnce("addShaped", t);
                return false;
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean addShapeless(int recipeId, long[] inputItemHashes, long outItemHash, int outCount) {
            if (h.craftGetInstance == null || h.craftGetRecipeList == null || h.shapelessRecipeCtor == null) {
                logOnce("craftShapeless", "CraftingManager/ShapelessRecipes handles not mapped in SymbolTable");
                return false;
            }
            Object outItem = resolveItemByHash(outItemHash);
            if (outItem == null) {
                return false;
            }
            Object outStack = constructItemStack(outItem, outCount, 0);
            if (outStack == null) {
                return false;
            }
            List<Object> inputs = new ArrayList<Object>(inputItemHashes.length);
            for (int i = 0; i < inputItemHashes.length; i++) {
                Object inItem = resolveItemByHash(inputItemHashes[i]);
                if (inItem == null) {
                    return false;
                }
                Object inStack = constructItemStack(inItem, 1, 0);
                if (inStack == null) {
                    return false;
                }
                inputs.add(inStack);
            }
            try {
                Object mgr = h.craftGetInstance.invoke();
                Object listObj = mgr != null ? h.craftGetRecipeList.invoke(mgr) : null;
                if (!(listObj instanceof List)) {
                    return false;
                }
                Object recipe = h.shapelessRecipeCtor.invoke(outStack, inputs);
                ((List<Object>) listObj).add(recipe);
                return true;
            } catch (Throwable t) {
                reportInvokeErrorOnce("addShapeless", t);
                return false;
            }
        }

        @Override
        public boolean addSmelting(int recipeId, long inputItemHash, long outItemHash, int outCount, float experience) {
            if (h.furnaceSmelting == null || h.furnaceAddSmelting == null) {
                logOnce("furnaceSmelt", "FurnaceRecipes handles not mapped in SymbolTable");
                return false;
            }
            Object inItem = resolveItemByHash(inputItemHash);
            Object outItem = resolveItemByHash(outItemHash);
            if (inItem == null || outItem == null) {
                return false;
            }
            Object inStack = constructItemStack(inItem, 1, 0);
            Object outStack = constructItemStack(outItem, outCount, 0);
            if (inStack == null || outStack == null) {
                return false;
            }
            try {
                Object mgr = h.furnaceSmelting.invoke();
                if (mgr == null) {
                    return false;
                }
                h.furnaceAddSmelting.invoke(mgr, inStack, outStack, experience);
                return true;
            } catch (Throwable t) {
                reportInvokeErrorOnce("addSmelting", t);
                return false;
            }
        }
    }

    // -----------------------------------------------------------------------
    // HostCoreRuntime ServerCommandListener & ClientCommandListener
    // -----------------------------------------------------------------------

    @Override
    public void onValidatedInventoryCommand(ValidatedCommand cmd) {
        onApplyInventoryCommand(cmd);
    }

    @Override
    public boolean onApplyInventoryCommand(ValidatedCommand cmd) {
        if (cmd == null || !cmd.isAccepted()) {
            return false;
        }
        long targetPid = cmd.playerEntityId();
        Object player = trackedPlayers.get(Long.valueOf(targetPid));
        if (player == null) {
            player = findOnlinePlayerById(activeServer(), targetPid);
            if (player != null) {
                trackedPlayers.put(Long.valueOf(targetPid), player);
            }
        }
        if (player == null) {
            diag.warn("MC17_INV_PLAYER_MISS", "No tracked EntityPlayerMP for entityId=" + targetPid);
            return false;
        }
        SymHandles sh = ensureHandles(player.getClass().getClassLoader());
        Object stack = null;
        if (!cmd.isEmptyStack()) {
            stack = rt.componentBridge().decodeStack(cmd.itemHash(), cmd.count(), cmd.metaId(), stackSerializer);
            if (stack == null) {
                diag.warn(
                    "MC17_INV_DECODE_FAIL",
                    "Refusing inventory mutation opcode=" + cmd.opcode()
                        + " player=" + targetPid + " metaId=" + cmd.metaId());
                return false;
            }
        }
        Object inv = readObjField(sh.playerInventory, player);
        int op = cmd.opcode();
        boolean mutated = false;
        if (op == HostAbi.CMD_SET_PLAYER_SLOT) {
            int slot = cmd.slot();
            if (inv == null) {
                return false;
            }
            if (slot >= 0 && slot < 36) {
                Object[] main = asObjectArray(readObjField(sh.invMain, inv));
                if (main != null && slot < main.length) {
                    main[slot] = stack;
                    mutated = true;
                }
            } else if (slot >= 36 && slot < 40) {
                Object[] armor = asObjectArray(readObjField(sh.invArmor, inv));
                int idx = slot - 36;
                if (armor != null && idx < armor.length) {
                    armor[idx] = stack;
                    mutated = true;
                }
            } else {
                diag.warn("MC17_INV_OFFHAND_UNSUPPORTED", "1.7.10 has no offhand slot (slot=" + slot + ")");
            }
            if (mutated) {
                markPlayerInventoryChanged(sh, player, inv, false);
                if (targetPid == localPlayerEntityId) {
                    rt.playerInvSync().applyCommandToMirror(cmd);
                    mirrorLocalPlayerInventory(rt.playerInvSync(), targetPid);
                }
            }
        } else if (op == HostAbi.CMD_SET_CARRIED) {
            if (inv != null && sh.invCarriedSet != null) {
                try {
                    sh.invCarriedSet.invoke(inv, stack);
                    mutated = true;
                } catch (Throwable t) {
                    reportInvokeErrorOnce("invCarriedSet", t);
                }
            }
            if (mutated) {
                markPlayerInventoryChanged(sh, player, inv, true);
                if (targetPid == localPlayerEntityId) {
                    rt.playerInvSync().applyCommandToMirror(cmd);
                    mirrorLocalPlayerInventory(rt.playerInvSync(), targetPid);
                }
            }
        } else if (op == HostAbi.CMD_DROP_ITEM) {
            if (stack != null && sh.playerDropItem != null) {
                try {
                    sh.playerDropItem.invoke(player, stack, false);
                    mutated = true;
                } catch (Throwable t) {
                    reportInvokeErrorOnce("playerDropItem", t);
                }
            } else if (stack != null) {
                logOnce("playerDropItem", "EntityPlayer.dropPlayerItemWithRandomChoice not mapped in SymbolTable");
            }
        }
        return mutated;
    }

    private Object findOnlinePlayerById(Object server, long entityId) {
        if (server == null || entityId == 0L) {
            return null;
        }
        List<?> players = readOnlinePlayers(server);
        if (players == null) {
            return null;
        }
        for (int i = 0; i < players.size(); i++) {
            Object p = players.get(i);
            if (p != null && readEntityId(p) == entityId) {
                return p;
            }
        }
        return null;
    }

    private void markPlayerInventoryChanged(SymHandles sh, Object player, Object inv, boolean carriedChanged) {
        if (inv != null) {
            if (sh.invChangedSet != null) {
                writeBoolField(sh.invChangedSet, inv, true);
            } else if (sh.invMarkDirty != null && sh.clsIInventory != null && sh.clsIInventory.isInstance(inv)) {
                invokeVoid0(sh.invMarkDirty, inv, "invMarkDirty");
            }
        }
        if (player == null) {
            return;
        }
        if (carriedChanged && sh.mpUpdateHeldItem != null) {
            invokeVoid0(sh.mpUpdateHeldItem, player, "mpUpdateHeldItem");
        }
        Object open = sh.playerOpenContainer != null ? readObjField(sh.playerOpenContainer, player) : null;
        Object base = sh.playerInvContainer != null ? readObjField(sh.playerInvContainer, player) : null;
        if (open != null && sh.containerDetectChanges != null) {
            invokeVoid0(sh.containerDetectChanges, open, "containerDetectChanges");
        } else if (base != null && sh.containerDetectChanges != null) {
            invokeVoid0(sh.containerDetectChanges, base, "containerDetectChanges");
        } else if (base != null && sh.mpSendContainer != null) {
            invokeVoid1(sh.mpSendContainer, player, base, "mpSendContainer");
        }
    }

    /**
     * Pushes newly synced {@link PortMirrorContainer} entries from {@link HostCoreRuntime#portStore()}
     * into real 1.7.10 {@code IInventory} / {@code ISidedInventory} tile entities (skipping
     * {@code ProxyTile_1_7_10}, which reads the store directly).
     */
    public int syncPortMirrorsToWorld(Object server) {
        PortMirrorContainer.Store store = rt.portStore();
        if (store == null || store.portCount() == 0) {
            if (!appliedPortGenerations.isEmpty()) {
                appliedPortGenerations.clear();
            }
            return 0;
        }
        if (server == null) {
            return 0;
        }
        Map<?, ?> ports = readPortStoreMap(store);
        if (ports == null || ports.isEmpty()) {
            return 0;
        }
        int applied = 0;
        for (Object val : ports.values()) {
            if (!(val instanceof PortMirrorContainer)) {
                continue;
            }
            PortMirrorContainer c = (PortMirrorContainer) val;
            int gen = c.getGeneration();
            PortMirrorContainer.PortKey key = c.getKey();
            Integer prev = appliedPortGenerations.get(key);
            if (prev != null && prev.intValue() == gen) {
                continue;
            }
            if (applyPortMirrorToWorld(server, c)) {
                appliedPortGenerations.put(key, Integer.valueOf(gen));
                applied++;
            }
        }
        if (appliedPortGenerations.size() > ports.size()) {
            List<PortMirrorContainer.PortKey> stale = null;
            for (PortMirrorContainer.PortKey k : appliedPortGenerations.keySet()) {
                if (!ports.containsKey(k)) {
                    if (stale == null) {
                        stale = new ArrayList<PortMirrorContainer.PortKey>(4);
                    }
                    stale.add(k);
                }
            }
            if (stale != null) {
                for (int i = 0; i < stale.size(); i++) {
                    appliedPortGenerations.remove(stale.get(i));
                }
            }
        }
        return applied;
    }

    /** Applies one {@link PortMirrorContainer} snapshot to the 1.7.10 {@code IInventory}/{@code ISidedInventory} tile entity. */
    public boolean applyPortMirrorToWorld(Object server, PortMirrorContainer container) {
        if (server == null || container == null) {
            return false;
        }
        SymHandles sh = ensureHandles(server.getClass().getClassLoader());
        if (sh.srvWorldForDim == null || sh.worldGetTileEntity == null
            || sh.clsIInventory == null || sh.invGetSize == null || sh.invSetSlot == null) {
            return false;
        }
        try {
            Object world = sh.srvWorldForDim.invoke(server, container.getDim());
            if (world == null) {
                return false;
            }
            Object te = sh.worldGetTileEntity.invoke(world, container.getX(), container.getY(), container.getZ());
            if (te == null) {
                return false;
            }
            if (proxyTileClass != null && proxyTileClass.isInstance(te)) {
                return true;
            }
            if (!sh.clsIInventory.isInstance(te)) {
                return false;
            }
            int invSize = invokeInt0(sh.invGetSize, te, 0);
            if (invSize <= 0) {
                return true;
            }
            int side = container.getSide();
            int[] accessible = null;
            if (side != PortMirrorContainer.FACE_NONE && sh.clsISidedInventory != null
                && sh.clsISidedInventory.isInstance(te) && sh.sidedGetSlots != null) {
                Object rawSlots = sh.sidedGetSlots.invoke(te, side);
                if (rawSlots instanceof int[]) {
                    accessible = (int[]) rawSlots;
                }
            }
            PortMirrorContainer.Slot[] slots = container.copySlots();
            boolean mutated = false;
            for (int i = 0; i < slots.length; i++) {
                PortMirrorContainer.Slot slot = slots[i];
                if (slot == null || slot.kind != PortMirrorContainer.PORT_KIND_ITEM) {
                    continue;
                }
                int idx = slot.slotIndex;
                if (idx < 0 || idx >= invSize) {
                    continue;
                }
                if (accessible != null && !containsInt(accessible, idx)) {
                    continue;
                }
                Object stack = null;
                if (!slot.isEmpty()) {
                    int cnt = (int) Math.min(64L, Math.max(0L, slot.amount));
                    stack = rt.componentBridge().decodeStack(slot.resourceHash, cnt, slot.metaId, stackSerializer);
                    if (stack == null) {
                        diag.warn(
                            "MC17_PORT_DECODE_FAIL",
                            "Refusing port slot write at " + container.getKey() + " slot=" + idx
                                + " metaId=" + slot.metaId);
                        continue;
                    }
                }
                sh.invSetSlot.invoke(te, idx, stack);
                mutated = true;
            }
            if (mutated) {
                if (sh.invMarkDirty != null) {
                    invokeVoid0(sh.invMarkDirty, te, "invMarkDirty");
                } else if (sh.teMarkDirty != null) {
                    invokeVoid0(sh.teMarkDirty, te, "teMarkDirty");
                }
                portMirrorsAppliedCount++;
            }
            return true;
        } catch (Throwable t) {
            reportInvokeErrorOnce("applyPortMirrorToWorld", t);
            return false;
        }
    }

    private static boolean containsInt(int[] arr, int target) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == target) {
                return true;
            }
        }
        return false;
    }

    private static MethodHandle resolvePortStoreMapGetter() {
        try {
            Field f = PortMirrorContainer.Store.class.getDeclaredField("ports");
            f.setAccessible(true);
            return MethodHandles.lookup().unreflectGetter(f);
        } catch (NoSuchFieldException | IllegalAccessException | SecurityException e) {
            return null;
        }
    }

    private Map<?, ?> readPortStoreMap(PortMirrorContainer.Store store) {
        if (PORT_STORE_MAP_GETTER == null || store == null) {
            return null;
        }
        try {
            Object raw = PORT_STORE_MAP_GETTER.invoke(store);
            return (raw instanceof Map<?, ?>) ? (Map<?, ?>) raw : null;
        } catch (Throwable t) {
            reportInvokeErrorOnce("portStoreMap", t);
            return null;
        }
    }

    private void publishVanillaRegistryCatalogIfNeeded(ClassLoader cl) {
        if (vanillaCatalogPublished) {
            return;
        }
        NativeBackend backend = rt.backend();
        if (backend == null || !backend.isBound() || symbols == null) {
            return;
        }
        ClassLoader useCl = cl != null ? cl
            : (this.loader != null ? this.loader : MinecraftAdapter17.class.getClassLoader());
        try {
            List<VanillaRegistryCatalog.CatalogEntry> entries =
                VanillaRegistryCatalog.collectFromRegistries(HostAbi.MC_1_7_10, symbols, useCl, diag);
            if (entries == null || entries.isEmpty()) {
                return;
            }
            String hex = VanillaRegistryCatalog.encodeHex(VanillaRegistryCatalog.encode(entries));
            int rc = backend.setConfig(0L, VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX, hex);
            if (rc == 0) {
                vanillaCatalogPublished = true;
            } else {
                diag.warn("VCAT_PUBLISH_REJECTED",
                    "MC17 setConfig rejected " + VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX + " rc=" + rc);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("VCAT_PUBLISH_ERR", "MC17 failed publishing vanilla registry catalog: " + t);
        }
    }

    private final VanillaPortBusBridge.ItemResolver portBusItemResolver =
        new VanillaPortBusBridge.ItemResolver() {
            @Override
            public String getItemId(Object item) {
                return resolveItemId(item);
            }

            @Override
            public Object resolveItem(String itemId) {
                String norm = VanillaPortBusBridge.normalizeItemId(itemId);
                return norm.isEmpty() ? null : resolveItemByHash(Xxh64.hash(norm));
            }
        };

    private VanillaPortBusBridge ensurePortBusBridge(ClassLoader cl) {
        ClassLoader useCl = cl != null ? cl
            : (this.loader != null ? this.loader : MinecraftAdapter17.class.getClassLoader());
        VanillaPortBusBridge cur = portBusBridge;
        if (cur != null && portBusBridgeLoader == useCl) {
            return cur;
        }
        synchronized (portBusLock) {
            if (portBusBridge != null && portBusBridgeLoader == useCl) {
                return portBusBridge;
            }
            VanillaPortBusBridge created = VanillaPortBusBridge.createReflective(
                HostAbi.MC_1_7_10, symbols, useCl, portBusItemResolver,
                rt.componentBridge(), stackSerializer, diag);
            portBusBridge = created;
            portBusBridgeLoader = useCl;
            return created;
        }
    }

    private void executeStorageTransfer17(Object srv, VanillaPortBusBridge.StorageTransferRequest req) {
        if (srv == null || h.srvWorldForDim == null) {
            diag.warn("MC17_CMD_STORAGE_NOSRV", "CMD_STORAGE_TRANSFER dropped: server/worldServerForDimension unavailable");
            lastStorageTransferMoved = 0L;
            return;
        }
        Object world = invokeObjInt(h.srvWorldForDim, srv, req.dim);
        if (world == null) {
            diag.warn("MC17_CMD_STORAGE_NODIM", "CMD_STORAGE_TRANSFER unknown dim=" + req.dim);
            lastStorageTransferMoved = 0L;
            return;
        }
        VanillaPortBusBridge bridge = ensurePortBusBridge(world.getClass().getClassLoader());
        VanillaPortBusBridge.TransferResult res =
            bridge != null ? bridge.executeStorageTransfer(world, req) : null;
        lastStorageTransferMoved = res != null ? res.signedDelta(req.delta >= 0L) : 0L;
    }

    @Override
    public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        Object srv = activeServer();
        switch (opcode) {
            case HostAbi.CMD_STORAGE_TRANSFER: {
                final VanillaPortBusBridge.StorageTransferRequest req =
                    VanillaPortBusBridge.StorageTransferRequest.decode(payload, offset, length, flags);
                if (req == null) {
                    diag.warn("MC17_CMD_STORAGE_SHORT",
                        "CMD_STORAGE_TRANSFER length=" + length + " < " + VanillaPortBusBridge.CMD_STORAGE_TRANSFER_HEADER_BYTES);
                    return false;
                }
                if (srv != null) {
                    executeStorageTransfer17(srv, req);
                } else {
                    serverTasks.add(new ServerTask() {
                        @Override
                        public void run(Object s) {
                            executeStorageTransfer17(s, req);
                        }
                    });
                }
                return true;
            }
            case HostAbi.CMD_SET_BLOCK: {
                if (length < 20) {
                    return false;
                }
                final int dim = Xxh64.le32(payload, offset);
                final int x = Xxh64.le32(payload, offset + 4);
                final int y = Xxh64.le32(payload, offset + 8);
                final int z = Xxh64.le32(payload, offset + 12);
                final int stateId = Xxh64.le32(payload, offset + 16);
                final String bid = length > 20
                    ? trimNull(new String(payload, offset + 20, length - 20, StandardCharsets.UTF_8))
                    : null;
                if (srv != null) {
                    setBlockOnServer(srv, dim, x, y, z, stateId, bid);
                } else {
                    serverTasks.add(new ServerTask() {
                        @Override public void run(Object s) { setBlockOnServer(s, dim, x, y, z, stateId, bid); }
                    });
                }
                return true;
            }
            case HostAbi.CMD_BLOCK_BATCH: {
                if (length < 16) {
                    return false;
                }
                final int dim = Xxh64.le32(payload, offset);
                int rawN = Xxh64.le32(payload, offset + 4);
                final int n = rawN > 0 ? Math.min(rawN, (length - 16) / 16) : 0;
                if (n <= 0) {
                    return true;
                }
                final int[] xs = new int[n];
                final int[] ys = new int[n];
                final int[] zs = new int[n];
                final int[] ids = new int[n];
                for (int i = 0; i < n; i++) {
                    int o = offset + 16 + i * 16;
                    long bp = Xxh64.le64(payload, o);
                    xs[i] = WorldEventGate.unpackX(bp);
                    ys[i] = WorldEventGate.unpackY(bp);
                    zs[i] = WorldEventGate.unpackZ(bp);
                    ids[i] = Xxh64.le32(payload, o + 8);
                }
                if (srv != null) {
                    for (int i = 0; i < n; i++) {
                        setBlockOnServer(srv, dim, xs[i], ys[i], zs[i], ids[i], null);
                    }
                } else {
                    serverTasks.add(new ServerTask() {
                        @Override
                        public void run(Object s) {
                            for (int i = 0; i < n; i++) {
                                setBlockOnServer(s, dim, xs[i], ys[i], zs[i], ids[i], null);
                            }
                        }
                    });
                }
                return true;
            }
            case HostAbi.CMD_DROP_ITEMS: {
                HostWorldActions hwa = ensureWorldActions(srv != null ? srv : this.mc);
                if (hwa == null) {
                    return false;
                }
                boolean ok = hwa.handleDropItems(srv, payload, offset, length);
                if (hwa.pendingDropCount() > 0) {
                    hasPendingDrops = true;
                }
                return ok;
            }
            case HostAbi.CMD_TELEPORT: {
                final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : this.mc);
                if (hwa == null) {
                    return false;
                }
                final HostWorldActions.TeleportCommand cmd =
                    HostWorldActions.decodeTeleport(flags, payload, offset, length);
                if (cmd == null) {
                    return hwa.handleTeleport(srv, flags, payload, offset, length);
                }
                if (srv != null) {
                    return hwa.handleTeleport(srv, cmd);
                }
                serverTasks.add(new ServerTask() {
                    @Override
                    public void run(Object s) {
                        hwa.handleTeleport(s, cmd);
                    }
                });
                return true;
            }
            case HostAbi.CMD_EXEC: {
                String raw = trimNull(new String(payload, offset, length, StandardCharsets.UTF_8));
                final String cmd = raw.startsWith("/") ? raw.substring(1) : raw;
                if (cmd.isEmpty()) {
                    return true;
                }
                if (srv != null) {
                    execServerCommand(srv, cmd);
                } else if (mc != null) {
                    sendClientChat(mc, "/" + cmd, true);
                } else {
                    serverTasks.add(new ServerTask() {
                        @Override public void run(Object s) { execServerCommand(s, cmd); }
                    });
                }
                return true;
            }
            case HostAbi.CMD_CONSUME_HELD: {
                if (length < 8) {
                    return false;
                }
                int count = Xxh64.le32(payload, offset);
                int hand = Xxh64.le32(payload, offset + 4);
                if (hand != 0) {
                    diag.warn("MC17_OFFHAND_CONSUME", "Ignoring CMD_CONSUME_HELD for offhand=" + hand);
                    return true;
                }
                if (count > 0 && srv != null) {
                    consumeHeldOnServer(srv, count);
                }
                return true;
            }
            case HostAbi.CMD_PORT_MIRROR_SYNC: {
                if (payload == null || length < HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES) {
                    diag.warn("MC17_PORT_MIRROR_SHORT", "CMD_PORT_MIRROR_SYNC too short: " + length);
                    return false;
                }
                int dim = Xxh64.le32(payload, offset);
                int face = payload[offset + 4] & 0xFF;
                int slotCount = (payload[offset + 6] & 0xFF) | ((payload[offset + 7] & 0xFF) << 8);
                long pos64 = Xxh64.le64(payload, offset + 8);
                int x = WorldEventGate.unpackX(pos64);
                int y = WorldEventGate.unpackY(pos64);
                int z = WorldEventGate.unpackZ(pos64);
                int rem = length - HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES;
                long expected = (long) slotCount * PortMirrorContainer.PORT_SLOT_LE_BYTES;
                if (slotCount > PortMirrorContainer.MAX_SLOTS_PER_PORT || rem != expected
                    || !PortMirrorContainer.isValidSide(face)) {
                    diag.warn("MC17_PORT_MIRROR_INVALID", "Invalid CMD_PORT_MIRROR_SYNC face=" + face + " slots=" + slotCount);
                    return false;
                }
                PortMirrorContainer.Store store = rt.portStore();
                if (store == null) {
                    return false;
                }
                if (slotCount == 0 && (flags & HostCoreRuntime.PORT_SYNC_FLAG_REMOVE) != 0) {
                    store.removePort(dim, x, y, z, face);
                    appliedPortGenerations.remove(new PortMirrorContainer.PortKey(dim, x, y, z, face));
                    return true;
                }
                final PortMirrorContainer updated = store.syncPortFromLe(
                    dim, x, y, z, face, 0, payload, offset + HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES, slotCount);
                if (updated == null) {
                    return false;
                }
                if (srv != null) {
                    if (applyPortMirrorToWorld(srv, updated)) {
                        appliedPortGenerations.put(updated.getKey(), Integer.valueOf(updated.getGeneration()));
                    }
                } else {
                    serverTasks.add(new ServerTask() {
                        @Override
                        public void run(Object s) {
                            if (applyPortMirrorToWorld(s, updated)) {
                                appliedPortGenerations.put(updated.getKey(), Integer.valueOf(updated.getGeneration()));
                            }
                        }
                    });
                }
                return true;
            }
            case HostAbi.CMD_DIRTY_CHUNK: {
                if (payload == null || length < CMD_DIRTY_CHUNK_BYTES) {
                    diag.warn("MC17_DIRTY_CHUNK_SHORT", "CMD_DIRTY_CHUNK too short: " + length);
                    return false;
                }
                rt.hostFrame().putInt(HostAbi.HF_CHUNK_DIRTY, 1);
                return true;
            }
            case HostAbi.CMD_MARK_SECTION_DIRTY: {
                if (payload == null || length < CMD_MARK_SECTION_DIRTY_BYTES) {
                    diag.warn("MC17_DIRTY_SECTION_SHORT", "CMD_MARK_SECTION_DIRTY too short: " + length);
                    return false;
                }
                rt.hostFrame().putInt(HostAbi.HF_CHUNK_DIRTY, 1);
                return true;
            }
            case HostAbi.CMD_ENTITY_SPAWN: {
                HostWorldActions.EntitySpawnCommand cmd =
                    HostWorldActions.EntitySpawnCommand.decode(payload, offset, length);
                if (cmd == null) {
                    diag.warn("MC17_ENTITY_SPAWN_INVALID", "Invalid CMD_ENTITY_SPAWN length=" + length);
                    return false;
                }
                HostWorldActions hwa = ensureWorldActions(srv != null ? srv : this.mc);
                if (srv != null && hwa != null) {
                    return hwa.executeEntitySpawn(srv, cmd, EMPTY_ENTITY_TYPE_RESOLVER_17) > 0;
                }
                diag.warn("MC17_ENTITY_SPAWN_UNSUPPORTED", "CMD_ENTITY_SPAWN is unsupported on Minecraft 1.7.10");
                return false;
            }
            case HostAbi.CMD_ENTITY_DESPAWN: {
                final HostWorldActions.EntityDespawnCommand cmd =
                    HostWorldActions.EntityDespawnCommand.decode(payload, offset, length);
                if (cmd == null) {
                    diag.warn("MC17_ENTITY_DESPAWN_INVALID", "Invalid CMD_ENTITY_DESPAWN length=" + length);
                    return false;
                }
                final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : this.mc);
                if (hwa == null) {
                    return false;
                }
                if (srv != null) {
                    return hwa.executeEntityDespawn(srv, cmd);
                }
                if (cmd.entityId == 0L) {
                    diag.warn("MC17_ENTITY_DESPAWN_INVALID", "Rejected CMD_ENTITY_DESPAWN with entityId=0");
                    return false;
                }
                serverTasks.add(new ServerTask() {
                    @Override
                    public void run(Object s) {
                        hwa.executeEntityDespawn(s, cmd);
                    }
                });
                return true;
            }
            case HostAbi.CMD_ENTITY_SYNC: {
                final HostWorldActions.EntitySyncCommand cmd =
                    HostWorldActions.EntitySyncCommand.decode(payload, offset, length);
                if (cmd == null) {
                    diag.warn("MC17_ENTITY_SYNC_INVALID", "Invalid CMD_ENTITY_SYNC length=" + length);
                    return false;
                }
                final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : this.mc);
                if (hwa == null) {
                    return false;
                }
                if (srv != null) {
                    return hwa.executeEntitySync(srv, cmd);
                }
                if (cmd.entityId <= 0 || (cmd.dirtyMask & ~HostWorldActions.ENTITY_SYNC_SUPPORTED_MASK) != 0) {
                    diag.warn("MC17_ENTITY_SYNC_INVALID", "Rejected CMD_ENTITY_SYNC entityId=" + cmd.entityId);
                    return false;
                }
                serverTasks.add(new ServerTask() {
                    @Override
                    public void run(Object s) {
                        hwa.executeEntitySync(s, cmd);
                    }
                });
                return true;
            }
            case HostAbi.CMD_CHUNK_FORCE: {
                HostWorldActions.ChunkForceCommand cmd =
                    HostWorldActions.ChunkForceCommand.decode(payload, offset, length);
                if (cmd == null) {
                    diag.warn("MC17_CHUNK_FORCE_INVALID", "Invalid CMD_CHUNK_FORCE length=" + length);
                    return false;
                }
                HostWorldActions hwa = ensureWorldActions(srv != null ? srv : this.mc);
                if (srv != null && hwa != null) {
                    return hwa.executeChunkForce(srv, cmd);
                }
                diag.warn("MC17_CHUNK_FORCE_UNSUPPORTED", "CMD_CHUNK_FORCE is unsupported on Minecraft 1.7.10");
                return false;
            }
            case HostAbi.CMD_EFFECT_SYNC:
                return handleEffectSync(srv, payload, offset, length);
            default:
                return false;
        }
    }

    /** Registers a custom 1.7.10 {@code Potion} instance for {@link HostAbi#CMD_EFFECT_SYNC} wire routing. */
    void registerCustomEffect(int wireId, Object potion) {
        if (wireId >= ProxyEntityFactory.EFFECT_WIRE_ID_BASE && potion != null) {
            registeredEffectsByWireId.put(Integer.valueOf(wireId), potion);
        }
    }

    private boolean handleEffectSync(Object srv, byte[] payload, int offset, int length) {
        if (payload == null || offset < 0 || length < HostCoreRuntime.CMD_EFFECT_SYNC_BYTES
            || offset > payload.length - length) {
            diag.warn("MC17_EFFECT_SYNC_SHORT", "CMD_EFFECT_SYNC too short: " + length);
            return false;
        }
        long entityId = Integer.toUnsignedLong(Xxh64.le32(payload, offset));
        int effectId = (payload[offset + 4] & 0xFF) | ((payload[offset + 5] & 0xFF) << 8);
        int amplifier = payload[offset + 6] & 0xFF;
        int effFlags = payload[offset + 7] & 0xFF;
        boolean ambient = (effFlags & 1) != 0;
        int durationTicks = Xxh64.le32(payload, offset + 8);
        Object seed = srv != null ? srv : (this.mc != null ? this.mc : trackedPlayers.get(Long.valueOf(entityId)));
        SymHandles sh = seed != null ? ensureHandles(seed.getClass().getClassLoader()) : this.h;
        if (sh == null || sh.clsEntityLiving == null) {
            logOnce("effectSync.unbound", "CMD_EFFECT_SYNC skipped: EntityLivingBase handles unbound");
            return true;
        }
        Object entity = findLivingEntityById17(sh, srv, entityId);
        if (entity == null) {
            logOnce("effectSync.miss." + entityId, "CMD_EFFECT_SYNC target EntityLivingBase missing: " + entityId);
            return true;
        }
        int potionId = resolvePotionId17(sh, effectId);
        if (potionId < 0) {
            logOnce("effectSync.eff." + effectId, "CMD_EFFECT_SYNC unresolved Potion effect_id=" + effectId);
            return true;
        }
        try {
            if (durationTicks > 0) {
                if (sh.livingAddPotionEffect == null
                    || (sh.potionEffectCtor4 == null && sh.potionEffectCtor3 == null)) {
                    logOnce("effectSync.addUnbound", "CMD_EFFECT_SYNC skipped: addPotionEffect/PotionEffect ctor unbound");
                    return true;
                }
                Object inst = sh.potionEffectCtor4 != null
                    ? sh.potionEffectCtor4.invoke(potionId, durationTicks, amplifier, ambient)
                    : sh.potionEffectCtor3.invoke(potionId, durationTicks, amplifier);
                if (inst != null) {
                    sh.livingAddPotionEffect.invoke(entity, inst);
                }
            } else {
                if (sh.livingRemovePotionEffect == null) {
                    logOnce("effectSync.remUnbound", "CMD_EFFECT_SYNC skipped: removePotionEffect unbound");
                    return true;
                }
                sh.livingRemovePotionEffect.invoke(entity, potionId);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportInvokeErrorOnce("handleEffectSync17", t);
        }
        return true;
    }

    private Object findLivingEntityById17(SymHandles sh, Object srv, long entityId) {
        if (entityId == 0L) {
            return null;
        }
        Object target = trackedPlayers.get(Long.valueOf(entityId));
        if (target == null && srv != null) {
            target = findOnlinePlayerById(srv, entityId);
        }
        if (target == null && srv != null) {
            try {
                Object[] worlds = null;
                if (sh.srvWorldServers != null) {
                    Object raw = sh.srvWorldServers.invoke(srv);
                    if (raw instanceof Object[]) {
                        worlds = (Object[]) raw;
                    }
                } else if (sh.srvWorldForDim != null) {
                    Object ow = sh.srvWorldForDim.invoke(srv, 0);
                    if (ow != null) {
                        worlds = new Object[] { ow };
                    }
                }
                if (worlds != null) {
                    int id32 = (int) entityId;
                    for (int i = 0; i < worlds.length && target == null; i++) {
                        Object w = worlds[i];
                        if (w == null) {
                            continue;
                        }
                        if (sh.worldGetEntityById != null) {
                            int rawId32 = (entityId == ENTITY_ID_ZERO_SENTINEL) ? 0 : id32;
                            target = sh.worldGetEntityById.invoke(w, rawId32);
                        } else if (sh.worldLoadedEntityList != null) {
                            Object listObj = sh.worldLoadedEntityList.invoke(w);
                            if (listObj instanceof List<?>) {
                                List<?> list = (List<?>) listObj;
                                for (int j = 0; j < list.size(); j++) {
                                    Object e = list.get(j);
                                    if (e != null && readEntityId(e) == entityId) {
                                        target = e;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                reportInvokeErrorOnce("findLivingEntityById17", t);
                return null;
            }
        }
        return (target != null && sh.clsEntityLiving.isInstance(target)) ? target : null;
    }

    private int resolvePotionId17(SymHandles sh, int effectId) {
        Object[] potionTypes = null;
        if (sh.potionTypesGet != null) {
            Object raw = readStaticObj(sh.potionTypesGet);
            if (raw instanceof Object[]) {
                potionTypes = (Object[]) raw;
            }
        }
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
            if (custom != null && sh.clsPotion != null && !sh.clsPotion.isInstance(custom)) {
                custom = null;
            }
            if (custom != null) {
                Object potion = sh.clsPotion != null ? sh.clsPotion.cast(custom) : custom;
                if (sh.potionIdField != null) {
                    int pid = readIntField(sh.potionIdField, potion, -1);
                    if (pid > 0) {
                        return pid;
                    }
                }
                if (potionTypes != null) {
                    for (int i = 0; i < potionTypes.length; i++) {
                        if (potionTypes[i] == potion) {
                            return i;
                        }
                    }
                }
            }
            return -1;
        }
        if (effectId <= 0
            || effectId >= ProxyEntityFactory.POTION_17_MIN_SLOT
            || potionTypes == null
            || effectId >= potionTypes.length
            || potionTypes[effectId] == null) {
            return -1;
        }
        return effectId;
    }

    @Override
    public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        switch (opcode) {
            case HostAbi.CMD_CHAT:
                sendClientChat(mc, new String(payload, offset, length, StandardCharsets.UTF_8), false);
                return true;
            case HostAbi.CMD_CURSOR:
                setCursorGrab((flags & 1) == 0);
                return true;
            case HostAbi.CMD_OPEN_SCREEN: {
                if (payload == null || length < 4) {
                    diag.warn("MC17_OPEN_SCREEN_SHORT", "CMD_OPEN_SCREEN too short: " + length);
                    return false;
                }
                int player = (payload[offset] & 0xFF) | ((payload[offset + 1] & 0xFF) << 8);
                int sid = (payload[offset + 2] & 0xFF) | ((payload[offset + 3] & 0xFF) << 8);
                int dim = length >= CMD_OPEN_SCREEN_BYTES ? Xxh64.le32(payload, offset + 4) : 0;
                long pos64 = length >= CMD_OPEN_SCREEN_BYTES ? Xxh64.le64(payload, offset + 8) : 0L;
                // Keep legacy 1.7.10 callers (flags=0 with non-zero screen ID) working alongside flags bit 0.
                boolean open = (flags & 1) != 0 || sid != 0;
                onOpenScreen(player, sid, dim, pos64, open);
                return true;
            }
            case HostAbi.CMD_SELECT_HOTBAR: {
                if (length < 4) {
                    return false;
                }
                int slot = Xxh64.le32(payload, offset);
                if (slot >= 0 && slot <= 8) {
                    lastHotbarSlot = slot;
                    selectHotbar(mc, slot);
                }
                return true;
            }
            case HostAbi.CMD_MARK_SECTION_DIRTY: {
                if (payload == null || length < CMD_MARK_SECTION_DIRTY_BYTES) {
                    diag.warn("MC17_DIRTY_SECTION_SHORT", "CMD_MARK_SECTION_DIRTY too short: " + length);
                    return false;
                }
                int sx = Xxh64.le32(payload, offset);
                int sy = Xxh64.le32(payload, offset + 4);
                int sz = Xxh64.le32(payload, offset + 8);
                markClientSectionDirty(sx, sy, sz);
                return true;
            }
            case HostAbi.CMD_DIRTY_CHUNK: {
                if (payload == null || length < CMD_DIRTY_CHUNK_BYTES) {
                    diag.warn("MC17_DIRTY_CHUNK_SHORT", "CMD_DIRTY_CHUNK too short: " + length);
                    return false;
                }
                int x = Xxh64.le32(payload, offset + 4);
                int y = Xxh64.le32(payload, offset + 8);
                int z = Xxh64.le32(payload, offset + 12);
                markClientSectionDirty(x >> 4, y >> 4, z >> 4);
                return true;
            }
            case HostAbi.CMD_CLIPBOARD: {
                SymHandles sh = this.h;
                if (length >= 4 && payload[offset] == 1 && sh.guiSetClipboard != null) {
                    String text = new String(payload, offset + 4, length - 4, StandardCharsets.UTF_8);
                    try {
                        sh.guiSetClipboard.invoke(text);
                    } catch (Throwable t) {
                        reportInvokeErrorOnce("guiSetClipboard", t);
                    }
                }
                return true;
            }
            case HostAbi.CMD_SYNTH_MOUSE: {
                Object activeMc = this.mc;
                HostWorldActions hwa = ensureWorldActions(activeMc);
                return hwa != null && hwa.handleSynthMouse(activeMc, payload, offset, length);
            }
            default:
                return false;
        }
    }

    private void markClientSectionDirty(int sx, int sy, int sz) {
        rt.hostFrame().putInt(HostAbi.HF_CHUNK_DIRTY, 1);
        Object inst = this.mc;
        SymHandles sh = this.h;
        if (inst != null && sh.mcRenderGlobal != null && sh.rgMarkRangeForUpdate != null) {
            Object rg = readObjField(sh.mcRenderGlobal, inst);
            if (rg != null) {
                int bx = sx << 4;
                int by = sy << 4;
                int bz = sz << 4;
                try {
                    sh.rgMarkRangeForUpdate.invoke(rg, bx, by, bz, bx + 15, by + 15, bz + 15);
                } catch (Throwable t) {
                    reportInvokeErrorOnce("rgMarkRangeForUpdate", t);
                }
            }
        }
    }

    private void drainServerTasks(Object server) {
        if (server == null) {
            return;
        }
        int n = 0;
        ServerTask task;
        while (n < 256 && (task = serverTasks.poll()) != null) {
            try {
                task.run(server);
            } catch (Throwable t) {
                reportInvokeError("serverTask", t);
            }
            n++;
        }
    }

    private void setBlockOnServer(Object server, int dim, int x, int y, int z, int stateOrDefId, String blockName) {
        if (server == null || h.srvWorldForDim == null || h.worldSetBlock == null) {
            return;
        }
        ClassLoader cl = server.getClass().getClassLoader();
        Object block;
        if ((blockName == null || blockName.isEmpty()) && stateOrDefId == 0) {
            ensureHandles(cl);
            Object reg = readStaticObj(h.blockRegistryGet);
            block = (reg != null && h.regGetObjectById != null) ? invokeObjInt(h.regGetObjectById, reg, 0) : null;
            if (block == null && reg != null && h.regGetObject != null) {
                block = invokeObj1(h.regGetObject, reg, "minecraft:air");
            }
        } else {
            block = resolveBlockForPlacement(stateOrDefId, blockName, cl);
        }
        if (block == null) {
            return;
        }
        try {
            Object world = h.srvWorldForDim.invoke(server, dim);
            if (world == null) {
                return;
            }
            SymHandles sh = this.h;
            sh.worldSetBlock.invoke(world, x, y, z, block, 0, 3);
            blocksPlacedCount++;
            if (sh.worldGetChunkFromChunkCoords != null) {
                ingestChunkSection(world, x >> 4, y >> 4, z >> 4, true);
            }
        } catch (Throwable t) {
            reportInvokeErrorOnce("worldSetBlock", t);
        }
    }

    private void execServerCommand(Object server, String cmd) {
        if (server == null || cmd == null || cmd.isEmpty()
            || h.srvGetCommandManager == null || h.cmdExecute == null) {
            return;
        }
        try {
            Object mgr = h.srvGetCommandManager.invoke(server);
            if (mgr != null) {
                h.cmdExecute.invoke(mgr, server, cmd);
            }
        } catch (Throwable t) {
            reportInvokeErrorOnce("cmdExecute", t);
        }
    }

    private void consumeHeldOnServer(Object server, int count) {
        List<?> players = readOnlinePlayers(server);
        if (players == null || players.isEmpty()) {
            return;
        }
        Object player = players.get(0);
        if (player == null) {
            return;
        }
        Object inv = readObjField(h.playerInventory, player);
        if (inv == null) {
            return;
        }
        int slot = readIntField(h.invCurrentItem, inv, 0);
        Object[] main = asObjectArray(readObjField(h.invMain, inv));
        if (main == null || slot < 0 || slot >= main.length || main[slot] == null) {
            return;
        }
        int cur = readIntField(h.stackSize, main[slot], 0);
        int next = cur - count;
        if (next <= 0) {
            main[slot] = null;
        } else if (h.stackSizeSet != null) {
            writeIntField(h.stackSizeSet, main[slot], next);
        }
    }

    private void sendClientChat(Object mcInst, String msg, boolean asCommand) {
        if (mcInst == null || msg == null) {
            return;
        }
        Object player = readObjField(h.mcThePlayer, mcInst);
        if (player == null) {
            return;
        }
        if (asCommand) {
            if (h.clientPlayerSendChat != null) {
                invokeVoid1(h.clientPlayerSendChat, player, msg, "clientPlayerSendChat");
            }
        } else if (h.chatTextCtor != null && h.playerSpAddChat != null) {
            try {
                Object comp = h.chatTextCtor.invoke(msg);
                if (comp != null) {
                    h.playerSpAddChat.invoke(player, comp);
                }
            } catch (Throwable t) {
                reportInvokeErrorOnce("playerSpAddChat", t);
            }
        }
    }

    private void selectHotbar(Object mcInst, int slot) {
        if (mcInst == null || slot < 0 || slot > 8) {
            return;
        }
        Object player = readObjField(h.mcThePlayer, mcInst);
        Object inv = player != null ? readObjField(h.playerInventory, player) : null;
        if (inv != null && h.invCurrentItemSet != null) {
            writeIntField(h.invCurrentItemSet, inv, slot);
        }
    }

    // -----------------------------------------------------------------------
    // Registry, asset, and entity inspection helpers
    // -----------------------------------------------------------------------

    private Object activeServer() {
        Object inst = mc;
        if (inst != null && h.mcGetIntegratedServer != null) {
            Object sp = invokeObj0(h.mcGetIntegratedServer, inst);
            if (sp != null) {
                return sp;
            }
        }
        return serverRef;
    }

    private List<?> readOnlinePlayers(Object server) {
        if (server == null || h.srvGetConfigManager == null || h.scmPlayerList == null) {
            return null;
        }
        Object cfg = invokeObj0(h.srvGetConfigManager, server);
        if (cfg == null) {
            return null;
        }
        return asList(readObjField(h.scmPlayerList, cfg));
    }

    private byte[] readClotSectionBytes(int sectIdx) {
        List<byte[]> all = readAllClotSectionBytes(sectIdx);
        return all.isEmpty() ? null : all.get(0);
    }

    private List<byte[]> readAllClotSectionBytes(int sectIdx) {
        byte[] queried = rt.queryBytes(HostAbi.QUERY_CLOT_SECTION, sectIdx);
        if (matchesExpectedSectionMagic(sectIdx, queried)) {
            return Collections.singletonList(queried);
        }
        List<Path> clots = rt.activeClotPaths();
        List<byte[]> out = new ArrayList<byte[]>(clots.size());
        for (int i = 0; i < clots.size(); i++) {
            Path clot = clots.get(i);
            try {
                byte[] sec = HostCoreRuntime.ClotReader.readSection(clot, sectIdx);
                if (matchesExpectedSectionMagic(sectIdx, sec)) {
                    out.add(sec);
                }
            } catch (IOException | IllegalArgumentException e) {
                diag.warn("MC17_CLOT_SECT_READ_FAIL", "Failed reading section " + sectIdx + " from " + clot + ": " + e.getMessage());
            }
        }
        if (!out.isEmpty()) {
            return out;
        }
        return (queried != null && queried.length > 0)
            ? Collections.singletonList(queried)
            : Collections.<byte[]>emptyList();
    }

    private static boolean matchesExpectedSectionMagic(int sectIdx, byte[] sec) {
        if (sec == null || sec.length == 0) {
            return false;
        }
        if (sectIdx == HostCoreRuntime.SECT_CONTENT_DEFS) {
            return sec.length >= 4 && Xxh64.le32(sec, 0) == ItemDef88.MCNT_MAGIC;
        }
        if (sectIdx == SECT_RECIPE_GRAPH) {
            return sec.length >= 4 && Xxh64.le32(sec, 0) == MRCP_MAGIC;
        }
        return true;
    }

    private void indexVanillaItemRegistry() {
        if (itemRegistryIndexed) {
            return;
        }
        Object reg = readStaticObj(h.itemRegistryGet);
        if (!(reg instanceof Iterable<?>) || h.regGetNameForObject == null) {
            return;
        }
        itemRegistryIndexed = true;
        for (Object item : (Iterable<?>) reg) {
            if (item == null) {
                continue;
            }
            Object raw = invokeObj1(h.regGetNameForObject, reg, item);
            if (raw instanceof String) {
                String norm = normalizeResourceId((String) raw);
                if (norm != null) {
                    itemHashToObj.putIfAbsent(Long.valueOf(Xxh64.hash(norm)), item);
                    itemObjToName.putIfAbsent(item, norm);
                }
            }
        }
    }

    private Object resolveItemByHash(long itemHash) {
        Object cached = itemHashToObj.get(Long.valueOf(itemHash));
        if (cached != null) {
            return cached;
        }
        indexVanillaItemRegistry();
        return itemHashToObj.get(Long.valueOf(itemHash));
    }

    private String resolveItemId(Object item) {
        if (item == null) {
            return null;
        }
        ItemIdLookup custom = this.itemIdLookupOverride;
        if (custom != null) {
            return normalizeResourceId(custom.idOf(item));
        }
        String cached = itemObjToName.get(item);
        if (cached != null) {
            return cached;
        }
        Object reg = readStaticObj(h.itemRegistryGet);
        if (reg != null && h.regGetNameForObject != null) {
            Object raw = invokeObj1(h.regGetNameForObject, reg, item);
            if (raw instanceof String) {
                String norm = normalizeResourceId((String) raw);
                if (norm != null) {
                    itemObjToName.put(item, norm);
                    return norm;
                }
            }
        }
        return null;
    }

    private Object readBlockAt(Object world, int x, int y, int z) {
        if (world == null || h.worldGetBlock == null) {
            return null;
        }
        try {
            return h.worldGetBlock.invoke(world, x, y, z);
        } catch (Throwable t) {
            reportInvokeErrorOnce("worldGetBlock", t);
            return null;
        }
    }

    private int lookupBlockDefId(Object blockObj) {
        if (blockObj == null) {
            return 0;
        }
        Integer cached = blockObjToDefId.get(blockObj);
        if (cached != null) {
            int raw = cached.intValue();
            return (raw >= 0 && raw < WorldEventGate.DEF_ID_MASK) ? (raw + 1) : 0;
        }
        int raw = HostCoreRuntime.readProxyDefIdField(blockObj);
        if (raw >= 0) {
            blockObjToDefId.put(blockObj, Integer.valueOf(raw));
            return raw < WorldEventGate.DEF_ID_MASK ? (raw + 1) : 0;
        }
        return 0;
    }

    private int readWorldDimId(Object world) {
        if (world == null) {
            return 0;
        }
        Object provider = readObjField(h.worldProvider, world);
        if (provider == null) {
            return 0;
        }
        return readIntField(h.providerDimId, provider, 0);
    }

    private boolean isWorldRemote(Object world) {
        if (world == null || h.worldIsRemote == null) {
            return false;
        }
        return readBoolField(h.worldIsRemote, world, false);
    }

    // Vanilla 1.7.10 Entity.nextEntityID post-increments from 0, so the first player in a
    // fresh singleplayer world has getEntityId() == 0 on both EntityClientPlayerMP and
    // EntityPlayerMP. Map 0 to a shared non-zero 31-bit sentinel so PlayerInvSync and
    // 32-bit Blood player_id match across client and server instances.
    static final long ENTITY_ID_ZERO_SENTINEL = 0x7FFF_FFFFL;

    private long readEntityId(Object entity) {
        if (entity == null) {
            return 0L;
        }
        if (h.entGetEntityId != null) {
            int id = invokeInt0(h.entGetEntityId, entity, Integer.MIN_VALUE);
            if (id == 0) {
                return ENTITY_ID_ZERO_SENTINEL;
            }
            if (id != Integer.MIN_VALUE) {
                return Integer.toUnsignedLong(id);
            }
        }
        return Integer.toUnsignedLong(System.identityHashCode(entity));
    }

    private boolean isSneaking(Object entity) {
        if (entity == null || h.entIsSneaking == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(h.entIsSneaking.invoke(entity));
        } catch (Throwable t) {
            reportInvokeErrorOnce("entIsSneaking", t);
            return false;
        }
    }

    private UUID readPlayerUuid(Object player) {
        if (h.entGetUniqueId != null) {
            Object u = invokeObj0(h.entGetUniqueId, player);
            if (u instanceof UUID) {
                return (UUID) u;
            }
        }
        if (h.playerGetGameProfile != null && h.profileGetId != null) {
            Object gp = invokeObj0(h.playerGetGameProfile, player);
            Object u = gp != null ? invokeObj0(h.profileGetId, gp) : null;
            if (u instanceof UUID) {
                return (UUID) u;
            }
        }
        return null;
    }

    private String readPlayerName(Object player, long entityId) {
        if (h.playerGetName != null) {
            Object n = invokeObj0(h.playerGetName, player);
            if (n instanceof String && !((String) n).isEmpty()) {
                return (String) n;
            }
        }
        if (h.playerGetGameProfile != null && h.profileGetName != null) {
            Object gp = invokeObj0(h.playerGetGameProfile, player);
            Object n = gp != null ? invokeObj0(h.profileGetName, gp) : null;
            if (n instanceof String && !((String) n).isEmpty()) {
                return (String) n;
            }
        }
        return "player_" + entityId;
    }

    private int readPlayerGameMode(Object player) {
        Object iiwm = readObjField(h.mpItemInWorldManager, player);
        if (iiwm == null || h.iiwmGetGameType == null) {
            return PlayerInvSync.GAME_MODE_SURVIVAL;
        }
        Object gt = invokeObj0(h.iiwmGetGameType, iiwm);
        if (gt == null || h.gameTypeGetId == null) {
            return PlayerInvSync.GAME_MODE_SURVIVAL;
        }
        int id = invokeInt0(h.gameTypeGetId, gt, 0);
        return (id >= 0 && id <= 3) ? id : PlayerInvSync.GAME_MODE_SURVIVAL;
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
        Msh2ShapeReader reader = rt.shapeReader();
        if (reader == null) {
            return null;
        }
        double[][] boxes = reader.lookupOutline(defId, Msh2ShapeReader.STATE_DEFAULT);
        if (boxes == null || boxes.length == 0) {
            return null;
        }
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        boolean any = false;
        for (int i = 0; i < boxes.length; i++) {
            double[] b = boxes[i];
            if (b == null || b.length < 6) {
                continue;
            }
            if (b[0] < minX) { minX = b[0]; }
            if (b[1] < minY) { minY = b[1]; }
            if (b[2] < minZ) { minZ = b[2]; }
            if (b[3] > maxX) { maxX = b[3]; }
            if (b[4] > maxY) { maxY = b[4]; }
            if (b[5] > maxZ) { maxZ = b[5]; }
            any = true;
        }
        if (!any) {
            return null;
        }
        return new double[] {
            minX * 16.0d, minY * 16.0d, minZ * 16.0d,
            maxX * 16.0d, maxY * 16.0d, maxZ * 16.0d
        };
    }

    private void pushServerEvent(int kind, int mods, int a, int b, int c) {
        synchronized (serverEventLock) {
            HostCoreRuntime.encodeEventRecord(serverEventScratch, 0, kind, mods, a, b, c);
            if (!rt.tryPushServerEvent(serverEventScratch, 0, serverEventScratch.length)) {
                diag.warn("MC17_SERVER_EVENT_FULL", "Dropped server event kind=" + kind);
            }
        }
    }

    private void syncBridgeState() {
        if (installed) {
            MarrowBridge.activeHooksMask = rt.activeHooksMask();
            MarrowBridge.fogOverrideRgba = rt.hostFrame().getInt(HostAbi.HF_OUT_FOG_RGBA);
        }
    }

    /**
     * Publishes and returns a completed, immutable-after-publish {@link SymHandles} snapshot
     * scoped to {@code cl}. If binding throws, nothing is cached so later hooks can retry cleanly.
     */
    private SymHandles ensureHandles(ClassLoader cl) {
        SymHandles cur = this.h;
        if (cl == null || cur.ownerLoader == cl) {
            return cur;
        }
        synchronized (handlesLock) {
            cur = this.h;
            if (cur.ownerLoader == cl) {
                return cur;
            }
            SymHandles cached = handlesByLoader.get(cl);
            if (cached != null) {
                if (cur.ownerLoader == null || cached.hasAnyCoreClass()) {
                    this.h = cached;
                }
                return cached;
            }
            SymHandles built = new SymHandles(symbols, diag, loggedDiagKeys, cl);
            built.bindAll(cl);
            if (built.hasAnyCoreClass() || cur.ownerLoader == null) {
                this.h = built;
            }
            handlesByLoader.put(cl, built);
            if (this.lwjgl == null) {
                this.lwjgl = DefaultLwjgl2Backend.tryCreate(cl, diag, loggedDiagKeys);
            }
            return built;
        }
    }

    private void logOnce(String key, String message) {
        if (loggedDiagKeys.add(key)) {
            diag.info("MC17_SYM_INFO", message);
        }
    }

    private void reportInvokeError(String site, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        diag.warn("MC17_INVOKE_" + site, String.valueOf(t));
    }

    private void reportInvokeErrorOnce(String site, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        if (loggedDiagKeys.add("inv:" + site)) {
            diag.warn("MC17_INVOKE_" + site, String.valueOf(t));
        }
    }

    private Object readStaticObj(MethodHandle mh) {
        if (mh == null) {
            return null;
        }
        try {
            return mh.invoke();
        } catch (Throwable t) {
            reportInvokeErrorOnce("staticGet", t);
            return null;
        }
    }

    private Object readObjField(MethodHandle mh, Object target) {
        if (mh == null || target == null) {
            return null;
        }
        try {
            return mh.invoke(target);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldGetObj", t);
            return null;
        }
    }

    private int readIntField(MethodHandle mh, Object target, int fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).intValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldGetInt", t);
            return fallback;
        }
    }

    private float readFloatField(MethodHandle mh, Object target, float fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).floatValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldGetFloat", t);
            return fallback;
        }
    }

    private double readDoubleField(MethodHandle mh, Object target, double fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).doubleValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldGetDouble", t);
            return fallback;
        }
    }

    private boolean readBoolField(MethodHandle mh, Object target, boolean fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Boolean ? ((Boolean) v).booleanValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldGetBool", t);
            return fallback;
        }
    }

    private void writeObjField(MethodHandle mh, Object target, Object value) {
        if (mh == null || target == null) {
            return;
        }
        try {
            mh.invoke(target, value);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldSetObj", t);
        }
    }

    private void writeIntField(MethodHandle mh, Object target, int value) {
        if (mh == null || target == null) {
            return;
        }
        try {
            mh.invoke(target, value);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldSetInt", t);
        }
    }

    private void writeFloatField(MethodHandle mh, Object target, float value) {
        if (mh == null || target == null) {
            return;
        }
        try {
            mh.invoke(target, value);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldSetFloat", t);
        }
    }

    private void writeDoubleField(MethodHandle mh, Object target, double value) {
        if (mh == null || target == null) {
            return;
        }
        try {
            mh.invoke(target, value);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldSetDouble", t);
        }
    }

    private void writeBoolField(MethodHandle mh, Object target, boolean value) {
        if (mh == null || target == null) {
            return;
        }
        try {
            mh.invoke(target, value);
        } catch (Throwable t) {
            reportInvokeErrorOnce("fieldSetBool", t);
        }
    }

    private void invokeVoid0(MethodHandle mh, Object target, String site) {
        try {
            mh.invoke(target);
        } catch (Throwable t) {
            reportInvokeErrorOnce(site, t);
        }
    }

    private void invokeVoid1(MethodHandle mh, Object target, Object arg, String site) {
        try {
            mh.invoke(target, arg);
        } catch (Throwable t) {
            reportInvokeErrorOnce(site, t);
        }
    }

    private void invokeVoidFloat(MethodHandle mh, Object target, float arg, String site) {
        try {
            mh.invoke(target, arg);
        } catch (Throwable t) {
            reportInvokeErrorOnce(site, t);
        }
    }

    private Object invokeObj0(MethodHandle mh, Object target) {
        if (mh == null || target == null) {
            return null;
        }
        try {
            return mh.invoke(target);
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeObj0", t);
            return null;
        }
    }

    private Object invokeObj1(MethodHandle mh, Object target, Object arg) {
        if (mh == null || target == null) {
            return null;
        }
        try {
            return mh.invoke(target, arg);
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeObj1", t);
            return null;
        }
    }

    private Object invokeObjInt(MethodHandle mh, Object target, int arg) {
        if (mh == null || target == null) {
            return null;
        }
        try {
            return mh.invoke(target, arg);
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeObjInt", t);
            return null;
        }
    }

    private int invokeInt0(MethodHandle mh, Object target, int fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).intValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeInt0", t);
            return fallback;
        }
    }

    private long invokeLong0(MethodHandle mh, Object target, long fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).longValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeLong0", t);
            return fallback;
        }
    }

    private float invokeFloat0(MethodHandle mh, Object target, float fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).floatValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeFloat0", t);
            return fallback;
        }
    }

    private float invokeFloat1(MethodHandle mh, Object target, float arg, float fallback) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target, arg);
            return v instanceof Number ? ((Number) v).floatValue() : fallback;
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeFloat1", t);
            return fallback;
        }
    }

    private boolean invokeBool1(MethodHandle mh, Object target, Object arg) {
        if (mh == null || target == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(mh.invoke(target, arg));
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeBool1", t);
            return false;
        }
    }

    private boolean invokeBoolInt(MethodHandle mh, Object target, int arg) {
        if (mh == null || target == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(mh.invoke(target, arg));
        } catch (Throwable t) {
            reportInvokeErrorOnce("invokeBoolInt", t);
            return false;
        }
    }

    /** Normalizes a resource ID by prepending {@code "minecraft:"} when no namespace colon is present. */
    public static String normalizeResourceId(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        return id.indexOf(':') < 0 ? ("minecraft:" + id) : id;
    }

    /** Translates an LWJGL 2 DIK scan code to its GLFW key code, or {@code 0} if unmapped. */
    public static int lwjgl2ToGlfw(int dik) {
        return (dik >= 0 && dik < LWJGL2_TO_GLFW.length) ? LWJGL2_TO_GLFW[dik] : 0;
    }

    private static int[] unpackPosArg(Object pos) {
        if (pos instanceof int[]) {
            int[] p = (int[]) pos;
            if (p.length >= 3) {
                return p;
            }
        }
        return new int[] { 0, 0, 0 };
    }

    private static Object[] asObjectArray(Object v) {
        return (v instanceof Object[]) ? (Object[]) v : null;
    }

    private static List<?> asList(Object v) {
        return (v instanceof List<?>) ? (List<?>) v : null;
    }

    private static String trimNull(String s) {
        int z = s.indexOf('\0');
        return z >= 0 ? s.substring(0, z) : s;
    }

    private static boolean isMacOs() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    private static double lerp(double a, double b, float t) {
        return a + (b - a) * t;
    }

    private static float lerpF(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static double finiteOrZero(double v) {
        return Double.isFinite(v) ? v : 0.0d;
    }

    private static float finiteOrZeroF(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    /** Standard cofactor inversion for a 4x4 column-major matrix (pure Java 8, no JOML). */
    public static boolean invert4x4(float[] m, float[] out) {
        float[] inv = new float[16];
        inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14] - m[9] * m[6] * m[15]
            + m[9] * m[7] * m[14] + m[13] * m[6] * m[11] - m[13] * m[7] * m[10];
        inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14] + m[8] * m[6] * m[15]
            - m[8] * m[7] * m[14] - m[12] * m[6] * m[11] + m[12] * m[7] * m[10];
        inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13] - m[8] * m[5] * m[15]
            + m[8] * m[7] * m[13] + m[12] * m[5] * m[11] - m[12] * m[7] * m[9];
        inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13] + m[8] * m[5] * m[14]
            - m[8] * m[6] * m[13] - m[12] * m[5] * m[10] + m[12] * m[6] * m[9];
        inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14] + m[9] * m[2] * m[15]
            - m[9] * m[3] * m[14] - m[13] * m[2] * m[11] + m[13] * m[3] * m[10];
        inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14] - m[8] * m[2] * m[15]
            + m[8] * m[3] * m[14] + m[12] * m[2] * m[11] - m[12] * m[3] * m[10];
        inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13] + m[8] * m[1] * m[15]
            - m[8] * m[3] * m[13] - m[12] * m[1] * m[11] + m[12] * m[3] * m[9];
        inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13] - m[8] * m[1] * m[14]
            + m[8] * m[2] * m[13] + m[12] * m[1] * m[10] - m[12] * m[2] * m[9];
        inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14] - m[5] * m[2] * m[15]
            + m[5] * m[3] * m[14] + m[13] * m[2] * m[7] - m[13] * m[3] * m[6];
        inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14] + m[4] * m[2] * m[15]
            - m[4] * m[3] * m[14] - m[12] * m[2] * m[7] + m[12] * m[3] * m[6];
        inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13] - m[4] * m[1] * m[15]
            + m[4] * m[3] * m[13] + m[12] * m[1] * m[7] - m[12] * m[3] * m[5];
        inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13] + m[4] * m[1] * m[14]
            - m[4] * m[2] * m[13] - m[12] * m[1] * m[6] + m[12] * m[2] * m[5];
        inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10] + m[5] * m[2] * m[11]
            - m[5] * m[3] * m[10] - m[9] * m[2] * m[7] + m[9] * m[3] * m[6];
        inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10] - m[4] * m[2] * m[11]
            + m[4] * m[3] * m[10] + m[8] * m[2] * m[7] - m[8] * m[3] * m[6];
        inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9] + m[4] * m[1] * m[11]
            - m[4] * m[3] * m[9] - m[8] * m[1] * m[7] + m[8] * m[3] * m[5];
        inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9] - m[4] * m[1] * m[10]
            + m[4] * m[2] * m[9] + m[8] * m[1] * m[6] - m[8] * m[2] * m[5];
        float det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12];
        if (Math.abs(det) < 1e-12f || !Float.isFinite(det)) {
            return false;
        }
        float invDet = 1.0f / det;
        for (int i = 0; i < 16; i++) {
            out[i] = inv[i] * invDet;
        }
        return true;
    }

    private static int[] buildLwjgl2ToGlfw() {
        int[] t = new int[256];
        t[0x01] = 256;
        t[0x02] = 49; t[0x03] = 50; t[0x04] = 51; t[0x05] = 52; t[0x06] = 53;
        t[0x07] = 54; t[0x08] = 55; t[0x09] = 56; t[0x0A] = 57; t[0x0B] = 48;
        t[0x0C] = 45; t[0x0D] = 61; t[0x0E] = 259; t[0x0F] = 258;
        t[0x10] = 81; t[0x11] = 87; t[0x12] = 69; t[0x13] = 82; t[0x14] = 84;
        t[0x15] = 89; t[0x16] = 85; t[0x17] = 73; t[0x18] = 79; t[0x19] = 80;
        t[0x1A] = 91; t[0x1B] = 93; t[0x1C] = 257; t[0x1D] = 341;
        t[0x1E] = 65; t[0x1F] = 83; t[0x20] = 68; t[0x21] = 70; t[0x22] = 71;
        t[0x23] = 72; t[0x24] = 74; t[0x25] = 75; t[0x26] = 76;
        t[0x27] = 59; t[0x28] = 39; t[0x29] = 96; t[0x2A] = 340; t[0x2B] = 92;
        t[0x2C] = 90; t[0x2D] = 88; t[0x2E] = 67; t[0x2F] = 86; t[0x30] = 66;
        t[0x31] = 78; t[0x32] = 77;
        t[0x33] = 44; t[0x34] = 46; t[0x35] = 47; t[0x36] = 344;
        t[0x38] = 342; t[0x39] = 32; t[0x3A] = 280;
        t[0x3B] = 290; t[0x3C] = 291; t[0x3D] = 292; t[0x3E] = 293; t[0x3F] = 294;
        t[0x40] = 295; t[0x41] = 296; t[0x42] = 297; t[0x43] = 298; t[0x44] = 299;
        t[0x57] = 300; t[0x58] = 301;
        t[0x9C] = 335; t[0x9D] = 345; t[0xB8] = 346;
        t[0xC7] = 268; t[0xC8] = 265; t[0xC9] = 266;
        t[0xCB] = 263; t[0xCD] = 262;
        t[0xCF] = 269; t[0xD0] = 264; t[0xD1] = 267;
        t[0xD2] = 260; t[0xD3] = 261;
        t[0xDB] = 343; t[0xDC] = 347;
        return t;
    }

    private static Class<?> defineClass(ClassLoader parent, final String binaryName, final byte[] bytes) {
        return new ClassLoader(parent) {
            Class<?> define() {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }.define();
    }

    // -----------------------------------------------------------------------
    // SymbolTable-driven MethodHandle table (zero hardcoded obfuscated names)
    // -----------------------------------------------------------------------

    private static final class SymHandles {
        private final SymbolTable symbols;
        private final HostDiagRing diag;
        private final Set<String> logged;
        final ClassLoader ownerLoader;
        final MethodHandles.Lookup lookup = MethodHandles.lookup();

        Class<?> clsBlock, clsItemBlock, clsItemStack, clsMaterial, clsArmorMaterial;
        Class<?> clsEntity, clsEntityLiving, clsEntityRenderer, clsPotion, clsTileEntity, clsIInventory, clsISidedInventory, clsISaveHandler;
        Class<?> clsIResourcePack, clsReloadListener, clsResourceLocation, clsMetadataSerializer;
        Object matRock, matGlass, matWater, matLava, tabBlock, tabMisc, tabTools, tabCombat;

        MethodHandle mcDisplayWidth, mcDisplayHeight, mcTheWorld, mcThePlayer, mcRenderViewEntity;
        MethodHandle mcCurrentScreen, mcEntityRenderer, mcRenderGlobal, mcGameSettings, mcTimer, mcFramebuffer;
        MethodHandle mcInGameHasFocus, mcTextureMapBlocks, mcDefaultResourcePacks, mcResourceManager;
        MethodHandle mcShutdown, mcSetFocus, mcSetNoFocus, mcDisplayScreen, mcDisplayInGameMenu, mcClickMouse, mcRightClick;
        MethodHandle guiKeyTyped, guiDoesPause;
        MethodHandle mcGetIntegratedServer, mcGetMinecraft, mcTheMinecraft;
        MethodHandle rgMarkRangeForUpdate, rmReloadResourcePack, rmRegisterReloadListener;
        MethodHandle resLocGetDomain, resLocGetPath, absPackReadMetadata;
        String packMtdGetInputStream, packMtdResourceExists, packMtdGetResourceDomains;
        String packMtdGetPackMetadata, packMtdGetPackImage, packMtdGetPackName;

        MethodHandle timerPartialTick;
        MethodHandle fboWidth, fboHeight, fboUseDepth, fboId, fboColor, fboDepth;
        MethodHandle erFogRGet, erFogGGet, erFogBGet, erFogRSet, erFogGSet, erFogBSet, erLightmapTexture;
        MethodHandle erGetNightVisionBrightness;
        MethodHandle texGetGlId, texGlIdField;

        MethodHandle optPauseSet, optFov, optGuiScale, optRenderDistance, optGamma, optKeyInventory, optHideGui, optHideGuiSet;
        final MethodHandle[] botKeyGetters = new MethodHandle[BOT_KEY_FIELDS.length];
        MethodHandle kbPressedSet, kbUnpressAll, kbSetState, kbOnTick, kbGetKeyCode;

        MethodHandle blockRegistryGet, itemRegistryGet;
        MethodHandle regAddObject, regGetObject, regGetObjectById, regContainsKey, regContainsId, regGetNameForObject;
        MethodHandle regUnderlyingIntMap, objIntObjectList, itemBlockBlockField;

        MethodHandle blkSetHardness, blkSetResistance, blkSetLightLevel, blkSetLightOpacity;
        MethodHandle blkOpaqueSet, blkIsBlockContainerSet;
        MethodHandle blkSetBlockName, blkSetTexName, blkSetBounds, blkSetCreativeTab;
        MethodHandle itemSetMaxStack, itemSetMaxDamage, itemSetUnlocName, itemSetTexName, itemSetCreativeTab;

        MethodHandle stackSize, stackSizeSet, stackItemField, stackGetItem;
        MethodHandle stackDamageGet, stackDamageSet, stackTagGet, stackTagSet;
        MethodHandle stackGetMaxStackSize, stackCtorItemInt, stackCtorItemIntInt;

        MethodHandle worldProvider, providerDimId, providerHasNoSky, worldIsRemote;
        MethodHandle worldGetBlock, worldSetBlock, worldGetTime, worldGetRain, worldGetThunder, worldLastLightningBolt;
        MethodHandle worldGetCelestialAngleRad, worldGetCelestialAngle;
        MethodHandle worldGetSkyColor, worldGetFogColor;
        MethodHandle vec3X, vec3Y, vec3Z;
        MethodHandle worldGetTileEntity, worldGetChunkFromChunkCoords, worldGetEntityById, worldLoadedEntityList;
        MethodHandle worldGetSaveHandler, worldSaveHandlerField, saveHandlerGetWorldDir;
        MethodHandle chunkWorldObj, chunkX, chunkZ, chunkGetStorageArrays, chunkStorageArrays;
        MethodHandle chunkGetBiomeArray, chunkBiomeArray;
        MethodHandle ebsIsEmpty, ebsGetYLocation, ebsYBase, ebsGetLsb, ebsLsb;
        MethodHandle ebsGetMsb, ebsMsb, ebsGetMeta, ebsMeta;
        MethodHandle ebsGetSkyLight, ebsSkyLight, ebsGetBlockLight, ebsBlockLight;
        MethodHandle nibbleData;
        MethodHandle teAddMapping, teWorldObj, teXCoord, teYCoord, teZCoord, teMarkDirty;
        MethodHandle invGetSize, invGetSlot, invSetSlot, invMarkDirty;
        MethodHandle sidedGetSlots;

        MethodHandle srvInitiateShutdown, srvWorldForDim, srvWorldServers, srvGetCommandManager, srvGetConfigManager, srvAnvilFile;
        MethodHandle scmPlayerList, scmTransferDim, cmdExecute;

        MethodHandle entWorldObj, entPrevX, entPrevY, entPrevZ, entPosX, entPosY, entPosZ;
        MethodHandle entPrevXSet, entPrevYSet, entPrevZSet, entPosXSet, entPosYSet, entPosZSet;
        MethodHandle entMotionXSet, entMotionYSet, entMotionZSet;
        MethodHandle entYaw, entPitch, entPrevYaw, entPrevPitch;
        MethodHandle entYawSet, entPitchSet, entPrevYawSet, entPrevPitchSet;
        MethodHandle entGetEntityId, entIsSneaking, entGetUniqueId, entIsInsideMaterial;
        MethodHandle entBoundingBox, entIgnoreFrustumCheck;
        MethodHandle aabbMinX, aabbMinY, aabbMinZ, aabbMaxX, aabbMaxY, aabbMaxZ;
        MethodHandle livingGetHealth, livingSetYawHead, livingGetHeldItem;
        MethodHandle potionNightVisionGet, potionTypesGet, potionIdField;
        MethodHandle livingIsPotionActive, livingGetActivePotionEffect, livingAddPotionEffect, livingRemovePotionEffect;
        MethodHandle potionEffectGetDuration, potionEffectCtor4, potionEffectCtor3;
        MethodHandle playerInventory, playerCapabilities, playerGetEquipped, playerGetFoodStats;
        MethodHandle playerGetGameProfile, playerGetName, playerDropItem;
        MethodHandle playerInvContainer, playerOpenContainer, containerDetectChanges, containerCanInteractWith;
        MethodHandle c17GetChannel, c17GetData, s3fGetChannel, s3fGetData;
        MethodHandle damageSourceGetEntity, enchantHelperGetLevel;
        MethodHandle profileGetId, profileGetName;
        MethodHandle mpNetHandler, mpSetPosAndUpdate, mpItemInWorldManager, mpSendContainer, mpUpdateHeldItem;
        MethodHandle iiwmTheWorld, iiwmThisPlayerMP, iiwmGetGameType, iiwmIsCreative, gameTypeGetId, netPlayerEntity, netSetPlayerLoc, netSendPacket, s3fCustomPayloadCtor;
        MethodHandle clientPlayerSendChat, playerSpAddChat, chatTextCtor, foodGetLevel;
        MethodHandle invMain, invArmor, invCurrentItem, invCurrentItemSet, invCarried, invCarriedSet, invGetCurrentItem;
        MethodHandle invChangedSet;
        MethodHandle capIsFlyingSet, capAllowFlyingSet, capSetFlySpeed, capIsCreativeMode, guiSetClipboard;

        MethodHandle nbtWriteDataOut, nbtReadDataIn, nbtTrackerCtor, nbtTrackerInfinite;
        Class<?> clsShapedRecipes, clsShapelessRecipes;
        MethodHandle craftGetInstance, craftGetRecipeList, shapedRecipeCtor, shapelessRecipeCtor;
        MethodHandle shapedRecipeWidth, shapedRecipeHeight, shapedRecipeItems, shapelessRecipeItems;
        MethodHandle furnaceSmelting, furnaceAddSmelting;
        MethodHandle glGetFloat, glClearColor;

        SymHandles(SymbolTable symbols, HostDiagRing diag, Set<String> logged, ClassLoader ownerLoader) {
            this.symbols = symbols;
            this.diag = diag;
            this.logged = logged;
            this.ownerLoader = ownerLoader;
        }

        boolean hasAnyCoreClass() {
            return clsBlock != null || clsItemStack != null || clsTileEntity != null
                || clsIResourcePack != null || mcDisplayWidth != null || srvWorldForDim != null
                || worldGetBlock != null || chunkX != null;
        }

        void bindAll(ClassLoader cl) {
            ProxyBlockFactory.BlockSymbols bsyms = ProxyBlockFactory.BlockSymbols.forVersion(HostAbi.MC_1_7_10, symbols);
            ProxyItemFactory.ItemSymbols isyms = ProxyItemFactory.ItemSymbols.forVersion(HostAbi.MC_1_7_10, symbols);
            clsBlock = loadMappedClass(cl, MC_BLOCK, false);
            clsItemBlock = loadMappedClass(cl, MC_ITEM_BLOCK, false);
            clsItemStack = loadMappedClass(cl, MC_ITEM_STACK, false);
            clsMaterial = loadMappedClass(cl, MC_MATERIAL, false);
            clsArmorMaterial = loadMappedOrFallbackClass(cl, MC_ITEM_ARMOR_MATERIAL, isyms.armorMaterial17);
            clsEntity = loadMappedClass(cl, MC_ENTITY, false);
            clsEntityLiving = loadMappedClass(cl, MC_ENTITY_LIVING, false);
            clsEntityRenderer = loadMappedClass(cl, MC_ENTITY_RENDERER, false);
            clsPotion = loadMappedClass(cl, MC_POTION, false);
            clsTileEntity = loadMappedClass(cl, MC_TILE_ENTITY, false);
            clsIInventory = loadMappedClass(cl, MC_IINVENTORY, false);
            clsISidedInventory = loadMappedOrFallbackClass(cl, MC_ISIDED_INVENTORY, bsyms.sidedInventory17);
            clsISaveHandler = loadMappedClass(cl, MC_SAVE_HANDLER, false);
            clsIResourcePack = loadMappedClass(cl, MC_IRESOURCE_PACK, false);
            clsReloadListener = loadMappedClass(cl, MC_IRESOURCE_MANAGER_RELOAD_LISTENER, false);
            clsResourceLocation = loadMappedClass(cl, MC_RESOURCE_LOCATION, false);
            clsMetadataSerializer = loadMappedClass(cl, MC_IMETADATA_SERIALIZER, false);
            matRock = readStaticMapped(cl, MC_MATERIAL, "rock");
            matGlass = readStaticMapped(cl, MC_MATERIAL, "glass");
            matWater = readStaticMapped(cl, MC_MATERIAL, "water");
            matLava = readStaticMapped(cl, MC_MATERIAL, "lava");
            tabBlock = readStaticMapped(cl, MC_CREATIVE_TABS, "tabBlock");
            tabMisc = readStaticMapped(cl, MC_CREATIVE_TABS, "tabMisc");
            tabTools = readStaticMapped(cl, MC_CREATIVE_TABS, "tabTools");
            tabCombat = readStaticMapped(cl, MC_CREATIVE_TABS, "tabCombat");

            mcDisplayWidth = fieldGet(cl, MC_MINECRAFT, "displayWidth", false);
            mcDisplayHeight = fieldGet(cl, MC_MINECRAFT, "displayHeight", false);
            mcTheWorld = fieldGet(cl, MC_MINECRAFT, "theWorld", false);
            mcThePlayer = fieldGet(cl, MC_MINECRAFT, "thePlayer", false);
            mcRenderViewEntity = fieldGet(cl, MC_MINECRAFT, "renderViewEntity", false);
            mcCurrentScreen = fieldGet(cl, MC_MINECRAFT, "currentScreen", false);
            mcEntityRenderer = fieldGet(cl, MC_MINECRAFT, "entityRenderer", false);
            mcRenderGlobal = fieldGet(cl, MC_MINECRAFT, "renderGlobal", false);
            mcGameSettings = fieldGet(cl, MC_MINECRAFT, "gameSettings", false);
            mcTimer = fieldGet(cl, MC_MINECRAFT, "timer", false);
            mcFramebuffer = fieldGet(cl, MC_MINECRAFT, "framebufferMc", false);
            mcInGameHasFocus = fieldGet(cl, MC_MINECRAFT, "inGameHasFocus", false);
            mcTextureMapBlocks = fieldGet(cl, MC_MINECRAFT, "textureMapBlocks", false);
            mcDefaultResourcePacks = fieldGet(cl, MC_MINECRAFT, "defaultResourcePacks", false);
            mcResourceManager = fieldGet(cl, MC_MINECRAFT, "mcResourceManager", false);
            mcTheMinecraft = fieldGet(cl, MC_MINECRAFT, "theMinecraft", true);

            mcShutdown = method(cl, MC_MINECRAFT, "shutdown", "()V", false);
            mcSetFocus = method(cl, MC_MINECRAFT, "setIngameFocus", "()V", false);
            mcSetNoFocus = method(cl, MC_MINECRAFT, "setIngameNotInFocus", "()V", false);
            mcDisplayScreen = method(cl, MC_MINECRAFT, "displayGuiScreen", "(L" + MC_GUI_SCREEN + ";)V", false);
            mcDisplayInGameMenu = method(cl, MC_MINECRAFT, "displayInGameMenu", "()V", false);
            guiKeyTyped = method(cl, MC_GUI_SCREEN, "keyTyped", "(CI)V", false);
            guiDoesPause = method(cl, MC_GUI_SCREEN, "doesGuiPauseGame", "()Z", false);
            mcClickMouse = method(cl, MC_MINECRAFT, "func_147116_af", "()V", false);
            mcRightClick = method(cl, MC_MINECRAFT, "func_147121_ag", "()V", false);
            mcGetIntegratedServer = method(
                cl, MC_MINECRAFT, "getIntegratedServer",
                "()Lnet/minecraft/server/integrated/IntegratedServer;", false);
            mcGetMinecraft = method(cl, MC_MINECRAFT, "getMinecraft", "()L" + MC_MINECRAFT + ";", true);
            rgMarkRangeForUpdate = method(cl, MC_RENDER_GLOBAL, "markBlockRangeForRenderUpdate", "(IIIIII)V", false);
            rmReloadResourcePack = method(
                cl, MC_SIMPLE_RELOADABLE_RESOURCE_MANAGER, "reloadResourcePack",
                "(L" + MC_IRESOURCE_PACK + ";)V", false);
            rmRegisterReloadListener = method(
                cl, MC_SIMPLE_RELOADABLE_RESOURCE_MANAGER, "registerReloadListener",
                "(L" + MC_IRESOURCE_MANAGER_RELOAD_LISTENER + ";)V", false);
            resLocGetDomain = method(cl, MC_RESOURCE_LOCATION, "getResourceDomain", "()Ljava/lang/String;", false);
            resLocGetPath = method(cl, MC_RESOURCE_LOCATION, "getResourcePath", "()Ljava/lang/String;", false);
            absPackReadMetadata = method(
                cl, MC_ABSTRACT_RESOURCE_PACK, "readMetadata",
                "(L" + MC_IMETADATA_SERIALIZER + ";Ljava/io/InputStream;Ljava/lang/String;)L" + MC_IMETADATA_SECTION + ";",
                true);
            packMtdGetInputStream = mappedMethodName(
                MC_IRESOURCE_PACK, "getInputStream", "(L" + MC_RESOURCE_LOCATION + ";)Ljava/io/InputStream;");
            packMtdResourceExists = mappedMethodName(
                MC_IRESOURCE_PACK, "resourceExists", "(L" + MC_RESOURCE_LOCATION + ";)Z");
            packMtdGetResourceDomains = mappedMethodName(MC_IRESOURCE_PACK, "getResourceDomains", "()Ljava/util/Set;");
            packMtdGetPackMetadata = mappedMethodName(
                MC_IRESOURCE_PACK, "getPackMetadata",
                "(L" + MC_IMETADATA_SERIALIZER + ";Ljava/lang/String;)L" + MC_IMETADATA_SECTION + ";");
            packMtdGetPackImage = mappedMethodName(
                MC_IRESOURCE_PACK, "getPackImage", "()Ljava/awt/image/BufferedImage;");
            packMtdGetPackName = mappedMethodName(MC_IRESOURCE_PACK, "getPackName", "()Ljava/lang/String;");

            timerPartialTick = fieldGet(cl, MC_TIMER, "renderPartialTicks", false);
            fboWidth = fieldGet(cl, MC_FRAMEBUFFER, "framebufferWidth", false);
            fboHeight = fieldGet(cl, MC_FRAMEBUFFER, "framebufferHeight", false);
            fboUseDepth = fieldGet(cl, MC_FRAMEBUFFER, "useDepth", false);
            fboId = fieldGet(cl, MC_FRAMEBUFFER, "framebufferObject", false);
            fboColor = fieldGet(cl, MC_FRAMEBUFFER, "framebufferTexture", false);
            fboDepth = fieldGet(cl, MC_FRAMEBUFFER, "depthBuffer", false);

            erFogRGet = fieldGet(cl, MC_ENTITY_RENDERER, "fogColorRed", false);
            erFogGGet = fieldGet(cl, MC_ENTITY_RENDERER, "fogColorGreen", false);
            erFogBGet = fieldGet(cl, MC_ENTITY_RENDERER, "fogColorBlue", false);
            erFogRSet = fieldSet(cl, MC_ENTITY_RENDERER, "fogColorRed", false);
            erFogGSet = fieldSet(cl, MC_ENTITY_RENDERER, "fogColorGreen", false);
            erFogBSet = fieldSet(cl, MC_ENTITY_RENDERER, "fogColorBlue", false);
            erLightmapTexture = fieldGet(cl, MC_ENTITY_RENDERER, "lightmapTexture", false);
            erGetNightVisionBrightness = method(
                cl, MC_ENTITY_RENDERER, "getNightVisionBrightness",
                "(L" + MC_ENTITY_PLAYER + ";F)F", false);

            texGetGlId = firstNonNull(
                method(cl, MC_ABSTRACT_TEXTURE, "getGlTextureId", "()I", false),
                method(cl, MC_ITEXTURE_OBJECT, "getGlTextureId", "()I", false),
                method(cl, MC_TEXTURE_MAP, "getGlTextureId", "()I", false));
            texGlIdField = firstNonNull(
                fieldGet(cl, MC_ABSTRACT_TEXTURE, "glTextureId", false),
                fieldGet(cl, MC_DYNAMIC_TEXTURE, "glTextureId", false),
                fieldGet(cl, MC_TEXTURE_MAP, "glTextureId", false));

            optPauseSet = fieldSet(cl, MC_GAME_SETTINGS, "pauseOnLostFocus", false);
            optFov = fieldGet(cl, MC_GAME_SETTINGS, "fovSetting", false);
            optGuiScale = fieldGet(cl, MC_GAME_SETTINGS, "guiScale", false);
            optRenderDistance = fieldGet(cl, MC_GAME_SETTINGS, "renderDistanceChunks", false);
            optGamma = fieldGet(cl, MC_GAME_SETTINGS, "gammaSetting", false);
            optKeyInventory = fieldGet(cl, MC_GAME_SETTINGS, "keyBindInventory", false);
            MethodHandle hg = fieldGet(cl, MC_GAME_SETTINGS, "hideGUI", false);
            optHideGui = hg != null ? hg : fieldGet(cl, MC_GAME_SETTINGS, "hideGui", false);
            MethodHandle hgs = fieldSet(cl, MC_GAME_SETTINGS, "hideGUI", false);
            optHideGuiSet = hgs != null ? hgs : fieldSet(cl, MC_GAME_SETTINGS, "hideGui", false);
            for (int i = 0; i < BOT_KEY_FIELDS.length; i++) {
                botKeyGetters[i] = fieldGet(cl, MC_GAME_SETTINGS, BOT_KEY_FIELDS[i], false);
            }
            kbPressedSet = fieldSet(cl, MC_KEY_BINDING, "pressed", false);
            kbUnpressAll = method(cl, MC_KEY_BINDING, "unPressAllKeys", "()V", true);
            kbSetState = method(cl, MC_KEY_BINDING, "setKeyBindState", "(IZ)V", true);
            kbOnTick = method(cl, MC_KEY_BINDING, "onTick", "(I)V", true);
            kbGetKeyCode = method(cl, MC_KEY_BINDING, "getKeyCode", "()I", false);

            blockRegistryGet = fieldGet(cl, MC_BLOCK, "blockRegistry", true);
            itemRegistryGet = fieldGet(cl, MC_ITEM, "itemRegistry", true);
            regAddObject = method(cl, MC_REGISTRY_NAMESPACED, "addObject", "(ILjava/lang/String;Ljava/lang/Object;)V", false);
            regGetObject = method(cl, MC_REGISTRY_NAMESPACED, "getObject", "(Ljava/lang/String;)Ljava/lang/Object;", false);
            regGetObjectById = method(cl, MC_REGISTRY_NAMESPACED, "getObjectById", "(I)Ljava/lang/Object;", false);
            regContainsKey = method(cl, MC_REGISTRY_NAMESPACED, "containsKey", "(Ljava/lang/String;)Z", false);
            regContainsId = method(cl, MC_REGISTRY_NAMESPACED, "containsId", "(I)Z", false);
            regGetNameForObject = method(cl, MC_REGISTRY_NAMESPACED, "getNameForObject", "(Ljava/lang/Object;)Ljava/lang/String;", false);
            regUnderlyingIntMap = fieldGet(cl, MC_REGISTRY_NAMESPACED, "underlyingIntegerMap", false);
            objIntObjectList = fieldGet(cl, MC_OBJECT_INT_MAP, "objectList", false);
            itemBlockBlockField = fieldGet(cl, MC_ITEM_BLOCK, "field_150939_a", false);

            blkSetHardness = method(cl, MC_BLOCK, "setHardness", "(F)L" + MC_BLOCK + ";", false);
            blkSetResistance = method(cl, MC_BLOCK, "setResistance", "(F)L" + MC_BLOCK + ";", false);
            blkSetLightLevel = method(cl, MC_BLOCK, "setLightLevel", "(F)L" + MC_BLOCK + ";", false);
            blkSetLightOpacity = method(cl, MC_BLOCK, "setLightOpacity", "(I)L" + MC_BLOCK + ";", false);
            if (blkSetLightOpacity == null && clsBlock != null) {
                blkSetLightOpacity = findUniqueMethodBySig(clsBlock, false, clsBlock, int.class);
            }
            blkOpaqueSet = fieldSet(cl, MC_BLOCK, "opaque", false);
            blkIsBlockContainerSet = fieldSet(cl, MC_BLOCK, "isBlockContainer", false);
            blkSetBlockName = method(cl, MC_BLOCK, "setBlockName", "(Ljava/lang/String;)L" + MC_BLOCK + ";", false);
            blkSetTexName = method(cl, MC_BLOCK, "setBlockTextureName", "(Ljava/lang/String;)L" + MC_BLOCK + ";", false);
            blkSetBounds = method(cl, MC_BLOCK, "setBlockBounds", "(FFFFFF)V", false);
            blkSetCreativeTab = method(cl, MC_BLOCK, "setCreativeTab", "(L" + MC_CREATIVE_TABS + ";)L" + MC_BLOCK + ";", false);

            itemSetMaxStack = method(cl, MC_ITEM, "setMaxStackSize", "(I)L" + MC_ITEM + ";", false);
            itemSetMaxDamage = method(cl, MC_ITEM, "setMaxDamage", "(I)L" + MC_ITEM + ";", false);
            itemSetUnlocName = method(cl, MC_ITEM, "setUnlocalizedName", "(Ljava/lang/String;)L" + MC_ITEM + ";", false);
            itemSetTexName = method(cl, MC_ITEM, "setTextureName", "(Ljava/lang/String;)L" + MC_ITEM + ";", false);
            itemSetCreativeTab = method(cl, MC_ITEM, "setCreativeTab", "(L" + MC_CREATIVE_TABS + ";)L" + MC_ITEM + ";", false);

            stackSize = fieldGet(cl, MC_ITEM_STACK, "stackSize", false);
            stackSizeSet = fieldSet(cl, MC_ITEM_STACK, "stackSize", false);
            stackItemField = fieldGet(cl, MC_ITEM_STACK, "field_151002_e", false);
            stackGetItem = method(cl, MC_ITEM_STACK, "getItem", "()L" + MC_ITEM + ";", false);
            stackDamageGet = fieldGet(cl, MC_ITEM_STACK, "itemDamage", false);
            stackDamageSet = fieldSet(cl, MC_ITEM_STACK, "itemDamage", false);
            stackTagGet = fieldGet(cl, MC_ITEM_STACK, "stackTagCompound", false);
            stackTagSet = fieldSet(cl, MC_ITEM_STACK, "stackTagCompound", false);
            stackGetMaxStackSize = method(cl, MC_ITEM_STACK, "getMaxStackSize", "()I", false);
            stackCtorItemIntInt = ctor(cl, MC_ITEM_STACK, "(L" + MC_ITEM + ";II)V");
            stackCtorItemInt = ctor(cl, MC_ITEM_STACK, "(L" + MC_ITEM + ";I)V");

            worldProvider = fieldGet(cl, MC_WORLD, "provider", false);
            providerDimId = fieldGet(cl, MC_WORLD_PROVIDER, "dimensionId", false);
            providerHasNoSky = fieldGet(cl, MC_WORLD_PROVIDER, "hasNoSky", false);
            worldIsRemote = fieldGet(cl, MC_WORLD, "isRemote", false);
            worldGetBlock = method(cl, MC_WORLD, "getBlock", "(III)L" + MC_BLOCK + ";", false);
            worldSetBlock = method(cl, MC_WORLD, "setBlock", "(IIIL" + MC_BLOCK + ";II)Z", false);
            worldGetTime = method(cl, MC_WORLD, "getWorldTime", "()J", false);
            worldGetRain = method(cl, MC_WORLD, "getRainStrength", "(F)F", false);
            worldGetThunder = method(cl, MC_WORLD, "getWeightedThunderStrength", "(F)F", false);
            worldLastLightningBolt = fieldGet(cl, MC_WORLD, "lastLightningBolt", false);
            worldGetCelestialAngleRad = method(cl, MC_WORLD, "getCelestialAngleRadians", "(F)F", false);
            worldGetCelestialAngle = method(cl, MC_WORLD, "getCelestialAngle", "(F)F", false);
            worldGetSkyColor = method(cl, MC_WORLD, "getSkyColor", "(L" + MC_ENTITY + ";F)L" + MC_VEC3 + ";", false);
            worldGetFogColor = method(cl, MC_WORLD, "getFogColor", "(F)L" + MC_VEC3 + ";", false);
            vec3X = fieldGet(cl, MC_VEC3, "xCoord", false);
            vec3Y = fieldGet(cl, MC_VEC3, "yCoord", false);
            vec3Z = fieldGet(cl, MC_VEC3, "zCoord", false);
            worldGetTileEntity = method(cl, MC_WORLD, "getTileEntity", "(III)L" + MC_TILE_ENTITY + ";", false);
            worldGetChunkFromChunkCoords = method(
                cl, MC_WORLD, "getChunkFromChunkCoords", "(II)L" + MC_CHUNK + ";", false);
            worldGetSaveHandler = method(cl, MC_WORLD, "getSaveHandler", "()L" + MC_SAVE_HANDLER + ";", false);
            worldSaveHandlerField = fieldGet(cl, MC_WORLD, "saveHandler", false);
            saveHandlerGetWorldDir = method(cl, MC_SAVE_HANDLER, "getWorldDirectory", "()Ljava/io/File;", false);

            chunkWorldObj = fieldGet(cl, MC_CHUNK, "worldObj", false);
            chunkX = fieldGet(cl, MC_CHUNK, "xPosition", false);
            chunkZ = fieldGet(cl, MC_CHUNK, "zPosition", false);
            chunkGetStorageArrays = method(
                cl, MC_CHUNK, "getBlockStorageArray", "()[L" + MC_EXTENDED_BLOCK_STORAGE + ";", false);
            chunkStorageArrays = fieldGet(cl, MC_CHUNK, "storageArrays", false);
            chunkGetBiomeArray = method(cl, MC_CHUNK, "getBiomeArray", "()[B", false);
            chunkBiomeArray = fieldGet(cl, MC_CHUNK, "blockBiomeArray", false);

            ebsIsEmpty = method(cl, MC_EXTENDED_BLOCK_STORAGE, "isEmpty", "()Z", false);
            ebsGetYLocation = method(cl, MC_EXTENDED_BLOCK_STORAGE, "getYLocation", "()I", false);
            ebsYBase = fieldGet(cl, MC_EXTENDED_BLOCK_STORAGE, "yBase", false);
            ebsGetLsb = method(cl, MC_EXTENDED_BLOCK_STORAGE, "getBlockLSBArray", "()[B", false);
            ebsLsb = fieldGet(cl, MC_EXTENDED_BLOCK_STORAGE, "blockLSBArray", false);
            ebsGetMsb = method(
                cl, MC_EXTENDED_BLOCK_STORAGE, "getBlockMSBArray", "()L" + MC_NIBBLE_ARRAY + ";", false);
            ebsMsb = fieldGet(cl, MC_EXTENDED_BLOCK_STORAGE, "blockMSBArray", false);
            ebsGetMeta = method(
                cl, MC_EXTENDED_BLOCK_STORAGE, "getMetadataArray", "()L" + MC_NIBBLE_ARRAY + ";", false);
            ebsMeta = fieldGet(cl, MC_EXTENDED_BLOCK_STORAGE, "blockMetadataArray", false);
            ebsGetSkyLight = method(
                cl, MC_EXTENDED_BLOCK_STORAGE, "getSkylightArray", "()L" + MC_NIBBLE_ARRAY + ";", false);
            ebsSkyLight = fieldGet(cl, MC_EXTENDED_BLOCK_STORAGE, "skylightArray", false);
            ebsGetBlockLight = method(
                cl, MC_EXTENDED_BLOCK_STORAGE, "getBlocklightArray", "()L" + MC_NIBBLE_ARRAY + ";", false);
            ebsBlockLight = fieldGet(cl, MC_EXTENDED_BLOCK_STORAGE, "blocklightArray", false);
            nibbleData = fieldGet(cl, MC_NIBBLE_ARRAY, "data", false);

            teAddMapping = firstNonNull(
                method(cl, MC_TILE_ENTITY, "addMapping", "(Ljava/lang/Class;Ljava/lang/String;)V", true),
                method(cl, MC_TILE_ENTITY, "func_145826_a", "(Ljava/lang/Class;Ljava/lang/String;)V", true),
                null);
            if (teAddMapping == null && clsTileEntity != null) {
                teAddMapping = findUniqueMethodBySig(clsTileEntity, true, void.class, Class.class, String.class);
            }
            teWorldObj = fieldGet(cl, MC_TILE_ENTITY, "worldObj", false);
            teXCoord = fieldGet(cl, MC_TILE_ENTITY, "xCoord", false);
            teYCoord = fieldGet(cl, MC_TILE_ENTITY, "yCoord", false);
            teZCoord = fieldGet(cl, MC_TILE_ENTITY, "zCoord", false);
            teMarkDirty = method(cl, MC_TILE_ENTITY, "markDirty", "()V", false);
            if (teMarkDirty == null && clsTileEntity != null) {
                teMarkDirty = unreflectNamedMethod(clsTileEntity, bsyms.mInvMarkDirty17, false);
            }

            invGetSize = method(cl, MC_IINVENTORY, "getSizeInventory", "()I", false);
            if (invGetSize == null && clsIInventory != null) {
                invGetSize = unreflectNamedMethod(clsIInventory, bsyms.mInvSize17, false);
            }
            invGetSlot = method(cl, MC_IINVENTORY, "getStackInSlot", "(I)L" + MC_ITEM_STACK + ";", false);
            if (invGetSlot == null && clsIInventory != null) {
                invGetSlot = unreflectNamedMethod(clsIInventory, bsyms.mInvGet17, false, int.class);
            }
            invSetSlot = method(cl, MC_IINVENTORY, "setInventorySlotContents", "(IL" + MC_ITEM_STACK + ";)V", false);
            if (invSetSlot == null && clsIInventory != null && clsItemStack != null) {
                invSetSlot = unreflectNamedMethod(clsIInventory, bsyms.mInvSet17, false, int.class, clsItemStack);
            }
            invMarkDirty = method(cl, MC_IINVENTORY, "markDirty", "()V", false);
            if (invMarkDirty == null && clsIInventory != null) {
                invMarkDirty = unreflectNamedMethod(clsIInventory, bsyms.mInvMarkDirty17, false);
            }
            sidedGetSlots = method(cl, MC_ISIDED_INVENTORY, "getAccessibleSlotsFromSide", "(I)[I", false);
            if (sidedGetSlots == null && clsISidedInventory != null) {
                sidedGetSlots = unreflectNamedMethod(clsISidedInventory, bsyms.mSidedSlots17, false, int.class);
            }

            srvInitiateShutdown = method(cl, MC_MINECRAFT_SERVER, "initiateShutdown", "()V", false);
            srvWorldForDim = method(cl, MC_MINECRAFT_SERVER, "worldServerForDimension", "(I)L" + MC_WORLD_SERVER + ";", false);
            srvWorldServers = fieldGet(cl, MC_MINECRAFT_SERVER, "worldServers", false);
            worldGetEntityById = method(cl, MC_WORLD, "getEntityByID", "(I)L" + MC_ENTITY + ";", false);
            worldLoadedEntityList = fieldGet(cl, MC_WORLD, "loadedEntityList", false);
            srvGetCommandManager = method(cl, MC_MINECRAFT_SERVER, "getCommandManager", "()L" + MC_CMD_MANAGER + ";", false);
            srvGetConfigManager = method(cl, MC_MINECRAFT_SERVER, "getConfigurationManager", "()L" + MC_SCM + ";", false);
            srvAnvilFile = fieldGet(cl, MC_MINECRAFT_SERVER, "anvilFile", false);
            scmPlayerList = fieldGet(cl, MC_SCM, "playerEntityList", false);
            scmTransferDim = method(cl, MC_SCM, "transferPlayerToDimension", "(L" + MC_ENTITY_PLAYER_MP + ";I)V", false);
            cmdExecute = firstNonNull(
                method(cl, MC_CMD_MANAGER, "executeCommand", "(L" + MC_CMD_SENDER + ";Ljava/lang/String;)I", false),
                method(cl, Mc17PatchPlan.MC_COMMAND_HANDLER, "executeCommand", "(L" + MC_CMD_SENDER + ";Ljava/lang/String;)I", false),
                null);

            entWorldObj = fieldGet(cl, MC_ENTITY, "worldObj", false);
            entPrevX = fieldGet(cl, MC_ENTITY, "prevPosX", false);
            entPrevY = fieldGet(cl, MC_ENTITY, "prevPosY", false);
            entPrevZ = fieldGet(cl, MC_ENTITY, "prevPosZ", false);
            entPosX = fieldGet(cl, MC_ENTITY, "posX", false);
            entPosY = fieldGet(cl, MC_ENTITY, "posY", false);
            entPosZ = fieldGet(cl, MC_ENTITY, "posZ", false);
            entPrevXSet = fieldSet(cl, MC_ENTITY, "prevPosX", false);
            entPrevYSet = fieldSet(cl, MC_ENTITY, "prevPosY", false);
            entPrevZSet = fieldSet(cl, MC_ENTITY, "prevPosZ", false);
            entPosXSet = fieldSet(cl, MC_ENTITY, "posX", false);
            entPosYSet = fieldSet(cl, MC_ENTITY, "posY", false);
            entPosZSet = fieldSet(cl, MC_ENTITY, "posZ", false);
            entMotionXSet = fieldSet(cl, MC_ENTITY, "motionX", false);
            entMotionYSet = fieldSet(cl, MC_ENTITY, "motionY", false);
            entMotionZSet = fieldSet(cl, MC_ENTITY, "motionZ", false);
            entYaw = fieldGet(cl, MC_ENTITY, "rotationYaw", false);
            entPitch = fieldGet(cl, MC_ENTITY, "rotationPitch", false);
            entPrevYaw = fieldGet(cl, MC_ENTITY, "prevRotationYaw", false);
            entPrevPitch = fieldGet(cl, MC_ENTITY, "prevRotationPitch", false);
            entYawSet = fieldSet(cl, MC_ENTITY, "rotationYaw", false);
            entPitchSet = fieldSet(cl, MC_ENTITY, "rotationPitch", false);
            entPrevYawSet = fieldSet(cl, MC_ENTITY, "prevRotationYaw", false);
            entPrevPitchSet = fieldSet(cl, MC_ENTITY, "prevRotationPitch", false);
            entGetEntityId = method(cl, MC_ENTITY, "getEntityId", "()I", false);
            entIsSneaking = method(cl, MC_ENTITY, "isSneaking", "()Z", false);
            entGetUniqueId = method(cl, MC_ENTITY, "getUniqueID", "()Ljava/util/UUID;", false);
            entIsInsideMaterial = method(cl, MC_ENTITY, "isInsideOfMaterial", "(L" + MC_MATERIAL + ";)Z", false);
            entBoundingBox = fieldGet(cl, MC_ENTITY, "boundingBox", false);
            entIgnoreFrustumCheck = fieldGet(cl, MC_ENTITY, "ignoreFrustumCheck", false);
            aabbMinX = fieldGet(cl, MC_AXIS_ALIGNED_BB, "minX", false);
            aabbMinY = fieldGet(cl, MC_AXIS_ALIGNED_BB, "minY", false);
            aabbMinZ = fieldGet(cl, MC_AXIS_ALIGNED_BB, "minZ", false);
            aabbMaxX = fieldGet(cl, MC_AXIS_ALIGNED_BB, "maxX", false);
            aabbMaxY = fieldGet(cl, MC_AXIS_ALIGNED_BB, "maxY", false);
            aabbMaxZ = fieldGet(cl, MC_AXIS_ALIGNED_BB, "maxZ", false);

            livingGetHealth = method(cl, MC_ENTITY_LIVING, "getHealth", "()F", false);
            livingSetYawHead = method(cl, MC_ENTITY_LIVING, "setRotationYawHead", "(F)V", false);
            livingGetHeldItem = method(cl, MC_ENTITY_LIVING, "getHeldItem", "()L" + MC_ITEM_STACK + ";", false);
            potionNightVisionGet = fieldGet(cl, MC_POTION, "nightVision", true);
            potionTypesGet = fieldGet(cl, MC_POTION, "potionTypes", true);
            potionIdField = fieldGet(cl, MC_POTION, "id", false);
            livingIsPotionActive = method(cl, MC_ENTITY_LIVING, "isPotionActive", "(L" + MC_POTION + ";)Z", false);
            livingGetActivePotionEffect = method(
                cl, MC_ENTITY_LIVING, "getActivePotionEffect", "(L" + MC_POTION + ";)L" + MC_POTION_EFFECT + ";", false);
            MethodHandle addPe = method(
                cl, MC_ENTITY_LIVING, "addPotionEffect", "(L" + MC_POTION_EFFECT + ";)V", false);
            MethodHandle remPe = method(cl, MC_ENTITY_LIVING, "removePotionEffect", "(I)V", false);
            if ((addPe == null || remPe == null) && clsEntityLiving != null) {
                Class<?> clsPe = loadMappedClass(cl, MC_POTION_EFFECT, false);
                if (addPe == null && clsPe != null) {
                    addPe = findUniquePublicMethodBySig(clsEntityLiving, false, void.class, clsPe);
                }
                if (remPe == null) {
                    remPe = findRemovePotionEffectMethod(clsEntityLiving, clsPe);
                }
            }
            livingAddPotionEffect = addPe;
            livingRemovePotionEffect = remPe;
            potionEffectGetDuration = method(cl, MC_POTION_EFFECT, "getDuration", "()I", false);
            potionEffectCtor4 = ctor(cl, MC_POTION_EFFECT, "(IIIZ)V");
            potionEffectCtor3 = ctor(cl, MC_POTION_EFFECT, "(III)V");

            playerInventory = fieldGet(cl, MC_ENTITY_PLAYER, "inventory", false);
            playerCapabilities = fieldGet(cl, MC_ENTITY_PLAYER, "capabilities", false);
            playerGetEquipped = method(cl, MC_ENTITY_PLAYER, "getCurrentEquippedItem", "()L" + MC_ITEM_STACK + ";", false);
            playerGetFoodStats = method(cl, MC_ENTITY_PLAYER, "getFoodStats", "()L" + MC_FOOD_STATS + ";", false);
            playerGetGameProfile = method(cl, MC_ENTITY_PLAYER, "getGameProfile", "()Lcom/mojang/authlib/GameProfile;", false);
            playerGetName = method(cl, MC_ENTITY_PLAYER, "getCommandSenderName", "()Ljava/lang/String;", false);
            playerDropItem = method(
                cl, MC_ENTITY_PLAYER, "dropPlayerItemWithRandomChoice",
                "(L" + MC_ITEM_STACK + ";Z)Lnet/minecraft/entity/item/EntityItem;", false);
            if (playerDropItem == null && clsItemStack != null) {
                Class<?> clsPlayer = loadMappedClass(cl, MC_ENTITY_PLAYER, false);
                if (clsPlayer != null) {
                    playerDropItem = findUniqueNonVoidMethodByParams(clsPlayer, false, clsItemStack, boolean.class);
                }
            }
            playerInvContainer = fieldGet(cl, MC_ENTITY_PLAYER, "inventoryContainer", false);
            playerOpenContainer = fieldGet(cl, MC_ENTITY_PLAYER, "openContainer", false);
            containerDetectChanges = method(cl, MC_CONTAINER, "detectAndSendChanges", "()V", false);
            containerCanInteractWith = method(
                cl, MC_CONTAINER, "canInteractWith", "(L" + MC_ENTITY_PLAYER + ";)Z", false);
            String clsC17 = "net/minecraft/network/play/client/C17PacketCustomPayload";
            c17GetChannel = method(cl, clsC17, "func_149559_c", "()Ljava/lang/String;", false);
            c17GetData = method(cl, clsC17, "func_149558_e", "()[B", false);
            try {
                Class<?> gpCls = Class.forName("com.mojang.authlib.GameProfile", false, cl);
                profileGetId = lookup.findVirtual(gpCls, "getId", MethodType.methodType(UUID.class));
                profileGetName = lookup.findVirtual(gpCls, "getName", MethodType.methodType(String.class));
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException missing) {
                logMiss("com.mojang.authlib.GameProfile", missing.toString());
            }

            mpNetHandler = fieldGet(cl, MC_ENTITY_PLAYER_MP, "playerNetServerHandler", false);
            mpSetPosAndUpdate = method(cl, MC_ENTITY_PLAYER_MP, "setPositionAndUpdate", "(DDD)V", false);
            mpItemInWorldManager = fieldGet(cl, MC_ENTITY_PLAYER_MP, "theItemInWorldManager", false);
            mpSendContainer = method(
                cl, MC_ENTITY_PLAYER_MP, "sendContainerToPlayer", "(L" + MC_CONTAINER + ";)V", false);
            mpUpdateHeldItem = method(cl, MC_ENTITY_PLAYER_MP, "updateHeldItem", "()V", false);
            iiwmTheWorld = fieldGet(cl, MC_IIWM, "theWorld", false);
            iiwmThisPlayerMP = fieldGet(cl, MC_IIWM, "thisPlayerMP", false);
            iiwmGetGameType = method(cl, MC_IIWM, "getGameType", "()L" + MC_GAME_TYPE + ";", false);
            iiwmIsCreative = method(cl, MC_IIWM, "isCreative", "()Z", false);
            gameTypeGetId = method(cl, MC_GAME_TYPE, "getID", "()I", false);
            netPlayerEntity = fieldGet(cl, MC_NET_HANDLER, "playerEntity", false);
            netSetPlayerLoc = method(cl, MC_NET_HANDLER, "setPlayerLocation", "(DDDFF)V", false);
            netSendPacket = method(cl, MC_NET_HANDLER, "sendPacket", "(L" + MC_PACKET + ";)V", false);
            s3fCustomPayloadCtor = ctor(cl, MC_S3F_CUSTOM_PAYLOAD, "(Ljava/lang/String;[B)V");
            s3fGetChannel = method(cl, MC_S3F_CUSTOM_PAYLOAD, "func_149169_c", "()Ljava/lang/String;", false);
            s3fGetData = method(cl, MC_S3F_CUSTOM_PAYLOAD, "func_149168_d", "()[B", false);
            damageSourceGetEntity = method(cl, MC_DAMAGE_SOURCE, "getEntity", "()L" + MC_ENTITY + ";", false);
            enchantHelperGetLevel = method(
                cl, MC_ENCHANTMENT_HELPER, "getEnchantmentLevel", "(IL" + MC_ITEM_STACK + ";)I", true);

            clientPlayerSendChat = method(cl, MC_ENTITY_CLIENT_PLAYER_MP, "sendChatMessage", "(Ljava/lang/String;)V", false);
            playerSpAddChat = method(cl, MC_ENTITY_PLAYER_SP, "addChatComponentMessage", "(L" + MC_ICHAT + ";)V", false);
            chatTextCtor = ctor(cl, MC_CHAT_TEXT, "(Ljava/lang/String;)V");
            foodGetLevel = method(cl, MC_FOOD_STATS, "getFoodLevel", "()I", false);

            invMain = fieldGet(cl, MC_INVENTORY_PLAYER, "mainInventory", false);
            invArmor = fieldGet(cl, MC_INVENTORY_PLAYER, "armorInventory", false);
            invCurrentItem = fieldGet(cl, MC_INVENTORY_PLAYER, "currentItem", false);
            invCurrentItemSet = fieldSet(cl, MC_INVENTORY_PLAYER, "currentItem", false);
            invCarried = fieldGet(cl, MC_INVENTORY_PLAYER, "itemStack", false);
            invCarriedSet = fieldSet(cl, MC_INVENTORY_PLAYER, "itemStack", false);
            invGetCurrentItem = method(cl, MC_INVENTORY_PLAYER, "getCurrentItem", "()L" + MC_ITEM_STACK + ";", false);
            invChangedSet = fieldSet(cl, MC_INVENTORY_PLAYER, "inventoryChanged", false);
            if (invChangedSet == null) {
                Class<?> clsInvPl = loadMappedClass(cl, MC_INVENTORY_PLAYER, false);
                if (clsInvPl != null) {
                    invChangedSet = findUniqueFieldSetterByType(clsInvPl, false, boolean.class);
                }
            }

            capIsFlyingSet = fieldSet(cl, MC_CAPABILITIES, "isFlying", false);
            capAllowFlyingSet = fieldSet(cl, MC_CAPABILITIES, "allowFlying", false);
            capSetFlySpeed = method(cl, MC_CAPABILITIES, "setFlySpeed", "(F)V", false);
            capIsCreativeMode = fieldGet(cl, MC_CAPABILITIES, "isCreativeMode", false);
            guiSetClipboard = method(cl, MC_GUI_SCREEN, "setClipboardString", "(Ljava/lang/String;)V", true);

            nbtWriteDataOut = method(cl, MC_NBT_TOOLS, "write", "(L" + MC_NBT_COMPOUND + ";Ljava/io/DataOutput;)V", true);
            nbtReadDataIn = firstNonNull(
                method(cl, MC_NBT_TOOLS, "func_152456_a", "(Ljava/io/DataInput;L" + MC_NBT_TRACKER + ";)L" + MC_NBT_COMPOUND + ";", true),
                method(cl, MC_NBT_TOOLS, "read", "(Ljava/io/DataInput;L" + MC_NBT_TRACKER + ";)L" + MC_NBT_COMPOUND + ";", true),
                null);
            nbtTrackerCtor = ctor(cl, MC_NBT_TRACKER, "(J)V");
            nbtTrackerInfinite = fieldGet(cl, MC_NBT_TRACKER, "INFINITE", true);
            if (nbtReadDataIn == null) {
                Class<?> clsNbtTools = loadMappedClass(cl, MC_NBT_TOOLS, false);
                Class<?> clsNbtCompound = loadMappedClass(cl, MC_NBT_COMPOUND, false);
                if (clsNbtTools != null && clsNbtCompound != null) {
                    Method matched = null;
                    int count = 0;
                    Method[] ms = clsNbtTools.getDeclaredMethods();
                    for (int i = 0; i < ms.length; i++) {
                        Method m = ms[i];
                        if (Modifier.isStatic(m.getModifiers()) && m.getReturnType() == clsNbtCompound) {
                            Class<?>[] ps = m.getParameterTypes();
                            if (ps.length == 2 && ps[0] == DataInput.class && ps[1] != int.class) {
                                matched = m;
                                count++;
                            }
                        }
                    }
                    if (count == 1 && matched != null) {
                        try {
                            matched.setAccessible(true);
                            nbtReadDataIn = lookup.unreflect(matched);
                            Class<?> trackerCls = matched.getParameterTypes()[1];
                            if (nbtTrackerCtor == null) {
                                try {
                                    Constructor<?> tc = trackerCls.getDeclaredConstructor(long.class);
                                    tc.setAccessible(true);
                                    nbtTrackerCtor = lookup.unreflectConstructor(tc);
                                } catch (NoSuchMethodException | IllegalAccessException | SecurityException e) {
                                    logMiss(MC_NBT_TRACKER + ".<init>(J)", e.toString());
                                }
                            }
                            if (nbtTrackerInfinite == null) {
                                nbtTrackerInfinite = findUniqueFieldGetterByType(trackerCls, true, trackerCls);
                            }
                        } catch (IllegalAccessException | SecurityException e) {
                            logMiss(MC_NBT_TOOLS + ".read(DataInput,tracker)", e.toString());
                        }
                    }
                }
            }

            clsShapedRecipes = loadMappedClass(cl, MC_SHAPED_RECIPES, false);
            clsShapelessRecipes = loadMappedClass(cl, MC_SHAPELESS_RECIPES, false);
            craftGetInstance = method(cl, MC_CRAFTING_MANAGER, "getInstance", "()L" + MC_CRAFTING_MANAGER + ";", true);
            craftGetRecipeList = method(cl, MC_CRAFTING_MANAGER, "getRecipeList", "()Ljava/util/List;", false);
            shapedRecipeCtor = ctor(cl, MC_SHAPED_RECIPES, "(II[L" + MC_ITEM_STACK + ";L" + MC_ITEM_STACK + ";)V");
            shapelessRecipeCtor = ctor(cl, MC_SHAPELESS_RECIPES, "(L" + MC_ITEM_STACK + ";Ljava/util/List;)V");
            shapedRecipeWidth = fieldGet(cl, MC_SHAPED_RECIPES, "recipeWidth", false);
            shapedRecipeHeight = fieldGet(cl, MC_SHAPED_RECIPES, "recipeHeight", false);
            shapedRecipeItems = fieldGet(cl, MC_SHAPED_RECIPES, "recipeItems", false);
            shapelessRecipeItems = fieldGet(cl, MC_SHAPELESS_RECIPES, "recipeItems", false);
            furnaceSmelting = method(cl, MC_FURNACE_RECIPES, "smelting", "()L" + MC_FURNACE_RECIPES + ";", true);
            furnaceAddSmelting = firstNonNull(
                method(cl, MC_FURNACE_RECIPES, "addSmelting", "(L" + MC_ITEM_STACK + ";L" + MC_ITEM_STACK + ";F)V", false),
                method(cl, MC_FURNACE_RECIPES, "func_151394_a", "(L" + MC_ITEM_STACK + ";L" + MC_ITEM_STACK + ";F)V", false),
                null);

            try {
                Class<?> gl11 = Class.forName("org.lwjgl.opengl.GL11", false, cl);
                glGetFloat = lookup.findStatic(gl11, "glGetFloat", MethodType.methodType(void.class, int.class, FloatBuffer.class));
                glClearColor = lookup.findStatic(gl11, "glClearColor", MethodType.methodType(void.class, float.class, float.class, float.class, float.class));
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException missing) {
                logMiss("org.lwjgl.opengl.GL11", missing.toString());
            }
        }

        private static MethodHandle firstNonNull(MethodHandle a, MethodHandle b, MethodHandle c) {
            return a != null ? a : (b != null ? b : c);
        }

        private Object readStaticMapped(ClassLoader cl, String owner, String field) {
            MethodHandle mh = fieldGet(cl, owner, field, true);
            if (mh == null) {
                return null;
            }
            try {
                return mh.invoke();
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logMiss(owner + "." + field, String.valueOf(t));
                return null;
            }
        }

        private String mappedMethodName(String owner, String name, String mojangDesc) {
            SymbolTable.Entry e = symbols.findMethod(owner, name, mojangDesc);
            return (e != null && e.name() != null && !e.name().isEmpty()) ? e.name() : null;
        }

        private Class<?> loadMappedOrFallbackClass(ClassLoader cl, String mojangOwner, String fallbackInternal) {
            Class<?> mapped = loadMappedClass(cl, mojangOwner, false);
            if (mapped != null) {
                return mapped;
            }
            if (fallbackInternal == null || fallbackInternal.isEmpty()) {
                return null;
            }
            try {
                return Class.forName(fallbackInternal.replace('/', '.'), false, cl);
            } catch (ClassNotFoundException | LinkageError e) {
                logMiss(mojangOwner, e.toString());
                return null;
            }
        }

        private MethodHandle unreflectNamedMethod(Class<?> ownerCls, String name, boolean isStatic, Class<?>... params) {
            if (ownerCls == null || name == null || name.isEmpty()) {
                return null;
            }
            Method m = findDeclaredMethod(ownerCls, name, params, isStatic);
            if (m == null) {
                return null;
            }
            try {
                m.setAccessible(true);
                return lookup.unreflect(m);
            } catch (IllegalAccessException | SecurityException e) {
                logMiss(ownerCls.getName() + "." + name, e.toString());
                return null;
            }
        }

        private MethodHandle findUniqueMethodBySig(
            Class<?> ownerCls, boolean isStatic, Class<?> retType, Class<?>... params
        ) {
            Method found = null;
            int count = 0;
            Method[] ms = ownerCls.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (Modifier.isStatic(m.getModifiers()) == isStatic
                    && m.getReturnType() == retType
                    && Arrays.equals(m.getParameterTypes(), params)) {
                    found = m;
                    count++;
                }
            }
            if (count != 1 || found == null) {
                return null;
            }
            try {
                found.setAccessible(true);
                return lookup.unreflect(found);
            } catch (IllegalAccessException | SecurityException e) {
                logMiss(ownerCls.getName() + "." + found.getName(), e.toString());
                return null;
            }
        }

        private MethodHandle findUniquePublicMethodBySig(
            Class<?> ownerCls, boolean isStatic, Class<?> retType, Class<?>... params
        ) {
            Method found = null;
            int count = 0;
            Method[] ms = ownerCls.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                int mod = m.getModifiers();
                if (!m.isSynthetic() && !m.isBridge()
                    && Modifier.isPublic(mod)
                    && Modifier.isStatic(mod) == isStatic
                    && m.getReturnType() == retType
                    && Arrays.equals(m.getParameterTypes(), params)) {
                    found = m;
                    count++;
                }
            }
            if (count != 1 || found == null) {
                return null;
            }
            try {
                found.setAccessible(true);
                return lookup.unreflect(found);
            } catch (IllegalAccessException | SecurityException e) {
                logMiss(ownerCls.getName() + "." + found.getName(), e.toString());
                return null;
            }
        }

        private MethodHandle findRemovePotionEffectMethod(Class<?> ownerCls, Class<?> clsPotionEffect) {
            List<Method> cands = new ArrayList<Method>();
            Method[] ms = ownerCls.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                int mod = m.getModifiers();
                if (!m.isSynthetic() && !m.isBridge()
                    && Modifier.isPublic(mod) && !Modifier.isStatic(mod) && !Modifier.isFinal(mod)
                    && m.getReturnType() == void.class) {
                    Class<?>[] ps = m.getParameterTypes();
                    if (ps.length == 1 && ps[0] == int.class) {
                        cands.add(m);
                    }
                }
            }
            if (cands.isEmpty()) {
                return null;
            }
            Method chosen = null;
            if (cands.size() == 1) {
                chosen = cands.get(0);
            } else if (clsPotionEffect != null) {
                Set<String> names = new HashSet<String>(cands.size() * 2);
                for (int i = 0; i < cands.size(); i++) {
                    names.add(cands.get(i).getName());
                }
                String matchName = findUniqueIntVoidMethodCastingClass(
                    ownerCls, names, clsPotionEffect.getName().replace('.', '/'));
                if (matchName != null) {
                    for (int i = 0; i < cands.size(); i++) {
                        if (matchName.equals(cands.get(i).getName())) {
                            chosen = cands.get(i);
                            break;
                        }
                    }
                }
            }
            if (chosen == null) {
                return null;
            }
            try {
                chosen.setAccessible(true);
                return lookup.unreflect(chosen);
            } catch (IllegalAccessException | SecurityException e) {
                logMiss(ownerCls.getName() + "." + chosen.getName(), e.toString());
                return null;
            }
        }

        private String findUniqueIntVoidMethodCastingClass(
            Class<?> ownerCls, Set<String> candidateNames, String targetInternalName
        ) {
            ClassLoader cl = ownerCls.getClassLoader();
            String resName = ownerCls.getName().replace('.', '/') + ".class";
            InputStream in = cl != null ? cl.getResourceAsStream(resName) : ClassLoader.getSystemResourceAsStream(resName);
            if (in == null) {
                return null;
            }
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    bos.write(buf, 0, n);
                }
                byte[] cf = bos.toByteArray();
                DataInputStream dis = new DataInputStream(new ByteArrayInputStream(cf));
                if (dis.readInt() != 0xCAFEBABE) {
                    return null;
                }
                dis.readUnsignedShort();
                dis.readUnsignedShort();
                int cpCount = dis.readUnsignedShort();
                String[] utf8 = new String[cpCount];
                int[] classNameIdx = new int[cpCount];
                for (int i = 1; i < cpCount; i++) {
                    int tag = dis.readUnsignedByte();
                    switch (tag) {
                        case 1: utf8[i] = dis.readUTF(); break;
                        case 3: case 4: dis.readInt(); break;
                        case 5: case 6: dis.readLong(); i++; break;
                        case 7: classNameIdx[i] = dis.readUnsignedShort(); break;
                        case 8: case 16: case 19: case 20: dis.readUnsignedShort(); break;
                        case 9: case 10: case 11: case 12: case 17: case 18: dis.readInt(); break;
                        case 15: dis.readUnsignedByte(); dis.readUnsignedShort(); break;
                        default: return null;
                    }
                }
                dis.readUnsignedShort();
                dis.readUnsignedShort();
                dis.readUnsignedShort();
                int ifaces = dis.readUnsignedShort();
                for (int i = 0; i < ifaces; i++) {
                    dis.readUnsignedShort();
                }
                int fields = dis.readUnsignedShort();
                for (int i = 0; i < fields; i++) {
                    dis.readUnsignedShort();
                    dis.readUnsignedShort();
                    dis.readUnsignedShort();
                    int ac = dis.readUnsignedShort();
                    for (int a = 0; a < ac; a++) {
                        dis.readUnsignedShort();
                        int len = dis.readInt();
                        dis.skipBytes(len);
                    }
                }
                int methods = dis.readUnsignedShort();
                String matched = null;
                int matchCount = 0;
                for (int i = 0; i < methods; i++) {
                    dis.readUnsignedShort();
                    int nameIdx = dis.readUnsignedShort();
                    int descIdx = dis.readUnsignedShort();
                    int ac = dis.readUnsignedShort();
                    String mName = (nameIdx > 0 && nameIdx < cpCount) ? utf8[nameIdx] : null;
                    String mDesc = (descIdx > 0 && descIdx < cpCount) ? utf8[descIdx] : null;
                    boolean isCand = mName != null && candidateNames.contains(mName) && "(I)V".equals(mDesc);
                    boolean castsTarget = false;
                    for (int a = 0; a < ac; a++) {
                        int anIdx = dis.readUnsignedShort();
                        int len = dis.readInt();
                        String aName = (anIdx > 0 && anIdx < cpCount) ? utf8[anIdx] : null;
                        if (isCand && "Code".equals(aName) && len >= 12) {
                            dis.readUnsignedShort();
                            dis.readUnsignedShort();
                            int codeLen = dis.readInt();
                            if (codeLen >= 0 && codeLen <= len - 8) {
                                byte[] code = new byte[codeLen];
                                dis.readFully(code);
                                for (int pc = 0; pc + 2 < code.length; pc++) {
                                    if ((code[pc] & 0xFF) == 0xC0) {
                                        int cIdx = ((code[pc + 1] & 0xFF) << 8) | (code[pc + 2] & 0xFF);
                                        if (cIdx > 0 && cIdx < cpCount) {
                                            int uIdx = classNameIdx[cIdx];
                                            if (uIdx > 0 && uIdx < cpCount && targetInternalName.equals(utf8[uIdx])) {
                                                castsTarget = true;
                                            }
                                        }
                                    }
                                }
                                dis.skipBytes(len - 8 - codeLen);
                            } else {
                                dis.skipBytes(len - 8);
                            }
                        } else {
                            dis.skipBytes(len);
                        }
                    }
                    if (castsTarget) {
                        matched = mName;
                        matchCount++;
                    }
                }
                return matchCount == 1 ? matched : null;
            } catch (IOException e) {
                logMiss(ownerCls.getName() + ".removePotionEffect", e.toString());
                return null;
            } finally {
                try {
                    in.close();
                } catch (IOException e) {
                    logMiss(ownerCls.getName() + ".close", e.toString());
                }
            }
        }

        private MethodHandle findUniqueNonVoidMethodByParams(
            Class<?> ownerCls, boolean isStatic, Class<?>... params
        ) {
            Method found = null;
            int count = 0;
            Method[] ms = ownerCls.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (Modifier.isPublic(m.getModifiers())
                    && Modifier.isStatic(m.getModifiers()) == isStatic
                    && m.getReturnType() != void.class
                    && Arrays.equals(m.getParameterTypes(), params)) {
                    found = m;
                    count++;
                }
            }
            if (count != 1 || found == null) {
                return null;
            }
            try {
                found.setAccessible(true);
                return lookup.unreflect(found);
            } catch (IllegalAccessException | SecurityException e) {
                logMiss(ownerCls.getName() + "." + found.getName(), e.toString());
                return null;
            }
        }

        private MethodHandle findUniqueFieldGetterByType(Class<?> ownerCls, boolean isStatic, Class<?> fieldType) {
            Field found = findUniqueFieldByType(ownerCls, isStatic, fieldType);
            if (found == null) {
                return null;
            }
            try {
                found.setAccessible(true);
                return lookup.unreflectGetter(found);
            } catch (IllegalAccessException | SecurityException e) {
                logMiss(ownerCls.getName() + "." + found.getName(), e.toString());
                return null;
            }
        }

        private MethodHandle findUniqueFieldSetterByType(Class<?> ownerCls, boolean isStatic, Class<?> fieldType) {
            Field found = findUniqueFieldByType(ownerCls, isStatic, fieldType);
            if (found == null) {
                return null;
            }
            try {
                found.setAccessible(true);
                return lookup.unreflectSetter(found);
            } catch (IllegalAccessException | SecurityException e) {
                logMiss(ownerCls.getName() + "." + found.getName(), e.toString());
                return null;
            }
        }

        private static Field findUniqueFieldByType(Class<?> ownerCls, boolean isStatic, Class<?> fieldType) {
            Field found = null;
            int count = 0;
            Field[] fs = ownerCls.getDeclaredFields();
            for (int i = 0; i < fs.length; i++) {
                Field f = fs[i];
                if (Modifier.isStatic(f.getModifiers()) == isStatic && f.getType() == fieldType) {
                    found = f;
                    count++;
                }
            }
            return count == 1 ? found : null;
        }

        private Class<?> loadMappedClass(ClassLoader cl, String mojangOwner, boolean initialize) {
            String obf = symbols.findClass(mojangOwner);
            if (obf == null || obf.isEmpty()) {
                return null;
            }
            try {
                return Class.forName(obf.replace('/', '.'), initialize, cl);
            } catch (ClassNotFoundException | LinkageError e) {
                logMiss(mojangOwner, e.toString());
                return null;
            }
        }

        private MethodHandle fieldGet(ClassLoader cl, String owner, String name, boolean isStatic) {
            return bindField(cl, owner, name, isStatic, true);
        }

        private MethodHandle fieldSet(ClassLoader cl, String owner, String name, boolean isStatic) {
            return bindField(cl, owner, name, isStatic, false);
        }

        private MethodHandle bindField(ClassLoader cl, String owner, String name, boolean isStatic, boolean getter) {
            SymbolTable.Entry entry = symbols.findField(owner, name);
            if (entry == null) {
                return null;
            }
            Class<?> ownerCls = loadMappedClass(cl, owner, false);
            if (ownerCls == null) {
                return null;
            }
            try {
                return getter
                    ? symbols.bindFieldGetter(cl, lookup, owner, name, isStatic)
                    : symbols.bindFieldSetter(cl, lookup, owner, name, isStatic);
            } catch (IllegalStateException accessOrInherited) {
                try {
                    Field f = findDeclaredField(ownerCls, entry.name(), isStatic);
                    if (f == null) {
                        logMiss(owner + "." + name, accessOrInherited.getMessage());
                        return null;
                    }
                    f.setAccessible(true);
                    return getter ? lookup.unreflectGetter(f) : lookup.unreflectSetter(f);
                } catch (IllegalAccessException | SecurityException | LinkageError e) {
                    logMiss(owner + "." + name, e.toString());
                    return null;
                }
            } catch (LinkageError e) {
                logMiss(owner + "." + name, e.toString());
                return null;
            }
        }

        private MethodHandle method(ClassLoader cl, String owner, String name, String mojangDesc, boolean isStatic) {
            SymbolTable.Entry entry = symbols.findMethod(owner, name, mojangDesc);
            if (entry == null) {
                return null;
            }
            Class<?> ownerCls = loadMappedClass(cl, owner, false);
            if (ownerCls == null) {
                return null;
            }
            try {
                return symbols.bindMethod(cl, lookup, owner, name, mojangDesc, isStatic);
            } catch (IllegalStateException accessOrInherited) {
                String obfDesc = (entry.desc() != null && !entry.desc().isEmpty())
                    ? entry.desc()
                    : HostCoreAgent.remapDescriptor(mojangDesc, symbols);
                try {
                    MethodType mt = MethodType.fromMethodDescriptorString(obfDesc, cl);
                    Method m = findDeclaredMethod(ownerCls, entry.name(), mt.parameterArray(), isStatic);
                    if (m == null) {
                        logMiss(owner + "." + name + mojangDesc, accessOrInherited.getMessage());
                        return null;
                    }
                    m.setAccessible(true);
                    return lookup.unreflect(m);
                } catch (IllegalAccessException | IllegalArgumentException | TypeNotPresentException
                    | SecurityException | LinkageError e) {
                    logMiss(owner + "." + name + mojangDesc, e.toString());
                    return null;
                }
            } catch (LinkageError e) {
                logMiss(owner + "." + name + mojangDesc, e.toString());
                return null;
            }
        }

        private MethodHandle ctor(ClassLoader cl, String owner, String mojangDesc) {
            Class<?> ownerCls = loadMappedClass(cl, owner, false);
            if (ownerCls == null) {
                return null;
            }
            String obfDesc = HostCoreAgent.remapDescriptor(mojangDesc, symbols);
            try {
                MethodType mt = MethodType.fromMethodDescriptorString(obfDesc, cl);
                Constructor<?> c = ownerCls.getDeclaredConstructor(mt.parameterArray());
                c.setAccessible(true);
                return lookup.unreflectConstructor(c);
            } catch (NoSuchMethodException | IllegalAccessException | IllegalArgumentException
                | TypeNotPresentException | SecurityException e) {
                logMiss(owner + ".<init>" + mojangDesc, e.toString());
                return null;
            }
        }

        private static Field findDeclaredField(Class<?> cls, String name, boolean isStatic) {
            for (Class<?> k = cls; k != null; k = k.getSuperclass()) {
                try {
                    Field f = k.getDeclaredField(name);
                    if (Modifier.isStatic(f.getModifiers()) == isStatic) {
                        return f;
                    }
                } catch (NoSuchFieldException notHere) {
                    // Continue scanning superclass chain.
                }
            }
            return null;
        }

        private static Method findDeclaredMethod(Class<?> cls, String name, Class<?>[] params, boolean isStatic) {
            for (Class<?> k = cls; k != null; k = k.getSuperclass()) {
                try {
                    Method m = k.getDeclaredMethod(name, params);
                    if (Modifier.isStatic(m.getModifiers()) == isStatic) {
                        return m;
                    }
                } catch (NoSuchMethodException notHere) {
                    // Continue scanning superclass chain.
                }
            }
            return null;
        }

        private void logMiss(String sym, String detail) {
            if (logged.add("bind:" + sym)) {
                diag.info("MC17_BIND_UNAVAILABLE", sym + ": " + detail);
            }
        }
    }

    /** Default {@link Lwjgl2Backend} backed by {@link MethodHandle}s on {@code org.lwjgl.*}. */
    private static final class DefaultLwjgl2Backend implements Lwjgl2Backend {
        private final HostDiagRing diag;
        private final Set<String> logged;
        private final MethodHandle dispCreated, dispPixelScale, dispSetLoc;
        private final MethodHandle mouseCreated, mouseX, mouseY, mouseWheel, mouseDown, mouseGrabbed, mouseSetGrab;
        private final MethodHandle kbCreated, kbDown, kbEventState, kbEventKey, kbEventChar, kbEventNanos;

        private DefaultLwjgl2Backend(
            HostDiagRing diag, Set<String> logged,
            MethodHandle dc, MethodHandle ds, MethodHandle dl,
            MethodHandle mc, MethodHandle mx, MethodHandle my, MethodHandle mw,
            MethodHandle md, MethodHandle mg, MethodHandle ms,
            MethodHandle kc, MethodHandle kd, MethodHandle kes, MethodHandle kek, MethodHandle kec, MethodHandle ken
        ) {
            this.diag = diag; this.logged = logged;
            this.dispCreated = dc; this.dispPixelScale = ds; this.dispSetLoc = dl;
            this.mouseCreated = mc; this.mouseX = mx; this.mouseY = my; this.mouseWheel = mw;
            this.mouseDown = md; this.mouseGrabbed = mg; this.mouseSetGrab = ms;
            this.kbCreated = kc; this.kbDown = kd; this.kbEventState = kes;
            this.kbEventKey = kek; this.kbEventChar = kec; this.kbEventNanos = ken;
        }

        static DefaultLwjgl2Backend tryCreate(ClassLoader cl, HostDiagRing diag, Set<String> logged) {
            MethodHandles.Lookup lk = MethodHandles.publicLookup();
            MethodHandle dc = optStatic(lk, cl, "org.lwjgl.opengl.Display", "isCreated", MethodType.methodType(boolean.class));
            MethodHandle ds = optStatic(lk, cl, "org.lwjgl.opengl.Display", "getPixelScaleFactor", MethodType.methodType(float.class));
            MethodHandle dl = optStatic(lk, cl, "org.lwjgl.opengl.Display", "setLocation", MethodType.methodType(void.class, int.class, int.class));
            MethodHandle mc = optStatic(lk, cl, "org.lwjgl.input.Mouse", "isCreated", MethodType.methodType(boolean.class));
            MethodHandle mx = optStatic(lk, cl, "org.lwjgl.input.Mouse", "getX", MethodType.methodType(int.class));
            MethodHandle my = optStatic(lk, cl, "org.lwjgl.input.Mouse", "getY", MethodType.methodType(int.class));
            MethodHandle mw = optStatic(lk, cl, "org.lwjgl.input.Mouse", "getDWheel", MethodType.methodType(int.class));
            MethodHandle md = optStatic(lk, cl, "org.lwjgl.input.Mouse", "isButtonDown", MethodType.methodType(boolean.class, int.class));
            MethodHandle mg = optStatic(lk, cl, "org.lwjgl.input.Mouse", "isGrabbed", MethodType.methodType(boolean.class));
            MethodHandle ms = optStatic(lk, cl, "org.lwjgl.input.Mouse", "setGrabbed", MethodType.methodType(void.class, boolean.class));
            MethodHandle kc = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "isCreated", MethodType.methodType(boolean.class));
            MethodHandle kd = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "isKeyDown", MethodType.methodType(boolean.class, int.class));
            MethodHandle kes = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "getEventKeyState", MethodType.methodType(boolean.class));
            MethodHandle kek = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "getEventKey", MethodType.methodType(int.class));
            MethodHandle kec = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "getEventCharacter", MethodType.methodType(char.class));
            MethodHandle ken = optStatic(lk, cl, "org.lwjgl.input.Keyboard", "getEventNanoseconds", MethodType.methodType(long.class));
            if (dc == null && mc == null && kc == null) {
                if (logged.add("lwjgl2:absent")) {
                    diag.info("MC17_LWJGL2_ABSENT", "LWJGL 2 classes not on classpath; input polling inactive");
                }
                return null;
            }
            return new DefaultLwjgl2Backend(diag, logged, dc, ds, dl, mc, mx, my, mw, md, mg, ms, kc, kd, kes, kek, kec, ken);
        }

        private static MethodHandle optStatic(MethodHandles.Lookup lk, ClassLoader cl, String cls, String name, MethodType mt) {
            try {
                return lk.findStatic(Class.forName(cls, false, cl), name, mt);
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException | LinkageError e) {
                return null;
            }
        }

        private void err(String op, Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            if (logged.add("lwjgl:" + op)) {
                diag.warn("MC17_LWJGL_" + op, String.valueOf(t));
            }
        }

        @Override public boolean isDisplayCreated() { return callBool(dispCreated, "dispCreated"); }
        @Override public float getPixelScaleFactor() {
            if (dispPixelScale == null) { return 1.0f; }
            try { return (float) dispPixelScale.invokeExact(); } catch (Throwable t) { err("dispPixelScale", t); return 1.0f; }
        }
        @Override public void setDisplayLocation(int x, int y) {
            if (dispSetLoc == null) { return; }
            try { dispSetLoc.invokeExact(x, y); } catch (Throwable t) { err("dispSetLoc", t); }
        }
        @Override public boolean isMouseCreated() { return callBool(mouseCreated, "mouseCreated"); }
        @Override public int getMouseX() { return callInt(mouseX, "mouseX"); }
        @Override public int getMouseY() { return callInt(mouseY, "mouseY"); }
        @Override public int getDWheel() { return callInt(mouseWheel, "mouseWheel"); }
        @Override public boolean isMouseButtonDown(int b) {
            if (mouseDown == null) { return false; }
            try { return (boolean) mouseDown.invokeExact(b); } catch (Throwable t) { err("mouseDown", t); return false; }
        }
        @Override public boolean isMouseGrabbed() { return callBool(mouseGrabbed, "mouseGrabbed"); }
        @Override public void setMouseGrabbed(boolean g) {
            if (mouseSetGrab == null) { return; }
            try { mouseSetGrab.invokeExact(g); } catch (Throwable t) { err("mouseSetGrab", t); }
        }
        @Override public boolean isKeyboardCreated() { return callBool(kbCreated, "kbCreated"); }
        @Override public boolean isKeyDown(int k) {
            if (kbDown == null) { return false; }
            try { return (boolean) kbDown.invokeExact(k); } catch (Throwable t) { err("kbDown", t); return false; }
        }
        @Override public boolean getEventKeyState() { return callBool(kbEventState, "kbEventState"); }
        @Override public int getEventKey() { return callInt(kbEventKey, "kbEventKey"); }
        @Override public char getEventCharacter() {
            if (kbEventChar == null) { return '\0'; }
            try { return (char) kbEventChar.invokeExact(); } catch (Throwable t) { err("kbEventChar", t); return '\0'; }
        }
        @Override public long getEventNanoseconds() {
            if (kbEventNanos == null) { return 0L; }
            try { return (long) kbEventNanos.invokeExact(); } catch (Throwable t) { err("kbEventNanos", t); return 0L; }
        }
        private boolean callBool(MethodHandle mh, String op) {
            if (mh == null) { return false; }
            try { return (boolean) mh.invokeExact(); } catch (Throwable t) { err(op, t); return false; }
        }
        private int callInt(MethodHandle mh, String op) {
            if (mh == null) { return 0; }
            try { return (int) mh.invokeExact(); } catch (Throwable t) { err(op, t); return 0; }
        }
    }

    // -----------------------------------------------------------------------
    // SymbolTable-resolved major-50 proxy class generators (zero obf literals)
    // -----------------------------------------------------------------------

    /** Generates {@code com.marrow.hostcore.MarrowProxyBlock17} extending the mapped {@code Block}. */
    public static byte[] generateProxyBlock17(SymbolTable symbols) throws IOException {
        String blk = symbols.findClass(MC_BLOCK);
        String mat = symbols.findClass(MC_MATERIAL);
        if (blk == null || mat == null) {
            return null;
        }
        MiniClassGen cb = new MiniClassGen("com/marrow/hostcore/MarrowProxyBlock17", blk);
        int fDef = cb.addField(0x0011, "marrowDefId", "I");
        int fOpaque = cb.addField(0x0012, "marrowOpaque", "Z");
        int fPass = cb.addField(0x0012, "marrowRenderPass", "I");
        int mSuperInit = cb.addMethodref(blk, "<init>", "(L" + mat + ";)V");
        // Assign proxy fields before super.<init> so Block.<init> observes the real isOpaqueCube()
        // when caching opaque and lightOpacity (JVMS 4.10.1.9 allows putfield to own uninitializedThis).
        cb.addMethod(0x0001, "<init>", "(L" + mat + ";IZI)V", 2, 5, new MiniCode()
            .op(0x2A).op(0x1C).opU2(0xB5, fDef)
            .op(0x2A).op(0x1D).opU2(0xB5, fOpaque)
            .op(0x2A).opU1(0x15, 4).opU2(0xB5, fPass)
            .op(0x2A).op(0x2B).opU2(0xB7, mSuperInit)
            .op(0xB1).toBytes());
        SymbolTable.Entry eOpaque = symbols.findMethod(MC_BLOCK, "isOpaqueCube", "()Z");
        if (eOpaque != null) {
            cb.addMethod(0x0001, eOpaque.name(), "()Z", 1, 1, new MiniCode().op(0x2A).opU2(0xB4, fOpaque).op(0xAC).toBytes());
        }
        SymbolTable.Entry eNormal = symbols.findMethod(MC_BLOCK, "renderAsNormalBlock", "()Z");
        if (eNormal != null) {
            cb.addMethod(0x0001, eNormal.name(), "()Z", 1, 1, new MiniCode().op(0x2A).opU2(0xB4, fOpaque).op(0xAC).toBytes());
        }
        SymbolTable.Entry ePass = symbols.findMethod(MC_BLOCK, "getRenderBlockPass", "()I");
        if (ePass != null) {
            cb.addMethod(0x0001, ePass.name(), "()I", 1, 1, new MiniCode().op(0x2A).opU2(0xB4, fPass).op(0xAC).toBytes());
        }
        String world = symbols.findClass(MC_WORLD);
        if (world != null) {
            String bridge = Mc17PatchPlan.BRIDGE_CLASS;
            SymbolTable.Entry eAdded = symbols.findMethod(MC_BLOCK, "onBlockAdded", "(L" + MC_WORLD + ";III)V");
            if (eAdded != null) {
                int mPlace = cb.addMethodref(bridge, "onBlockPlace",
                    "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V");
                cb.addMethod(0x0001, eAdded.name(), "(L" + world + ";III)V", 7, 5, new MiniCode()
                    .op(0x2A).opU2(0xB4, fDef).op(0x01).op(0x2B).pushPosArray234()
                    .op(0x01).op(0x01).opU2(0x11, HostAbi.MC_1_7_10).opU2(0xB8, mPlace).op(0xB1).toBytes());
            }
            SymbolTable.Entry eBreak = symbols.findMethod(MC_BLOCK, "breakBlock", "(L" + MC_WORLD + ";IIIL" + MC_BLOCK + ";I)V");
            if (eBreak != null) {
                String bDesc = "(L" + world + ";IIIL" + blk + ";I)V";
                int mSuperBreak = cb.addMethodref(blk, eBreak.name(), bDesc);
                int mBreak = cb.addMethodref(bridge, "onBlockBreak",
                    "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;ZI)V");
                cb.addMethod(0x0001, eBreak.name(), bDesc, 7, 7, new MiniCode()
                    .op(0x2A).opU2(0xB4, fDef).opU1(0x19, 5).op(0x2B).pushPosArray234()
                    .op(0x03).opU2(0x11, HostAbi.MC_1_7_10).opU2(0xB8, mBreak)
                    .op(0x2A).op(0x2B).op(0x1C).op(0x1D).opU1(0x15, 4).opU1(0x19, 5).opU1(0x15, 6)
                    .opU2(0xB7, mSuperBreak).op(0xB1).toBytes());
            }
        }
        return cb.build();
    }

    /** Generates {@code com.marrow.hostcore.MarrowProxyItem17} extending the mapped {@code Item}. */
    public static byte[] generateProxyItem17(SymbolTable symbols) throws IOException {
        String item = symbols.findClass(MC_ITEM);
        if (item == null) {
            return null;
        }
        MiniClassGen cb = new MiniClassGen("com/marrow/hostcore/MarrowProxyItem17", item);
        int fDef = cb.addField(0x0011, "marrowDefId", "I");
        int fGlint = cb.addField(0x0012, "marrowGlint", "Z");
        int mSuperInit = cb.addMethodref(item, "<init>", "()V");
        cb.addMethod(0x0001, "<init>", "(IZ)V", 2, 3, new MiniCode()
            .op(0x2A).op(0x1B).opU2(0xB5, fDef)
            .op(0x2A).op(0x1C).opU2(0xB5, fGlint)
            .op(0x2A).opU2(0xB7, mSuperInit)
            .op(0xB1).toBytes());
        return cb.build();
    }

    /** Generates {@code com.marrow.hostcore.MarrowProxyBlockItem17} extending the mapped {@code ItemBlock}. */
    public static byte[] generateProxyBlockItem17(SymbolTable symbols) throws IOException {
        String ib = symbols.findClass(MC_ITEM_BLOCK);
        String blk = symbols.findClass(MC_BLOCK);
        if (ib == null || blk == null) {
            return null;
        }
        MiniClassGen cb = new MiniClassGen("com/marrow/hostcore/MarrowProxyBlockItem17", ib);
        int fDef = cb.addField(0x0011, "marrowDefId", "I");
        int mSuperInit = cb.addMethodref(ib, "<init>", "(L" + blk + ";)V");
        cb.addMethod(0x0001, "<init>", "(L" + blk + ";I)V", 2, 3, new MiniCode()
            .op(0x2A).op(0x1C).opU2(0xB5, fDef)
            .op(0x2A).op(0x2B).opU2(0xB7, mSuperInit)
            .op(0xB1).toBytes());
        return cb.build();
    }

    /** Generates {@code com.marrow.hostcore.MarrowCursorScreen17} extending the mapped {@code GuiScreen}. */
    public static byte[] generateCursorScreen17(SymbolTable symbols) throws IOException {
        String scr = symbols.findClass(MC_GUI_SCREEN);
        if (scr == null) {
            return null;
        }
        MiniClassGen cb = new MiniClassGen("com/marrow/hostcore/MarrowCursorScreen17", scr);
        int mSuperInit = cb.addMethodref(scr, "<init>", "()V");
        cb.addMethod(0x0001, "<init>", "()V", 1, 1, new MiniCode().op(0x2A).opU2(0xB7, mSuperInit).op(0xB1).toBytes());
        SymbolTable.Entry ePause = symbols.findMethod(MC_GUI_SCREEN, "doesGuiPauseGame", "()Z");
        if (ePause != null) {
            cb.addMethod(0x0001, ePause.name(), "()Z", 1, 1, new MiniCode().op(0x03).op(0xAC).toBytes());
        }
        SymbolTable.Entry eDraw = symbols.findMethod(MC_GUI_SCREEN, "drawScreen", "(IIF)V");
        if (eDraw != null) {
            cb.addMethod(0x0001, eDraw.name(), "(IIF)V", 0, 4, new MiniCode().op(0xB1).toBytes());
        }
        return cb.build();
    }

    private static final class MiniCode {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(32);
        MiniCode op(int b) { out.write(b); return this; }
        MiniCode opU1(int b, int v) { out.write(b); out.write(v & 0xFF); return this; }
        MiniCode opU2(int b, int v) { out.write(b); out.write((v >>> 8) & 0xFF); out.write(v & 0xFF); return this; }
        MiniCode pushPosArray234() {
            return op(0x06).opU1(0xBC, 10)
                .op(0x59).op(0x03).op(0x1C).op(0x4F)
                .op(0x59).op(0x04).op(0x1D).op(0x4F)
                .op(0x59).op(0x05).opU1(0x15, 4).op(0x4F);
        }
        byte[] toBytes() { return out.toByteArray(); }
    }

    private static final class MiniClassGen {
        private final ByteArrayOutputStream cpBytes = new ByteArrayOutputStream(256);
        private final DataOutputStream cpOut = new DataOutputStream(cpBytes);
        private final Map<String, Integer> cpMap = new LinkedHashMap<String, Integer>();
        private int cpCount = 1;
        private final int thisIdx, superIdx, codeUtfIdx;
        private final List<int[]> fields = new ArrayList<int[]>();
        private final List<byte[]> methods = new ArrayList<byte[]>();

        MiniClassGen(String thisName, String superName) throws IOException {
            this.thisIdx = addClass(thisName);
            this.superIdx = addClass(superName);
            this.codeUtfIdx = addUtf8("Code");
        }

        int addUtf8(String s) throws IOException {
            String k = "U:" + s;
            Integer cur = cpMap.get(k);
            if (cur != null) { return cur.intValue(); }
            cpOut.writeByte(1); cpOut.writeUTF(s);
            int id = cpCount++; cpMap.put(k, Integer.valueOf(id)); return id;
        }

        int addClass(String name) throws IOException {
            String k = "C:" + name;
            Integer cur = cpMap.get(k);
            if (cur != null) { return cur.intValue(); }
            int u = addUtf8(name);
            cpOut.writeByte(7); cpOut.writeShort(u);
            int id = cpCount++; cpMap.put(k, Integer.valueOf(id)); return id;
        }

        int addNat(String name, String desc) throws IOException {
            String k = "N:" + name + ":" + desc;
            Integer cur = cpMap.get(k);
            if (cur != null) { return cur.intValue(); }
            int nu = addUtf8(name); int du = addUtf8(desc);
            cpOut.writeByte(12); cpOut.writeShort(nu); cpOut.writeShort(du);
            int id = cpCount++; cpMap.put(k, Integer.valueOf(id)); return id;
        }

        int addField(int flags, String name, String desc) throws IOException {
            int nu = addUtf8(name); int du = addUtf8(desc);
            fields.add(new int[] { flags, nu, du });
            int nat = addNat(name, desc);
            cpOut.writeByte(9); cpOut.writeShort(thisIdx); cpOut.writeShort(nat);
            return cpCount++;
        }

        int addMethodref(String owner, String name, String desc) throws IOException {
            String k = "M:" + owner + ":" + name + ":" + desc;
            Integer cur = cpMap.get(k);
            if (cur != null) { return cur.intValue(); }
            int c = addClass(owner); int nat = addNat(name, desc);
            cpOut.writeByte(10); cpOut.writeShort(c); cpOut.writeShort(nat);
            int id = cpCount++; cpMap.put(k, Integer.valueOf(id)); return id;
        }

        void addMethod(int flags, String name, String desc, int maxStack, int maxLocals, byte[] code) throws IOException {
            int nu = addUtf8(name); int du = addUtf8(desc);
            ByteArrayOutputStream mb = new ByteArrayOutputStream(32 + code.length);
            DataOutputStream md = new DataOutputStream(mb);
            md.writeShort(flags); md.writeShort(nu); md.writeShort(du);
            md.writeShort(1); md.writeShort(codeUtfIdx); md.writeInt(12 + code.length);
            md.writeShort(maxStack); md.writeShort(maxLocals); md.writeInt(code.length);
            md.write(code); md.writeShort(0); md.writeShort(0);
            methods.add(mb.toByteArray());
        }

        byte[] build() throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream(512);
            DataOutputStream d = new DataOutputStream(out);
            d.writeInt(0xCAFEBABE); d.writeShort(0); d.writeShort(50);
            d.writeShort(cpCount); d.write(cpBytes.toByteArray());
            d.writeShort(0x0021); d.writeShort(thisIdx); d.writeShort(superIdx); d.writeShort(0);
            d.writeShort(fields.size());
            for (int i = 0; i < fields.size(); i++) {
                int[] f = fields.get(i);
                d.writeShort(f[0]); d.writeShort(f[1]); d.writeShort(f[2]); d.writeShort(0);
            }
            d.writeShort(methods.size());
            for (int i = 0; i < methods.size(); i++) {
                d.write(methods.get(i));
            }
            d.writeShort(0);
            return out.toByteArray();
        }
    }
}
