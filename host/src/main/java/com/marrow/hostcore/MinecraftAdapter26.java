package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.io.ByteArrayInputStream;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;

/**
 * Runtime Minecraft 26.1.2 host adapter wiring unmodified vanilla bytecode hooks (declared in
 * {@link Mc26PatchPlan}) into {@link HostCoreRuntime}.
 *
 * <p>Every Minecraft class, method, and field access is bound strictly through {@link SymbolTable}
 * into normalized {@link MethodHandle} instances once per {@link ClassLoader} at initialization.
 * Binding failures and hook errors are recorded into {@link HostDiagRing}; nothing is silently
 * swallowed. Hot paths invoke only pre-bound {@code MethodHandle}s with zero reflection and zero
 * version-branching ternaries.
 */
public final class MinecraftAdapter26
    implements MarrowBridge.Dispatcher,
        HostCoreRuntime.ServerCommandListener,
        HostCoreRuntime.ClientCommandListener {

    /** Optional observer invoked when a vanilla chunk section is marked dirty. */
    public interface SectionDirtyListener {
        void onSectionDirty(int sx, int sy, int sz, boolean immediate);
    }

    /** Optional callback invoked inside {@code BuiltInRegistries.bootStrap} right before {@code freeze()}. */
    public interface ContentRegistrationListener {
        void onRegisterContent(HostCoreRuntime runtime, ClassLoader loader);
    }

    /** Optional callback invoked on play-phase {@code ServerboundCustomPayloadPacket} receipt. */
    public interface CustomPayloadListener {
        void onCustomPayload(Object listener, Object player, String channelId, Object payload);
    }

    /** Optional callback notified whenever GLFW focus or iconify state changes (for dynamicfps). */
    public interface DynamicFpsListener {
        void onWindowStateChanged(boolean focused, boolean iconified);
    }

    /** Optional resolver overriding {@code BlockState} lookup for {@code CMD_SET_BLOCK}/{@code CMD_BLOCK_BATCH}. */
    public interface BlockStateResolver {
        Object resolve(int dim, int defId, int stateMeta, String blockId);
    }

    /** Optional serializer encoding a non-empty {@code DataComponentPatch} into canonical MCP1 bytes. */
    public interface ComponentPatchSerializer {
        byte[] encode(Object dataComponentPatch);
    }

    /** Optional callback invoked on client {@code Minecraft.setLevel(ClientLevel)}. */
    public interface ClientLevelListener {
        void onClientLevelChanged(Object clientLevel);
    }

    private static final int CMD_SET_BLOCK_MIN_BYTES = 20;
    private static final int CMD_BLOCK_BATCH_HEADER_BYTES = 16;
    private static final int CMD_BLOCK_BATCH_ENTRY_BYTES = 16;
    private static final int CMD_DIRTY_CHUNK_MIN_BYTES = 16;
    private static final int CMD_MARK_SECTION_DIRTY_MIN_BYTES = 12;
    private static final int CMD_OPEN_SCREEN_MIN_BYTES = 16;
    private static final long TERRAIN_INGEST_HOOK_MASK =
        HostAbi.HOOK_TERRAIN_REBUILD | HostAbi.HOOK_TERRAIN_DRAW | HostAbi.HOOK_ENTITY_CULL;
    private static final String[] MOVEMENT_KEY_FIELDS = {
        "keyUp", "keyDown", "keyLeft", "keyRight",
        "keyJump", "keyShift", "keySprint", "keyAttack", "keyUse"
    };
    private static final int MAX_BLOCK_BATCH_COUNT = 65536;
    private static final int SET_BLOCK_UPDATE_CLIENTS = 2;
    private static final int SET_BLOCK_UPDATE_ALL = 3;
    private static final String OPAQUE_PATCH_KEY = "marrow:opaque_patch";

    private static final int GLFW_KEY_PRESS = InputDpiNormalizer.KEY_ACTION_PRESS;
    private static final int GLFW_KEY_REPEAT = InputDpiNormalizer.KEY_ACTION_REPEAT;
    private static final int GLFW_KEY_E = 69;
    private static final int GLFW_KEY_F1 = 290;
    private static final int GLFW_FOCUSED = 0x00020001;
    private static final int GLFW_VISIBLE = 0x00020004;
    private static final int GLFW_AUTO_ICONIFY = 0x00020006;
    private static final int GLFW_FOCUS_ON_SHOW = 0x0002000C;
    private static final int GLFW_FALSE = 0;
    private static final int GLFW_CURSOR = 0x00033001;
    private static final int GLFW_CURSOR_NORMAL = 0x00034001;
    private static final int GLFW_CURSOR_DISABLED = 0x00034003;

    // CMD_STORAGE_TRANSFER wire header & flags live on VanillaPortBusBridge.

    private static final int MOVE_SET_ANGLES = 1 << 13;

    private static final int MCNT_FLAG_SHAPES_V1 = 1 << 1;
    private static final int MSHP_MAGIC = 0x4D534850;
    private static final int MSHP_HEADER_BYTES = 16;
    private static final int MSHP_STRIDE = 16;
    private static final int RENDER_CUTOUT = 1;
    private static final int RENDER_TRANSLUCENT = 2;
    private static final int MAX_SOUND_VOICES = 64;
    private static final String VIRTUAL_PACK_ID = "marrow:clot";

    private static final MethodHandles.Lookup CALLER_LOOKUP = MethodHandles.lookup();
    private static final Method PRIVATE_LOOKUP_IN = resolvePrivateLookupIn();

    // Canonical adapted MethodTypes shared across bind calls.
    private static final MethodType MT_O_O = MethodType.methodType(Object.class, Object.class);
    private static final MethodType MT_O_OIIII = MethodType.methodType(
        Object.class, Object.class, int.class, int.class, int.class, int.class);
    private static final MethodType MT_O_OO = MethodType.methodType(Object.class, Object.class, Object.class);
    private static final MethodType MT_O_OOO = MethodType.methodType(Object.class, Object.class, Object.class, Object.class);
    private static final MethodType MT_O_OOOO = MethodType.methodType(
        Object.class, Object.class, Object.class, Object.class, Object.class);
    private static final MethodType MT_O_OOOOOO = MethodType.methodType(
        Object.class, Object.class, Object.class, Object.class, Object.class, Object.class, Object.class);
    private static final MethodType MT_O_OI = MethodType.methodType(Object.class, Object.class, int.class);
    private static final MethodType MT_O_OII = MethodType.methodType(Object.class, Object.class, int.class, int.class);
    private static final MethodType MT_O_OOF = MethodType.methodType(Object.class, Object.class, Object.class, float.class);
    private static final MethodType MT_O_OFF = MethodType.methodType(Object.class, Object.class, float.class, float.class);
    private static final MethodType MT_O_OOZ = MethodType.methodType(Object.class, Object.class, Object.class, boolean.class);
    private static final MethodType MT_O_I = MethodType.methodType(Object.class, int.class);
    private static final MethodType MT_O_III = MethodType.methodType(Object.class, int.class, int.class, int.class);
    private static final MethodType MT_O_DDD = MethodType.methodType(Object.class, double.class, double.class, double.class);
    private static final MethodType MT_O_ = MethodType.methodType(Object.class);
    private static final MethodType MT_O_OOFFODDD = MethodType.methodType(
        Object.class, Object.class, Object.class, float.class, float.class, Object.class,
        double.class, double.class, double.class);
    private static final MethodType MT_O_OOFFOZIO_DDDZ = MethodType.methodType(
        Object.class, Object.class, Object.class, float.class, float.class, Object.class,
        boolean.class, int.class, Object.class, double.class, double.class, double.class, boolean.class);
    private static final MethodType MT_I_O = MethodType.methodType(int.class, Object.class);
    private static final MethodType MT_I_OO = MethodType.methodType(int.class, Object.class, Object.class);
    private static final MethodType MT_I_OOO = MethodType.methodType(int.class, Object.class, Object.class, Object.class);
    private static final MethodType MT_I_OIII = MethodType.methodType(int.class, Object.class, int.class, int.class, int.class);
    private static final MethodType MT_J_O = MethodType.methodType(long.class, Object.class);
    private static final MethodType MT_F_O = MethodType.methodType(float.class, Object.class);
    private static final MethodType MT_F_OF = MethodType.methodType(float.class, Object.class, float.class);
    private static final MethodType MT_F_OOF = MethodType.methodType(float.class, Object.class, Object.class, float.class);
    private static final MethodType MT_F_OZ = MethodType.methodType(float.class, Object.class, boolean.class);
    private static final MethodType MT_D_O = MethodType.methodType(double.class, Object.class);
    private static final MethodType MT_Z_O = MethodType.methodType(boolean.class, Object.class);
    private static final MethodType MT_Z_OO = MethodType.methodType(boolean.class, Object.class, Object.class);
    private static final MethodType MT_Z_OII = MethodType.methodType(boolean.class, Object.class, int.class, int.class);
    private static final MethodType MT_Z_OIO = MethodType.methodType(boolean.class, Object.class, int.class, Object.class);
    private static final MethodType MT_Z_OIOO = MethodType.methodType(
        boolean.class, Object.class, int.class, Object.class, Object.class);
    private static final MethodType MT_Z_OOZ = MethodType.methodType(boolean.class, Object.class, Object.class, boolean.class);
    private static final MethodType MT_Z_OOOI =
        MethodType.methodType(boolean.class, Object.class, Object.class, Object.class, int.class);
    private static final MethodType MT_V_O = MethodType.methodType(void.class, Object.class);
    private static final MethodType MT_V_OO = MethodType.methodType(void.class, Object.class, Object.class);
    private static final MethodType MT_V_OOO = MethodType.methodType(void.class, Object.class, Object.class, Object.class);
    private static final MethodType MT_V_OI = MethodType.methodType(void.class, Object.class, int.class);
    private static final MethodType MT_V_OF = MethodType.methodType(void.class, Object.class, float.class);
    private static final MethodType MT_V_OFF = MethodType.methodType(void.class, Object.class, float.class, float.class);
    private static final MethodType MT_V_ODDD =
        MethodType.methodType(void.class, Object.class, double.class, double.class, double.class);
    private static final MethodType MT_V_OIII = MethodType.methodType(void.class, Object.class, int.class, int.class, int.class);
    private static final MethodType MT_V_OIO = MethodType.methodType(void.class, Object.class, int.class, Object.class);
    private static final MethodType MT_V_OFFFFF = MethodType.methodType(
        void.class, Object.class, float.class, float.class, float.class, float.class, float.class);
    private static final MethodType MT_F_ = MethodType.methodType(float.class);
    private static final MethodType MT_FA_ = MethodType.methodType(float[].class);
    private static final MethodType MT_FA_OFA = MethodType.methodType(float[].class, Object.class, float[].class);
    private static final MethodType MT_JA_O = MethodType.methodType(long[].class, Object.class);
    private static final MethodType MT_BA_O = MethodType.methodType(byte[].class, Object.class);
    private static final MethodType MT_IA_OO = MethodType.methodType(int[].class, Object.class, Object.class);
    private static final MethodType MT_V_II = MethodType.methodType(void.class, int.class, int.class);
    private static final MethodType MT_V_JII = MethodType.methodType(void.class, long.class, int.class, int.class);
    private static final MethodType MT_V_OZ = MethodType.methodType(void.class, Object.class, boolean.class);
    private static final MethodType MT_V_OJIO =
        MethodType.methodType(void.class, Object.class, long.class, int.class, Object.class);

    private static volatile MinecraftAdapter26 active;
    private static volatile FallbackRedirects fallbackRedirects;

    private final HostCoreRuntime runtime;
    private final HostDiagRing diag;

    private volatile boolean installed;
    private volatile MarrowBridge.Dispatcher previousDispatcher;

    private volatile ClientHandles clientHandles;
    private volatile ServerHandles serverHandles;

    private volatile Object minecraftInstance;
    private volatile Object serverInstance;
    private volatile boolean windowFocused = true;
    private volatile boolean windowIconified;
    private volatile boolean inRenderFrame;
    private volatile long hudDispatchedFrame = -1L;
    private volatile long lastFrameNs;
    private volatile int cachedTerrainAtlasTexId;
    private volatile int cachedLightmapTexId;
    private volatile boolean atlasDirty = true;
    private volatile boolean loggedAtlasNotReady;
    private volatile boolean loggedLightmapNotReady;
    private static final double DEFAULT_PLAYER_EYE_HEIGHT = 1.62d;
    private static final String CLS_SCREEN = "net/minecraft/client/gui/screens/Screen";
    private static final String CLS_BLOCK_COLORS = "net/minecraft/client/color/block/BlockColors";
    private static final String CLS_BLOCK_TINT_SOURCE = "net/minecraft/client/color/block/BlockTintSource";
    private static final String CLS_BLOCK_TINT_SOURCES = "net/minecraft/client/color/block/BlockTintSources";
    private static final String CFG_UI_MC_PAUSE_SCREEN = "ui.mc_pause_screen";
    private static final String CFG_UI_MC_CONTAINER_SCREEN = "ui.mc_container_screen";
    private static final String CFG_UI_MC_CREATIVE_SCREEN = "ui.mc_creative_screen";
    private static final String CFG_UI_MC_CREATIVE_SEARCH = "ui.mc_creative_search";
    private static final String CFG_UI_MC_TITLE_SCREEN = "ui.mc_title_screen";
    private static final String CFG_UI_MODS_MENU_OPEN = "ui.mods_menu_open";
    private static final String CLS_ABSTRACT_CONTAINER_SCREEN =
        "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen";
    private static final String CLS_CREATIVE_SCREEN =
        "net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen";
    private static final String CLS_EDIT_BOX =
        "net/minecraft/client/gui/components/EditBox";
    private static final String CLS_BUTTON = "net/minecraft/client/gui/components/Button";
    private static final String CLS_ABSTRACT_WIDGET =
        "net/minecraft/client/gui/components/AbstractWidget";
    private static final String CLS_ABSTRACT_CONTAINER_EVENT_HANDLER =
        "net/minecraft/client/gui/components/events/AbstractContainerEventHandler";
    private static final String CLS_GUI_EVENT_LISTENER =
        "net/minecraft/client/gui/components/events/GuiEventListener";
    private static final String CLS_CHUNK_SECTION_LAYER_GROUP =
        "net/minecraft/client/renderer/chunk/ChunkSectionLayerGroup";
    private static final int TERRAIN_PASS_MASK_OPAQUE =
        HostAbi.TERRAIN_PASS_BIT_SOLID
            | HostAbi.TERRAIN_PASS_BIT_CUTOUT_MIPPED
            | HostAbi.TERRAIN_PASS_BIT_CUTOUT;
    private volatile boolean splashDone;
    private volatile boolean reloadOverlayActive;
    private volatile boolean quitRequested;
    private volatile long windowHandle;
    private volatile boolean marrowScreenOpen;
    private volatile int marrowScreenId;
    private volatile MethodHandle glfwSetInputModeHandle;
    private volatile ClassLoader glfwSetInputModeLoader;
    private volatile boolean glfwSetInputModeProbed;

    private final MarrowBridge.Bridge26 bridge26 = new MarrowBridge.Bridge26() {
        @Override
        public void onMinecraftInit(Object mc) {
            MinecraftAdapter26.onMinecraftInit(mc);
        }
        @Override
        public void onClientTickHook(Object mc) {
            MinecraftAdapter26.onClientTickHook(mc);
        }
        @Override
        public void onRunTickHead(Object mc, boolean advanceTime) {
            MinecraftAdapter26.onRunTickHead(mc, advanceTime);
        }
        @Override
        public void onRunTickTail(Object mc, boolean advanceTime) {
            MinecraftAdapter26.onRunTickTail(mc, advanceTime);
        }
        @Override
        public void onRenderFrameHead(Object mc, boolean renderLevel) {
            MinecraftAdapter26.onRenderFrameHead(mc, renderLevel);
        }
        @Override
        public void onPreFlipFrame(Object mc) {
            MinecraftAdapter26.onPreFlipFrame(mc);
        }
        @Override
        public void onRenderFrameTail(Object mc, boolean renderLevel) {
            MinecraftAdapter26.onRenderFrameTail(mc, renderLevel);
        }
        @Override
        public void onResizeDisplay(Object mc) {
            MinecraftAdapter26.onResizeDisplay(mc);
        }
        @Override
        public void onMinecraftClose(Object mc) {
            MinecraftAdapter26.onMinecraftClose(mc);
        }
        @Override
        public void onSetLevel(Object mc, Object level) {
            MinecraftAdapter26.onSetLevel(mc, level);
        }
        @Override
        public boolean onStartUseItem(Object mc) {
            return MinecraftAdapter26.onStartUseItem(mc);
        }
        @Override
        public void onLevelRenderTail(Object levelRenderer, Object deltaTracker, Object cameraRenderState, Object modelViewMatrix, Object chunkSectionsToRender) {
            MinecraftAdapter26.onLevelRenderTail(levelRenderer, deltaTracker, cameraRenderState, modelViewMatrix, chunkSectionsToRender);
        }
        @Override
        public void onSectionDirty(Object levelRenderer, int sx, int sy, int sz) {
            MinecraftAdapter26.onSectionDirty(levelRenderer, sx, sy, sz);
        }
        @Override
        public void onSectionDirtyImmediate(Object levelRenderer, int sx, int sy, int sz, boolean immediate) {
            MinecraftAdapter26.onSectionDirtyImmediate(levelRenderer, sx, sy, sz, immediate);
        }
        @Override
        public boolean onTerrainDraw(Object sections, Object group, Object sampler) {
            return MinecraftAdapter26.onTerrainDraw(sections, group, sampler);
        }
        @Override
        public void onGameRenderLevelHead(Object gameRenderer, Object deltaTracker) {
            MinecraftAdapter26.onGameRenderLevelHead(gameRenderer, deltaTracker);
        }
        @Override
        public void onGameRenderLevelTail(Object gameRenderer, Object deltaTracker) {
            MinecraftAdapter26.onGameRenderLevelTail(gameRenderer, deltaTracker);
        }
        @Override
        public void onExtractCamera(Object gameRenderer, Object deltaTracker, float partialTick, float fovPartialTick) {
            MinecraftAdapter26.onExtractCamera(gameRenderer, deltaTracker, partialTick, fovPartialTick);
        }
        @Override
        public void onGameRendererResize(Object gameRenderer, int width, int height) {
            MinecraftAdapter26.onGameRendererResize(gameRenderer, width, height);
        }
        @Override
        public float redirectGetFov(Object camera) {
            return MinecraftAdapter26.redirectGetFov(camera);
        }
        @Override
        public void onCameraUpdate(Object camera, Object deltaTracker) {
            MinecraftAdapter26.onCameraUpdate(camera, deltaTracker);
        }
        @Override
        public void onCameraExtractRenderState(Object camera, Object cameraRenderState, float partialTick) {
            MinecraftAdapter26.onCameraExtractRenderState(camera, cameraRenderState, partialTick);
        }
        @Override
        public void redirectSetupPerspective(Object projection, float zNear, float zFar, float fov, float width, float height) {
            MinecraftAdapter26.redirectSetupPerspective(projection, zNear, zFar, fov, width, height);
        }
        @Override
        public void onHudCachePre(Object gui, Object graphics, Object deltaTracker) {
            MinecraftAdapter26.onHudCachePre(gui, graphics, deltaTracker);
        }
        @Override
        public void onGuiExtractTail(Object gui, Object graphics, Object deltaTracker) {
            MinecraftAdapter26.onGuiExtractTail(gui, graphics, deltaTracker);
        }
        @Override
        public boolean onKeyPress(Object handler, long window, int action, Object keyEvent) {
            return MinecraftAdapter26.onKeyPress(handler, window, action, keyEvent);
        }
        @Override
        public boolean onCharTyped(Object handler, long window, Object charEvent) {
            return MinecraftAdapter26.onCharTyped(handler, window, charEvent);
        }
        @Override
        public void onMouseMove(Object handler, long window, double xpos, double ypos) {
            MinecraftAdapter26.onMouseMove(handler, window, xpos, ypos);
        }
        @Override
        public boolean onMouseButton(Object handler, long window, Object buttonInfo, int action) {
            return MinecraftAdapter26.onMouseButton(handler, window, buttonInfo, action);
        }
        @Override
        public boolean onMouseScroll(Object handler, long window, double xoffset, double yoffset) {
            return MinecraftAdapter26.onMouseScroll(handler, window, xoffset, yoffset);
        }
        @Override
        public void onWindowFocus(Object window, long handle, boolean focused) {
            MinecraftAdapter26.onWindowFocus(window, handle, focused);
        }
        @Override
        public void onWindowIconify(Object window, long handle, boolean iconified) {
            MinecraftAdapter26.onWindowIconify(window, handle, iconified);
        }
        @Override
        public void onFramebufferResize(Object window, long handle, int width, int height) {
            MinecraftAdapter26.onFramebufferResize(window, handle, width, height);
        }
        @Override
        public void onServerLoadLevel(Object server) {
            MinecraftAdapter26.onServerLoadLevel(server);
        }
        @Override
        public void onServerTickHook(Object server, Object haveTime) {
            MinecraftAdapter26.onServerTickHook(server, haveTime);
        }
        @Override
        public void onSaveEverything(Object server, boolean suppressLog, boolean flush, boolean forced) {
            MinecraftAdapter26.onSaveEverything(server, suppressLog, flush, forced);
        }
        @Override
        public void onStopServer(Object server) {
            MinecraftAdapter26.onStopServer(server);
        }
        @Override
        public void onServerLevelTick(Object serverLevel, Object haveTime) {
            MinecraftAdapter26.onServerLevelTick(serverLevel, haveTime);
        }
        @Override
        public void onBlockStateChange(Object serverLevel, Object pos, Object oldState, Object newState) {
            MinecraftAdapter26.onBlockStateChange(serverLevel, pos, oldState, newState);
        }
        @Override
        public void onChunkLoad(Object serverLevel, Object chunk) {
            MinecraftAdapter26.onChunkLoad(serverLevel, chunk);
        }
        @Override
        public void onChunkUnload(Object serverLevel, Object chunk) {
            MinecraftAdapter26.onChunkUnload(serverLevel, chunk);
        }
        @Override
        public void onLevelSetBlock(Object level, Object pos, Object newState, int flags, int recursionLeft) {
            MinecraftAdapter26.onLevelSetBlock(level, pos, newState, flags, recursionLeft);
        }
        @Override
        public void onPlayerJoinHook(Object playerList, Object connection, Object serverPlayer, Object cookie) {
            MinecraftAdapter26.onPlayerJoinHook(playerList, connection, serverPlayer, cookie);
        }
        @Override
        public void onPlayerLeaveHook(Object playerList, Object serverPlayer) {
            MinecraftAdapter26.onPlayerLeaveHook(playerList, serverPlayer);
        }
        @Override
        public void onCustomPayload(Object listener, Object packet) {
            MinecraftAdapter26.onCustomPayload(listener, packet);
        }
        @Override
        public Object redirectUseItemOn(Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult) {
            return MinecraftAdapter26.redirectUseItemOn(gameMode, player, level, stack, hand, hitResult);
        }
        @Override
        public void onUseItemOnHead(Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult) {
            MinecraftAdapter26.onUseItemOnHead(gameMode, player, level, stack, hand, hitResult);
        }
        @Override
        public boolean onDestroyBlockHead(Object gameMode, Object pos) {
            return MinecraftAdapter26.onDestroyBlockHead(gameMode, pos);
        }
        @Override
        public void onDestroyBlockTail(Object gameMode, Object pos) {
            MinecraftAdapter26.onDestroyBlockTail(gameMode, pos);
        }
        @Override
        public void onRegisterContentHook() {
            MinecraftAdapter26.onRegisterContentHook();
        }
        @Override
        public void onModelReloadBegin(Object modelManager) {
            MinecraftAdapter26.onModelReloadBegin(modelManager);
        }
        @Override
        public void onModelApplyTail(Object modelManager, Object reloadState) {
            MinecraftAdapter26.onModelApplyTail(modelManager, reloadState);
        }
        @Override
        public void onComputeFogColor(Object fogRenderer, Object camera, float partialTick, Object level, int renderDistanceChunks, float darkenWorldAmount, Object outColor) {
            MinecraftAdapter26.onComputeFogColor(fogRenderer, camera, partialTick, level, renderDistanceChunks, darkenWorldAmount, outColor);
        }
        @Override
        public void onSetupFog(Object fogRenderer, Object camera, int renderDistanceChunks, Object deltaTracker, float darkenWorldAmount, Object level) {
            MinecraftAdapter26.onSetupFog(fogRenderer, camera, renderDistanceChunks, deltaTracker, darkenWorldAmount, level);
        }
    };

    private volatile SectionDirtyListener sectionDirtyListener;
    private volatile ContentRegistrationListener contentRegistrationListener;
    private volatile CustomPayloadListener customPayloadListener;
    private volatile DynamicFpsListener dynamicFpsListener;
    private volatile BlockStateResolver blockStateResolver;
    private volatile ComponentPatchSerializer componentPatchSerializer;
    private volatile ClientLevelListener clientLevelListener;

    // Client-thread scratch buffers (zero allocation on hot path).
    private final byte[] clientEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final float[] mvScratch = new float[16];
    private final float[] projScratch = new float[16];
    private final float[] vpScratch = new float[16];
    private final float[] invScratch = new float[16];
    private final long[] keyBitmapWords = new long[8];
    private int mouseButtonsMask;
    private int prevSynthMouseButtons;
    private boolean prevSynthKeyE;
    private boolean prevSynthKeyEsc;
    private boolean prevSynthKeyF1;
    private final Object vesselLock = new Object();
    private VesselSuite.EntityAabbReader vesselEntityReader;
    private VesselSuite.BlockEntityPosReader vesselBeReader;
    private VesselSuite.LightmapKeyProvider vesselLightmapProvider;
    private VesselChunkRenderDriver.TerrainGl vesselTerrainGl;
    private VesselHudCacheBridge.HudGl vesselHudGl;
    private VesselImmediateBatcher.StreamingVboFlushSink vesselBatchSink;
    private ToLongFunction<Object> vesselLightmapStateProvider;
    private VesselSuite.ServerTickKeyReader vesselServerTickKeyReader;
    private volatile VesselCullBridge.ChunkIngestOpacityLookup vesselOpacityLookup;
    private VesselCullBridge vesselOpacityLookupOwner;
    private volatile VesselSectionCompileDelegate vesselSectionCompileDelegate;
    private boolean vesselSectionCompileAttempted;
    private boolean vesselRendererNamesRegistered;
    private boolean dispatchingSyntheticKey;
    private boolean clientInitDone;
    private long shaderEnvFrameSeq;
    private long lastShaderEnvFrame;
    private int lastEyeBx = Integer.MIN_VALUE;
    private int lastEyeBy = Integer.MIN_VALUE;
    private int lastEyeBz = Integer.MIN_VALUE;
    private Object cachedEyeBlockPos;
    private ClassLoader cachedEyeBlockPosLoader;
    private volatile Thread renderThread;
    private final Object shadowLock = new Object();
    private volatile ShaderShadowPassDriver shadowDriver;
    private ShaderShadowPassDriver.ShadowGl shadowGl;
    private boolean shadowGlProbed;
    private ClassLoader shadowGlLoader;
    private boolean shadowGlTestOverride;
    private ShaderShadowPassDriver.Mc26ChunkDrawer shadowDrawer;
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

    // Server-thread scratch buffers and tracking tables.
    private final byte[] serverEventScratch = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
    private final long[] prevPlayerIdsScratch = new long[PlayerInvSync.MAX_PLAYERS];
    private final long[] seenPlayerIdsScratch = new long[PlayerInvSync.MAX_PLAYERS];
    private final Map<Long, Object> serverPlayers = new ConcurrentHashMap<Long, Object>();
    private final Map<Integer, Object> serverLevelsByDim = new ConcurrentHashMap<Integer, Object>();
    private final Map<Object, Integer> dimIdCache =
        Collections.synchronizedMap(new IdentityHashMap<Object, Integer>());
    private final Map<Object, Long> itemHashCache =
        Collections.synchronizedMap(new IdentityHashMap<Object, Long>());
    private final Map<Long, Object> itemByHash = new ConcurrentHashMap<Long, Object>();
    private final Map<Object, String> itemNameByObj =
        Collections.synchronizedMap(new IdentityHashMap<Object, String>());
    private volatile boolean vanillaCatalogPublished;
    private final Object portBusLock = new Object();
    private volatile VanillaPortBusBridge portBusBridge;
    private volatile ClassLoader portBusBridgeLoader;
    private final AtomicInteger globalInvGen = new AtomicInteger();
    private final ReusableSlotReader slotReader = new ReusableSlotReader();
    private final Set<String> loggedOnce = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final Object playerInvRegionLock = new Object();
    private volatile OffHeapRegion localPlayerInvRegion;
    private final byte[] invSnapScratch = new byte[PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES];
    private final Object chunkIngestLock = new Object();
    private final AtomicInteger chunkIngestGen = new AtomicInteger();
    private final short[] paletteScratch = new short[ChunkIngestBridge.MAX_INDIRECT_PALETTE_LEN];
    private final short[] uniformPaletteScratch1 = new short[1];
    private final int[] lightFillScratch = new int[1];
    private volatile long chunkSectionsIngested;
    private volatile long chunkUnloadsEmitted;
    private volatile long lastStorageTransferMoved;
    private volatile boolean itemIndexBuilt;
    private volatile boolean soundIndexBuilt;
    private final ConcurrentHashMap<Long, Object> soundEventsByHash = new ConcurrentHashMap<Long, Object>();
    private final ConcurrentHashMap<Long, Object> activeSoundVoices = new ConcurrentHashMap<Long, Object>();
    private volatile long soundsDispatched;
    private final SoundCommandQueue.SoundPlayer soundPlayer = new AdapterSoundPlayer();
    private final ConcurrentHashMap<Integer, Object> registeredBlocksByDef = new ConcurrentHashMap<Integer, Object>();
    private final ConcurrentHashMap<Integer, Integer> blockMapColorsByDef = new ConcurrentHashMap<Integer, Integer>();
    private final Object blockColorsLock = new Object();
    private volatile boolean blockColorsDirty;
    private volatile SymbolTable blockColorsLastSymbols;
    private int blockColorsGeneration;
    private WeakReference<Object> blockColorsAppliedTarget;
    private WeakReference<SymbolTable> blockColorsUnmappedSymbols;
    private final Set<Object> appliedBlockColorBlocks =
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
    private final HostWorldActions.EntityTypeResolver entityTypeResolver26 =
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
    private volatile boolean hasLastFogColor;
    private volatile float lastFogR;
    private volatile float lastFogG;
    private volatile float lastFogB;
    private final ConcurrentHashMap<String, Object> registeredBlocksById = new ConcurrentHashMap<String, Object>();
    private final ConcurrentHashMap<String, Object> registeredItemsById = new ConcurrentHashMap<String, Object>();
    private final Map<Object, Integer> blockRenderLayers =
        Collections.synchronizedMap(new IdentityHashMap<Object, Integer>());
    private final Map<Object, Integer> defIdByBlock =
        Collections.synchronizedMap(new IdentityHashMap<Object, Integer>());
    private volatile int registeredBlockCount;
    private volatile int registeredItemCount;
    private final HostCoreRuntime.HeldStackMetaResolver heldStackMetaResolver26 =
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
                ServerHandles sh = ensureServerHandles(stack);
                if (sh != null && sh.itemStackIsEmpty != null) {
                    try {
                        if ((boolean) sh.itemStackIsEmpty.invokeExact(stack)) {
                            return ComponentInternBridge.META_ID_EMPTY;
                        }
                    } catch (Throwable t) {
                        reportHookError("heldStackMeta26.isEmpty", t);
                        return ComponentInternBridge.META_ID_EMPTY;
                    }
                }
                return jeiItemResolver26.metaId(stack);
            }
        };
    private volatile boolean useOnTargetListenerInstalled;
    private volatile boolean placementHandlerInstalled;
    private static final int PENDING_PLACEMENT_FACE_CAP = 16;
    private static final int MAX_WATCHED_MOD_ANCHORS = 4096;
    private static final int MAX_PENDING_PORT_PROBES = 4096;
    private static final int MAX_PORT_PROBES_PER_TICK = 128;
    private final Object pendingFaceLock = new Object();
    private final boolean[] pendingFaceClient = new boolean[PENDING_PLACEMENT_FACE_CAP];
    private final int[] pendingFaceDim = new int[PENDING_PLACEMENT_FACE_CAP];
    private final long[] pendingFacePos = new long[PENDING_PLACEMENT_FACE_CAP];
    private final int[] pendingFaceVal = new int[PENDING_PLACEMENT_FACE_CAP];
    private final long[] pendingFaceThread = new long[PENDING_PLACEMENT_FACE_CAP];
    private final long[] pendingFaceTick = new long[PENDING_PLACEMENT_FACE_CAP];
    private int pendingFaceCursor;
    {
        Arrays.fill(pendingFaceVal, -1);
    }
    private final Object vanillaPortWatchLock = new Object();
    private final Set<PortMirrorContainer.PortKey> watchedModAnchors =
        new LinkedHashSet<PortMirrorContainer.PortKey>();
    private final Set<VanillaPortBusBridge.EndpointKey> pendingVanillaPortProbes =
        new LinkedHashSet<VanillaPortBusBridge.EndpointKey>();
    private int cancelledVanillaMouseMask;
    private final VanillaPortBusBridge.DeltaListener portBusDeltaListener26 =
        new VanillaPortBusBridge.DeltaListener() {
            @Override
            public void onInventoryDelta(VanillaPortBusBridge.InventoryDelta delta) {
                runtime.publishPortMirrorDelta(delta);
            }
        };
    private final HostCoreRuntime.JeiTransferGate jeiTransferGate26 =
        new HostCoreRuntime.JeiTransferGate() {
            @Override
            public boolean allowsVanillaRecipeTransfer(long senderPlayerId) {
                return allowsVanillaRecipeTransfer26(senderPlayerId);
            }
        };
    private final ProxyBlockFactory.PlacementHandler placementHandler26 =
        new ProxyBlockFactory.PlacementHandler() {
            @Override
            public Object computePlacementState(
                Object block, int defId, ProxyBlockFactory.BlockStateSpec spec,
                Object baseState, Object ctx, int versionTag
            ) {
                if (versionTag == HostAbi.MC_26_1_2 && ctx != null) {
                    recordPlacementFaceFromContext26(ctx);
                }
                return null;
            }
        };
    private final ProxyItemFactory.UseOnTargetListener useOnTargetListener26 =
        new ProxyItemFactory.UseOnTargetListener() {
            @Override
            public int onUseOn(
                int defId, long idHash, ProxyItemFactory.UseOnTarget target, Object useOnContext, int versionTag
            ) {
                if (versionTag != HostAbi.MC_26_1_2 || target == null) {
                    return 0;
                }
                long actorId = 0L;
                if (target.player != null) {
                    ServerHandles sh = ensureServerHandles(target.player);
                    if (sh != null) {
                        try {
                            actorId = readEntityId(sh, target.player);
                        } catch (Throwable t) {
                            reportHookError("useOnTarget26.player", t);
                        }
                    }
                }
                long itemHash = idHash;
                int count = 0;
                int metaId = ComponentInternBridge.META_ID_EMPTY;
                Object stack = target.itemStack;
                if (stack != null) {
                    ServerHandles sh = ensureServerHandles(stack);
                    if (sh != null) {
                        try {
                            boolean empty = sh.itemStackIsEmpty != null
                                && (boolean) sh.itemStackIsEmpty.invokeExact(stack);
                            if (!empty) {
                                count = sh.itemStackGetCount != null
                                    ? Math.max(0, (int) sh.itemStackGetCount.invokeExact(stack))
                                    : 1;
                            }
                        } catch (Throwable t) {
                            reportHookError("useOnTarget26.stack", t);
                        }
                    }
                    if (itemHash == 0L) {
                        itemHash = jeiItemResolver26.itemHash(stack);
                    }
                    metaId = jeiItemResolver26.metaId(stack);
                }
                if (target.hasHitPos) {
                    if (target.level != null && target.face >= 0 && target.face <= 5) {
                        try {
                            ServerHandles shL = ensureServerHandles(target.level);
                            boolean isCli = isClientSideLevel(shL, target.level);
                            int dim = resolveDimensionId(shL, target.level);
                            recordPlacementFace26(isCli, dim, offsetBlockPos64(target.pos64(), target.face),
                                target.face, Thread.currentThread().getId(), runtime.serverTickCount());
                        } catch (Throwable t) {
                            if (t instanceof VirtualMachineError) {
                                throw (VirtualMachineError) t;
                            }
                        }
                    }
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
    private volatile ClassLoader boundPatchBridgeLoader;
    private final Object patchCacheEpochLock = new Object();
    private volatile long lastComponentBridgeEpoch;
    private final ConcurrentHashMap<Integer, Object> hostPatchByMetaId = new ConcurrentHashMap<Integer, Object>();
    private final Map<Object, Integer> metaIdByHostPatch =
        Collections.synchronizedMap(new IdentityHashMap<Object, Integer>());
    private final List<Object> registeredCreativeItems = new ArrayList<Object>();
    private boolean creativeTabsDirty;
    private volatile Object creativeTabsSyncedConn;
    private volatile boolean registriesBootstrapped;
    private volatile boolean contentListenerFired;
    private volatile boolean renderLayersApplied;
    private volatile boolean proxyCallbacksInstalled;
    private final Set<Integer> appliedRenderLayerDefs = new LinkedHashSet<Integer>();
    private final Map<Object, Integer> jeiMenuRevisions =
        Collections.synchronizedMap(new WeakHashMap<Object, Integer>());
    private final HostCoreRuntime.JeiPayloadHandler jeiPayloadHandler26 =
        new HostCoreRuntime.JeiPayloadHandler() {
            @Override
            public boolean onJeiPayload(long senderPlayerId, String channel, byte[] payload, int off, int len) {
                return handleJeiCustomPayloadWithSender(null, senderPlayerId, senderPlayerId != 0L, channel, payload, off, len);
            }
        };
    private final HostCoreRuntime.JeiRecipeResolver defaultJeiRecipeResolver26 =
        new HostCoreRuntime.JeiRecipeResolver() {
            @Override
            public HostCoreRuntime.ResolvedJeiRecipe resolveRecipe(
                int recipeId, long categoryHash, VanillaJeiTransferBridge.VanillaMenuLayout layout
            ) {
                HostCoreRuntime.ResolvedJeiRecipe fromClot = runtime.resolveMrcpJeiRecipe(recipeId, categoryHash, layout);
                if (fromClot != null) {
                    return fromClot;
                }
                return resolveRecipeManagerRecipe26(recipeId, categoryHash, layout);
            }
        };
    private final HostCoreRuntime.NetS2cSender defaultNetS2cSender26 =
        new HostCoreRuntime.NetS2cSender() {
            @Override
            public boolean sendS2c(long playerEntityId, String channel, byte[] payload, int off, int len) {
                return sendPlayerNetS2c26(playerEntityId, channel, payload, off, len);
            }
        };
    private final Object jeiDefaultHandlesLock = new Object();
    private volatile JeiDefaultHandles26 jeiDefaultHandles;
    private final VanillaJeiTransferBridge.ItemIdentityResolver jeiItemResolver26 =
        new VanillaJeiTransferBridge.ItemIdentityResolver() {
            @Override
            public long itemHash(Object hostStack) {
                if (hostStack == null) {
                    return 0L;
                }
                ServerHandles sh = ensureServerHandles(hostStack);
                if (sh == null || sh.itemStackGetItem == null) {
                    return 0L;
                }
                try {
                    Object stackObj = hostStack;
                    JeiDefaultHandles26 jh = jeiDefaultHandles;
                    if (jh == null && "ItemStackTemplate".equals(stackObj.getClass().getSimpleName())) {
                        jh = ensureJeiDefaultHandles26(stackObj.getClass().getClassLoader());
                    }
                    if (jh != null && jh.clsItemStackTemplate != null && jh.clsItemStackTemplate.isInstance(stackObj)) {
                        if (jh.itemStackTemplateCreate == null) {
                            return 0L;
                        }
                        stackObj = jh.itemStackTemplateCreate.invokeExact(stackObj);
                        if (stackObj == null) {
                            return 0L;
                        }
                    }
                    if (sh.itemStackIsEmpty != null && (boolean) sh.itemStackIsEmpty.invokeExact(stackObj)) {
                        return 0L;
                    }
                    Object item = sh.itemStackGetItem.invokeExact(stackObj);
                    return item != null ? resolveItemHash(sh, item) : 0L;
                } catch (Throwable t) {
                    reportHookError("jeiItemResolver26.itemHash", t);
                    return 0L;
                }
            }

            @Override
            public int metaId(Object hostStack) {
                if (hostStack == null) {
                    return ComponentInternBridge.META_ID_EMPTY;
                }
                ServerHandles sh = ensureServerHandles(hostStack);
                if (sh == null || sh.itemStackGetComponentsPatch == null) {
                    return ComponentInternBridge.META_ID_EMPTY;
                }
                try {
                    Object patch = sh.itemStackGetComponentsPatch.invokeExact(hostStack);
                    if (patch == null || patch == sh.dataComponentPatchEmpty) {
                        return ComponentInternBridge.META_ID_EMPTY;
                    }
                    int id = internComponentPatch(patch);
                    return id == ComponentInternBridge.META_ID_INVALID ? ComponentInternBridge.META_ID_EMPTY : id;
                } catch (Throwable t) {
                    reportHookError("jeiItemResolver26.metaId", t);
                    return ComponentInternBridge.META_ID_EMPTY;
                }
            }

            @Override
            public Object createStack(long itemHash, int count, int metaId) {
                Object srv = resolveActiveServer();
                ServerHandles sh = ensureServerHandles(srv != null ? srv : minecraftInstance);
                if (sh == null || itemHash == 0L || count <= 0) {
                    return null;
                }
                try {
                    return buildItemStack(sh, itemHash, count, metaId);
                } catch (Throwable t) {
                    reportHookError("jeiItemResolver26.createStack", t);
                    return null;
                }
            }
        };
    private volatile boolean loggedPossibleStatesMissing;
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

    /** Creates a Minecraft 26.1.2 adapter backed by {@code runtime}. */
    public MinecraftAdapter26(HostCoreRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.diag = runtime.diagnostics();
        this.lastComponentBridgeEpoch = runtime.componentBridge().clearEpoch();
        ShaderGbufferBridge gb = runtime.shaderGbufferBridge();
        if (gb != null) {
            gb.setFastHostStateRestore(true);
        }
    }

    /** Returns the currently installed adapter, or {@code null} when none is active. */
    public static MinecraftAdapter26 active() {
        return active;
    }

    /** Returns the underlying {@link HostCoreRuntime}. */
    public HostCoreRuntime runtime() {
        return runtime;
    }

    /** Returns {@code true} while this adapter is installed as the active 26.1.2 receiver. */
    public boolean isInstalled() {
        return installed;
    }

    /** Installs this adapter as the active trampoline target, command handler, and bridge dispatcher. */
    public synchronized void install() {
        if (installed) {
            return;
        }
        if (!runtime.isBridgeInstalled()) {
            runtime.installIntoBridge();
        }
        this.previousDispatcher = MarrowBridge.dispatcher;
        MarrowBridge.dispatcher = this;
        runtime.setServerCommandListener(this);
        runtime.setClientCommandListener(this);
        runtime.setJeiPayloadHandler(jeiPayloadHandler26);
        runtime.setJeiTransferGate(jeiTransferGate26);
        runtime.installDefaultJeiRecipeResolver(defaultJeiRecipeResolver26);
        runtime.installDefaultNetS2cSender(defaultNetS2cSender26);
        runtime.setShaderDisableListener(shadowDisableCallback);
        runtime.setSoundPlayer(soundPlayer);
        runtime.syncProxyFactories();
        installProxyBlockCallbacks();

        OffHeapRegion frame = runtime.hostFrame();
        frame.putInt(HostAbi.HF_MC_VERSION_ID, HostAbi.MC_26_1_2);
        int flags = frame.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_CORE_GL;
        frame.putInt(HostAbi.HF_HOST_FLAGS, flags);
        frame.putInt(HostAbi.HF_DEPTH_IS_RBO, 0);
        long caps = frame.getLong(HostAbi.HF_HOST_CAPS_MASK)
            | HostAbi.HCAP_TERRAIN_HOOK
            | HostAbi.HCAP_PLAYER_INV
            | HostAbi.HCAP_MULTIPLAYER;
        frame.putLong(HostAbi.HF_HOST_CAPS_MASK, caps);
        ensureChunkIngestRing();
        ensurePlayerInvRegion();

        quitRequested = false;
        active = this;
        MarrowBridge.setBridge26(bridge26);
        installed = true;
    }

    /** Uninstalls this adapter, restoring the prior {@link MarrowBridge} dispatcher. */
    public synchronized void uninstall() {
        installed = false;
        if (MarrowBridge.bridge26 == bridge26) {
            MarrowBridge.setBridge26(null);
        }
        if (active == this) {
            active = null;
        }
        prevSynthMouseButtons = 0;
        prevSynthKeyE = false;
        prevSynthKeyEsc = false;
        prevSynthKeyF1 = false;
        dispatchingSyntheticKey = false;
        marrowScreenOpen = false;
        marrowScreenId = 0;
        reloadOverlayActive = false;
        creativeTabsSyncedConn = null;
        cachedEyeBlockPos = null;
        cachedEyeBlockPosLoader = null;
        quitRequested = false;
        if (MarrowBridge.dispatcher == this) {
            MarrowBridge.dispatcher = previousDispatcher;
        }
        previousDispatcher = null;
        runtime.setServerCommandListener(null);
        runtime.setClientCommandListener(null);
        if (runtime.jeiPayloadHandler() == jeiPayloadHandler26) {
            runtime.setJeiPayloadHandler(null);
        }
        if (runtime.jeiTransferGate() == jeiTransferGate26) {
            runtime.setJeiTransferGate(null);
        }
        runtime.clearDefaultJeiRecipeResolver(defaultJeiRecipeResolver26);
        runtime.clearDefaultNetS2cSender(defaultNetS2cSender26);
        jeiMenuRevisions.clear();
        jeiDefaultHandles = null;
        resetNetPayloadBridge();
        resetKeybindRegistrationState();
        resetBlockColorRegistrationState();
        this.lastMcPauseScreen = -1;
        resetMcScreenTypeFlagsOnTeardown();
        this.mcntKeybindsFromClot = false;
        runtime.setShaderDisableListener(null);
        requestDestroyShadowResources(true);
        renderThread = null;
        runtime.setSoundPlayer(null);
        clearUseOnTargetListener26();
        clearPlacementHandler26();
        clearPendingPlacementFaces26();
        clearVanillaPortWatches26();
        this.cancelledVanillaMouseMask = 0;
        if (proxyCallbacksInstalled) {
            proxyCallbacksInstalled = false;
            ProxyBlockFactory.setPosResolver(null);
            ProxyBlockFactory.setStackCodec(null);
        }
        runtime.setBlockDefIdResolver(null);
        if (runtime.heldStackMetaResolver() == heldStackMetaResolver26) {
            runtime.setHeldStackMetaResolver(null);
        }
        runtime.portStore().setChangeListener(null);
        activeSoundVoices.clear();
        hasLastFogColor = false;
        detachVesselSuiteReaders();
    }

    /** Pre-binds client-side {@link MethodHandle}s strictly via {@link SymbolTable} against {@code loader}. */
    public synchronized boolean bindClientHandles(ClassLoader loader) {
        if (loader == null) {
            return false;
        }
        ClientHandles existing = clientHandles;
        if (existing != null && existing.loader == loader) {
            return true;
        }
        ClientHandles built = new ClientHandles(loader, runtime.symbolTable(), diag);
        clientHandles = built;
        return built.coreBound;
    }

    /** Pre-binds server-side {@link MethodHandle}s strictly via {@link SymbolTable} against {@code loader}. */
    public synchronized boolean bindServerHandles(ClassLoader loader) {
        if (loader == null) {
            return false;
        }
        ServerHandles existing = serverHandles;
        if (existing != null && existing.loader == loader) {
            return true;
        }
        ServerHandles built = new ServerHandles(loader, runtime.symbolTable(), diag);
        serverHandles = built;
        itemIndexBuilt = false;
        soundIndexBuilt = false;
        bindModernPatchBridgeOnce(built);
        return built.coreBound;
    }

    // Optional observer setters.
    public void setSectionDirtyListener(SectionDirtyListener listener) {
        this.sectionDirtyListener = listener;
    }

    public void setContentRegistrationListener(ContentRegistrationListener listener) {
        this.contentRegistrationListener = listener;
    }

    public void setCustomPayloadListener(CustomPayloadListener listener) {
        this.customPayloadListener = listener;
    }

    public void setDynamicFpsListener(DynamicFpsListener listener) {
        this.dynamicFpsListener = listener;
    }

    public void setBlockStateResolver(BlockStateResolver resolver) {
        this.blockStateResolver = resolver;
    }

    public void setComponentPatchSerializer(ComponentPatchSerializer serializer) {
        this.componentPatchSerializer = serializer;
    }

    public void setClientLevelListener(ClientLevelListener listener) {
        this.clientLevelListener = listener;
    }

    /** Returns {@code true} when the GLFW window is focused (dynamicfps state). */
    public boolean isWindowFocused() {
        return windowFocused;
    }

    /** Returns {@code true} when the GLFW window is iconified/minimized (dynamicfps state). */
    public boolean isWindowIconified() {
        return windowIconified;
    }

    /** Returns {@code true} while executing inside {@code Minecraft.renderFrame(boolean)}. */
    public boolean isInRenderFrame() {
        return inRenderFrame;
    }

    /** Returns {@code true} when rendering should be throttled (unfocused or iconified). */
    public boolean shouldThrottleRender() {
        return !windowFocused || windowIconified;
    }

    /** Returns the most recently observed GLFW window handle ({@code 0} when unknown). */
    public long windowHandle() {
        return windowHandle;
    }

    /** Returns {@code true} while a Marrow-owned GUI screen is open on this client. */
    public boolean isMarrowScreenOpen() {
        return marrowScreenOpen;
    }

    /** Returns the currently tracked Marrow screen ID ({@code 0} when closed). */
    public int marrowScreenId() {
        return marrowScreenId;
    }

    /** Returns {@code true} once {@code OUT_QUIT} has triggered {@code Minecraft.stop()}. */
    public boolean isQuitRequested() {
        return quitRequested;
    }

    /** Returns the most recently observed GL texture ID for the terrain atlas. */
    public int cachedTerrainAtlasTexId() {
        return cachedTerrainAtlasTexId;
    }

    /** Returns the most recently observed GL texture ID for the lightmap texture. */
    public int cachedLightmapTexId() {
        return cachedLightmapTexId;
    }

    /** Returns the tracked {@code ServerPlayer} instance for {@code entityId}, or {@code null}. */
    public Object getTrackedPlayer(long entityId) {
        return serverPlayers.get(Long.valueOf(entityId));
    }

    /** Returns the count of currently tracked online {@code ServerPlayer} instances. */
    public int trackedPlayerCount() {
        return serverPlayers.size();
    }

    /** Returns the tracked {@code ServerLevel} instance for {@code dim}, or {@code null}. */
    public Object getTrackedLevel(int dim) {
        return serverLevelsByDim.get(Integer.valueOf(dim));
    }

    /** Manually registers a {@code ServerLevel} for {@code dim} (useful when attaching mid-session or testing). */
    public void registerServerLevel(int dim, Object serverLevel) {
        if (serverLevel != null) {
            serverLevelsByDim.put(Integer.valueOf(dim), serverLevel);
        }
    }

    /** Registers a known item instance for {@code idString} so inventory commands can reconstruct stacks. */
    public long registerItem(String idString, Object item) {
        Objects.requireNonNull(idString, "idString");
        Objects.requireNonNull(item, "item");
        long hash = ComponentInternBridge.xxh64(idString);
        itemHashCache.put(item, Long.valueOf(hash));
        itemByHash.put(Long.valueOf(hash), item);
        itemNameByObj.put(item, idString);
        HostWorldActions.ReflectiveItemStackResolver waResolver = this.worldActionsResolver;
        if (waResolver != null) {
            waResolver.registerItem(idString, item);
        }
        return hash;
    }

    /** Returns the lazily created {@link HostWorldActions} instance, or {@code null} without mappings. */
    public HostWorldActions worldActions() {
        Object srv = serverInstance;
        return ensureWorldActions(srv != null ? srv : minecraftInstance);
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
            bindServerHandles(cl);
        }
        synchronized (worldActionsLock) {
            existing = this.worldActions;
            if (existing != null) {
                return existing;
            }
            HostWorldActions.ReflectiveItemStackResolver resolver =
                new HostWorldActions.ReflectiveItemStackResolver(
                    HostAbi.MC_26_1_2, sym, cl, runtime.componentBridge(),
                    runtime.modernComponentSerializer(), null, diag);
            for (Map.Entry<String, Object> e : registeredItemsById.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    resolver.registerItem(e.getKey(), e.getValue());
                }
            }
            for (Map.Entry<Long, Object> e : itemByHash.entrySet()) {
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
            HostWorldActions created = new HostWorldActions(HostAbi.MC_26_1_2, sym, cl, resolver, diag);
            this.worldActions = created;
            return created;
        }
    }

    /** Sets the active {@code Minecraft} instance directly (for tests or early attach). */
    public void attachMinecraft(Object mc) {
        if (mc != null) {
            this.minecraftInstance = mc;
            ensureClientHandles(mc);
            if (!runtime.isDedicatedServer()) {
                maybeRegisterKeybinds(clientHandles, mc, mc.getClass().getClassLoader());
            }
        }
    }

    /** Sets the active {@code MinecraftServer} instance directly (for tests or early attach). */
    private void clearPendingDrops() {
        hasPendingDrops = false;
        HostWorldActions hwa = this.worldActions;
        if (hwa != null) {
            hwa.onWorldUnload();
        }
    }

    public void attachServer(Object server) {
        if (server != null) {
            Object prev = this.serverInstance;
            if (prev != null && prev != server) {
                clearPendingDrops();
            }
            this.serverInstance = server;
            ensureServerHandles(server);
        }
    }

    // -------------------------------------------------------------------------
    // Public static trampolines referenced by Mc26PatchPlan
    // -------------------------------------------------------------------------

    /** Returns the off-heap native address of the mirrored 42-slot player inventory buffer, or {@code 0L}. */
    public long playerInvRegionAddress() {
        OffHeapRegion r = localPlayerInvRegion;
        return r != null ? r.address() : 0L;
    }

    /** Returns the number of custom blocks registered via {@link #onRegisterContentHook()}. */
    public int registeredBlockCount() {
        return registeredBlockCount;
    }

    /** Returns the number of custom items registered via {@link #onRegisterContentHook()}. */
    public int registeredItemCount() {
        return registeredItemCount;
    }

    /** Returns the total number of chunk sections written to {@link ChunkIngestBridge}. */
    public long chunkSectionsIngested() {
        return chunkSectionsIngested;
    }

    /** Returns the total number of chunk/section unload records written to {@link ChunkIngestBridge}. */
    public long chunkUnloadsEmitted() {
        return chunkUnloadsEmitted;
    }

    /** Returns the signed count moved by the most recent {@code CMD_STORAGE_TRANSFER}. */
    public long lastStorageTransferMoved() {
        return lastStorageTransferMoved;
    }

    /** Returns the total number of {@code CMD_SOUND} commands dispatched to the client sound player. */
    public long soundsDispatched() {
        return soundsDispatched;
    }

    /** Returns the current number of tracked looping sound voices. */
    public int activeVoiceCount() {
        return activeSoundVoices.size();
    }

    /**
     * Pre-window trampoline invoked strictly before {@code GLFW.glfwCreateWindow}.
     * Sets {@code GLFW_VISIBLE = GLFW_FALSE} when the active runtime runs headless.
     */
    public static void onBeforeCreateWindow() {
        MinecraftAdapter26 a = active;
        if (a != null && a.runtime.isHeadless()) {
            a.applyHeadlessWindowHint();
        }
    }

    /**
     * Static trampoline wrapping {@code PackRepository}'s {@code RepositorySource[]} array
     * with Marrow's {@link VirtualPackV2} source for both client resources and server datapacks.
     */
    public static Object[] onWrapPackSources(Object[] sources) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return sources;
        }
        return a.wrapPackSources(sources, HostAbi.MC_26_1_2);
    }

    public static void onMinecraftInit(Object mc) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleMinecraftInit(mc);
            } catch (Throwable t) {
                a.reportHookError("mc.init", t);
            }
        }
    }

    public static void onClientTickHook(Object mc) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleClientTick(mc);
            } catch (Throwable t) {
                a.reportHookError("mc.tick", t);
            }
        }
    }

    public static void onRunTickHead(Object mc, boolean advanceTime) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRunTickHead(mc, advanceTime);
            } catch (Throwable t) {
                a.reportHookError("mc.runTick.head", t);
            }
        }
    }

    public static void onRunTickTail(Object mc, boolean advanceTime) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRunTickTail(mc, advanceTime);
            } catch (Throwable t) {
                a.reportHookError("mc.runTick.tail", t);
            }
        }
    }

    public static void onRenderFrameHead(Object mc, boolean renderLevel) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRenderFrameHead(mc, renderLevel);
            } catch (Throwable t) {
                a.reportHookError("mc.renderFrame.head", t);
            }
        }
    }

    public static void onPreFlipFrame(Object mc) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handlePreFlipFrame(mc);
            } catch (Throwable t) {
                a.reportHookError("mc.renderFrame.preFlip", t);
            }
        }
    }

    public static void onRenderFrameTail(Object mc, boolean renderLevel) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRenderFrameTail(mc, renderLevel);
            } catch (Throwable t) {
                a.reportHookError("mc.renderFrame.tail", t);
            }
        }
    }

    public static void onResizeDisplay(Object mc) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleResizeDisplay(mc);
            } catch (Throwable t) {
                a.reportHookError("mc.resizeGui", t);
            }
        }
    }

    public static void onMinecraftClose(Object mc) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleShutdown(mc);
            } catch (Throwable t) {
                a.reportHookError("mc.close", t);
            }
        }
    }

    public static void onSetLevel(Object mc, Object level) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleSetLevel(mc, level);
            } catch (Throwable t) {
                a.reportHookError("mc.setLevel", t);
            }
        }
    }

    public static boolean onStartUseItem(Object mc) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        try {
            return a.handleStartUseItem(mc);
        } catch (Throwable t) {
            a.reportHookError("mc.startUseItem", t);
            return false;
        }
    }

    public static void onLevelRenderTail(
        Object levelRenderer,
        Object deltaTracker,
        Object cameraRenderState,
        Object modelViewMatrix,
        Object chunkSectionsToRender
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleLevelRenderTail(
                    levelRenderer, deltaTracker, cameraRenderState, modelViewMatrix, chunkSectionsToRender);
            } catch (Throwable t) {
                a.reportHookError("levelRenderer.renderLevel.tail", t);
            }
        }
    }

    public static void onSectionDirty(Object levelRenderer, int sx, int sy, int sz) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleSectionDirty(levelRenderer, sx, sy, sz, false);
            } catch (Throwable t) {
                a.reportHookError("levelRenderer.setSectionDirty", t);
            }
        }
    }

    public static void onSectionDirtyImmediate(Object levelRenderer, int sx, int sy, int sz, boolean immediate) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleSectionDirty(levelRenderer, sx, sy, sz, immediate);
            } catch (Throwable t) {
                a.reportHookError("levelRenderer.setSectionDirty4", t);
            }
        }
    }

    public static boolean onTerrainDraw(Object sections, Object group, Object sampler) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        try {
            return a.handleTerrainDraw(sections, group, sampler);
        } catch (Throwable t) {
            a.reportHookError("chunkSections.renderGroup", t);
            return false;
        }
    }

    public static void onGameRenderLevelHead(Object gameRenderer, Object deltaTracker) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleGameRenderLevelHead(gameRenderer, deltaTracker);
            } catch (Throwable t) {
                a.reportHookError("gameRenderer.renderLevel.head", t);
            }
        }
    }

    public static void onGameRenderLevelTail(Object gameRenderer, Object deltaTracker) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleGameRenderLevelTail(gameRenderer, deltaTracker);
            } catch (Throwable t) {
                a.reportHookError("gameRenderer.renderLevel.tail", t);
            }
        }
    }

    public static void onExtractCamera(
        Object gameRenderer, Object deltaTracker, float partialTick, float fovPartialTick
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleExtractCamera(gameRenderer, deltaTracker, partialTick);
            } catch (Throwable t) {
                a.reportHookError("gameRenderer.extractCamera.tail", t);
            }
        }
    }

    public static void onGameRendererResize(Object gameRenderer, int width, int height) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleGameRendererResize(gameRenderer, width, height);
            } catch (Throwable t) {
                a.reportHookError("gameRenderer.resize", t);
            }
        }
    }

    public static float redirectGetFov(Object camera) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                return a.handleRedirectGetFov(camera);
            } catch (Throwable t) {
                a.reportHookError("gameRenderer.getFovRedirect", t);
            }
        }
        return invokeFallbackGetFov(camera);
    }

    public static void onCameraUpdate(Object camera, Object deltaTracker) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleCameraUpdate(camera, deltaTracker);
            } catch (Throwable t) {
                a.reportHookError("camera.update.tail", t);
            }
        }
    }

    public static void onCameraExtractRenderState(Object camera, Object cameraRenderState, float partialTick) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleCameraExtractRenderState(camera, cameraRenderState, partialTick);
            } catch (Throwable t) {
                a.reportHookError("camera.extractRenderState.tail", t);
            }
        }
    }

    public static void redirectSetupPerspective(
        Object projection, float zNear, float zFar, float fov, float width, float height
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRedirectSetupPerspective(projection, zNear, zFar, fov, width, height);
                return;
            } catch (Throwable t) {
                a.reportHookError("camera.setupPerspective", t);
            }
        }
        invokeFallbackSetupPerspective(projection, zNear, zFar, fov, width, height);
    }

    public static void onHudCachePre(Object gui, Object graphics, Object deltaTracker) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleHudCachePre(gui, deltaTracker);
            } catch (Throwable t) {
                a.reportHookError("gui.extractRenderState.head", t);
            }
        }
    }

    public static void onGuiExtractTail(Object gui, Object graphics, Object deltaTracker) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleGuiExtractTail(gui, deltaTracker);
            } catch (Throwable t) {
                a.reportHookError("gui.extractRenderState.tail", t);
            }
        }
    }

    public static boolean onKeyPress(Object handler, long window, int action, Object keyEvent) {
        MinecraftAdapter26 a = active;
        if (a == null || a.dispatchingSyntheticKey) {
            return false;
        }
        if (window != 0L) {
            a.windowHandle = window;
        }
        try {
            return a.handleKeyPress(handler, action, keyEvent);
        } catch (Throwable t) {
            a.reportHookError("keyboard.keyPress", t);
            return false;
        }
    }

    public static boolean onCharTyped(Object handler, long window, Object charEvent) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        if (window != 0L) {
            a.windowHandle = window;
        }
        try {
            return a.handleCharTyped(handler, charEvent);
        } catch (Throwable t) {
            a.reportHookError("keyboard.charTyped", t);
            return false;
        }
    }

    public static void onMouseMove(Object handler, long window, double xpos, double ypos) {
        if (HostWorldActions.isCurrentThreadDispatchingSyntheticMouse()) {
            return;
        }
        MinecraftAdapter26 a = active;
        if (a != null) {
            if (window != 0L) {
                a.windowHandle = window;
            }
            try {
                a.handleMouseMove(xpos, ypos);
            } catch (Throwable t) {
                a.reportHookError("mouse.onMove", t);
            }
        }
    }

    public static boolean onMouseButton(Object handler, long window, Object buttonInfo, int action) {
        if (HostWorldActions.isCurrentThreadDispatchingSyntheticMouse()) {
            return false;
        }
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        if (window != 0L) {
            a.windowHandle = window;
        }
        try {
            return a.handleMouseButton(handler, buttonInfo, action);
        } catch (Throwable t) {
            a.reportHookError("mouse.onButton", t);
            return false;
        }
    }

    public static boolean onMouseScroll(Object handler, long window, double xoffset, double yoffset) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        if (window != 0L) {
            a.windowHandle = window;
        }
        try {
            return a.handleMouseScroll(xoffset, yoffset);
        } catch (Throwable t) {
            a.reportHookError("mouse.onScroll", t);
            return false;
        }
    }

    public static void onWindowFocus(Object window, long handle, boolean focused) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            if (handle != 0L) {
                a.windowHandle = handle;
            }
            try {
                a.handleWindowFocus(window, focused);
            } catch (Throwable t) {
                a.reportHookError("window.onFocus", t);
            }
        }
    }

    public static void onWindowIconify(Object window, long handle, boolean iconified) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            if (handle != 0L) {
                a.windowHandle = handle;
            }
            try {
                a.handleWindowIconify(window, iconified);
            } catch (Throwable t) {
                a.reportHookError("window.onIconify", t);
            }
        }
    }

    public static void onFramebufferResize(Object window, long handle, int width, int height) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            if (handle != 0L) {
                a.windowHandle = handle;
            }
            try {
                a.handleFramebufferResize(window, width, height);
            } catch (Throwable t) {
                a.reportHookError("window.onFramebufferResize", t);
            }
        }
    }

    public static void onServerLoadLevel(Object server) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleServerLoadLevel(server);
            } catch (Throwable t) {
                a.reportHookError("server.loadLevel", t);
            }
        }
    }

    public static void onServerTickHook(Object server, Object haveTime) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleServerTick(server);
            } catch (Throwable t) {
                a.reportHookError("server.tickServer", t);
            }
        }
    }

    public static void onSaveEverything(Object server, boolean suppressLog, boolean flush, boolean forced) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleSaveEverything(server);
            } catch (Throwable t) {
                a.reportHookError("server.saveEverything", t);
            }
        }
    }

    public static void onStopServer(Object server) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleStopServer(server);
            } catch (Throwable t) {
                a.reportHookError("server.stopServer", t);
            }
        }
    }

    public static void onServerLevelTick(Object serverLevel, Object haveTime) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleServerLevelTick(serverLevel);
            } catch (Throwable t) {
                a.reportHookError("serverLevel.tick", t);
            }
        }
    }

    public static void onBlockStateChange(Object serverLevel, Object pos, Object oldState, Object newState) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleBlockStateChange(serverLevel, pos, oldState, newState);
            } catch (Throwable t) {
                a.reportHookError("serverLevel.updatePOIOnBlockStateChange", t);
            }
        }
    }

    public static void onChunkLoad(Object serverLevel, Object chunk) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleChunkEvent(HostAbi.EV_CHUNK_LOAD, HostAbi.HOOK_CHUNK_LOAD, serverLevel, chunk);
            } catch (Throwable t) {
                a.reportHookError("serverLevel.startTickingChunk", t);
            }
        }
    }

    public static void onChunkUnload(Object serverLevel, Object chunk) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleChunkEvent(HostAbi.EV_CHUNK_UNLOAD, HostAbi.HOOK_CHUNK_UNLOAD, serverLevel, chunk);
            } catch (Throwable t) {
                a.reportHookError("serverLevel.unload", t);
            }
        }
    }

    public static void onLevelSetBlock(Object level, Object pos, Object newState, int flags, int recursionLeft) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleLevelSetBlock(level, pos, newState);
            } catch (Throwable t) {
                a.reportHookError("level.setBlock", t);
            }
        }
    }

    public static void onPlayerJoinHook(Object playerList, Object connection, Object serverPlayer, Object cookie) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handlePlayerJoin(serverPlayer);
            } catch (Throwable t) {
                a.reportHookError("playerList.placeNewPlayer", t);
            }
        }
    }

    public static void onPlayerLeaveHook(Object playerList, Object serverPlayer) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handlePlayerLeave(serverPlayer);
            } catch (Throwable t) {
                a.reportHookError("playerList.remove", t);
            }
        }
    }

    public static void onCustomPayload(Object listener, Object packet) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleCustomPayload(listener, packet);
            } catch (Throwable t) {
                a.reportHookError("net.handleCustomPayload", t);
            }
        }
    }

    public static Object redirectUseItemOn(
        Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                return a.handleRedirectUseItemOn(gameMode, player, level, stack, hand, hitResult);
            } catch (Throwable t) {
                a.reportHookError("net.redirectUseItemOn", t);
            }
        }
        return invokeFallbackUseItemOn(gameMode, player, level, stack, hand, hitResult);
    }

    public static void onUseItemOnHead(
        Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleUseItemOnHead(player, level, stack, hand, hitResult);
            } catch (Throwable t) {
                a.reportHookError("gameMode.useItemOn", t);
            }
        }
    }

    public static boolean onDestroyBlockHead(Object gameMode, Object pos) {
        MinecraftAdapter26 a = active;
        if (a == null) {
            return false;
        }
        try {
            return a.handleDestroyBlockHead(gameMode, pos);
        } catch (Throwable t) {
            a.reportHookError("gameMode.destroyBlock.head", t);
            return false;
        }
    }

    public static void onDestroyBlockTail(Object gameMode, Object pos) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleDestroyBlockTail();
            } catch (Throwable t) {
                a.reportHookError("gameMode.destroyBlock.tail", t);
            }
        }
    }

    public static void onRegisterContentHook() {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleRegisterContent();
            } catch (Throwable t) {
                a.reportHookError("registries.bootStrap", t);
            }
        }
    }

    public static void onModelReloadBegin(Object modelManager) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.runtime.beginResourceReload();
            } catch (Throwable t) {
                a.reportHookError("modelManager.reload", t);
            }
        }
    }

    public static void onModelApplyTail(Object modelManager, Object reloadState) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleModelApplyTail(modelManager);
            } catch (Throwable t) {
                a.reportHookError("modelManager.apply", t);
            }
        }
    }

    public static void onComputeFogColor(
        Object fogRenderer,
        Object camera,
        float partialTick,
        Object level,
        int renderDistanceChunks,
        float darkenWorldAmount,
        Object outColor
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleComputeFogColor(fogRenderer, camera, outColor);
            } catch (Throwable t) {
                a.reportHookError("fog.computeFogColor", t);
            }
        }
    }

    public static void onSetupFog(
        Object fogRenderer,
        Object camera,
        int renderDistanceChunks,
        Object deltaTracker,
        float darkenWorldAmount,
        Object level
    ) {
        MinecraftAdapter26 a = active;
        if (a != null) {
            try {
                a.handleSetupFog(fogRenderer, camera, renderDistanceChunks);
            } catch (Throwable t) {
                a.reportHookError("fog.setupFog", t);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Client-side hook implementations
    // -------------------------------------------------------------------------

    private void applyAdapterHostFlags() {
        OffHeapRegion frame = runtime.hostFrame();
        frame.putInt(HostAbi.HF_MC_VERSION_ID, HostAbi.MC_26_1_2);
        int hostFlags = frame.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_CORE_GL;
        if (splashDone) {
            hostFlags |= HostAbi.HOST_FLAG_SPLASH_DONE;
        }
        frame.putInt(HostAbi.HF_HOST_FLAGS, hostFlags);
        frame.putInt(HostAbi.HF_DEPTH_IS_RBO, 0);
        long caps = frame.getLong(HostAbi.HF_HOST_CAPS_MASK)
            | HostAbi.HCAP_TERRAIN_HOOK
            | HostAbi.HCAP_PLAYER_INV
            | HostAbi.HCAP_MULTIPLAYER;
        frame.putLong(HostAbi.HF_HOST_CAPS_MASK, caps);
    }

    private void handleMinecraftInit(Object mc) throws Throwable {
        this.lastMcPauseScreen = -1;
        if (mc != null) {
            this.minecraftInstance = mc;
            runtime.setClientInstance(mc);
            ensureClientHandles(mc);
            ensureServerHandles(mc);
        }
        runtime.setSoundPlayer(soundPlayer);
        applyAdapterHostFlags();
        ensureChunkIngestRing();
        ensurePlayerInvRegion();
        if (mc != null) {
            try {
                extractViewportAndTargets(mc);
            } catch (IllegalStateException e) {
                logOnceInfo("AD26_TARGETS_NOT_READY",
                    "Render targets not yet initialized during client init; retrying next frame: " + e.getMessage());
            }
        }
        if (runtime.backend().isBound() && !runtime.isInitialized() && !runtime.isShutdown()) {
            long procLoader = lookupGlfwProcLoader(mc != null ? mc.getClass().getClassLoader() : null);
            if (!runtime.init(procLoader)) {
                return;
            }
            applyAdapterHostFlags();
            if (mc != null && procLoader == 0L) {
                runtime.setClientInstance(mc);
            }
        }
        if (!runtime.isDedicatedServer()) {
            resetMcScreenTypeFlagsOnInit();
        }
        clientInitDone = true;
        if (mc != null) {
            refreshTerrainAtlasFromMinecraft(mc);
            refreshLightmapFromMinecraft(mc);
        }
        ClassLoader initCl = mc != null ? mc.getClass().getClassLoader() : resolveGameClassLoader();
        if (!runtime.isDedicatedServer()) {
            attachVesselSuiteReaders(initCl, clientHandles, serverHandles);
        }
        applyClientRenderLayersIfNeeded(initCl);
        if (!runtime.isDedicatedServer()) {
            registerEntityClientRenderersIfNeeded(initCl);
            refreshKeybindsFromMcntIfNeeded();
            maybeRegisterKeybinds(clientHandles, mc, initCl);
            maybeRegisterBlockColors(mc, initCl);
        }
        publishVanillaRegistryCatalogIfNeeded(initCl);
        lastFrameNs = System.nanoTime();
    }

    /**
     * Initializes the native runtime on dedicated servers (or headless server runs) that skip
     * client initialization. Idempotent and safe to call on every server lifecycle entrypoint.
     */
    private synchronized void ensureServerRuntimeInit() {
        ensureChunkIngestRing();
        ensurePlayerInvRegion();
        if (runtime.backend().isBound() && !runtime.isInitialized() && !runtime.isShutdown()) {
            applyAdapterHostFlags();
            if (runtime.init(0L)) {
                applyAdapterHostFlags();
            }
        }
    }

    private void handleRunTickHead(Object mc, boolean advanceTime) throws Throwable {
        this.renderThread = Thread.currentThread();
        shadowPassRanThisFrame = false;
        shaderEnvSyncedThisFrame = false;
        if (shadowDestroyPending) {
            requestDestroyShadowResources(false);
        }
        if (!clientInitDone && mc != null) {
            handleMinecraftInit(mc);
        } else if (mc != null) {
            this.minecraftInstance = mc;
            ensureClientHandles(mc);
        }
        long now = System.nanoTime();
        float dt = lastFrameNs == 0L ? 0.0f : (float) ((now - lastFrameNs) * 1.0e-9d);
        lastFrameNs = now;
        shaderEnvFrameSeq++;
        runtime.hostFrame().putFloat(HostAbi.HF_DT_SEC, dt);
        if (mc != null) {
            extractViewportAndTargets(mc);
            syncHideGui(clientHandles, mc);
            if (runtime.isShaderPackActive()) {
                extractShaderEnvironment(mc);
            }
        }
        Object activeMc = mc != null ? mc : minecraftInstance;
        ClientHandles ch = clientHandles;
        Object vanillaScreen = (activeMc != null && ch != null && ch.mcScreen != null)
            ? ch.mcScreen.invokeExact(activeMc) : null;
        boolean screenOpen = vanillaScreen != null || isMarrowScreenOpen();
        if (screenOpen) {
            prevSynthMouseButtons = 0;
        }
        runtime.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, screenOpen ? 1 : 0);
        syncMcPauseScreen(ch, vanillaScreen);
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

    private void handleRunTickTail(Object mc, boolean advanceTime) {
        boolean wasMarrowScreenOpen = this.marrowScreenOpen;
        int out;
        try {
            out = runtime.onFrameEnd(mc);
        } finally {
            shaderEnvSyncedThisFrame = false;
            runtime.onShaderFrameEnd();
        }
        applyClientControlOutputs(mc, out, wasMarrowScreenOpen);
    }

    private void handleClientTick(Object mc) throws Throwable {
        if (mc != null) {
            this.minecraftInstance = mc;
            ClientHandles ch = ensureClientHandles(mc);
            if (ch != null) {
                Object screen = (ch.mcScreen != null) ? ch.mcScreen.invokeExact(mc) : null;
                pollResourceReloadAndSplash(ch, mc, screen);
                syncMcPauseScreen(ch, screen);
                maybeRegisterKeybinds(ch, mc, mc.getClass().getClassLoader());
                maybeRegisterBlockColors(mc, mc.getClass().getClassLoader());
                maybePopulateCreativeTabsOnTick(ch, mc);
            }
            extractClientPlayerState(mc);
        }
        boolean wasMarrowScreenOpen = this.marrowScreenOpen;
        int pending = consumeFrameOut();
        int out = pending | runtime.onClientTick(mc, HostAbi.MC_26_1_2) | consumeFrameOut();
        applyClientControlOutputs(mc, out, wasMarrowScreenOpen);
        if ((out & HostAbi.OUT_MOVEMENT_OVERRIDE) == 0) {
            prevSynthMouseButtons = 0;
            prevSynthKeyE = false;
            prevSynthKeyEsc = false;
            prevSynthKeyF1 = false;
        }
        ensureCursorReleasedWhileScreenOpen();
    }

    private void handleRenderFrameHead(Object mc, boolean renderLevel) throws Throwable {
        inRenderFrame = true;
        if (mc != null) {
            this.minecraftInstance = mc;
            ensureClientHandles(mc);
            if (atlasDirty) {
                refreshTerrainAtlasFromMinecraft(mc);
            }
            refreshLightmapFromMinecraft(mc);
        }
    }

    private void handlePreFlipFrame(Object mc) throws Throwable {
        Object activeMc = mc != null ? mc : minecraftInstance;
        if (activeMc != null) {
            ClientHandles ch = clientHandles != null ? clientHandles : ensureClientHandles(activeMc);
            Object screen = (ch != null && ch.mcScreen != null) ? ch.mcScreen.invokeExact(activeMc) : null;
            runtime.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, (screen != null || isMarrowScreenOpen()) ? 1 : 0);
            syncMcPauseScreen(ch, screen);
        }
        long curFrame = runtime.frameCount();
        if (hudDispatchedFrame != curFrame) {
            hudDispatchedFrame = curFrame;
            float pt = readPartialTickFromMinecraft(mc);
            boolean wasMarrowScreenOpen = this.marrowScreenOpen;
            int out = runtime.onHud2d(mc, pt, HostAbi.MC_26_1_2);
            applyClientControlOutputs(mc, out, wasMarrowScreenOpen);
        }
    }

    private void handleRenderFrameTail(Object mc, boolean renderLevel) {
        inRenderFrame = false;
    }

    private void handleResizeDisplay(Object mc) throws Throwable {
        if (mc != null) {
            this.minecraftInstance = mc;
            ensureClientHandles(mc);
            ClientHandles ch = clientHandles;
            Object win = (ch != null && ch.mcGetWindow != null) ? ch.mcGetWindow.invokeExact(mc) : null;
            if (win != null) {
                syncViewportFromWindow(win, mc);
                InputDpiNormalizer.Viewport vp = runtime.inputNormalizer().getCurrentViewport();
                runtime.onResize(win, vp.fbWidth, vp.fbHeight);
            }
        }
    }

    private void handleGameRendererResize(Object gameRenderer, int width, int height) throws Throwable {
        Object mc = minecraftInstance;
        if (mc != null) {
            ClientHandles ch = ensureClientHandles(mc);
            Object win = (ch != null && ch.mcGetWindow != null) ? ch.mcGetWindow.invokeExact(mc) : null;
            if (win != null) {
                syncViewportFromWindow(win, mc);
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
        runtime.onResize(gameRenderer, width, height);
    }

    private void handleFramebufferResize(Object window, int width, int height) throws Throwable {
        if (window != null) {
            ensureClientHandles(window);
            syncViewportFromWindow(window, minecraftInstance);
        }
        ShaderGbufferBridge gb = runtime.shaderGbufferBridge();
        if (gb != null) {
            gb.invalidateCachedGlLimits();
        }
        ShaderShadowPassDriver sd = this.shadowDriver;
        if (sd != null) {
            sd.invalidateCachedGlLimits();
        }
        runtime.onResize(window, width, height);
    }

    private void handleShutdown(Object mc) {
        quitRequested = true;
        prevSynthMouseButtons = 0;
        prevSynthKeyE = false;
        prevSynthKeyEsc = false;
        prevSynthKeyF1 = false;
        dispatchingSyntheticKey = false;
        marrowScreenOpen = false;
        marrowScreenId = 0;
        reloadOverlayActive = false;
        creativeTabsSyncedConn = null;
        cachedEyeBlockPos = null;
        resetKeybindRegistrationState();
        resetBlockColorRegistrationState();
        cachedEyeBlockPosLoader = null;
        activeSoundVoices.clear();
        runtime.setSoundPlayer(null);
        shaderEnvSyncedThisFrame = false;
        clearComponentCaches();
        requestDestroyShadowResources(true);
        clearPendingDrops();
        this.lastHideGui = -1;
        this.lastMcPauseScreen = -1;
        resetMcScreenTypeFlagsOnTeardown();
        renderThread = null;
        clearUseOnTargetListener26();
        clearPlacementHandler26();
        clearPendingPlacementFaces26();
        clearVanillaPortWatches26();
        this.cancelledVanillaMouseMask = 0;
        detachVesselSuiteReaders();
        runtime.shutdown();
    }

    /** Releases any managed shadow framebuffer target and notifies Vessel on world unload. */
    public void onWorldUnload() {
        shaderEnvSyncedThisFrame = false;
        prevSynthMouseButtons = 0;
        requestDestroyShadowResources(false);
        clearPendingDrops();
        clearPendingPlacementFaces26();
        this.cancelledVanillaMouseMask = 0;
        jeiMenuRevisions.clear();
        OffHeapRegion frame = runtime.hostFrame();
        int dim = frame != null ? frame.getInt(HostAbi.HF_DIMENSION_ID) : 0;
        clearVanillaPortWatchesForDim26(dim);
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

    private void attachVesselSuiteReaders(ClassLoader cl, final ClientHandles ch, final ServerHandles sh) {
        VesselSuite suite = VesselSuite.getInstance();
        SymbolTable sym = runtime.symbolTable();
        synchronized (vesselLock) {
            VesselSuite.EntityAabbReader nextEntity = ch != null ? buildVesselEntityReader(ch) : null;
            if (suite != null && (suite.entityAabbReader() == null || suite.entityAabbReader() == vesselEntityReader)) {
                suite.setEntityAabbReader(nextEntity);
                vesselEntityReader = nextEntity;
            }
            VesselSuite.BlockEntityPosReader nextBe = ch != null ? buildVesselBeReader(ch) : null;
            if (suite != null && (suite.blockEntityPosReader() == null || suite.blockEntityPosReader() == vesselBeReader)) {
                suite.setBlockEntityPosReader(nextBe);
                vesselBeReader = nextBe;
            }
            VesselSuite.LightmapKeyProvider nextLm = ch != null ? buildVesselLightmapProvider(ch, sh) : null;
            if (suite != null && (suite.lightmapKeyProvider() == null || suite.lightmapKeyProvider() == vesselLightmapProvider)) {
                suite.setLightmapKeyProvider(nextLm);
                vesselLightmapProvider = nextLm;
            }
            if (suite != null) {
                boolean hadEntity = suite.entityAabbReader() != null;
                boolean hadBe = suite.blockEntityPosReader() != null;
                boolean hadLmState = suite.lightmapRenderStateKeyProvider() != null;
                boolean hadSrvTick = suite.serverTickKeyReader() != null;
                final VesselSuite.LightmapKeyProvider lmForEnv = nextLm;
                final ThreadLocal<long[]> envScratch = new ThreadLocal<long[]>() {
                    @Override
                    protected long[] initialValue() {
                        return new long[1];
                    }
                };
                LongSupplier envKeySupplier = lmForEnv == null ? null : new LongSupplier() {
                    @Override
                    public long getAsLong() {
                        long[] out = envScratch.get();
                        return lmForEnv.readLightmapEnvKey(0.0f, out) ? out[0] : 0L;
                    }
                };
                LongSupplier tickSupplier = new LongSupplier() {
                    @Override
                    public long getAsLong() {
                        return runtime.serverTickCount();
                    }
                };
                try {
                    VesselLiveReaders.attachAllIfReady(
                        HostAbi.MC_26_1_2, sym, cl, suite, envKeySupplier, tickSupplier, diag);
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
                if (!hadLmState && suite.lightmapRenderStateKeyProvider() != null) {
                    vesselLightmapStateProvider = suite.lightmapRenderStateKeyProvider();
                }
                if (!hadSrvTick && suite.serverTickKeyReader() != null) {
                    vesselServerTickKeyReader = suite.serverTickKeyReader();
                }
                if (runtime.isVesselTerrainDrawActive()) {
                    vesselTerrainGl = HostCoreRuntime.attachVesselTerrainGl(
                        HostAbi.MC_26_1_2, cl, suite, vesselTerrainGl, diag);
                    vesselHudGl = HostCoreRuntime.attachVesselHudGl(
                        HostAbi.MC_26_1_2, cl, suite, vesselHudGl, diag);
                    vesselBatchSink = HostCoreRuntime.attachVesselImmediateBatchSink(
                        cl, suite, vesselBatchSink, diag);
                    attachVesselSectionCompileDelegateLocked(cl, sym, suite);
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
                sym,
                "net/minecraft/world/entity/Entity", "getType", "()Lnet/minecraft/world/entity/EntityType;",
                "net/minecraft/world/level/block/entity/BlockEntity", "getType",
                "()Lnet/minecraft/world/level/block/entity/BlockEntityType;",
                "net/minecraft/client/renderer/entity/EntityRenderDispatcher", "renderers",
                "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "renderers",
                "net/minecraft/world/entity/player/Player",
                "net/minecraft/client/entity/ClientMannequin"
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
                if (vesselLightmapStateProvider != null
                    && suite.lightmapRenderStateKeyProvider() == vesselLightmapStateProvider) {
                    suite.setLightmapRenderStateKeyProvider(null);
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
            vesselLightmapStateProvider = null;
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

    private void exportVesselMmdl2IfReady(ClassLoader cl, Object modelManagerHint) {
        if (!runtime.isVesselTerrainDrawActive()) {
            return;
        }
        Object mm = modelManagerHint;
        if (mm == null) {
            Object mc = this.minecraftInstance;
            ClientHandles ch = this.clientHandles;
            if (mc != null && ch != null && ch.mcGetModelManager != null) {
                try {
                    mm = ch.mcGetModelManager.invokeExact(mc);
                } catch (Throwable t) {
                    reportHookError("Minecraft.getModelManager", t);
                }
            }
        }
        if (mm == null) {
            return;
        }
        SymbolTable sym = runtime.symbolTable();
        boolean[] prevOpaque = runtime.vesselOpaqueByState();
        if (runtime.exportAndPublishVesselMmdl2(HostAbi.MC_26_1_2, sym, cl, mm, diag)) {
            boolean[] nextOpaque = runtime.vesselOpaqueByState();
            VesselCullBridge.ChunkIngestOpacityLookup opLookup = this.vesselOpacityLookup;
            if (opLookup != null && prevOpaque != nextOpaque) {
                opLookup.clear();
            }
        }
    }

    private VesselSuite.EntityAabbReader buildVesselEntityReader(final ClientHandles ch) {
        final MethodHandle getCullBb = ch.entityGetBoundingBoxForCulling;
        final MethodHandle getBb = ch.entityGetBoundingBox;
        final MethodHandle minX = ch.aabbMinX;
        final MethodHandle minY = ch.aabbMinY;
        final MethodHandle minZ = ch.aabbMinZ;
        final MethodHandle maxX = ch.aabbMaxX;
        final MethodHandle maxY = ch.aabbMaxY;
        final MethodHandle maxZ = ch.aabbMaxZ;
        if ((getCullBb == null && getBb == null)
            || minX == null || minY == null || minZ == null
            || maxX == null || maxY == null || maxZ == null) {
            return null;
        }
        final Class<?> clsEntity = ch.clsEntity;
        final MethodHandle noCulling = ch.entityNoCulling;
        final MethodHandle getErd = ch.mcGetEntityRenderDispatcher;
        final MethodHandle erdGetRenderer = ch.erdGetRenderer;
        final MethodHandle erAffectedByCulling = ch.erAffectedByCulling;
        final MethodHandle posX = ch.entityGetX;
        final MethodHandle posY = ch.entityGetY;
        final MethodHandle posZ = ch.entityGetZ;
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
                    if (erAffectedByCulling != null && getErd != null && erdGetRenderer != null) {
                        Object mc = minecraftInstance;
                        if (mc != null) {
                            Object erd = getErd.invokeExact(mc);
                            Object renderer = erd != null ? erdGetRenderer.invokeExact(erd, entity) : null;
                            if (renderer != null && !(boolean) erAffectedByCulling.invokeExact(renderer, entity)) {
                                return false;
                            }
                        }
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
                    reportHookError("vessel.entityAabb", t);
                    return false;
                }
            }

            @Override
            public int readCullFlags(Object entity) {
                if (entity == null || (clsEntity != null && !clsEntity.isInstance(entity))) {
                    return VesselPatchHooks.CULL_FLAG_NONE;
                }
                try {
                    if (noCulling != null && (boolean) noCulling.invokeExact(entity)) {
                        return VesselPatchHooks.CULL_FLAG_ALWAYS_VISIBLE;
                    }
                    if (erAffectedByCulling != null && getErd != null && erdGetRenderer != null) {
                        Object mc = minecraftInstance;
                        if (mc != null) {
                            Object erd = getErd.invokeExact(mc);
                            Object renderer = erd != null ? erdGetRenderer.invokeExact(erd, entity) : null;
                            if (renderer != null && !(boolean) erAffectedByCulling.invokeExact(renderer, entity)) {
                                return VesselPatchHooks.CULL_FLAG_ALWAYS_VISIBLE;
                            }
                        }
                    }
                } catch (Throwable t) {
                    reportHookError("vessel.entityCullFlags", t);
                }
                return VesselPatchHooks.CULL_FLAG_NONE;
            }
        };
    }

    private VesselSuite.BlockEntityPosReader buildVesselBeReader(final ClientHandles ch) {
        final MethodHandle getPos = ch.beGetBlockPos;
        final MethodHandle asLong = ch.blockPosAsLong;
        if (getPos == null || asLong == null) {
            return null;
        }
        final Class<?> clsBe = ch.clsBlockEntity;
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
                    reportHookError("vessel.bePos", t);
                    return false;
                }
            }
        };
    }

    private VesselSuite.LightmapKeyProvider buildVesselLightmapProvider(final ClientHandles ch, final ServerHandles shInit) {
        final MethodHandle getLevel = ch.mcLevel;
        final MethodHandle getPlayer = ch.mcPlayer;
        final MethodHandle getOptions = ch.mcOptions;
        final MethodHandle getGammaOpt = ch.optGamma;
        final MethodHandle getOptVal = ch.optInstanceGet;
        final MethodHandle getNvHolder = ch.mobEffectsNightVision;
        final MethodHandle getDarkHolder = ch.mobEffectsDarkness;
        final MethodHandle hasEffect = ch.livingHasEffect;
        final MethodHandle getEffect = ch.livingGetEffect;
        final MethodHandle getEffectDur = ch.effectGetDuration;
        final MethodHandle getNvScale = ch.grGetNightVisionScale;
        final MethodHandle getBlendFactor = ch.effectGetBlendFactor;
        final MethodHandle getSkyFlash = ch.clientLevelSkyFlashTime;
        final MethodHandle fallbackDayTime = ch.levelGetDayTime;
        final boolean clientReady = getLevel != null && getPlayer != null && getOptions != null
            && getGammaOpt != null && getOptVal != null
            && getNvHolder != null && getDarkHolder != null && hasEffect != null && getSkyFlash != null;
        return new VesselSuite.LightmapKeyProvider() {
            @Override
            public boolean readLightmapEnvKey(float partialTick, long[] outEnvKey1) {
                if (!clientReady || !Float.isFinite(partialTick) || outEnvKey1 == null || outEnvKey1.length < 1) {
                    return false;
                }
                Object mc = minecraftInstance;
                ServerHandles sh = serverHandles != null ? serverHandles : shInit;
                if (mc == null || sh == null || sh.levelDimension == null
                    || sh.levelGetRainLevel == null || sh.levelGetThunderLevel == null) {
                    return false;
                }
                MethodHandle getTime = sh.levelGetDefaultClockTime != null ? sh.levelGetDefaultClockTime : fallbackDayTime;
                if (getTime == null) {
                    return false;
                }
                try {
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
                    Object dimKey = sh.levelDimension.invokeExact(lvl);
                    if (dimKey == null) {
                        return false;
                    }
                    int dim = resolveDimensionId(sh, lvl);
                    long worldTime = (long) getTime.invokeExact(lvl);
                    float pt = Math.max(0.0f, Math.min(1.0f, partialTick));
                    float rain = (float) sh.levelGetRainLevel.invokeExact(lvl, pt);
                    float thunder = (float) sh.levelGetThunderLevel.invokeExact(lvl, pt);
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
                    reportHookError("vessel.lightmapKey", t);
                    return false;
                }
            }
        };
    }

    private void syncHideGui(ClientHandles ch, Object mc) throws Throwable {
        if (ch == null || mc == null || ch.mcOptions == null || ch.optHideGui == null) {
            return;
        }
        Object options = ch.mcOptions.invokeExact(mc);
        if (options == null) {
            return;
        }
        boolean hidden = (boolean) ch.optHideGui.invokeExact(options);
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

    private void syncMcScreenTypeFlags(ClientHandles ch, Object screen) {
        int container = 0;
        int creative = 0;
        int creativeSearch = 0;
        int title = 0;
        if (screen != null && ch != null) {
            if (ch.clsTitleScreen != null && ch.clsTitleScreen.isInstance(screen)) {
                title = 1;
                ensureTitleModsButton(ch, screen);
            }
            if (ch.clsAbstractContainerScreen != null && ch.clsAbstractContainerScreen.isInstance(screen)) {
                container = 1;
            }
            if (ch.clsCreativeModeInventoryScreen != null && ch.clsCreativeModeInventoryScreen.isInstance(screen)) {
                creative = 1;
                if (isCreativeSearchActive26(ch, screen)) {
                    creativeSearch = 1;
                }
            }
        }
        publishMcScreenTypeFlags(container, creative, creativeSearch, title);
    }

    private boolean isCreativeSearchActive26(ClientHandles ch, Object screen) {
        if (ch == null || screen == null || ch.creativeSearchBox == null) {
            return false;
        }
        try {
            Object box = ch.creativeSearchBox.invokeExact(screen);
            if (box == null) {
                return false;
            }
            boolean hasVisible = false;
            boolean visible = true;
            if (ch.editBoxIsVisible != null) {
                hasVisible = true;
                visible = (boolean) ch.editBoxIsVisible.invokeExact(box);
                if (!visible) {
                    return false;
                }
            }
            if (ch.editBoxIsFocused != null) {
                return (boolean) ch.editBoxIsFocused.invokeExact(box);
            }
            if (ch.screenGetFocused != null) {
                return ch.screenGetFocused.invokeExact(screen) == box;
            }
            return hasVisible && visible;
        } catch (ClassCastException e) {
            return false;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportHookError("CreativeModeInventoryScreen.searchBox", t);
            return false;
        }
    }

    /** Keeps the vanilla {@code Mods} button on the title screen. */
    private void ensureTitleModsButton(ClientHandles ch, Object screen) {
        TitleModsButton mods = this.titleModsButton;
        if (mods == null) {
            TitleModsButton.Handles th = ch.titleMods;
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
            reportHookError("TitleScreen.mods", t);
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

    private void syncMcPauseScreen(ClientHandles ch, Object screen) {
        if (screen != null && marrowScreenOpen) {
            marrowScreenOpen = false;
            marrowScreenId = 0;
        }
        syncMcScreenTypeFlags(ch, screen);
        if (ch == null || ch.screenIsPause == null) {
            return;
        }
        boolean paused = false;
        if (screen != null) {
            try {
                paused = (boolean) ch.screenIsPause.invokeExact(screen);
            } catch (ClassCastException e) {
                return;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                reportHookError("Screen.isPauseScreen", t);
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

    private void handleSetLevel(Object mc, Object level) {
        if (mc != null) {
            this.minecraftInstance = mc;
        }
        if (level == null) {
            creativeTabsSyncedConn = null;
            if (marrowScreenOpen) {
                marrowScreenOpen = false;
                marrowScreenId = 0;
            }
            RenderFrameSync rfs = runtime.renderFrameSync();
            rfs.setCamera(0.0d, 0.0d, 0.0d, rfs.getYaw(), rfs.getPitch());
            OffHeapRegion frame = runtime.hostFrame();
            if (frame != null && frame.address() != 0L) {
                frame.putDouble(HostAbi.HF_CAM_POS, 0.0d);
                frame.putDouble(HostAbi.HF_CAM_POS + 8L, 0.0d);
                frame.putDouble(HostAbi.HF_CAM_POS + 16L, 0.0d);
            }
            if (runtime.backend().isBound() && !runtime.isShutdown()) {
                runtime.backend().setConfig(0L, "world_dir", "");
            }
            onWorldUnload();
            if (this.serverInstance == null) {
                clearComponentCaches();
                runtime.onDisconnect();
            }
        }
        atlasDirty = true;
        ClientLevelListener listener = clientLevelListener;
        if (listener != null) {
            listener.onClientLevelChanged(level);
        }
    }

    private boolean handleStartUseItem(Object mc) {
        if (marrowScreenOpen && !isVanillaScreenOpen()) {
            return true;
        }
        syncHeldItemForItemAction(mc != null ? mc : minecraftInstance);
        runtime.pushClientEvent(HostAbi.EV_ITEM_USE, runtime.inputNormalizer().getKeyModsMask(), 0, 0, 0);
        int out = runtime.dispatchIfActive(HostAbi.HOOK_ITEM_ACTION);
        runtime.syncClientOutputs(out);
        applyClientControlOutputs(mc, out);
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    private void handleLevelRenderTail(
        Object levelRenderer,
        Object deltaTracker,
        Object cameraRenderState,
        Object modelViewMatrix,
        Object chunkSectionsToRender
    ) throws Throwable {
        ClientHandles ch = ensureClientHandles(levelRenderer);
        float pt = readPartialTick(ch, deltaTracker);
        if (pt >= 0.0f) {
            runtime.renderFrameSync().setPartialTick(pt);
        }
        if (chunkSectionsToRender != null) {
            captureTerrainAtlasFromSections(ch, chunkSectionsToRender);
        }
        Object mc = minecraftInstance;
        if (mc != null) {
            extractViewportAndTargets(mc);
            extractWorldEnvironment(mc, pt >= 0.0f ? pt : 0.0f);
            refreshLightmapFromMinecraft(mc);
        }
        if (cameraRenderState != null) {
            extractCameraRenderState(ch, cameraRenderState, modelViewMatrix);
        } else if (modelViewMatrix != null) {
            writeMatrices(ch, modelViewMatrix, null);
        }
        if (runtime.isShaderPackActive()) {
            if (!shaderEnvSyncedThisFrame && mc != null) {
                extractShaderEnvironment(mc);
            }
            syncShaderEnvironmentColors26(ch, mc, cameraRenderState);
        }
        runtime.flushRenderToHostFrame();
        int instOut = runtime.dispatchIfActive(HostAbi.HOOK_WORLD_RENDER_INSTANCED);
        runtime.syncClientOutputs(instOut);
        applyClientControlOutputs(mc, instOut);
        int postOut = runtime.onWorldPost(levelRenderer, modelViewMatrix, null, HostAbi.MC_26_1_2);
        applyClientControlOutputs(mc, postOut);
    }

    private void handleSectionDirty(Object levelRenderer, int sx, int sy, int sz, boolean immediate) {
        runtime.hostFrame().putInt(HostAbi.HF_CHUNK_DIRTY, 1);
        boolean vesselOn = VesselPatchHooks.ENABLED;
        if (vesselOn || (runtime.activeHooksMask() & TERRAIN_INGEST_HOOK_MASK) != 0L) {
            ingestDirtySection(levelRenderer, sx, sy, sz, vesselOn);
        }
        SectionDirtyListener listener = sectionDirtyListener;
        if (listener != null) {
            listener.onSectionDirty(sx, sy, sz, immediate);
        }
    }

    private boolean handleTerrainDraw(Object sections, Object group, Object sampler) throws Throwable {
        ShaderGbufferBridge gb = runtime.shaderGbufferBridge();
        if (inShadowPass || (gb != null && gb.isInShadowPass())) {
            return false;
        }
        boolean gbEnabled = gb != null && gb.isEnabled();
        if (gbEnabled) {
            syncShaderEnvironmentColors26(clientHandles, minecraftInstance, null);
            runtime.flushRenderToHostFrame();
            runtime.syncShaderUniforms();
        }
        maybeRunShadowPass(sections, sampler);
        // External .zip shaderpack bypass when G-buffer MDI is not handling geometry; native Tier-A (1..999) uses Vessel MDI.
        if (gbEnabled || runtime.isExternalZipShaderActive()) {
            return false;
        }
        if (!runtime.isVesselTerrainDrawActive()) {
            return false;
        }
        int passBit = classifyLayerGroup(group);
        if (passBit == 0) {
            return false;
        }
        ClientHandles ch = ensureClientHandles(sections != null ? sections : group);
        if (sections != null) {
            captureTerrainAtlasFromSections(ch, sections);
        }
        if (cachedLightmapTexId <= 0 && minecraftInstance != null) {
            refreshLightmapFromMinecraft(minecraftInstance);
        }
        int targetFbo = resolveLayerGroupOutputFbo(ch, group);
        ShaderShadowPassDriver.ShadowGl fboGl = null;
        int prevDrawFbo = 0;
        int prevReadFbo = 0;
        boolean reboundFbo = false;
        if (targetFbo > 0) {
            ClassLoader fboCl = sections != null ? sections.getClass().getClassLoader() : group.getClass().getClassLoader();
            if (fboCl == null) {
                fboCl = resolveGameClassLoader();
            }
            fboGl = resolveShadowGl(fboCl);
            if (fboGl != null) {
                prevDrawFbo = fboGl.getInteger(ShaderGbufferBridge.GL_FRAMEBUFFER_BINDING);
                prevReadFbo = fboGl.getInteger(ShaderGbufferBridge.GL_READ_FRAMEBUFFER_BINDING);
                if (prevDrawFbo != targetFbo) {
                    fboGl.bindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, targetFbo);
                    reboundFbo = true;
                }
            }
        }
        OffHeapRegion frame = null;
        int out;
        try {
            runtime.flushRenderToHostFrame();
            frame = runtime.hostFrame();
            if (frame == null) {
                return false;
            }
            syncTerrainFogToHostFrame26(ch, frame);
            frame.putByte(HostAbi.HF_TERRAIN_REQ_PASS_MASK, (byte) passBit);
            out = runtime.dispatchIfActive(HostAbi.HOOK_TERRAIN_DRAW);
        } finally {
            if (frame != null) {
                frame.putByte(HostAbi.HF_TERRAIN_REQ_PASS_MASK, (byte) 0);
            }
            restoreLayerGroupFbo(reboundFbo, fboGl, prevReadFbo, prevDrawFbo);
        }
        runtime.syncClientOutputs(out);
        applyClientControlOutputs(minecraftInstance, out);
        return HostCoreRuntime.didTerrainPassDraw(frame, out, passBit);
    }

    private static int classifyLayerGroup(Object group) {
        if (group == null) {
            return 0;
        }
        String name = null;
        if (group instanceof Enum<?>) {
            name = ((Enum<?>) group).name();
        } else if (group instanceof String) {
            name = (String) group;
        }
        if ("OPAQUE".equals(name)) {
            return TERRAIN_PASS_MASK_OPAQUE;
        }
        if ("TRANSLUCENT".equals(name)) {
            return HostAbi.TERRAIN_PASS_BIT_TRANSLUCENT;
        }
        return 0;
    }

    private int resolveLayerGroupOutputFbo(ClientHandles ch, Object group) {
        if (ch == null || group == null || ch.layerGroupOutputTarget == null
            || ch.clsLayerGroup == null || !ch.clsLayerGroup.isInstance(group)
            || ch.rtGetColorTexture == null) {
            return 0;
        }
        try {
            Object rt = ch.layerGroupOutputTarget.invokeExact(group);
            if (rt == null) {
                return 0;
            }
            Object col = ch.rtGetColorTexture.invokeExact(rt);
            Object dep = ch.rtGetDepthTexture != null ? ch.rtGetDepthTexture.invokeExact(rt) : null;
            return extractGlFboId(ch, col, dep);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_LAYER_GROUP_FBO_ERR", "Failed reading ChunkSectionLayerGroup.outputTarget FBO: " + t.getMessage());
            return 0;
        }
    }

    private static void restoreLayerGroupFbo(
        boolean reboundFbo, ShaderShadowPassDriver.ShadowGl fboGl, int prevReadFbo, int prevDrawFbo
    ) {
        if (!reboundFbo || fboGl == null) {
            return;
        }
        if (prevDrawFbo == prevReadFbo) {
            fboGl.bindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, prevDrawFbo);
        } else {
            fboGl.bindFramebuffer(ShaderGbufferBridge.GL_READ_FRAMEBUFFER, prevReadFbo);
            fboGl.bindFramebuffer(ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
        }
    }

    private void syncTerrainFogToHostFrame26(ClientHandles ch, OffHeapRegion frame) {
        float fogR = 0.0f;
        float fogG = 0.0f;
        float fogB = 0.0f;
        float fogA = 1.0f;
        float fogStart = 0.0f;
        float fogEnd = 0.0f;
        boolean hasColor = false;
        boolean fogFromLast = false;
        boolean hasRange = false;
        try {
            Object mc = this.minecraftInstance;
            if (ch != null && mc != null && ch.mcGameRenderer != null
                && ch.grGetGameRenderState != null && ch.grsLevelRenderState != null
                && ch.lrsCameraRenderState != null && ch.crsFogData != null) {
                Object gr = ch.mcGameRenderer.invokeExact(mc);
                Object grs = gr != null ? ch.grGetGameRenderState.invokeExact(gr) : null;
                Object lrs = grs != null ? ch.grsLevelRenderState.invokeExact(grs) : null;
                Object crs = lrs != null ? ch.lrsCameraRenderState.invokeExact(lrs) : null;
                Object fogData = crs != null ? ch.crsFogData.invokeExact(crs) : null;
                if (fogData != null) {
                    if (ch.fogDataColor != null && ch.vec4fGetX != null && ch.vec4fGetY != null && ch.vec4fGetZ != null) {
                        Object vec = ch.fogDataColor.invokeExact(fogData);
                        if (vec != null) {
                            fogR = (float) ch.vec4fGetX.invokeExact(vec);
                            fogG = (float) ch.vec4fGetY.invokeExact(vec);
                            fogB = (float) ch.vec4fGetZ.invokeExact(vec);
                            hasColor = true;
                        }
                    }
                    if (ch.fogDataEnvStart != null && ch.fogDataEnvEnd != null) {
                        float es = (float) ch.fogDataEnvStart.invokeExact(fogData);
                        float ee = (float) ch.fogDataEnvEnd.invokeExact(fogData);
                        if (Float.isFinite(es) && Float.isFinite(ee) && ee > es) {
                            fogStart = es;
                            fogEnd = ee;
                            hasRange = true;
                        }
                    }
                }
            }
            if (!hasColor && this.hasLastFogColor) {
                fogR = this.lastFogR;
                fogG = this.lastFogG;
                fogB = this.lastFogB;
                hasColor = true;
                fogFromLast = true;
            }
            if (!hasColor && ch != null && ch.rsGetShaderFogColor != null) {
                float[] fc = (float[]) ch.rsGetShaderFogColor.invokeExact();
                if (fc != null && fc.length >= 3) {
                    fogR = fc[0];
                    fogG = fc[1];
                    fogB = fc[2];
                    fogA = fc.length >= 4 ? fc[3] : 1.0f;
                    hasColor = true;
                }
            }
            if (!hasColor && ch != null && ch.fogRendererRed != null
                && ch.fogRendererGreen != null && ch.fogRendererBlue != null) {
                fogR = (float) ch.fogRendererRed.invokeExact();
                fogG = (float) ch.fogRendererGreen.invokeExact();
                fogB = (float) ch.fogRendererBlue.invokeExact();
                hasColor = true;
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_TERRAIN_FOG_ERR", "Failed reading 26.1.2 terrain fog: " + t.getMessage());
        }
        if (!hasRange) {
            ShaderGbufferBridge gb = runtime.shaderGbufferBridge();
            if (gb != null) {
                ShaderGbufferBridge.ShaderFrameUniforms u = gb.getUniforms();
                if (Float.isFinite(u.fogStart) && Float.isFinite(u.fogEnd) && u.fogEnd > u.fogStart) {
                    fogStart = u.fogStart;
                    fogEnd = u.fogEnd;
                    hasRange = true;
                }
            }
        }
        if (!fogFromLast) {
            int rgba = MarrowBridge.fogOverrideRgba;
            if (rgba == 0 && frame != null) {
                rgba = frame.getInt(HostAbi.HF_OUT_FOG_RGBA);
            }
            if ((rgba & 0xFF) != 0) {
                fogR = MarrowBridge.blendFog(fogR, rgba, 24);
                fogG = MarrowBridge.blendFog(fogG, rgba, 16);
                fogB = MarrowBridge.blendFog(fogB, rgba, 8);
                fogA = 1.0f;
                hasColor = true;
            }
        }
        int shape = (frame != null && frame.getInt(HostAbi.HF_EYE_IN_WATER) != 0)
            ? HostCoreRuntime.TERRAIN_FOG_SHAPE_SPHERICAL
            : HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL;
        HostCoreRuntime.writeTerrainFogParams(frame, fogR, fogG, fogB, fogA, fogStart, fogEnd, shape, hasColor && hasRange);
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

    private void maybeRunShadowPass(Object sections, Object sampler) {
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
        if (sections == null) {
            return;
        }
        ClassLoader cl = sections.getClass().getClassLoader();
        if (cl == null) {
            cl = resolveGameClassLoader();
        }
        ShaderShadowPassDriver.ShadowGl gl = resolveShadowGl(cl);
        if (gl == null) {
            return;
        }
        ShaderShadowPassDriver.Mc26ChunkDrawer drawer = resolveShadowDrawer(cl);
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
            drawer.execute(driver, gb, gl, sections, sampler, null);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportHookError("ShaderShadowPassDriver.execute", t);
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
            shadowGl = ShaderShadowPassDriver.Lwjgl3ShadowGl.bind(cl, diag);
            return shadowGl;
        }
    }

    private ShaderShadowPassDriver.Mc26ChunkDrawer resolveShadowDrawer(ClassLoader cl) {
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
            shadowDrawer = ShaderShadowPassDriver.ChunkDrawFactory.bind26(st, cl, diag);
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

    private void handleGameRenderLevelHead(Object gameRenderer, Object deltaTracker) throws Throwable {
        ClientHandles ch = ensureClientHandles(gameRenderer);
        float pt = readPartialTick(ch, deltaTracker);
        if (pt >= 0.0f) {
            runtime.renderFrameSync().setPartialTick(pt);
        }
        refreshLightmapFromGameRenderer(ch, gameRenderer);
        Object crs = getCameraRenderState(ch, gameRenderer);
        if (crs != null) {
            extractCameraRenderState(ch, crs, null);
            applyCameraOverrideToRenderState(ch, crs);
        }
        runtime.flushRenderToHostFrame();
    }

    private void handleGameRenderLevelTail(Object gameRenderer, Object deltaTracker) throws Throwable {
        ClientHandles ch = ensureClientHandles(gameRenderer);
        Object crs = getCameraRenderState(ch, gameRenderer);
        if (crs != null) {
            extractCameraRenderState(ch, crs, null);
        }
    }

    private void handleExtractCamera(Object gameRenderer, Object deltaTracker, float partialTick) throws Throwable {
        ClientHandles ch = ensureClientHandles(gameRenderer);
        runtime.renderFrameSync().setPartialTick(partialTick);
        Object cam = (ch != null && ch.grGetMainCamera != null) ? ch.grGetMainCamera.invokeExact(gameRenderer) : null;
        if (cam != null) {
            readCameraPoseAndFluid(ch, cam);
        }
        Object crs = getCameraRenderState(ch, gameRenderer);
        if (crs != null) {
            extractCameraRenderState(ch, crs, null);
            applyCameraOverrideToRenderState(ch, crs);
        }
        runtime.flushRenderToHostFrame();
    }

    private float handleRedirectGetFov(Object camera) throws Throwable {
        ClientHandles ch = ensureClientHandles(camera);
        float baseFov = (ch != null && ch.camGetFov != null)
            ? (float) ch.camGetFov.invokeExact(camera)
            : invokeFallbackGetFov(camera);
        if (Float.isFinite(baseFov) && baseFov > 0.0f) {
            runtime.renderFrameSync().setFovDeg(baseFov);
        }
        return RenderFrameSync.computeEffectiveFovDeg(baseFov, runtime.renderFrameSync().getFovScale());
    }

    private void handleCameraUpdate(Object camera, Object deltaTracker) throws Throwable {
        ClientHandles ch = ensureClientHandles(camera);
        readCameraPoseAndFluid(ch, camera);
        applyCameraOverrideToCamera(ch, camera);
    }

    private void handleCameraExtractRenderState(Object camera, Object crs, float partialTick) throws Throwable {
        ClientHandles ch = ensureClientHandles(camera != null ? camera : crs);
        runtime.renderFrameSync().setPartialTick(partialTick);
        if (camera != null) {
            readCameraPoseAndFluid(ch, camera);
        }
        if (crs != null) {
            extractCameraRenderState(ch, crs, null);
            if (runtime.shaderGbufferBridge().isEnabled()) {
                syncShaderEnvironmentColors26(ch, minecraftInstance, crs);
                runtime.flushRenderToHostFrame();
                runtime.syncShaderUniforms();
            }
            applyCameraOverrideToRenderState(ch, crs);
        }
    }

    private void handleRedirectSetupPerspective(
        Object projection, float zNear, float zFar, float fov, float width, float height
    ) throws Throwable {
        ClientHandles ch = ensureClientHandles(projection);
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (Float.isFinite(fov) && fov > 0.0f) {
            rfs.setFovDeg(fov);
        }
        if (Float.isFinite(zFar) && zFar > 0.05f) {
            rfs.setDepthRange(zNear > 0.0f ? zNear : RenderFrameSync.DEFAULT_DEPTH_NEAR, zFar);
        }
        float effectiveFov = RenderFrameSync.computeEffectiveFovDeg(fov, rfs.getFovScale());
        if (ch != null && ch.projSetupPerspective != null) {
            ch.projSetupPerspective.invokeExact(projection, zNear, zFar, effectiveFov, width, height);
        } else {
            invokeFallbackSetupPerspective(projection, zNear, zFar, effectiveFov, width, height);
        }
    }

    private void handleHudCachePre(Object gui, Object deltaTracker) throws Throwable {
        ClientHandles ch = ensureClientHandles(gui);
        float pt = readPartialTick(ch, deltaTracker);
        if (pt >= 0.0f) {
            runtime.renderFrameSync().setPartialTick(pt);
            runtime.hostFrame().putFloat(HostAbi.HF_PARTIAL_TICK, pt);
        }
        int out = runtime.dispatchIfActive(HostAbi.HOOK_HUD_CACHE);
        runtime.syncClientOutputs(out);
        applyClientControlOutputs(minecraftInstance, out);
    }

    private void handleGuiExtractTail(Object gui, Object deltaTracker) throws Throwable {
        ClientHandles ch = ensureClientHandles(gui);
        float pt = readPartialTick(ch, deltaTracker);
        float effectivePt = pt >= 0.0f ? pt : runtime.renderFrameSync().getPartialTick();
        if (pt >= 0.0f) {
            runtime.renderFrameSync().setPartialTick(pt);
        }
        // Defer HOOK_HUD_2D until handlePreFlipFrame when a vanilla screen (e.g. AbstractContainerScreen)
        // is open so overlays such as JEI render crisp above the screen's dark backdrop and slots.
        if (clearMarrowScreenIfVanillaOpen()) {
            runtime.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, 1);
            return;
        }
        long curFrame = runtime.frameCount();
        if (hudDispatchedFrame != curFrame) {
            hudDispatchedFrame = curFrame;
            boolean wasMarrowScreenOpen = this.marrowScreenOpen;
            int out = runtime.onHud2d(gui, effectivePt, HostAbi.MC_26_1_2);
            applyClientControlOutputs(minecraftInstance, out, wasMarrowScreenOpen);
        }
    }

    private boolean handleKeyPress(Object handler, int action, Object keyEvent) throws Throwable {
        if (keyEvent == null) {
            return false;
        }
        ClientHandles ch = ensureClientHandles(keyEvent);
        if (ch == null || ch.keyEventKey == null || ch.keyEventScancode == null || ch.keyEventModifiers == null) {
            return false;
        }
        int key = (int) ch.keyEventKey.invokeExact(keyEvent);
        int scancode = (int) ch.keyEventScancode.invokeExact(keyEvent);
        int rawMods = (int) ch.keyEventModifiers.invokeExact(keyEvent);

        InputDpiNormalizer input = runtime.inputNormalizer();
        input.setKeyModsMask(rawMods);
        if (key >= 0 && key < HostAbi.KEY_COUNT) {
            int wordIdx = key >>> 6;
            long bit = 1L << (key & 63);
            if (action == GLFW_KEY_PRESS || action == GLFW_KEY_REPEAT) {
                keyBitmapWords[wordIdx] |= bit;
            } else {
                keyBitmapWords[wordIdx] &= ~bit;
            }
            runtime.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) wordIdx * 8L, keyBitmapWords[wordIdx]);
        }

        boolean vanillaOpen = clearMarrowScreenIfVanillaOpen();
        boolean wasOpen = marrowScreenOpen;
        boolean suppressEscape = false;
        if (key == InputDpiNormalizer.KEY_ESCAPE) {
            if (action == InputDpiNormalizer.KEY_ACTION_RELEASE) {
                input.onEscapeReleased();
            } else {
                suppressEscape = input.shouldSuppressVanillaEscape(action);
            }
        }

        if (InputDpiNormalizer.encodeKeyEvent(key, action, scancode, input.getKeyModsMask(), clientEventScratch, 0)) {
            runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        }
        runtime.flushInputToHostFrame();
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        runtime.syncClientOutputs(out);
        applyClientControlOutputs(minecraftInstance, out);
        boolean cancelled = (out & HostAbi.OUT_CANCEL_EVENT) != 0;
        boolean vanillaAfter = clearMarrowScreenIfVanillaOpen();
        boolean screenOpen = (wasOpen || marrowScreenOpen) && !vanillaOpen && !vanillaAfter;
        if (key == InputDpiNormalizer.KEY_ESCAPE) {
            if (action == GLFW_KEY_PRESS && screenOpen && !cancelled) {
                input.tryConsumeEscapePress();
                if (marrowScreenOpen) {
                    onOpenScreen(0, 0, 0, 0L, false);
                }
                return true;
            }
            if (cancelled && action == GLFW_KEY_PRESS) {
                input.tryConsumeEscapePress();
            }
            return cancelled || suppressEscape || (marrowScreenOpen && !vanillaOpen && !vanillaAfter && action == GLFW_KEY_REPEAT);
        }
        return cancelled || (screenOpen && action != InputDpiNormalizer.KEY_ACTION_RELEASE);
    }

    private boolean handleCharTyped(Object handler, Object charEvent) throws Throwable {
        if (charEvent == null) {
            return false;
        }
        boolean vanillaOpen = clearMarrowScreenIfVanillaOpen();
        boolean wasOpen = marrowScreenOpen;
        ClientHandles ch = ensureClientHandles(charEvent);
        if (ch == null || ch.charEventCodepoint == null) {
            return false;
        }
        int codepoint = (int) ch.charEventCodepoint.invokeExact(charEvent);
        int mods = runtime.inputNormalizer().getKeyModsMask();
        if (!InputDpiNormalizer.encodeCharEvent(codepoint, mods, clientEventScratch, 0)) {
            return false;
        }
        runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        runtime.syncClientOutputs(out);
        applyClientControlOutputs(minecraftInstance, out);
        boolean vanillaAfter = clearMarrowScreenIfVanillaOpen();
        return ((out & HostAbi.OUT_CANCEL_EVENT) != 0) || ((wasOpen || marrowScreenOpen) && !vanillaOpen && !vanillaAfter);
    }

    private void handleMouseMove(double xpos, double ypos) {
        if (HostWorldActions.isCurrentThreadDispatchingSyntheticMouse()) {
            return;
        }
        runtime.inputNormalizer().updateGlfwMouse(xpos, ypos);
        runtime.flushInputToHostFrame();
        ensureCursorReleasedWhileScreenOpen();
    }

    private boolean handleMouseButton(Object handler, Object buttonInfo, int action) throws Throwable {
        if (HostWorldActions.isCurrentThreadDispatchingSyntheticMouse() || buttonInfo == null) {
            return false;
        }
        boolean vanillaOpen = clearMarrowScreenIfVanillaOpen();
        boolean wasOpen = marrowScreenOpen;
        if (!vanillaOpen) {
            this.cancelledVanillaMouseMask = 0;
        }
        ClientHandles ch = ensureClientHandles(buttonInfo);
        if (ch == null || ch.mouseBtnButton == null || ch.mouseBtnModifiers == null) {
            return false;
        }
        int button = (int) ch.mouseBtnButton.invokeExact(buttonInfo);
        int rawMods = (int) ch.mouseBtnModifiers.invokeExact(buttonInfo);

        InputDpiNormalizer input = runtime.inputNormalizer();
        input.setKeyModsMask(rawMods);
        if (button >= 0 && button < 32) {
            if (action == GLFW_KEY_PRESS) {
                mouseButtonsMask |= (1 << button);
            } else {
                mouseButtonsMask &= ~(1 << button);
            }
            runtime.hostFrame().putInt(HostAbi.HF_MOUSE_BUTTONS, mouseButtonsMask);
        }
        if (InputDpiNormalizer.encodeMouseButtonEvent(button, action, input.getKeyModsMask(), clientEventScratch, 0)) {
            runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        }
        runtime.flushInputToHostFrame();
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        runtime.syncClientOutputs(out);
        applyClientControlOutputs(minecraftInstance, out);
        boolean cancelled = (out & HostAbi.OUT_CANCEL_EVENT) != 0;
        boolean vanillaAfter = clearMarrowScreenIfVanillaOpen();
        if (button >= 0 && button < 32) {
            int bit = 1 << button;
            if (action == GLFW_KEY_PRESS) {
                if (cancelled && (vanillaOpen || vanillaAfter)) {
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
        return cancelled
            || ((wasOpen || marrowScreenOpen) && !vanillaAfter
                && action != InputDpiNormalizer.KEY_ACTION_RELEASE);
    }

    private boolean handleMouseScroll(double xoffset, double yoffset) {
        boolean vanillaOpen = clearMarrowScreenIfVanillaOpen();
        boolean wasOpen = marrowScreenOpen;
        float dx = (float) xoffset;
        float dy = (float) yoffset;
        int mods = runtime.inputNormalizer().getKeyModsMask();
        if (!InputDpiNormalizer.encodeScrollEvent(dx, dy, mods, clientEventScratch, 0)) {
            return false;
        }
        OffHeapRegion frame = runtime.hostFrame();
        frame.putFloat(HostAbi.HF_SCROLL_DX, frame.getFloat(HostAbi.HF_SCROLL_DX) + dx);
        frame.putFloat(HostAbi.HF_SCROLL_DY, frame.getFloat(HostAbi.HF_SCROLL_DY) + dy);
        runtime.pushClientEventBytes(clientEventScratch, 0, InputDpiNormalizer.EVENT_RECORD_BYTES);
        int out = runtime.dispatchIfActive(HostAbi.HOOK_INPUT);
        runtime.syncClientOutputs(out);
        applyClientControlOutputs(minecraftInstance, out);
        boolean vanillaAfter = clearMarrowScreenIfVanillaOpen();
        return ((out & HostAbi.OUT_CANCEL_EVENT) != 0) || ((wasOpen || marrowScreenOpen) && !vanillaOpen && !vanillaAfter);
    }

    private void handleWindowFocus(Object window, boolean focused) {
        this.windowFocused = focused;
        if (!focused) {
            runtime.inputNormalizer().resetEscapeState();
        }
        notifyWindowStateChanged();
    }

    private void handleWindowIconify(Object window, boolean iconified) {
        this.windowIconified = iconified;
        notifyWindowStateChanged();
    }

    private void notifyWindowStateChanged() {
        boolean focused = this.windowFocused;
        boolean iconified = this.windowIconified;
        if (runtime.backend().isBound()) {
            runtime.backend().setConfig(0L, "window.focused", focused ? "1" : "0");
            runtime.backend().setConfig(0L, "window.iconified", iconified ? "1" : "0");
        }
        DynamicFpsListener listener = dynamicFpsListener;
        if (listener != null) {
            listener.onWindowStateChanged(focused, iconified);
        }
    }

    private void handleModelApplyTail(Object modelManager) throws Throwable {
        atlasDirty = true;
        creativeTabsSyncedConn = null;
        runtime.endResourceReload();
        Object mc = minecraftInstance;
        if (mc != null) {
            refreshTerrainAtlasFromMinecraft(mc);
            refreshLightmapFromMinecraft(mc);
        }
        ClassLoader cl = modelManager != null
            ? modelManager.getClass().getClassLoader()
            : (mc != null ? mc.getClass().getClassLoader() : resolveGameClassLoader());
        exportVesselMmdl2IfReady(cl, modelManager);
    }

    private void handleComputeFogColor(Object fogRenderer, Object camera, Object outColor) throws Throwable {
        ClientHandles ch = ensureClientHandles(fogRenderer != null ? fogRenderer : outColor);
        if (camera != null) {
            updateEyeInWaterFromCamera(ch, camera);
        }
        boolean canReadColor = outColor != null && ch != null
            && ch.vec4fGetX != null && ch.vec4fGetY != null && ch.vec4fGetZ != null;
        float r = 0.0f;
        float g = 0.0f;
        float b = 0.0f;
        if (canReadColor) {
            r = (float) ch.vec4fGetX.invokeExact(outColor);
            g = (float) ch.vec4fGetY.invokeExact(outColor);
            b = (float) ch.vec4fGetZ.invokeExact(outColor);
            this.lastFogR = r;
            this.lastFogG = g;
            this.lastFogB = b;
            this.hasLastFogColor = true;
        }
        int rgba = MarrowBridge.fogOverrideRgba;
        if (rgba == 0) {
            rgba = runtime.hostFrame().getInt(HostAbi.HF_OUT_FOG_RGBA);
        }
        if ((rgba & 0xFF) == 0 || !canReadColor
            || ch.vec4fSetX == null || ch.vec4fSetY == null || ch.vec4fSetZ == null) {
            return;
        }
        float br = MarrowBridge.blendFog(r, rgba, 24);
        float bg = MarrowBridge.blendFog(g, rgba, 16);
        float bb = MarrowBridge.blendFog(b, rgba, 8);
        ch.vec4fSetX.invokeExact(outColor, br);
        ch.vec4fSetY.invokeExact(outColor, bg);
        ch.vec4fSetZ.invokeExact(outColor, bb);
        this.lastFogR = br;
        this.lastFogG = bg;
        this.lastFogB = bb;
        this.hasLastFogColor = true;
    }

    private void syncShaderEnvironmentColors26(ClientHandles ch, Object mc, Object crsHint) {
        ClientHandles h = ch;
        if (h == null && (mc != null || crsHint != null)) {
            h = ensureClientHandles(mc != null ? mc : crsHint);
        }
        if (h == null) {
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
        boolean readFog = false;
        boolean readSky = false;
        boolean readRange = false;
        try {
            Object gr = (mc != null && h.mcGameRenderer != null) ? h.mcGameRenderer.invokeExact(mc) : null;
            Object lrs = null;
            if (gr != null && h.grGetGameRenderState != null && h.grsLevelRenderState != null) {
                Object grs = h.grGetGameRenderState.invokeExact(gr);
                if (grs != null) {
                    lrs = h.grsLevelRenderState.invokeExact(grs);
                }
            }
            if (lrs != null && h.lrsSkyRenderState != null && h.srsSkyColor != null) {
                Object srs = h.lrsSkyRenderState.invokeExact(lrs);
                if (srs != null) {
                    int rgb = (int) h.srsSkyColor.invokeExact(srs);
                    skyR = ((rgb >>> 16) & 0xFF) / 255.0f;
                    skyG = ((rgb >>> 8) & 0xFF) / 255.0f;
                    skyB = (rgb & 0xFF) / 255.0f;
                    readSky = true;
                }
            }
            Object crs = crsHint;
            if (crs == null && lrs != null && h.lrsCameraRenderState != null) {
                crs = h.lrsCameraRenderState.invokeExact(lrs);
            }
            if (crs != null && h.crsFogData != null) {
                Object fogData = h.crsFogData.invokeExact(crs);
                if (fogData != null) {
                    if (h.fogDataColor != null && h.vec4fGetX != null && h.vec4fGetY != null && h.vec4fGetZ != null) {
                        Object vec = h.fogDataColor.invokeExact(fogData);
                        if (vec != null) {
                            fogR = (float) h.vec4fGetX.invokeExact(vec);
                            fogG = (float) h.vec4fGetY.invokeExact(vec);
                            fogB = (float) h.vec4fGetZ.invokeExact(vec);
                            readFog = true;
                        }
                    }
                    if (h.fogDataEnvStart != null && h.fogDataEnvEnd != null) {
                        float es = (float) h.fogDataEnvStart.invokeExact(fogData);
                        float ee = (float) h.fogDataEnvEnd.invokeExact(fogData);
                        if (Float.isFinite(es) && Float.isFinite(ee) && ee > es) {
                            fogStart = es;
                            fogEnd = ee;
                            readRange = true;
                        }
                    }
                }
            }
            if (!readFog && this.hasLastFogColor) {
                fogR = this.lastFogR;
                fogG = this.lastFogG;
                fogB = this.lastFogB;
                readFog = true;
            }
            if (!readFog && h.rsGetShaderFogColor != null) {
                float[] fc = (float[]) h.rsGetShaderFogColor.invokeExact();
                if (fc != null && fc.length >= 3) {
                    fogR = fc[0];
                    fogG = fc[1];
                    fogB = fc[2];
                    readFog = true;
                }
            }
            if (!readFog && h.fogRendererRed != null && h.fogRendererGreen != null && h.fogRendererBlue != null) {
                fogR = (float) h.fogRendererRed.invokeExact();
                fogG = (float) h.fogRendererGreen.invokeExact();
                fogB = (float) h.fogRendererBlue.invokeExact();
                readFog = true;
            }
            if ((!readSky || !readFog) && gr != null && h.grGetMainCamera != null
                && h.camAttributeProbe != null && h.envProbeGetValue != null) {
                Object cam = h.grGetMainCamera.invokeExact(gr);
                Object probe = cam != null ? h.camAttributeProbe.invokeExact(cam) : null;
                if (probe != null) {
                    float pt = runtime.renderFrameSync().getPartialTick();
                    float clampedPt = Float.isFinite(pt) ? Math.max(0.0f, Math.min(1.0f, pt)) : 0.0f;
                    if (!readSky && h.envAttrSkyColor != null) {
                        Object val = h.envProbeGetValue.invokeExact(probe, h.envAttrSkyColor, clampedPt);
                        if (val instanceof Integer) {
                            int rgb = ((Integer) val).intValue();
                            skyR = ((rgb >>> 16) & 0xFF) / 255.0f;
                            skyG = ((rgb >>> 8) & 0xFF) / 255.0f;
                            skyB = (rgb & 0xFF) / 255.0f;
                            readSky = true;
                        }
                    }
                    if (!readFog && h.envAttrFogColor != null) {
                        Object val = h.envProbeGetValue.invokeExact(probe, h.envAttrFogColor, clampedPt);
                        if (val instanceof Integer) {
                            int rgb = ((Integer) val).intValue();
                            fogR = ((rgb >>> 16) & 0xFF) / 255.0f;
                            fogG = ((rgb >>> 8) & 0xFF) / 255.0f;
                            fogB = (rgb & 0xFF) / 255.0f;
                            readFog = true;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_SHADER_ENV_COLOR_ERR", "Failed reading shader fog/sky colors: " + t.getMessage());
        }
        if (readFog || readSky || readRange) {
            runtime.setShaderEnvironmentColors(fogR, fogG, fogB, skyR, skyG, skyB, fogStart, fogEnd);
        }
    }

    private void handleSetupFog(Object fogRenderer, Object camera, int renderDistanceChunks) throws Throwable {
        ClientHandles ch = ensureClientHandles(fogRenderer != null ? fogRenderer : camera);
        if (camera != null) {
            updateEyeInWaterFromCamera(ch, camera);
        }
        if (renderDistanceChunks > 0) {
            float rdBlocks = (float) renderDistanceChunks * 16.0f;
            runtime.renderFrameSync().setRenderDistanceBlocks(rdBlocks);
            runtime.hostFrame().putFloat(HostAbi.HF_RENDER_DISTANCE, rdBlocks);
            if (runtime.renderFrameSync().getDepthFar() <= RenderFrameSync.DEFAULT_DEPTH_NEAR) {
                float computed = RenderFrameSync.computeDepthFarFromRenderDistance(renderDistanceChunks);
                runtime.renderFrameSync().setDepthRange(RenderFrameSync.DEFAULT_DEPTH_NEAR, computed);
            }
        }
        runtime.flushRenderToHostFrame();
    }

    // -------------------------------------------------------------------------
    // Server-side hook implementations
    // -------------------------------------------------------------------------

    private void handleServerLoadLevel(Object server) throws Throwable {
        requestDestroyShadowResources(false);
        ensureServerRuntimeInit();
        Object prevServer = this.serverInstance;
        Path prevWorldDir = runtime.worldDir();
        if (server != null) {
            if (prevServer != null && prevServer != server) {
                clearPendingDrops();
                clearComponentCaches();
                runtime.onServerStop();
            }
            this.serverInstance = server;
            ServerHandles sh = ensureServerHandles(server);
            Path worldPath = resolveWorldRoot(sh, server);
            if (worldPath != null && prevWorldDir != null && !worldPath.equals(prevWorldDir)) {
                clearPendingDrops();
            }
            refreshServerLevels(sh, server);
            runtime.onWorldLoad(worldPath);
            publishVanillaRegistryCatalogIfNeeded(server.getClass().getClassLoader());
            publishVanillaRecipesAndTagsIfNeeded26(server);
            return;
        }
        runtime.onWorldLoad(server);
        publishVanillaRegistryCatalogIfNeeded(resolveGameClassLoader());
    }

    private void handleServerTick(Object server) throws Throwable {
        ensureServerRuntimeInit();
        // Recover from any unbalanced exception exit inside ServerPlayerGameMode.destroyBlock.
        WorldEventGate gate = runtime.worldEventGate();
        while (gate.isInPlayerDestroy()) {
            diag.warn("AD26_DESTROY_DEPTH_RECOVER", "Draining unbalanced WorldEventGate destroyDepth at tick boundary");
            gate.exitPlayerDestroy();
        }
        if (server != null) {
            Object prevServer = this.serverInstance;
            if (prevServer != null && prevServer != server) {
                clearPendingDrops();
            }
            this.serverInstance = server;
            ServerHandles sh = ensureServerHandles(server);
            syncAllServerPlayers(sh, server);
            HostWorldActions hwa = this.worldActions;
            if (hwa != null) {
                if (hasPendingDrops) {
                    hwa.flushPendingDrops(server);
                    hasPendingDrops = hwa.pendingDropCount() > 0;
                }
                hwa.flushPendingChunkForces(server);
            }
            pollMirroredVanillaContainers26(server);
        }
        runtime.onServerTick(server);
    }

    private void handleSaveEverything(Object server) throws Throwable {
        if (server != null) {
            this.serverInstance = server;
            ServerHandles sh = ensureServerHandles(server);
            Path worldPath = resolveWorldRoot(sh, server);
            runtime.onWorldSave(worldPath);
            return;
        }
        runtime.onWorldSave();
    }

    private void handleStopServer(Object server) throws Throwable {
        if (server != null) {
            this.serverInstance = server;
        }
        runtime.onWorldSave();
        clearPendingDrops();
        clearComponentCaches();
        serverPlayers.clear();
        serverLevelsByDim.clear();
        runtime.playerInvSync().clearAll();
        if (runtime.isDedicatedServer()) {
            runtime.shutdown();
        } else {
            runtime.onServerStop();
        }
        this.serverInstance = null;
    }

    private void handleServerLevelTick(Object serverLevel) throws Throwable {
        ensureServerRuntimeInit();
        if (serverLevel == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(serverLevel);
        int dim = resolveDimensionId(sh, serverLevel);
        serverLevelsByDim.put(Integer.valueOf(dim), serverLevel);
        if (serverInstance == null && sh != null && sh.serverLevelGetServer != null) {
            Object srv = sh.serverLevelGetServer.invokeExact(serverLevel);
            if (srv != null) {
                serverInstance = srv;
            }
        }
    }

    private void handleBlockStateChange(Object serverLevel, Object pos, Object oldState, Object newState)
        throws Throwable {
        if (serverLevel == null || pos == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(serverLevel);
        boolean isClient = isClientSideLevel(sh, serverLevel);
        long pos64 = readBlockPosLong(sh, pos);
        int dim = resolveDimensionId(sh, serverLevel);
        int x = WorldEventGate.unpackX(pos64);
        int y = WorldEventGate.unpackY(pos64);
        int z = WorldEventGate.unpackZ(pos64);
        if (!isClient) {
            enqueueAdjacentIfNearModAnchor26(dim, x, y, z);
        }
        runtime.onBlockEvent(
            isClient, true, HostAbi.EV_NEIGHBOR_CHANGED, 0L, dim, x, y, z, 0, newState, 0, false, null);
    }

    private void handleLevelSetBlock(Object level, Object pos, Object newState) throws Throwable {
        if (level == null || pos == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(level);
        boolean isClient = isClientSideLevel(sh, level);
        if (isClient) {
            return;
        }
        boolean isAir = (newState != null && sh != null && sh.blockStateIsAir != null)
            && (boolean) sh.blockStateIsAir.invokeExact(newState);
        int kind = isAir ? HostAbi.EV_BLOCK_BREAK : HostAbi.EV_BLOCK_PLACE;
        long pos64 = readBlockPosLong(sh, pos);
        int dim = resolveDimensionId(sh, level);
        int x = WorldEventGate.unpackX(pos64);
        int y = WorldEventGate.unpackY(pos64);
        int z = WorldEventGate.unpackZ(pos64);
        int face = 0;
        if (!isAir) {
            int peeked = peekPlacementFace26(false, dim, pos64, Thread.currentThread().getId(), runtime.serverTickCount());
            if (peeked >= 0) {
                face = peeked;
            }
            enqueueAdjacentIfNearModAnchor26(dim, x, y, z);
        }
        runtime.onBlockEvent(false, true, kind, 0L, dim, x, y, z, face, newState, 0, false, null);
    }

    private void handleChunkEvent(int eventKind, long hookBit, Object serverLevel, Object chunk) throws Throwable {
        if (serverLevel == null || chunk == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(serverLevel);
        boolean clientSide = isClientSideLevel(sh, serverLevel)
            || (sh != null && sh.clsClientLevel != null && sh.clsClientLevel.isInstance(serverLevel));
        boolean terrainDrawActive = runtime.isVesselTerrainDrawActive();
        if (clientSide && !terrainDrawActive && !VesselPatchHooks.ENABLED) {
            return;
        }
        int dim = resolveDimensionId(sh, serverLevel);
        int cx = 0;
        int cz = 0;
        if (sh != null && sh.chunkPosX != null && sh.chunkPosZ != null) {
            Object cp = (sh.clsChunkPos != null && sh.clsChunkPos.isInstance(chunk))
                ? chunk
                : (sh.chunkGetPos != null ? sh.chunkGetPos.invokeExact(chunk) : null);
            if (cp != null) {
                cx = (int) sh.chunkPosX.invokeExact(cp);
                cz = (int) sh.chunkPosZ.invokeExact(cp);
            }
        }
        boolean allowIngest = terrainDrawActive && !runtime.isDedicatedServer() && clientSide;
        if (eventKind == HostAbi.EV_CHUNK_LOAD) {
            if (allowIngest) {
                ingestChunk(sh, serverLevel, chunk, dim, cx, cz);
            }
        } else if (eventKind == HostAbi.EV_CHUNK_UNLOAD) {
            if (terrainDrawActive || VesselPatchHooks.ENABLED) {
                runtime.onChunkUnload(dim, cx, cz);
            }
            if (allowIngest) {
                emitUnloadColumn(dim, cx, cz);
            }
        }
        if (clientSide) {
            return;
        }
        if (eventKind == HostAbi.EV_CHUNK_LOAD) {
            scanChunkVanillaContainersAdjacentToMods26(sh, serverLevel, chunk, dim, cx, cz);
        } else if (eventKind == HostAbi.EV_CHUNK_UNLOAD) {
            untrackVanillaContainersInChunk26(dim, cx, cz);
        }
        ensureServerRuntimeInit();
        pushServerEvent(eventKind, 0, cx, cz, dim);
        runtime.dispatchIfActive(hookBit);
    }

    private void handlePlayerJoin(Object serverPlayer) throws Throwable {
        if (serverPlayer == null) {
            return;
        }
        ensureServerRuntimeInit();
        ServerHandles sh = ensureServerHandles(serverPlayer);
        long entityId = readEntityId(sh, serverPlayer);
        if (entityId != 0L) {
            serverPlayers.put(Long.valueOf(entityId), serverPlayer);
            syncSinglePlayer(sh, serverPlayer, entityId);
            publishPrimaryPlayerInv(runtime.playerInvSync(), entityId, true);
        }
        pushServerEvent(HostAbi.EV_PLAYER_JOIN, 0, (int) entityId, (int) (entityId >>> 32), 0);
        runtime.dispatchIfActive(HostAbi.HOOK_PLAYER_JOIN);
    }

    private void handlePlayerLeave(Object serverPlayer) throws Throwable {
        if (serverPlayer == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(serverPlayer);
        long entityId = readEntityId(sh, serverPlayer);
        if (entityId != 0L) {
            serverPlayers.remove(Long.valueOf(entityId));
            boolean removed = runtime.playerInvSync().removePlayer(entityId);
            publishPrimaryPlayerInv(runtime.playerInvSync(), 0L, removed);
        }
        pushServerEvent(HostAbi.EV_PLAYER_LEAVE, 0, (int) entityId, (int) (entityId >>> 32), 0);
        runtime.dispatchIfActive(HostAbi.HOOK_PLAYER_LEAVE);
    }

    private void handleCustomPayload(Object listener, Object packet) throws Throwable {
        ServerHandles sh = ensureServerHandles(listener != null ? listener : packet);
        Object player = (listener != null && sh != null && sh.sgplPlayer != null)
            ? sh.sgplPlayer.invokeExact(listener)
            : null;
        long senderEntityId = player != null ? readEntityId(sh, player) : 0L;
        Object payload = (packet != null && sh != null && sh.pktCustomPayload != null)
            ? sh.pktCustomPayload.invokeExact(packet)
            : null;
        String channelId = "";
        if (payload != null && sh != null && sh.customPayloadType != null && sh.customPayloadTypeId != null) {
            Object typeObj = sh.customPayloadType.invokeExact(payload);
            if (typeObj != null) {
                Object idObj = sh.customPayloadTypeId.invokeExact(typeObj);
                if (idObj != null) {
                    channelId = idObj.toString();
                }
            }
        }
        boolean handledViaBridge = false;
        if (packet != null) {
            HostNetPayloadBridge bridge = ensureNetPayloadBridge(packet.getClass().getClassLoader());
            HostNetPayloadBridge.DecodedPayload dec = bridge != null ? bridge.unwrapPacket(packet) : null;
            if (dec != null) {
                handledViaBridge = true;
                String decChannel = dec.channelId();
                if (channelId.isEmpty() && decChannel != null) {
                    channelId = decChannel;
                }
                byte[] data = dec.data();
                if (VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL.equals(decChannel)
                        || VanillaJeiTransferBridge.UTILITY_CHANNEL.equals(decChannel)) {
                    handleJeiCustomPayloadWithSender(player, senderEntityId, player != null, decChannel, data, 0, data.length);
                } else {
                    runtime.decodeAndEnqueueRemotePayload(false, senderEntityId, decChannel, data);
                }
            }
        }
        if (!handledViaBridge
            && (VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL.equals(channelId)
                || VanillaJeiTransferBridge.UTILITY_CHANNEL.equals(channelId))) {
            byte[] raw = extractPayloadBytes26(sh, payload);
            if (raw != null) {
                handleJeiCustomPayloadWithSender(player, senderEntityId, player != null, channelId, raw, 0, raw.length);
            }
        }
        dispatchNetC2sOnServerThread26(sh);
        CustomPayloadListener cb = customPayloadListener;
        if (cb != null) {
            cb.onCustomPayload(listener, player, channelId, payload);
        }
    }

    private void dispatchNetC2sOnServerThread26(ServerHandles sh) {
        Object srv = this.serverInstance;
        if (srv != null && sh != null && !isSameServerThread26(sh, srv) && srv instanceof Executor) {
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

    private byte[] extractPayloadBytes26(ServerHandles sh, Object payload) {
        byte[] direct = HostCoreRuntime.extractRawPayloadBytes(payload);
        if (direct != null) {
            return direct;
        }
        if (sh != null && sh.discardedPayloadData != null && sh.clsDiscardedPayload != null
            && sh.clsDiscardedPayload.isInstance(payload)) {
            try {
                return HostCoreRuntime.extractRawPayloadBytes(sh.discardedPayloadData.invokeExact(payload));
            } catch (Throwable t) {
                reportHookError("DiscardedPayload.data", t);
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
                ? resolveJeiPlayer26(senderPlayerId, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL)
                : resolveLocalJeiPlayer26());
        Object srv = resolveActiveServer();
        ServerHandles sh = ensureServerHandles(resolvedPlayer != null ? resolvedPlayer : srv);
        long capturedPid = senderPlayerId;
        if (capturedPid == 0L && resolvedPlayer != null && sh != null) {
            try {
                capturedPid = readEntityId(sh, resolvedPlayer);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                reportHookError("handleJeiTransfer26.entityId", t);
            }
        }
        final long authPid = capturedPid;
        if (srv != null && !isSameServerThread26(sh, srv) && srv instanceof Executor) {
            if (off < 0 || len < 0 || off > payload.length - len) {
                return null;
            }
            final byte[] copy = Arrays.copyOfRange(payload, off, off + len);
            ((Executor) srv).execute(new Runnable() {
                @Override
                public void run() {
                    executeJeiTransfer26(resolvedPlayer, authPid, copy, 0, copy.length);
                }
            });
            return null;
        }
        return executeJeiTransfer26(resolvedPlayer, authPid, payload, off, len);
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
                ? resolveJeiPlayer26(senderPlayerId, VanillaJeiTransferBridge.UTILITY_CHANNEL)
                : resolveLocalJeiPlayer26());
        Object srv = resolveActiveServer();
        ServerHandles sh = ensureServerHandles(resolvedPlayer != null ? resolvedPlayer : srv);
        if (srv != null && !isSameServerThread26(sh, srv) && srv instanceof Executor) {
            if (off < 0 || len < 0 || off > payload.length - len) {
                return null;
            }
            final byte[] copy = Arrays.copyOfRange(payload, off, off + len);
            ((Executor) srv).execute(new Runnable() {
                @Override
                public void run() {
                    executeJeiUtility26(resolvedPlayer, copy, 0, copy.length);
                }
            });
            return null;
        }
        return executeJeiUtility26(resolvedPlayer, payload, off, len);
    }

    private boolean isSameServerThread26(ServerHandles sh, Object srv) {
        if (sh == null || srv == null || sh.loopIsSameThread == null) {
            return false;
        }
        try {
            return (boolean) sh.loopIsSameThread.invokeExact(srv);
        } catch (Throwable t) {
            reportHookError("server.isSameThread", t);
            return false;
        }
    }

    private VanillaJeiTransferBridge.TransferResult executeJeiTransfer26(
        Object player, long capturedAuthPid, byte[] payload, int off, int len
    ) {
        Object resolved = player;
        ClassLoader cl = resolved != null ? resolved.getClass().getClassLoader() : resolveGameClassLoader();
        Object srv = resolveActiveServer();
        ServerHandles sh = ensureServerHandles(resolved != null ? resolved : srv);
        long livePid = 0L;
        Object invMenu = null;
        Object menu = null;
        boolean canReach = false;
        if (resolved != null && sh != null) {
            try {
                livePid = readEntityId(sh, resolved);
                if (capturedAuthPid != 0L && livePid != 0L && livePid != capturedAuthPid) {
                    diag.warn(
                        "AD26_JEI_SENDER_CHANGED",
                        "Rejected deferred JEI transfer: sender ID changed from " + capturedAuthPid + " to " + livePid
                    );
                    resolved = null;
                } else {
                    invMenu = sh.playerInventoryMenu != null ? sh.playerInventoryMenu.invokeExact(resolved) : null;
                    Object open = sh.playerContainerMenu != null ? sh.playerContainerMenu.invokeExact(resolved) : null;
                    menu = open != null ? open : invMenu;
                    if (menu != null) {
                        if (menu == invMenu) {
                            canReach = true;
                        } else if (sh.menuStillValid != null) {
                            canReach = (boolean) sh.menuStillValid.invokeExact(menu, resolved);
                        } else {
                            logOnceInfo("AD26_JEI_STILL_VALID_UNMAPPED",
                                "AbstractContainerMenu.stillValid unmapped; failing closed for JEI transfer");
                        }
                    }
                }
            } catch (Throwable t) {
                reportHookError("executeJeiTransfer26.menu", t);
            }
        }
        long authPid = capturedAuthPid != 0L ? capturedAuthPid : livePid;
        Integer revObj = menu != null ? jeiMenuRevisions.get(menu) : null;
        int curRev = revObj != null ? revObj.intValue() : 0;
        VanillaJeiTransferBridge.TransferResult res = runtime.dispatchJeiTransfer(
            payload, off, len, resolved, authPid, menu, jeiItemResolver26, curRev, canReach, cl
        );
        if (res != null && res.changed && menu != null) {
            jeiMenuRevisions.put(menu, Integer.valueOf(res.newRev));
            if (resolved != null && sh != null && authPid != 0L) {
                try {
                    boolean invChanged = syncSinglePlayer(sh, resolved, authPid);
                    publishPrimaryPlayerInv(runtime.playerInvSync(), authPid, invChanged);
                } catch (Throwable t) {
                    reportHookError("executeJeiTransfer26.syncPlayer", t);
                }
            }
        }
        return res;
    }

    private VanillaJeiTransferBridge.UtilityResult executeJeiUtility26(Object player, byte[] payload, int off, int len) {
        ClassLoader cl = player != null ? player.getClass().getClassLoader() : resolveGameClassLoader();
        Object srv = resolveActiveServer();
        ServerHandles sh = ensureServerHandles(player != null ? player : srv);
        Object menu = null;
        if (player != null && sh != null) {
            try {
                Object open = sh.playerContainerMenu != null ? sh.playerContainerMenu.invokeExact(player) : null;
                menu = open != null ? open
                    : (sh.playerInventoryMenu != null ? sh.playerInventoryMenu.invokeExact(player) : null);
            } catch (Throwable t) {
                reportHookError("executeJeiUtility26.menu", t);
            }
        }
        return runtime.dispatchJeiUtility(payload, off, len, player, menu, jeiItemResolver26, cl);
    }

    private Object resolveLocalJeiPlayer26() {
        if (runtime.isDedicatedServer()) {
            return null;
        }
        OffHeapRegion frame = runtime.hostFrame();
        long localPid = frame != null ? frame.getLong(HostAbi.HF_LOCAL_PLAYER_ENTITY) : 0L;
        if (localPid != 0L) {
            return serverPlayers.get(Long.valueOf(localPid));
        }
        if (serverPlayers.size() == 1) {
            return serverPlayers.values().iterator().next();
        }
        return null;
    }

    private boolean isLocalPrimaryPlayer26(long playerEntityId) {
        if (runtime.isDedicatedServer()) {
            return false;
        }
        OffHeapRegion frame = runtime.hostFrame();
        long localPid = frame != null ? frame.getLong(HostAbi.HF_LOCAL_PLAYER_ENTITY) : 0L;
        return playerEntityId == 0L || (localPid != 0L && playerEntityId == localPid);
    }

    private JeiDefaultHandles26 ensureJeiDefaultHandles26(ClassLoader cl) {
        SymbolTable syms = runtime.symbolTable();
        if (syms == null || cl == null) {
            return null;
        }
        JeiDefaultHandles26 existing = this.jeiDefaultHandles;
        if (existing != null && existing.symbols == syms && existing.loader == cl) {
            return existing;
        }
        synchronized (jeiDefaultHandlesLock) {
            existing = this.jeiDefaultHandles;
            if (existing != null && existing.symbols == syms && existing.loader == cl) {
                return existing;
            }
            JeiDefaultHandles26 created = new JeiDefaultHandles26(syms, cl, diag);
            this.jeiDefaultHandles = created;
            return created;
        }
    }

    private boolean sendPlayerNetS2c26(long playerEntityId, String channel, byte[] payload, int off, int len) {
        if (isLocalPrimaryPlayer26(playerEntityId)) {
            return runtime.enqueueNetS2cLocal(playerEntityId, channel, payload, off, len);
        }
        Object player = serverPlayers.get(Long.valueOf(playerEntityId));
        if (player == null) {
            diag.warn("AD26_NET_S2C_NO_PLAYER", "Dropped S2C payload channel='" + channel + "': player " + playerEntityId + " not found");
            return false;
        }
        ClassLoader playerCl = player.getClass().getClassLoader();
        JeiDefaultHandles26 jh = ensureJeiDefaultHandles26(playerCl);
        if (jh == null || jh.spConnection == null) {
            diag.warn("AD26_NET_S2C_UNBOUND", "Dropped S2C payload channel='" + channel + "': server custom-payload handles unmapped");
            return false;
        }
        try {
            Object conn = jh.spConnection.invokeExact(player);
            if (conn == null) {
                diag.warn("AD26_NET_S2C_NO_CONN", "Dropped S2C payload channel='" + channel + "': player " + playerEntityId + " has null connection");
                return false;
            }
            byte[] copy = Arrays.copyOfRange(payload, off, off + len);
            HostNetPayloadBridge bridge = ensureNetPayloadBridge(playerCl);
            if (bridge != null) {
                Object pkt = bridge.wrapClientboundPacket(channel, copy);
                if (pkt == null) {
                    diag.warn("AD26_NET_S2C_BAD_CHANNEL", "Dropped S2C payload channel='" + channel + "': failed to wrap custom payload");
                    return false;
                }
                return bridge.sendPacket(conn, pkt);
            }
            if (jh.connSend == null || jh.idParse == null
                || jh.discardedPayloadCtor == null || jh.clientboundCustomPayloadCtor == null) {
                diag.warn("AD26_NET_S2C_UNBOUND", "Dropped S2C payload channel='" + channel + "': server custom-payload handles unmapped");
                return false;
            }
            Object id = jh.idParse.invokeExact((Object) channel);
            if (id == null) {
                diag.warn("AD26_NET_S2C_BAD_CHANNEL", "Dropped S2C payload channel='" + channel + "': invalid Identifier");
                return false;
            }
            Object disc = jh.discardedPayloadCtor.invokeExact(id, (Object) copy);
            Object pkt = jh.clientboundCustomPayloadCtor.invokeExact(disc);
            jh.connSend.invokeExact(conn, pkt);
            return true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("AD26_NET_S2C_SEND_FAIL", "Failed sending S2C payload channel='" + channel + "' to player " + playerEntityId + ": " + t);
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
            HostNetPayloadBridge bound = HostNetPayloadBridge.bind(HostAbi.MC_26_1_2, syms, useCl, diag);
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

    private boolean handleCmdNetSendServer26() {
        boolean dedicated = runtime.isDedicatedServer();
        ClassLoader remoteCl = null;
        boolean hasRemote = false;
        for (Map.Entry<Long, Object> e : serverPlayers.entrySet()) {
            Long pidObj = e.getKey();
            Object pl = e.getValue();
            if (pidObj == null || pl == null) {
                continue;
            }
            if (dedicated || !isLocalPrimaryPlayer26(pidObj.longValue())) {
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
                && isLocalPrimaryPlayer26(targetId)) {
                break;
            }
            byte[] body = runtime.popAnyPacketArena(true, meta);
            if (body == null) {
                break;
            }
            if (targetRaw == HostCoreRuntime.NET_TARGET_TRACKING) {
                logOnceInfo("AD26_NET_S2C_TRACKING_UNSUPPORTED",
                    "Skipped CMD_NET_SEND tracking-chunk packet: chunk watcher bitset unbound");
                continue;
            }
            String channel = HostCoreRuntime.resolvePacketChannelName(chanHash);
            byte[] wireData = HostCoreRuntime.CHANNEL_MARROW_RAW.equals(channel)
                ? HostCoreRuntime.encodeMarrowRawFrame(chanHash, targetRaw, body)
                : body;
            if (wireData == null) {
                diag.warn("AD26_NET_S2C_OVERSIZE", "Dropped oversized S2C packet channel='" + channel + "' len=" + body.length);
                continue;
            }
            Object pkt = bridge.wrapClientboundPacket(channel, wireData);
            if (pkt == null) {
                continue;
            }
            if (isBroadcast) {
                for (Map.Entry<Long, Object> e : serverPlayers.entrySet()) {
                    Long pidObj = e.getKey();
                    Object pl = e.getValue();
                    if (pidObj == null || pl == null || (!dedicated && isLocalPrimaryPlayer26(pidObj.longValue()))) {
                        continue;
                    }
                    sendWrappedToServerPlayer26(bridge, pl, pkt);
                }
                if (!dedicated) {
                    // Deliver the local copy to the separate inbound queue so later flushes do not resend it.
                    runtime.enqueueNetS2cLocalRaw(chanHash, 0, body);
                }
            } else {
                Object pl = serverPlayers.get(Long.valueOf(targetId));
                if (pl != null) {
                    sendWrappedToServerPlayer26(bridge, pl, pkt);
                }
            }
        }
        return true;
    }

    private void sendWrappedToServerPlayer26(HostNetPayloadBridge bridge, Object player, Object pkt) {
        JeiDefaultHandles26 jh = ensureJeiDefaultHandles26(player.getClass().getClassLoader());
        if (jh == null || jh.spConnection == null) {
            return;
        }
        try {
            Object conn = jh.spConnection.invokeExact(player);
            if (conn != null) {
                bridge.sendPacket(conn, pkt);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportHookError("net.spConnection", t);
        }
    }

    private boolean handleCmdNetSendClient26() {
        if (runtime.isDedicatedServer()) {
            return false;
        }
        Object mc = minecraftInstance;
        if (mc == null) {
            return false;
        }
        if (resolveActiveServer() != null) {
            return true;
        }
        ClientHandles ch = ensureClientHandles(mc);
        if (ch == null || ch.mcGetConnection == null) {
            return false;
        }
        Object conn;
        try {
            conn = ch.mcGetConnection.invokeExact(mc);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportHookError("net.mcGetConnection", t);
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
                diag.warn("AD26_NET_C2S_OVERSIZE", "Dropped oversized C2S packet channel='" + channel + "' len=" + body.length);
                continue;
            }
            Object pkt = bridge.wrapServerboundPacket(channel, wireData);
            if (pkt != null) {
                bridge.sendPacket(conn, pkt);
            }
        }
        return true;
    }

    private HostCoreRuntime.ResolvedJeiRecipe resolveRecipeManagerRecipe26(
        int recipeId, long categoryHash, VanillaJeiTransferBridge.VanillaMenuLayout layout
    ) {
        if (layout == null || (categoryHash != 0L && layout.defaultCategoryHash() != categoryHash)) {
            return null;
        }
        Object srv = resolveActiveServer();
        if (srv == null) {
            return null;
        }
        ServerHandles sh = ensureServerHandles(srv);
        JeiDefaultHandles26 jh = ensureJeiDefaultHandles26(srv.getClass().getClassLoader());
        if (jh == null || jh.srvGetRecipeManager == null || jh.rmGetRecipes == null
            || jh.holderId == null || jh.holderValue == null) {
            return null;
        }
        try {
            Object mgr = jh.srvGetRecipeManager.invokeExact(srv);
            Object recsObj = mgr != null ? jh.rmGetRecipes.invokeExact(mgr) : null;
            if (!(recsObj instanceof Iterable)) {
                return null;
            }
            for (Object holder : (Iterable<?>) recsObj) {
                if (holder == null) {
                    continue;
                }
                Object idObj = jh.holderId.invokeExact(holder);
                if (idObj != null && jh.clsResourceKey != null && jh.clsResourceKey.isInstance(idObj)
                    && sh != null && sh.resourceKeyIdentifier != null) {
                    idObj = sh.resourceKeyIdentifier.invokeExact(idObj);
                }
                String idStr = canonicalRegistryName(idObj != null ? idObj.toString() : null);
                if (idStr == null || (int) Xxh64.hash(idStr) != recipeId) {
                    continue;
                }
                Object rec = jh.holderValue.invokeExact(holder);
                if (rec == null) {
                    return null;
                }
                int mrcpType = jh.classifyRecipeType(rec);
                if (!HostCoreRuntime.layoutMatchesMrcpType(layout, mrcpType)) {
                    return null;
                }
                List<?> rawIngs = null;
                if (jh.recipePlacementInfo != null && jh.placementIngredients != null) {
                    Object pi = jh.recipePlacementInfo.invokeExact(rec);
                    Object listObj = pi != null ? jh.placementIngredients.invokeExact(pi) : null;
                    if (listObj instanceof List) {
                        rawIngs = (List<?>) listObj;
                    }
                }
                if (rawIngs == null && jh.recipeGetIngredients != null) {
                    Object listObj = jh.recipeGetIngredients.invokeExact(rec);
                    if (listObj instanceof List) {
                        rawIngs = (List<?>) listObj;
                    }
                }
                if (rawIngs == null || rawIngs.isEmpty() || rawIngs.size() > 64) {
                    return null;
                }
                int gw = 0;
                int gh = 0;
                if (mrcpType == 0) {
                    if (jh.shapedW == null || jh.shapedH == null) {
                        return null;
                    }
                    gw = (int) jh.shapedW.invokeExact(rec);
                    gh = (int) jh.shapedH.invokeExact(rec);
                    if (gw < 1 || gw > 3 || gh < 1 || gh > 3 || rawIngs.size() < gw * gh) {
                        return null;
                    }
                }
                int count = mrcpType == 0 ? (gw * gh) : rawIngs.size();
                VanillaJeiTransferBridge.RecipeSlot[] slots = new VanillaJeiTransferBridge.RecipeSlot[count];
                for (int i = 0; i < count; i++) {
                    Object ing = rawIngs.get(i);
                    if (ing instanceof Optional) {
                        Optional<?> opt = (Optional<?>) ing;
                        ing = opt.isPresent() ? opt.get() : null;
                    }
                    if (ing == null) {
                        slots[i] = VanillaJeiTransferBridge.RecipeSlot.empty(i);
                        continue;
                    }
                    VanillaJeiTransferBridge.RecipeSlot rs = decodeIngredient26(sh, jh, ing, i);
                    if (rs == null) {
                        return null;
                    }
                    slots[i] = rs;
                }
                return new HostCoreRuntime.ResolvedJeiRecipe(slots, gw, gh);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportHookError("resolveRecipeManagerRecipe26", t);
        }
        return null;
    }

    private VanillaJeiTransferBridge.RecipeSlot decodeIngredient26(
        ServerHandles sh, JeiDefaultHandles26 jh, Object ing, int localIdx
    ) throws Throwable {
        if (jh.ingredientItems != null && jh.holderVal != null && sh != null) {
            Object streamObj = jh.ingredientItems.invokeExact(ing);
            if (streamObj instanceof java.util.stream.Stream) {
                Object[] holders;
                try (java.util.stream.Stream<?> st = (java.util.stream.Stream<?>) streamObj) {
                    holders = st.toArray();
                }
                if (holders.length == 0) {
                    return VanillaJeiTransferBridge.RecipeSlot.empty(localIdx);
                }
                long[] tmp = new long[holders.length];
                int valid = 0;
                for (int k = 0; k < holders.length; k++) {
                    Object hObj = holders[k];
                    Object item = hObj != null ? jh.holderVal.invokeExact(hObj) : null;
                    long ih = item != null ? resolveItemHash(sh, item) : 0L;
                    if (ih != 0L) {
                        tmp[valid++] = ih;
                    }
                }
                if (valid == 0) {
                    return null;
                }
                return valid == 1
                    ? VanillaJeiTransferBridge.RecipeSlot.exact(localIdx, tmp[0], 1)
                    : VanillaJeiTransferBridge.RecipeSlot.anyOf(localIdx, Arrays.copyOf(tmp, valid), 1);
            }
        }
        if (jh.ingredientGetItems != null) {
            Object itemsArr = jh.ingredientGetItems.invokeExact(ing);
            if (itemsArr == null || !itemsArr.getClass().isArray()) {
                return null;
            }
            int n = Array.getLength(itemsArr);
            if (n == 0) {
                return VanillaJeiTransferBridge.RecipeSlot.empty(localIdx);
            }
            long[] tmp = new long[n];
            int valid = 0;
            for (int k = 0; k < n; k++) {
                long ih = jeiItemResolver26.itemHash(Array.get(itemsArr, k));
                if (ih != 0L) {
                    tmp[valid++] = ih;
                }
            }
            if (valid == 0) {
                return null;
            }
            return valid == 1
                ? VanillaJeiTransferBridge.RecipeSlot.exact(localIdx, tmp[0], 1)
                : VanillaJeiTransferBridge.RecipeSlot.anyOf(localIdx, Arrays.copyOf(tmp, valid), 1);
        }
        return null;
    }

    private static final class JeiDefaultHandles26 {
        final SymbolTable symbols;
        final ClassLoader loader;
        final MethodHandle spConnection;
        final MethodHandle connSend;
        final MethodHandle idParse;
        final MethodHandle discardedPayloadCtor;
        final MethodHandle clientboundCustomPayloadCtor;
        final MethodHandle srvGetRecipeManager;
        final MethodHandle rmGetRecipes;
        final MethodHandle holderId;
        final MethodHandle holderValue;
        final Class<?> clsResourceKey;
        final Class<?> clsShaped;
        final Class<?> clsShapeless;
        final Class<?> clsSmelting;
        final Class<?> clsBlasting;
        final Class<?> clsSmoking;
        final Class<?> clsCampfire;
        final Class<?> clsStonecutter;
        final Class<?> clsAbstractCooking;
        final Class<?> clsSingleItem;
        final MethodHandle shapedW;
        final MethodHandle shapedH;
        final MethodHandle recipePlacementInfo;
        final MethodHandle placementIngredients;
        final MethodHandle recipeGetIngredients;
        final MethodHandle ingredientItems;
        final MethodHandle ingredientGetItems;
        final MethodHandle holderVal;
        final MethodHandle srvRegistryAccess;
        final MethodHandle recipeGetResultItem;
        final MethodHandle shapedResult;
        final MethodHandle shapelessResult;
        final MethodHandle cookingResult;
        final MethodHandle singleItemResult;
        final Class<?> clsItemStackTemplate;
        final MethodHandle itemStackTemplateCreate;
        final MethodHandle cookingTime;
        final MethodHandle cookingExp;
        final MethodHandle regGetTags;
        final MethodHandle tagKeyLocation;
        final MethodHandle holderSetStream;
        final Class<?> clsPair;
        final MethodHandle pairFirst;
        final MethodHandle pairSecond;
        final Class<?> clsHolderSetNamed;
        final MethodHandle namedKey;

        JeiDefaultHandles26(SymbolTable sym, ClassLoader cl, HostDiagRing diag) {
            this.symbols = sym;
            this.loader = cl;
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            String clsId = "net/minecraft/resources/Identifier";
            String clsRk = "net/minecraft/resources/ResourceKey";
            String clsSp = "net/minecraft/server/level/ServerPlayer";
            String clsScpl = "net/minecraft/server/network/ServerCommonPacketListenerImpl";
            String clsPkt = "net/minecraft/network/protocol/Packet";
            String clsCpp = "net/minecraft/network/protocol/common/custom/CustomPacketPayload";
            String clsDisc = "net/minecraft/network/protocol/common/custom/DiscardedPayload";
            String clsCb = "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket";
            String clsRm = "net/minecraft/world/item/crafting/RecipeManager";
            String clsRh = "net/minecraft/world/item/crafting/RecipeHolder";
            String clsRec = "net/minecraft/world/item/crafting/Recipe";
            String clsPi = "net/minecraft/world/item/crafting/PlacementInfo";
            String clsIng = "net/minecraft/world/item/crafting/Ingredient";
            String clsSh = "net/minecraft/world/item/crafting/ShapedRecipe";
            String clsStk = "net/minecraft/world/item/ItemStack";
            this.spConnection = bindGetter(sym, cl, pub, diag, clsSp, "connection", false, MT_O_O, false);
            this.connSend = bindMethod(sym, cl, pub, diag, clsScpl, "send", "(L" + clsPkt + ";)V", false, MT_V_OO, false);
            MethodHandle idP = bindMethod(sym, cl, pub, diag, clsId, "tryParse",
                "(Ljava/lang/String;)L" + clsId + ";", true, MT_O_O, false);
            if (idP == null) {
                idP = bindMethod(sym, cl, pub, diag, clsId, "parse",
                    "(Ljava/lang/String;)L" + clsId + ";", true, MT_O_O, false);
            }
            this.idParse = idP;
            MethodHandle discCtor = bindMethod(sym, cl, pub, diag, clsDisc, "<init>",
                "(L" + clsId + ";[B)V", false, MT_O_OO, false);
            if (discCtor == null) {
                discCtor = bindCtorOpt(sym, cl, pub, diag, clsDisc, MT_O_OO, clsId, "[B");
            }
            this.discardedPayloadCtor = discCtor;
            MethodHandle cbCtor = bindMethod(sym, cl, pub, diag, clsCb, "<init>",
                "(L" + clsCpp + ";)V", false, MT_O_O, false);
            if (cbCtor == null) {
                cbCtor = bindCtorOpt(sym, cl, pub, diag, clsCb, MT_O_O, clsCpp);
            }
            this.clientboundCustomPayloadCtor = cbCtor;
            this.srvGetRecipeManager = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_MINECRAFT_SERVER,
                "getRecipeManager", "()L" + clsRm + ";", false, MT_O_O, false);
            this.rmGetRecipes = bindMethod(sym, cl, pub, diag, clsRm, "getRecipes",
                "()Ljava/util/Collection;", false, MT_O_O, false);
            MethodHandle hId = bindMethod(sym, cl, pub, diag, clsRh, "id",
                "()L" + clsRk + ";", false, MT_O_O, false);
            if (hId == null) {
                hId = bindMethod(sym, cl, pub, diag, clsRh, "id",
                    "()L" + clsId + ";", false, MT_O_O, false);
            }
            this.holderId = hId;
            this.holderValue = bindMethod(sym, cl, pub, diag, clsRh, "value",
                "()L" + clsRec + ";", false, MT_O_O, false);
            this.clsResourceKey = loadClassOpt(sym, cl, clsRk, diag);
            this.clsShaped = loadClassOpt(sym, cl, clsSh, diag);
            this.clsShapeless = loadClassOpt(sym, cl, "net/minecraft/world/item/crafting/ShapelessRecipe", diag);
            this.clsSmelting = loadClassOpt(sym, cl, "net/minecraft/world/item/crafting/SmeltingRecipe", diag);
            this.clsBlasting = loadClassOpt(sym, cl, "net/minecraft/world/item/crafting/BlastingRecipe", diag);
            this.clsSmoking = loadClassOpt(sym, cl, "net/minecraft/world/item/crafting/SmokingRecipe", diag);
            this.clsCampfire = loadClassOpt(sym, cl, "net/minecraft/world/item/crafting/CampfireCookingRecipe", diag);
            this.clsStonecutter = loadClassOpt(sym, cl, "net/minecraft/world/item/crafting/StonecutterRecipe", diag);
            this.clsAbstractCooking = loadClassOpt(sym, cl, "net/minecraft/world/item/crafting/AbstractCookingRecipe", diag);
            this.clsSingleItem = loadClassOpt(sym, cl, "net/minecraft/world/item/crafting/SingleItemRecipe", diag);
            this.shapedW = bindMethod(sym, cl, pub, diag, clsSh, "getWidth", "()I", false, MT_I_O, false);
            this.shapedH = bindMethod(sym, cl, pub, diag, clsSh, "getHeight", "()I", false, MT_I_O, false);
            this.recipePlacementInfo = bindMethod(sym, cl, pub, diag, clsRec, "placementInfo",
                "()L" + clsPi + ";", false, MT_O_O, false);
            this.placementIngredients = bindMethod(sym, cl, pub, diag, clsPi, "ingredients",
                "()Ljava/util/List;", false, MT_O_O, false);
            MethodHandle ings = bindMethod(sym, cl, pub, diag, clsRec, "getIngredients",
                "()Lnet/minecraft/core/NonNullList;", false, MT_O_O, false);
            if (ings == null) {
                ings = bindMethod(sym, cl, pub, diag, clsRec, "getIngredients",
                    "()Ljava/util/List;", false, MT_O_O, false);
            }
            this.recipeGetIngredients = ings;
            this.ingredientItems = bindMethod(sym, cl, pub, diag, clsIng, "items",
                "()Ljava/util/stream/Stream;", false, MT_O_O, false);
            this.ingredientGetItems = bindMethod(sym, cl, pub, diag, clsIng, "getItems",
                "()[L" + clsStk + ";", false, MT_O_O, false);
            this.holderVal = bindMethod(sym, cl, pub, diag, "net/minecraft/core/Holder", "value",
                "()Ljava/lang/Object;", false, MT_O_O, false);
            MethodHandle ra = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_MINECRAFT_SERVER,
                "registryAccess", "()Lnet/minecraft/core/RegistryAccess$Frozen;", false, MT_O_O, false);
            if (ra == null) {
                ra = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_MINECRAFT_SERVER,
                    "registryAccess", "()Lnet/minecraft/core/RegistryAccess;", false, MT_O_O, false);
            }
            this.srvRegistryAccess = ra;
            this.recipeGetResultItem = bindMethod(sym, cl, pub, diag, clsRec, "getResultItem",
                "(Lnet/minecraft/core/HolderLookup$Provider;)L" + clsStk + ";", false, MT_O_OO, false);
            this.shapedResult = bindResultAccessor(sym, cl, pub, diag, clsSh, clsStk);
            this.shapelessResult = bindResultAccessor(sym, cl, pub, diag,
                "net/minecraft/world/item/crafting/ShapelessRecipe", clsStk);
            String clsCook = "net/minecraft/world/item/crafting/AbstractCookingRecipe";
            this.cookingResult = bindResultAccessor(sym, cl, pub, diag, clsCook, clsStk);
            this.singleItemResult = bindResultAccessor(sym, cl, pub, diag,
                "net/minecraft/world/item/crafting/SingleItemRecipe", clsStk);
            String clsTpl = "net/minecraft/world/item/ItemStackTemplate";
            this.clsItemStackTemplate = loadClassOpt(sym, cl, clsTpl, diag);
            this.itemStackTemplateCreate = this.clsItemStackTemplate != null
                ? bindMethod(sym, cl, pub, diag, clsTpl, "create", "()L" + clsStk + ";", false, MT_O_O, false)
                : null;
            MethodHandle ct = bindMethod(sym, cl, pub, diag, clsCook, "cookingTime", "()I", false, MT_I_O, false);
            if (ct == null) {
                ct = bindMethod(sym, cl, pub, diag, clsCook, "getCookingTime", "()I", false, MT_I_O, false);
            }
            this.cookingTime = ct;
            MethodHandle ce = bindMethod(sym, cl, pub, diag, clsCook, "experience", "()F", false, MT_F_O, false);
            if (ce == null) {
                ce = bindMethod(sym, cl, pub, diag, clsCook, "getExperience", "()F", false, MT_F_O, false);
            }
            this.cookingExp = ce;
            this.regGetTags = bindMethod(sym, cl, pub, diag, "net/minecraft/core/Registry",
                "getTags", "()Ljava/util/stream/Stream;", false, MT_O_O, false);
            MethodHandle tkl = bindMethod(sym, cl, pub, diag, "net/minecraft/tags/TagKey",
                "location", "()L" + clsId + ";", false, MT_O_O, false);
            if (tkl == null) {
                tkl = bindMethod(sym, cl, pub, diag, "net/minecraft/tags/TagKey",
                    "location", "()Lnet/minecraft/resources/ResourceLocation;", false, MT_O_O, false);
            }
            this.tagKeyLocation = tkl;
            this.holderSetStream = bindMethod(sym, cl, pub, diag, "net/minecraft/core/HolderSet",
                "stream", "()Ljava/util/stream/Stream;", false, MT_O_O, false);
            Class<?> pairC = null;
            MethodHandle pf = null;
            MethodHandle ps = null;
            try {
                pairC = Class.forName("com.mojang.datafixers.util.Pair", false, cl);
                pf = pub.findVirtual(pairC, "getFirst", MethodType.methodType(Object.class)).asType(MT_O_O);
                ps = pub.findVirtual(pairC, "getSecond", MethodType.methodType(Object.class)).asType(MT_O_O);
            } catch (ReflectiveOperationException | LinkageError e) {
                pairC = null;
            }
            this.clsPair = pairC;
            this.pairFirst = pf;
            this.pairSecond = ps;
            String clsNamed = "net/minecraft/core/HolderSet$Named";
            this.clsHolderSetNamed = loadClassOpt(sym, cl, clsNamed, diag);
            this.namedKey = bindMethod(sym, cl, pub, diag, clsNamed, "key",
                "()Lnet/minecraft/tags/TagKey;", false, MT_O_O, false);
        }

        private static MethodHandle bindResultAccessor(
            SymbolTable sym, ClassLoader cl, MethodHandles.Lookup pub, HostDiagRing diag,
            String owner, String clsStk
        ) {
            MethodHandle mh = bindMethod(sym, cl, pub, diag, owner, "result", "()L" + clsStk + ";", false, MT_O_O, false);
            if (mh == null) {
                mh = bindGetter(sym, cl, pub, diag, owner, "result", false, MT_O_O, false);
            }
            if (mh == null) {
                MethodHandles.Lookup priv = privateLookupFor(sym, cl, owner, diag);
                if (priv != null) {
                    mh = bindGetter(sym, cl, priv, diag, owner, "result", false, MT_O_O, false);
                }
            }
            return mh;
        }

        private static MethodHandle bindCtorOpt(
            SymbolTable sym, ClassLoader cl, MethodHandles.Lookup pub, HostDiagRing diag,
            String owner, MethodType adapted, String... paramSpecs
        ) {
            Class<?> ownerCls = loadClassOpt(sym, cl, owner, diag);
            if (ownerCls == null) {
                return null;
            }
            Class<?>[] params = new Class<?>[paramSpecs.length];
            for (int i = 0; i < paramSpecs.length; i++) {
                String spec = paramSpecs[i];
                if ("[B".equals(spec)) {
                    params[i] = byte[].class;
                } else {
                    Class<?> pc = loadClassOpt(sym, cl, spec, diag);
                    if (pc == null) {
                        return null;
                    }
                    params[i] = pc;
                }
            }
            try {
                return pub.findConstructor(ownerCls, MethodType.methodType(void.class, params)).asType(adapted);
            } catch (ReflectiveOperationException | IllegalArgumentException | LinkageError e) {
                diag.info("AD26_BIND_MISS", "Optional constructor " + owner + ": " + e.getMessage());
                return null;
            }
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

    private Object resolveJeiPlayer26(long entityId, String channel) {
        if (entityId != 0L) {
            return serverPlayers.get(Long.valueOf(entityId));
        }
        return null;
    }

    private Object handleRedirectUseItemOn(
        Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
    ) throws Throwable {
        ServerHandles sh = ensureServerHandles(gameMode != null ? gameMode : level);
        int out = fireUseItemOnEvent(sh, player, level, stack, hand, hitResult);
        if ((out & HostAbi.OUT_CANCEL_INTERACT) != 0 && sh != null && sh.resConsume != null) {
            return sh.resConsume;
        }
        if ((out & HostAbi.OUT_CANCEL_EVENT) != 0 && sh != null && sh.resFail != null) {
            return sh.resFail;
        }
        if (sh != null && sh.spgmUseItemOn != null) {
            return sh.spgmUseItemOn.invokeExact(gameMode, player, level, stack, hand, hitResult);
        }
        return invokeFallbackUseItemOn(gameMode, player, level, stack, hand, hitResult);
    }

    private void handleUseItemOnHead(
        Object player, Object level, Object stack, Object hand, Object hitResult
    ) throws Throwable {
        ServerHandles sh = ensureServerHandles(level != null ? level : player);
        fireUseItemOnEvent(sh, player, level, stack, hand, hitResult);
    }

    private int fireUseItemOnEvent(
        ServerHandles sh, Object player, Object level, Object stack, Object hand, Object hitResult
    ) throws Throwable {
        if (level == null || hitResult == null) {
            return 0;
        }
        boolean isClient = isClientSideLevel(sh, level);
        long playerId = readEntityId(sh, player);
        int dim = resolveDimensionId(sh, level);
        Object pos = (sh != null && sh.bhrGetBlockPos != null) ? sh.bhrGetBlockPos.invokeExact(hitResult) : null;
        if (pos == null) {
            return 0;
        }
        long pos64 = readBlockPosLong(sh, pos);
        int face = 0;
        if (sh != null && sh.bhrGetDirection != null) {
            Object dir = sh.bhrGetDirection.invokeExact(hitResult);
            if (dir != null) {
                face = (sh.dirGet3DDataValue != null)
                    ? (int) sh.dirGet3DDataValue.invokeExact(dir)
                    : (dir instanceof Enum<?> ? ((Enum<?>) dir).ordinal() : 0);
            }
        }
        int handOrd = (hand instanceof Enum<?>) ? (((Enum<?>) hand).ordinal() & 1) : 0;
        boolean sneaking = (player != null && sh != null && sh.entityIsShiftKeyDown != null)
            && (boolean) sh.entityIsShiftKeyDown.invokeExact(player);
        Object state = (sh != null && sh.levelGetBlockState != null)
            ? sh.levelGetBlockState.invokeExact(level, pos)
            : null;
        if (!isClient && face >= 0 && face <= 5) {
            recordPlacementFace26(false, dim, offsetBlockPos64(pos64, face), face,
                Thread.currentThread().getId(), runtime.serverTickCount());
        }
        return dispatchBlockInteractEvent26(
            sh, isClient, playerId, dim, pos64, face, -1, state, handOrd, sneaking, stack);
    }

    private int dispatchBlockInteractEvent26(
        ServerHandles sh, boolean isClient, long playerId, int dim, long pos64, int face,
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
                effectiveDefId = resolveBlockDefId(sh, state);
            }
        }
        if (effectiveDefId == 0 && defId >= 0 && defId < WorldEventGate.DEF_ID_MASK) {
            effectiveDefId = defId + 1;
        }
        if (effectiveDefId > 0) {
            int stateMeta = (resolver != null && state != null) ? (resolver.resolveStateMeta(state) & 0xFFFF) : 0;
            return runtime.onBlockEvent(
                isClient, false, HostAbi.EV_BLOCK_INTERACT, playerId, dim,
                WorldEventGate.packBlockPos(x, y, z), face, effectiveDefId, stateMeta, handOrd, sneaking, stack);
        }
        return runtime.onBlockEvent(
            isClient, false, HostAbi.EV_BLOCK_INTERACT, playerId, dim,
            x, y, z, face, state, handOrd, sneaking, stack);
    }

    private boolean handleDestroyBlockHead(Object gameMode, Object pos) throws Throwable {
        if (gameMode == null || pos == null) {
            return false;
        }
        ServerHandles sh = ensureServerHandles(gameMode);
        Object level = (sh != null && sh.spgmLevel != null) ? sh.spgmLevel.invokeExact(gameMode) : null;
        Object player = (sh != null && sh.spgmPlayer != null) ? sh.spgmPlayer.invokeExact(gameMode) : null;
        boolean isClient = level != null && isClientSideLevel(sh, level);
        long playerId = readEntityId(sh, player);
        int dim = level != null ? resolveDimensionId(sh, level) : 0;
        long pos64 = readBlockPosLong(sh, pos);
        Object state = (level != null && sh != null && sh.levelGetBlockState != null)
            ? sh.levelGetBlockState.invokeExact(level, pos)
            : null;
        boolean sneaking = (player != null && sh != null && sh.entityIsShiftKeyDown != null)
            && (boolean) sh.entityIsShiftKeyDown.invokeExact(player);
        int extraFlags = isPlayerCreative(sh, player, gameMode) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        int out = runtime.onBlockEvent(
            isClient, false, HostAbi.EV_BLOCK_BREAK, playerId, dim,
            WorldEventGate.unpackX(pos64), WorldEventGate.unpackY(pos64), WorldEventGate.unpackZ(pos64),
            0, state, 0, sneaking, null, extraFlags);
        boolean suppress = runtime.consumeLastBlockBreakSuppressVanillaDrops();
        if ((out & HostAbi.OUT_CANCEL_EVENT) != 0) {
            return true;
        }
        runtime.worldEventGate().enterPlayerDestroy();
        runtime.enterPlayerDestroyScope(level, pos64, suppress);
        return false;
    }

    private void handleDestroyBlockTail() {
        WorldEventGate gate = runtime.worldEventGate();
        if (gate.isInPlayerDestroy()) {
            gate.exitPlayerDestroy();
        }
        runtime.exitPlayerDestroyScope();
    }

    private synchronized void handleRegisterContent() {
        runtime.setSoundPlayer(soundPlayer);
        if (registriesBootstrapped) {
            return;
        }
        ClassLoader cl = resolveGameClassLoader();
        if (cl != null) {
            ensureServerHandlesForLoader(cl);
        }
        boolean completed = registerClotContent(cl);
        if (!contentListenerFired) {
            ContentRegistrationListener listener = contentRegistrationListener;
            if (listener != null) {
                contentListenerFired = true;
                listener.onRegisterContent(runtime, cl);
            }
        }
        if (completed) {
            registriesBootstrapped = true;
        }
        if (runtime.isDedicatedServer()) {
            ensureServerRuntimeInit();
        }
        runtime.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT);
        if (creativeTabsDirty) {
            populateCreativeTabs(cl != null ? cl : resolveGameClassLoader());
        }
        Object activeMc = this.minecraftInstance;
        if (activeMc != null && !runtime.isDedicatedServer()) {
            ClassLoader useCl = cl != null ? cl : resolveGameClassLoader();
            maybeRegisterKeybinds(ensureClientHandles(activeMc), activeMc, useCl);
            maybeRegisterBlockColors(activeMc, useCl);
        }
    }

    private ClassLoader resolveGameClassLoader() {
        Object src = serverInstance != null ? serverInstance : minecraftInstance;
        if (src != null && src.getClass().getClassLoader() != null) {
            return src.getClass().getClassLoader();
        }
        ServerHandles sh = serverHandles;
        if (sh != null && sh.loader != null) {
            return sh.loader;
        }
        ClientHandles ch = clientHandles;
        if (ch != null && ch.loader != null) {
            return ch.loader;
        }
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null) {
            return tccl;
        }
        return MinecraftAdapter26.class.getClassLoader();
    }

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
                diag.warn("AD26_CLOT_SECT_READ_FAIL",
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
        Set<Integer> blocksWithMsh2 = new java.util.HashSet<Integer>();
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
                        diag.warn("AD26_MCNT_SHAPE_ERR", "Invalid MCNT shapes in section " + i + ": " + e.getMessage());
                    }
                    try {
                        secProps = ProxyBlockFactory.parseStatePropsFromMcnt(sec);
                    } catch (IllegalArgumentException e) {
                        diag.warn("AD26_MCNT_STATE_ERR", "Invalid MCNT state props in section " + i + ": " + e.getMessage());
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
                    diag.warn("AD26_MCNT_ITEM_ERR", "Invalid MCNT item table: " + e.getMessage());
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
                diag.info("AD26_MCNT_MERGED",
                    "Merged " + validMcnts.size() + " MCNT sections: blocks=" + blocks.length + " items=" + items.length);
            }
        }
        List<ProxyEntityFactory.EntityDef> entities =
            HostCoreRuntime.mergeMcntEntities(validMcnts, diag, "AD26_MCNT_ENT_ERR");
        List<ProxyEntityFactory.EffectDef> effects =
            HostCoreRuntime.mergeMcntEffectsInRuntimeOrder(validMcnts, diag, "AD26_MCNT_EFF_ERR");
        this.mcntKeybinds = HostCoreRuntime.mergeMcntKeybinds(validMcnts, diag, "AD26_MCNT_KB_ERR");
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
        if (cl == null) {
            diag.warn("AD26_REG_NO_LOADER", "Deferring content registration: game ClassLoader unavailable");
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

        SymbolTable sym = runtime.symbolTable();
        if (sym != null) {
            registerEntitiesAndEffects26(cl, sym, entities, effects);
        }
        if (blocks.length == 0 && items.length == 0) {
            return sym != null || (entities.isEmpty() && effects.isEmpty());
        }
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        String clsBir = Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES;
        String clsRegs = "net/minecraft/core/registries/Registries";
        String clsReg = "net/minecraft/core/Registry";
        String clsId = "net/minecraft/resources/Identifier";
        String clsRk = "net/minecraft/resources/ResourceKey";
        String clsBlk = "net/minecraft/world/level/block/Block";
        String clsBp = "net/minecraft/world/level/block/state/BlockBehaviour$Properties";
        String clsBs = "net/minecraft/world/level/block/state/BlockState";
        String clsBsb = "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase";
        String clsSd = "net/minecraft/world/level/block/state/StateDefinition";
        String clsSh = "net/minecraft/world/level/block/state/StateHolder";
        String clsProp = "net/minecraft/world/level/block/state/properties/Property";
        String clsBsp = "net/minecraft/world/level/block/state/properties/BlockStateProperties";
        String clsIp = "net/minecraft/world/item/Item$Properties";
        String clsIdMap = "net/minecraft/core/IdMap";
        String clsIdMapper = "net/minecraft/core/IdMapper";

        Object blkReg = readStaticOpt(sym, cl, diag, clsBir, "BLOCK");
        Object itmReg = readStaticOpt(sym, cl, diag, clsBir, "ITEM");
        if (blkReg == null || itmReg == null) {
            diag.warn("AD26_REG_UNREADY",
                "Deferring content registration: BuiltInRegistries.BLOCK/ITEM not yet accessible");
            return false;
        }
        Class<?> blkCls = loadClassOpt(sym, cl, clsBlk, diag);
        Class<?> bpCls = loadClassOpt(sym, cl, clsBp, diag);
        Class<?> ipCls = loadClassOpt(sym, cl, clsIp, diag);
        if (blkCls == null || bpCls == null || ipCls == null) {
            diag.warn("AD26_REG_CLASSES_MISSING", "Deferring content registration: Block/Item classes absent");
            return false;
        }

        Object rkBlocks = readStaticOpt(sym, cl, diag, clsRegs, "BLOCK");
        Object rkItems = readStaticOpt(sym, cl, diag, clsRegs, "ITEM");
        Object stMap = readStaticOpt(sym, cl, diag, clsBlk, "BLOCK_STATE_REGISTRY");
        MethodHandle mIdParse = bindMethod(sym, cl, pub, diag, clsId, "parse",
            "(Ljava/lang/String;)L" + clsId + ";", true, MT_O_O, false);
        if (mIdParse == null) {
            mIdParse = bindMethod(sym, cl, pub, diag, clsId, "tryParse",
                "(Ljava/lang/String;)L" + clsId + ";", true, MT_O_O, false);
        }
        MethodHandle mHas = bindMethod(sym, cl, pub, diag, clsReg, "containsKey",
            "(L" + clsId + ";)Z", false, MT_Z_OO, false);
        MethodHandle mRkCreate = bindMethod(sym, cl, pub, diag, clsRk, "create",
            "(L" + clsRk + ";L" + clsId + ";)L" + clsRk + ";", true, MT_O_OO, false);
        MethodHandle mRegKey = bindMethod(sym, cl, pub, diag, clsReg, "register",
            "(L" + clsReg + ";L" + clsRk + ";Ljava/lang/Object;)Ljava/lang/Object;", true, MT_O_OOO, false);
        if (mIdParse == null || mHas == null || mRkCreate == null || mRegKey == null
            || rkBlocks == null || rkItems == null) {
            diag.warn("AD26_REG_HANDLES_MISSING",
                "Deferring content registration: core Registry/ResourceKey handles unavailable");
            return false;
        }

        MethodHandle mBpOf = bindMethod(sym, cl, pub, diag, clsBp, "of", "()L" + clsBp + ";", true, MT_O_, false);
        MethodHandle mBpStrength = bindMethod(sym, cl, pub, diag, clsBp, "strength",
            "(FF)L" + clsBp + ";", false, MethodType.methodType(Object.class, Object.class, float.class, float.class), false);
        MethodHandle mBpLight = bindMethod(sym, cl, pub, diag, clsBp, "lightLevel",
            "(Ljava/util/function/ToIntFunction;)L" + clsBp + ";", false, MT_O_OO, false);
        MethodHandle mBpNoOcc = bindMethod(sym, cl, pub, diag, clsBp, "noOcclusion",
            "()L" + clsBp + ";", false, MT_O_O, false);
        MethodHandle mBpReqTool = bindMethod(sym, cl, pub, diag, clsBp, "requiresCorrectToolForDrops",
            "()L" + clsBp + ";", false, MT_O_O, false);
        MethodHandle mBpSetId = bindMethod(sym, cl, pub, diag, clsBp, "setId",
            "(L" + clsRk + ";)L" + clsBp + ";", false, MT_O_OO, false);

        MethodHandle mDefState = bindMethod(sym, cl, pub, diag, clsBlk, "defaultBlockState",
            "()L" + clsBs + ";", false, MT_O_O, false);
        MethodHandle mGetSd = bindMethod(sym, cl, pub, diag, clsBlk, "getStateDefinition",
            "()L" + clsSd + ";", false, MT_O_O, false);
        MethodHandle mPoss = bindMethod(sym, cl, pub, diag, clsSd, "getPossibleStates",
            "()Lcom/google/common/collect/ImmutableList;", false, MT_O_O, false);
        MethodHandle mInitCache = bindMethod(sym, cl, pub, diag, clsBsb, "initCache", "()V", false, MT_V_O, false);
        final MethodHandle mGetVal = bindMethod(sym, cl, pub, diag, clsSh, "getValue",
            "(L" + clsProp + ";)Ljava/lang/Comparable;", false, MT_O_OO, false);
        MethodHandle mStGetId = bindMethod(sym, cl, pub, diag, clsIdMap, "getId",
            "(Ljava/lang/Object;)I", false, MT_I_OO, false);
        MethodHandle mStAdd = bindMethod(sym, cl, pub, diag, clsIdMapper, "add",
            "(Ljava/lang/Object;)V", false, MT_V_OO, false);

        MethodHandle mIpCtor = bindMethod(sym, cl, pub, diag, clsIp, "<init>", "()V", false, MT_O_, false);
        MethodHandle mIpSetId = bindMethod(sym, cl, pub, diag, clsIp, "setId",
            "(L" + clsRk + ";)L" + clsIp + ";", false, MT_O_OO, false);
        MethodHandle mIpUseBlockDesc = bindMethod(sym, cl, pub, diag, clsIp, "useBlockDescriptionPrefix",
            "()L" + clsIp + ";", false, MT_O_O, false);

        final Object propLit = readStaticOpt(sym, cl, diag, clsBsp, "LIT");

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
                    cl, MinecraftAdapter26.class.getClassLoader());
                proxyBlockClass = null;
                proxyBlockWaterloggedClass = null;
                proxyItemClass = null;
                proxyBlockItemClass = null;
            }
            Constructor<?> cBlk = null;
            Constructor<?> cBlkWl = null;
            boolean cBlkFailed = false;
            boolean cBlkWlFailed = false;

            if (blocks.length > 0 && mBpOf == null) {
                diag.warn("AD26_REG_BLK_FACTORY_MISSING",
                    "BlockBehaviour$Properties.of() unavailable for " + blocks.length + " blocks");
                missingFactory = true;
            } else if (blocks.length > 0) {
                ProxyBlockFactory.BlockSymbols bSyms = ProxyBlockFactory.BlockSymbols.forVersion(HostAbi.MC_26_1_2, sym);
                for (int i = 0; i < blocks.length; i++) {
                    BlockDef b = blocks[i];
                    if (b == null || b.id.isEmpty()) {
                        continue;
                    }
                    try {
                    Object rid = mIdParse.invokeExact((Object) b.id);
                    if (rid == null) {
                        failedBlk++;
                        rowFailures++;
                        diag.warn("MCNT_REG_ROW_FAIL",
                            "AD26 block " + b.id + " (defId=" + b.defId + "): Identifier.tryParse returned null");
                        continue;
                    }
                    if ((boolean) mHas.invokeExact(blkReg, rid)) {
                        continue;
                    }
                    boolean waterlogged = (b.flags & ProxyBlockFactory.BLK_WATERLOGGABLE) != 0
                        || (b.stateBits & ProxyBlockFactory.STATE_WATERLOGGED) != 0;
                    Constructor<?> ctor;
                    if (waterlogged) {
                        if (cBlkWl == null && !cBlkWlFailed) {
                            try {
                                if (proxyBlockWaterloggedClass == null) {
                                    String name = ProxyBlockFactory.defaultClassName(HostAbi.MC_26_1_2) + "_WL";
                                    byte[] bytes = ProxyBlockFactory.generate(ProxyBlockFactory.BlockSpec.builder(HostAbi.MC_26_1_2)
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
                                diag.warn("AD26_REG_BLK_FACTORY_FAIL", "Waterlogged ProxyBlock factory failed: " + t);
                            }
                        }
                        ctor = cBlkWl;
                    } else {
                        if (cBlk == null && !cBlkFailed) {
                            try {
                                if (proxyBlockClass == null) {
                                    String name = ProxyBlockFactory.defaultClassName(HostAbi.MC_26_1_2);
                                    byte[] bytes = ProxyBlockFactory.generate(ProxyBlockFactory.BlockSpec.builder(HostAbi.MC_26_1_2)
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
                                diag.warn("AD26_REG_BLK_FACTORY_FAIL", "ProxyBlock factory failed: " + t);
                            }
                        }
                        ctor = cBlk;
                    }
                    if (ctor == null) {
                        failedBlk++;
                        rowFailures++;
                        missingFactory = true;
                        diag.warn("MCNT_REG_ROW_FAIL",
                            "AD26 block " + b.id + " (defId=" + b.defId + "): ProxyBlock constructor unavailable");
                        continue;
                    }
                    Object props = mBpOf.invokeExact();
                    if (mBpStrength != null) {
                        props = mBpStrength.invokeExact(props, b.hardness, b.blastRes);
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
                                        return Boolean.TRUE.equals(mGetVal.invokeExact(s, propLit)) ? lv : 0;
                                    } catch (Throwable t) {
                                        if (t instanceof VirtualMachineError) {
                                            throw (VirtualMachineError) t;
                                        }
                                        logOnceInfo("AD26_LIGHT_FN_ERR", "lightLevel predicate failed: " + t);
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
                        props = mBpLight.invokeExact(props, (Object) fn);
                    }
                    boolean hasMsh2 = blocksWithMsh2.contains(Integer.valueOf(b.defId))
                        || (validMcnts.size() <= 1 && msh2 != null
                            && msh2.hasShape(b.defId, Msh2ShapeReader.STATE_DEFAULT, Msh2ShapeReader.OUTLINE));
                    if (((b.flags & ProxyBlockFactory.BLK_OPAQUE) == 0
                        || (b.flags & ProxyBlockFactory.BLK_SUB_BOX_SHAPE) != 0
                        || nonSolid || hasMsh2) && mBpNoOcc != null) {
                        props = mBpNoOcc.invokeExact(props);
                    }
                    if ((b.flags & ProxyBlockFactory.BLK_REQUIRES_TOOL) != 0 && mBpReqTool != null) {
                        props = mBpReqTool.invokeExact(props);
                    }
                    Object key = mRkCreate.invokeExact(rkBlocks, rid);
                    if (mBpSetId != null) {
                        props = mBpSetId.invokeExact(props, key);
                    }
                    Object blk;
                    ProxyBlockFactory.beginBlockInit(b.defId);
                    try {
                        blk = ctor.newInstance(props, Integer.valueOf(b.defId));
                    } finally {
                        ProxyBlockFactory.endBlockInit();
                    }
                    Object ignoredReg = mRegKey.invokeExact(blkReg, key, blk);
                    if (ignoredReg == null) {
                        diag.warn("AD26_REG_BLK_NULL", "Registry.register returned null for block " + b.id);
                    }
                    if (stMap != null && mStGetId != null && mStAdd != null && mInitCache != null) {
                        Object sd = mGetSd != null ? mGetSd.invokeExact(blk) : null;
                        Object allObj = (sd != null && mPoss != null) ? mPoss.invokeExact(sd) : null;
                        if (allObj instanceof Iterable<?>) {
                            for (Object st : (Iterable<?>) allObj) {
                                if (st != null) {
                                    if ((int) mStGetId.invokeExact(stMap, st) < 0) {
                                        mStAdd.invokeExact(stMap, st);
                                    }
                                    mInitCache.invokeExact(st);
                                }
                            }
                        } else if (mDefState != null) {
                            Object ds = mDefState.invokeExact(blk);
                            if (ds != null) {
                                if ((int) mStGetId.invokeExact(stMap, ds) < 0) {
                                    mStAdd.invokeExact(stMap, ds);
                                }
                                mInitCache.invokeExact(ds);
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
                            "AD26 block " + b.id + " (defId=" + b.defId + "): " + t);
                    }
                }
            }
            MarrowBridge.hasRenderLayers = !blockRenderLayers.isEmpty();
            if (nBlk > 0 && !runtime.isDedicatedServer()) {
                applyClientRenderLayersIfNeeded(cl);
            }

            if (items.length > 0 && mIpCtor == null) {
                diag.warn("AD26_REG_ITEM_FACTORY_MISSING",
                    "Item$Properties.<init>() unavailable for " + items.length + " items");
                missingFactory = true;
            } else if (items.length > 0) {
                String clsItm = "net/minecraft/world/item/Item";
                String clsBi = "net/minecraft/world/item/BlockItem";
                Class<?> itmCls = loadClassOpt(sym, cl, clsItm, diag);
                Class<?> biCls = loadClassOpt(sym, cl, clsBi, diag);
                Map<?, ?> byBlockMap = resolveItemByBlockMap(sym, cl, clsItm, itmCls);
                MethodHandle mBiRegisterBlocks = resolveBlockItemRegisterBlocks(sym, cl, pub, clsBi, clsItm, biCls, itmCls);
                Constructor<?> cItm = null;
                Constructor<?> cBi = null;
                boolean cItmFailed = false;
                boolean cBiFailed = false;
                for (int i = 0; i < items.length; i++) {
                    ItemDef88 it = items[i];
                    if (it == null || it.id == null || it.id.isEmpty()) {
                        continue;
                    }
                    try {
                    Object rid = mIdParse.invokeExact((Object) it.id);
                    if (rid == null) {
                        failedItm++;
                        rowFailures++;
                        diag.warn("MCNT_REG_ROW_FAIL",
                            "AD26 item " + it.id + " (defId=" + it.defId + "): Identifier.tryParse returned null");
                        continue;
                    }
                    if ((boolean) mHas.invokeExact(itmReg, rid)) {
                        continue;
                    }
                    Object props = mIpCtor.invokeExact();
                    ProxyItemFactory.applyProperties(props, it, HostAbi.MC_26_1_2, cl);
                    Object key = mRkCreate.invokeExact(rkItems, rid);
                    if (mIpSetId != null) {
                        props = mIpSetId.invokeExact(props, key);
                    }
                    Object blk = null;
                    if (it.category == ItemDef88.ITEM_BLOCK_ITEM) {
                        blk = registeredBlocksById.get(it.id);
                        if (blk == null) {
                            blk = registeredBlocksByDef.get(Integer.valueOf(it.blockId));
                        }
                    }
                    Object item;
                    boolean isBlockItem = false;
                    if (blk != null) {
                        if (mIpUseBlockDesc != null) {
                            props = mIpUseBlockDesc.invokeExact(props);
                        }
                        if (cBi == null && !cBiFailed) {
                            try {
                                if (proxyBlockItemClass == null) {
                                    String name = ProxyItemFactory.defaultBlockItemClassName(HostAbi.MC_26_1_2);
                                    byte[] bytes = ProxyItemFactory.generateBlockItem(HostAbi.MC_26_1_2, sym);
                                    proxyBlockItemClass = proxyClassLoader.define(name.replace('/', '.'), bytes);
                                }
                                cBi = proxyBlockItemClass.getConstructor(blkCls, ipCls, int.class);
                            } catch (Throwable t) {
                                if (t instanceof VirtualMachineError) {
                                    throw (VirtualMachineError) t;
                                }
                                cBiFailed = true;
                                missingFactory = true;
                                diag.warn("AD26_REG_BLOCKITEM_FACTORY_FAIL", "ProxyBlockItem factory failed: " + t);
                            }
                        }
                        if (cBi == null) {
                            failedItm++;
                            rowFailures++;
                            missingFactory = true;
                            diag.warn("MCNT_REG_ROW_FAIL",
                                "AD26 block item " + it.id + " (defId=" + it.defId + "): ProxyBlockItem constructor unavailable");
                            continue;
                        }
                        item = cBi.newInstance(blk, props, Integer.valueOf(it.defId));
                        isBlockItem = true;
                    } else {
                        if (cItm == null && !cItmFailed) {
                            try {
                                if (proxyItemClass == null) {
                                    String name = ProxyItemFactory.defaultClassName(HostAbi.MC_26_1_2);
                                    byte[] bytes = ProxyItemFactory.generate(HostAbi.MC_26_1_2, sym);
                                    proxyItemClass = proxyClassLoader.define(name.replace('/', '.'), bytes);
                                }
                                cItm = proxyItemClass.getConstructor(ipCls, int.class);
                            } catch (Throwable t) {
                                if (t instanceof VirtualMachineError) {
                                    throw (VirtualMachineError) t;
                                }
                                cItmFailed = true;
                                missingFactory = true;
                                diag.warn("AD26_REG_ITEM_FACTORY_FAIL", "ProxyItem factory failed: " + t);
                            }
                        }
                        if (cItm == null) {
                            failedItm++;
                            rowFailures++;
                            missingFactory = true;
                            diag.warn("MCNT_REG_ROW_FAIL",
                                "AD26 item " + it.id + " (defId=" + it.defId + "): ProxyItem constructor unavailable");
                            continue;
                        }
                        item = cItm.newInstance(props, Integer.valueOf(it.defId));
                    }
                    Object ignoredReg = mRegKey.invokeExact(itmReg, key, item);
                    if (ignoredReg == null) {
                        diag.warn("AD26_REG_ITEM_NULL", "Registry.register returned null for item " + it.id);
                    }
                    if (isBlockItem) {
                        registerBlockItemInByBlock(byBlockMap, mBiRegisterBlocks, blk, item, it.id);
                    }
                    registeredItemsById.put(it.id, item);
                    HostWorldActions.ReflectiveItemStackResolver waResolver = this.worldActionsResolver;
                    if (waResolver != null) {
                        waResolver.registerItem(it.id, item);
                    }
                    recordCreativeItem(item);
                    long ih = Xxh64.hash(it.id);
                    itemByHash.put(Long.valueOf(ih), item);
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
                            "AD26 item " + it.id + " (defId=" + it.defId + "): " + t);
                    }
                }
            }
            registeredBlockCount += nBlk;
            registeredItemCount += nItm;
            boolean complete = !missingFactory && rowFailures == 0 && failedBlk == 0 && failedItm == 0;
            if (nBlk + nItm > 0 || rowFailures > 0 || missingFactory) {
                diag.info("AD26_CONTENT_REGISTERED",
                    "Registered content: blocks=" + nBlk + " items=" + nItm
                        + " failedBlocks=" + failedBlk + " failedItems=" + failedItm
                        + " rowFailures=" + rowFailures + " missingFactory=" + missingFactory);
            }
            return complete;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.error("AD26_CONTENT_REG_FAIL", "Content registration failed: " + t);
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
                CreativeTabBridge.populateCreativeTabs(HostAbi.MC_26_1_2, syms, snapshot, runtime.diagnostics(), cl);
            } else {
                CreativeTabBridge.populateCreativeTabs(HostAbi.MC_26_1_2, syms, snapshot, runtime.diagnostics());
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_CREATIVE_TAB_ERR", "CreativeTabBridge failed: " + t.getMessage());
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
            this.mcntKeybinds = HostCoreRuntime.mergeMcntKeybinds(validMcnts, diag, "AD26_MCNT_KB_ERR");
            this.mcntKeybindsFromClot = true;
        }
    }

    private void maybeRegisterKeybinds(ClientHandles ch, Object mc, ClassLoader cl) {
        if (mc == null || ch == null || ch.mcOptions == null || runtime.isDedicatedServer()) {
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
            opts = ch.mcOptions.invokeExact(mc);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_KEYBIND_OPTS_ERR", "Failed reading Minecraft.options for keybinds: " + t.getMessage());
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
            int added = HostKeybindBridge.registerKeybinds(HostAbi.MC_26_1_2, opts, specs, syms, useCl, diag);
            if (added > 0) {
                diag.info("AD26_KEYBINDS_REGISTERED", "Registered keybinds into Options: count=" + added);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_KEYBIND_ERR", "HostKeybindBridge failed: " + t.getMessage());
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
            boolean done = registerPendingBlockColors26Locked(mc, sym, useCl);
            if (done && blockColorsGeneration == gen && runtime.symbolTable() == sym) {
                blockColorsDirty = false;
                blockColorsLastSymbols = sym;
            }
        }
    }

    private boolean registerPendingBlockColors26Locked(Object mc, SymbolTable sym, ClassLoader cl) {
        if (blockColorsUnmappedSymbols != null && blockColorsUnmappedSymbols.get() == sym) {
            return true;
        }
        if (sym.findClassExact(CLS_BLOCK_COLORS) == null
            || sym.findClassExact(Mc26PatchPlan.CLS_BLOCK) == null
            || sym.findClassExact(CLS_BLOCK_TINT_SOURCE) == null) {
            blockColorsUnmappedSymbols = new WeakReference<SymbolTable>(sym);
            return true;
        }
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        String getBcDesc = "()L" + CLS_BLOCK_COLORS + ";";
        MethodHandle mGetBc = sym.findMethodExact(Mc26PatchPlan.CLS_MINECRAFT, "getBlockColors", getBcDesc) != null
            ? bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_MINECRAFT, "getBlockColors", getBcDesc, false, MT_O_O, false)
            : null;
        if (mGetBc == null && sym.findFieldExact(Mc26PatchPlan.CLS_MINECRAFT, "blockColors") != null) {
            mGetBc = bindGetterPriv(sym, cl, privateLookupFor(sym, cl, Mc26PatchPlan.CLS_MINECRAFT, diag), diag,
                Mc26PatchPlan.CLS_MINECRAFT, "blockColors", false, MT_O_O);
        }
        String regDesc = "(Ljava/util/List;[L" + Mc26PatchPlan.CLS_BLOCK + ";)V";
        MethodHandle mReg = null;
        if (sym.findMethodExact(CLS_BLOCK_COLORS, "register", regDesc) != null) {
            try {
                mReg = sym.bindMethod(cl, pub, CLS_BLOCK_COLORS, "register", regDesc, false)
                    .asFixedArity().asType(MT_V_OOO);
            } catch (RuntimeException e) {
                logOnceInfo("AD26_BIND_MISS", "Optional method " + CLS_BLOCK_COLORS + ".register" + regDesc + ": " + e.getMessage());
            }
        }
        String constDesc = "(I)L" + CLS_BLOCK_TINT_SOURCE + ";";
        MethodHandle mConst = (sym.findClassExact(CLS_BLOCK_TINT_SOURCES) != null
            && sym.findMethodExact(CLS_BLOCK_TINT_SOURCES, "constant", constDesc) != null)
            ? bindMethod(sym, cl, pub, diag, CLS_BLOCK_TINT_SOURCES, "constant", constDesc, true, MT_O_I, false)
            : null;
        Class<?> blkCls = loadClassOpt(sym, cl, Mc26PatchPlan.CLS_BLOCK, diag);
        Class<?> btsIf = loadClassOpt(sym, cl, CLS_BLOCK_TINT_SOURCE, diag);
        if (mGetBc == null || mReg == null || blkCls == null || (mConst == null && (btsIf == null || !btsIf.isInterface()))) {
            blockColorsUnmappedSymbols = new WeakReference<SymbolTable>(sym);
            return true;
        }
        Object bc;
        try {
            bc = mGetBc.invokeExact(mc);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_BLOCK_COLORS_GET_ERR", "Failed reading Minecraft.blockColors: " + t.getMessage());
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
        ClassLoader proxyCl = (btsIf != null && btsIf.getClassLoader() != null) ? btsIf.getClassLoader() : cl;
        MethodHandle mRegFixed = mReg.asFixedArity().asType(MT_V_OOO);
        int registered = 0;
        try {
            for (Map.Entry<Integer, List<Object>> entry : byColor.entrySet()) {
                final int colorArgb = entry.getKey().intValue();
                List<Object> bucket = entry.getValue();
                Object tintSource;
                if (mConst != null) {
                    tintSource = mConst.invokeExact(colorArgb);
                } else {
                    tintSource = Proxy.newProxyInstance(proxyCl, new Class<?>[] { btsIf }, new InvocationHandler() {
                        @Override
                        public Object invoke(Object p, Method method, Object[] args) {
                            if (method.getDeclaringClass() == Object.class) {
                                return invokeObjectMethod(p, method, args, "MarrowBlockTintSource");
                            }
                            Class<?> rt = method.getReturnType();
                            if (rt == int.class || rt == Integer.class) {
                                return Integer.valueOf(colorArgb);
                            }
                            if (Set.class.isAssignableFrom(rt)) {
                                return Collections.emptySet();
                            }
                            return null;
                        }
                    });
                }
                Object arr = Array.newInstance(blkCls, bucket.size());
                for (int i = 0; i < bucket.size(); i++) {
                    Array.set(arr, i, bucket.get(i));
                }
                mRegFixed.invokeExact(bc, (Object) Collections.singletonList(tintSource), arr);
                appliedBlockColorBlocks.addAll(bucket);
                registered += bucket.size();
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_BLOCK_COLORS_REG_ERR", "BlockColors.register failed: " + t.getMessage());
            return true;
        }
        if (registered > 0) {
            diag.info("AD26_BLOCK_COLORS_REGISTERED",
                "Registered block tint callbacks: blocks=" + registered + " colors=" + byColor.size());
        }
        return true;
    }

    private void maybePopulateCreativeTabsOnTick(ClientHandles ch, Object mc) {
        if (mc == null || ch == null || ch.mcGetConnection == null || runtime.isDedicatedServer()) {
            return;
        }
        try {
            Object conn = ch.mcGetConnection.invokeExact(mc);
            if (conn == null) {
                creativeTabsSyncedConn = null;
                requestDestroyShadowResources(false);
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
            logOnceInfo("AD26_CREATIVE_CONN_ERR", "Failed reading client connection for Creative tabs: " + t.getMessage());
        }
    }

    private Map<?, ?> resolveItemByBlockMap(SymbolTable sym, ClassLoader cl, String clsItm, Class<?> itmCls) {
        Object raw = readStaticOpt(sym, cl, diag, clsItm, "BY_BLOCK");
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
            logOnceInfo("AD26_BY_BLOCK_ACCESS_FAIL", "Could not read Item.BY_BLOCK: " + e);
            return null;
        }
    }

    private MethodHandle resolveBlockItemRegisterBlocks(
        SymbolTable sym, ClassLoader cl, MethodHandles.Lookup pub,
        String clsBi, String clsItm, Class<?> biCls, Class<?> itmCls
    ) {
        MethodHandle mh = bindMethod(sym, cl, pub, diag, clsBi, "registerBlocks",
            "(Ljava/util/Map;L" + clsItm + ";)V", false, MT_V_OOO, false);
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
            return MethodHandles.lookup().unreflect(found).asType(MT_V_OOO);
        } catch (ReflectiveOperationException | SecurityException e) {
            logOnceInfo("AD26_BI_REGBLK_FAIL", "Could not unreflect BlockItem.registerBlocks: " + e);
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
            logOnceInfo("AD26_BY_BLOCK_MISSING", "Item.BY_BLOCK map unavailable; Block.asItem() may return air");
            return;
        }
        if (mBiRegisterBlocks != null) {
            try {
                mBiRegisterBlocks.invokeExact(item, (Object) byBlockMap, item);
                return;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.warn("AD26_BY_BLOCK_REG_FAIL",
                    "BlockItem.registerBlocks failed for " + id + "; falling back to map.put: " + t);
            }
        }
        try {
            ((Map<Object, Object>) byBlockMap).put(blk, item);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("AD26_BY_BLOCK_PUT_FAIL", "Item.BY_BLOCK.put failed for " + id + ": " + t);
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
    // PlayerInvSync across ALL online ServerPlayers
    // -------------------------------------------------------------------------

    /**
     * Synchronizes headers and all 42 inventory slots (41 inventory + carried cursor stack)
     * across every online {@code ServerPlayer} in {@code server.getPlayerList().getPlayers()}.
     */
    public boolean syncAllServerPlayers(Object server) throws Throwable {
        if (server == null) {
            return false;
        }
        return syncAllServerPlayers(ensureServerHandles(server), server);
    }

    private boolean syncAllServerPlayers(ServerHandles sh, Object server) throws Throwable {
        if (sh == null || sh.serverGetPlayerList == null || sh.playerListGetPlayers == null) {
            return false;
        }
        Object playerList = sh.serverGetPlayerList.invokeExact(server);
        if (playerList == null) {
            return false;
        }
        Object rawList = sh.playerListGetPlayers.invokeExact(playerList);
        if (!(rawList instanceof List<?>)) {
            return false;
        }
        List<?> players = (List<?>) rawList;
        PlayerInvSync invSync = runtime.playerInvSync();
        int seenCount = 0;
        boolean anyChanged = false;

        int n = players.size();
        for (int i = 0; i < n; i++) {
            Object sp = players.get(i);
            if (sp == null) {
                continue;
            }
            long entityId = readEntityId(sh, sp);
            if (entityId == 0L) {
                diag.warn("AD26_PLAYER_ZERO_ID", "Skipping ServerPlayer with invalid entityId=0 at index " + i);
                continue;
            }
            if (seenCount < seenPlayerIdsScratch.length) {
                seenPlayerIdsScratch[seenCount++] = entityId;
            } else {
                diag.warn("AD26_PLAYER_CAP", "Exceeded MAX_PLAYERS=" + PlayerInvSync.MAX_PLAYERS + " during sync");
                break;
            }
            serverPlayers.put(Long.valueOf(entityId), sp);
            if (syncSinglePlayer(sh, sp, entityId)) {
                anyChanged = true;
            }
        }

        // Prune tracked players that are no longer present in the online list.
        int prevCount = invSync.listPlayerIds(prevPlayerIdsScratch);
        for (int i = 0; i < prevCount; i++) {
            long id = prevPlayerIdsScratch[i];
            if (!containsId(seenPlayerIdsScratch, seenCount, id)) {
                if (invSync.removePlayer(id)) {
                    anyChanged = true;
                }
                serverPlayers.remove(Long.valueOf(id));
            }
        }

        long firstSeen = seenCount > 0 ? seenPlayerIdsScratch[0] : 0L;
        publishPrimaryPlayerInv(invSync, firstSeen, anyChanged);
        return anyChanged;
    }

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
        synchronized (playerInvRegionLock) {
            long[] ids = new long[PlayerInvSync.MAX_PLAYERS];
            int n = invSync.listPlayerIds(ids);
            return n > 0 ? ids[0] : 0L;
        }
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

    private boolean syncSinglePlayer(ServerHandles sh, Object sp, long entityId) throws Throwable {
        long uuidHi = 0L;
        long uuidLo = 0L;
        if (sh.entityGetUuid != null) {
            Object u = sh.entityGetUuid.invokeExact(sp);
            if (u instanceof UUID) {
                UUID uuid = (UUID) u;
                uuidHi = uuid.getMostSignificantBits();
                uuidLo = uuid.getLeastSignificantBits();
            }
        }
        String name = "";
        if (sh.entityGetScoreboardName != null) {
            Object n = sh.entityGetScoreboardName.invokeExact(sp);
            if (n instanceof String) {
                name = (String) n;
            }
        }
        Object level = (sh.entityLevel != null) ? sh.entityLevel.invokeExact(sp) : null;
        int dim = level != null ? resolveDimensionId(sh, level) : 0;
        double x = (sh.entityGetX != null) ? (double) sh.entityGetX.invokeExact(sp) : 0.0d;
        double y = (sh.entityGetY != null) ? (double) sh.entityGetY.invokeExact(sp) : 0.0d;
        double z = (sh.entityGetZ != null) ? (double) sh.entityGetZ.invokeExact(sp) : 0.0d;
        float yaw = (sh.entityGetYRot != null) ? (float) sh.entityGetYRot.invokeExact(sp) : 0.0f;
        float pitch = (sh.entityGetXRot != null) ? (float) sh.entityGetXRot.invokeExact(sp) : 0.0f;

        Object inv = (sh.playerGetInventory != null) ? sh.playerGetInventory.invokeExact(sp) : null;
        int selectedSlot = (inv != null && sh.invGetSelectedSlot != null)
            ? (int) sh.invGetSelectedSlot.invokeExact(inv)
            : 0;
        int gameMode = 0;
        if (sh.spGameModeMethod != null && sh.gameTypeGetId != null) {
            Object gt = sh.spGameModeMethod.invokeExact(sp);
            if (gt != null) {
                gameMode = (int) sh.gameTypeGetId.invokeExact(gt);
            }
        }

        PlayerInvSync invSync = runtime.playerInvSync();
        if (!invSync.upsertPlayer(entityId, uuidHi, uuidLo, name, dim, x, y, z, yaw, pitch, selectedSlot, gameMode)) {
            diag.warn("AD26_PLAYER_UPSERT_FAIL", "PlayerInvSync rejected upsert for entityId=" + entityId);
            return false;
        }
        if (inv == null || sh.invGetItem == null) {
            return false;
        }
        int size = (sh.invGetContainerSize != null)
            ? Math.min(PlayerInvSync.PLAYER_INV_SLOTS, Math.max(0, (int) sh.invGetContainerSize.invokeExact(inv)))
            : PlayerInvSync.PLAYER_INV_SLOTS;
        Object menu = (sh.playerContainerMenu != null) ? sh.playerContainerMenu.invokeExact(sp) : null;
        if (menu == null && sh.playerInventoryMenu != null) {
            menu = sh.playerInventoryMenu.invokeExact(sp);
        }
        Object carried = (menu != null && sh.menuGetCarried != null) ? sh.menuGetCarried.invokeExact(menu) : null;
        slotReader.reset(sh, inv, size, carried);
        return invSync.syncInventory(entityId, slotReader);
    }

    private final class ReusableSlotReader implements PlayerInvSync.SlotReader {
        private ServerHandles sh;
        private Object inv;
        private int invSize;
        private Object carried;

        void reset(ServerHandles sh, Object inv, int invSize, Object carried) {
            this.sh = sh;
            this.inv = inv;
            this.invSize = invSize;
            this.carried = carried;
        }

        @Override
        public void read(int slot, PlayerInvSync.MutableSlot out) {
            try {
                Object stack;
                if (slot == PlayerInvSync.PLAYER_CARRIED_SLOT) {
                    stack = carried;
                } else if (slot >= 0 && slot < invSize) {
                    stack = sh.invGetItem.invokeExact(inv, slot);
                } else {
                    out.clear();
                    return;
                }
                populateMutableSlot(sh, stack, out);
            } catch (Throwable t) {
                out.clear();
                reportHookError("playerInvSync.read", t);
            }
        }
    }

    private void populateMutableSlot(ServerHandles sh, Object stack, PlayerInvSync.MutableSlot out) throws Throwable {
        if (stack == null || stack == sh.itemStackEmpty) {
            out.clear();
            return;
        }
        if (sh.itemStackIsEmpty != null && (boolean) sh.itemStackIsEmpty.invokeExact(stack)) {
            out.clear();
            return;
        }
        int count = (sh.itemStackGetCount != null) ? (int) sh.itemStackGetCount.invokeExact(stack) : 0;
        if (count <= 0) {
            out.clear();
            return;
        }
        Object item = (sh.itemStackGetItem != null) ? sh.itemStackGetItem.invokeExact(stack) : null;
        if (item == null) {
            out.clear();
            return;
        }
        long itemHash = resolveItemHash(sh, item);
        if (itemHash == 0L) {
            out.clear();
            return;
        }
        int maxStack = PlayerInvSync.DEFAULT_MAX_STACK;
        if (sh.itemInstanceGetMaxStack != null) {
            maxStack = (int) sh.itemInstanceGetMaxStack.invokeExact(stack);
        } else if (sh.itemGetDefaultMaxStack != null) {
            maxStack = (int) sh.itemGetDefaultMaxStack.invokeExact(item);
        }
        if (maxStack <= 0) {
            maxStack = 1;
        }
        int metaId = ComponentInternBridge.META_ID_EMPTY;
        if (sh.itemStackGetComponentsPatch != null) {
            Object patch = sh.itemStackGetComponentsPatch.invokeExact(stack);
            if (patch != null && patch != sh.dataComponentPatchEmpty) {
                boolean empty = (sh.dataComponentPatchIsEmpty != null)
                    && (boolean) sh.dataComponentPatchIsEmpty.invokeExact(patch);
                if (!empty) {
                    metaId = internComponentPatch(patch);
                }
            }
        }
        out.set(itemHash, count, maxStack, metaId);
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
        clearVanillaPortWatches26();
        clearPendingPlacementFaces26();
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
        ComponentPatchSerializer ser = componentPatchSerializer;
        if (ser != null) {
            try {
                byte[] canonical = ser.encode(patch);
                if (canonical != null && canonical.length > ComponentInternBridge.PATCH_HEADER_BYTES) {
                    return canonical;
                }
            } catch (RuntimeException e) {
                logOnceInfo("AD26_PATCH_SER_FALLBACK",
                    "ComponentPatchSerializer failed; caching opaque entry: " + e.getMessage());
            }
        } else if (runtime.hasModernComponentPatchBridge()) {
            try {
                byte[] canonical = runtime.encodeHostComponentPatch(patch);
                if (canonical != null && canonical.length > ComponentInternBridge.PATCH_HEADER_BYTES) {
                    return canonical;
                }
            } catch (RuntimeException e) {
                logOnceInfo("AD26_PATCH_ENCODE_FALLBACK",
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
        ComponentPatchSerializer ser = componentPatchSerializer;
        int metaId = ComponentInternBridge.META_ID_EMPTY;
        long[] epochOut = new long[1];
        boolean hasEpoch = false;
        if (ser != null) {
            try {
                byte[] canonical = ser.encode(patch);
                if (canonical != null && canonical.length > ComponentInternBridge.PATCH_HEADER_BYTES) {
                    metaId = bridge.internCanonicalAtEpoch(canonical, 0, canonical.length, epochOut);
                    hasEpoch = true;
                }
            } catch (RuntimeException e) {
                logOnceInfo("AD26_PATCH_SER_FALLBACK",
                    "ComponentPatchSerializer failed; caching opaque entry: " + e.getMessage());
            }
        } else if (runtime.hasModernComponentPatchBridge()) {
            try {
                byte[] canonical = runtime.encodeHostComponentPatch(patch);
                if (canonical != null && canonical.length > ComponentInternBridge.PATCH_HEADER_BYTES) {
                    metaId = bridge.internCanonicalAtEpoch(canonical, 0, canonical.length, epochOut);
                    hasEpoch = true;
                }
            } catch (RuntimeException e) {
                logOnceInfo("AD26_PATCH_ENCODE_FALLBACK",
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

    private long resolveItemHash(ServerHandles sh, Object item) throws Throwable {
        Long cached = itemHashCache.get(item);
        if (cached != null) {
            return cached.longValue();
        }
        if (sh.itemRegistry == null || sh.registryGetKey == null) {
            return 0L;
        }
        Object key = sh.registryGetKey.invokeExact(sh.itemRegistry, item);
        if (key == null) {
            return 0L;
        }
        String str = key.toString();
        long hash = ComponentInternBridge.xxh64(str);
        itemHashCache.put(item, Long.valueOf(hash));
        itemByHash.putIfAbsent(Long.valueOf(hash), item);
        itemNameByObj.putIfAbsent(item, str);
        return hash;
    }

    // -------------------------------------------------------------------------
    // HostCoreRuntime ServerCommandListener & ClientCommandListener
    // -------------------------------------------------------------------------

    @Override
    public void onValidatedInventoryCommand(PlayerInvSync.ValidatedCommand cmd) {
        onApplyInventoryCommand(cmd);
    }

    @Override
    public boolean onApplyInventoryCommand(PlayerInvSync.ValidatedCommand cmd) {
        if (cmd == null || !cmd.isAccepted()) {
            return false;
        }
        Object sp = serverPlayers.get(Long.valueOf(cmd.playerEntityId()));
        if (sp == null) {
            diag.warn("AD26_CMD_INV_NO_PLAYER", "No tracked ServerPlayer for entityId=" + cmd.playerEntityId());
            return false;
        }
        try {
            ServerHandles sh = ensureServerHandles(sp);
            Object stack = buildItemStack(sh, cmd);
            if (stack == null) {
                // Reject unresolved writes (never substitute ItemStack.EMPTY and wipe a slot) and resync mirror.
                if (cmd.isEmptyStack()) {
                    diag.error("AD26_ITEMSTACK_EMPTY_MISSING",
                        "Rejecting empty inventory write: ItemStack.EMPTY unavailable for entityId="
                            + cmd.playerEntityId());
                }
                if (sh != null) {
                    syncSinglePlayer(sh, sp, cmd.playerEntityId());
                }
                return false;
            }
            Object inv = (sh != null && sh.playerGetInventory != null) ? sh.playerGetInventory.invokeExact(sp) : null;
            Object containerMenu = (sh != null && sh.playerContainerMenu != null)
                ? sh.playerContainerMenu.invokeExact(sp) : null;
            Object invMenu = (sh != null && sh.playerInventoryMenu != null)
                ? sh.playerInventoryMenu.invokeExact(sp) : null;
            Object menu = containerMenu != null ? containerMenu : invMenu;
            boolean mutated = false;
            switch (cmd.opcode()) {
                case HostAbi.CMD_SET_PLAYER_SLOT:
                    if (inv == null || sh.invSetItem == null) {
                        diag.error("AD26_CMD_SET_SLOT_UNBOUND", "Inventory.setItem unavailable");
                        syncSinglePlayer(sh, sp, cmd.playerEntityId());
                        return false;
                    }
                    if (sh.invGetContainerSize != null) {
                        int sz = (int) sh.invGetContainerSize.invokeExact(inv);
                        if (cmd.slot() < 0 || cmd.slot() >= sz) {
                            diag.error("AD26_CMD_SET_SLOT_OOB", "Slot " + cmd.slot() + " out of bounds (size=" + sz + ")");
                            syncSinglePlayer(sh, sp, cmd.playerEntityId());
                            return false;
                        }
                    }
                    sh.invSetItem.invokeExact(inv, cmd.slot(), stack);
                    mutated = true;
                    break;
                case HostAbi.CMD_SET_CARRIED:
                    if (menu == null || sh.menuSetCarried == null) {
                        diag.error("AD26_CMD_SET_CARRIED_UNBOUND", "AbstractContainerMenu.setCarried unavailable");
                        syncSinglePlayer(sh, sp, cmd.playerEntityId());
                        return false;
                    }
                    sh.menuSetCarried.invokeExact(menu, stack);
                    mutated = true;
                    break;
                case HostAbi.CMD_DROP_ITEM:
                    if (!cmd.isEmptyStack() && sh != null && sh.playerDrop != null) {
                        Object dropped = sh.playerDrop.invokeExact(sp, stack, false);
                        if (dropped == null && diag != null) {
                            diag.info("AD26_CMD_DROP_EMPTY", "Player.drop returned null for entityId=" + cmd.playerEntityId());
                        }
                        mutated = true;
                    } else if (!cmd.isEmptyStack()) {
                        diag.error("AD26_CMD_DROP_UNBOUND", "Player.drop unavailable");
                    }
                    break;
                default:
                    return false;
            }
            if (sh != null && sh.menuBroadcastChanges != null) {
                if (invMenu != null) {
                    sh.menuBroadcastChanges.invokeExact(invMenu);
                }
                if (containerMenu != null && containerMenu != invMenu) {
                    sh.menuBroadcastChanges.invokeExact(containerMenu);
                }
            }
            if (mutated && sh != null) {
                syncSinglePlayer(sh, sp, cmd.playerEntityId());
                publishPrimaryPlayerInv(runtime.playerInvSync(), cmd.playerEntityId(), true);
            }
            return mutated;
        } catch (Throwable t) {
            reportHookError("cmd.inventory", t);
            return false;
        }
    }

    @Override
    public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        try {
            switch (opcode) {
                case HostAbi.CMD_SET_BLOCK:
                    return handleCmdSetBlock(flags, payload, offset, length);
                case HostAbi.CMD_BLOCK_BATCH:
                    return handleCmdBlockBatch(flags, payload, offset, length);
                case HostAbi.CMD_STORAGE_TRANSFER:
                    return handleCmdStorageTransfer(flags, payload, offset, length);
                case HostAbi.CMD_PORT_MIRROR_SYNC:
                    return handleCmdPortMirrorSync(flags, payload, offset, length);
                case HostAbi.CMD_EXEC:
                    return handleCmdExec(payload, offset, length);
                case HostAbi.CMD_DROP_ITEMS: {
                    Object srv = resolveActiveServer();
                    HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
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
                    Object srv = resolveActiveServer();
                    HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
                    return hwa != null && hwa.handleTeleport(srv, flags, payload, offset, length);
                }
                case HostAbi.CMD_EFFECT_SYNC:
                    return handleCmdEffectSync(payload, offset, length);
                case HostAbi.CMD_NET_SEND:
                    return handleCmdNetSendServer26();
                case HostAbi.CMD_ENTITY_SPAWN:
                    return handleCmdEntitySpawn26(payload, offset, length);
                case HostAbi.CMD_ENTITY_DESPAWN:
                    return handleCmdEntityDespawn26(payload, offset, length);
                case HostAbi.CMD_ENTITY_SYNC:
                    return handleCmdEntitySync26(payload, offset, length);
                case HostAbi.CMD_CHUNK_FORCE:
                    return handleCmdChunkForce26(payload, offset, length);
                default:
                    return false;
            }
        } catch (Throwable t) {
            reportHookError("cmd.server." + opcode, t);
            return true;
        }
    }

    @Override
    public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
        try {
            switch (opcode) {
                case HostAbi.CMD_CHAT:
                    return handleCmdChat(payload, offset, length);
                case HostAbi.CMD_EXEC:
                    return handleCmdExec(payload, offset, length);
                case HostAbi.CMD_MARK_SECTION_DIRTY:
                    return handleCmdMarkSectionDirty(payload, offset, length);
                case HostAbi.CMD_DIRTY_CHUNK:
                    return handleCmdDirtyChunk(payload, offset, length);
                case HostAbi.CMD_CURSOR:
                    return handleCmdCursor(flags);
                case HostAbi.CMD_OPEN_SCREEN:
                    return handleCmdOpenScreen(flags, payload, offset, length);
                case HostAbi.CMD_SELECT_HOTBAR:
                    return handleCmdSelectHotbar(payload, offset, length);
                case HostAbi.CMD_SYNTH_MOUSE: {
                    Object mc = minecraftInstance;
                    HostWorldActions hwa = ensureWorldActions(mc);
                    return hwa != null && hwa.handleSynthMouse(mc, payload, offset, length);
                }
                case HostAbi.CMD_NET_SEND:
                    return handleCmdNetSendClient26();
                default:
                    return false;
            }
        } catch (Throwable t) {
            reportHookError("cmd.client." + opcode, t);
            return true;
        }
    }

    /** Registers a custom 26.1.2 {@code EntityType} instance for {@link HostAbi#CMD_ENTITY_SPAWN}. */
    void registerCustomEntityType(int defId, Object entityType) {
        if (entityType != null) {
            registeredEntityTypesByDefId.put(Integer.valueOf(defId), entityType);
        }
    }

    private boolean handleCmdEntitySpawn26(byte[] payload, int offset, int length) {
        final HostWorldActions.EntitySpawnCommand cmd =
            HostWorldActions.EntitySpawnCommand.decode(payload, offset, length);
        if (cmd == null) {
            diag.warn("AD26_ENTITY_SPAWN_INVALID", "Invalid CMD_ENTITY_SPAWN length=" + length);
            return false;
        }
        final Object srv = resolveActiveServer();
        final ServerHandles sh = ensureServerHandles(srv != null ? srv : minecraftInstance);
        final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
        if (hwa == null) {
            return false;
        }
        if (srv != null && !isSameServerThread26(sh, srv) && srv instanceof Executor) {
            ((Executor) srv).execute(new Runnable() {
                @Override
                public void run() {
                    hwa.executeEntitySpawn(srv, cmd, entityTypeResolver26);
                }
            });
            return true;
        }
        return hwa.executeEntitySpawn(srv, cmd, entityTypeResolver26) > 0;
    }

    private boolean handleCmdEntityDespawn26(byte[] payload, int offset, int length) {
        final HostWorldActions.EntityDespawnCommand cmd =
            HostWorldActions.EntityDespawnCommand.decode(payload, offset, length);
        if (cmd == null) {
            diag.warn("AD26_ENTITY_DESPAWN_INVALID", "Invalid CMD_ENTITY_DESPAWN length=" + length);
            return false;
        }
        final Object srv = resolveActiveServer();
        final ServerHandles sh = ensureServerHandles(srv != null ? srv : minecraftInstance);
        final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
        if (hwa == null) {
            return false;
        }
        if (srv != null && !isSameServerThread26(sh, srv) && srv instanceof Executor) {
            ((Executor) srv).execute(new Runnable() {
                @Override
                public void run() {
                    hwa.executeEntityDespawn(srv, cmd);
                }
            });
            return true;
        }
        return hwa.executeEntityDespawn(srv, cmd);
    }

    private boolean handleCmdEntitySync26(byte[] payload, int offset, int length) {
        final HostWorldActions.EntitySyncCommand cmd =
            HostWorldActions.EntitySyncCommand.decode(payload, offset, length);
        if (cmd == null) {
            diag.warn("AD26_ENTITY_SYNC_INVALID", "Invalid CMD_ENTITY_SYNC length=" + length);
            return false;
        }
        final Object srv = resolveActiveServer();
        final ServerHandles sh = ensureServerHandles(srv != null ? srv : minecraftInstance);
        final HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
        if (hwa == null) {
            return false;
        }
        if (srv != null && !isSameServerThread26(sh, srv) && srv instanceof Executor) {
            ((Executor) srv).execute(new Runnable() {
                @Override
                public void run() {
                    hwa.executeEntitySync(srv, cmd);
                }
            });
            return true;
        }
        return hwa.executeEntitySync(srv, cmd);
    }

    private boolean handleCmdChunkForce26(byte[] payload, int offset, int length) {
        HostWorldActions.ChunkForceCommand cmd =
            HostWorldActions.ChunkForceCommand.decode(payload, offset, length);
        if (cmd == null) {
            diag.warn("AD26_CHUNK_FORCE_INVALID", "Invalid CMD_CHUNK_FORCE length=" + length);
            return false;
        }
        Object srv = resolveActiveServer();
        HostWorldActions hwa = ensureWorldActions(srv != null ? srv : minecraftInstance);
        return hwa != null && hwa.enqueueChunkForce(cmd);
    }

    private boolean handleCmdSetBlock(int flags, byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < CMD_SET_BLOCK_MIN_BYTES) {
            diag.warn("AD26_CMD_SET_BLOCK_SHORT", "CMD_SET_BLOCK length=" + length + " < " + CMD_SET_BLOCK_MIN_BYTES);
            return true;
        }
        int dim = Xxh64.le32(payload, offset);
        int x = Xxh64.le32(payload, offset + 4);
        int y = Xxh64.le32(payload, offset + 8);
        int z = Xxh64.le32(payload, offset + 12);
        int stateId = Xxh64.le32(payload, offset + 16);
        int stateMeta = flags & 0xFFFF;
        String blockId = null;
        if (length > CMD_SET_BLOCK_MIN_BYTES) {
            blockId = trimTrailingNuls(
                new String(payload, offset + CMD_SET_BLOCK_MIN_BYTES, length - CMD_SET_BLOCK_MIN_BYTES,
                    StandardCharsets.UTF_8));
            if (blockId.isEmpty()) {
                blockId = null;
            }
        }
        Object level = resolveServerLevel(dim);
        if (level == null) {
            diag.warn("AD26_CMD_SET_BLOCK_NODIM", "CMD_SET_BLOCK unknown dim=" + dim);
            return true;
        }
        ServerHandles sh = ensureServerHandles(level);
        applySingleBlock(sh, level, dim, x, y, z, stateId, stateMeta, blockId, SET_BLOCK_UPDATE_ALL);
        return true;
    }

    private boolean handleCmdBlockBatch(int flags, byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < CMD_BLOCK_BATCH_HEADER_BYTES) {
            diag.warn("AD26_CMD_BATCH_SHORT", "CMD_BLOCK_BATCH length=" + length + " < " + CMD_BLOCK_BATCH_HEADER_BYTES);
            return true;
        }
        int dim = Xxh64.le32(payload, offset);
        long rawCount = Integer.toUnsignedLong(Xxh64.le32(payload, offset + 4));
        int batchFlags = Xxh64.le32(payload, offset + 8);
        int available = (length - CMD_BLOCK_BATCH_HEADER_BYTES) / CMD_BLOCK_BATCH_ENTRY_BYTES;
        if (rawCount > MAX_BLOCK_BATCH_COUNT || rawCount > available) {
            diag.warn("AD26_CMD_BATCH_BOUNDS",
                "CMD_BLOCK_BATCH count=" + rawCount + " available=" + available + " cap=" + MAX_BLOCK_BATCH_COUNT);
            return true;
        }
        int count = (int) rawCount;
        if (count == 0) {
            return true;
        }
        Object level = resolveServerLevel(dim);
        if (level == null) {
            diag.warn("AD26_CMD_BATCH_NODIM", "CMD_BLOCK_BATCH unknown dim=" + dim);
            return true;
        }
        ServerHandles sh = ensureServerHandles(level);
        int updateFlags = ((batchFlags & 1) != 0) ? SET_BLOCK_UPDATE_CLIENTS : SET_BLOCK_UPDATE_ALL;
        for (int i = 0; i < count; i++) {
            int entryOff = offset + CMD_BLOCK_BATCH_HEADER_BYTES + i * CMD_BLOCK_BATCH_ENTRY_BYTES;
            long pos64 = Xxh64.le64(payload, entryOff);
            int defId = Xxh64.le32(payload, entryOff + 8);
            int stateMeta = (payload[entryOff + 12] & 0xFF) | ((payload[entryOff + 13] & 0xFF) << 8);
            int x = WorldEventGate.unpackX(pos64);
            int y = WorldEventGate.unpackY(pos64);
            int z = WorldEventGate.unpackZ(pos64);
            applySingleBlock(sh, level, dim, x, y, z, defId, stateMeta, null, updateFlags);
        }
        return true;
    }

    private void applySingleBlock(
        ServerHandles sh,
        Object level,
        int dim,
        int x,
        int y,
        int z,
        int defId,
        int stateMeta,
        String blockId,
        int updateFlags
    ) throws Throwable {
        if (sh == null || sh.blockPosCtor == null) {
            diag.warn("AD26_SET_BLOCK_UNBOUND", "BlockPos handle unbound");
            return;
        }
        Object pos = sh.blockPosCtor.invokeExact(x, y, z);
        String normId = normalizeId(blockId);
        if ("minecraft:air".equals(normId) || (normId == null && defId == 0)) {
            if (sh.levelRemoveBlock != null) {
                boolean removed = (boolean) sh.levelRemoveBlock.invokeExact(level, pos, false);
                if (!removed) {
                    diag.info("AD26_REMOVE_BLOCK_NOOP", "removeBlock returned false at " + x + "," + y + "," + z);
                }
            }
            return;
        }
        Object state = resolveTargetBlockState(sh, dim, defId, stateMeta, normId);
        if (state == null) {
            diag.warn("AD26_BLOCK_STATE_UNKNOWN",
                "Could not resolve BlockState dim=" + dim + " defId=" + defId + " meta=" + stateMeta + " id=" + normId);
            return;
        }
        if (sh.levelSetBlock3 != null) {
            boolean applied = (boolean) sh.levelSetBlock3.invokeExact(level, pos, state, updateFlags);
            if (!applied) {
                diag.info("AD26_SET_BLOCK_NOOP", "setBlock returned false at " + x + "," + y + "," + z);
            }
        }
    }

    private Object resolveTargetBlockState(ServerHandles sh, int dim, int defId, int stateMeta, String normId)
        throws Throwable {
        BlockStateResolver custom = blockStateResolver;
        if (custom != null) {
            Object resolved = custom.resolve(dim, defId, stateMeta, normId);
            if (resolved != null) {
                return resolved;
            }
        }
        Object block = null;
        Object baseState = null;
        if (normId != null) {
            block = registeredBlocksById.get(normId);
            if (block == null && sh.blockRegistry != null && sh.idTryParse != null && sh.registryGetValue != null) {
                Object rid = sh.idTryParse.invokeExact((Object) normId);
                if (rid != null) {
                    boolean present = (sh.registryContainsKey == null)
                        || (boolean) sh.registryContainsKey.invokeExact(sh.blockRegistry, rid);
                    if (present) {
                        block = sh.registryGetValue.invokeExact(sh.blockRegistry, rid);
                    }
                }
            }
            if (block != null && sh.blockDefaultState != null) {
                baseState = sh.blockDefaultState.invokeExact(block);
            }
        } else {
            block = defId > 0 ? registeredBlocksByDef.get(Integer.valueOf(defId - 1)) : null;
            if (block != null && sh.blockDefaultState != null) {
                baseState = sh.blockDefaultState.invokeExact(block);
            } else {
                if (sh.blockStateById != null) {
                    baseState = sh.blockStateById.invokeExact(defId);
                }
                if (baseState != null && sh.blockStateGetBlock != null) {
                    block = sh.blockStateGetBlock.invokeExact(baseState);
                }
            }
        }
        if (baseState != null && stateMeta != 0 && block != null) {
            return applyStateMeta(sh, block, baseState, stateMeta);
        }
        return baseState;
    }

    private Object applyStateMeta(ServerHandles sh, Object block, Object baseState, int stateMeta) throws Throwable {
        if (sh.blockGetStateDef != null && sh.stateDefPossibleStates != null) {
            Object def = sh.blockGetStateDef.invokeExact(block);
            if (def != null) {
                Object listObj = sh.stateDefPossibleStates.invokeExact(def);
                if (listObj instanceof List<?>) {
                    List<?> states = (List<?>) listObj;
                    if (stateMeta >= 0 && stateMeta < states.size()) {
                        return states.get(stateMeta);
                    }
                    diag.warn("AD26_STATE_META_OOB",
                        "stateMeta=" + stateMeta + " out of range for possibleStates=" + states.size());
                }
            }
        } else if (!loggedPossibleStatesMissing) {
            loggedPossibleStatesMissing = true;
            diag.info("AD26_STATE_META_UNBOUND", "StateDefinition.getPossibleStates unbound; keeping default state");
        }
        return baseState;
    }

    private boolean handleCmdMarkSectionDirty(byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < CMD_MARK_SECTION_DIRTY_MIN_BYTES) {
            diag.warn("AD26_CMD_DIRTY_SHORT", "CMD_MARK_SECTION_DIRTY length=" + length);
            return true;
        }
        int sx = Xxh64.le32(payload, offset);
        int sy = Xxh64.le32(payload, offset + 4);
        int sz = Xxh64.le32(payload, offset + 8);
        Object mc = minecraftInstance;
        if (mc == null) {
            return true;
        }
        ClientHandles ch = ensureClientHandles(mc);
        Object lr = (ch != null && ch.mcLevelRenderer != null) ? ch.mcLevelRenderer.invokeExact(mc) : null;
        if (lr != null && ch.lrSetSectionDirty != null) {
            ch.lrSetSectionDirty.invokeExact(lr, sx, sy, sz);
        }
        return true;
    }

    private boolean handleCmdDirtyChunk(byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < CMD_DIRTY_CHUNK_MIN_BYTES) {
            diag.warn("AD26_CMD_DIRTY_CHUNK_SHORT", "CMD_DIRTY_CHUNK length=" + length);
            return true;
        }
        int sx = Xxh64.le32(payload, offset + 4) >> 4;
        int sy = Xxh64.le32(payload, offset + 8) >> 4;
        int sz = Xxh64.le32(payload, offset + 12) >> 4;
        Object mc = minecraftInstance;
        if (mc == null) {
            return true;
        }
        ClientHandles ch = ensureClientHandles(mc);
        Object lr = (ch != null && ch.mcLevelRenderer != null) ? ch.mcLevelRenderer.invokeExact(mc) : null;
        if (lr != null && ch.lrSetSectionDirtyWithNeighbors != null) {
            ch.lrSetSectionDirtyWithNeighbors.invokeExact(lr, sx, sy, sz);
        } else if (lr != null && ch.lrSetSectionDirty != null) {
            ch.lrSetSectionDirty.invokeExact(lr, sx, sy, sz);
        }
        return true;
    }

    /**
     * Handles a Marrow screen open or close transition, releasing or re-grabbing the cursor
     * and clearing held movement and attack keys.
     */
    @Override
    public void onOpenScreen(int player, int screenId, int dim, long pos64, boolean open) {
        if (open) {
            marrowScreenOpen = true;
            marrowScreenId = screenId;
            prevSynthMouseButtons = 0;
            releaseHeldGameKeys();
            setCursorGrab(false);
        } else {
            boolean wasOpen = marrowScreenOpen;
            marrowScreenOpen = false;
            marrowScreenId = 0;
            if (wasOpen) {
                OffHeapRegion f = runtime.hostFrame();
                if (f != null && f.address() != 0L) {
                    prevSynthKeyEsc = synthKey(InputDpiNormalizer.KEY_ESCAPE);
                    prevSynthKeyE = synthKey(GLFW_KEY_E);
                    prevSynthMouseButtons = (f.getInt(HostAbi.HF_MOUSE_BUTTONS) & ~mouseButtonsMask) & 0x3;
                }
            }
            releaseHeldGameKeys();
            if (!isVanillaScreenOpen()) {
                setCursorGrab(true);
            } else if (wasOpen) {
                runtime.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, 0);
            }
        }
    }

    private boolean handleCmdOpenScreen(int flags, byte[] payload, int offset, int length) {
        if (payload == null || length < CMD_OPEN_SCREEN_MIN_BYTES) {
            diag.warn("AD26_CMD_OPEN_SCREEN_SHORT",
                "CMD_OPEN_SCREEN length=" + length + " < " + CMD_OPEN_SCREEN_MIN_BYTES);
            return true;
        }
        int player = (payload[offset] & 0xFF) | ((payload[offset + 1] & 0xFF) << 8);
        int screenId = (payload[offset + 2] & 0xFF) | ((payload[offset + 3] & 0xFF) << 8);
        int dim = Xxh64.le32(payload, offset + 4);
        long pos64 = Xxh64.le64(payload, offset + 8);
        onOpenScreen(player, screenId, dim, pos64, (flags & 1) != 0);
        return true;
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
        return ((runtime.hostFrame().getLong(HostAbi.HF_KEY_BITMAP + (long) w * 8L) & ~keyBitmapWords[w])
            & (1L << (code & 63))) != 0L;
    }

    private void dispatchSyntheticKeys(Object mc, boolean suppressSyntheticInput) {
        if (suppressSyntheticInput || marrowScreenOpen) {
            OffHeapRegion f = runtime.hostFrame();
            if (f != null && f.address() != 0L) {
                prevSynthKeyE = synthKey(GLFW_KEY_E);
                prevSynthKeyEsc = synthKey(InputDpiNormalizer.KEY_ESCAPE);
                prevSynthKeyF1 = synthKey(GLFW_KEY_F1);
            } else {
                prevSynthKeyE = false;
                prevSynthKeyEsc = false;
                prevSynthKeyF1 = false;
            }
            return;
        }
        boolean synthE = synthKey(GLFW_KEY_E);
        boolean synthEsc = synthKey(InputDpiNormalizer.KEY_ESCAPE);
        boolean synthF1 = synthKey(GLFW_KEY_F1);
        if (mc != null && (synthE || synthEsc || synthF1)) {
            ClientHandles ch = ensureClientHandles(mc);
            if (ch != null) {
                try {
                    if (synthE && !prevSynthKeyE) {
                        dispatchSyntheticKeyTap(ch, mc, GLFW_KEY_E);
                    }
                    if (synthEsc && !prevSynthKeyEsc) {
                        dispatchSyntheticKeyTap(ch, mc, InputDpiNormalizer.KEY_ESCAPE);
                    }
                    if (synthF1 && !prevSynthKeyF1) {
                        dispatchSyntheticKeyTap(ch, mc, GLFW_KEY_F1);
                    }
                } catch (Throwable t) {
                    reportHookError("keyboard.synthKey", t);
                }
            }
        }
        prevSynthKeyE = synthE;
        prevSynthKeyEsc = synthEsc;
        prevSynthKeyF1 = synthF1;
    }

    private void dispatchSyntheticKeyTap(ClientHandles ch, Object mc, int key) throws Throwable {
        if (ch.mcKeyboardHandler == null || ch.kbKeyPress == null || ch.keyEventCtor == null) {
            return;
        }
        Object player = ch.mcPlayer != null ? ch.mcPlayer.invokeExact(mc) : null;
        Object screen = ch.mcScreen != null ? ch.mcScreen.invokeExact(mc) : null;
        if (player == null && screen == null) {
            return;
        }
        Object kb = ch.mcKeyboardHandler.invokeExact(mc);
        if (kb == null) {
            return;
        }
        long win = this.windowHandle;
        if (win == 0L && ch.mcGetWindow != null && ch.winHandle != null) {
            Object winObj = ch.mcGetWindow.invokeExact(mc);
            if (winObj != null) {
                win = (long) ch.winHandle.invokeExact(winObj);
                if (win != 0L) {
                    this.windowHandle = win;
                }
            }
        }
        if (win == 0L) {
            return;
        }
        Object evt = ch.keyEventCtor.invokeExact(key, 0, 0);
        dispatchingSyntheticKey = true;
        try {
            ch.kbKeyPress.invokeExact(kb, win, GLFW_KEY_PRESS, evt);
            ch.kbKeyPress.invokeExact(kb, win, InputDpiNormalizer.KEY_ACTION_RELEASE, evt);
        } finally {
            dispatchingSyntheticKey = false;
        }
    }

    private void applyClientControlOutputs(Object mc, int outFlags) {
        applyClientControlOutputs(mc, outFlags, false);
    }

    private void applyClientControlOutputs(Object mc, int outFlags, boolean suppressSyntheticInput) {
        if ((outFlags & HostAbi.OUT_UNGRAB_CURSOR) != 0) {
            setCursorGrab(false);
        } else if ((outFlags & HostAbi.OUT_GRAB_CURSOR) != 0) {
            setCursorGrab(true);
        }
        Object inst = mc != null ? mc : minecraftInstance;
        boolean moveOvr = (outFlags & HostAbi.OUT_MOVEMENT_OVERRIDE) != 0;
        int mf = moveOvr ? runtime.hostFrame().getInt(HostAbi.HF_OUT_MOVE_FLAGS) : 0;
        if ((outFlags & HostAbi.OUT_SET_ANGLES) != 0 || (mf & MOVE_SET_ANGLES) != 0) {
            OffHeapRegion frame = runtime.hostFrame();
            applyPlayerAngles(
                inst,
                frame.getFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH),
                frame.getFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH + 4L));
        }
        if (moveOvr) {
            dispatchSyntheticKeys(inst, suppressSyntheticInput);
            dispatchSyntheticMouseButtons(inst, suppressSyntheticInput);
        }
        int quitBits = outFlags | runtime.hostFrame().getInt(HostAbi.HF_OUT_FLAGS);
        if ((quitBits & HostAbi.OUT_QUIT) != 0 && !quitRequested) {
            if (inst == null) {
                return;
            }
            ClientHandles ch = ensureClientHandles(inst);
            if (ch == null || ch.mcStop == null) {
                return;
            }
            quitRequested = true;
            try {
                ch.mcStop.invokeExact(inst);
            } catch (Throwable t) {
                reportHookError("mc.stop", t);
            }
        }
    }

    private void dispatchSyntheticMouseButtons(Object mc, boolean suppressSyntheticInput) {
        if (mc == null || suppressSyntheticInput || marrowScreenOpen) {
            OffHeapRegion f = runtime.hostFrame();
            prevSynthMouseButtons = (f != null && f.address() != 0L)
                ? ((f.getInt(HostAbi.HF_MOUSE_BUTTONS) & ~mouseButtonsMask) & 0x3)
                : 0;
            return;
        }
        OffHeapRegion frame = runtime.hostFrame();
        int rawMb = (frame.getInt(HostAbi.HF_MOUSE_BUTTONS) & ~mouseButtonsMask) & 0x3;
        ClientHandles ch = ensureClientHandles(mc);
        if (ch == null) {
            prevSynthMouseButtons = 0;
            return;
        }
        try {
            Object screen = ch.mcScreen != null ? ch.mcScreen.invokeExact(mc) : null;
            Object player = ch.mcPlayer != null ? ch.mcPlayer.invokeExact(mc) : null;
            if (screen != null || player == null) {
                prevSynthMouseButtons = 0;
                return;
            }
            int rising = rawMb & ~prevSynthMouseButtons;
            prevSynthMouseButtons = rawMb;
            if (rising != 0 && ch.mcPick != null) {
                ch.mcPick.invokeExact(mc, 1.0f);
            }
            if ((rising & 1) != 0 && ch.mcStartAttack != null) {
                boolean ignored = (boolean) ch.mcStartAttack.invokeExact(mc);
                if (ignored) {
                    // Attack consumed by Minecraft.
                }
            }
            if ((rising & 2) != 0 && ch.mcStartUseItem != null) {
                ch.mcStartUseItem.invokeExact(mc);
            }
        } catch (Throwable t) {
            reportHookError("mouse.synthButtons", t);
        }
    }

    private void applyPlayerAngles(Object mc, float yaw, float pitch) {
        if (mc == null || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return;
        }
        ClientHandles ch = ensureClientHandles(mc);
        if (ch == null || ch.mcPlayer == null) {
            return;
        }
        float clampedPitch = Math.max(-90.0f, Math.min(90.0f, pitch));
        try {
            Object player = ch.mcPlayer.invokeExact(mc);
            if (player != null) {
                if (ch.entitySetYRot != null) {
                    ch.entitySetYRot.invokeExact(player, yaw);
                }
                if (ch.entitySetXRot != null) {
                    ch.entitySetXRot.invokeExact(player, clampedPitch);
                }
                if (ch.entitySetYHeadRot != null) {
                    ch.entitySetYHeadRot.invokeExact(player, yaw);
                }
                if (ch.entitySetOldRot != null) {
                    ch.entitySetOldRot.invokeExact(player);
                }
            }
        } catch (Throwable t) {
            reportHookError("applyPlayerAngles", t);
        }
    }

    private Object resolveActiveServer() {
        Object mc = minecraftInstance;
        if (mc != null) {
            ClientHandles ch = ensureClientHandles(mc);
            if (ch != null && ch.mcGetSingleplayer != null) {
                try {
                    Object sp = ch.mcGetSingleplayer.invokeExact(mc);
                    if (sp != null) {
                        return sp;
                    }
                } catch (Throwable t) {
                    reportHookError("mc.getSingleplayerServer", t);
                }
            }
        }
        return serverInstance;
    }

    private boolean handleCmdExec(byte[] payload, int offset, int length) {
        if (payload == null || length <= 0) {
            return true;
        }
        String raw = trimTrailingNuls(new String(payload, offset, length, StandardCharsets.UTF_8));
        final String cmd = raw.startsWith("/") ? raw.substring(1) : raw;
        if (cmd.isEmpty()) {
            return true;
        }
        final Object srv = resolveActiveServer();
        final ServerHandles sh = srv != null ? ensureServerHandles(srv) : null;
        if (srv != null && sh != null && sh.serverGetCommands != null
            && sh.serverCreateCmdSource != null && sh.commandsPerformPrefixed != null) {
            boolean sameThread = false;
            if (sh.loopIsSameThread != null) {
                try {
                    sameThread = (boolean) sh.loopIsSameThread.invokeExact(srv);
                } catch (Throwable t) {
                    reportHookError("server.isSameThread", t);
                }
            }
            Runnable task = new Runnable() {
                @Override
                public void run() {
                    executeServerCommand(sh, srv, cmd);
                }
            };
            if (!sameThread && srv instanceof Executor) {
                ((Executor) srv).execute(task);
            } else {
                task.run();
            }
            return true;
        }
        if (sendClientConnectionMessage(cmd, true)) {
            return true;
        }
        diag.warn("AD26_CMD_EXEC_NO_TARGET",
            "CMD_EXEC skipped: no server command dispatcher or client connection");
        return true;
    }

    private boolean handleCmdChat(byte[] payload, int offset, int length) {
        if (payload == null || length <= 0) {
            return true;
        }
        String text = trimTrailingNuls(new String(payload, offset, length, StandardCharsets.UTF_8));
        if (text.isEmpty()) {
            return true;
        }
        if (!sendClientConnectionMessage(text, false)) {
            diag.warn("AD26_CMD_CHAT_NO_CONN", "CMD_CHAT skipped: no active client connection");
        }
        return true;
    }

    private void executeServerCommand(ServerHandles sh, Object srv, String cmd) {
        try {
            Object commands = sh.serverGetCommands.invokeExact(srv);
            Object src = sh.serverCreateCmdSource.invokeExact(srv);
            if (src != null && sh.cssWithSuppressed != null) {
                Object suppressed = sh.cssWithSuppressed.invokeExact(src);
                if (suppressed != null) {
                    src = suppressed;
                }
            }
            if (commands != null && src != null) {
                sh.commandsPerformPrefixed.invokeExact(commands, src, (Object) cmd);
            }
        } catch (Throwable t) {
            reportHookError("commands.performPrefixed", t);
        }
    }

    private boolean sendClientConnectionMessage(String text, boolean command) {
        Object mc = minecraftInstance;
        if (mc == null) {
            return false;
        }
        ClientHandles ch = ensureClientHandles(mc);
        if (ch == null || ch.mcGetConnection == null) {
            return false;
        }
        MethodHandle send = command ? ch.connSendCommand : ch.connSendChat;
        if (send == null) {
            return false;
        }
        try {
            Object conn = ch.mcGetConnection.invokeExact(mc);
            if (conn == null) {
                return false;
            }
            send.invokeExact(conn, (Object) text);
            return true;
        } catch (Throwable t) {
            reportHookError(command ? "conn.sendCommand" : "conn.sendChat", t);
            return false;
        }
    }

    private boolean handleCmdCursor(int flags) {
        setCursorGrab((flags & 1) == 0);
        return true;
    }

    private boolean isVanillaScreenOpen() {
        Object mc = minecraftInstance;
        ClientHandles ch = clientHandles;
        if (mc == null || ch == null || ch.mcScreen == null) {
            return false;
        }
        try {
            return ch.mcScreen.invokeExact(mc) != null;
        } catch (Throwable t) {
            reportHookError("mc.screen", t);
            return false;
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
        ClientHandles ch = clientHandles;
        if (mc == null || ch == null || ch.mcMouseHandler == null || ch.mouseIsGrabbed == null) {
            return;
        }
        try {
            Object mh = ch.mcMouseHandler.invokeExact(mc);
            if (mh != null && (boolean) ch.mouseIsGrabbed.invokeExact(mh)) {
                setCursorGrab(false);
            }
        } catch (Throwable t) {
            reportHookError("mouse.isGrabbed", t);
        }
    }

    private void releaseHeldGameKeys() {
        Object mc = minecraftInstance;
        ClientHandles ch = clientHandles;
        if (mc == null || ch == null || ch.mcOptions == null || ch.keyMappingSetDown == null) {
            return;
        }
        try {
            Object options = ch.mcOptions.invokeExact(mc);
            if (options == null) {
                return;
            }
            for (int i = 0; i < ch.movementKeyGetters.length; i++) {
                MethodHandle getter = ch.movementKeyGetters[i];
                if (getter == null) {
                    continue;
                }
                Object mapping = getter.invokeExact(options);
                if (mapping != null) {
                    ch.keyMappingSetDown.invokeExact(mapping, false);
                }
            }
        } catch (Throwable t) {
            reportHookError("keyMapping.setDown", t);
        }
    }

    private void setCursorGrab(boolean grab) {
        if (grab && runtime.isHeadless()) {
            runtime.hostFrame().putInt(HostAbi.HF_CURSOR_GRABBED, 1);
            return;
        }
        boolean applied = false;
        Object mc = minecraftInstance;
        if (mc != null) {
            ClientHandles ch = ensureClientHandles(mc);
            if (ch != null && ch.mcMouseHandler != null) {
                try {
                    Object mh = ch.mcMouseHandler.invokeExact(mc);
                    if (mh != null) {
                        if (!grab && ch.mouseRelease != null) {
                            ch.mouseRelease.invokeExact(mh);
                            applied = true;
                        } else if (grab && ch.mouseGrab != null) {
                            if (ch.mouseSetIgnoreFirstMove != null) {
                                ch.mouseSetIgnoreFirstMove.invokeExact(mh);
                            }
                            ch.mouseGrab.invokeExact(mh);
                            applied = true;
                        }
                    }
                } catch (Throwable t) {
                    reportHookError("mouse.cursor", t);
                }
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
        ClientHandles ch = clientHandles;
        if (mc != null && ch != null && ch.mcGetWindow != null && ch.winHandle != null) {
            try {
                Object winObj = ch.mcGetWindow.invokeExact(mc);
                if (winObj != null) {
                    win = (long) ch.winHandle.invokeExact(winObj);
                    if (win != 0L) {
                        this.windowHandle = win;
                    }
                }
            } catch (Throwable t) {
                reportHookError("window.handle", t);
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
            reportHookError("glfw.setInputMode", t);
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
        for (int i = 0; i < loaders.length; i++) {
            ClassLoader cl = loaders[i];
            if (cl == null) {
                continue;
            }
            try {
                Class<?> glfw = Class.forName("org.lwjgl.glfw.GLFW", false, cl);
                MethodHandle mh = pub.findStatic(glfw, "glfwSetInputMode", MT_V_JII);
                glfwSetInputModeHandle = mh;
                glfwSetInputModeLoader = primary;
                glfwSetInputModeProbed = true;
                return mh;
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException | LinkageError e) {
                if (i == loaders.length - 1) {
                    logOnceInfo("AD26_GLFW_CURSOR_ABSENT",
                        "GLFW.glfwSetInputMode unavailable: " + e.getClass().getSimpleName());
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logOnceInfo("AD26_GLFW_CURSOR_FAIL", "GLFW.glfwSetInputMode lookup failed: " + t.getMessage());
                break;
            }
        }
        glfwSetInputModeLoader = primary;
        glfwSetInputModeProbed = true;
        return null;
    }

    private boolean handleCmdSelectHotbar(byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < 4) {
            return true;
        }
        int slot = Xxh64.le32(payload, offset);
        if (slot < 0 || slot > PlayerInvSync.PLAYER_MAX_HOTBAR_SLOT) {
            return true;
        }
        Object mc = minecraftInstance;
        if (mc == null) {
            return true;
        }
        ClientHandles ch = ensureClientHandles(mc);
        ServerHandles sh = ensureServerHandles(mc);
        Object player = (ch != null && ch.mcPlayer != null) ? ch.mcPlayer.invokeExact(mc) : null;
        if (player == null || sh == null || sh.playerGetInventory == null || sh.invSetSelectedSlot == null) {
            return true;
        }
        Object inv = sh.playerGetInventory.invokeExact(player);
        if (inv != null) {
            sh.invSetSelectedSlot.invokeExact(inv, slot);
        }
        return true;
    }

    private void ensureItemIndex(ServerHandles sh) {
        if (itemIndexBuilt || sh == null || sh.itemRegistry == null || sh.registryGetKey == null) {
            return;
        }
        if (!(sh.itemRegistry instanceof Iterable<?>)) {
            return;
        }
        synchronized (itemByHash) {
            if (itemIndexBuilt) {
                return;
            }
            for (Object item : (Iterable<?>) sh.itemRegistry) {
                if (item == null) {
                    continue;
                }
                try {
                    Object key = sh.registryGetKey.invokeExact(sh.itemRegistry, item);
                    if (key != null) {
                        String name = key.toString();
                        long h = ComponentInternBridge.xxh64(name);
                        itemByHash.putIfAbsent(Long.valueOf(h), item);
                        itemHashCache.putIfAbsent(item, Long.valueOf(h));
                        itemNameByObj.putIfAbsent(item, name);
                    }
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logOnceInfo("AD26_ITEM_INDEX_ERR", "Failed reading item registry key: " + t.getMessage());
                }
            }
            itemIndexBuilt = true;
        }
    }

    private Object buildItemStack(ServerHandles sh, PlayerInvSync.ValidatedCommand cmd) throws Throwable {
        if (cmd == null) {
            return null;
        }
        if (cmd.isEmptyStack()) {
            return sh != null ? sh.itemStackEmpty : null;
        }
        return buildItemStack(sh, cmd.itemHash(), cmd.count(), cmd.metaId());
    }

    private Object buildItemStack(ServerHandles sh, long itemHash, int count, int metaId) throws Throwable {
        if (sh == null) {
            return null;
        }
        if (itemHash == 0L || count <= 0) {
            return sh.itemStackEmpty;
        }
        Object item = itemByHash.get(Long.valueOf(itemHash));
        if (item == null) {
            ensureItemIndex(sh);
            item = itemByHash.get(Long.valueOf(itemHash));
        }
        if (item == null) {
            diag.error("AD26_ITEM_HASH_UNKNOWN",
                "Rejecting non-empty item write: unknown itemHash=0x" + Long.toHexString(itemHash));
            return null;
        }
        if (sh.itemStackCtorItemCount == null) {
            diag.error("AD26_ITEMSTACK_CTOR_MISSING",
                "Rejecting non-empty item write: ItemStack(ItemLike,int) unbound");
            return null;
        }
        if (metaId != ComponentInternBridge.META_ID_EMPTY) {
            if (metaId == ComponentInternBridge.META_ID_INVALID) {
                diag.error("INV_META_REJECT",
                    "AD26 rejecting item write: invalid metaId=0x" + Integer.toHexString(metaId));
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
                            Object stack = sh.itemStackCtorItemCount.invokeExact(item, count);
                            if (stack != null && applyPatchToStack(sh, stack, decoded.hostPatch())) {
                                return stack;
                            }
                            diag.error("INV_META_REJECT",
                                "AD26 rejecting item write: failed applying decoded component patch for metaId=0x"
                                    + Integer.toHexString(metaId));
                            return null;
                        }
                    }
                } catch (RuntimeException e) {
                    diag.warn("AD26_PATCH_DECODE_WARN",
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
                Object stack = sh.itemStackCtorItemCount.invokeExact(item, count);
                if (stack != null && applyPatchToStack(sh, stack, cachedPatch)) {
                    return stack;
                }
                diag.error("INV_META_REJECT",
                    "AD26 rejecting item write: failed applying cached component patch for metaId=0x"
                        + Integer.toHexString(metaId));
                return null;
            }
            boolean hasApply = sh.itemStackApplyComponentsAndValidate != null || sh.itemStackApplyComponents != null;
            diag.error("INV_META_REJECT",
                "AD26 rejecting item write: unresolved metaId=0x" + Integer.toHexString(metaId)
                    + " (bridge=" + runtime.hasModernComponentPatchBridge() + ", applyHandle=" + hasApply + ")");
            return null;
        }
        return sh.itemStackCtorItemCount.invokeExact(item, count);
    }

    private boolean applyPatchToStack(ServerHandles sh, Object stack, Object hostPatch) {
        if (sh == null || stack == null || hostPatch == null) {
            return false;
        }
        if (hostPatch == sh.dataComponentPatchEmpty) {
            return true;
        }
        try {
            if (sh.itemStackApplyComponentsAndValidate != null) {
                sh.itemStackApplyComponentsAndValidate.invokeExact(stack, hostPatch);
                return true;
            }
            if (sh.itemStackApplyComponents != null) {
                sh.itemStackApplyComponents.invokeExact(stack, hostPatch);
                return true;
            }
            return false;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("AD26_PATCH_APPLY_FAIL", "applyComponents threw: " + t);
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Render, texture, camera, and viewport helpers (all MethodHandle-backed)
    // -------------------------------------------------------------------------

    private void extractViewportAndTargets(Object mc) throws Throwable {
        ClientHandles ch = clientHandles;
        if (ch == null) {
            return;
        }
        OffHeapRegion frame = runtime.hostFrame();
        if (ch.mcGetWindow != null) {
            Object win = ch.mcGetWindow.invokeExact(mc);
            if (win != null) {
                syncViewportFromWindow(win, mc);
            }
        }
        if (ch.mcGetMainRenderTarget != null) {
            Object rt = ch.mcGetMainRenderTarget.invokeExact(mc);
            if (rt != null) {
                Object col = (ch.rtGetColorTexture != null) ? ch.rtGetColorTexture.invokeExact(rt) : null;
                Object dep = (ch.rtGetDepthTexture != null) ? ch.rtGetDepthTexture.invokeExact(rt) : null;
                int colId = extractGlTextureId(ch, col);
                int depId = extractGlTextureId(ch, dep);
                int fboId = extractGlFboId(ch, col, dep);
                runtime.renderFrameSync().setMainFboId(fboId);
                frame.putInt(HostAbi.HF_MAIN_FBO_ID, fboId);
                frame.putInt(HostAbi.HF_MAIN_COLOR_TEX, colId);
                frame.putInt(HostAbi.HF_MAIN_DEPTH_TEX, depId);
            }
        }
        if (ch.mcOptions != null && ch.optEffectiveRenderDistance != null) {
            Object opts = ch.mcOptions.invokeExact(mc);
            if (opts != null) {
                int chunks = (int) ch.optEffectiveRenderDistance.invokeExact(opts);
                if (chunks > 0) {
                    float rdBlocks = (float) chunks * 16.0f;
                    runtime.renderFrameSync().setRenderDistanceBlocks(rdBlocks);
                    frame.putFloat(HostAbi.HF_RENDER_DISTANCE, rdBlocks);
                }
            }
        }
        Object screen = ch.mcScreen != null ? ch.mcScreen.invokeExact(mc) : null;
        frame.putInt(HostAbi.HF_MC_SCREEN_OPEN, (screen != null || isMarrowScreenOpen()) ? 1 : 0);
        syncMcPauseScreen(ch, screen);
        pollResourceReloadAndSplash(ch, mc, screen);
        if (ch.mcMouseHandler != null && ch.mouseIsGrabbed != null) {
            Object mh = ch.mcMouseHandler.invokeExact(mc);
            if (mh != null) {
                boolean grabbed = (boolean) ch.mouseIsGrabbed.invokeExact(mh);
                frame.putInt(HostAbi.HF_CURSOR_GRABBED, grabbed ? 1 : 0);
            }
        }
    }

    private void syncViewportFromWindow(Object win, Object mc) throws Throwable {
        ClientHandles ch = clientHandles;
        if (ch == null) {
            return;
        }
        if (ch.winHandle != null) {
            long handle = (long) ch.winHandle.invokeExact(win);
            if (handle != 0L) {
                this.windowHandle = handle;
            }
        }
        int fbW = (ch.winGetWidth != null) ? (int) ch.winGetWidth.invokeExact(win) : 0;
        int fbH = (ch.winGetHeight != null) ? (int) ch.winGetHeight.invokeExact(win) : 0;
        int winW = (ch.winGetScreenWidth != null) ? (int) ch.winGetScreenWidth.invokeExact(win) : fbW;
        int winH = (ch.winGetScreenHeight != null) ? (int) ch.winGetScreenHeight.invokeExact(win) : fbH;
        int guiScale = (ch.winGetGuiScale != null) ? (int) ch.winGetGuiScale.invokeExact(win) : 0;
        if (fbW > 0 && fbH > 0) {
            runtime.inputNormalizer().updateGlfwViewport(fbW, fbH, winW > 0 ? winW : fbW, winH > 0 ? winH : fbH, guiScale);
            runtime.flushInputToHostFrame();
        }
    }

    private void captureTerrainAtlasFromSections(ClientHandles ch, Object sections) throws Throwable {
        if (ch == null || ch.sectionsTextureView == null) {
            return;
        }
        Object view = ch.sectionsTextureView.invokeExact(sections);
        int glId = extractGlTextureIdFromView(ch, view);
        if (glId > 0) {
            cachedTerrainAtlasTexId = glId;
            atlasDirty = false;
            runtime.renderFrameSync().setTerrainAtlasTexId(glId);
        }
    }

    private void refreshTerrainAtlasFromMinecraft(Object mc) throws Throwable {
        ClientHandles ch = clientHandles;
        if (ch == null || mc == null) {
            return;
        }
        int glId = 0;
        if (ch.mcGetAtlasManager != null && ch.atlasMgrGetOrThrow != null && ch.atlasIdBlocks != null) {
            try {
                Object mgr = ch.mcGetAtlasManager.invokeExact(mc);
                if (mgr != null) {
                    Object atlas = ch.atlasMgrGetOrThrow.invokeExact(mgr, ch.atlasIdBlocks);
                    if (atlas != null && ch.absTexGetTexture != null) {
                        Object gpuTex = ch.absTexGetTexture.invokeExact(atlas);
                        if (gpuTex != null) {
                            glId = extractGlTextureId(ch, gpuTex);
                        }
                    }
                }
            } catch (IllegalStateException e) {
                if (!loggedAtlasNotReady) {
                    loggedAtlasNotReady = true;
                    diag.info("AD26_ATLAS_NOT_READY",
                        "Terrain atlas GPU texture not yet created; retrying next frame: " + e.getMessage());
                }
                return;
            }
        }
        if (glId <= 0 && ch.mcGetTextureManager != null && ch.texMgrGetTexture != null && ch.atlasLocBlocks != null) {
            try {
                Object tm = ch.mcGetTextureManager.invokeExact(mc);
                if (tm != null) {
                    Object tex = ch.texMgrGetTexture.invokeExact(tm, ch.atlasLocBlocks);
                    if (tex != null && ch.absTexGetTexture != null) {
                        Object gpuTex = ch.absTexGetTexture.invokeExact(tex);
                        if (gpuTex != null) {
                            glId = extractGlTextureId(ch, gpuTex);
                        }
                    }
                }
            } catch (IllegalStateException e) {
                if (!loggedAtlasNotReady) {
                    loggedAtlasNotReady = true;
                    diag.info("AD26_ATLAS_NOT_READY",
                        "Terrain atlas texture from TextureManager not yet created; retrying next frame: "
                            + e.getMessage());
                }
                return;
            }
        }
        if (glId > 0) {
            cachedTerrainAtlasTexId = glId;
            atlasDirty = false;
            loggedAtlasNotReady = false;
            runtime.renderFrameSync().setTerrainAtlasTexId(glId);
        }
    }

    private void refreshLightmapFromMinecraft(Object mc) throws Throwable {
        ClientHandles ch = clientHandles;
        if (ch == null || ch.mcGameRenderer == null) {
            return;
        }
        Object gr = ch.mcGameRenderer.invokeExact(mc);
        if (gr != null) {
            refreshLightmapFromGameRenderer(ch, gr);
        }
    }

    private void refreshLightmapFromGameRenderer(ClientHandles ch, Object gameRenderer) throws Throwable {
        if (ch == null || gameRenderer == null) {
            return;
        }
        Object view = null;
        try {
            if (ch.grLevelLightmap != null) {
                view = ch.grLevelLightmap.invokeExact(gameRenderer);
            }
            if (view == null && ch.grLightmap != null) {
                view = ch.grLightmap.invokeExact(gameRenderer);
            }
        } catch (IllegalStateException e) {
            if (!loggedLightmapNotReady) {
                loggedLightmapNotReady = true;
                diag.info("AD26_LIGHTMAP_NOT_READY",
                    "Lightmap GPU texture view not yet created; retrying next frame: " + e.getMessage());
            }
            return;
        }
        int glId = extractGlTextureIdFromView(ch, view);
        if (glId > 0) {
            cachedLightmapTexId = glId;
            loggedLightmapNotReady = false;
            runtime.renderFrameSync().setLightmapTexId(glId);
        }
    }

    private int extractGlTextureIdFromView(ClientHandles ch, Object view) throws Throwable {
        if (ch == null || view == null || ch.gpuTexViewTexture == null) {
            return 0;
        }
        Object tex = ch.gpuTexViewTexture.invokeExact(view);
        return extractGlTextureId(ch, tex);
    }

    private int extractGlTextureId(ClientHandles ch, Object tex) throws Throwable {
        if (ch == null || tex == null || ch.glTextureGlId == null) {
            return 0;
        }
        if (ch.glTextureClass != null && !ch.glTextureClass.isInstance(tex)) {
            return 0;
        }
        return (int) ch.glTextureGlId.invokeExact(tex);
    }

    private int extractGlFboId(ClientHandles ch, Object colorTex, Object depthTex) throws Throwable {
        if (ch == null || colorTex == null || ch.renderSystemTryGetDevice == null
            || ch.glDeviceDirectStateAccess == null || ch.glTextureGetFbo == null) {
            return 0;
        }
        if (ch.glTextureClass != null && !ch.glTextureClass.isInstance(colorTex)) {
            return 0;
        }
        Object dev = ch.renderSystemTryGetDevice.invokeExact();
        if (dev == null) {
            return 0;
        }
        if (ch.glDeviceClass != null && !ch.glDeviceClass.isInstance(dev) && ch.gpuDeviceBackend != null) {
            dev = ch.gpuDeviceBackend.invokeExact(dev);
        }
        if (dev == null || (ch.glDeviceClass != null && !ch.glDeviceClass.isInstance(dev))) {
            return 0;
        }
        Object dsa = ch.glDeviceDirectStateAccess.invokeExact(dev);
        if (dsa == null) {
            return 0;
        }
        return Math.max(0, (int) ch.glTextureGetFbo.invokeExact(colorTex, dsa, depthTex));
    }

    private Object getCameraRenderState(ClientHandles ch, Object gameRenderer) throws Throwable {
        if (ch == null || gameRenderer == null || ch.grGetGameRenderState == null
            || ch.grsLevelRenderState == null || ch.lrsCameraRenderState == null) {
            return null;
        }
        Object grs = ch.grGetGameRenderState.invokeExact(gameRenderer);
        if (grs == null) {
            return null;
        }
        Object lrs = ch.grsLevelRenderState.invokeExact(grs);
        if (lrs == null) {
            return null;
        }
        return ch.lrsCameraRenderState.invokeExact(lrs);
    }

    private void readCameraPoseAndFluid(ClientHandles ch, Object camera) throws Throwable {
        if (ch == null || camera == null) {
            return;
        }
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (ch.camPosition != null && ch.vec3X != null && ch.vec3Y != null && ch.vec3Z != null) {
            Object pos = ch.camPosition.invokeExact(camera);
            if (pos != null) {
                double x = (double) ch.vec3X.invokeExact(pos);
                double y = (double) ch.vec3Y.invokeExact(pos);
                double z = (double) ch.vec3Z.invokeExact(pos);
                float yaw = (ch.camYRot != null) ? (float) ch.camYRot.invokeExact(camera) : 0.0f;
                float pitch = (ch.camXRot != null) ? (float) ch.camXRot.invokeExact(camera) : 0.0f;
                rfs.setCamera(x, y, z, yaw, pitch);
                OffHeapRegion frame = runtime.hostFrame();
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS, (int) Math.floor(x));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L, (int) Math.floor(y));
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 8L, (int) Math.floor(z));
            }
        }
        if (ch.camGetFov != null) {
            float fov = (float) ch.camGetFov.invokeExact(camera);
            if (Float.isFinite(fov) && fov > 0.0f) {
                rfs.setFovDeg(fov);
            }
        }
        if (ch.camDepthFar != null) {
            float df = (float) ch.camDepthFar.invokeExact(camera);
            if (Float.isFinite(df) && df > 0.05f) {
                rfs.setDepthRange(RenderFrameSync.DEFAULT_DEPTH_NEAR, df);
            }
        }
        updateEyeInWaterFromCamera(ch, camera);
    }

    private void updateEyeInWaterFromCamera(ClientHandles ch, Object camera) throws Throwable {
        if (ch == null || camera == null || ch.camGetFluidInCamera == null) {
            return;
        }
        Object fogType = ch.camGetFluidInCamera.invokeExact(camera);
        runtime.renderFrameSync().setEyeInWater(mapFogType(ch, fogType));
    }

    private void extractCameraRenderState(ClientHandles ch, Object crs, Object mvOverride) throws Throwable {
        if (ch == null || crs == null) {
            return;
        }
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (ch.crsDepthFar != null) {
            float df = (float) ch.crsDepthFar.invokeExact(crs);
            if (Float.isFinite(df) && df > 0.05f) {
                rfs.setDepthRange(RenderFrameSync.DEFAULT_DEPTH_NEAR, df);
            }
        }
        if (ch.crsFogType != null) {
            Object fogType = ch.crsFogType.invokeExact(crs);
            rfs.setEyeInWater(mapFogType(ch, fogType));
        }
        if (ch.crsPos != null && ch.vec3X != null && ch.vec3Y != null && ch.vec3Z != null) {
            Object pos = ch.crsPos.invokeExact(crs);
            if (pos != null) {
                double x = (double) ch.vec3X.invokeExact(pos);
                double y = (double) ch.vec3Y.invokeExact(pos);
                double z = (double) ch.vec3Z.invokeExact(pos);
                float yaw = (ch.crsYRot != null) ? (float) ch.crsYRot.invokeExact(crs) : rfs.getYaw();
                float pitch = (ch.crsXRot != null) ? (float) ch.crsXRot.invokeExact(crs) : rfs.getPitch();
                rfs.setCamera(x, y, z, yaw, pitch);
            }
        }
        Object mv = mvOverride != null
            ? mvOverride
            : (ch.crsViewRotationMatrix != null ? ch.crsViewRotationMatrix.invokeExact(crs) : null);
        Object proj = (ch.crsProjectionMatrix != null) ? ch.crsProjectionMatrix.invokeExact(crs) : null;
        writeMatrices(ch, mv, proj);
    }

    private void writeMatrices(ClientHandles ch, Object mv, Object proj) throws Throwable {
        if (ch == null || ch.mat4fcGet == null) {
            return;
        }
        RenderFrameSync rfs = runtime.renderFrameSync();
        OffHeapRegion frame = runtime.hostFrame();
        boolean shadersOn = runtime.shaderGbufferBridge().isEnabled();
        boolean hasMv = false;
        boolean hasProj = false;
        if (mv != null) {
            float[] ignored = (float[]) ch.mat4fcGet.invokeExact(mv, mvScratch);
            if (ignored != null) {
                rfs.setModelView(mvScratch);
                writeMatrixToRegion(frame, HostAbi.HF_UBO, mvScratch);
                if (shadersOn && invertMat4(mvScratch, invScratch)) {
                    writeMatrixToRegion(frame, HostAbi.HF_GBUFFER_MV_INV, invScratch);
                    writeMatrixToRegion(frame, HostAbi.HF_UBO + 64L, invScratch);
                }
                hasMv = true;
            }
        }
        if (proj != null) {
            float[] ignored = (float[]) ch.mat4fcGet.invokeExact(proj, projScratch);
            if (ignored != null) {
                rfs.setProjection(projScratch);
                writeMatrixToRegion(frame, HostAbi.HF_UBO + 128L, projScratch);
                if (shadersOn && invertMat4(projScratch, invScratch)) {
                    writeMatrixToRegion(frame, HostAbi.HF_GBUFFER_PROJ_INV, invScratch);
                    writeMatrixToRegion(frame, HostAbi.HF_UBO + 192L, invScratch);
                }
                hasProj = true;
            }
        }
        if (hasMv && hasProj) {
            multiplyMat4(projScratch, mvScratch, vpScratch);
            rfs.setViewProj(vpScratch);
        }
        int w = Math.max(1, runtime.inputNormalizer().getCurrentViewport().fbWidth);
        int h = Math.max(1, runtime.inputNormalizer().getCurrentViewport().fbHeight);
        frame.putFloat(HostAbi.HF_UBO + 544L, (float) w);
        frame.putFloat(HostAbi.HF_UBO + 548L, (float) h);
        frame.putFloat(HostAbi.HF_UBO + 552L, 1.0f / (float) w);
        frame.putFloat(HostAbi.HF_UBO + 556L, 1.0f / (float) h);
    }

    private void applyCameraOverrideToCamera(ClientHandles ch, Object camera) throws Throwable {
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (!rfs.isCameraOverrideActive() || ch == null || camera == null) {
            return;
        }
        RenderFrameSync.CameraOverride ov = rfs.getActiveOverride();
        if (!ov.isValid()) {
            return;
        }
        if (ch.camSetPosition != null) {
            ch.camSetPosition.invokeExact(camera, ov.x, ov.y, ov.z);
        }
        if (ch.camSetRotation != null) {
            ch.camSetRotation.invokeExact(camera, ov.yaw, ov.pitch);
        }
    }

    private void applyCameraOverrideToRenderState(ClientHandles ch, Object crs) throws Throwable {
        RenderFrameSync rfs = runtime.renderFrameSync();
        if (!rfs.isCameraOverrideActive() || ch == null || crs == null) {
            return;
        }
        RenderFrameSync.CameraOverride ov = rfs.getActiveOverride();
        if (!ov.isValid()) {
            return;
        }
        if (ch.crsSetPos != null && ch.vec3Ctor != null) {
            Object vec = ch.vec3Ctor.invokeExact(ov.x, ov.y, ov.z);
            ch.crsSetPos.invokeExact(crs, vec);
        }
        if (ch.crsSetYRot != null) {
            ch.crsSetYRot.invokeExact(crs, ov.yaw);
        }
        if (ch.crsSetXRot != null) {
            ch.crsSetXRot.invokeExact(crs, ov.pitch);
        }
    }

    private void extractWorldEnvironment(Object mc, float partialTick) throws Throwable {
        ClientHandles ch = clientHandles;
        ServerHandles sh = serverHandles;
        if (ch == null || ch.mcLevel == null) {
            return;
        }
        Object level = ch.mcLevel.invokeExact(mc);
        if (level == null) {
            return;
        }
        if (sh == null) {
            sh = ensureServerHandles(level);
        }
        OffHeapRegion frame = runtime.hostFrame();
        if (sh != null && sh.levelGetDefaultClockTime != null) {
            frame.putLong(HostAbi.HF_WORLD_TIME_TICKS, (long) sh.levelGetDefaultClockTime.invokeExact(level));
        }
        if (sh != null && sh.levelGetRainLevel != null) {
            frame.putFloat(HostAbi.HF_RAIN_STRENGTH, (float) sh.levelGetRainLevel.invokeExact(level, partialTick));
        }
        if (sh != null && sh.levelGetThunderLevel != null) {
            frame.putFloat(HostAbi.HF_THUNDER_STRENGTH, (float) sh.levelGetThunderLevel.invokeExact(level, partialTick));
        }
        if (sh != null) {
            frame.putInt(HostAbi.HF_DIMENSION_ID, resolveDimensionId(sh, level));
        }
    }

    private void extractShaderEnvironment(Object mc) {
        if (mc == null || !runtime.isShaderPackActive()
            || (shaderEnvFrameSeq != 0L && lastShaderEnvFrame == shaderEnvFrameSeq)) {
            return;
        }
        ClientHandles ch = clientHandles;
        if (ch == null || ch.mcLevel == null || ch.mcPlayer == null) {
            return;
        }
        Object level;
        Object player;
        try {
            level = ch.mcLevel.invokeExact(mc);
            player = ch.mcPlayer.invokeExact(mc);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_SHADER_ENV_REF_ERR", "Failed reading level/player for shader env: " + t.getMessage());
            return;
        }
        if (level == null || player == null) {
            return;
        }
        lastShaderEnvFrame = shaderEnvFrameSeq;
        shaderEnvSyncedThisFrame = true;
        float pt = 0.0f;
        try {
            float rawPt = readPartialTickFromMinecraft(mc);
            if (Float.isFinite(rawPt) && rawPt >= 0.0f) {
                pt = Math.min(1.0f, rawPt);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_SHADER_ENV_PT_ERR", "Failed reading partialTick for shader env: " + t.getMessage());
        }

        ServerHandles sh = serverHandles;
        if (sh == null) {
            sh = ensureServerHandles(level);
        }
        OffHeapRegion frame = runtime.hostFrame();
        boolean hasWorldTime = false;
        long worldTime = 0L;
        if (sh != null) {
            try {
                if (sh.levelGetDefaultClockTime != null) {
                    worldTime = (long) sh.levelGetDefaultClockTime.invokeExact(level);
                    hasWorldTime = true;
                    frame.putLong(HostAbi.HF_WORLD_TIME_TICKS, worldTime);
                }
                if (sh.levelGetRainLevel != null) {
                    frame.putFloat(HostAbi.HF_RAIN_STRENGTH, (float) sh.levelGetRainLevel.invokeExact(level, pt));
                }
                if (sh.levelGetThunderLevel != null) {
                    frame.putFloat(HostAbi.HF_THUNDER_STRENGTH, (float) sh.levelGetThunderLevel.invokeExact(level, pt));
                }
                frame.putInt(HostAbi.HF_DIMENSION_ID, resolveDimensionId(sh, level));
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logOnceInfo("AD26_SHADER_ENV_WORLD_ERR", "Failed reading world env fields: " + t.getMessage());
            }
            try {
                if (sh.levelGetSunAngle != null) {
                    float rad = (float) sh.levelGetSunAngle.invokeExact(level, pt);
                    if (Float.isFinite(rad)) {
                        frame.putFloat(HostAbi.HF_SUN_ANGLE_RAD, rad);
                    }
                } else if (hasWorldTime) {
                    frame.putFloat(HostAbi.HF_SUN_ANGLE_RAD, computeSunAngleRad(worldTime, pt));
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logOnceInfo("AD26_SUN_ANGLE_ERR", "Failed reading sun angle: " + t.getMessage());
            }

            if (sh.blockPosCtor != null && sh.levelGetLightEngine != null
                && sh.lightEngineGetLayerListener != null && sh.layerLightGetLightValue != null) {
                try {
                    boolean hasEye = false;
                    double ex = 0.0d;
                    double ey = 0.0d;
                    double ez = 0.0d;
                    if (ch.mcGameRenderer != null && ch.grGetMainCamera != null
                        && ch.camPosition != null && ch.vec3X != null && ch.vec3Y != null && ch.vec3Z != null) {
                        Object gr = ch.mcGameRenderer.invokeExact(mc);
                        Object cam = gr != null ? ch.grGetMainCamera.invokeExact(gr) : null;
                        Object camPos = cam != null ? ch.camPosition.invokeExact(cam) : null;
                        if (camPos != null) {
                            ex = (double) ch.vec3X.invokeExact(camPos);
                            ey = (double) ch.vec3Y.invokeExact(camPos);
                            ez = (double) ch.vec3Z.invokeExact(camPos);
                            hasEye = true;
                        }
                    }
                    if (!hasEye && sh.entityGetX != null && sh.entityGetY != null && sh.entityGetZ != null) {
                        ex = (double) sh.entityGetX.invokeExact(player);
                        ey = sh.entityGetEyeY != null
                            ? (double) sh.entityGetEyeY.invokeExact(player)
                            : ((double) sh.entityGetY.invokeExact(player) + DEFAULT_PLAYER_EYE_HEIGHT);
                        ez = (double) sh.entityGetZ.invokeExact(player);
                        hasEye = true;
                    }
                    if (hasEye) {
                        Object lightEngine = sh.levelGetLightEngine.invokeExact(level);
                        if (lightEngine != null) {
                            int bx = (int) Math.floor(ex);
                            int by = (int) Math.floor(ey);
                            int bz = (int) Math.floor(ez);
                            Object pos = cachedEyeBlockPos;
                            if (pos == null || cachedEyeBlockPosLoader != sh.loader
                                || bx != lastEyeBx || by != lastEyeBy || bz != lastEyeBz) {
                                pos = sh.blockPosCtor.invokeExact(bx, by, bz);
                                cachedEyeBlockPos = pos;
                                cachedEyeBlockPosLoader = sh.loader;
                                lastEyeBx = bx;
                                lastEyeBy = by;
                                lastEyeBz = bz;
                            }
                            if (pos != null) {
                                int blk = 0;
                                int sky = 0;
                                if (sh.lightLayerBlock != null) {
                                    Object listener = sh.lightEngineGetLayerListener.invokeExact(lightEngine, sh.lightLayerBlock);
                                    if (listener != null) {
                                        blk = (int) sh.layerLightGetLightValue.invokeExact(listener, pos);
                                    }
                                }
                                if (sh.lightLayerSky != null) {
                                    Object listener = sh.lightEngineGetLayerListener.invokeExact(lightEngine, sh.lightLayerSky);
                                    if (listener != null) {
                                        sky = (int) sh.layerLightGetLightValue.invokeExact(listener, pos);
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
                    logOnceInfo("AD26_EYE_LIGHT_ERR", "Failed reading eye light: " + t.getMessage());
                }
            }
        }

        float nightVision = 0.0f;
        if (ch.mobEffectsNightVision != null && ch.livingHasEffect != null) {
            try {
                Object nvHolder = ch.mobEffectsNightVision.invokeExact();
                if (nvHolder != null && (boolean) ch.livingHasEffect.invokeExact(player, nvHolder)) {
                    nightVision = 1.0f;
                    if (ch.grGetNightVisionScale != null) {
                        float scale = (float) ch.grGetNightVisionScale.invokeExact(player, pt);
                        if (Float.isFinite(scale)) {
                            nightVision = Math.max(0.0f, Math.min(1.0f, scale));
                        }
                    } else if (ch.livingGetEffect != null && ch.effectGetDuration != null) {
                        Object eff = ch.livingGetEffect.invokeExact(player, nvHolder);
                        if (eff != null) {
                            int dur = (int) ch.effectGetDuration.invokeExact(eff);
                            nightVision = nightVisionFromDuration(dur, pt);
                        }
                    }
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logOnceInfo("AD26_NIGHT_VISION_ERR", "Failed reading night vision: " + t.getMessage());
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

    private void extractClientPlayerState(Object mc) throws Throwable {
        ClientHandles ch = clientHandles;
        if (ch == null || ch.mcPlayer == null) {
            return;
        }
        Object player = ch.mcPlayer.invokeExact(mc);
        if (player == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(player);
        OffHeapRegion frame = runtime.hostFrame();
        long eid = readEntityId(sh, player);
        frame.putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, eid);
        if (ch.livingGetHealth != null) {
            frame.putFloat(HostAbi.HF_PLAYER_HEALTH, (float) ch.livingGetHealth.invokeExact(player));
        }
        if (ch.playerGetFoodData != null && ch.foodGetFoodLevel != null) {
            Object food = ch.playerGetFoodData.invokeExact(player);
            if (food != null) {
                frame.putInt(HostAbi.HF_PLAYER_FOOD, (int) ch.foodGetFoodLevel.invokeExact(food));
            }
        }
        syncHeldItem(sh, player, frame);
    }

    private long syncHeldItem(ServerHandles sh, Object player, OffHeapRegion frame) {
        if (sh == null || player == null || frame == null || frame.address() == 0L) {
            return 0L;
        }
        int slot = 0;
        long hash = 0L;
        int count = 0;
        try {
            Object inv = sh.playerGetInventory != null ? sh.playerGetInventory.invokeExact(player) : null;
            if (inv != null && sh.invGetSelectedSlot != null) {
                int s = (int) sh.invGetSelectedSlot.invokeExact(inv);
                if (s >= 0 && s <= 8) {
                    slot = s;
                }
            }
            Object stack = sh.livingGetMainHandItem != null ? sh.livingGetMainHandItem.invokeExact(player) : null;
            if (stack == null && inv != null && sh.invGetItem != null) {
                stack = sh.invGetItem.invokeExact(inv, slot);
            }
            if (stack != null && sh.itemStackGetItem != null) {
                boolean empty = sh.itemStackIsEmpty != null && (boolean) sh.itemStackIsEmpty.invokeExact(stack);
                if (!empty) {
                    int rawCount = sh.itemStackGetCount != null ? (int) sh.itemStackGetCount.invokeExact(stack) : 1;
                    if (rawCount > 0) {
                        Object item = sh.itemStackGetItem.invokeExact(stack);
                        if (item != null) {
                            long h = resolveItemHash(sh, item);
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
            reportHookError("syncHeldItem", t);
            return 0L;
        }
        frame.putLong(HostAbi.HF_HELD_ITEM_HASH, hash);
        frame.putInt(HostAbi.HF_HELD_ITEM_COUNT, count);
        frame.putInt(HostAbi.HF_HELD_SLOT_FLAGS, slot);
        return hash;
    }

    private void syncHeldItemForItemAction(Object mc) {
        OffHeapRegion frame = runtime.hostFrame();
        if (frame == null || frame.address() == 0L) {
            return;
        }
        Object player = null;
        Thread rt = this.renderThread;
        if (mc != null && (rt == null || rt == Thread.currentThread())) {
            ClientHandles ch = ensureClientHandles(mc);
            if (ch != null && ch.mcPlayer != null) {
                try {
                    player = ch.mcPlayer.invokeExact(mc);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    reportHookError("syncHeldItemForItemAction.player", t);
                }
            }
        }
        if (player == null && serverPlayers.size() == 1) {
            player = serverPlayers.values().iterator().next();
        }
        if (player == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(player);
        syncHeldItem(sh, player, frame);
    }

    private float readPartialTickFromMinecraft(Object mc) throws Throwable {
        if (mc == null) {
            return runtime.renderFrameSync().getPartialTick();
        }
        ClientHandles ch = clientHandles;
        if (ch != null && ch.mcGetDeltaTracker != null) {
            Object dt = ch.mcGetDeltaTracker.invokeExact(mc);
            float pt = readPartialTick(ch, dt);
            if (pt >= 0.0f) {
                return pt;
            }
        }
        return runtime.renderFrameSync().getPartialTick();
    }

    private static float readPartialTick(ClientHandles ch, Object deltaTracker) throws Throwable {
        if (ch == null || deltaTracker == null || ch.deltaGetPartialTick == null) {
            return -1.0f;
        }
        return (float) ch.deltaGetPartialTick.invokeExact(deltaTracker, false);
    }

    private static int mapFogType(ClientHandles ch, Object fogType) {
        if (fogType == null) {
            return RenderFrameSync.EYE_IN_AIR;
        }
        if (ch != null) {
            if (fogType == ch.fogTypeWater) {
                return RenderFrameSync.EYE_IN_WATER;
            }
            if (fogType == ch.fogTypeLava) {
                return RenderFrameSync.EYE_IN_LAVA;
            }
            if (fogType == ch.fogTypePowderSnow) {
                return RenderFrameSync.EYE_IN_POWDER_SNOW;
            }
        }
        if (fogType instanceof Enum<?>) {
            String name = ((Enum<?>) fogType).name();
            if ("WATER".equals(name)) {
                return RenderFrameSync.EYE_IN_WATER;
            }
            if ("LAVA".equals(name)) {
                return RenderFrameSync.EYE_IN_LAVA;
            }
            if ("POWDER_SNOW".equals(name)) {
                return RenderFrameSync.EYE_IN_POWDER_SNOW;
            }
        }
        return RenderFrameSync.EYE_IN_AIR;
    }

    private Object resolveServerLevel(int dim) throws Throwable {
        Object cached = serverLevelsByDim.get(Integer.valueOf(dim));
        if (cached != null) {
            return cached;
        }
        Object srv = serverInstance;
        if (srv == null) {
            return null;
        }
        ServerHandles sh = ensureServerHandles(srv);
        if (sh == null) {
            return null;
        }
        Object resolved = null;
        if (dim == 0 && sh.serverOverworld != null) {
            resolved = sh.serverOverworld.invokeExact(srv);
        } else if (dim == 0 && sh.serverGetLevel != null && sh.levelKeyOverworld != null) {
            resolved = sh.serverGetLevel.invokeExact(srv, sh.levelKeyOverworld);
        } else if (dim == -1 && sh.serverGetLevel != null && sh.levelKeyNether != null) {
            resolved = sh.serverGetLevel.invokeExact(srv, sh.levelKeyNether);
        } else if (dim == 1 && sh.serverGetLevel != null && sh.levelKeyEnd != null) {
            resolved = sh.serverGetLevel.invokeExact(srv, sh.levelKeyEnd);
        }
        if (resolved == null) {
            refreshServerLevels(sh, srv);
            resolved = serverLevelsByDim.get(Integer.valueOf(dim));
        } else {
            serverLevelsByDim.put(Integer.valueOf(dim), resolved);
        }
        return resolved;
    }

    private void refreshServerLevels(ServerHandles sh, Object server) throws Throwable {
        if (sh == null || server == null || sh.serverGetAllLevels == null) {
            return;
        }
        Object all = sh.serverGetAllLevels.invokeExact(server);
        if (all instanceof Iterable<?>) {
            for (Object lvl : (Iterable<?>) all) {
                if (lvl != null) {
                    int dim = resolveDimensionId(sh, lvl);
                    serverLevelsByDim.put(Integer.valueOf(dim), lvl);
                }
            }
        }
    }

    private Path resolveWorldRoot(ServerHandles sh, Object server) throws Throwable {
        if (sh == null || server == null || sh.serverGetWorldPath == null || sh.levelResourceRoot == null) {
            return null;
        }
        Object p = sh.serverGetWorldPath.invokeExact(server, sh.levelResourceRoot);
        return (p instanceof Path) ? (Path) p : null;
    }

    private int resolveDimensionId(ServerHandles sh, Object level) throws Throwable {
        if (sh == null || level == null || sh.levelDimension == null) {
            return 0;
        }
        Object key = sh.levelDimension.invokeExact(level);
        if (key == null) {
            return 0;
        }
        if (key == sh.levelKeyOverworld) {
            return 0;
        }
        if (key == sh.levelKeyNether) {
            return -1;
        }
        if (key == sh.levelKeyEnd) {
            return 1;
        }
        Integer cached = dimIdCache.get(key);
        if (cached != null) {
            return cached.intValue();
        }
        int id = 0;
        if (sh.resourceKeyIdentifier != null) {
            Object ident = sh.resourceKeyIdentifier.invokeExact(key);
            if (ident != null) {
                String s = ident.toString();
                if ("minecraft:overworld".equals(s)) {
                    id = 0;
                } else if ("minecraft:the_nether".equals(s)) {
                    id = -1;
                } else if ("minecraft:the_end".equals(s)) {
                    id = 1;
                } else {
                    int h = (int) ComponentInternBridge.xxh64(s);
                    id = (h == -1 || h == 0 || h == 1) ? 2 : h;
                }
            }
        }
        dimIdCache.put(key, Integer.valueOf(id));
        return id;
    }

    private static boolean isClientSideLevel(ServerHandles sh, Object level) throws Throwable {
        return sh != null && sh.levelIsClientSide != null && (boolean) sh.levelIsClientSide.invokeExact(level);
    }

    private static long readBlockPosLong(ServerHandles sh, Object pos) throws Throwable {
        if (sh != null && pos != null && sh.blockPosAsLong != null) {
            return (long) sh.blockPosAsLong.invokeExact(pos);
        }
        return 0L;
    }

    private static long readEntityId(ServerHandles sh, Object entity) throws Throwable {
        if (sh != null && entity != null && sh.entityGetId != null) {
            return Integer.toUnsignedLong((int) sh.entityGetId.invokeExact(entity));
        }
        return 0L;
    }

    private void pushServerEvent(int kind, int mods, int a, int b, int c) {
        HostCoreRuntime.encodeEventRecord(serverEventScratch, 0, kind, mods, a, b, c);
        if (!runtime.tryPushServerEvent(serverEventScratch, 0, serverEventScratch.length)) {
            diag.warn("AD26_SERVER_EVENT_FULL", "Dropped server event kind=" + kind);
        }
    }

    private long lookupGlfwProcLoader(ClassLoader cl) {
        if (cl == null) {
            return 0L;
        }
        try {
            SymbolTable sym = runtime.symbolTable();
            MethodHandle getter = sym.bindFieldGetter(
                cl, MethodHandles.publicLookup(), "org/lwjgl/glfw/GLFW$Functions", "GetProcAddress", long.class, true);
            return (long) getter.invoke();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.info("AD26_GLFW_LOADER_ABSENT", "GLFW$Functions.GetProcAddress unavailable: " + t.getMessage());
            return 0L;
        }
    }

    private ClientHandles ensureClientHandles(Object target) {
        ClientHandles existing = clientHandles;
        if (target == null) {
            return existing;
        }
        ClassLoader cl = target.getClass().getClassLoader();
        if (existing != null && existing.loader == cl) {
            return existing;
        }
        synchronized (this) {
            existing = clientHandles;
            if (existing != null && existing.loader == cl) {
                return existing;
            }
            ClientHandles built = new ClientHandles(cl, runtime.symbolTable(), diag);
            clientHandles = built;
            return built;
        }
    }

    private ServerHandles ensureServerHandles(Object target) {
        if (target == null) {
            return serverHandles;
        }
        return ensureServerHandlesForLoader(target.getClass().getClassLoader());
    }

    private ServerHandles ensureServerHandlesForLoader(ClassLoader cl) {
        ServerHandles existing = serverHandles;
        if (cl == null) {
            return existing;
        }
        if (existing != null && existing.loader == cl) {
            return existing;
        }
        synchronized (this) {
            existing = serverHandles;
            if (existing != null && existing.loader == cl) {
                return existing;
            }
            ServerHandles built = new ServerHandles(cl, runtime.symbolTable(), diag);
            serverHandles = built;
            itemIndexBuilt = false;
            soundIndexBuilt = false;
            bindModernPatchBridgeOnce(built);
            return built;
        }
    }

    private void bindModernPatchBridgeOnce(final ServerHandles sh) {
        if (sh == null || sh.loader == null || boundPatchBridgeLoader == sh.loader) {
            return;
        }
        boundPatchBridgeLoader = sh.loader;
        if (sh.dataComponentTypeRegistry == null) {
            return;
        }
        try {
            SymbolTable sym = runtime.symbolTable();
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            McComponentSerializers.ComponentTypeResolver resolver =
                McComponentSerializers.SymbolTableComponentTypeResolver.bind26(
                    sym, sh.loader, pub, sh.dataComponentTypeRegistry, diag);
            McComponentSerializers.HostStackFactory stackFactory = new McComponentSerializers.HostStackFactory() {
                @Override
                public Object createStack(long itemHash, int count, Object hostPatch) {
                    try {
                        Object item = itemByHash.get(Long.valueOf(itemHash));
                        if (item == null) {
                            ensureItemIndex(sh);
                            item = itemByHash.get(Long.valueOf(itemHash));
                        }
                        if (item == null || sh.itemStackCtorItemCount == null) {
                            return null;
                        }
                        Object stack = sh.itemStackCtorItemCount.invokeExact(item, count);
                        if (hostPatch != null && !applyPatchToStack(sh, stack, hostPatch)) {
                            return null;
                        }
                        return stack;
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        diag.error("AD26_PATCH_STACK_CREATE", "HostStackFactory.createStack failed: " + t);
                        return null;
                    }
                }
            };
            McComponentSerializers.SymbolTablePatchBridge bridge =
                McComponentSerializers.SymbolTablePatchBridge.bind(
                    sym, sh.loader, pub, resolver, stackFactory, diag);
            runtime.bindModernComponentPatchBridge(McComponentSerializers.NbtOpsCodec.DEFAULT, bridge);
            diag.info("AD26_PATCH_BRIDGE_BOUND", "Bound ModernComponentSerializer SymbolTablePatchBridge for 26.1.2");
        } catch (RuntimeException e) {
            logOnceInfo("AD26_PATCH_BRIDGE_MISS",
                "Optional DataComponentPatch bridge unavailable on loader: " + e.getMessage());
        }
    }

    private void reportHookError(String hook, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        diag.error("AD26_HOOK_" + hook, String.valueOf(t));
    }

    // -------------------------------------------------------------------------
    // MarrowBridge.Dispatcher delegation (supports shared bridge entrypoints)
    // -------------------------------------------------------------------------

    @Override
    public void onModelReloadBegin() {
        runtime.beginResourceReload();
    }

    @Override
    public int onHook(long hookBit) {
        if (hookBit == HostAbi.HOOK_ITEM_ACTION) {
            syncHeldItemForItemAction(minecraftInstance);
        }
        int out = runtime.dispatchIfActive(hookBit);
        if ((hookBit & HostAbi.HOOK_DOMAIN_CLIENT_MASK) != 0L) {
            applyClientControlOutputs(minecraftInstance, out);
        }
        return out;
    }

    @Override
    public void onInit(Object mc, int versionTag) {
        onMinecraftInit(mc);
    }

    @Override
    public void onTick(Object mc, int versionTag) {
        onClientTickHook(mc);
    }

    @Override
    public void onShutdown(Object mc) {
        onMinecraftClose(mc);
    }

    @Override
    public void onResize(Object target, int w, int h) {
        onGameRendererResize(target, w, h);
    }

    @Override
    public void onFrameBegin(Object mc) {
        onRunTickHead(mc, true);
    }

    @Override
    public void onFrameEnd(Object mc) {
        onRunTickTail(mc, true);
    }

    @Override
    public void onWorldPost(Object target, Object mv, Object proj, int versionTag) {
        try {
            ClientHandles ch = ensureClientHandles(target != null ? target : mv);
            writeMatrices(ch, mv, proj);
            if (!shaderEnvSyncedThisFrame && runtime.isShaderPackActive()) {
                Object mc = minecraftInstance;
                if (mc != null) {
                    extractShaderEnvironment(mc);
                }
                syncShaderEnvironmentColors26(ch, mc, null);
            }
            runtime.flushRenderToHostFrame();
            int instOut = runtime.dispatchIfActive(HostAbi.HOOK_WORLD_RENDER_INSTANCED);
            runtime.syncClientOutputs(instOut);
            applyClientControlOutputs(minecraftInstance, instOut);
            int out = runtime.onWorldPost(target, mv, proj, HostAbi.MC_26_1_2);
            applyClientControlOutputs(minecraftInstance, out);
        } catch (Throwable t) {
            reportHookError("bridge.onWorldPost", t);
        }
    }

    @Override
    public void onHud(Object target, float partialTick, int versionTag) {
        boolean wasMarrowScreenOpen = this.marrowScreenOpen;
        int out = runtime.onHud2d(target, partialTick, HostAbi.MC_26_1_2);
        applyClientControlOutputs(minecraftInstance, out, wasMarrowScreenOpen);
    }

    @Override
    public void onServerTick(Object server) {
        onServerTickHook(server, null);
    }

    @Override
    public void onPlayerJoin(Object player) {
        onPlayerJoinHook(null, null, player, null);
    }

    @Override
    public void onPlayerLeave(Object player) {
        onPlayerLeaveHook(null, player);
    }

    @Override
    public void onNetC2S(Object packet) {
        onCustomPayload(null, packet);
    }

    @Override
    public void onNetC2SWithListener(Object listener, Object packet) {
        onCustomPayload(listener, packet);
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

    @Override
    public void onDestroyBlockTail(int versionTag) {
        handleDestroyBlockTail();
    }

    @Override
    public boolean shouldSuppressPlayerDestroy(Object level, Object pos, int versionTag) {
        if (level == null || pos == null) {
            return false;
        }
        try {
            ServerHandles sh = ensureServerHandles(pos);
            return runtime.shouldSuppressPlayerDestroyDrops(level, readBlockPosLong(sh, pos));
        } catch (Throwable t) {
            reportHookError("block.playerDestroy", t);
            return false;
        }
    }

    @Override
    public void onBeforeWorldLoad(Object server, int versionTag) {
        runtime.onBeforeWorldLoad();
    }

    @Override
    public void onRegisterContent(int tag) {
        onRegisterContentHook();
    }

    @Override
    public void onWorldEvent(int hookBitIdx, Object server, int tag) {
        if (hookBitIdx == 25) {
            onServerLoadLevel(server);
        } else if (hookBitIdx == 26) {
            onSaveEverything(server, false, true, false);
        } else {
            runtime.dispatchIfActive(1L << (hookBitIdx & 63));
        }
    }

    /** Registers a custom 26.1.2 {@code MobEffect} or {@code Holder<MobEffect>} for {@link HostAbi#CMD_EFFECT_SYNC}. */
    void registerCustomEffect(int wireId, Object effectOrHolder) {
        if (wireId >= ProxyEntityFactory.EFFECT_WIRE_ID_BASE && effectOrHolder != null) {
            registeredEffectsByWireId.put(Integer.valueOf(wireId), effectOrHolder);
        }
    }

    private boolean handleCmdEffectSync(byte[] payload, int offset, int length) {
        if (payload == null || offset < 0 || length < HostCoreRuntime.CMD_EFFECT_SYNC_BYTES
            || offset > payload.length - length) {
            diag.warn("AD26_EFFECT_SYNC_SHORT", "CMD_EFFECT_SYNC too short: " + length);
            return false;
        }
        final long entityId = Integer.toUnsignedLong(Xxh64.le32(payload, offset));
        final int effectId = (payload[offset + 4] & 0xFF) | ((payload[offset + 5] & 0xFF) << 8);
        final int amplifier = payload[offset + 6] & 0xFF;
        final int effFlags = payload[offset + 7] & 0xFF;
        final boolean ambient = (effFlags & 1) != 0;
        final boolean showParticles = (effFlags & 2) != 0;
        final int durationTicks = Xxh64.le32(payload, offset + 8);
        final Object srv = resolveActiveServer();
        Object seed = srv != null ? srv : (minecraftInstance != null ? minecraftInstance : serverPlayers.get(Long.valueOf(entityId)));
        final ServerHandles sh = seed != null ? ensureServerHandles(seed) : null;
        if (sh == null) {
            logOnceInfo("AD26_EFFECT_SYNC_UNBOUND", "CMD_EFFECT_SYNC skipped: server handles unavailable");
            return true;
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                applyEffectSync26(sh, srv, entityId, effectId, amplifier, ambient, showParticles, durationTicks);
            }
        };
        if (srv != null && !isSameServerThread26(sh, srv) && srv instanceof Executor) {
            ((Executor) srv).execute(task);
        } else {
            task.run();
        }
        return true;
    }

    private void applyEffectSync26(
        ServerHandles sh, Object srv, long entityId, int effectId, int amplifier,
        boolean ambient, boolean showParticles, int durationTicks
    ) {
        if (sh.clsLivingEntity == null) {
            logOnceInfo("AD26_EFFECT_SYNC_UNBOUND", "CMD_EFFECT_SYNC skipped: LivingEntity class unbound");
            return;
        }
        Object entity = findLivingEntityById26(sh, srv, entityId);
        if (entity == null) {
            logOnceInfo("AD26_EFFECT_ENTITY_MISS_" + entityId, "CMD_EFFECT_SYNC target LivingEntity missing: " + entityId);
            return;
        }
        Object holder = resolveEffectHolder26(sh, effectId);
        if (holder == null) {
            logOnceInfo("AD26_EFFECT_MISS_" + effectId, "CMD_EFFECT_SYNC unresolved MobEffect id=" + effectId);
            return;
        }
        try {
            if (durationTicks > 0) {
                if (sh.livingAddEffect == null || (sh.effectCtor5 == null && sh.effectCtor3 == null)) {
                    logOnceInfo("AD26_EFFECT_ADD_UNBOUND", "CMD_EFFECT_SYNC skipped: addEffect/MobEffectInstance ctor unbound");
                    return;
                }
                Object inst = sh.effectCtor5 != null
                    ? sh.effectCtor5.invokeExact(holder, durationTicks, amplifier, ambient, showParticles)
                    : sh.effectCtor3.invokeExact(holder, durationTicks, amplifier);
                if (inst != null) {
                    boolean added = (boolean) sh.livingAddEffect.invokeExact(entity, inst);
                    if (!added) {
                        logOnceInfo("AD26_EFFECT_ADD_FALSE_" + effectId, "LivingEntity.addEffect returned false for id=" + effectId);
                    }
                }
            } else {
                if (sh.livingRemoveEffect == null) {
                    logOnceInfo("AD26_EFFECT_REM_UNBOUND", "CMD_EFFECT_SYNC skipped: removeEffect unbound");
                    return;
                }
                boolean removed = (boolean) sh.livingRemoveEffect.invokeExact(entity, holder);
                if (!removed) {
                    logOnceInfo("AD26_EFFECT_REM_FALSE_" + effectId, "LivingEntity.removeEffect returned false for id=" + effectId);
                }
            }
        } catch (Throwable t) {
            reportHookError("applyEffectSync26", t);
        }
    }

    private Object findLivingEntityById26(ServerHandles sh, Object srv, long entityId) {
        if (entityId == 0L) {
            return null;
        }
        Object target = serverPlayers.get(Long.valueOf(entityId));
        if (target == null && srv != null) {
            try {
                if (sh.serverGetPlayerList != null && sh.playerListGetPlayers != null) {
                    Object plist = sh.serverGetPlayerList.invokeExact(srv);
                    Object listObj = plist != null ? sh.playerListGetPlayers.invokeExact(plist) : null;
                    if (listObj instanceof List<?>) {
                        List<?> list = (List<?>) listObj;
                        for (int i = 0; i < list.size(); i++) {
                            Object p = list.get(i);
                            if (p != null && readEntityId(sh, p) == entityId) {
                                target = p;
                                break;
                            }
                        }
                    }
                }
                if (target == null && sh.levelGetEntity != null) {
                    int id32 = (int) entityId;
                    if (sh.serverGetAllLevels != null) {
                        Object all = sh.serverGetAllLevels.invokeExact(srv);
                        if (all instanceof Iterable<?>) {
                            for (Object lvl : (Iterable<?>) all) {
                                if (lvl != null) {
                                    target = sh.levelGetEntity.invokeExact(lvl, id32);
                                    if (target != null) {
                                        break;
                                    }
                                }
                            }
                        }
                    } else if (sh.serverOverworld != null) {
                        Object ow = sh.serverOverworld.invokeExact(srv);
                        if (ow != null) {
                            target = sh.levelGetEntity.invokeExact(ow, id32);
                        }
                    }
                }
            } catch (Throwable t) {
                reportHookError("findLivingEntityById26", t);
                return null;
            }
        }
        return (target != null && sh.clsLivingEntity.isInstance(target)) ? target : null;
    }

    private Object resolveEffectHolder26(ServerHandles sh, int effectId) {
        try {
            Object reg = sh.mobEffectRegistry != null ? sh.mobEffectRegistry.invokeExact() : null;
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
                return wrapEffectHolder26(sh, reg, custom);
            }
            String resourceKey = HostCoreRuntime.canonicalVanillaEffectId(effectId);
            if (resourceKey == null || reg == null || sh.idTryParse == null) {
                return null;
            }
            Object rid = sh.idTryParse.invokeExact((Object) resourceKey);
            if (rid == null) {
                return null;
            }
            if (sh.registryGetByIdKey != null) {
                Object opt = sh.registryGetByIdKey.invokeExact(reg, rid);
                if (opt instanceof Optional<?> && ((Optional<?>) opt).isPresent()) {
                    return ((Optional<?>) opt).get();
                }
            }
            if (sh.registryGetValue != null) {
                if (sh.registryContainsKey != null && !(boolean) sh.registryContainsKey.invokeExact(reg, rid)) {
                    return null;
                }
                Object eff = sh.registryGetValue.invokeExact(reg, rid);
                return wrapEffectHolder26(sh, reg, eff);
            }
        } catch (Throwable t) {
            reportHookError("resolveEffectHolder26", t);
        }
        return null;
    }

    private static Object wrapEffectHolder26(ServerHandles sh, Object reg, Object eff) throws Throwable {
        if (eff == null) {
            return null;
        }
        if (sh.clsHolder != null && sh.clsHolder.isInstance(eff)) {
            return eff;
        }
        if (reg != null && sh.registryWrapAsHolder != null) {
            return sh.registryWrapAsHolder.invokeExact(reg, eff);
        }
        if (sh.holderDirect != null) {
            return sh.holderDirect.invokeExact(eff);
        }
        return null;
    }

    private void clearUseOnTargetListener26() {
        if (useOnTargetListenerInstalled) {
            useOnTargetListenerInstalled = false;
            ProxyItemFactory.setUseOnTargetListener(null);
        }
    }

    private void clearPlacementHandler26() {
        if (placementHandlerInstalled) {
            placementHandlerInstalled = false;
            ProxyBlockFactory.setPlacementHandler(null);
        }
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

    private void recordPlacementFaceFromContext26(Object ctx) {
        ServerHandles sh = ensureServerHandles(ctx);
        if (sh == null || sh.uocGetClickedFace == null || sh.uocGetClickedPos == null || sh.uocGetLevel == null) {
            return;
        }
        try {
            Object level = sh.uocGetLevel.invokeExact(ctx);
            Object pos = sh.uocGetClickedPos.invokeExact(ctx);
            Object dir = sh.uocGetClickedFace.invokeExact(ctx);
            int face = -1;
            if (dir != null) {
                face = sh.dirGet3DDataValue != null
                    ? (int) sh.dirGet3DDataValue.invokeExact(dir)
                    : (dir instanceof Enum<?> ? ((Enum<?>) dir).ordinal() : -1);
            }
            if (level != null && pos != null && face >= 0 && face <= 5) {
                boolean isCli = isClientSideLevel(sh, level);
                int dim = resolveDimensionId(sh, level);
                long pos64 = readBlockPosLong(sh, pos);
                recordPlacementFace26(isCli, dim, pos64, face,
                    Thread.currentThread().getId(), runtime.serverTickCount());
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportHookError("recordPlacementFaceFromContext26", t);
        }
    }

    private void recordPlacementFace26(boolean clientSide, int dim, long pos64, int face, long threadId, long tick) {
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

    private int peekPlacementFace26(boolean clientSide, int dim, long pos64, long threadId, long tick) {
        synchronized (pendingFaceLock) {
            for (int i = 0; i < PENDING_PLACEMENT_FACE_CAP; i++) {
                int v = pendingFaceVal[i];
                if (v >= 0 && pendingFaceClient[i] == clientSide
                        && pendingFaceDim[i] == dim && pendingFacePos[i] == pos64
                        && pendingFaceThread[i] == threadId) {
                    long age = tick - pendingFaceTick[i];
                    return (age >= -1L && age <= 2L) ? v : -1;
                }
            }
            return -1;
        }
    }

    private int consumePlacementFace26(boolean clientSide, int dim, long pos64, long threadId, long tick) {
        synchronized (pendingFaceLock) {
            for (int i = 0; i < PENDING_PLACEMENT_FACE_CAP; i++) {
                int v = pendingFaceVal[i];
                if (v >= 0 && pendingFaceClient[i] == clientSide
                        && pendingFaceDim[i] == dim && pendingFacePos[i] == pos64
                        && pendingFaceThread[i] == threadId) {
                    long age = tick - pendingFaceTick[i];
                    pendingFaceVal[i] = -1;
                    return (age >= -1L && age <= 2L) ? v : -1;
                }
            }
            return -1;
        }
    }

    private void clearPendingPlacementFaces26() {
        synchronized (pendingFaceLock) {
            Arrays.fill(pendingFaceVal, -1);
            pendingFaceCursor = 0;
        }
    }

    private void registerModAnchorAndProbeNeighbors26(int dim, int x, int y, int z) {
        synchronized (vanillaPortWatchLock) {
            if (watchedModAnchors.size() < MAX_WATCHED_MOD_ANCHORS) {
                watchedModAnchors.add(new PortMirrorContainer.PortKey(dim, x, y, z, PortMirrorContainer.FACE_NONE));
            }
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
    }

    private void unregisterModAnchor26(int dim, int x, int y, int z) {
        synchronized (vanillaPortWatchLock) {
            watchedModAnchors.remove(new PortMirrorContainer.PortKey(dim, x, y, z, PortMirrorContainer.FACE_NONE));
        }
    }

    private void enqueueAdjacentIfNearModAnchor26(int dim, int x, int y, int z) {
        synchronized (vanillaPortWatchLock) {
            if (watchedModAnchors.isEmpty()) {
                return;
            }
            long basePos = WorldEventGate.packBlockPos(x, y, z);
            for (int face = 0; face < 6; face++) {
                long npos = offsetBlockPos64(basePos, face);
                PortMirrorContainer.PortKey ak = new PortMirrorContainer.PortKey(
                    dim, WorldEventGate.unpackX(npos), WorldEventGate.unpackY(npos),
                    WorldEventGate.unpackZ(npos), PortMirrorContainer.FACE_NONE);
                if (watchedModAnchors.contains(ak) && pendingVanillaPortProbes.size() < MAX_PENDING_PORT_PROBES) {
                    pendingVanillaPortProbes.add(new VanillaPortBusBridge.EndpointKey(dim, x, y, z, face));
                }
            }
        }
    }

    private void clearVanillaPortWatches26() {
        synchronized (vanillaPortWatchLock) {
            watchedModAnchors.clear();
            pendingVanillaPortProbes.clear();
        }
    }

    private void clearVanillaPortWatchesForDim26(int dim) {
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

    private void untrackVanillaContainersInChunk26(int dim, int cx, int cz) {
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

    private boolean isChunkLoaded26(ServerHandles sh, Object level, int x, int z) {
        if (sh == null || level == null || sh.levelHasChunk == null) {
            return true;
        }
        try {
            return (boolean) sh.levelHasChunk.invokeExact(level, x >> 4, z >> 4);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return true;
        }
    }

    private void scanChunkVanillaContainersAdjacentToMods26(
        ServerHandles sh, Object level, Object chunk, int dim, int cx, int cz
    ) {
        if (sh == null || level == null || chunk == null
                || sh.chunkGetBlockEntities == null || sh.levelGetBlockState == null
                || sh.blockStateGetBlock == null || sh.blockPosCtor == null) {
            return;
        }
        if (sh.clsChunkPos != null && sh.clsChunkPos.isInstance(chunk)) {
            return;
        }
        try {
            Object mapObj = sh.chunkGetBlockEntities.invokeExact(chunk);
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
                if (sh.clsContainer != null && !sh.clsContainer.isInstance(be)) {
                    continue;
                }
                long pos64 = readBlockPosLong(sh, bePos);
                int bx = WorldEventGate.unpackX(pos64);
                int by = WorldEventGate.unpackY(pos64);
                int bz = WorldEventGate.unpackZ(pos64);
                for (int face = 0; face < 6; face++) {
                    long npos = offsetBlockPos64(pos64, face);
                    int nx = WorldEventGate.unpackX(npos);
                    int ny = WorldEventGate.unpackY(npos);
                    int nz = WorldEventGate.unpackZ(npos);
                    if (!isChunkLoaded26(sh, level, nx, nz)) {
                        continue;
                    }
                    Object bp = sh.blockPosCtor.invokeExact(nx, ny, nz);
                    Object st = bp != null ? sh.levelGetBlockState.invokeExact(level, bp) : null;
                    Object blk = st != null ? sh.blockStateGetBlock.invokeExact(st) : null;
                    if (blk != null && VanillaPortBusBridge.isMarrowProxy(blk)) {
                        registerModAnchorAndProbeNeighbors26(dim, nx, ny, nz);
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
            logOnceInfo("AD26_SCAN_CHUNK_BE_ERR", "Chunk container scan failed (" + cx + "," + cz + "): " + t.getMessage());
        }
    }

    private void pollMirroredVanillaContainers26(Object server) {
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
        final ServerHandles sh = ensureServerHandles(server);
        if (sh == null) {
            return;
        }
        final VanillaPortBusBridge bridge = pb != null ? pb : ensurePortBusBridge(server.getClass().getClassLoader());
        if (bridge == null) {
            return;
        }
        if (batch != null) {
            for (int i = 0; i < batch.size(); i++) {
                VanillaPortBusBridge.EndpointKey key = batch.get(i);
                try {
                    Object level = resolveServerLevel(key.dim);
                    if (level != null && isChunkLoaded26(sh, level, key.x, key.z)) {
                        bridge.pollWorldEndpoint(level, key);
                    }
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    reportHookError("pollVanillaPort26", t);
                }
            }
        }
        if (hasTracked) {
            bridge.pollAllTracked(new VanillaPortBusBridge.ContainerResolver() {
                @Override
                public Object resolve(VanillaPortBusBridge.EndpointKey key) {
                    try {
                        Object level = resolveServerLevel(key.dim);
                        if (level == null || !isChunkLoaded26(sh, level, key.x, key.z)) {
                            return null;
                        }
                        return bridge.resolveContainer(level, key.x, key.y, key.z);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        return null;
                    }
                }
            });
        }
    }

    private void reconcileVanillaPortAfterTransfer26(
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

    private boolean allowsVanillaRecipeTransfer26(long senderPlayerId) {
        boolean dedicated = runtime.isDedicatedServer();
        if (!dedicated && this.marrowScreenOpen) {
            return false;
        }
        Object player = senderPlayerId != 0L
            ? resolveJeiPlayer26(senderPlayerId, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL)
            : resolveLocalJeiPlayer26();
        if (player == null) {
            return true;
        }
        ServerHandles sh = ensureServerHandles(player);
        if (sh == null) {
            return true;
        }
        try {
            Object invMenu = sh.playerInventoryMenu != null ? sh.playerInventoryMenu.invokeExact(player) : null;
            Object open = sh.playerContainerMenu != null ? sh.playerContainerMenu.invokeExact(player) : null;
            Object menu = open != null ? open : invMenu;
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

    private void publishVanillaRecipesAndTagsIfNeeded26(Object server) {
        if (server == null || runtime.isShutdown()) {
            return;
        }
        NativeBackend backend = runtime.backend();
        if (backend == null || !backend.isBound()) {
            return;
        }
        ServerHandles sh = ensureServerHandles(server);
        JeiDefaultHandles26 jh = ensureJeiDefaultHandles26(server.getClass().getClassLoader());
        if (sh == null || jh == null) {
            return;
        }
        byte[] mrcp2 = exportVanillaRecipes26(sh, jh, server);
        byte[] mtag = exportVanillaItemTags26(sh, jh);
        if (mrcp2 != null || mtag != null) {
            runtime.publishVanillaRecipesAndTags(mrcp2, mtag);
        }
    }

    private Object unwrapRecipeResultStack26(JeiDefaultHandles26 jh, Object s) throws Throwable {
        if (s != null && jh.clsItemStackTemplate != null && jh.clsItemStackTemplate.isInstance(s)) {
            return jh.itemStackTemplateCreate != null ? jh.itemStackTemplateCreate.invokeExact(s) : null;
        }
        return s;
    }

    private Object readRecipeResultStack26(JeiDefaultHandles26 jh, Object rec, Object regAccess) throws Throwable {
        if (jh.clsShaped != null && jh.clsShaped.isInstance(rec) && jh.shapedResult != null) {
            Object s = unwrapRecipeResultStack26(jh, jh.shapedResult.invokeExact(rec));
            if (s != null) {
                return s;
            }
        }
        if (jh.clsShapeless != null && jh.clsShapeless.isInstance(rec) && jh.shapelessResult != null) {
            Object s = unwrapRecipeResultStack26(jh, jh.shapelessResult.invokeExact(rec));
            if (s != null) {
                return s;
            }
        }
        if (jh.clsAbstractCooking != null && jh.clsAbstractCooking.isInstance(rec) && jh.cookingResult != null) {
            Object s = unwrapRecipeResultStack26(jh, jh.cookingResult.invokeExact(rec));
            if (s != null) {
                return s;
            }
        }
        if (jh.clsSingleItem != null && jh.clsSingleItem.isInstance(rec) && jh.singleItemResult != null) {
            Object s = unwrapRecipeResultStack26(jh, jh.singleItemResult.invokeExact(rec));
            if (s != null) {
                return s;
            }
        }
        if (jh.recipeGetResultItem != null && regAccess != null) {
            return unwrapRecipeResultStack26(jh, jh.recipeGetResultItem.invokeExact(rec, regAccess));
        }
        return null;
    }

    private byte[] exportVanillaRecipes26(ServerHandles sh, JeiDefaultHandles26 jh, Object server) {
        if (jh.srvGetRecipeManager == null || jh.rmGetRecipes == null
                || jh.holderId == null || jh.holderValue == null) {
            return null;
        }
        try {
            Object mgr = jh.srvGetRecipeManager.invokeExact(server);
            Object regAccess = jh.srvRegistryAccess != null ? jh.srvRegistryAccess.invokeExact(server) : null;
            Object recsObj = mgr != null ? jh.rmGetRecipes.invokeExact(mgr) : null;
            if (!(recsObj instanceof Iterable)) {
                return null;
            }
            List<HostCoreRuntime.ExportedRecipe> out = new ArrayList<HostCoreRuntime.ExportedRecipe>();
            for (Object holder : (Iterable<?>) recsObj) {
                if (holder == null) {
                    continue;
                }
                Object idObj = jh.holderId.invokeExact(holder);
                if (idObj != null && jh.clsResourceKey != null && jh.clsResourceKey.isInstance(idObj)
                        && sh.resourceKeyIdentifier != null) {
                    idObj = sh.resourceKeyIdentifier.invokeExact(idObj);
                }
                String idStr = canonicalRegistryName(idObj != null ? idObj.toString() : null);
                if (idStr == null) {
                    continue;
                }
                Object rec = jh.holderValue.invokeExact(holder);
                if (rec == null) {
                    continue;
                }
                int kind = jh.classifyRecipeType(rec);
                if (kind < 0 || kind > 6) {
                    continue;
                }
                Object resStack = readRecipeResultStack26(jh, rec, regAccess);
                if (resStack == null) {
                    continue;
                }
                long outHash = jeiItemResolver26.itemHash(resStack);
                int outCount = sh.itemStackGetCount != null ? Math.max(0, (int) sh.itemStackGetCount.invokeExact(resStack)) : 1;
                if (outHash == 0L || outCount <= 0) {
                    continue;
                }
                List<?> rawIngs = null;
                if (jh.recipePlacementInfo != null && jh.placementIngredients != null) {
                    Object pi = jh.recipePlacementInfo.invokeExact(rec);
                    Object listObj = pi != null ? jh.placementIngredients.invokeExact(pi) : null;
                    if (listObj instanceof List) {
                        rawIngs = (List<?>) listObj;
                    }
                }
                if (rawIngs == null && jh.recipeGetIngredients != null) {
                    Object listObj = jh.recipeGetIngredients.invokeExact(rec);
                    if (listObj instanceof List) {
                        rawIngs = (List<?>) listObj;
                    }
                }
                if (rawIngs == null || rawIngs.isEmpty() || rawIngs.size() > 64) {
                    continue;
                }
                int gw = 0;
                int gh = 0;
                int[] pattern = null;
                if (kind == 0) {
                    if (jh.shapedW == null || jh.shapedH == null) {
                        continue;
                    }
                    gw = (int) jh.shapedW.invokeExact(rec);
                    gh = (int) jh.shapedH.invokeExact(rec);
                    if (gw < 1 || gw > 3 || gh < 1 || gh > 3 || rawIngs.size() < gw * gh) {
                        continue;
                    }
                    pattern = new int[gw * gh];
                }
                int count = kind == 0 ? (gw * gh) : rawIngs.size();
                long[][] slotAtoms = new long[count][];
                boolean anyNonEmpty = false;
                boolean invalid = false;
                for (int i = 0; i < count; i++) {
                    Object ing = rawIngs.get(i);
                    if (ing instanceof Optional) {
                        Optional<?> opt = (Optional<?>) ing;
                        ing = opt.isPresent() ? opt.get() : null;
                    }
                    if (ing == null) {
                        slotAtoms[i] = null;
                        if (pattern != null) {
                            pattern[i] = -1;
                        }
                        continue;
                    }
                    VanillaJeiTransferBridge.RecipeSlot rs = decodeIngredient26(sh, jh, ing, i);
                    if (rs == null) {
                        invalid = true;
                        break;
                    }
                    if (!rs.hasValidItem()) {
                        slotAtoms[i] = null;
                        if (pattern != null) {
                            pattern[i] = -1;
                        }
                        continue;
                    }
                    long[] acc = rs.acceptedItemHashes();
                    slotAtoms[i] = (acc != null && acc.length > 0) ? acc : new long[] { rs.itemHash };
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
                    if (jh.cookingTime != null) {
                        dur = Math.max(0, (int) jh.cookingTime.invokeExact(rec));
                    }
                    if (jh.cookingExp != null) {
                        exp = (float) jh.cookingExp.invokeExact(rec);
                    }
                }
                out.add(new HostCoreRuntime.ExportedRecipe(
                    Xxh64.hash(idStr),
                    HostCoreRuntime.vanillaRecipeCategoryHash(kind),
                    kind, gw, gh, dur, exp, slotAtoms, pattern, outHash, outCount
                ));
            }
            return out.isEmpty() ? null : HostCoreRuntime.encodeCompactMrcp2(HostAbi.MC_26_1_2, out);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_EXPORT_RECIPES_ERR", "Vanilla recipe export failed: " + t.getMessage());
            return null;
        }
    }

    private byte[] exportVanillaItemTags26(ServerHandles sh, JeiDefaultHandles26 jh) {
        if (sh.itemRegistry == null || jh.regGetTags == null || jh.tagKeyLocation == null || jh.holderVal == null) {
            return null;
        }
        try {
            Object streamObj = jh.regGetTags.invokeExact(sh.itemRegistry);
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
                if (jh.clsHolderSetNamed != null && jh.clsHolderSetNamed.isInstance(entry)
                        && jh.namedKey != null) {
                    tagKey = jh.namedKey.invokeExact(entry);
                    holderSet = entry;
                } else if (jh.clsPair != null && jh.clsPair.isInstance(entry)
                        && jh.pairFirst != null && jh.pairSecond != null) {
                    tagKey = jh.pairFirst.invokeExact(entry);
                    holderSet = jh.pairSecond.invokeExact(entry);
                }
                if (tagKey == null || holderSet == null) {
                    continue;
                }
                Object locObj = jh.tagKeyLocation.invokeExact(tagKey);
                String tagId = canonicalRegistryName(locObj != null ? locObj.toString() : null);
                if (tagId == null) {
                    continue;
                }
                List<Long> members = new ArrayList<Long>();
                if (holderSet instanceof Iterable) {
                    for (Object hObj : (Iterable<?>) holderSet) {
                        Object item = hObj != null ? jh.holderVal.invokeExact(hObj) : null;
                        long ih = item != null ? resolveItemHash(sh, item) : 0L;
                        if (ih != 0L) {
                            members.add(Long.valueOf(ih));
                        }
                    }
                } else if (jh.holderSetStream != null) {
                    Object msObj = jh.holderSetStream.invokeExact(holderSet);
                    if (msObj instanceof java.util.stream.Stream) {
                        Object[] hs;
                        try (java.util.stream.Stream<?> ms = (java.util.stream.Stream<?>) msObj) {
                            hs = ms.toArray();
                        }
                        for (int k = 0; k < hs.length; k++) {
                            Object item = hs[k] != null ? jh.holderVal.invokeExact(hs[k]) : null;
                            long ih = item != null ? resolveItemHash(sh, item) : 0L;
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
            logOnceInfo("AD26_EXPORT_TAGS_ERR", "Vanilla item tag export failed: " + t.getMessage());
            return null;
        }
    }

    @Override
    public void onCommandExec(Object source, String cmd, int tag) {
        onCommandExecVeto(source, cmd);
    }

    @Override
    public boolean onCommandExecVeto(Object source, String command) {
        long senderId = 0L;
        if (source != null) {
            ServerHandles sh = ensureServerHandles(source);
            if (sh != null) {
                try {
                    Object css = unwrapCommandSourceStack(source, sh);
                    Object entity = null;
                    if (css != null && sh.clsCommandSourceStack != null && sh.clsCommandSourceStack.isInstance(css)
                        && sh.cssGetEntity != null) {
                        entity = sh.cssGetEntity.invokeExact(css);
                    } else if (sh.clsEntity != null && sh.clsEntity.isInstance(source)) {
                        entity = source;
                    }
                    if (entity != null) {
                        senderId = readEntityId(sh, entity);
                    }
                } catch (Throwable t) {
                    reportHookError("onCommandExec.sender", t);
                }
            }
        }
        return runtime.dispatchCommandExec(senderId, command);
    }

    private Object unwrapCommandSourceStack(Object source, ServerHandles sh) {
        if (sh.clsCommandSourceStack != null && sh.clsCommandSourceStack.isInstance(source)) {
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
                logOnceInfo("AD26_CMD_SRC_UNWRAP", "ParseResults source lookup failed: " + e);
                return null;
            }
        }
        return source;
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
        ServerHandles sh = ensureServerHandles(victim);
        if (sh == null && serverLevel != null) {
            sh = ensureServerHandles(serverLevel);
        }
        if (sh == null && damageSource != null) {
            sh = ensureServerHandles(damageSource);
        }
        long victimId = 0L;
        long attackerId = 0L;
        long weaponHash = 0L;
        int flags = 0;
        try {
            Object level = serverLevel;
            if (level == null && sh != null && sh.entityLevel != null
                && (sh.clsEntity == null || sh.clsEntity.isInstance(victim))) {
                level = sh.entityLevel.invokeExact(victim);
            }
            if (level != null
                && (isClientSideLevel(sh, level)
                    || (sh != null && sh.clsClientLevel != null && sh.clsClientLevel.isInstance(level)))) {
                return false;
            }
            if (sh != null) {
                victimId = readEntityId(sh, victim);
                Object attacker = null;
                if (damageSource != null && sh.damageSourceGetEntity != null
                    && (sh.clsDamageSource == null || sh.clsDamageSource.isInstance(damageSource))) {
                    attacker = sh.damageSourceGetEntity.invokeExact(damageSource);
                }
                if (attacker != null) {
                    attackerId = readEntityId(sh, attacker);
                    if (sh.livingGetMainHandItem != null
                        && (sh.clsLivingEntity == null || sh.clsLivingEntity.isInstance(attacker))) {
                        Object stack = sh.livingGetMainHandItem.invokeExact(attacker);
                        weaponHash = jeiItemResolver26.itemHash(stack);
                        if (stack != null && weaponHash != 0L) {
                            flags = readCustomEnchantLevel(sh, stack);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            if (t instanceof ThreadDeath) {
                throw (ThreadDeath) t;
            }
            reportHookError("onCombatDamage", t);
        }
        return runtime.dispatchCombatDamage(attackerId, victimId, weaponHash, amount, flags);
    }

    private int readCustomEnchantLevel(ServerHandles sh, Object stack) {
        if (sh == null || stack == null || sh.itemStackGetEnchantments == null
            || sh.enchantmentsEntrySet == null || sh.holderUnwrapKey == null || sh.resourceKeyIdentifier == null) {
            return 0;
        }
        try {
            Object enchs = sh.itemStackGetEnchantments.invokeExact(stack);
            if (enchs == null) {
                return 0;
            }
            Object setObj = sh.enchantmentsEntrySet.invokeExact(enchs);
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
                if (holder == null || !(val instanceof Number)) {
                    continue;
                }
                Object optObj = sh.holderUnwrapKey.invokeExact(holder);
                if (!(optObj instanceof Optional<?>) || !((Optional<?>) optObj).isPresent()) {
                    continue;
                }
                Object rk = ((Optional<?>) optObj).get();
                Object ident = sh.resourceKeyIdentifier.invokeExact(rk);
                String id = ident != null ? ident.toString() : null;
                if (id != null && id.indexOf(':') > 0 && !id.startsWith("minecraft:")) {
                    int lvl = ((Number) val).intValue();
                    if (lvl > maxLevel) {
                        maxLevel = lvl;
                    }
                }
            }
            return Math.max(0, Math.min(255, maxLevel));
        } catch (Throwable t) {
            if (t instanceof ThreadDeath) {
                throw (ThreadDeath) t;
            }
            reportHookError("readCustomEnchantLevel", t);
            return 0;
        }
    }

    private boolean isPlayerCreative(ServerHandles sh, Object player, Object gameMode) {
        if (sh == null) {
            return false;
        }
        try {
            if (player != null) {
                if (sh.playerIsCreative != null
                    && (sh.clsPlayer == null || sh.clsPlayer.isInstance(player))) {
                    return (boolean) sh.playerIsCreative.invokeExact(player);
                }
                if (sh.playerGetAbilities != null && sh.abilitiesInstabuild != null
                    && (sh.clsPlayer == null || sh.clsPlayer.isInstance(player))) {
                    Object ab = sh.playerGetAbilities.invokeExact(player);
                    if (ab != null) {
                        return (boolean) sh.abilitiesInstabuild.invokeExact(ab);
                    }
                }
            }
            if (gameMode != null && sh.spgmIsCreative != null) {
                return (boolean) sh.spgmIsCreative.invokeExact(gameMode);
            }
        } catch (Throwable t) {
            if (t instanceof ThreadDeath) {
                throw (ThreadDeath) t;
            }
            reportHookError("isPlayerCreative", t);
        }
        return false;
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
    public void onChunkEvent(int kind, Object level, Object chunkOrPos, int tag) {
        if (kind == HostAbi.EV_CHUNK_LOAD) {
            onChunkLoad(level, chunkOrPos);
        } else if (kind == HostAbi.EV_CHUNK_UNLOAD) {
            onChunkUnload(level, chunkOrPos);
        }
    }

    @Override
    public void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {
        if (level == null || pos == null) {
            return;
        }
        try {
            ServerHandles sh = ensureServerHandles(level);
            boolean isClient = isClientSideLevel(sh, level);
            long playerId = readEntityId(sh, placer);
            int dim = resolveDimensionId(sh, level);
            long pos64 = readBlockPosLong(sh, pos);
            int x = WorldEventGate.unpackX(pos64);
            int y = WorldEventGate.unpackY(pos64);
            int z = WorldEventGate.unpackZ(pos64);
            int face = consumePlacementFace26(isClient, dim, pos64,
                Thread.currentThread().getId(), runtime.serverTickCount());
            if (face < 0) {
                face = 0;
            }
            int wireDefId = state != null ? resolveBlockDefId(sh, state) : 0;
            if (wireDefId == 0 && defId >= 0 && defId < WorldEventGate.DEF_ID_MASK) {
                wireDefId = defId + 1;
            }
            if (wireDefId > 0) {
                WorldEventGate.DefIdResolver resolver = runtime.blockDefIdResolver();
                int stateMeta = (resolver != null && state != null) ? (resolver.resolveStateMeta(state) & 0xFFFF) : 0;
                runtime.onBlockEvent(isClient, false, HostAbi.EV_BLOCK_PLACE, playerId, dim,
                    pos64, face, wireDefId, stateMeta, 0, false, stack);
            } else {
                runtime.onBlockEvent(isClient, false, HostAbi.EV_BLOCK_PLACE, playerId, dim,
                    x, y, z, face, state, 0, false, stack);
            }
            if (!isClient) {
                registerModAnchorAndProbeNeighbors26(dim, x, y, z);
            }
        } catch (Throwable t) {
            reportHookError("proxy.onBlockPlace", t);
        }
    }

    @Override
    public void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {
        if (level == null || pos == null || moved) {
            return;
        }
        try {
            ServerHandles sh = ensureServerHandles(level);
            boolean isClient = isClientSideLevel(sh, level);
            int dim = resolveDimensionId(sh, level);
            long pos64 = readBlockPosLong(sh, pos);
            int bx = WorldEventGate.unpackX(pos64);
            int by = WorldEventGate.unpackY(pos64);
            int bz = WorldEventGate.unpackZ(pos64);
            int wireDefId = state != null ? resolveBlockDefId(sh, state) : 0;
            if (wireDefId == 0 && defId >= 0 && defId < WorldEventGate.DEF_ID_MASK) {
                wireDefId = defId + 1;
            }
            if (wireDefId > 0) {
                WorldEventGate.DefIdResolver resolver = runtime.blockDefIdResolver();
                int stateMeta = (resolver != null && state != null) ? (resolver.resolveStateMeta(state) & 0xFFFF) : 0;
                runtime.onBlockEvent(isClient, false, HostAbi.EV_BLOCK_BREAK, 0L, dim,
                    pos64, 0, wireDefId, stateMeta, 0, false, null, WorldEventGate.EV_FLAG_COMMITTED);
            } else {
                runtime.onBlockEvent(isClient, false, HostAbi.EV_BLOCK_BREAK, 0L, dim,
                    bx, by, bz, 0, state, 0, false, null, WorldEventGate.EV_FLAG_COMMITTED);
            }
            if (!isClient) {
                unregisterModAnchor26(dim, bx, by, bz);
            }
        } catch (Throwable t) {
            reportHookError("proxy.onBlockBreak", t);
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
        try {
            ServerHandles sh = ensureServerHandles(level);
            Object effectivePos = pos;
            if (effectivePos == null && hit != null && sh != null && sh.bhrGetBlockPos != null) {
                effectivePos = sh.bhrGetBlockPos.invokeExact(hit);
            }
            if (effectivePos == null) {
                return 0;
            }
            boolean isClient = isClientSideLevel(sh, level);
            long playerId = readEntityId(sh, player);
            int dim = resolveDimensionId(sh, level);
            long pos64 = readBlockPosLong(sh, effectivePos);
            int face = 0;
            if (hit != null && sh != null && sh.bhrGetDirection != null) {
                Object dir = sh.bhrGetDirection.invokeExact(hit);
                if (dir != null) {
                    face = (sh.dirGet3DDataValue != null)
                        ? (int) sh.dirGet3DDataValue.invokeExact(dir)
                        : (dir instanceof Enum<?> ? ((Enum<?>) dir).ordinal() : 0);
                }
            }
            int handOrd = (hand instanceof Enum<?>) ? (((Enum<?>) hand).ordinal() & 1) : 0;
            boolean sneaking = (player != null && sh != null && sh.entityIsShiftKeyDown != null)
                && (boolean) sh.entityIsShiftKeyDown.invokeExact(player);
            Object effectiveState = state;
            if (effectiveState == null && sh != null && sh.levelGetBlockState != null) {
                effectiveState = sh.levelGetBlockState.invokeExact(level, effectivePos);
            }
            return dispatchBlockInteractEvent26(
                sh, isClient, playerId, dim, pos64, face, defId, effectiveState, handOrd, sneaking, stack);
        } catch (Throwable t) {
            reportHookError("proxy.onBlockInteract", t);
            return 0;
        }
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
            Class<?> ptCls = loadClassOpt(sym, cl, "net/minecraft/server/packs/PackType", diag);
            if (ptCls == null) {
                return sources;
            }
            Object clientPt = readStaticOpt(sym, cl, diag, "net/minecraft/server/packs/PackType", "CLIENT_RESOURCES");
            Object detected = detectPackType(sources, ptCls);
            final Object packType = detected != null ? detected : clientPt;
            Object proxy = Proxy.newProxyInstance(cl, new Class<?>[] { srcIf },
                new MarrowPackSourceHandler(cl, sym, vpack, packType, clientPt));
            Object[] out = (Object[]) Array.newInstance(srcIf, sources.length + 1);
            System.arraycopy(sources, 0, out, 0, sources.length);
            out[sources.length] = proxy;
            return out;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.error("AD26_WRAP_PACKS_FAIL", "wrapPackSources failed: " + t);
            return sources;
        }
    }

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
                            logOnceInfo("AD26_PACKTYPE_DETECT_ERR", "Could not inspect PackType field: " + e.getMessage());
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
        private final Object clientPackType;

        MarrowPackSourceHandler(
            ClassLoader cl, SymbolTable sym, VirtualPackV2 vpack, Object packType, Object clientPackType
        ) {
            this.cl = cl;
            this.sym = sym;
            this.vpack = vpack;
            this.packType = packType;
            this.clientPackType = clientPackType;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return invokeObjectMethod(proxy, method, args, "MarrowRepositorySource");
            }
            if (args != null && args.length == 1 && args[0] instanceof Consumer<?>) {
                vpack.invalidateIndex();
                if (packType == clientPackType) {
                    atlasDirty = true;
                }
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
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            Class<?> compC = loadClassOpt(sym, cl, "net/minecraft/network/chat/Component", diag);
            Class<?> psC = loadClassOpt(sym, cl, "net/minecraft/server/packs/repository/PackSource", diag);
            Class<?> locC = loadClassOpt(sym, cl, "net/minecraft/server/packs/PackLocationInfo", diag);
            Class<?> supIf = loadClassOpt(sym, cl, "net/minecraft/server/packs/repository/Pack$ResourcesSupplier", diag);
            Class<?> posC = loadClassOpt(sym, cl, "net/minecraft/server/packs/repository/Pack$Position", diag);
            Class<?> selC = loadClassOpt(sym, cl, "net/minecraft/server/packs/PackSelectionConfig", diag);
            Class<?> ptC = loadClassOpt(sym, cl, "net/minecraft/server/packs/PackType", diag);
            Class<?> pkC = loadClassOpt(sym, cl, "net/minecraft/server/packs/repository/Pack", diag);
            if (compC == null || psC == null || locC == null || supIf == null || posC == null
                || selC == null || ptC == null || pkC == null) {
                diag.warn("AD26_VPACK_CLASSES_MISS", "Missing PackRepository classes while building virtual pack");
                return null;
            }
            MethodHandle mLit = bindMethod(sym, cl, pub, diag, "net/minecraft/network/chat/Component", "literal",
                "(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;", true, MT_O_O, false);
            if (mLit == null) {
                return null;
            }
            Object title = mLit.invokeExact((Object) VirtualPackV2.DEFAULT_DESCRIPTION);
            Object builtIn = readStaticOpt(sym, cl, diag, "net/minecraft/server/packs/repository/PackSource", "BUILT_IN");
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
            Object top = readStaticOpt(sym, cl, diag, "net/minecraft/server/packs/repository/Pack$Position", "TOP");
            Object sel = selC.getConstructor(boolean.class, posC, boolean.class)
                .newInstance(Boolean.TRUE, top, Boolean.TRUE);
            MethodHandle mCreate = bindMethod(sym, cl, pub, diag, "net/minecraft/server/packs/repository/Pack",
                "readMetaAndCreate",
                "(Lnet/minecraft/server/packs/PackLocationInfo;Lnet/minecraft/server/packs/repository/Pack$ResourcesSupplier;"
                    + "Lnet/minecraft/server/packs/PackType;Lnet/minecraft/server/packs/PackSelectionConfig;)"
                    + "Lnet/minecraft/server/packs/repository/Pack;",
                true, MT_O_OOOO, false);
            if (mCreate == null) {
                return null;
            }
            return mCreate.invokeExact(loc, supplier, packType, sel);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.error("AD26_VPACK_BUILD_FAIL", "Failed building virtual Pack: " + t);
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
        final Class<?> prIf = loadClassOpt(sym, cl, "net/minecraft/server/packs/PackResources", diag);
        final Class<?> ioIf = loadClassOpt(sym, cl, "net/minecraft/server/packs/resources/IoSupplier", diag);
        final Class<?> idC = loadClassOpt(sym, cl, "net/minecraft/resources/Identifier", diag);
        if (prIf == null || ioIf == null || idC == null) {
            return null;
        }
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        final MethodHandle mNs = bindMethod(sym, cl, pub, diag, "net/minecraft/resources/Identifier",
            "getNamespace", "()Ljava/lang/String;", false, MT_O_O, false);
        final MethodHandle mPath = bindMethod(sym, cl, pub, diag, "net/minecraft/resources/Identifier",
            "getPath", "()Ljava/lang/String;", false, MT_O_O, false);
        final MethodHandle mIdNsPath = bindMethod(sym, cl, pub, diag, "net/minecraft/resources/Identifier",
            "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/Identifier;",
            true, MT_O_OO, false);
        final MethodHandle mDir = bindMethod(sym, cl, pub, diag, "net/minecraft/server/packs/PackType",
            "getDirectory", "()Ljava/lang/String;", false, MT_O_O, false);
        final Object serverPt = readStaticOpt(sym, cl, diag, "net/minecraft/server/packs/PackType", "SERVER_DATA");
        final Optional<Object> knownPackOpt = ProxyEntityFactory.createKnownPack(sym, cl);

        return Proxy.newProxyInstance(cl, new Class<?>[] { prIf }, new InvocationHandler() {
            private boolean isServerData(Object pt) throws Throwable {
                if (pt == null) {
                    return false;
                }
                if (serverPt != null && pt == serverPt) {
                    return true;
                }
                return mDir != null && "data".equals(mDir.invokeExact(pt));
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
                    Object nsObj = mNs.invokeExact(args[1]);
                    Object pathObj = mPath.invokeExact(args[1]);
                    String ns = (String) nsObj;
                    String path = (String) pathObj;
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
                                Object rid = mIdNsPath.invokeExact((Object) ns, (Object) rel);
                                if (rid != null) {
                                    acceptBiConsumer(out, rid, wrapIoSupplier(cl, ioIf, bytes));
                                }
                            } catch (Throwable t) {
                                if (t instanceof VirtualMachineError) {
                                    throw (VirtualMachineError) t;
                                }
                                logOnceInfo("AD26_VPACK_LIST_ERR", "listResources emit failed: " + t.getMessage());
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
            Object cliType = readStaticOpt(sym, cl, diag, pms, "CLIENT_TYPE");
            Object srvType = readStaticOpt(sym, cl, diag, pms, "SERVER_TYPE");
            Object fbType = readStaticOpt(sym, cl, diag, pms, "FALLBACK_TYPE");
            if (sec != cliType && sec != srvType && sec != fbType) {
                return null;
            }
            Class<?> pmsC = loadClassOpt(sym, cl, pms, diag);
            Class<?> compC = loadClassOpt(sym, cl, "net/minecraft/network/chat/Component", diag);
            Class<?> irC = loadClassOpt(sym, cl, "net/minecraft/util/InclusiveRange", diag);
            if (pmsC == null || compC == null || irC == null) {
                return null;
            }
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandle mVer = bindMethod(sym, cl, pub, diag, "net/minecraft/SharedConstants",
                "getCurrentVersion", "()Lnet/minecraft/WorldVersion;", true, MT_O_, false);
            MethodHandle mPf = bindMethod(sym, cl, pub, diag, "net/minecraft/WorldVersion",
                "packVersion", "(Lnet/minecraft/server/packs/PackType;)Lnet/minecraft/server/packs/metadata/pack/PackFormat;",
                false, MT_O_OO, false);
            if (mVer == null || mPf == null) {
                return null;
            }
            Object wv = mVer.invokeExact();
            Object pf = wv != null ? mPf.invokeExact(wv, packType) : null;
            if (pf == null) {
                return null;
            }
            Object range = irC.getConstructor(Comparable.class, Comparable.class).newInstance(pf, pf);
            return pmsC.getConstructor(compC, irC).newInstance(title, range);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_VPACK_META_ERR", "readPackMetadata failed: " + t.getMessage());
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
    // Headless GLFW hint, ProxyBlock callbacks, Storage Transfer, Port Mirror
    // -------------------------------------------------------------------------

    private void applyHeadlessWindowHint() {
        ClassLoader[] loaders = new ClassLoader[] {
            Thread.currentThread().getContextClassLoader(),
            MinecraftAdapter26.class.getClassLoader(),
            ClassLoader.getSystemClassLoader()
        };
        for (int i = 0; i < loaders.length; i++) {
            ClassLoader cl = loaders[i];
            if (cl == null) {
                continue;
            }
            try {
                Class<?> glfw = Class.forName("org.lwjgl.glfw.GLFW", false, cl);
                MethodHandle hint = MethodHandles.publicLookup().findStatic(glfw, "glfwWindowHint", MT_V_II);
                hint.invokeExact(GLFW_VISIBLE, GLFW_FALSE);
                hint.invokeExact(GLFW_FOCUSED, GLFW_FALSE);
                hint.invokeExact(GLFW_FOCUS_ON_SHOW, GLFW_FALSE);
                hint.invokeExact(GLFW_AUTO_ICONIFY, GLFW_FALSE);
                return;
            } catch (ClassNotFoundException e) {
                // Try next loader.
                if (i == loaders.length - 1) {
                    diag.warn("AD26_GLFW_HINT_MISS", "GLFW class not found for headless window hint");
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.warn("AD26_GLFW_HINT_FAIL", "GLFW.glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE) failed: " + t);
                return;
            }
        }
    }

    private void pollResourceReloadAndSplash(ClientHandles ch, Object mc, Object screen) {
        if (ch == null || mc == null || (ch.mcGetOverlay == null && ch.mcOverlay == null)) {
            return;
        }
        try {
            Object overlay = ch.mcGetOverlay != null ? ch.mcGetOverlay.invokeExact(mc) : ch.mcOverlay.invokeExact(mc);
            if (overlay != null) {
                reloadOverlayActive = true;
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
                diag.info("AD26_RESOURCE_RELOAD_END", "Resource reload completed");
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
                diag.info("AD26_SPLASH_DONE", "screen=" + screen.getClass().getName());
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_OVERLAY_READ_ERR", "Failed reading Minecraft overlay: " + t.getMessage());
        }
    }

    private void logOnceInfo(String code, String message) {
        if (loggedOnce.add(code)) {
            diag.info(code, message);
        }
    }

    private int resolveBlockDefId(ServerHandles sh, Object blockStateOrBlock) {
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
        if (sh != null && sh.blockStateGetBlock != null) {
            try {
                Object blk = sh.blockStateGetBlock.invokeExact(blockStateOrBlock);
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
                logOnceInfo("AD26_DEFID_RESOLVE_ERR", "DefIdResolver failed: " + t.getMessage());
            }
        }
        return 0;
    }

    private void installProxyBlockCallbacks() {
        runtime.setBlockDefIdResolver(new WorldEventGate.DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return resolveBlockDefId(serverHandles, blockStateOrBlock);
            }
        });
        runtime.setHeldStackMetaResolver(heldStackMetaResolver26);
        proxyCallbacksInstalled = true;
        ProxyItemFactory.setUseOnTargetListener(useOnTargetListener26);
        useOnTargetListenerInstalled = true;
        ProxyBlockFactory.setPlacementHandler(placementHandler26);
        placementHandlerInstalled = true;
        ProxyBlockFactory.setPosResolver(new ProxyBlockFactory.PosResolver() {
            @Override
            public int[] resolve(Object level, Object posOrTile, int versionTag) {
                if (versionTag != HostAbi.MC_26_1_2 || posOrTile == null) {
                    return null;
                }
                ServerHandles sh = ensureServerHandles(level != null ? level : posOrTile);
                if (sh == null) {
                    return null;
                }
                try {
                    int dim = level != null ? resolveDimensionId(sh, level) : 0;
                    long pos64 = readBlockPosLong(sh, posOrTile);
                    return new int[] {
                        dim, WorldEventGate.unpackX(pos64), WorldEventGate.unpackY(pos64), WorldEventGate.unpackZ(pos64)
                    };
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logOnceInfo("AD26_POS_RESOLVE_ERR", "PosResolver failed: " + t.getMessage());
                    return null;
                }
            }
        });
        ProxyBlockFactory.setStackCodec(new ProxyBlockFactory.StackCodec() {
            @Override
            public Object emptyStack(int versionTag) {
                ServerHandles sh = serverHandles;
                return (versionTag == HostAbi.MC_26_1_2 && sh != null) ? sh.itemStackEmpty : null;
            }

            @Override
            public Object toStack(PortMirrorContainer.Slot slot, int versionTag) {
                if (versionTag != HostAbi.MC_26_1_2 || slot == null || slot.isEmpty()) {
                    return emptyStack(versionTag);
                }
                ServerHandles sh = serverHandles;
                if (sh == null) {
                    return null;
                }
                try {
                    int cnt = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, slot.amount));
                    return buildItemStack(sh, slot.resourceHash, cnt, slot.metaId);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logOnceInfo("AD26_STACK_CODEC_TO_ERR", "StackCodec.toStack failed: " + t.getMessage());
                    return null;
                }
            }

            @Override
            public long[] fromStack(Object stack, int versionTag) {
                if (versionTag != HostAbi.MC_26_1_2 || stack == null) {
                    return null;
                }
                ServerHandles sh = ensureServerHandles(stack);
                if (sh == null || sh.itemStackGetItem == null || sh.itemStackGetCount == null) {
                    return null;
                }
                try {
                    if (sh.itemStackIsEmpty != null && (boolean) sh.itemStackIsEmpty.invokeExact(stack)) {
                        return null;
                    }
                    Object item = sh.itemStackGetItem.invokeExact(stack);
                    int cnt = (int) sh.itemStackGetCount.invokeExact(stack);
                    if (item == null || cnt <= 0) {
                        return null;
                    }
                    long hash = resolveItemHash(sh, item);
                    if (hash == 0L) {
                        return null;
                    }
                    int metaId = ComponentInternBridge.META_ID_EMPTY;
                    if (sh.itemStackGetComponentsPatch != null) {
                        Object patch = sh.itemStackGetComponentsPatch.invokeExact(stack);
                        if (patch != null && patch != sh.dataComponentPatchEmpty
                            && (sh.dataComponentPatchIsEmpty == null
                                || !(boolean) sh.dataComponentPatchIsEmpty.invokeExact(patch))) {
                            metaId = internComponentPatch(patch);
                        }
                    }
                    return new long[] { hash, Integer.toUnsignedLong(metaId), cnt };
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logOnceInfo("AD26_STACK_CODEC_FROM_ERR", "StackCodec.fromStack failed: " + t.getMessage());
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
        try {
            Object level = resolveServerLevel(container.getDim());
            if (level == null) {
                return;
            }
            ServerHandles sh = ensureServerHandles(level);
            if (sh == null || sh.blockPosCtor == null) {
                return;
            }
            Object pos = sh.blockPosCtor.invokeExact(container.getX(), container.getY(), container.getZ());
            if (pos != null && sh.levelUpdateNeighbourForOutputSignal != null
                && sh.levelGetBlockState != null && sh.blockStateGetBlock != null) {
                Object st = sh.levelGetBlockState.invokeExact(level, pos);
                Object blk = st != null ? sh.blockStateGetBlock.invokeExact(st) : null;
                if (blk != null) {
                    sh.levelUpdateNeighbourForOutputSignal.invokeExact(level, pos, blk);
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_PORT_NOTIFY_ERR", "Failed notifying comparator for port update: " + t.getMessage());
        }
    }

    /** Returns the lazily bound {@link VanillaPortBusBridge}, or {@code null} when not yet initialized. */
    public VanillaPortBusBridge vanillaPortBusBridge() {
        return ensurePortBusBridge(resolveGameClassLoader());
    }

    /** Queries the face-filtered vanilla container summary at {@code (dim, x, y, z, face)}. */
    public VanillaPortBusBridge.ContainerSummary queryVanillaPort(int dim, int x, int y, int z, int face) {
        try {
            Object level = resolveServerLevel(dim);
            if (level == null) {
                return VanillaPortBusBridge.ContainerSummary.absent(face, false);
            }
            VanillaPortBusBridge bridge = ensurePortBusBridge(level.getClass().getClassLoader());
            return bridge != null
                ? bridge.queryWorldSummary(level, x, y, z, face)
                : VanillaPortBusBridge.ContainerSummary.absent(face, false);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            reportHookError("queryVanillaPort", t);
            return VanillaPortBusBridge.ContainerSummary.absent(face, false);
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
        boolean applied = ProxyBlockFactory.applyClientRenderLayer(block, defId, HostAbi.MC_26_1_2, sym, use, diag);
        if (applied || ProxyBlockFactory.resolveClientRenderLayer(defId) == ProxyBlockFactory.RENDER_SOLID) {
            appliedRenderLayerDefs.add(Integer.valueOf(defId));
        }
        return applied;
    }

    private void registerEntitiesAndEffects26(
        ClassLoader cl,
        SymbolTable sym,
        List<ProxyEntityFactory.EntityDef> entities,
        List<ProxyEntityFactory.EffectDef> effects
    ) {
        if (!entities.isEmpty()) {
            ProxyEntityFactory.RegisteredEntity[] regEnt =
                ProxyEntityFactory.registerEntitiesModern(HostAbi.MC_26_1_2, sym, cl, entities);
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
                diag.info("AD26_ENTITIES_REGISTERED", "Registered custom entities: count=" + regEnt.length);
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
            ProxyEntityFactory.registerMobEffectsModern(HostAbi.MC_26_1_2, sym, cl, effects);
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
            diag.info("AD26_EFFECTS_REGISTERED",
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
        int added = ProxyEntityFactory.registerNoopClientRenderersModern(HostAbi.MC_26_1_2, sym, use, registered);
        entityRenderersRegistered = true;
        if (added > 0) {
            diag.info("AD26_ENTITY_RENDERERS_REGISTERED", "Registered noop entity renderers: count=" + added);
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
            boolean hasNonSolid = hasNonSolidRegisteredBlock26();
            int applied = ProxyBlockFactory.applyAllClientRenderLayers(
                registeredBlocksByDef, HostAbi.MC_26_1_2, sym, use, diag);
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

    private boolean hasNonSolidRegisteredBlock26() {
        for (Integer defId : registeredBlocksByDef.keySet()) {
            if (defId != null && ProxyBlockFactory.resolveClientRenderLayer(defId.intValue()) != ProxyBlockFactory.RENDER_SOLID) {
                return true;
            }
        }
        return false;
    }

    private void publishVanillaRegistryCatalogIfNeeded(ClassLoader cl) {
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
                VanillaRegistryCatalog.collectFromRegistries(HostAbi.MC_26_1_2, syms, useCl, diag);
            if (entries == null || entries.isEmpty()) {
                return;
            }
            String hex = VanillaRegistryCatalog.encodeHex(VanillaRegistryCatalog.encode(entries));
            int rc = backend.setConfig(0L, VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX, hex);
            if (rc == 0) {
                vanillaCatalogPublished = true;
            } else {
                diag.warn("VCAT_PUBLISH_REJECTED",
                    "AD26 setConfig rejected " + VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX + " rc=" + rc);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.warn("VCAT_PUBLISH_ERR", "AD26 failed publishing vanilla registry catalog: " + t);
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
                ServerHandles sh = serverHandles != null ? serverHandles : ensureServerHandlesForLoader(item.getClass().getClassLoader());
                if (sh != null && sh.itemRegistry != null && sh.registryGetKey != null) {
                    try {
                        Object key = sh.registryGetKey.invokeExact(sh.itemRegistry, item);
                        if (key != null) {
                            String name = key.toString();
                            itemNameByObj.putIfAbsent(item, name);
                            long h = ComponentInternBridge.xxh64(name);
                            itemHashCache.put(item, Long.valueOf(h));
                            itemByHash.putIfAbsent(Long.valueOf(h), item);
                            return name;
                        }
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        reportHookError("portBus.getItemId", t);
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
                long hash = ComponentInternBridge.xxh64(norm);
                Object item = itemByHash.get(Long.valueOf(hash));
                if (item == null) {
                    ServerHandles sh = serverHandles != null ? serverHandles : ensureServerHandlesForLoader(resolveGameClassLoader());
                    if (sh != null) {
                        ensureItemIndex(sh);
                        item = itemByHash.get(Long.valueOf(hash));
                    }
                }
                if (item != null) {
                    itemNameByObj.putIfAbsent(item, norm);
                }
                return item;
            }

            @Override
            public Object createStack(Object item, String itemId, int count, int metaId, byte[] canonicalMcp1) {
                ServerHandles sh = serverHandles != null ? serverHandles : ensureServerHandlesForLoader(
                    item != null ? item.getClass().getClassLoader() : resolveGameClassLoader());
                if (sh == null) {
                    return null;
                }
                String norm = VanillaPortBusBridge.normalizeItemId(itemId);
                if (norm.isEmpty()) {
                    return null;
                }
                try {
                    return buildItemStack(sh, ComponentInternBridge.xxh64(norm), count, metaId);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    reportHookError("portBus.createStack", t);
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
                ServerHandles sh = serverHandles != null ? serverHandles : ensureServerHandlesForLoader(stack.getClass().getClassLoader());
                if (sh == null || sh.itemStackGetComponentsPatch == null) {
                    return invalidComponentBytes();
                }
                try {
                    Object patch = sh.itemStackGetComponentsPatch.invokeExact(stack);
                    if (patch == null || patch == sh.dataComponentPatchEmpty) {
                        return null;
                    }
                    if (sh.dataComponentPatchIsEmpty != null
                        && (boolean) sh.dataComponentPatchIsEmpty.invokeExact(patch)) {
                        return null;
                    }
                    byte[] canonical = encodeComponentPatchReadOnly(patch);
                    return (canonical != null && canonical.length > ComponentInternBridge.PATCH_HEADER_BYTES)
                        ? canonical
                        : invalidComponentBytes();
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    reportHookError("portBus.encodeComponents", t);
                    return invalidComponentBytes();
                }
            }

            @Override
            public Object decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
                ServerHandles sh = serverHandles != null ? serverHandles : ensureServerHandlesForLoader(resolveGameClassLoader());
                if (sh == null) {
                    return null;
                }
                try {
                    return buildItemStack(sh, itemHash, count, metaId);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    reportHookError("portBus.decodeStack", t);
                    return null;
                }
            }

            @Override
            public void onInterned(ComponentInternBridge bridge, Object stack, int metaId, long clearEpoch) {
                if (bridge != runtime.componentBridge() || stack == null) {
                    return;
                }
                ServerHandles sh = serverHandles != null ? serverHandles : ensureServerHandlesForLoader(stack.getClass().getClassLoader());
                if (sh == null || sh.itemStackGetComponentsPatch == null) {
                    return;
                }
                try {
                    Object patch = sh.itemStackGetComponentsPatch.invokeExact(stack);
                    if (patch == null || patch == sh.dataComponentPatchEmpty) {
                        return;
                    }
                    if (sh.dataComponentPatchIsEmpty != null
                        && (boolean) sh.dataComponentPatchIsEmpty.invokeExact(patch)) {
                        return;
                    }
                    cacheHostPatch(metaId, patch, clearEpoch);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    reportHookError("portBus.onInterned", t);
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
                HostAbi.MC_26_1_2, syms, useCl, portBusItemResolver,
                runtime.componentBridge(), portBusStackSerializer, diag);
            created.setDeltaListener(portBusDeltaListener26);
            portBusBridge = created;
            portBusBridgeLoader = useCl;
            return created;
        }
    }

    private boolean handleCmdStorageTransfer(int flags, byte[] payload, int offset, int length) throws Throwable {
        VanillaPortBusBridge.StorageTransferRequest req =
            VanillaPortBusBridge.StorageTransferRequest.decode(payload, offset, length, flags);
        if (req == null) {
            diag.warn("AD26_CMD_STORAGE_SHORT",
                "CMD_STORAGE_TRANSFER length=" + length + " < " + VanillaPortBusBridge.CMD_STORAGE_TRANSFER_HEADER_BYTES);
            return true;
        }
        Object level = resolveServerLevel(req.dim);
        if (level == null) {
            diag.warn("AD26_CMD_STORAGE_NODIM", "CMD_STORAGE_TRANSFER unknown dim=" + req.dim);
            lastStorageTransferMoved = 0L;
            return true;
        }
        VanillaPortBusBridge bridge = ensurePortBusBridge(level.getClass().getClassLoader());
        VanillaPortBusBridge.TransferResult res =
            bridge != null ? bridge.executeStorageTransfer(level, req) : null;
        lastStorageTransferMoved = res != null ? res.signedDelta(req.delta >= 0L) : 0L;
        if (!req.simulate && bridge != null) {
            reconcileVanillaPortAfterTransfer26(bridge, level, req, res);
        }
        return true;
    }

    private Object resolveContainerAt(ServerHandles sh, Object level, int x, int y, int z) throws Throwable {
        if (sh == null || level == null || sh.blockPosCtor == null) {
            return null;
        }
        Object pos = sh.blockPosCtor.invokeExact(x, y, z);
        if (pos == null) {
            return null;
        }
        if (sh.hopperGetContainerAt != null) {
            Object cont = sh.hopperGetContainerAt.invokeExact(level, pos);
            if (cont != null) {
                return cont;
            }
        }
        if (sh.levelGetBlockEntity != null && sh.clsContainer != null) {
            Object be = sh.levelGetBlockEntity.invokeExact(level, pos);
            if (be != null && sh.clsContainer.isInstance(be)) {
                return be;
            }
        }
        return null;
    }

    private boolean handleCmdPortMirrorSync(int flags, byte[] payload, int offset, int length) throws Throwable {
        if (payload == null || length < HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES) {
            diag.warn("AD26_CMD_PORT_SHORT", "CMD_PORT_MIRROR_SYNC length=" + length);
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
            diag.warn("AD26_CMD_PORT_BAD", "Invalid CMD_PORT_MIRROR_SYNC face=" + face + " slots=" + slotCount);
            return true;
        }
        if (slotCount == 0 && (flags & HostCoreRuntime.PORT_SYNC_FLAG_REMOVE) != 0) {
            runtime.portStore().removePort(dim, x, y, z, face);
            return true;
        }
        registerModAnchorAndProbeNeighbors26(dim, x, y, z);
        PortMirrorContainer updated = runtime.portStore().syncPortFromLe(
            dim, x, y, z, face, 0, payload, offset + HostCoreRuntime.CMD_PORT_MIRROR_HEADER_BYTES, slotCount);
        if (updated != null) {
            applyPortMirrorToContainer(updated);
            notifyPortBlockUpdated(updated);
        }
        return true;
    }

    private void applyPortMirrorToContainer(PortMirrorContainer port) throws Throwable {
        Object level = resolveServerLevel(port.getDim());
        if (level == null) {
            return;
        }
        ServerHandles sh = ensureServerHandles(level);
        if (sh == null || sh.contGetSize == null || sh.contSetItem == null) {
            return;
        }
        Object cont = resolveContainerAt(sh, level, port.getX(), port.getY(), port.getZ());
        if (cont == null || ProxyBlockFactory.unwrapPortContainer(cont) != null) {
            return;
        }
        int size = (int) sh.contGetSize.invokeExact(cont);
        PortMirrorContainer.Slot[] slots = port.copySlots();
        boolean changed = false;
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
                ? sh.itemStackEmpty
                : buildItemStack(sh, s.resourceHash, (int) Math.min(Integer.MAX_VALUE, s.amount), s.metaId);
            if (stack != null) {
                sh.contSetItem.invokeExact(cont, idx, stack);
                changed = true;
            }
        }
        if (changed && sh.contSetChanged != null) {
            sh.contSetChanged.invokeExact(cont);
        }
    }

    // -------------------------------------------------------------------------
    // ChunkIngestBridge live chunk & section streaming
    // -------------------------------------------------------------------------

    private OffHeapRegion ensureChunkIngestRing() {
        if (runtime.isShutdown()) {
            return null;
        }
        OffHeapRegion ring = runtime.chunkIngestRing();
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

    private void ingestDirtySection(Object levelRenderer, int sx, int sy, int sz, boolean notifyVessel) {
        boolean vesselNotified = false;
        try {
            Object level = null;
            ClientHandles ch = clientHandles;
            if (levelRenderer != null && ch != null && ch.lrLevel != null) {
                level = ch.lrLevel.invokeExact(levelRenderer);
            }
            Object mc = minecraftInstance;
            if (level == null && mc != null && ch != null && ch.mcLevel != null) {
                level = ch.mcLevel.invokeExact(mc);
            }
            if (level == null) {
                return;
            }
            ServerHandles sh = ensureServerHandles(level);
            int dim = (sh != null)
                ? resolveDimensionId(sh, level)
                : runtime.hostFrame().getInt(HostAbi.HF_DIMENSION_ID);
            if (notifyVessel) {
                runtime.onSectionDirty(dim, sx, sy, sz);
                vesselNotified = true;
            }
            if (sh == null || sh.chunkGetSections == null) {
                return;
            }
            Object chunk = getChunkNow(sh, level, sx, sz);
            if (chunk == null) {
                return;
            }
            Object sectionsObj = sh.chunkGetSections.invokeExact(chunk);
            if (!(sectionsObj instanceof Object[])) {
                return;
            }
            Object[] sections = (Object[]) sectionsObj;
            int minSection = readMinSection(sh, chunk, level);
            int idx = sy - minSection;
            if (idx < 0 || idx >= sections.length) {
                return;
            }
            Object section = sections[idx];
            if (section == null) {
                emitUnloadSection(dim, sx, sy, sz);
                return;
            }
            Object lightEngine = sh.levelGetLightEngine != null ? sh.levelGetLightEngine.invokeExact(level) : null;
            Object skyListener = (lightEngine != null && sh.lightEngineGetLayerListener != null && sh.lightLayerSky != null)
                ? sh.lightEngineGetLayerListener.invokeExact(lightEngine, sh.lightLayerSky) : null;
            Object blkListener = (lightEngine != null && sh.lightEngineGetLayerListener != null && sh.lightLayerBlock != null)
                ? sh.lightEngineGetLayerListener.invokeExact(lightEngine, sh.lightLayerBlock) : null;
            ingestSection(sh, dim, sx, sy, sz, section, skyListener, blkListener, true);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_INGEST_DIRTY_ERR", "ingestDirtySection failed: " + t.getMessage());
        } finally {
            if (notifyVessel && !vesselNotified) {
                OffHeapRegion frame = runtime.hostFrame();
                runtime.onSectionDirty(frame != null ? frame.getInt(HostAbi.HF_DIMENSION_ID) : 0, sx, sy, sz);
            }
        }
    }

    private void ingestChunk(ServerHandles sh, Object level, Object chunk, int dim, int cx, int cz) {
        if (sh == null || level == null || chunk == null || sh.chunkGetSections == null) {
            return;
        }
        try {
            if ((sh.clsChunkPos != null && sh.clsChunkPos.isInstance(chunk))
                || (sh.clsChunkAccess != null && !sh.clsChunkAccess.isInstance(chunk))) {
                chunk = getChunkNow(sh, level, cx, cz);
                if (chunk == null) {
                    return;
                }
            }
            Object sectionsObj = sh.chunkGetSections.invokeExact(chunk);
            if (!(sectionsObj instanceof Object[])) {
                return;
            }
            Object[] sections = (Object[]) sectionsObj;
            int minSection = readMinSection(sh, chunk, level);
            Object lightEngine = sh.levelGetLightEngine != null ? sh.levelGetLightEngine.invokeExact(level) : null;
            Object skyListener = (lightEngine != null && sh.lightEngineGetLayerListener != null && sh.lightLayerSky != null)
                ? sh.lightEngineGetLayerListener.invokeExact(lightEngine, sh.lightLayerSky) : null;
            Object blkListener = (lightEngine != null && sh.lightEngineGetLayerListener != null && sh.lightLayerBlock != null)
                ? sh.lightEngineGetLayerListener.invokeExact(lightEngine, sh.lightLayerBlock) : null;
            for (int i = 0; i < sections.length; i++) {
                Object section = sections[i];
                if (section != null) {
                    ingestSection(sh, dim, cx, minSection + i, cz, section, skyListener, blkListener, false);
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo("AD26_INGEST_CHUNK_ERR", "ingestChunk failed: " + t.getMessage());
        }
    }

    private Object getChunkNow(ServerHandles sh, Object level, int cx, int cz) throws Throwable {
        if (sh.levelGetChunkSource != null && sh.chunkSourceGetChunkNow != null) {
            Object cs = sh.levelGetChunkSource.invokeExact(level);
            if (cs != null) {
                return sh.chunkSourceGetChunkNow.invokeExact(cs, cx, cz);
            }
        }
        return null;
    }

    private int readMinSection(ServerHandles sh, Object chunk, Object level) throws Throwable {
        if (sh.chunkGetMinSectionY != null) {
            return (int) sh.chunkGetMinSectionY.invokeExact(chunk);
        }
        if (sh.chunkGetMinY != null) {
            return ((int) sh.chunkGetMinY.invokeExact(chunk)) >> 4;
        }
        if (sh.levelGetMinY != null && level != null) {
            return ((int) sh.levelGetMinY.invokeExact(level)) >> 4;
        }
        return -4;
    }

    private int blockStateToGlobalId(ServerHandles sh, Object state) throws Throwable {
        if (state == null || sh.blockStateRegistry == null || sh.idMapGetId == null) {
            return 0;
        }
        int id = (int) sh.idMapGetId.invokeExact(sh.blockStateRegistry, state);
        return (id > 0 && id <= ChunkIngestBridge.MAX_U16) ? id : 0;
    }

    private byte[] readDataLayer(ServerHandles sh, Object listener, Object sectionPos, int[] outFill) throws Throwable {
        outFill[0] = 0;
        if (listener == null || sectionPos == null || sh.layerLightGetDataLayerData == null) {
            return null;
        }
        Object layer = sh.layerLightGetDataLayerData.invokeExact(listener, sectionPos);
        if (layer == null) {
            return null;
        }
        if (sh.dataLayerIsEmpty != null && (boolean) sh.dataLayerIsEmpty.invokeExact(layer)) {
            return null;
        }
        if (sh.dataLayerIsHomogenous != null && (boolean) sh.dataLayerIsHomogenous.invokeExact(layer)) {
            if (sh.dataLayerDefaultValue != null) {
                outFill[0] = ((int) sh.dataLayerDefaultValue.invokeExact(layer)) & 0xF;
            } else if (sh.dataLayerGet != null) {
                outFill[0] = ((int) sh.dataLayerGet.invokeExact(layer, 0, 0, 0)) & 0xF;
            }
            return null;
        }
        byte[] raw = sh.dataLayerData != null
            ? (byte[]) sh.dataLayerData.invokeExact(layer)
            : (sh.dataLayerGetData != null ? (byte[]) sh.dataLayerGetData.invokeExact(layer) : null);
        if (raw != null && raw.length == ChunkIngestBridge.LIGHT_ARRAY_BYTES) {
            return raw;
        }
        return null;
    }

    private void ingestSection(
        ServerHandles sh, int dim, int sx, int sy, int sz, Object section,
        Object skyListener, Object blkListener, boolean playerEdit
    ) throws Throwable {
        OffHeapRegion ring = ensureChunkIngestRing();
        if (ring == null) {
            return;
        }
        Object sectionPos = ((skyListener != null || blkListener != null) && sh.sectionPosOf3 != null)
            ? sh.sectionPosOf3.invokeExact(sx, sy, sz) : null;
        int gen = chunkIngestGen.incrementAndGet();
        synchronized (chunkIngestLock) {
            byte[] skyArr = readDataLayer(sh, skyListener, sectionPos, lightFillScratch);
            int skyFill = lightFillScratch[0];
            byte[] blkArr = readDataLayer(sh, blkListener, sectionPos, lightFillScratch);
            int blkFill = lightFillScratch[0];

            if (sh.sectionHasOnlyAir != null && (boolean) sh.sectionHasOnlyAir.invokeExact(section)) {
                if (ChunkIngestBridge.writeUniform(ring, dim, sx, sy, sz, gen, playerEdit, 0,
                    skyFill, blkFill, skyArr, blkArr, null)) {
                    chunkSectionsIngested++;
                }
                recordUniformOpacity26Locked(dim, sx, sy, sz, 0);
                return;
            }
            if (sh.sectionGetStates == null || sh.pcData == null || sh.pcDataStorage == null || sh.pcDataPalette == null
                || sh.bitStorageGetBits == null || sh.bitStorageGetRaw == null) {
                return;
            }
            Object states = sh.sectionGetStates.invokeExact(section);
            if (states == null) {
                return;
            }
            Object data = sh.pcData.invokeExact(states);
            if (data == null) {
                return;
            }
            Object storage = sh.pcDataStorage.invokeExact(data);
            Object palette = sh.pcDataPalette.invokeExact(data);
            if (storage == null || palette == null) {
                return;
            }
            int bpe = (int) sh.bitStorageGetBits.invokeExact(storage);
            long[] rawLongs = (long[]) sh.bitStorageGetRaw.invokeExact(storage);
            if (bpe == 0 || (sh.clsSingleValuePalette != null && sh.clsSingleValuePalette.isInstance(palette))) {
                Object val = null;
                if (sh.paletteValueFor != null) {
                    val = sh.paletteValueFor.invokeExact(palette, 0);
                } else if (sh.singlePaletteValue != null) {
                    val = sh.singlePaletteValue.invokeExact(palette);
                }
                int gid = blockStateToGlobalId(sh, val);
                if (ChunkIngestBridge.writeUniform(ring, dim, sx, sy, sz, gen, playerEdit, gid,
                    skyFill, blkFill, skyArr, blkArr, null)) {
                    chunkSectionsIngested++;
                }
                recordUniformOpacity26Locked(dim, sx, sy, sz, gid);
                return;
            }
            if (bpe < 1 || bpe > ChunkIngestBridge.MAX_DIRECT_BPE) {
                logOnceInfo("AD26_INGEST_BAD_BPE", "Unsupported PalettedContainer bpe=" + bpe);
                return;
            }
            int expectedLongs = ChunkIngestBridge.requiredLongCount(bpe);
            if (rawLongs == null || rawLongs.length != expectedLongs) {
                logOnceInfo("AD26_INGEST_BAD_LONGS",
                    "BitStorage long[] length mismatch: bpe=" + bpe + " expected=" + expectedLongs
                        + " got=" + (rawLongs != null ? rawLongs.length : -1));
                return;
            }
            int flags = ChunkIngestBridge.packFlags(
                playerEdit, skyArr != null, blkArr != null, skyFill, blkFill, false);
            if (bpe <= ChunkIngestBridge.MAX_INDIRECT_BPE
                && (sh.clsGlobalPalette == null || !sh.clsGlobalPalette.isInstance(palette))) {
                int palSize = readPaletteIntoScratch(sh, palette, bpe);
                if (palSize <= 0) {
                    if (ChunkIngestBridge.writeUniform(ring, dim, sx, sy, sz, gen, playerEdit, 0,
                        skyFill, blkFill, skyArr, blkArr, null)) {
                        chunkSectionsIngested++;
                    }
                    recordUniformOpacity26Locked(dim, sx, sy, sz, 0);
                    return;
                }
                if (ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, bpe, flags,
                    dim, sx, sy, sz, gen, paletteScratch, palSize, rawLongs, expectedLongs, skyArr, blkArr, null)) {
                    chunkSectionsIngested++;
                }
                recordSectionOpacity26Locked(dim, sx, sy, sz, ChunkIngestBridge.OP_INDIRECT_PALETTED, bpe,
                    paletteScratch, palSize, rawLongs, expectedLongs);
            } else if (bpe >= ChunkIngestBridge.MIN_DIRECT_BPE) {
                if (ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, bpe, flags,
                    dim, sx, sy, sz, gen, null, 0, rawLongs, expectedLongs, skyArr, blkArr, null)) {
                    chunkSectionsIngested++;
                }
                recordSectionOpacity26Locked(dim, sx, sy, sz, ChunkIngestBridge.OP_DIRECT_GLOBAL, bpe,
                    null, 0, rawLongs, expectedLongs);
            }
        }
    }

    private void recordUniformOpacity26Locked(int dim, int sx, int sy, int sz, int stateId) {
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

    private void recordSectionOpacity26Locked(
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

    private int readPaletteIntoScratch(ServerHandles sh, Object palette, int bpe) throws Throwable {
        int maxEntries = Math.min(ChunkIngestBridge.MAX_INDIRECT_PALETTE_LEN, 1 << bpe);
        if (sh.clsLinearPalette != null && sh.clsLinearPalette.isInstance(palette)
            && sh.linearPaletteValues != null && sh.linearPaletteSize != null) {
            int size = Math.min(maxEntries, Math.max(0, (int) sh.linearPaletteSize.invokeExact(palette)));
            Object valsObj = sh.linearPaletteValues.invokeExact(palette);
            if (valsObj instanceof Object[]) {
                Object[] vals = (Object[]) valsObj;
                int n = Math.min(size, vals.length);
                for (int i = 0; i < n; i++) {
                    paletteScratch[i] = (short) blockStateToGlobalId(sh, vals[i]);
                }
                return n;
            }
        }
        if (sh.paletteGetSize != null && sh.paletteValueFor != null) {
            int size = Math.min(maxEntries, Math.max(0, (int) sh.paletteGetSize.invokeExact(palette)));
            for (int i = 0; i < size; i++) {
                paletteScratch[i] = (short) blockStateToGlobalId(sh, sh.paletteValueFor.invokeExact(palette, i));
            }
            return size;
        }
        if (sh.clsHashMapPalette != null && sh.clsHashMapPalette.isInstance(palette)
            && sh.hashMapPaletteEntries != null) {
            Object listObj = sh.hashMapPaletteEntries.invokeExact(palette);
            if (listObj instanceof List<?>) {
                List<?> list = (List<?>) listObj;
                int n = Math.min(maxEntries, list.size());
                for (int i = 0; i < n; i++) {
                    paletteScratch[i] = (short) blockStateToGlobalId(sh, list.get(i));
                }
                return n;
            }
        }
        return 0;
    }

    // -------------------------------------------------------------------------
    // CMD_SOUND client dispatch
    // -------------------------------------------------------------------------

    private void ensureSoundIndex(ServerHandles sh) {
        if (soundIndexBuilt || sh == null || sh.soundEventRegistry == null || sh.registryGetKey == null) {
            return;
        }
        if (!(sh.soundEventRegistry instanceof Iterable<?>)) {
            return;
        }
        synchronized (soundEventsByHash) {
            if (soundIndexBuilt) {
                return;
            }
            for (Object ev : (Iterable<?>) sh.soundEventRegistry) {
                if (ev == null) {
                    continue;
                }
                try {
                    Object key = sh.registryGetKey.invokeExact(sh.soundEventRegistry, ev);
                    if (key != null) {
                        soundEventsByHash.putIfAbsent(Long.valueOf(Xxh64.hash(key.toString())), ev);
                    }
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logOnceInfo("AD26_SOUND_INDEX_ERR", "Failed reading sound registry key: " + t.getMessage());
                }
            }
            soundIndexBuilt = true;
        }
    }

    private final class AdapterSoundPlayer implements SoundCommandQueue.SoundPlayer {
        @Override
        public void play(SoundCommandQueue.SoundCommand cmd) {
            if (cmd == null) {
                return;
            }
            Object mc = minecraftInstance;
            ClientHandles ch = clientHandles;
            try {
                Object sm = (mc != null && ch != null && ch.mcGetSoundManager != null)
                    ? ch.mcGetSoundManager.invokeExact(mc) : null;
                if (cmd.stop) {
                    if (cmd.isStopAll()) {
                        activeSoundVoices.clear();
                        if (sm != null && ch.soundMgrStopAll != null) {
                            ch.soundMgrStopAll.invokeExact(sm);
                        }
                    } else {
                        Object prev = activeSoundVoices.remove(Long.valueOf(cmd.voiceId));
                        if (prev != null && prev != Boolean.TRUE && sm != null && ch.soundMgrStopInstance != null) {
                            ch.soundMgrStopInstance.invokeExact(sm, prev);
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
                ServerHandles sh = serverHandles;
                Object soundEvent = null;
                if (sh != null && cmd.soundHash != 0L) {
                    ensureSoundIndex(sh);
                    soundEvent = soundEventsByHash.get(Long.valueOf(cmd.soundHash));
                }
                Object instance = null;
                if (sm != null && ch.soundMgrPlay != null && soundEvent != null) {
                    if (cmd.relative && !cmd.loop && ch.simpleSoundForUi != null) {
                        instance = ch.simpleSoundForUi.invokeExact(soundEvent, cmd.pitch, cmd.volume);
                    } else if (ch.randomCreateThreadSafe != null && ch.soundSourceValues != null
                        && ch.soundSourceValues.length > 0) {
                        Object rnd = ch.randomCreateThreadSafe.invokeExact();
                        int cat = Math.max(0, Math.min(ch.soundSourceValues.length - 1, cmd.category));
                        Object src = ch.soundSourceValues[cat];
                        if (cmd.loop && ch.simpleSoundCtorFull != null && ch.soundEventLocation != null) {
                            Object loc = ch.soundEventLocation.invokeExact(soundEvent);
                            Object att = cmd.relative ? ch.attenuationNone : ch.attenuationLinear;
                            if (loc != null && att != null) {
                                instance = ch.simpleSoundCtorFull.invokeExact(
                                    loc, src, cmd.volume, cmd.pitch, rnd,
                                    true, 0, att, (double) cmd.x, (double) cmd.y, (double) cmd.z, cmd.relative);
                            }
                        } else if (ch.simpleSoundCtorPos != null) {
                            instance = ch.simpleSoundCtorPos.invokeExact(
                                soundEvent, src, cmd.volume, cmd.pitch, rnd,
                                (double) cmd.x, (double) cmd.y, (double) cmd.z);
                        }
                    }
                    if (instance != null) {
                        Object ignored = ch.soundMgrPlay.invokeExact(sm, instance);
                        if (ignored == null && cmd.loop) {
                            logOnceInfo("AD26_SOUND_PLAY_NULL", "SoundManager.play returned null for looping sound");
                        }
                    }
                } else if (soundEvent == null && cmd.soundHash != 0L && sm != null) {
                    logOnceInfo("AD26_SOUND_UNMAPPED",
                        "No SoundEvent registered for hash=0x" + Long.toHexString(cmd.soundHash));
                }
                if (cmd.voiceId != 0L && cmd.loop) {
                    if (!activeSoundVoices.containsKey(Long.valueOf(cmd.voiceId))
                        && activeSoundVoices.size() >= MAX_SOUND_VOICES) {
                        Long oldest = activeSoundVoices.keySet().iterator().next();
                        Object evicted = activeSoundVoices.remove(oldest);
                        if (evicted != null && evicted != Boolean.TRUE && sm != null && ch.soundMgrStopInstance != null) {
                            ch.soundMgrStopInstance.invokeExact(sm, evicted);
                        }
                    }
                    activeSoundVoices.put(Long.valueOf(cmd.voiceId), instance != null ? instance : Boolean.TRUE);
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logOnceInfo("AD26_SOUND_PLAY_ERR", "Sound playback failed: " + t.getMessage());
            }
        }
    }

    // -------------------------------------------------------------------------
    // MCNT v1 block table decoder (matches ClotContentReader / MCNT stride 48)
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

    // -------------------------------------------------------------------------
    // Fallback redirect callers when no adapter is installed
    // -------------------------------------------------------------------------

    private static final class FallbackRedirects {
        final ClassLoader loader;
        final MethodHandle camGetFov;
        final MethodHandle projSetupPerspective;
        final MethodHandle spgmUseItemOn;

        FallbackRedirects(ClassLoader loader) {
            this.loader = loader;
            SymbolTable sym = SymbolTable.identity(HostAbi.MC_26_1_2);
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            HostDiagRing scratch = new HostDiagRing(16, 1000L);
            this.camGetFov = bindMethod(
                sym, loader, pub, scratch, Mc26PatchPlan.CLS_CAMERA, "getFov", "()F", false, MT_F_O, false);
            this.projSetupPerspective = bindMethod(
                sym, loader, pub, scratch, Mc26PatchPlan.CLS_PROJECTION, "setupPerspective", "(FFFFF)V",
                false, MT_V_OFFFFF, false);
            this.spgmUseItemOn = bindMethod(
                sym, loader, pub, scratch, Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE, "useItemOn",
                Mc26PatchPlan.DESC_USE_ITEM_ON, false, MT_O_OOOOOO, false);
        }
    }

    private static FallbackRedirects getFallbacks(Object target) {
        if (target == null) {
            return null;
        }
        ClassLoader cl = target.getClass().getClassLoader();
        FallbackRedirects cur = fallbackRedirects;
        if (cur != null && cur.loader == cl) {
            return cur;
        }
        synchronized (MinecraftAdapter26.class) {
            cur = fallbackRedirects;
            if (cur != null && cur.loader == cl) {
                return cur;
            }
            FallbackRedirects created = new FallbackRedirects(cl);
            fallbackRedirects = created;
            return created;
        }
    }

    private static float invokeFallbackGetFov(Object camera) {
        FallbackRedirects fb = getFallbacks(camera);
        if (fb != null && fb.camGetFov != null) {
            try {
                return (float) fb.camGetFov.invokeExact(camera);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                System.err.println("[Marrow] Fallback Camera.getFov failed: " + t);
            }
        }
        return RenderFrameSync.DEFAULT_FOV_DEG;
    }

    private static void invokeFallbackSetupPerspective(
        Object projection, float zNear, float zFar, float fov, float width, float height
    ) {
        FallbackRedirects fb = getFallbacks(projection);
        if (fb != null && fb.projSetupPerspective != null) {
            try {
                fb.projSetupPerspective.invokeExact(projection, zNear, zFar, fov, width, height);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                System.err.println("[Marrow] Fallback Projection.setupPerspective failed: " + t);
            }
        }
    }

    private static Object invokeFallbackUseItemOn(
        Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
    ) {
        FallbackRedirects fb = getFallbacks(gameMode);
        if (fb != null && fb.spgmUseItemOn != null) {
            try {
                return fb.spgmUseItemOn.invokeExact(gameMode, player, level, stack, hand, hitResult);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                System.err.println("[Marrow] Fallback ServerPlayerGameMode.useItemOn failed: " + t);
            }
        }
        throw new IllegalStateException("ServerPlayerGameMode.useItemOn fallback unavailable");
    }

    // -------------------------------------------------------------------------
    // Pure Java 8 math and utility helpers
    // -------------------------------------------------------------------------

    private static boolean containsId(long[] arr, int count, long target) {
        for (int i = 0; i < count; i++) {
            if (arr[i] == target) {
                return true;
            }
        }
        return false;
    }

    private static String trimTrailingNuls(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '\0') {
            end--;
        }
        return end == s.length() ? s : s.substring(0, end);
    }

    private static String normalizeId(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        return raw.indexOf(':') < 0 ? ("minecraft:" + raw) : raw;
    }

    private static void writeMatrixToRegion(OffHeapRegion region, long baseOffset, float[] m) {
        for (int i = 0; i < 16; i++) {
            region.putFloat(baseOffset + (long) i * 4L, m[i]);
        }
    }

    /** Column-major 4x4 matrix multiplication: {@code dst = a * b} (all length 16, {@code dst} distinct from inputs). */
    public static void multiplyMat4(float[] a, float[] b, float[] dst) {
        for (int col = 0; col < 4; col++) {
            int c4 = col << 2;
            float b0 = b[c4];
            float b1 = b[c4 + 1];
            float b2 = b[c4 + 2];
            float b3 = b[c4 + 3];
            dst[c4] = a[0] * b0 + a[4] * b1 + a[8] * b2 + a[12] * b3;
            dst[c4 + 1] = a[1] * b0 + a[5] * b1 + a[9] * b2 + a[13] * b3;
            dst[c4 + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3;
            dst[c4 + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3;
        }
    }

    /** Zero-allocation column-major 4x4 matrix inverse. Returns {@code false} when singular. */
    public static boolean invertMat4(float[] m, float[] inv) {
        float s0 = m[0] * m[5] - m[4] * m[1];
        float s1 = m[0] * m[6] - m[4] * m[2];
        float s2 = m[0] * m[7] - m[4] * m[3];
        float s3 = m[1] * m[6] - m[5] * m[2];
        float s4 = m[1] * m[7] - m[5] * m[3];
        float s5 = m[2] * m[7] - m[6] * m[3];

        float c5 = m[10] * m[15] - m[14] * m[11];
        float c4 = m[9] * m[15] - m[13] * m[11];
        float c3 = m[9] * m[14] - m[13] * m[10];
        float c2 = m[8] * m[15] - m[12] * m[11];
        float c1 = m[8] * m[14] - m[12] * m[10];
        float c0 = m[8] * m[13] - m[12] * m[9];

        float det = s0 * c5 - s1 * c4 + s2 * c3 + s3 * c2 - s4 * c1 + s5 * c0;
        if (!Float.isFinite(det) || Math.abs(det) < 1.0e-20f) {
            return false;
        }
        float id = 1.0f / det;
        inv[0] = (m[5] * c5 - m[6] * c4 + m[7] * c3) * id;
        inv[1] = (-m[1] * c5 + m[2] * c4 - m[3] * c3) * id;
        inv[2] = (m[13] * s5 - m[14] * s4 + m[15] * s3) * id;
        inv[3] = (-m[9] * s5 + m[10] * s4 - m[11] * s3) * id;

        inv[4] = (-m[4] * c5 + m[6] * c2 - m[7] * c1) * id;
        inv[5] = (m[0] * c5 - m[2] * c2 + m[3] * c1) * id;
        inv[6] = (-m[12] * s5 + m[14] * s2 - m[15] * s1) * id;
        inv[7] = (m[8] * s5 - m[10] * s2 + m[11] * s1) * id;

        inv[8] = (m[4] * c4 - m[5] * c2 + m[7] * c0) * id;
        inv[9] = (-m[0] * c4 + m[1] * c2 - m[3] * c0) * id;
        inv[10] = (m[12] * s4 - m[13] * s2 + m[15] * s0) * id;
        inv[11] = (-m[8] * s4 + m[9] * s2 - m[11] * s0) * id;

        inv[12] = (-m[4] * c3 + m[5] * c1 - m[6] * c0) * id;
        inv[13] = (m[0] * c3 - m[1] * c1 + m[2] * c0) * id;
        inv[14] = (-m[12] * s3 + m[13] * s1 - m[14] * s0) * id;
        inv[15] = (m[8] * s3 - m[9] * s1 + m[10] * s0) * id;
        return true;
    }

    // -------------------------------------------------------------------------
    // SymbolTable init-time MethodHandle binding helpers
    // -------------------------------------------------------------------------

    private static Method resolvePrivateLookupIn() {
        try {
            return MethodHandles.class.getMethod("privateLookupIn", Class.class, MethodHandles.Lookup.class);
        } catch (NoSuchMethodException e) {
            // Running on Java 8; publicLookup handles public 26.1.2 members and stubs.
            return null;
        }
    }

    private static MethodHandles.Lookup privateLookupFor(
        SymbolTable sym, ClassLoader loader, String mojangInternal, HostDiagRing diag
    ) {
        if (PRIVATE_LOOKUP_IN == null) {
            return MethodHandles.publicLookup();
        }
        String mapped = sym.findClass(mojangInternal);
        if (mapped == null) {
            mapped = mojangInternal;
        }
        try {
            Class<?> target = Class.forName(mapped.replace('/', '.'), false, loader);
            return (MethodHandles.Lookup) PRIVATE_LOOKUP_IN.invoke(null, target, CALLER_LOOKUP);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.info("AD26_PRIVATE_LOOKUP_MISS", "privateLookupIn unavailable for " + mapped + ": " + t.getMessage());
            return MethodHandles.publicLookup();
        }
    }

    private static MethodHandle bindPublicCtorOpt(
        MethodHandles.Lookup pub, HostDiagRing diag, Class<?> ownerCls, MethodType ctorType, MethodType adapted
    ) {
        try {
            return pub.findConstructor(ownerCls, ctorType).asType(adapted);
        } catch (ReflectiveOperationException | IllegalArgumentException | LinkageError e) {
            diag.info("AD26_BIND_MISS", "Optional constructor " + ownerCls.getName() + ctorType + ": " + e.getMessage());
            return null;
        }
    }

    private static MethodHandle unreflectDeclaredFieldGetterOpt(Class<?> cls, String name, MethodType adapted) {
        if (cls == null || name == null) {
            return null;
        }
        try {
            for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    if (!Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        return CALLER_LOOKUP.unreflectGetter(f).asType(adapted);
                    }
                } catch (NoSuchFieldException ignored) {
                    // Continue scanning superclass chain.
                }
            }
        } catch (ReflectiveOperationException | IllegalArgumentException | LinkageError | SecurityException ignored) {
            // Optional binding: fail closed.
        }
        return null;
    }

    private static MethodHandle unreflectDeclaredNoArgMethodOpt(Class<?> cls, String name, MethodType adapted) {
        if (cls == null || name == null) {
            return null;
        }
        try {
            for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
                try {
                    Method m = c.getDeclaredMethod(name);
                    if (!Modifier.isStatic(m.getModifiers())) {
                        m.setAccessible(true);
                        return CALLER_LOOKUP.unreflect(m).asType(adapted);
                    }
                } catch (NoSuchMethodException ignored) {
                    // Continue scanning superclass chain.
                }
            }
        } catch (ReflectiveOperationException | IllegalArgumentException | LinkageError | SecurityException ignored) {
            // Optional binding: fail closed.
        }
        return null;
    }

    private static Class<?> loadClassOpt(SymbolTable sym, ClassLoader loader, String mojangInternal, HostDiagRing diag) {
        String mapped = sym.findClass(mojangInternal);
        if (mapped == null) {
            mapped = mojangInternal;
        }
        try {
            return Class.forName(mapped.replace('/', '.'), false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            diag.info("AD26_CLASS_MISS", "Optional class absent: " + mapped + " (" + e.getClass().getSimpleName() + ")");
            return null;
        }
    }

    private static MethodHandle bindMethod(
        SymbolTable sym,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        String desc,
        boolean isStatic,
        MethodType adapted,
        boolean required
    ) {
        try {
            MethodHandle mh = sym.bindMethod(loader, lookup, owner, name, desc, isStatic);
            return mh.asType(adapted);
        } catch (RuntimeException e) {
            if (required) {
                diag.error("AD26_BIND_FAIL", "Required method " + owner + "." + name + desc + ": " + e.getMessage());
            } else {
                diag.info("AD26_BIND_MISS", "Optional method " + owner + "." + name + desc + ": " + e.getMessage());
            }
            return null;
        }
    }

    private static MethodHandle bindMethodPriv(
        SymbolTable sym,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        String desc,
        boolean isStatic,
        MethodType adapted
    ) {
        MethodHandle mh = bindMethod(sym, loader, lookup, diag, owner, name, desc, isStatic, adapted, false);
        if (mh != null) {
            return mh;
        }
        String obfOwner = sym.findClass(owner);
        SymbolTable.Entry entry = sym.findMethod(owner, name, desc);
        if (obfOwner == null || entry == null) {
            return null;
        }
        String obfDesc = (entry.desc() != null && !entry.desc().isEmpty()) ? entry.desc() : desc;
        try {
            Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, loader);
            MethodType mt = MethodType.fromMethodDescriptorString(obfDesc, loader);
            Class<?>[] params = mt.parameterArray();
            for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
                try {
                    Method m = c.getDeclaredMethod(entry.name(), params);
                    if (Modifier.isStatic(m.getModifiers()) == isStatic) {
                        m.setAccessible(true);
                        return CALLER_LOOKUP.unreflect(m).asType(adapted);
                    }
                } catch (NoSuchMethodException ignored) {
                    // Continue scanning superclass chain.
                }
            }
        } catch (ReflectiveOperationException | IllegalArgumentException | TypeNotPresentException
            | LinkageError | SecurityException e) {
            diag.info("AD26_BIND_MISS", "Optional reflective method " + owner + "." + name + desc + ": " + e.getMessage());
        }
        return null;
    }

    private static MethodHandle bindGetterPriv(
        SymbolTable sym,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        boolean isStatic,
        MethodType adapted
    ) {
        MethodHandle mh = bindGetter(sym, loader, lookup, diag, owner, name, isStatic, adapted, false);
        if (mh != null) {
            return mh;
        }
        String obfOwner = sym.findClass(owner);
        SymbolTable.Entry entry = sym.findField(owner, name);
        if (obfOwner == null || entry == null) {
            return null;
        }
        try {
            Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, loader);
            for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(entry.name());
                    if (Modifier.isStatic(f.getModifiers()) == isStatic) {
                        f.setAccessible(true);
                        return CALLER_LOOKUP.unreflectGetter(f).asType(adapted);
                    }
                } catch (NoSuchFieldException ignored) {
                    // Continue scanning superclass chain.
                }
            }
        } catch (ReflectiveOperationException | IllegalArgumentException | LinkageError | SecurityException e) {
            diag.info("AD26_BIND_MISS", "Optional reflective field getter " + owner + "." + name + ": " + e.getMessage());
        }
        return null;
    }

    private static MethodHandle bindGetter(
        SymbolTable sym,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        boolean isStatic,
        MethodType adapted,
        boolean required
    ) {
        try {
            MethodHandle mh = sym.bindFieldGetter(loader, lookup, owner, name, isStatic);
            return mh.asType(adapted);
        } catch (RuntimeException e) {
            if (required) {
                diag.error("AD26_BIND_FAIL", "Required field getter " + owner + "." + name + ": " + e.getMessage());
            } else {
                diag.info("AD26_BIND_MISS", "Optional field getter " + owner + "." + name + ": " + e.getMessage());
            }
            return null;
        }
    }

    private static MethodHandle bindSetter(
        SymbolTable sym,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        boolean isStatic,
        MethodType adapted,
        boolean required
    ) {
        try {
            MethodHandle mh = sym.bindFieldSetter(loader, lookup, owner, name, isStatic);
            return mh.asType(adapted);
        } catch (RuntimeException e) {
            if (required) {
                diag.error("AD26_BIND_FAIL", "Required field setter " + owner + "." + name + ": " + e.getMessage());
            } else {
                diag.info("AD26_BIND_MISS", "Optional field setter " + owner + "." + name + ": " + e.getMessage());
            }
            return null;
        }
    }

    private static Object readStaticOpt(
        SymbolTable sym, ClassLoader loader, HostDiagRing diag, String owner, String fieldName
    ) {
        try {
            MethodHandle mh = sym.bindFieldGetter(loader, MethodHandles.publicLookup(), owner, fieldName, true);
            return mh.asType(MT_O_).invokeExact();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            diag.info("AD26_STATIC_MISS", "Optional static field " + owner + "." + fieldName + ": " + t.getMessage());
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Client-side pre-bound MethodHandle bundle
    // -------------------------------------------------------------------------

    private static final class ClientHandles {
        final ClassLoader loader;
        final boolean coreBound;

        final MethodHandle mcGetWindow;
        final MethodHandle mcGetMainRenderTarget;
        final MethodHandle mcGetAtlasManager;
        final MethodHandle mcGetTextureManager;
        final MethodHandle mcGetModelManager;
        final MethodHandle mcGetDeltaTracker;
        final MethodHandle mcLevelRenderer;
        final MethodHandle mcGameRenderer;
        final MethodHandle mcMouseHandler;
        final MethodHandle mcKeyboardHandler;
        final MethodHandle mcOptions;
        final MethodHandle mcLevel;
        final MethodHandle mcPlayer;
        final MethodHandle mcScreen;
        final MethodHandle screenIsPause;
        final Class<?> clsAbstractContainerScreen;
        final Class<?> clsTitleScreen;
        /** {@code null} when a member the title-screen button needs is unmapped. */
        final TitleModsButton.Handles titleMods;
        final Class<?> clsCreativeModeInventoryScreen;
        final MethodHandle creativeSearchBox;
        final MethodHandle editBoxIsVisible;
        final MethodHandle editBoxIsFocused;
        final MethodHandle screenGetFocused;
        final Class<?> clsLayerGroup;
        final MethodHandle layerGroupOutputTarget;
        final MethodHandle mcOverlay;
        final MethodHandle mcGetOverlay;
        final MethodHandle mcStop;
        final MethodHandle mcStartAttack;
        final MethodHandle mcStartUseItem;
        final MethodHandle mcPick;
        final MethodHandle mcGetEntityRenderDispatcher;
        final MethodHandle mcGetSingleplayer;
        final MethodHandle mcGetConnection;
        final MethodHandle connSendCommand;
        final MethodHandle connSendChat;

        final MethodHandle winHandle;
        final MethodHandle winGetWidth;
        final MethodHandle winGetHeight;
        final MethodHandle winGetScreenWidth;
        final MethodHandle winGetScreenHeight;
        final MethodHandle winGetGuiScale;

        final MethodHandle rtGetColorTexture;
        final MethodHandle rtGetDepthTexture;
        final MethodHandle gpuTexViewTexture;
        final MethodHandle sectionsTextureView;
        final Class<?> glTextureClass;
        final MethodHandle glTextureGlId;
        final MethodHandle glTextureGetFbo;
        final MethodHandle renderSystemTryGetDevice;
        final MethodHandle gpuDeviceBackend;
        final Class<?> glDeviceClass;
        final MethodHandle glDeviceDirectStateAccess;
        final MethodHandle lrLevel;
        final MethodHandle mcGetSoundManager;
        final MethodHandle soundMgrPlay;
        final MethodHandle soundMgrStopInstance;
        final MethodHandle soundMgrStopAll;
        final MethodHandle simpleSoundForUi;
        final MethodHandle simpleSoundCtorPos;
        final MethodHandle simpleSoundCtorFull;
        final MethodHandle soundEventLocation;
        final MethodHandle randomCreateThreadSafe;
        final Object[] soundSourceValues;
        final Object attenuationNone;
        final Object attenuationLinear;

        final MethodHandle atlasMgrGetOrThrow;
        final MethodHandle texMgrGetTexture;
        final MethodHandle absTexGetTexture;
        final Object atlasIdBlocks;
        final Object atlasLocBlocks;

        final MethodHandle grGetMainCamera;
        final MethodHandle grGetGameRenderState;
        final MethodHandle grLightmap;
        final MethodHandle grLevelLightmap;
        final MethodHandle grsLevelRenderState;
        final MethodHandle lrsCameraRenderState;
        final MethodHandle lrsSkyRenderState;
        final MethodHandle srsSkyColor;
        final MethodHandle crsFogData;
        final MethodHandle fogDataColor;
        final MethodHandle fogDataEnvStart;
        final MethodHandle fogDataEnvEnd;
        final MethodHandle camAttributeProbe;
        final MethodHandle envProbeGetValue;
        final Object envAttrFogColor;
        final Object envAttrSkyColor;
        final MethodHandle rsGetShaderFogColor;
        final MethodHandle fogRendererRed;
        final MethodHandle fogRendererGreen;
        final MethodHandle fogRendererBlue;
        final MethodHandle crsPos;
        final MethodHandle crsSetPos;
        final MethodHandle crsXRot;
        final MethodHandle crsSetXRot;
        final MethodHandle crsYRot;
        final MethodHandle crsSetYRot;
        final MethodHandle crsDepthFar;
        final MethodHandle crsFogType;
        final MethodHandle crsViewRotationMatrix;
        final MethodHandle crsProjectionMatrix;

        final MethodHandle camPosition;
        final MethodHandle camXRot;
        final MethodHandle camYRot;
        final MethodHandle camGetFov;
        final MethodHandle camGetFluidInCamera;
        final MethodHandle camDepthFar;
        final MethodHandle camSetPosition;
        final MethodHandle camSetRotation;
        final MethodHandle projSetupPerspective;

        final MethodHandle vec3Ctor;
        final MethodHandle vec3X;
        final MethodHandle vec3Y;
        final MethodHandle vec3Z;
        final MethodHandle mat4fcGet;
        final MethodHandle vec4fGetX;
        final MethodHandle vec4fGetY;
        final MethodHandle vec4fGetZ;
        final MethodHandle vec4fSetX;
        final MethodHandle vec4fSetY;
        final MethodHandle vec4fSetZ;

        final MethodHandle deltaGetPartialTick;
        final MethodHandle lrSetSectionDirty;
        final MethodHandle lrSetSectionDirtyWithNeighbors;

        final MethodHandle keyEventCtor;
        final MethodHandle keyEventKey;
        final MethodHandle keyEventScancode;
        final MethodHandle keyEventModifiers;
        final MethodHandle kbKeyPress;
        final MethodHandle charEventCodepoint;
        final MethodHandle mouseBtnButton;
        final MethodHandle mouseBtnModifiers;
        final MethodHandle mouseIsGrabbed;
        final MethodHandle mouseGrab;
        final MethodHandle mouseRelease;
        final MethodHandle mouseSetIgnoreFirstMove;
        final MethodHandle optHideGui;
        final MethodHandle optGamma;
        final MethodHandle optInstanceGet;
        final MethodHandle optEffectiveRenderDistance;
        final MethodHandle clientLevelSkyFlashTime;
        final MethodHandle levelGetDayTime;
        final MethodHandle[] movementKeyGetters = new MethodHandle[MOVEMENT_KEY_FIELDS.length];
        final MethodHandle keyMappingSetDown;

        final Object fogTypeWater;
        final Object fogTypeLava;
        final Object fogTypePowderSnow;

        final MethodHandle entitySetYRot;
        final MethodHandle entitySetXRot;
        final MethodHandle entitySetYHeadRot;
        final MethodHandle entitySetOldRot;
        final MethodHandle livingGetHealth;
        final Class<?> clsEntity;
        final Class<?> clsBlockEntity;
        final MethodHandle entityNoCulling;
        final MethodHandle entityGetBoundingBox;
        final MethodHandle entityGetBoundingBoxForCulling;
        final MethodHandle entityGetX;
        final MethodHandle entityGetY;
        final MethodHandle entityGetZ;
        final MethodHandle aabbMinX;
        final MethodHandle aabbMinY;
        final MethodHandle aabbMinZ;
        final MethodHandle aabbMaxX;
        final MethodHandle aabbMaxY;
        final MethodHandle aabbMaxZ;
        final MethodHandle erdGetRenderer;
        final MethodHandle erAffectedByCulling;
        final MethodHandle beGetBlockPos;
        final MethodHandle blockPosAsLong;
        final MethodHandle mobEffectsNightVision;
        final MethodHandle mobEffectsDarkness;
        final MethodHandle livingHasEffect;
        final MethodHandle livingGetEffect;
        final MethodHandle effectGetDuration;
        final MethodHandle effectGetBlendFactor;
        final MethodHandle grGetNightVisionScale;
        final MethodHandle playerGetFoodData;
        final MethodHandle foodGetFoodLevel;

        /** Binds the title-screen {@code Mods} button, or returns {@code null} when this table lacks it. */
        private static TitleModsButton.Handles bindTitleMods(SymbolTable sym, ClassLoader cl, HostDiagRing diag) {
            if (sym.findClass(CLS_BUTTON) == null) {
                return null;
            }
            TitleModsButton.Handles t = new TitleModsButton.Handles();
            t.widget = loadClassOpt(sym, cl, CLS_ABSTRACT_WIDGET, diag);
            t.onPress = loadClassOpt(sym, cl, CLS_BUTTON + "$OnPress", diag);
            t.children = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_SCREEN, diag), diag, CLS_SCREEN, "children", "()Ljava/util/List;", false, MT_O_O);
            t.add = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_SCREEN, diag), diag, CLS_SCREEN, "addRenderableWidget", "(L" + CLS_GUI_EVENT_LISTENER + ";)L" + CLS_GUI_EVENT_LISTENER + ";", false, MT_O_OO);
            t.clearFocus = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_SCREEN, diag), diag, CLS_SCREEN, "clearFocus", "()V", false, MT_V_O);
            t.x = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_ABSTRACT_WIDGET, diag), diag, CLS_ABSTRACT_WIDGET, "getX", "()I", false, MT_I_O);
            t.y = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_ABSTRACT_WIDGET, diag), diag, CLS_ABSTRACT_WIDGET, "getY", "()I", false, MT_I_O);
            t.width = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_ABSTRACT_WIDGET, diag), diag, CLS_ABSTRACT_WIDGET, "getWidth", "()I", false, MT_I_O);
            t.height = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_ABSTRACT_WIDGET, diag), diag, CLS_ABSTRACT_WIDGET, "getHeight", "()I", false, MT_I_O);
            t.literal = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, "net/minecraft/network/chat/Component", diag), diag, "net/minecraft/network/chat/Component", "literal", "(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;", true, MT_O_O);
            t.builder = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_BUTTON, diag), diag, CLS_BUTTON, "builder", "(Lnet/minecraft/network/chat/Component;L" + CLS_BUTTON + "$OnPress;)L" + CLS_BUTTON + "$Builder;", true, MT_O_OO);
            t.bounds = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_BUTTON + "$Builder", diag), diag, CLS_BUTTON + "$Builder", "bounds", "(IIII)L" + CLS_BUTTON + "$Builder;", false, MT_O_OIIII);
            t.build = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_BUTTON + "$Builder", diag), diag, CLS_BUTTON + "$Builder", "build", "()L" + CLS_BUTTON + ";", false, MT_O_O);
            return t.complete() ? t : null;
        }

        ClientHandles(ClassLoader cl, SymbolTable sym, HostDiagRing diag) {
            this.loader = cl;
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandles.Lookup camPriv = privateLookupFor(sym, cl, Mc26PatchPlan.CLS_CAMERA, diag);

            String mc = Mc26PatchPlan.CLS_MINECRAFT;
            mcGetWindow = bindMethod(sym, cl, pub, diag, mc, "getWindow",
                "()Lcom/mojang/blaze3d/platform/Window;", false, MT_O_O, false);
            mcGetMainRenderTarget = bindMethod(sym, cl, pub, diag, mc, "getMainRenderTarget",
                "()Lcom/mojang/blaze3d/pipeline/RenderTarget;", false, MT_O_O, false);
            mcGetAtlasManager = bindMethod(sym, cl, pub, diag, mc, "getAtlasManager",
                "()Lnet/minecraft/client/resources/model/sprite/AtlasManager;", false, MT_O_O, false);
            mcGetTextureManager = bindMethod(sym, cl, pub, diag, mc, "getTextureManager",
                "()Lnet/minecraft/client/renderer/texture/TextureManager;", false, MT_O_O, false);
            mcGetModelManager = bindMethod(sym, cl, pub, diag, mc, "getModelManager",
                "()Lnet/minecraft/client/resources/model/ModelManager;", false, MT_O_O, false);
            mcGetDeltaTracker = bindMethod(sym, cl, pub, diag, mc, "getDeltaTracker",
                "()Lnet/minecraft/client/DeltaTracker;", false, MT_O_O, false);
            mcLevelRenderer = bindGetter(sym, cl, pub, diag, mc, "levelRenderer", false, MT_O_O, false);
            mcGameRenderer = bindGetter(sym, cl, pub, diag, mc, "gameRenderer", false, MT_O_O, false);
            mcMouseHandler = bindGetter(sym, cl, pub, diag, mc, "mouseHandler", false, MT_O_O, false);
            mcKeyboardHandler = bindGetter(sym, cl, pub, diag, mc, "keyboardHandler", false, MT_O_O, false);
            mcOptions = bindGetter(sym, cl, pub, diag, mc, "options", false, MT_O_O, false);
            mcLevel = bindGetter(sym, cl, pub, diag, mc, "level", false, MT_O_O, false);
            mcPlayer = bindGetter(sym, cl, pub, diag, mc, "player", false, MT_O_O, false);
            mcScreen = bindGetter(sym, cl, pub, diag, mc, "screen", false, MT_O_O, false);
            screenIsPause = sym.findMethodExact(CLS_SCREEN, "isPauseScreen", "()Z") != null
                ? bindMethod(sym, cl, pub, diag, CLS_SCREEN, "isPauseScreen", "()Z", false, MT_Z_O, false)
                : null;
            clsAbstractContainerScreen = loadClassOpt(sym, cl, CLS_ABSTRACT_CONTAINER_SCREEN, diag);
            clsTitleScreen = loadClassOpt(sym, cl, WorldLoadAccel.MOJANG_TITLE_SCREEN, diag);
            titleMods = bindTitleMods(sym, cl, diag);
            clsCreativeModeInventoryScreen = loadClassOpt(sym, cl, CLS_CREATIVE_SCREEN, diag);
            MethodHandle csb = null;
            if (clsCreativeModeInventoryScreen != null) {
                if (sym.findFieldExact(CLS_CREATIVE_SCREEN, "searchBox") != null) {
                    csb = bindGetterPriv(sym, cl, privateLookupFor(sym, cl, CLS_CREATIVE_SCREEN, diag),
                        diag, CLS_CREATIVE_SCREEN, "searchBox", false, MT_O_O);
                } else if ("net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen"
                    .equals(clsCreativeModeInventoryScreen.getName())) {
                    csb = unreflectDeclaredFieldGetterOpt(clsCreativeModeInventoryScreen, "searchBox", MT_O_O);
                }
            }
            creativeSearchBox = csb;
            Class<?> clsEditBox = clsCreativeModeInventoryScreen != null
                ? loadClassOpt(sym, cl, CLS_EDIT_BOX, diag) : null;
            MethodHandle ebVis = null;
            if (sym.findMethodExact(CLS_EDIT_BOX, "isVisible", "()Z") != null) {
                ebVis = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_EDIT_BOX, diag),
                    diag, CLS_EDIT_BOX, "isVisible", "()Z", false, MT_Z_O);
            } else if (clsEditBox != null
                && "net.minecraft.client.gui.components.EditBox".equals(clsEditBox.getName())) {
                ebVis = unreflectDeclaredNoArgMethodOpt(clsEditBox, "isVisible", MT_Z_O);
            }
            editBoxIsVisible = ebVis;
            MethodHandle ebFoc = null;
            if (sym.findMethodExact(CLS_EDIT_BOX, "isFocused", "()Z") != null) {
                ebFoc = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_EDIT_BOX, diag),
                    diag, CLS_EDIT_BOX, "isFocused", "()Z", false, MT_Z_O);
            } else if (sym.findMethodExact(CLS_ABSTRACT_WIDGET, "isFocused", "()Z") != null) {
                ebFoc = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_ABSTRACT_WIDGET, diag),
                    diag, CLS_ABSTRACT_WIDGET, "isFocused", "()Z", false, MT_Z_O);
            } else if (clsEditBox != null
                && "net.minecraft.client.gui.components.EditBox".equals(clsEditBox.getName())) {
                ebFoc = unreflectDeclaredNoArgMethodOpt(clsEditBox, "isFocused", MT_Z_O);
            }
            editBoxIsFocused = ebFoc;
            String getFocDesc = "()L" + CLS_GUI_EVENT_LISTENER + ";";
            MethodHandle scrFoc = null;
            if (sym.findMethodExact(CLS_ABSTRACT_CONTAINER_EVENT_HANDLER, "getFocused", getFocDesc) != null) {
                scrFoc = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_ABSTRACT_CONTAINER_EVENT_HANDLER, diag),
                    diag, CLS_ABSTRACT_CONTAINER_EVENT_HANDLER, "getFocused", getFocDesc, false, MT_O_O);
            } else if (sym.findMethodExact(CLS_SCREEN, "getFocused", getFocDesc) != null) {
                scrFoc = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, CLS_SCREEN, diag),
                    diag, CLS_SCREEN, "getFocused", getFocDesc, false, MT_O_O);
            } else if (clsCreativeModeInventoryScreen != null
                && "net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen"
                    .equals(clsCreativeModeInventoryScreen.getName())) {
                scrFoc = unreflectDeclaredNoArgMethodOpt(clsCreativeModeInventoryScreen, "getFocused", MT_O_O);
            }
            screenGetFocused = scrFoc;
            MethodHandles.Lookup mcPriv = privateLookupFor(sym, cl, mc, diag);
            mcOverlay = bindGetter(sym, cl, mcPriv, diag, mc, "overlay", false, MT_O_O, false);
            mcGetOverlay = bindMethod(sym, cl, pub, diag, mc, "getOverlay",
                "()Lnet/minecraft/client/gui/screens/Overlay;", false, MT_O_O, false);
            mcStop = bindMethod(sym, cl, pub, diag, mc, "stop", "()V", false, MT_V_O, false);
            mcStartAttack = bindMethodPriv(sym, cl, mcPriv, diag, mc, "startAttack", "()Z", false, MT_Z_O);
            mcStartUseItem = bindMethodPriv(sym, cl, mcPriv, diag, mc, "startUseItem", "()V", false, MT_V_O);
            mcPick = bindMethodPriv(sym, cl, mcPriv, diag, mc, "pick", "(F)V", false, MT_V_OF);
            String erdCls = "net/minecraft/client/renderer/entity/EntityRenderDispatcher";
            mcGetEntityRenderDispatcher = sym.findMethodExact(mc, "getEntityRenderDispatcher", "()L" + erdCls + ";") != null
                ? bindMethodPriv(sym, cl, mcPriv, diag, mc, "getEntityRenderDispatcher", "()L" + erdCls + ";", false, MT_O_O)
                : null;
            mcGetSingleplayer = bindMethod(sym, cl, pub, diag, mc, "getSingleplayerServer",
                "()Lnet/minecraft/client/server/IntegratedServer;", false, MT_O_O, false);
            String cpl = "net/minecraft/client/multiplayer/ClientPacketListener";
            mcGetConnection = bindMethod(sym, cl, pub, diag, mc, "getConnection",
                "()L" + cpl + ";", false, MT_O_O, false);
            connSendCommand = bindMethod(sym, cl, pub, diag, cpl, "sendCommand",
                "(Ljava/lang/String;)V", false, MT_V_OO, false);
            connSendChat = bindMethod(sym, cl, pub, diag, cpl, "sendChat",
                "(Ljava/lang/String;)V", false, MT_V_OO, false);

            String win = Mc26PatchPlan.CLS_WINDOW;
            MethodHandle wh = bindMethod(sym, cl, pub, diag, win, "handle", "()J", false, MT_J_O, false);
            winHandle = wh != null ? wh : bindMethod(sym, cl, pub, diag, win, "getWindow", "()J", false, MT_J_O, false);
            winGetWidth = bindMethod(sym, cl, pub, diag, win, "getWidth", "()I", false, MT_I_O, false);
            winGetHeight = bindMethod(sym, cl, pub, diag, win, "getHeight", "()I", false, MT_I_O, false);
            winGetScreenWidth = bindMethod(sym, cl, pub, diag, win, "getScreenWidth", "()I", false, MT_I_O, false);
            winGetScreenHeight = bindMethod(sym, cl, pub, diag, win, "getScreenHeight", "()I", false, MT_I_O, false);
            winGetGuiScale = bindMethod(sym, cl, pub, diag, win, "getGuiScale", "()I", false, MT_I_O, false);

            String rt = "com/mojang/blaze3d/pipeline/RenderTarget";
            rtGetColorTexture = bindMethod(sym, cl, pub, diag, rt, "getColorTexture",
                "()Lcom/mojang/blaze3d/textures/GpuTexture;", false, MT_O_O, false);
            rtGetDepthTexture = bindMethod(sym, cl, pub, diag, rt, "getDepthTexture",
                "()Lcom/mojang/blaze3d/textures/GpuTexture;", false, MT_O_O, false);
            gpuTexViewTexture = bindMethod(sym, cl, pub, diag, "com/mojang/blaze3d/textures/GpuTextureView",
                "texture", "()Lcom/mojang/blaze3d/textures/GpuTexture;", false, MT_O_O, false);
            sectionsTextureView = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_CHUNK_SECTIONS_TO_RENDER,
                "textureView", "()Lcom/mojang/blaze3d/textures/GpuTextureView;", false, MT_O_O, false);
            clsLayerGroup = loadClassOpt(sym, cl, CLS_CHUNK_SECTION_LAYER_GROUP, diag);
            String lgOutDesc = "()L" + rt + ";";
            layerGroupOutputTarget = (clsLayerGroup != null
                && sym.findMethodExact(CLS_CHUNK_SECTION_LAYER_GROUP, "outputTarget", lgOutDesc) != null)
                ? bindMethod(sym, cl, pub, diag, CLS_CHUNK_SECTION_LAYER_GROUP, "outputTarget", lgOutDesc, false, MT_O_O, false)
                : null;

            String glTex = "com/mojang/blaze3d/opengl/GlTexture";
            MethodHandles.Lookup glTexPriv = privateLookupFor(sym, cl, glTex, diag);
            glTextureClass = loadClassOpt(sym, cl, glTex, diag);
            glTextureGlId = bindMethod(sym, cl, glTexPriv, diag, glTex, "glId", "()I", false, MT_I_O, false);
            glTextureGetFbo = bindMethod(sym, cl, glTexPriv, diag, glTex, "getFbo",
                "(Lcom/mojang/blaze3d/opengl/DirectStateAccess;Lcom/mojang/blaze3d/textures/GpuTexture;)I",
                false, MT_I_OOO, false);
            renderSystemTryGetDevice = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_RENDER_SYSTEM,
                "tryGetDevice", "()Lcom/mojang/blaze3d/systems/GpuDevice;", true, MT_O_, false);
            String gpuDev = "com/mojang/blaze3d/systems/GpuDevice";
            gpuDeviceBackend = bindGetter(sym, cl, privateLookupFor(sym, cl, gpuDev, diag), diag,
                gpuDev, "backend", false, MT_O_O, false);
            String glDev = "com/mojang/blaze3d/opengl/GlDevice";
            MethodHandles.Lookup glDevPriv = privateLookupFor(sym, cl, glDev, diag);
            glDeviceClass = loadClassOpt(sym, cl, glDev, diag);
            glDeviceDirectStateAccess = bindMethod(sym, cl, glDevPriv, diag, glDev, "directStateAccess",
                "()Lcom/mojang/blaze3d/opengl/DirectStateAccess;", false, MT_O_O, false);
            lrLevel = bindGetter(sym, cl, privateLookupFor(sym, cl, Mc26PatchPlan.CLS_LEVEL_RENDERER, diag), diag,
                Mc26PatchPlan.CLS_LEVEL_RENDERER, "level", false, MT_O_O, false);

            String sndMgr = "net/minecraft/client/sounds/SoundManager";
            String sndInst = "net/minecraft/client/resources/sounds/SoundInstance";
            String simpleSnd = "net/minecraft/client/resources/sounds/SimpleSoundInstance";
            String sndEv = "net/minecraft/sounds/SoundEvent";
            String sndSrc = "net/minecraft/sounds/SoundSource";
            String rndSrc = "net/minecraft/util/RandomSource";
            String attCls = sndInst + "$Attenuation";
            mcGetSoundManager = bindMethod(sym, cl, pub, diag, mc, "getSoundManager",
                "()L" + sndMgr + ";", false, MT_O_O, false);
            soundMgrPlay = bindMethod(sym, cl, pub, diag, sndMgr, "play",
                "(L" + sndInst + ";)Lnet/minecraft/client/sounds/SoundEngine$PlayResult;", false, MT_O_OO, false);
            soundMgrStopInstance = bindMethod(sym, cl, pub, diag, sndMgr, "stop",
                "(L" + sndInst + ";)V", false, MT_V_OO, false);
            soundMgrStopAll = bindMethod(sym, cl, pub, diag, sndMgr, "stop", "()V", false, MT_V_O, false);
            simpleSoundForUi = bindMethod(sym, cl, pub, diag, simpleSnd, "forUI",
                "(L" + sndEv + ";FF)L" + simpleSnd + ";", true, MT_O_OFF, false);
            simpleSoundCtorPos = bindMethod(sym, cl, pub, diag, simpleSnd, "<init>",
                "(L" + sndEv + ";L" + sndSrc + ";FFL" + rndSrc + ";DDD)V", false, MT_O_OOFFODDD, false);
            simpleSoundCtorFull = bindMethod(sym, cl, pub, diag, simpleSnd, "<init>",
                "(Lnet/minecraft/resources/Identifier;L" + sndSrc + ";FFL" + rndSrc + ";ZIL" + attCls + ";DDDZ)V",
                false, MT_O_OOFFOZIO_DDDZ, false);
            soundEventLocation = bindMethod(sym, cl, pub, diag, sndEv, "location",
                "()Lnet/minecraft/resources/Identifier;", false, MT_O_O, false);
            randomCreateThreadSafe = bindMethod(sym, cl, pub, diag, rndSrc, "createThreadSafe",
                "()L" + rndSrc + ";", true, MT_O_, false);
            Class<?> sndSrcClass = loadClassOpt(sym, cl, sndSrc, diag);
            soundSourceValues = sndSrcClass != null ? sndSrcClass.getEnumConstants() : null;
            attenuationNone = readStaticOpt(sym, cl, diag, attCls, "NONE");
            attenuationLinear = readStaticOpt(sym, cl, diag, attCls, "LINEAR");

            atlasMgrGetOrThrow = bindMethod(sym, cl, pub, diag,
                "net/minecraft/client/resources/model/sprite/AtlasManager", "getAtlasOrThrow",
                "(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/texture/TextureAtlas;",
                false, MT_O_OO, false);
            texMgrGetTexture = bindMethod(sym, cl, pub, diag,
                "net/minecraft/client/renderer/texture/TextureManager", "getTexture",
                "(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/texture/AbstractTexture;",
                false, MT_O_OO, false);
            absTexGetTexture = bindMethod(sym, cl, pub, diag,
                "net/minecraft/client/renderer/texture/AbstractTexture", "getTexture",
                "()Lcom/mojang/blaze3d/textures/GpuTexture;", false, MT_O_O, false);
            atlasIdBlocks = readStaticOpt(sym, cl, diag, "net/minecraft/data/AtlasIds", "BLOCKS");
            atlasLocBlocks = readStaticOpt(
                sym, cl, diag, "net/minecraft/client/renderer/texture/TextureAtlas", "LOCATION_BLOCKS");

            String gr = Mc26PatchPlan.CLS_GAME_RENDERER;
            grGetMainCamera = bindMethod(sym, cl, pub, diag, gr, "getMainCamera",
                "()Lnet/minecraft/client/Camera;", false, MT_O_O, false);
            grGetGameRenderState = bindMethod(sym, cl, pub, diag, gr, "getGameRenderState",
                "()Lnet/minecraft/client/renderer/state/GameRenderState;", false, MT_O_O, false);
            grLightmap = bindMethod(sym, cl, pub, diag, gr, "lightmap",
                "()Lcom/mojang/blaze3d/textures/GpuTextureView;", false, MT_O_O, false);
            grLevelLightmap = bindMethod(sym, cl, pub, diag, gr, "levelLightmap",
                "()Lcom/mojang/blaze3d/textures/GpuTextureView;", false, MT_O_O, false);
            grsLevelRenderState = bindGetter(sym, cl, pub, diag,
                "net/minecraft/client/renderer/state/GameRenderState", "levelRenderState", false, MT_O_O, false);
            lrsCameraRenderState = bindGetter(sym, cl, pub, diag,
                "net/minecraft/client/renderer/state/level/LevelRenderState", "cameraRenderState", false, MT_O_O, false);
            lrsSkyRenderState = bindGetter(sym, cl, pub, diag,
                "net/minecraft/client/renderer/state/level/LevelRenderState", "skyRenderState", false, MT_O_O, false);
            srsSkyColor = bindGetter(sym, cl, pub, diag,
                "net/minecraft/client/renderer/state/level/SkyRenderState", "skyColor", false, MT_I_O, false);

            String crs = "net/minecraft/client/renderer/state/level/CameraRenderState";
            crsFogData = bindGetter(sym, cl, pub, diag, crs, "fogData", false, MT_O_O, false);
            String fogDataCls = "net/minecraft/client/renderer/fog/FogData";
            fogDataColor = bindGetter(sym, cl, pub, diag, fogDataCls, "color", false, MT_O_O, false);
            fogDataEnvStart = bindGetter(sym, cl, pub, diag, fogDataCls, "environmentalStart", false, MT_F_O, false);
            fogDataEnvEnd = bindGetter(sym, cl, pub, diag, fogDataCls, "environmentalEnd", false, MT_F_O, false);
            crsPos = bindGetter(sym, cl, pub, diag, crs, "pos", false, MT_O_O, false);
            crsSetPos = bindSetter(sym, cl, pub, diag, crs, "pos", false, MT_V_OO, false);
            crsXRot = bindGetter(sym, cl, pub, diag, crs, "xRot", false, MT_F_O, false);
            crsSetXRot = bindSetter(sym, cl, pub, diag, crs, "xRot", false, MT_V_OF, false);
            crsYRot = bindGetter(sym, cl, pub, diag, crs, "yRot", false, MT_F_O, false);
            crsSetYRot = bindSetter(sym, cl, pub, diag, crs, "yRot", false, MT_V_OF, false);
            crsDepthFar = bindGetter(sym, cl, pub, diag, crs, "depthFar", false, MT_F_O, false);
            crsFogType = bindGetter(sym, cl, pub, diag, crs, "fogType", false, MT_O_O, false);
            crsViewRotationMatrix = bindGetter(sym, cl, pub, diag, crs, "viewRotationMatrix", false, MT_O_O, false);
            crsProjectionMatrix = bindGetter(sym, cl, pub, diag, crs, "projectionMatrix", false, MT_O_O, false);

            String cam = Mc26PatchPlan.CLS_CAMERA;
            camPosition = bindMethod(sym, cl, pub, diag, cam, "position",
                "()Lnet/minecraft/world/phys/Vec3;", false, MT_O_O, false);
            camXRot = bindMethod(sym, cl, pub, diag, cam, "xRot", "()F", false, MT_F_O, false);
            camYRot = bindMethod(sym, cl, pub, diag, cam, "yRot", "()F", false, MT_F_O, false);
            camGetFov = bindMethod(sym, cl, pub, diag, cam, "getFov", "()F", false, MT_F_O, false);
            camGetFluidInCamera = bindMethod(sym, cl, pub, diag, cam, "getFluidInCamera",
                "()Lnet/minecraft/world/level/material/FogType;", false, MT_O_O, false);
            camAttributeProbe = bindMethod(sym, cl, pub, diag, cam, "attributeProbe",
                "()Lnet/minecraft/world/attribute/EnvironmentAttributeProbe;", false, MT_O_O, false);
            envProbeGetValue = bindMethod(sym, cl, pub, diag,
                "net/minecraft/world/attribute/EnvironmentAttributeProbe", "getValue",
                "(Lnet/minecraft/world/attribute/EnvironmentAttribute;F)Ljava/lang/Object;", false, MT_O_OOF, false);
            envAttrFogColor = readStaticOpt(sym, cl, diag, "net/minecraft/world/attribute/EnvironmentAttributes", "FOG_COLOR");
            envAttrSkyColor = readStaticOpt(sym, cl, diag, "net/minecraft/world/attribute/EnvironmentAttributes", "SKY_COLOR");
            rsGetShaderFogColor = bindMethod(sym, cl, pub, diag,
                "com/mojang/blaze3d/systems/RenderSystem", "getShaderFogColor", "()[F", true, MT_FA_, false);
            String frCls = "net/minecraft/client/renderer/fog/FogRenderer";
            fogRendererRed = bindGetterPriv(sym, cl, pub, diag, frCls, "fogRed", true, MT_F_);
            fogRendererGreen = bindGetterPriv(sym, cl, pub, diag, frCls, "fogGreen", true, MT_F_);
            fogRendererBlue = bindGetterPriv(sym, cl, pub, diag, frCls, "fogBlue", true, MT_F_);
            camDepthFar = bindGetterPriv(sym, cl, camPriv, diag, cam, "depthFar", false, MT_F_O);
            camSetPosition = bindMethodPriv(sym, cl, camPriv, diag, cam, "setPosition", "(DDD)V", false, MT_V_ODDD);
            camSetRotation = bindMethodPriv(sym, cl, camPriv, diag, cam, "setRotation", "(FF)V", false, MT_V_OFF);
            projSetupPerspective = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_PROJECTION,
                "setupPerspective", "(FFFFF)V", false, MT_V_OFFFFF, false);

            String vec3 = "net/minecraft/world/phys/Vec3";
            vec3Ctor = bindMethod(sym, cl, pub, diag, vec3, "<init>", "(DDD)V", false, MT_O_DDD, false);
            vec3X = bindGetter(sym, cl, pub, diag, vec3, "x", false, MT_D_O, false);
            vec3Y = bindGetter(sym, cl, pub, diag, vec3, "y", false, MT_D_O, false);
            vec3Z = bindGetter(sym, cl, pub, diag, vec3, "z", false, MT_D_O, false);
            mat4fcGet = bindMethod(sym, cl, pub, diag, "org/joml/Matrix4fc", "get", "([F)[F", false, MT_FA_OFA, false);

            String vec4 = "org/joml/Vector4f";
            vec4fGetX = bindGetter(sym, cl, pub, diag, vec4, "x", false, MT_F_O, false);
            vec4fGetY = bindGetter(sym, cl, pub, diag, vec4, "y", false, MT_F_O, false);
            vec4fGetZ = bindGetter(sym, cl, pub, diag, vec4, "z", false, MT_F_O, false);
            vec4fSetX = bindSetter(sym, cl, pub, diag, vec4, "x", false, MT_V_OF, false);
            vec4fSetY = bindSetter(sym, cl, pub, diag, vec4, "y", false, MT_V_OF, false);
            vec4fSetZ = bindSetter(sym, cl, pub, diag, vec4, "z", false, MT_V_OF, false);

            deltaGetPartialTick = bindMethod(sym, cl, pub, diag, "net/minecraft/client/DeltaTracker",
                "getGameTimeDeltaPartialTick", "(Z)F", false, MT_F_OZ, false);
            lrSetSectionDirty = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_LEVEL_RENDERER,
                "setSectionDirty", "(III)V", false, MT_V_OIII, false);
            lrSetSectionDirtyWithNeighbors = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_LEVEL_RENDERER,
                "setSectionDirtyWithNeighbors", "(III)V", false, MT_V_OIII, false);

            String ke = "net/minecraft/client/input/KeyEvent";
            keyEventCtor = bindMethod(sym, cl, pub, diag, ke, "<init>", "(III)V", false, MT_O_III, false);
            keyEventKey = bindMethod(sym, cl, pub, diag, ke, "key", "()I", false, MT_I_O, false);
            keyEventScancode = bindMethod(sym, cl, pub, diag, ke, "scancode", "()I", false, MT_I_O, false);
            keyEventModifiers = bindMethod(sym, cl, pub, diag, ke, "modifiers", "()I", false, MT_I_O, false);
            String kbKeyPressDesc = "(JIL" + ke + ";)V";
            MethodHandles.Lookup kbPriv = privateLookupFor(sym, cl, Mc26PatchPlan.CLS_KEYBOARD_HANDLER, diag);
            MethodHandle boundKbKeyPress = bindMethod(sym, cl, kbPriv, diag, Mc26PatchPlan.CLS_KEYBOARD_HANDLER,
                "keyPress", kbKeyPressDesc, false, MT_V_OJIO, false);
            if (boundKbKeyPress == null) {
                Class<?> kbCls = loadClassOpt(sym, cl, Mc26PatchPlan.CLS_KEYBOARD_HANDLER, diag);
                Class<?> keCls = loadClassOpt(sym, cl, ke, diag);
                SymbolTable.Entry kpEntry = sym.findMethod(Mc26PatchPlan.CLS_KEYBOARD_HANDLER, "keyPress", kbKeyPressDesc);
                if (kbCls != null && keCls != null && kpEntry != null) {
                    try {
                        Method kpM = kbCls.getDeclaredMethod(kpEntry.name(), long.class, int.class, keCls);
                        kpM.setAccessible(true);
                        boundKbKeyPress = CALLER_LOOKUP.unreflect(kpM).asType(MT_V_OJIO);
                    } catch (ReflectiveOperationException | SecurityException | LinkageError e) {
                        diag.info("AD26_BIND_MISS", "Optional method KeyboardHandler.keyPress: " + e.getMessage());
                    }
                }
            }
            kbKeyPress = boundKbKeyPress;
            charEventCodepoint = bindMethod(sym, cl, pub, diag, "net/minecraft/client/input/CharacterEvent",
                "codepoint", "()I", false, MT_I_O, false);
            String mbi = "net/minecraft/client/input/MouseButtonInfo";
            mouseBtnButton = bindMethod(sym, cl, pub, diag, mbi, "button", "()I", false, MT_I_O, false);
            mouseBtnModifiers = bindMethod(sym, cl, pub, diag, mbi, "modifiers", "()I", false, MT_I_O, false);
            String mh = Mc26PatchPlan.CLS_MOUSE_HANDLER;
            mouseIsGrabbed = bindMethod(sym, cl, pub, diag, mh, "isMouseGrabbed", "()Z", false, MT_Z_O, false);
            mouseGrab = bindMethod(sym, cl, pub, diag, mh, "grabMouse", "()V", false, MT_V_O, false);
            mouseRelease = bindMethod(sym, cl, pub, diag, mh, "releaseMouse", "()V", false, MT_V_O, false);
            mouseSetIgnoreFirstMove = bindMethod(sym, cl, pub, diag, mh, "setIgnoreFirstMove", "()V", false, MT_V_O, false);
            String opts = "net/minecraft/client/Options";
            MethodHandles.Lookup optsLookup = privateLookupFor(sym, cl, opts, diag);
            optHideGui = bindGetter(sym, cl, optsLookup, diag, opts, "hideGui", false, MT_Z_O, false);
            String optInstCls = "net/minecraft/client/OptionInstance";
            MethodHandle ogm = bindMethodPriv(sym, cl, optsLookup, diag, opts, "gamma",
                "()L" + optInstCls + ";", false, MT_O_O);
            optGamma = ogm != null ? ogm : bindGetterPriv(sym, cl, optsLookup, diag, opts, "gamma", false, MT_O_O);
            optInstanceGet = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, optInstCls, diag), diag,
                optInstCls, "get", "()Ljava/lang/Object;", false, MT_O_O);
            optEffectiveRenderDistance = bindMethodPriv(sym, cl, optsLookup, diag, opts,
                "getEffectiveRenderDistance", "()I", false, MT_I_O);
            String clientLvlCls = "net/minecraft/client/multiplayer/ClientLevel";
            clientLevelSkyFlashTime = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, clientLvlCls, diag), diag,
                clientLvlCls, "getSkyFlashTime", "()I", false, MT_I_O);
            levelGetDayTime = sym.findMethodExact(Mc26PatchPlan.CLS_LEVEL, "getDayTime", "()J") != null
                ? bindMethodPriv(sym, cl, privateLookupFor(sym, cl, Mc26PatchPlan.CLS_LEVEL, diag), diag,
                    Mc26PatchPlan.CLS_LEVEL, "getDayTime", "()J", false, MT_J_O)
                : null;
            for (int i = 0; i < MOVEMENT_KEY_FIELDS.length; i++) {
                movementKeyGetters[i] = bindGetter(sym, cl, pub, diag, opts, MOVEMENT_KEY_FIELDS[i], false, MT_O_O, false);
            }
            keyMappingSetDown = bindMethod(sym, cl, pub, diag, "net/minecraft/client/KeyMapping",
                "setDown", "(Z)V", false, MT_V_OZ, false);

            String ft = "net/minecraft/world/level/material/FogType";
            fogTypeWater = readStaticOpt(sym, cl, diag, ft, "WATER");
            fogTypeLava = readStaticOpt(sym, cl, diag, ft, "LAVA");
            fogTypePowderSnow = readStaticOpt(sym, cl, diag, ft, "POWDER_SNOW");

            String ent = "net/minecraft/world/entity/Entity";
            entitySetYRot = bindMethod(sym, cl, pub, diag, ent, "setYRot", "(F)V", false, MT_V_OF, false);
            entitySetXRot = bindMethod(sym, cl, pub, diag, ent, "setXRot", "(F)V", false, MT_V_OF, false);
            entitySetYHeadRot = bindMethod(sym, cl, pub, diag, ent, "setYHeadRot", "(F)V", false, MT_V_OF, false);
            entitySetOldRot = bindMethod(sym, cl, pub, diag, ent, "setOldRot", "()V", false, MT_V_O, false);
            livingGetHealth = bindMethod(sym, cl, pub, diag, "net/minecraft/world/entity/LivingEntity",
                "getHealth", "()F", false, MT_F_O, false);
            MethodHandles.Lookup entPriv = privateLookupFor(sym, cl, ent, diag);
            clsEntity = loadClassOpt(sym, cl, ent, diag);
            String beCls = "net/minecraft/world/level/block/entity/BlockEntity";
            clsBlockEntity = loadClassOpt(sym, cl, beCls, diag);
            String aabbCls = "net/minecraft/world/phys/AABB";
            MethodHandles.Lookup aabbPriv = privateLookupFor(sym, cl, aabbCls, diag);
            entityNoCulling = sym.findFieldExact(ent, "noCulling") != null
                ? bindGetterPriv(sym, cl, entPriv, diag, ent, "noCulling", false, MT_Z_O) : null;
            entityGetBoundingBox = bindMethodPriv(sym, cl, entPriv, diag, ent, "getBoundingBox",
                "()L" + aabbCls + ";", false, MT_O_O);
            entityGetBoundingBoxForCulling = sym.findMethodExact(ent, "getBoundingBoxForCulling", "()L" + aabbCls + ";") != null
                ? bindMethodPriv(sym, cl, entPriv, diag, ent, "getBoundingBoxForCulling",
                    "()L" + aabbCls + ";", false, MT_O_O) : null;
            entityGetX = bindMethodPriv(sym, cl, entPriv, diag, ent, "getX", "()D", false, MT_D_O);
            entityGetY = bindMethodPriv(sym, cl, entPriv, diag, ent, "getY", "()D", false, MT_D_O);
            entityGetZ = bindMethodPriv(sym, cl, entPriv, diag, ent, "getZ", "()D", false, MT_D_O);
            aabbMinX = bindGetterPriv(sym, cl, aabbPriv, diag, aabbCls, "minX", false, MT_D_O);
            aabbMinY = bindGetterPriv(sym, cl, aabbPriv, diag, aabbCls, "minY", false, MT_D_O);
            aabbMinZ = bindGetterPriv(sym, cl, aabbPriv, diag, aabbCls, "minZ", false, MT_D_O);
            aabbMaxX = bindGetterPriv(sym, cl, aabbPriv, diag, aabbCls, "maxX", false, MT_D_O);
            aabbMaxY = bindGetterPriv(sym, cl, aabbPriv, diag, aabbCls, "maxY", false, MT_D_O);
            aabbMaxZ = bindGetterPriv(sym, cl, aabbPriv, diag, aabbCls, "maxZ", false, MT_D_O);
            String erCls = "net/minecraft/client/renderer/entity/EntityRenderer";
            if (mcGetEntityRenderDispatcher != null
                && sym.findMethodExact(erCls, "affectedByCulling", "(L" + ent + ";)Z") != null) {
                erdGetRenderer = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, erdCls, diag), diag,
                    erdCls, "getRenderer", "(L" + ent + ";)L" + erCls + ";", false, MT_O_OO);
                erAffectedByCulling = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, erCls, diag), diag,
                    erCls, "affectedByCulling", "(L" + ent + ";)Z", false, MT_Z_OO);
            } else {
                erdGetRenderer = null;
                erAffectedByCulling = null;
            }
            beGetBlockPos = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, beCls, diag), diag,
                beCls, "getBlockPos", "()Lnet/minecraft/core/BlockPos;", false, MT_O_O);
            blockPosAsLong = bindMethodPriv(sym, cl, privateLookupFor(sym, cl, "net/minecraft/core/BlockPos", diag), diag,
                "net/minecraft/core/BlockPos", "asLong", "()J", false, MT_J_O);
            mobEffectsNightVision = bindGetter(sym, cl, pub, diag, "net/minecraft/world/effect/MobEffects",
                "NIGHT_VISION", true, MT_O_, false);
            mobEffectsDarkness = bindGetter(sym, cl, pub, diag, "net/minecraft/world/effect/MobEffects",
                "DARKNESS", true, MT_O_, false);
            livingHasEffect = bindMethod(sym, cl, pub, diag, "net/minecraft/world/entity/LivingEntity",
                "hasEffect", "(Lnet/minecraft/core/Holder;)Z", false, MT_Z_OO, false);
            livingGetEffect = bindMethod(sym, cl, pub, diag, "net/minecraft/world/entity/LivingEntity",
                "getEffect", "(Lnet/minecraft/core/Holder;)Lnet/minecraft/world/effect/MobEffectInstance;",
                false, MT_O_OO, false);
            effectGetDuration = bindMethod(sym, cl, pub, diag, "net/minecraft/world/effect/MobEffectInstance",
                "getDuration", "()I", false, MT_I_O, false);
            effectGetBlendFactor = bindMethodPriv(sym, cl,
                privateLookupFor(sym, cl, "net/minecraft/world/effect/MobEffectInstance", diag), diag,
                "net/minecraft/world/effect/MobEffectInstance", "getBlendFactor",
                "(Lnet/minecraft/world/entity/LivingEntity;F)F", false, MT_F_OOF);
            grGetNightVisionScale = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_GAME_RENDERER,
                "getNightVisionScale", "(Lnet/minecraft/world/entity/LivingEntity;F)F", true, MT_F_OF, false);
            playerGetFoodData = bindMethod(sym, cl, pub, diag, "net/minecraft/world/entity/player/Player",
                "getFoodData", "()Lnet/minecraft/world/food/FoodData;", false, MT_O_O, false);
            foodGetFoodLevel = bindMethod(sym, cl, pub, diag, "net/minecraft/world/food/FoodData",
                "getFoodLevel", "()I", false, MT_I_O, false);

            coreBound = (mcGetWindow != null || camGetFov != null || crsDepthFar != null || glTextureGlId != null);
        }
    }

    // -------------------------------------------------------------------------
    // Server/shared pre-bound MethodHandle bundle
    // -------------------------------------------------------------------------

    private static final class ServerHandles {
        final ClassLoader loader;
        final boolean coreBound;

        final MethodHandle serverGetPlayerList;
        final MethodHandle serverOverworld;
        final MethodHandle serverGetLevel;
        final MethodHandle serverGetAllLevels;
        final MethodHandle serverGetWorldPath;
        final MethodHandle serverGetCommands;
        final MethodHandle serverCreateCmdSource;
        final MethodHandle cssWithSuppressed;
        final MethodHandle cssGetEntity;
        final Class<?> clsEntity;
        final Class<?> clsLivingEntity;
        final Class<?> clsCommandSourceStack;
        final Class<?> clsHolder;
        final Class<?> clsPlayer;
        final Class<?> clsClientLevel;
        final Class<?> clsDamageSource;
        final MethodHandle commandsPerformPrefixed;
        final MethodHandle loopIsSameThread;
        final Object levelResourceRoot;
        final MethodHandle playerListGetPlayers;
        final MethodHandle serverLevelGetServer;

        final MethodHandle levelIsClientSide;
        final MethodHandle levelDimension;
        final MethodHandle levelGetBlockState;
        final MethodHandle levelGetEntity;
        final MethodHandle levelSetBlock3;
        final MethodHandle levelRemoveBlock;
        final MethodHandle levelGetDefaultClockTime;
        final MethodHandle levelGetSunAngle;
        final MethodHandle levelGetRainLevel;
        final MethodHandle levelGetThunderLevel;
        final Object levelKeyOverworld;
        final Object levelKeyNether;
        final Object levelKeyEnd;
        final MethodHandle resourceKeyIdentifier;

        final MethodHandle blockPosCtor;
        final MethodHandle blockPosAsLong;
        final MethodHandle blockStateGetBlock;
        final MethodHandle blockStateIsAir;
        final MethodHandle blockStateById;
        final MethodHandle blockDefaultState;
        final MethodHandle blockGetStateDef;
        final MethodHandle stateDefPossibleStates;
        final Object blockRegistry;
        final Object itemRegistry;
        final MethodHandle mobEffectRegistry;
        final MethodHandle registryGetById;
        final MethodHandle registryGetByIdKey;
        final MethodHandle registryGetHolderById;
        final MethodHandle idMapById;
        final MethodHandle registryWrapAsHolder;
        final MethodHandle holderDirect;
        final MethodHandle holderUnwrapKey;
        final MethodHandle damageSourceGetEntity;
        final MethodHandle livingAddEffect;
        final MethodHandle livingRemoveEffect;
        final MethodHandle effectCtor5;
        final MethodHandle effectCtor3;
        final MethodHandle idTryParse;
        final MethodHandle registryContainsKey;
        final MethodHandle registryGetValue;
        final MethodHandle registryGetKey;

        final MethodHandle chunkGetPos;
        final MethodHandle chunkPosX;
        final MethodHandle chunkPosZ;
        final Class<?> clsChunkAccess;
        final Class<?> clsChunkPos;
        final Class<?> clsSingleValuePalette;
        final Class<?> clsLinearPalette;
        final Class<?> clsHashMapPalette;
        final Class<?> clsGlobalPalette;
        final MethodHandle levelGetChunkSource;
        final MethodHandle chunkSourceGetChunkNow;
        final MethodHandle levelGetLightEngine;
        final MethodHandle lightEngineGetLayerListener;
        final MethodHandle layerLightGetDataLayerData;
        final MethodHandle layerLightGetLightValue;
        final MethodHandle sectionPosOf3;
        final Object lightLayerSky;
        final Object lightLayerBlock;
        final MethodHandle chunkGetSections;
        final MethodHandle chunkGetMinSectionY;
        final MethodHandle chunkGetMinY;
        final MethodHandle levelGetMinY;
        final MethodHandle sectionHasOnlyAir;
        final MethodHandle sectionGetStates;
        final MethodHandle pcData;
        final MethodHandle pcDataStorage;
        final MethodHandle pcDataPalette;
        final MethodHandle bitStorageGetBits;
        final MethodHandle bitStorageGetRaw;
        final MethodHandle paletteGetSize;
        final MethodHandle paletteValueFor;
        final MethodHandle singlePaletteValue;
        final MethodHandle linearPaletteValues;
        final MethodHandle linearPaletteSize;
        final MethodHandle hashMapPaletteEntries;
        final MethodHandle dataLayerData;
        final MethodHandle dataLayerDefaultValue;
        final MethodHandle dataLayerGetData;
        final MethodHandle dataLayerIsEmpty;
        final MethodHandle dataLayerIsHomogenous;
        final MethodHandle dataLayerGet;
        final Object blockStateRegistry;
        final MethodHandle idMapGetId;
        final Object soundEventRegistry;
        final Object dataComponentTypeRegistry;
        final Class<?> clsContainer;
        final Class<?> clsWorldlyContainer;
        final MethodHandle hopperGetContainerAt;
        final MethodHandle levelGetBlockEntity;
        final MethodHandle levelUpdateNeighbourForOutputSignal;
        final MethodHandle dirFrom3DDataValue;
        final MethodHandle contGetSize;
        final MethodHandle contGetItem;
        final MethodHandle contSetItem;
        final MethodHandle contRemoveItem;
        final MethodHandle contCanPlaceItem;
        final MethodHandle contGetMaxStackSizeStack;
        final MethodHandle contSetChanged;
        final MethodHandle wContGetSlotsForFace;
        final MethodHandle wContCanPlaceItemThroughFace;
        final MethodHandle wContCanTakeItemThroughFace;
        final MethodHandle itemStackSetCount;
        final MethodHandle itemStackIsSameItemSameComponents;
        final MethodHandle itemStackApplyComponentsAndValidate;
        final MethodHandle itemStackApplyComponents;

        final MethodHandle entityGetId;
        final MethodHandle entityGetUuid;
        final MethodHandle entityGetScoreboardName;
        final MethodHandle entityLevel;
        final MethodHandle entityGetX;
        final MethodHandle entityGetY;
        final MethodHandle entityGetZ;
        final MethodHandle entityGetEyeY;
        final MethodHandle entityGetYRot;
        final MethodHandle entityGetXRot;
        final MethodHandle entityIsShiftKeyDown;

        final MethodHandle livingGetMainHandItem;
        final MethodHandle playerGetInventory;
        final MethodHandle playerContainerMenu;
        final MethodHandle playerInventoryMenu;
        final MethodHandle playerDrop;
        final MethodHandle playerIsCreative;
        final MethodHandle playerGetAbilities;
        final MethodHandle abilitiesInstabuild;
        final MethodHandle spGameModeMethod;
        final MethodHandle gameTypeGetId;

        final MethodHandle invGetSelectedSlot;
        final MethodHandle invSetSelectedSlot;
        final MethodHandle invGetContainerSize;
        final MethodHandle invGetItem;
        final MethodHandle invSetItem;
        final MethodHandle menuGetCarried;
        final MethodHandle menuSetCarried;
        final MethodHandle menuBroadcastChanges;
        final MethodHandle menuStillValid;

        final Object itemStackEmpty;
        final MethodHandle itemStackCtorItemCount;
        final MethodHandle itemStackIsEmpty;
        final MethodHandle itemStackGetItem;
        final MethodHandle itemStackGetCount;
        final MethodHandle itemStackGetComponentsPatch;
        final MethodHandle itemStackGetEnchantments;
        final MethodHandle enchantmentsEntrySet;
        final MethodHandle itemInstanceGetMaxStack;
        final MethodHandle itemGetDefaultMaxStack;
        final Object dataComponentPatchEmpty;
        final MethodHandle dataComponentPatchIsEmpty;

        final MethodHandle spgmLevel;
        final MethodHandle spgmPlayer;
        final MethodHandle spgmIsCreative;
        final MethodHandle spgmUseItemOn;
        final Object resConsume;
        final Object resFail;
        final MethodHandle bhrGetBlockPos;
        final MethodHandle bhrGetDirection;
        final MethodHandle dirGet3DDataValue;
        final MethodHandle uocGetLevel;
        final MethodHandle uocGetClickedPos;
        final MethodHandle uocGetClickedFace;
        final MethodHandle levelHasChunk;
        final MethodHandle chunkGetBlockEntities;

        final MethodHandle sgplPlayer;
        final MethodHandle pktCustomPayload;
        final MethodHandle customPayloadType;
        final MethodHandle customPayloadTypeId;
        final Class<?> clsDiscardedPayload;
        final MethodHandle discardedPayloadData;

        ServerHandles(ClassLoader cl, SymbolTable sym, HostDiagRing diag) {
            this.loader = cl;
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandles.Lookup spgmPriv = privateLookupFor(sym, cl, Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE, diag);

            String srv = Mc26PatchPlan.CLS_MINECRAFT_SERVER;
            serverGetPlayerList = bindMethod(sym, cl, pub, diag, srv, "getPlayerList",
                "()Lnet/minecraft/server/players/PlayerList;", false, MT_O_O, false);
            String cmdsCls = "net/minecraft/commands/Commands";
            String cssCls = "net/minecraft/commands/CommandSourceStack";
            serverGetCommands = bindMethod(sym, cl, pub, diag, srv, "getCommands",
                "()L" + cmdsCls + ";", false, MT_O_O, false);
            serverCreateCmdSource = bindMethod(sym, cl, pub, diag, srv, "createCommandSourceStack",
                "()L" + cssCls + ";", false, MT_O_O, false);
            cssWithSuppressed = bindMethod(sym, cl, pub, diag, cssCls, "withSuppressedOutput",
                "()L" + cssCls + ";", false, MT_O_O, false);
            cssGetEntity = bindMethod(sym, cl, pub, diag, cssCls, "getEntity",
                "()Lnet/minecraft/world/entity/Entity;", false, MT_O_O, false);
            clsEntity = loadClassOpt(sym, cl, "net/minecraft/world/entity/Entity", diag);
            clsLivingEntity = loadClassOpt(sym, cl, "net/minecraft/world/entity/LivingEntity", diag);
            clsCommandSourceStack = loadClassOpt(sym, cl, cssCls, diag);
            clsHolder = loadClassOpt(sym, cl, "net/minecraft/core/Holder", diag);
            clsPlayer = loadClassOpt(sym, cl, "net/minecraft/world/entity/player/Player", diag);
            clsClientLevel = loadClassOpt(sym, cl, "net/minecraft/client/multiplayer/ClientLevel", diag);
            clsDamageSource = loadClassOpt(sym, cl, "net/minecraft/world/damagesource/DamageSource", diag);
            commandsPerformPrefixed = bindMethod(sym, cl, pub, diag, cmdsCls, "performPrefixedCommand",
                "(L" + cssCls + ";Ljava/lang/String;)V", false, MT_V_OOO, false);
            loopIsSameThread = bindMethod(sym, cl, pub, diag, "net/minecraft/util/thread/BlockableEventLoop",
                "isSameThread", "()Z", false, MT_Z_O, false);
            serverOverworld = bindMethod(sym, cl, pub, diag, srv, "overworld",
                "()Lnet/minecraft/server/level/ServerLevel;", false, MT_O_O, false);
            serverGetLevel = bindMethod(sym, cl, pub, diag, srv, "getLevel",
                "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;",
                false, MT_O_OO, false);
            serverGetAllLevels = bindMethod(sym, cl, pub, diag, srv, "getAllLevels",
                "()Ljava/lang/Iterable;", false, MT_O_O, false);
            serverGetWorldPath = bindMethod(sym, cl, pub, diag, srv, "getWorldPath",
                "(Lnet/minecraft/world/level/storage/LevelResource;)Ljava/nio/file/Path;", false, MT_O_OO, false);
            levelResourceRoot = readStaticOpt(sym, cl, diag, "net/minecraft/world/level/storage/LevelResource", "ROOT");
            playerListGetPlayers = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_PLAYER_LIST,
                "getPlayers", "()Ljava/util/List;", false, MT_O_O, false);
            serverLevelGetServer = bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_SERVER_LEVEL,
                "getServer", "()Lnet/minecraft/server/MinecraftServer;", false, MT_O_O, false);

            String lvl = Mc26PatchPlan.CLS_LEVEL;
            levelIsClientSide = bindMethod(sym, cl, pub, diag, lvl, "isClientSide", "()Z", false, MT_Z_O, false);
            levelDimension = bindMethod(sym, cl, pub, diag, lvl, "dimension",
                "()Lnet/minecraft/resources/ResourceKey;", false, MT_O_O, false);
            MethodHandle lvlGetBs = bindMethod(sym, cl, pub, diag, lvl, "getBlockState",
                "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
                false, MT_O_OO, false);
            if (lvlGetBs == null) {
                lvlGetBs = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/BlockGetter", "getBlockState",
                    "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
                    false, MT_O_OO, false);
            }
            levelGetBlockState = lvlGetBs;
            MethodHandle lvlEnt = bindMethod(sym, cl, pub, diag, lvl, "getEntity",
                "(I)Lnet/minecraft/world/entity/Entity;", false, MT_O_OI, false);
            levelGetEntity = lvlEnt != null ? lvlEnt
                : bindMethod(sym, cl, pub, diag, Mc26PatchPlan.CLS_SERVER_LEVEL, "getEntity",
                    "(I)Lnet/minecraft/world/entity/Entity;", false, MT_O_OI, false);
            levelSetBlock3 = bindMethod(sym, cl, pub, diag, lvl, "setBlock",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z",
                false, MT_Z_OOOI, false);
            levelRemoveBlock = bindMethod(sym, cl, pub, diag, lvl, "removeBlock",
                "(Lnet/minecraft/core/BlockPos;Z)Z", false, MT_Z_OOZ, false);
            levelGetDefaultClockTime = bindMethod(sym, cl, pub, diag, lvl, "getDefaultClockTime",
                "()J", false, MT_J_O, false);
            levelGetSunAngle = bindMethod(sym, cl, pub, diag, lvl, "getSunAngle",
                "(F)F", false, MT_F_OF, false);
            levelGetRainLevel = bindMethod(sym, cl, pub, diag, lvl, "getRainLevel", "(F)F", false, MT_F_OF, false);
            levelGetThunderLevel = bindMethod(sym, cl, pub, diag, lvl, "getThunderLevel", "(F)F", false, MT_F_OF, false);
            levelKeyOverworld = readStaticOpt(sym, cl, diag, lvl, "OVERWORLD");
            levelKeyNether = readStaticOpt(sym, cl, diag, lvl, "NETHER");
            levelKeyEnd = readStaticOpt(sym, cl, diag, lvl, "END");
            resourceKeyIdentifier = bindMethod(sym, cl, pub, diag, "net/minecraft/resources/ResourceKey",
                "identifier", "()Lnet/minecraft/resources/Identifier;", false, MT_O_O, false);

            String bp = "net/minecraft/core/BlockPos";
            blockPosCtor = bindMethod(sym, cl, pub, diag, bp, "<init>", "(III)V", false, MT_O_III, false);
            blockPosAsLong = bindMethod(sym, cl, pub, diag, bp, "asLong", "()J", false, MT_J_O, false);

            String bsb = "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase";
            blockStateGetBlock = bindMethod(sym, cl, pub, diag, bsb, "getBlock",
                "()Lnet/minecraft/world/level/block/Block;", false, MT_O_O, false);
            blockStateIsAir = bindMethod(sym, cl, pub, diag, bsb, "isAir", "()Z", false, MT_Z_O, false);
            String blk = "net/minecraft/world/level/block/Block";
            blockStateById = bindMethod(sym, cl, pub, diag, blk, "stateById",
                "(I)Lnet/minecraft/world/level/block/state/BlockState;", true, MT_O_I, false);
            blockDefaultState = bindMethod(sym, cl, pub, diag, blk, "defaultBlockState",
                "()Lnet/minecraft/world/level/block/state/BlockState;", false, MT_O_O, false);
            blockGetStateDef = bindMethod(sym, cl, pub, diag, blk, "getStateDefinition",
                "()Lnet/minecraft/world/level/block/state/StateDefinition;", false, MT_O_O, false);
            stateDefPossibleStates = bindMethod(sym, cl, pub, diag,
                "net/minecraft/world/level/block/state/StateDefinition", "getPossibleStates",
                "()Lcom/google/common/collect/ImmutableList;", false, MT_O_O, false);

            blockRegistry = readStaticOpt(sym, cl, diag, Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "BLOCK");
            itemRegistry = readStaticOpt(sym, cl, diag, Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "ITEM");
            mobEffectRegistry = bindGetter(sym, cl, pub, diag, Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES,
                "MOB_EFFECT", true, MT_O_, false);
            String regCls = "net/minecraft/core/Registry";
            String holderCls = "net/minecraft/core/Holder";
            String meiCls = "net/minecraft/world/effect/MobEffectInstance";
            String livCls = "net/minecraft/world/entity/LivingEntity";
            registryGetById = bindMethod(sym, cl, pub, diag, regCls, "get",
                "(I)Ljava/util/Optional;", false, MT_O_OI, false);
            registryGetByIdKey = bindMethod(sym, cl, pub, diag, regCls, "get",
                "(Lnet/minecraft/resources/Identifier;)Ljava/util/Optional;", false, MT_O_OO, false);
            registryGetHolderById = bindMethod(sym, cl, pub, diag, regCls, "getHolder",
                "(I)Ljava/util/Optional;", false, MT_O_OI, false);
            idMapById = bindMethod(sym, cl, pub, diag, "net/minecraft/core/IdMap", "byId",
                "(I)Ljava/lang/Object;", false, MT_O_OI, false);
            registryWrapAsHolder = bindMethod(sym, cl, pub, diag, regCls, "wrapAsHolder",
                "(Ljava/lang/Object;)L" + holderCls + ";", false, MT_O_OO, false);
            holderDirect = bindMethod(sym, cl, pub, diag, holderCls, "direct",
                "(Ljava/lang/Object;)L" + holderCls + ";", true, MT_O_O, false);
            holderUnwrapKey = bindMethod(sym, cl, pub, diag, holderCls, "unwrapKey",
                "()Ljava/util/Optional;", false, MT_O_O, false);
            damageSourceGetEntity = bindMethod(sym, cl, pub, diag,
                "net/minecraft/world/damagesource/DamageSource", "getEntity",
                "()Lnet/minecraft/world/entity/Entity;", false, MT_O_O, false);
            livingAddEffect = bindMethod(sym, cl, pub, diag, livCls, "addEffect",
                "(L" + meiCls + ";)Z", false, MT_Z_OO, false);
            livingRemoveEffect = bindMethod(sym, cl, pub, diag, livCls, "removeEffect",
                "(L" + holderCls + ";)Z", false, MT_Z_OO, false);
            MethodType mtMei5 = MethodType.methodType(
                Object.class, Object.class, int.class, int.class, boolean.class, boolean.class);
            MethodHandle cMei5 = bindMethod(sym, cl, pub, diag, meiCls, "<init>",
                "(L" + holderCls + ";IIZZ)V", false, mtMei5, false);
            MethodHandle cMei3 = bindMethod(sym, cl, pub, diag, meiCls, "<init>",
                "(L" + holderCls + ";II)V", false, MT_O_OII, false);
            if ((cMei5 == null || cMei3 == null) && clsHolder != null) {
                Class<?> clsMei = loadClassOpt(sym, cl, meiCls, diag);
                if (clsMei != null) {
                    if (cMei5 == null) {
                        cMei5 = bindPublicCtorOpt(pub, diag, clsMei,
                            MethodType.methodType(void.class, clsHolder, int.class, int.class, boolean.class, boolean.class),
                            mtMei5);
                    }
                    if (cMei3 == null) {
                        cMei3 = bindPublicCtorOpt(pub, diag, clsMei,
                            MethodType.methodType(void.class, clsHolder, int.class, int.class),
                            MT_O_OII);
                    }
                }
            }
            effectCtor5 = cMei5;
            effectCtor3 = cMei3;
            idTryParse = bindMethod(sym, cl, pub, diag, "net/minecraft/resources/Identifier", "tryParse",
                "(Ljava/lang/String;)Lnet/minecraft/resources/Identifier;", true, MT_O_O, false);
            String reg = "net/minecraft/core/Registry";
            registryContainsKey = bindMethod(sym, cl, pub, diag, reg, "containsKey",
                "(Lnet/minecraft/resources/Identifier;)Z", false, MT_Z_OO, false);
            registryGetValue = bindMethod(sym, cl, pub, diag, reg, "getValue",
                "(Lnet/minecraft/resources/Identifier;)Ljava/lang/Object;", false, MT_O_OO, false);
            registryGetKey = bindMethod(sym, cl, pub, diag, reg, "getKey",
                "(Ljava/lang/Object;)Lnet/minecraft/resources/Identifier;", false, MT_O_OO, false);

            chunkGetPos = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/chunk/ChunkAccess",
                "getPos", "()Lnet/minecraft/world/level/ChunkPos;", false, MT_O_O, false);
            chunkPosX = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/ChunkPos", "x", "()I", false, MT_I_O, false);
            chunkPosZ = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/ChunkPos", "z", "()I", false, MT_I_O, false);

            String ent = "net/minecraft/world/entity/Entity";
            entityGetId = bindMethod(sym, cl, pub, diag, ent, "getId", "()I", false, MT_I_O, false);
            entityGetUuid = bindMethod(sym, cl, pub, diag, ent, "getUUID", "()Ljava/util/UUID;", false, MT_O_O, false);
            entityGetScoreboardName = bindMethod(sym, cl, pub, diag, ent, "getScoreboardName",
                "()Ljava/lang/String;", false, MT_O_O, false);
            entityLevel = bindMethod(sym, cl, pub, diag, ent, "level",
                "()Lnet/minecraft/world/level/Level;", false, MT_O_O, false);
            entityGetX = bindMethod(sym, cl, pub, diag, ent, "getX", "()D", false, MT_D_O, false);
            entityGetY = bindMethod(sym, cl, pub, diag, ent, "getY", "()D", false, MT_D_O, false);
            entityGetZ = bindMethod(sym, cl, pub, diag, ent, "getZ", "()D", false, MT_D_O, false);
            entityGetEyeY = bindMethod(sym, cl, pub, diag, ent, "getEyeY", "()D", false, MT_D_O, false);
            entityGetYRot = bindMethod(sym, cl, pub, diag, ent, "getYRot", "()F", false, MT_F_O, false);
            entityGetXRot = bindMethod(sym, cl, pub, diag, ent, "getXRot", "()F", false, MT_F_O, false);
            entityIsShiftKeyDown = bindMethod(sym, cl, pub, diag, ent, "isShiftKeyDown", "()Z", false, MT_Z_O, false);

            livingGetMainHandItem = bindMethod(sym, cl, pub, diag, "net/minecraft/world/entity/LivingEntity",
                "getMainHandItem", "()Lnet/minecraft/world/item/ItemStack;", false, MT_O_O, false);
            String pl = "net/minecraft/world/entity/player/Player";
            playerGetInventory = bindMethod(sym, cl, pub, diag, pl, "getInventory",
                "()Lnet/minecraft/world/entity/player/Inventory;", false, MT_O_O, false);
            playerContainerMenu = bindGetter(sym, cl, pub, diag, pl, "containerMenu", false, MT_O_O, false);
            playerInventoryMenu = bindGetter(sym, cl, pub, diag, pl, "inventoryMenu", false, MT_O_O, false);
            playerDrop = bindMethod(sym, cl, pub, diag, pl, "drop",
                "(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/entity/item/ItemEntity;",
                false, MT_O_OOZ, false);
            playerIsCreative = bindMethod(sym, cl, pub, diag, pl, "isCreative", "()Z", false, MT_Z_O, false);
            playerGetAbilities = bindMethod(sym, cl, pub, diag, pl, "getAbilities",
                "()Lnet/minecraft/world/entity/player/Abilities;", false, MT_O_O, false);
            abilitiesInstabuild = bindGetter(sym, cl, pub, diag,
                "net/minecraft/world/entity/player/Abilities", "instabuild", false, MT_Z_O, false);
            spGameModeMethod = bindMethod(sym, cl, pub, diag, "net/minecraft/server/level/ServerPlayer",
                "gameMode", "()Lnet/minecraft/world/level/GameType;", false, MT_O_O, false);
            gameTypeGetId = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/GameType",
                "getId", "()I", false, MT_I_O, false);

            String inv = "net/minecraft/world/entity/player/Inventory";
            invGetSelectedSlot = bindMethod(sym, cl, pub, diag, inv, "getSelectedSlot", "()I", false, MT_I_O, false);
            invSetSelectedSlot = bindMethod(sym, cl, pub, diag, inv, "setSelectedSlot", "(I)V", false, MT_V_OI, false);
            invGetContainerSize = bindMethod(sym, cl, pub, diag, inv, "getContainerSize", "()I", false, MT_I_O, false);
            invGetItem = bindMethod(sym, cl, pub, diag, inv, "getItem",
                "(I)Lnet/minecraft/world/item/ItemStack;", false, MT_O_OI, false);
            invSetItem = bindMethod(sym, cl, pub, diag, inv, "setItem",
                "(ILnet/minecraft/world/item/ItemStack;)V", false, MT_V_OIO, false);

            String menu = "net/minecraft/world/inventory/AbstractContainerMenu";
            menuGetCarried = bindMethod(sym, cl, pub, diag, menu, "getCarried",
                "()Lnet/minecraft/world/item/ItemStack;", false, MT_O_O, false);
            menuSetCarried = bindMethod(sym, cl, pub, diag, menu, "setCarried",
                "(Lnet/minecraft/world/item/ItemStack;)V", false, MT_V_OO, false);
            menuBroadcastChanges = bindMethod(sym, cl, pub, diag, menu, "broadcastChanges",
                "()V", false, MT_V_O, false);
            menuStillValid = bindMethod(sym, cl, pub, diag, menu, "stillValid",
                "(Lnet/minecraft/world/entity/player/Player;)Z", false, MT_Z_OO, false);

            String stk = "net/minecraft/world/item/ItemStack";
            itemStackEmpty = readStaticOpt(sym, cl, diag, stk, "EMPTY");
            itemStackCtorItemCount = bindMethod(sym, cl, pub, diag, stk, "<init>",
                "(Lnet/minecraft/world/level/ItemLike;I)V", false, MT_O_OI, false);
            itemStackIsEmpty = bindMethod(sym, cl, pub, diag, stk, "isEmpty", "()Z", false, MT_Z_O, false);
            itemStackGetItem = bindMethod(sym, cl, pub, diag, stk, "getItem",
                "()Lnet/minecraft/world/item/Item;", false, MT_O_O, false);
            itemStackGetCount = bindMethod(sym, cl, pub, diag, stk, "getCount", "()I", false, MT_I_O, false);
            itemStackGetComponentsPatch = bindMethod(sym, cl, pub, diag, stk, "getComponentsPatch",
                "()Lnet/minecraft/core/component/DataComponentPatch;", false, MT_O_O, false);
            itemStackGetEnchantments = bindMethod(sym, cl, pub, diag, stk, "getEnchantments",
                "()Lnet/minecraft/world/item/enchantment/ItemEnchantments;", false, MT_O_O, false);
            enchantmentsEntrySet = bindMethod(sym, cl, pub, diag,
                "net/minecraft/world/item/enchantment/ItemEnchantments", "entrySet",
                "()Ljava/util/Set;", false, MT_O_O, false);
            itemInstanceGetMaxStack = bindMethod(sym, cl, pub, diag, "net/minecraft/world/item/ItemInstance",
                "getMaxStackSize", "()I", false, MT_I_O, false);
            itemGetDefaultMaxStack = bindMethod(sym, cl, pub, diag, "net/minecraft/world/item/Item",
                "getDefaultMaxStackSize", "()I", false, MT_I_O, false);
            String dcp = "net/minecraft/core/component/DataComponentPatch";
            dataComponentPatchEmpty = readStaticOpt(sym, cl, diag, dcp, "EMPTY");
            dataComponentPatchIsEmpty = bindMethod(sym, cl, pub, diag, dcp, "isEmpty", "()Z", false, MT_Z_O, false);

            String spgm = Mc26PatchPlan.CLS_SERVER_PLAYER_GAME_MODE;
            spgmLevel = bindGetter(sym, cl, spgmPriv, diag, spgm, "level", false, MT_O_O, false);
            spgmPlayer = bindGetter(sym, cl, spgmPriv, diag, spgm, "player", false, MT_O_O, false);
            spgmIsCreative = bindMethod(sym, cl, pub, diag, spgm, "isCreative", "()Z", false, MT_Z_O, false);
            spgmUseItemOn = bindMethod(sym, cl, pub, diag, spgm, "useItemOn",
                Mc26PatchPlan.DESC_USE_ITEM_ON, false, MT_O_OOOOOO, false);
            String ir = "net/minecraft/world/InteractionResult";
            resConsume = readStaticOpt(sym, cl, diag, ir, "CONSUME");
            resFail = readStaticOpt(sym, cl, diag, ir, "FAIL");
            String bhr = "net/minecraft/world/phys/BlockHitResult";
            bhrGetBlockPos = bindMethod(sym, cl, pub, diag, bhr, "getBlockPos",
                "()Lnet/minecraft/core/BlockPos;", false, MT_O_O, false);
            bhrGetDirection = bindMethod(sym, cl, pub, diag, bhr, "getDirection",
                "()Lnet/minecraft/core/Direction;", false, MT_O_O, false);
            dirGet3DDataValue = bindMethod(sym, cl, pub, diag, "net/minecraft/core/Direction",
                "get3DDataValue", "()I", false, MT_I_O, false);
            String uoc = "net/minecraft/world/item/context/UseOnContext";
            uocGetLevel = bindMethod(sym, cl, pub, diag, uoc, "getLevel",
                "()Lnet/minecraft/world/level/Level;", false, MT_O_O, false);
            uocGetClickedPos = bindMethod(sym, cl, pub, diag, uoc, "getClickedPos",
                "()Lnet/minecraft/core/BlockPos;", false, MT_O_O, false);
            uocGetClickedFace = bindMethod(sym, cl, pub, diag, uoc, "getClickedFace",
                "()Lnet/minecraft/core/Direction;", false, MT_O_O, false);
            MethodHandle hasCh = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/LevelReader",
                "hasChunk", "(II)Z", false, MT_Z_OII, false);
            if (hasCh == null) {
                hasCh = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/Level",
                    "hasChunk", "(II)Z", false, MT_Z_OII, false);
            }
            levelHasChunk = hasCh;
            chunkGetBlockEntities = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/chunk/LevelChunk",
                "getBlockEntities", "()Ljava/util/Map;", false, MT_O_O, false);

            sgplPlayer = bindGetter(sym, cl, pub, diag, Mc26PatchPlan.CLS_SERVER_GAME_PACKET_LISTENER,
                "player", false, MT_O_O, false);
            pktCustomPayload = bindMethod(sym, cl, pub, diag,
                "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", "payload",
                "()Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;", false, MT_O_O, false);
            customPayloadType = bindMethod(sym, cl, pub, diag,
                "net/minecraft/network/protocol/common/custom/CustomPacketPayload", "type",
                "()Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$Type;", false, MT_O_O, false);
            customPayloadTypeId = bindMethod(sym, cl, pub, diag,
                "net/minecraft/network/protocol/common/custom/CustomPacketPayload$Type", "id",
                "()Lnet/minecraft/resources/Identifier;", false, MT_O_O, false);
            clsDiscardedPayload = loadClassOpt(sym, cl,
                "net/minecraft/network/protocol/common/custom/DiscardedPayload", diag);
            discardedPayloadData = bindMethod(sym, cl, pub, diag,
                "net/minecraft/network/protocol/common/custom/DiscardedPayload", "data",
                "()[B", false, MT_O_O, false);

            String ca = "net/minecraft/world/level/chunk/ChunkAccess";
            String lcs = "net/minecraft/world/level/chunk/LevelChunkSection";
            String pc = "net/minecraft/world/level/chunk/PalettedContainer";
            String pcDataCls = pc + "$Data";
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
            clsChunkAccess = loadClassOpt(sym, cl, ca, diag);
            clsChunkPos = loadClassOpt(sym, cl, "net/minecraft/world/level/ChunkPos", diag);
            clsSingleValuePalette = loadClassOpt(sym, cl, svp, diag);
            clsLinearPalette = loadClassOpt(sym, cl, lp, diag);
            clsHashMapPalette = loadClassOpt(sym, cl, hmp, diag);
            clsGlobalPalette = loadClassOpt(sym, cl, gp, diag);
            levelGetChunkSource = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/LevelAccessor",
                "getChunkSource", "()Lnet/minecraft/world/level/chunk/ChunkSource;", false, MT_O_O, false);
            chunkSourceGetChunkNow = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/chunk/ChunkSource",
                "getChunkNow", "(II)Lnet/minecraft/world/level/chunk/LevelChunk;", false, MT_O_OII, false);
            levelGetLightEngine = bindMethod(sym, cl, pub, diag, lvl, "getLightEngine",
                "()L" + lle + ";", false, MT_O_O, false);
            lightEngineGetLayerListener = bindMethod(sym, cl, pub, diag, lle, "getLayerListener",
                "(L" + ll + ";)L" + llel + ";", false, MT_O_OO, false);
            layerLightGetDataLayerData = bindMethod(sym, cl, pub, diag, llel, "getDataLayerData",
                "(L" + spCls + ";)L" + dl + ";", false, MT_O_OO, false);
            layerLightGetLightValue = bindMethod(sym, cl, pub, diag, llel, "getLightValue",
                "(Lnet/minecraft/core/BlockPos;)I", false, MT_I_OO, false);
            sectionPosOf3 = bindMethod(sym, cl, pub, diag, spCls, "of", "(III)L" + spCls + ";", true, MT_O_III, false);
            lightLayerSky = readStaticOpt(sym, cl, diag, ll, "SKY");
            lightLayerBlock = readStaticOpt(sym, cl, diag, ll, "BLOCK");
            chunkGetSections = bindMethod(sym, cl, pub, diag, ca, "getSections", "()[L" + lcs + ";", false, MT_O_O, false);
            chunkGetMinSectionY = bindMethod(sym, cl, pub, diag, "net/minecraft/world/level/LevelHeightAccessor",
                "getMinSectionY", "()I", false, MT_I_O, false);
            chunkGetMinY = bindMethod(sym, cl, pub, diag, ca, "getMinY", "()I", false, MT_I_O, false);
            levelGetMinY = bindMethod(sym, cl, pub, diag, lvl, "getMinY", "()I", false, MT_I_O, false);
            sectionHasOnlyAir = bindMethod(sym, cl, pub, diag, lcs, "hasOnlyAir", "()Z", false, MT_Z_O, false);
            sectionGetStates = bindMethod(sym, cl, pub, diag, lcs, "getStates", "()L" + pc + ";", false, MT_O_O, false);
            pcData = bindGetter(sym, cl, privateLookupFor(sym, cl, pc, diag), diag, pc, "data", false, MT_O_O, false);
            MethodHandles.Lookup pcDataPriv = privateLookupFor(sym, cl, pcDataCls, diag);
            MethodHandle pds = bindMethod(sym, cl, pcDataPriv, diag, pcDataCls, "storage",
                "()L" + bs + ";", false, MT_O_O, false);
            pcDataStorage = pds != null ? pds : bindGetter(sym, cl, pcDataPriv, diag, pcDataCls, "storage", false, MT_O_O, false);
            MethodHandle pdp = bindMethod(sym, cl, pcDataPriv, diag, pcDataCls, "palette",
                "()L" + pal + ";", false, MT_O_O, false);
            pcDataPalette = pdp != null ? pdp : bindGetter(sym, cl, pcDataPriv, diag, pcDataCls, "palette", false, MT_O_O, false);
            bitStorageGetBits = bindMethod(sym, cl, pub, diag, bs, "getBits", "()I", false, MT_I_O, false);
            bitStorageGetRaw = bindMethod(sym, cl, pub, diag, bs, "getRaw", "()[J", false, MT_JA_O, false);
            paletteGetSize = bindMethod(sym, cl, pub, diag, pal, "getSize", "()I", false, MT_I_O, false);
            paletteValueFor = bindMethod(sym, cl, pub, diag, pal, "valueFor", "(I)Ljava/lang/Object;", false, MT_O_OI, false);
            singlePaletteValue = bindGetter(sym, cl, privateLookupFor(sym, cl, svp, diag), diag,
                svp, "value", false, MT_O_O, false);
            MethodHandles.Lookup lpPriv = privateLookupFor(sym, cl, lp, diag);
            linearPaletteValues = bindGetter(sym, cl, lpPriv, diag, lp, "values", false, MT_O_O, false);
            linearPaletteSize = bindGetter(sym, cl, lpPriv, diag, lp, "size", false, MT_I_O, false);
            hashMapPaletteEntries = bindMethod(sym, cl, pub, diag, hmp, "getEntries",
                "()Ljava/util/List;", false, MT_O_O, false);
            MethodHandles.Lookup dlPriv = privateLookupFor(sym, cl, dl, diag);
            dataLayerData = bindGetter(sym, cl, dlPriv, diag, dl, "data", false, MT_BA_O, false);
            dataLayerDefaultValue = bindGetter(sym, cl, dlPriv, diag, dl, "defaultValue", false, MT_I_O, false);
            dataLayerGetData = bindMethod(sym, cl, pub, diag, dl, "getData", "()[B", false, MT_BA_O, false);
            dataLayerIsEmpty = bindMethod(sym, cl, pub, diag, dl, "isEmpty", "()Z", false, MT_Z_O, false);
            dataLayerIsHomogenous = bindMethod(sym, cl, pub, diag, dl, "isDefinitelyHomogenous", "()Z", false, MT_Z_O, false);
            dataLayerGet = bindMethod(sym, cl, pub, diag, dl, "get", "(III)I", false, MT_I_OIII, false);
            blockStateRegistry = readStaticOpt(sym, cl, diag, blk, "BLOCK_STATE_REGISTRY");
            idMapGetId = bindMethod(sym, cl, pub, diag, "net/minecraft/core/IdMap", "getId",
                "(Ljava/lang/Object;)I", false, MT_I_OO, false);
            soundEventRegistry = readStaticOpt(sym, cl, diag, Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "SOUND_EVENT");
            dataComponentTypeRegistry = readStaticOpt(sym, cl, diag,
                Mc26PatchPlan.CLS_BUILT_IN_REGISTRIES, "DATA_COMPONENT_TYPE");

            String contCls = "net/minecraft/world/Container";
            String wContCls = "net/minecraft/world/WorldlyContainer";
            String dirCls = "net/minecraft/core/Direction";
            clsContainer = loadClassOpt(sym, cl, contCls, diag);
            clsWorldlyContainer = loadClassOpt(sym, cl, wContCls, diag);
            hopperGetContainerAt = bindMethod(sym, cl, pub, diag,
                "net/minecraft/world/level/block/entity/HopperBlockEntity", "getContainerAt",
                "(L" + lvl + ";L" + bp + ";)L" + contCls + ";", true, MT_O_OO, false);
            levelGetBlockEntity = bindMethod(sym, cl, pub, diag, lvl, "getBlockEntity",
                "(L" + bp + ";)Lnet/minecraft/world/level/block/entity/BlockEntity;", false, MT_O_OO, false);
            levelUpdateNeighbourForOutputSignal = bindMethod(sym, cl, pub, diag, lvl,
                "updateNeighbourForOutputSignal", "(L" + bp + ";L" + blk + ";)V", false, MT_V_OOO, false);
            dirFrom3DDataValue = bindMethod(sym, cl, pub, diag, dirCls, "from3DDataValue",
                "(I)L" + dirCls + ";", true, MT_O_I, false);
            contGetSize = bindMethod(sym, cl, pub, diag, contCls, "getContainerSize", "()I", false, MT_I_O, false);
            contGetItem = bindMethod(sym, cl, pub, diag, contCls, "getItem", "(I)L" + stk + ";", false, MT_O_OI, false);
            contSetItem = bindMethod(sym, cl, pub, diag, contCls, "setItem", "(IL" + stk + ";)V", false, MT_V_OIO, false);
            contRemoveItem = bindMethod(sym, cl, pub, diag, contCls, "removeItem", "(II)L" + stk + ";", false, MT_O_OII, false);
            contCanPlaceItem = bindMethod(sym, cl, pub, diag, contCls, "canPlaceItem",
                "(IL" + stk + ";)Z", false, MT_Z_OIO, false);
            contGetMaxStackSizeStack = bindMethod(sym, cl, pub, diag, contCls, "getMaxStackSize",
                "(L" + stk + ";)I", false, MT_I_OO, false);
            contSetChanged = bindMethod(sym, cl, pub, diag, contCls, "setChanged", "()V", false, MT_V_O, false);
            wContGetSlotsForFace = bindMethod(sym, cl, pub, diag, wContCls, "getSlotsForFace",
                "(L" + dirCls + ";)[I", false, MT_IA_OO, false);
            wContCanPlaceItemThroughFace = bindMethod(sym, cl, pub, diag, wContCls, "canPlaceItemThroughFace",
                "(IL" + stk + ";L" + dirCls + ";)Z", false, MT_Z_OIOO, false);
            wContCanTakeItemThroughFace = bindMethod(sym, cl, pub, diag, wContCls, "canTakeItemThroughFace",
                "(IL" + stk + ";L" + dirCls + ";)Z", false, MT_Z_OIOO, false);
            itemStackSetCount = bindMethod(sym, cl, pub, diag, stk, "setCount", "(I)V", false, MT_V_OI, false);
            itemStackIsSameItemSameComponents = bindMethod(sym, cl, pub, diag, stk, "isSameItemSameComponents",
                "(L" + stk + ";L" + stk + ";)Z", true, MT_Z_OO, false);
            itemStackApplyComponentsAndValidate = bindMethod(sym, cl, pub, diag, stk, "applyComponentsAndValidate",
                "(L" + dcp + ";)V", false, MT_V_OO, false);
            itemStackApplyComponents = bindMethod(sym, cl, pub, diag, stk, "applyComponents",
                "(L" + dcp + ";)V", false, MT_V_OO, false);

            coreBound = (serverGetPlayerList != null || levelSetBlock3 != null || blockPosAsLong != null);
        }
    }
}