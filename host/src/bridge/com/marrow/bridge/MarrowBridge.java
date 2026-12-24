package com.marrow.bridge;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collector;
import java.util.stream.Stream;

/**
 * Unified bootstrap-classloader hook trampoline for Marrow across Minecraft 1.7.10, 1.21.1, and 26.1.2.
 *
 * <p>Compiled with {@code --release 8} against {@code java.base} only so transformed vanilla classes
 * can invoke it regardless of classloader or module boundaries. Combines the modern bridge surface
 * with the legacy 1.7.10 callbacks and publishes all five v2 dual-domain ring base addresses.
 */
public final class MarrowBridge {
    public static final int OUT_CANCEL_EVENT = 1 << 0;
    public static final int OUT_CANCEL_INTERACT = 1 << 11;
    /** Canonical hook bit mirroring {@code HostAbi.HOOK_COMBAT_DAMAGE}. */
    public static final long HOOK_COMBAT_DAMAGE_BIT = 1L << 34;
    /** Canonical hook bit mirroring {@code HostAbi.HOOK_COMMAND_EXEC}. */
    public static final long HOOK_COMMAND_EXEC_BIT = 1L << 39;

    private static final long MAX_LOGGED_ERRORS = 16L;
    private static final double[] FULL_CUBE = { 0d, 0d, 0d, 16d, 16d, 16d };
    private static final float DEFAULT_FOV_DEG = 70.0f;

    public static volatile long activeHooksMask;
    public static volatile long frameAddr;
    public static volatile long eventRingAddr;
    public static volatile long cmdRingAddr;
    public static volatile long packetArenaAddr;

    // Dual-domain v2 SPSC ring addresses (mirroring HostFrame 0x3D0..0x3F0).
    public static volatile long clientEventRingAddr;
    public static volatile long serverEventRingAddr;
    public static volatile long clientCmdRingAddr;
    public static volatile long serverCmdRingAddr;
    public static volatile long diagRingAddr;

    public static volatile ByteBuffer frameView;
    public static volatile Dispatcher dispatcher;
    public static volatile ExtraDispatcher extraDispatcher;
    public static volatile Bridge26 bridge26;
    public static volatile Hooks17 hooks17;
    public static volatile GbufferListener gbufferListener;
    /** Optional direct draw-scoped G-buffer listener registered by {@code ShaderGbufferBridge}. */
    public static volatile GbufferListener gbufferDrawListener;
    public static volatile ErrorSink errorSink;
    /** Optional wrapper invoked by patched {@code DefaultAttributes.<clinit>} before storing {@code SUPPLIERS}. */
    public static volatile DefaultAttributesWrapper defaultAttributesWrapper;
    /** Optional wrapper invoked by patched {@code CustomPacketPayload.codec} after collecting the vanilla map. */
    public static volatile CustomPayloadCodecMapWrapper customPayloadCodecMapWrapper;
    /** Optional hook invoked by patched {@code KeyMapping} / {@code KeyBinding} reset and conflict checks. */
    public static volatile KeybindHook keybindHook;
    /** Optional hook invoked by patched 1.21.1 world-load acceleration trampolines. */
    public static volatile WorldLoadHook worldLoadHook;
    /** Retained fallback invoker so already-patched {@code MinecraftServer} methods keep running across uninstall. */
    private static volatile WorldLoadHook worldLoadFallback;
    /** Optional 1.21.1 listener for per-vertex {@code mc_Entity} sidecar VBO recording and lifecycle. */
    public static volatile ChunkEntityHook21 chunkEntityHook21;
    /** Retained fallback invokers so in-flight 1.21.1 section compiles complete cleanly across uninstall. */
    private static volatile SectionCompilerFallback21 sectionCompilerFallback21;
    /** Fast gate skipping {@code VertexBuffer.upload}/{@code close} dispatch when no sidecar work is active. */
    public static volatile boolean chunkEntityUploadActive = false;

    private static final AtomicLong ERROR_COUNT = new AtomicLong();
    private static volatile Throwable lastError;

    private static volatile double[][] shapeBoxes = new double[0][];
    public static volatile int shapeGeneration;
    public static volatile int fogOverrideRgba;
    public static volatile boolean hasRenderLayers;
    public static volatile boolean suppressVanillaClouds = false;
    private static volatile boolean shaderDisableOldLighting = false;
    public static volatile boolean gbufferInterceptActive = false;
    /** True when the patched client swaps programs around draw calls instead of inside {@code _glUseProgram}. */
    public static volatile boolean gbufferDrawScopedSwap = false;
    /** True strictly while a draw-scoped program swap ({@code V -> P}) awaits restoration in {@link #onAfterDraw()}. */
    public static volatile boolean gbufferDrawSwapped = false;
    /** True while main-FBO redirection is held across {@code LevelRenderer.renderLevel}. */
    public static volatile boolean gbufferFboLockActive = false;
    private static final Object GBUFFER_LISTENER_LOCK = new Object();
    private static volatile boolean gbufferDrawDetachPending = false;
    private static volatile boolean gbufferRenderLevelPending = false;
    private static boolean gbufferDrawListenerTemporary = false;
    private static GbufferListener gbufferPendingDrawListener;
    private static GbufferListener gbufferDeferredDrawOwner;
    private static GbufferListener gbufferActiveDrawOwner;
    private static GbufferListener gbufferActiveRenderLevelOwner;
    private static int gbufferDrawEnterDepth;
    private static int gbufferRenderLevelEnterDepth;
    /** Right-anchored HUD exclusion edge in logical GUI pixels ({@code <= 0} disables tooltip clamping). */
    public static volatile int rightExclusionX;

    private static final AtomicInteger TOOLTIP17_ACTIVE = new AtomicInteger();
    private static volatile int tooltip17ActiveCount;
    private static volatile String tooltip17WidthFieldName;
    private static volatile Class<?> tooltip17WidthClass;
    private static volatile Field tooltip17WidthField;
    private static final ThreadLocal<int[]> TOOLTIP17_STATE = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[2];
        }
    };

    private static final ThreadLocal<int[]> ACTIVE_RENDER_LAYER = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }
    };

    /** Optional hook-error observer (for example, forwarding exceptions into the diag ring). */
    public interface ErrorSink {
        void onHookError(String hook, Throwable error);
    }

    /** Optional host-side wrapper for {@code DefaultAttributes.SUPPLIERS} during class initialization. */
    public interface DefaultAttributesWrapper {
        Map<?, ?> wrap(Map<?, ?> vanillaSuppliers);
    }

    /** Optional host-side wrapper for the {@code CustomPacketPayload.codec} lookup map. */
    public interface CustomPayloadCodecMapWrapper {
        Map<?, ?> wrap(Map<?, ?> vanillaCodecMap);
    }

    /** Optional host-side listener invoked by patched {@code KeyMapping} and {@code KeyBinding} hooks. */
    public interface KeybindHook {
        /** Invoked at the tail of {@code KeyMapping.resetMapping()} or {@code KeyBinding.resetKeyBindingArrayAndHash()}. */
        void onResetMapping();

        /**
         * Returns {@code true} when {@code KeyMapping.same(other)} should return {@code false}
         * immediately so Marrow-registered keybinds do not trigger false conflict highlights.
         */
        boolean shouldSuppressConflict(Object first, Object second);
    }

    /** Optional host-side listener invoked by patched 1.21.1 world-load acceleration hooks. */
    public interface WorldLoadHook {
        /** Returns {@code true} to defer {@code MinecraftServer.initializeKeyPair()} on unpublished integrated servers. */
        boolean shouldDeferKeyPair(Object server);
        /** Ensures the RSA keypair is initialized before {@code IntegratedServer.publishServer} opens a LAN port. */
        void onBeforePublishServer(Object server);
        /** Wraps {@code MinecraftServer.prepareLevels(ChunkProgressListener)} with save/restore of {@code spawnChunkRadius}. */
        void invokePrepareLevels(Object server, Object listener);
        /** Wraps {@code MinecraftServer.waitUntilNextTick()} inside {@code prepareLevels}. */
        void invokePrepareLevelsWait(Object server);
        /** Marks the start of {@code Minecraft.doWorldLoad}. */
        void onDoWorldLoadStart();
        /** Sleeps during {@code Minecraft.doWorldLoad}'s server-ready poll loop. */
        void sleepWorldLoadPoll(long millis) throws InterruptedException;
        /** Increments the {@code Can't keep up!} counter in {@code MinecraftServer.runServer}. */
        void onServerCantKeepUp();
        /** Replaces {@code WorldLoader.load(...)} in singleplayer 1.21.1 world-load flows. */
        CompletableFuture<?> invokeWorldLoaderLoad(
            Object initConfig, Object dataSupplier, Object resultFactory, Executor backgroundExecutor, Executor gameExecutor
        );
    }

    /**
     * Listener installed by the Minecraft 1.21.1 adapter to record per-vertex {@code mc_Entity}
     * sidecar attributes during {@code SectionCompiler.compile} and manage VBO lifecycle on
     * {@code VertexBuffer.upload} and {@code VertexBuffer.close}.
     */
    public interface ChunkEntityHook21 {
        void renderLiquid(
            Object dispatcher, Object pos, Object level, Object consumer, Object blockState, Object fluidState
        ) throws Throwable;

        void renderBatched(
            Object dispatcher, Object blockState, Object pos, Object level,
            Object poseStack, Object consumer, boolean checkSides, Object random
        ) throws Throwable;

        Object buildMesh(Object bufferBuilder) throws Throwable;

        void onVertexBufferUploadHead(Object vertexBuffer, Object meshData);

        void onVertexBufferUploadTail(Object vertexBuffer);

        void onVertexBufferClose(Object vertexBuffer);
    }

    /** Immutable fallback invokers for {@code SectionCompiler.compile} redirects when no hook is installed. */
    public static final class SectionCompilerFallback21 {
        public final Class<?> dispatcherClass;
        public final Class<?> bufferBuilderClass;
        public final MethodHandle renderLiquid;
        public final MethodHandle renderBatched;
        public final MethodHandle buildMesh;

        public SectionCompilerFallback21(
            Class<?> dispatcherClass,
            Class<?> bufferBuilderClass,
            MethodHandle renderLiquid,
            MethodHandle renderBatched,
            MethodHandle buildMesh
        ) {
            this.dispatcherClass = dispatcherClass;
            this.bufferBuilderClass = bufferBuilderClass;
            this.renderLiquid = renderLiquid;
            this.renderBatched = renderBatched;
            this.buildMesh = buildMesh;
        }
    }

    /** Primary version-neutral dispatcher registered by the Marrow host agent. */
    public interface Dispatcher {
        int onHook(long hookBit);
        void onInit(Object mc, int versionTag);
        void onTick(Object mc, int versionTag);
        void onShutdown(Object mc);
        void onResize(Object target, int w, int h);
        void onFrameBegin(Object mc);
        void onFrameEnd(Object mc);
        void onWorldPost(Object target, Object mv, Object proj, int versionTag);
        void onHud(Object target, float partialTick, int versionTag);
        void onServerTick(Object server);
        void onPlayerJoin(Object player);
        void onPlayerLeave(Object player);
        void onNetC2S(Object packet);

        /** Receives a client-to-server custom payload alongside its network handler. */
        default void onCustomPayloadC2sWithHandler(Object handler, Object packet) {
            onNetC2S(packet);
        }

        /** Receives a client-to-server custom payload together with its packet listener instance. */
        default void onNetC2SWithListener(Object listener, Object packet) {
            onCustomPayloadC2sWithHandler(listener, packet);
        }

        /**
         * Receives a server-to-client custom payload together with its client packet listener.
         * Returns {@code true} when consumed by Marrow to veto vanilla unknown-payload handling.
         */
        default boolean onNetS2C(Object listener, Object packet) {
            return false;
        }

        /** Receives a Minecraft 1.7.10 server-to-client custom payload alongside its network handler. */
        default void onCustomPayloadS2c17(Object handler, Object packet) {}

        /** Exits an active player block-destroy scope on every {@code destroyBlock} return path. */
        default void onDestroyBlockTail(int versionTag) {}

        /**
         * Returns {@code true} when vanilla {@code Block.playerDestroy} drops should be suppressed
         * for the current scoped break at {@code (level, pos)}.
         */
        default boolean shouldSuppressPlayerDestroy(Object level, Object pos, int versionTag) {
            return false;
        }

        /**
         * Called at {@code MinecraftServer.loadLevel} entry before spawn chunks load so stale
         * chunk-ingest records from a prior world are discarded without dropping new ones.
         */
        default void onBeforeWorldLoad(Object server, int versionTag) {}

        default int onBlockEvent(int kind, Object a, Object b, Object c, Object d, int tag) {
            return 0;
        }

        default void onChunkEvent(int kind, Object level, Object chunkOrPos, int tag) {}
        default void onWorldEvent(int hookBitIdx, Object server, int tag) {}
        default void onWorldRenderInstanced(Object target, Object mv, Object proj, int tag) {}
        default void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int tag) {}
        default void onRegisterContent(int tag) {}
        default void onCommandExec(Object source, String cmd, int tag) {}

        /**
         * Dispatches a command execution and returns {@code true} when a handler vetoes or consumes it.
         * Defaults to forwarding to {@link #onCommandExec(Object, String, int)} with {@code tag == 0}.
         */
        default boolean onCommandExecVeto(Object source, String command) {
            onCommandExec(source, command, 0);
            return false;
        }

        /** Dispatches a living-entity damage event and returns {@code true} to cancel it. */
        default boolean onCombatDamage(Object victim, Object damageSource, float amount) {
            return false;
        }

        /**
         * Dispatches a server-level living-entity damage event and returns {@code true} to cancel it.
         * Defaults to forwarding to {@link #onCombatDamage(Object, Object, float)}.
         */
        default boolean onCombatDamageServer(Object victim, Object serverLevel, Object damageSource, float amount) {
            return onCombatDamage(victim, damageSource, amount);
        }

        default byte[] queryAsset(long pathHash) {
            return null;
        }

        default byte[] queryClotSection(long sectionId) {
            return null;
        }

        default Object[] wrapPackSources(Object[] sources, int tag) {
            return sources;
        }

        default Object getProxyContainer(int defId, Object state, Object level, Object pos) {
            return null;
        }

        default void initBlockState(Object builder, int tag) {}

        default Object interactionResult(int code, int tag) {
            return null;
        }

        default int onBlockUse(int defId, Object state, Object level, Object pos, Object player, Object hit, int tag) {
            return 0;
        }

        default int onBlockInteract(
            int defId, Object stack, Object state, Object level, Object pos,
            Object player, Object hand, Object hit, int tag
        ) {
            return 0;
        }

        default void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {}
        default void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {}

        default double[] getBlockShapeBox(int defId) {
            return null;
        }

        default int getBlockRenderLayer(Object block) {
            return 0;
        }

        /** Called at {@code ModelManager.reload} entry to open the reload deduplication window. */
        default void onModelReloadBegin() {}
    }

    /**
     * Optional callback interface for Minecraft 1.21.1 section-dirty, GUI render, and raw input
     * hooks, kept separate from {@link Dispatcher} for full Java 8 binary and source compatibility.
     */
    public interface ExtraDispatcher {
        default void onSectionDirty(Object levelRenderer, int sx, int sy, int sz, int versionTag) {}

        default void onGuiRender(Object gui, Object guiGraphics, Object deltaTracker, int versionTag) {}

        default boolean onKey(long window, int key, int scancode, int action, int mods) {
            return false;
        }

        default boolean onChar(long window, int codepoint, int mods) {
            return false;
        }

        default void onMouseMove(long window, double xpos, double ypos) {}

        default boolean onMouseButton(long window, int button, int action, int mods) {
            return false;
        }

        default boolean onScroll(long window, double dx, double dy) {
            return false;
        }
    }

    /**
     * Optional callback interface for Minecraft 26.1.2 hook trampolines, allowing patched game
     * classes loaded by isolated classloaders to invoke the host adapter exclusively through
     * the bootstrap {@link MarrowBridge} class. Uses {@code java.lang.Object} and primitives
     * only to preserve {@code java.base}-only linkage. Every method has a safe no-op default.
     */
    public interface Bridge26 {
        default void onMinecraftInit(Object mc) {}
        default void onClientTickHook(Object mc) {}
        default void onRunTickHead(Object mc, boolean advanceTime) {}
        default void onRunTickTail(Object mc, boolean advanceTime) {}
        default void onRenderFrameHead(Object mc, boolean renderLevel) {}
        default void onPreFlipFrame(Object mc) {}
        default void onRenderFrameTail(Object mc, boolean renderLevel) {}
        default void onResizeDisplay(Object mc) {}
        default void onMinecraftClose(Object mc) {}
        default void onSetLevel(Object mc, Object level) {}
        default boolean onStartUseItem(Object mc) { return false; }
        default void onLevelRenderTail(
            Object levelRenderer, Object deltaTracker, Object cameraRenderState, Object modelViewMatrix, Object chunkSectionsToRender
        ) {}
        default void onSectionDirty(Object levelRenderer, int sx, int sy, int sz) {}
        default void onSectionDirtyImmediate(Object levelRenderer, int sx, int sy, int sz, boolean immediate) {}
        default boolean onTerrainDraw(Object sections, Object group, Object sampler) { return false; }
        default void onGameRenderLevelHead(Object gameRenderer, Object deltaTracker) {}
        default void onGameRenderLevelTail(Object gameRenderer, Object deltaTracker) {}
        default void onExtractCamera(
            Object gameRenderer, Object deltaTracker, float partialTick, float fovPartialTick
        ) {}
        default void onGameRendererResize(Object gameRenderer, int width, int height) {}
        default float redirectGetFov(Object camera) { return DEFAULT_FOV_DEG; }
        default void onCameraUpdate(Object camera, Object deltaTracker) {}
        default void onCameraExtractRenderState(Object camera, Object cameraRenderState, float partialTick) {}
        default void redirectSetupPerspective(
            Object projection, float zNear, float zFar, float fov, float width, float height
        ) {}
        default void onHudCachePre(Object gui, Object graphics, Object deltaTracker) {}
        default void onGuiExtractTail(Object gui, Object graphics, Object deltaTracker) {}
        default boolean onKeyPress(Object handler, long window, int action, Object keyEvent) { return false; }
        default boolean onCharTyped(Object handler, long window, Object charEvent) { return false; }
        default void onMouseMove(Object handler, long window, double xpos, double ypos) {}
        default boolean onMouseButton(Object handler, long window, Object buttonInfo, int action) { return false; }
        default boolean onMouseScroll(Object handler, long window, double xoffset, double yoffset) { return false; }
        default void onWindowFocus(Object window, long handle, boolean focused) {}
        default void onWindowIconify(Object window, long handle, boolean iconified) {}
        default void onFramebufferResize(Object window, long handle, int width, int height) {}
        default void onServerLoadLevel(Object server) {}
        default void onServerTickHook(Object server, Object haveTime) {}
        default void onSaveEverything(Object server, boolean suppressLog, boolean flush, boolean forced) {}
        default void onStopServer(Object server) {}
        default void onServerLevelTick(Object serverLevel, Object haveTime) {}
        default void onBlockStateChange(Object serverLevel, Object pos, Object oldState, Object newState) {}
        default void onChunkLoad(Object serverLevel, Object chunk) {}
        default void onChunkUnload(Object serverLevel, Object chunk) {}
        default void onLevelSetBlock(Object level, Object pos, Object newState, int flags, int recursionLeft) {}
        default void onPlayerJoinHook(Object playerList, Object connection, Object serverPlayer, Object cookie) {}
        default void onPlayerLeaveHook(Object playerList, Object serverPlayer) {}
        default void onCustomPayload(Object listener, Object packet) {}
        default Object redirectUseItemOn(
            Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
        ) {
            return null;
        }
        default void onUseItemOnHead(
            Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
        ) {}
        default boolean onDestroyBlockHead(Object gameMode, Object pos) { return false; }
        default void onDestroyBlockTail(Object gameMode, Object pos) {}
        default void onRegisterContentHook() {}
        default void onModelReloadBegin(Object modelManager) {}
        default void onModelApplyTail(Object modelManager, Object reloadState) {}
        default void onComputeFogColor(
            Object fogRenderer, Object camera, float partialTick, Object level, int renderDistanceChunks, float darkenWorldAmount, Object outColor
        ) {}
        default void onSetupFog(
            Object fogRenderer, Object camera, int renderDistanceChunks, Object deltaTracker, float darkenWorldAmount, Object level
        ) {}
    }

    /** Legacy Minecraft 1.7.10 callback interface folded directly into {@link MarrowBridge}. */
    public interface Hooks17 {
        void onReloadResources(Object resourceManager, Object packList);
        void onRegisterBlocks(ClassLoader loader);
        void onRegisterItems(ClassLoader loader);
        void onWorldPre(Object entityRenderer, float partialTick);
        void onFogColor(Object entityRenderer, int rgba);
        void onBeforeDisplayCreate();
        void onChunkLoad(Object chunk);
        void onChunkUnload(Object chunk);

        default int onBlockInteract(Object player, Object world, Object stack, int x, int y, int z, int face) {
            return 0;
        }

        /** Called before 1.7.10 chunks deserialize so {@code WorldIdMap17} can reconcile first. */
        default void onWorldBeforeChunksLoad(Object saveDirOrServer) {}

        /** Called at {@code loadAllWorlds} entry before 1.7.10 worlds or chunks are created. */
        default void onWorldBeforeChunksLoad(Object server, String folderName) {
            onWorldBeforeChunksLoad(server);
        }

        /**
         * Called at {@code ItemInWorldManager.tryHarvestBlock(III)Z} entry on Minecraft 1.7.10.
         * Returns {@code true} to cancel the break ({@code tryHarvestBlock} returns {@code false}).
         */
        default boolean onTryHarvestBlock17Head(Object iiwm, int x, int y, int z) {
            return false;
        }

        /** Called on every {@code ItemInWorldManager.tryHarvestBlock(III)Z} exit on Minecraft 1.7.10. */
        default void onTryHarvestBlock17Tail() {}

        /**
         * Returns {@code true} when vanilla {@code Block.harvestBlock} drops should be suppressed
         * for the current scoped break at {@code (world, x, y, z)} on Minecraft 1.7.10.
         */
        default boolean shouldSuppressBlockDrops17(Object world, int x, int y, int z) {
            return false;
        }
    }

    /** Optional listener for G-buffer and render-type stage transitions. */
    public interface GbufferListener {
        default void onGbufferPhase(int stage, boolean enter) {}
        default void onGbufferRenderType(Object renderTypeOrName, boolean enter) {}
        default void onShadowPass121(
            Object levelRenderer,
            Object renderType,
            double camX,
            double camY,
            double camZ,
            Object modelView,
            Object projection
        ) {}

        /** Intercepts a vanilla {@code glUseProgram(program)} call while an intercept window is active. */
        default int onGlUseProgram(int program) {
            return program;
        }

        /** Intercepts a vanilla {@code glBindFramebuffer(target, fbo)} call while an intercept window is active. */
        default int onGlBindFramebuffer(int target, int fbo) {
            return fbo;
        }

        /** Returns {@code true} when {@code RenderTarget._bindWrite} for {@code renderTarget} should be skipped. */
        default boolean shouldSuppressBindWrite(Object renderTarget) {
            return false;
        }

        /** Invoked immediately before a vanilla draw call when draw-scoped G-buffer swapping is active. */
        default void onBeforeDraw() {}

        /** Invoked immediately after a vanilla draw call to restore the vanilla shader program. */
        default void onAfterDraw() {}

        /** Observes a vanilla {@code _glUniform1i(location, value)} upload while intercepting. */
        default void onGlUniform1i(int location, int value) {}

        /** Observes a vanilla {@code _glUniform3(location, FloatBuffer)} upload while intercepting. */
        default void onGlUniform3f(int location, FloatBuffer values) {}

        /** Observes a vanilla {@code _glUniform4(location, FloatBuffer)} upload while intercepting. */
        default void onGlUniform4f(int location, FloatBuffer values) {}

        /** Observes a vanilla {@code _glUniformMatrix4(location, transpose, FloatBuffer)} upload while intercepting. */
        default void onGlUniformMatrix4fv(int location, boolean transpose, FloatBuffer values) {}

        /** Invoked at {@code LevelRenderer.renderLevel} entry to hold FBO redirection across the world pass. */
        default void onRenderLevelBegin() {}

        /** Invoked at {@code LevelRenderer.renderLevel} exit (before {@code onWorldPost}) to release FBO redirection. */
        default void onRenderLevelEnd() {}

        /** Invalidates cached vanilla/pack uniform locations after a resource reload. */
        default void onInvalidateUniformCache() {}

        /** Sets or clears ({@code -1}) the active {@code MC_RENDER_STAGE_*} override. */
        default void onRenderStage(int mcRenderStage) {}

        /** Sets or clears the layer-derived {@code MC_RENDER_STAGE_*} for a render type. */
        default void onRenderType(Object renderTypeOrName, boolean enter) {}
    }

    private MarrowBridge() {}

    public static boolean isInteractCancelled(int outFlags) {
        return (outFlags & (OUT_CANCEL_EVENT | OUT_CANCEL_INTERACT)) != 0;
    }

    public static long errorCount() {
        return ERROR_COUNT.get();
    }

    public static Throwable lastError() {
        return lastError;
    }

    public static void resetErrorsForTest() {
        ERROR_COUNT.set(0L);
        lastError = null;
    }

    /** Returns {@code true} when an active shader pack suppresses vanilla cloud rendering. */
    public static boolean shouldSkipVanillaClouds() {
        return suppressVanillaClouds;
    }

    /** Sets whether an active shader pack disables vanilla directional block shading. */
    public static void setShaderDisableOldLighting(boolean disable) {
        shaderDisableOldLighting = disable;
    }

    /** Returns {@code true} when an active shader pack disables vanilla directional block shading. */
    public static boolean isShaderDisableOldLighting() {
        return shaderDisableOldLighting;
    }

    private static boolean isGbufferCleanupPendingLocked() {
        return gbufferDrawSwapped
            || gbufferFboLockActive
            || gbufferRenderLevelPending
            || gbufferDrawEnterDepth > 0
            || gbufferRenderLevelEnterDepth > 0;
    }

    private static GbufferListener activeGbufferCleanupOwnerLocked() {
        if (gbufferActiveDrawOwner != null) {
            return gbufferActiveDrawOwner;
        }
        if (gbufferActiveRenderLevelOwner != null) {
            return gbufferActiveRenderLevelOwner;
        }
        return gbufferDrawListener != null ? gbufferDrawListener : gbufferListener;
    }

    private static void finishPendingGbufferDetachLocked(GbufferListener expected) {
        if (!gbufferDrawDetachPending || isGbufferCleanupPendingLocked()) {
            return;
        }
        if (expected != null && gbufferDrawListener != expected) {
            return;
        }
        gbufferDrawListener = gbufferPendingDrawListener;
        gbufferDrawListenerTemporary = false;
        gbufferPendingDrawListener = null;
        gbufferDeferredDrawOwner = null;
        gbufferActiveDrawOwner = null;
        gbufferActiveRenderLevelOwner = null;
        gbufferDrawDetachPending = false;
    }

    private static void setGbufferRenderLevelStateLocked(boolean pending, boolean locked) {
        gbufferRenderLevelPending = pending;
        gbufferFboLockActive = locked;
        if (pending || locked) {
            if (gbufferActiveRenderLevelOwner == null && gbufferRenderLevelEnterDepth == 0) {
                gbufferActiveRenderLevelOwner = gbufferDrawListener != null ? gbufferDrawListener : gbufferListener;
            }
        } else {
            if (gbufferRenderLevelEnterDepth == 0) {
                gbufferActiveRenderLevelOwner = null;
            }
            if (gbufferDrawDetachPending) {
                finishPendingGbufferDetachLocked(null);
            }
        }
    }

    /** Returns {@code true} while a draw-listener detach or replacement waits for active render cleanup. */
    public static boolean isGbufferDrawDetachPending() {
        return gbufferDrawDetachPending;
    }

    /** Returns {@code true} while a listener holds a pending render-level lock awaiting activation or cleanup. */
    public static boolean isGbufferRenderLevelPending() {
        return gbufferRenderLevelPending;
    }

    /** Updates {@link #gbufferDrawSwapped} and completes any deferred listener detach once idle. */
    public static void setGbufferDrawSwapped(boolean swapped) {
        if (gbufferDrawSwapped == swapped && (swapped || !gbufferDrawDetachPending)) {
            return;
        }
        if (swapped) {
            gbufferDrawSwapped = true;
            return;
        }
        synchronized (GBUFFER_LISTENER_LOCK) {
            gbufferDrawSwapped = false;
            if (gbufferDrawEnterDepth == 0) {
                gbufferActiveDrawOwner = null;
            }
            if (gbufferDrawDetachPending) {
                finishPendingGbufferDetachLocked(null);
            }
        }
    }

    /** Updates {@link #gbufferFboLockActive} and completes any deferred listener detach once idle. */
    public static void setGbufferFboLockActive(boolean locked) {
        if (gbufferFboLockActive == locked && (locked || !gbufferDrawDetachPending)) {
            return;
        }
        synchronized (GBUFFER_LISTENER_LOCK) {
            setGbufferRenderLevelStateLocked(gbufferRenderLevelPending, locked);
        }
    }

    /** Updates pending render-level cleanup tracking and completes any deferred listener detach once idle. */
    public static void setGbufferRenderLevelPending(boolean pending) {
        if (gbufferRenderLevelPending == pending && (pending || !gbufferDrawDetachPending)) {
            return;
        }
        synchronized (GBUFFER_LISTENER_LOCK) {
            setGbufferRenderLevelStateLocked(pending, gbufferFboLockActive);
        }
    }

    /**
     * Atomically updates pending and active render-level lock tracking without introducing an idle
     * window between states. When {@code owner} is non-null, setting either flag requires
     * {@code owner} to match the current render-level or draw owner, and clearing ignores calls
     * from a different active owner.
     */
    public static void setGbufferRenderLevelState(GbufferListener owner, boolean pending, boolean locked) {
        if (owner == null && gbufferRenderLevelPending == pending && gbufferFboLockActive == locked
                && (pending || locked || !gbufferDrawDetachPending)) {
            return;
        }
        synchronized (GBUFFER_LISTENER_LOCK) {
            if (owner != null) {
                GbufferListener currentOwner = gbufferActiveRenderLevelOwner != null
                    ? gbufferActiveRenderLevelOwner
                    : gbufferDrawListener;
                if (pending || locked) {
                    if (currentOwner != owner) {
                        return;
                    }
                } else if (currentOwner != null && currentOwner != owner) {
                    return;
                }
            }
            setGbufferRenderLevelStateLocked(pending, locked);
        }
    }

    /**
     * Atomically attaches {@code listener} when a main listener is present (without cancelling a
     * queued replacement or pending detach) and marks render-level cleanup as pending when owned.
     */
    public static void attachAndMarkGbufferRenderLevelPending(GbufferListener listener) {
        if (listener == null) {
            return;
        }
        synchronized (GBUFFER_LISTENER_LOCK) {
            if (gbufferListener == null) {
                return;
            }
            if (gbufferDrawListener != listener
                    && !(gbufferDrawDetachPending
                        && gbufferPendingDrawListener != null
                        && gbufferPendingDrawListener != listener)) {
                setGbufferDrawListenerLocked(listener);
            }
            GbufferListener currentOwner = gbufferActiveRenderLevelOwner != null
                ? gbufferActiveRenderLevelOwner
                : gbufferDrawListener;
            if (currentOwner == listener
                    || (gbufferRenderLevelEnterDepth > 0 && gbufferPendingDrawListener == listener)) {
                gbufferRenderLevelPending = true;
                if (gbufferActiveRenderLevelOwner == null && currentOwner != null) {
                    gbufferActiveRenderLevelOwner = currentOwner;
                }
            }
        }
    }

    /**
     * Attaches {@code listener} as the draw-scoped {@link GbufferListener} when a main listener is
     * present, without cancelling a queued replacement. When {@code cancelPendingDetach} is
     * {@code false}, a pending detach for {@code listener} itself is also preserved.
     */
    public static void attachGbufferDrawListenerIfUnreplaced(
            GbufferListener listener,
            boolean cancelPendingDetach) {
        if (listener == null) {
            return;
        }
        synchronized (GBUFFER_LISTENER_LOCK) {
            if (gbufferListener == null) {
                return;
            }
            if (gbufferDrawDetachPending
                    && gbufferPendingDrawListener != null
                    && gbufferPendingDrawListener != listener) {
                return;
            }
            if (gbufferDrawListener == listener
                    && (!gbufferDrawDetachPending || !cancelPendingDetach || gbufferDrawListenerTemporary)) {
                return;
            }
            setGbufferDrawListenerLocked(listener);
        }
    }

    /** Installs or clears the optional {@link GbufferListener} (leave {@code null} when shaders are off). */
    public static void setGbufferListener(GbufferListener listener) {
        synchronized (GBUFFER_LISTENER_LOCK) {
            if (listener == null) {
                gbufferInterceptActive = false;
                GbufferListener prevMain = gbufferListener;
                gbufferListener = null;
                if (isGbufferCleanupPendingLocked()) {
                    if (gbufferDrawListener == null) {
                        GbufferListener pinned = gbufferActiveDrawOwner != null
                            ? gbufferActiveDrawOwner
                            : (gbufferActiveRenderLevelOwner != null ? gbufferActiveRenderLevelOwner : prevMain);
                        if (pinned != null) {
                            gbufferDrawListener = pinned;
                            gbufferDrawListenerTemporary = true;
                        }
                    }
                    if (gbufferDrawListener != null) {
                        if (gbufferDrawListenerTemporary) {
                            gbufferDeferredDrawOwner = null;
                        } else if (!gbufferDrawDetachPending && prevMain != null) {
                            gbufferDeferredDrawOwner = prevMain;
                        }
                        gbufferPendingDrawListener = null;
                        gbufferDrawDetachPending = true;
                    } else {
                        gbufferDrawSwapped = false;
                        gbufferFboLockActive = false;
                        gbufferRenderLevelPending = false;
                        gbufferDrawListenerTemporary = false;
                        gbufferActiveDrawOwner = null;
                        gbufferActiveRenderLevelOwner = null;
                        gbufferPendingDrawListener = null;
                        gbufferDeferredDrawOwner = null;
                        gbufferDrawDetachPending = false;
                    }
                } else {
                    gbufferDrawListener = null;
                    gbufferDrawListenerTemporary = false;
                    gbufferActiveDrawOwner = null;
                    gbufferActiveRenderLevelOwner = null;
                    gbufferPendingDrawListener = null;
                    gbufferDeferredDrawOwner = null;
                    gbufferDrawDetachPending = false;
                }
                return;
            }
            GbufferListener prevMain = gbufferListener;
            gbufferListener = listener;
            if (isGbufferCleanupPendingLocked() && gbufferDrawListener == null && prevMain != null && prevMain != listener) {
                GbufferListener active = gbufferActiveDrawOwner != null
                    ? gbufferActiveDrawOwner
                    : (gbufferActiveRenderLevelOwner != null ? gbufferActiveRenderLevelOwner : prevMain);
                if (active != null && active != listener) {
                    gbufferDrawListener = active;
                    gbufferDrawListenerTemporary = true;
                    gbufferPendingDrawListener = null;
                    gbufferDeferredDrawOwner = null;
                    gbufferDrawDetachPending = true;
                    return;
                }
            }
            if (gbufferDrawDetachPending) {
                boolean canCancelDetach = !gbufferDrawListenerTemporary
                    && gbufferDeferredDrawOwner == listener
                    && gbufferPendingDrawListener == null
                    && gbufferDrawListener != listener;
                if (!isGbufferCleanupPendingLocked()) {
                    if (canCancelDetach) {
                        gbufferDrawDetachPending = false;
                        gbufferDeferredDrawOwner = null;
                    } else {
                        finishPendingGbufferDetachLocked(null);
                    }
                } else if (canCancelDetach) {
                    gbufferDrawDetachPending = false;
                    gbufferDeferredDrawOwner = null;
                } else if (gbufferDrawListenerTemporary
                        || (gbufferDeferredDrawOwner == listener && gbufferPendingDrawListener == null)) {
                    gbufferDeferredDrawOwner = null;
                }
            }
        }
    }

    /** Installs or clears the optional draw-scoped {@link GbufferListener}. */
    public static void setGbufferDrawListener(GbufferListener listener) {
        synchronized (GBUFFER_LISTENER_LOCK) {
            setGbufferDrawListenerLocked(listener);
        }
    }

    private static void setGbufferDrawListenerLocked(GbufferListener listener) {
        if (listener == null) {
            if (isGbufferCleanupPendingLocked()) {
                if (gbufferDrawListener != null) {
                    gbufferDrawDetachPending = true;
                    gbufferPendingDrawListener = null;
                    gbufferDeferredDrawOwner = null;
                } else if (activeGbufferCleanupOwnerLocked() != null) {
                    gbufferPendingDrawListener = null;
                } else {
                    gbufferDrawSwapped = false;
                    gbufferFboLockActive = false;
                    gbufferRenderLevelPending = false;
                    gbufferDrawListenerTemporary = false;
                    gbufferActiveDrawOwner = null;
                    gbufferActiveRenderLevelOwner = null;
                    gbufferPendingDrawListener = null;
                    gbufferDeferredDrawOwner = null;
                    gbufferDrawDetachPending = false;
                }
            } else {
                gbufferDrawListener = null;
                gbufferDrawListenerTemporary = false;
                gbufferActiveDrawOwner = null;
                gbufferActiveRenderLevelOwner = null;
                gbufferPendingDrawListener = null;
                gbufferDeferredDrawOwner = null;
                gbufferDrawDetachPending = false;
            }
            return;
        }
        if (isGbufferCleanupPendingLocked()) {
            GbufferListener active = activeGbufferCleanupOwnerLocked();
            if (active != null && active != listener) {
                if (gbufferDrawListener == null) {
                    gbufferDrawListener = active;
                    gbufferDrawListenerTemporary = true;
                }
                gbufferDrawDetachPending = true;
                gbufferPendingDrawListener = listener;
                gbufferDeferredDrawOwner = null;
                return;
            }
        } else {
            gbufferActiveDrawOwner = null;
            gbufferActiveRenderLevelOwner = null;
        }
        gbufferDrawListener = listener;
        gbufferDrawListenerTemporary = false;
        gbufferPendingDrawListener = null;
        gbufferDeferredDrawOwner = null;
        gbufferDrawDetachPending = false;
    }

    /** Detaches {@code listener} if it is the current or queued draw-scoped {@link GbufferListener}. */
    public static void detachGbufferDrawListener(GbufferListener listener) {
        if (listener == null) {
            return;
        }
        synchronized (GBUFFER_LISTENER_LOCK) {
            if (gbufferDrawListener == listener) {
                if (isGbufferCleanupPendingLocked()) {
                    gbufferDrawDetachPending = true;
                    if (gbufferPendingDrawListener == listener) {
                        gbufferPendingDrawListener = null;
                    }
                    gbufferDeferredDrawOwner = null;
                } else {
                    gbufferDrawListener = null;
                    gbufferDrawListenerTemporary = false;
                    gbufferActiveDrawOwner = null;
                    gbufferActiveRenderLevelOwner = null;
                    gbufferPendingDrawListener = null;
                    gbufferDeferredDrawOwner = null;
                    gbufferDrawDetachPending = false;
                }
            } else if (gbufferPendingDrawListener == listener) {
                gbufferPendingDrawListener = null;
            }
        }
    }

    /** Enables draw-scoped shader program swapping (called by patched {@code GlStateManager.<clinit>}). */
    public static void enableDrawScopedSwap() {
        gbufferDrawScopedSwap = true;
    }

    /** Sets the right-anchored tooltip exclusion edge in logical GUI pixels ({@code <= 0} disables). */
    public static void setRightExclusionX(int x) {
        rightExclusionX = x;
    }

    /**
     * Clamps {@code screenWidth} inside {@code DefaultTooltipPositioner}/{@code MenuTooltipPositioner}
     * so vanilla tooltips flip left of right-anchored overlays.
     * Disabled fast path performs a single volatile read and branch.
     */
    public static int clampTooltipScreenWidth(int screenWidth) {
        int excl = rightExclusionX;
        if (excl <= 0) {
            return screenWidth;
        }
        int lim = excl - 6;
        return (lim > 4 && lim < screenWidth) ? lim : screenWidth;
    }

    /**
     * Clamps {@code screenWidth} inside {@code ToastManager.extractRenderState} so vanilla
     * right-anchored toasts (default width {@code 160}) stay left of right-anchored overlays
     * when at least {@code 164} logical pixels remain (preserving a {@code 4px} left margin).
     * Disabled fast path performs a single volatile read and branch.
     */
    public static int clampToastRightX(int screenWidth) {
        int excl = rightExclusionX;
        if (excl <= 0) {
            return screenWidth;
        }
        int lim = excl - 6;
        return (lim >= 164 && lim < screenWidth) ? lim : screenWidth;
    }

    /** Registers the {@code SymbolTable}-resolved {@code GuiScreen.width} field name for Minecraft 1.7.10. */
    public static void registerTooltip17WidthField(String fieldName) {
        tooltip17WidthFieldName = fieldName;
        tooltip17WidthClass = null;
        tooltip17WidthField = null;
    }

    /** Temporarily clamps {@code GuiScreen.width} before Minecraft 1.7.10 {@code drawHoveringText}. */
    public static void onTooltip17Head(Object screen) {
        int excl = rightExclusionX;
        if (excl <= 0) {
            return;
        }
        onTooltip17HeadSlow(screen, excl);
    }

    private static void onTooltip17HeadSlow(Object screen, int excl) {
        if (screen == null) {
            return;
        }
        int lim = excl - 6;
        if (lim <= 4) {
            return;
        }
        try {
            int[] st = TOOLTIP17_STATE.get();
            int depth = st[0];
            if (depth > 0) {
                st[0] = depth + 1;
                return;
            }
            Field f = resolveTooltip17WidthField(screen.getClass());
            if (f == null) {
                return;
            }
            int cur = f.getInt(screen);
            if (lim < cur) {
                st[1] = cur;
                st[0] = 1;
                tooltip17ActiveCount = TOOLTIP17_ACTIVE.incrementAndGet();
                f.setInt(screen, lim);
            }
        } catch (Throwable t) {
            int[] st = TOOLTIP17_STATE.get();
            if (st[0] == 1) {
                st[0] = 0;
                tooltip17ActiveCount = TOOLTIP17_ACTIVE.decrementAndGet();
            }
            reportError("onTooltip17Head", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Restores {@code GuiScreen.width} after Minecraft 1.7.10 {@code drawHoveringText}. */
    public static void onTooltip17Tail(Object screen) {
        if (tooltip17ActiveCount <= 0) {
            return;
        }
        onTooltip17TailSlow(screen);
    }

    private static void onTooltip17TailSlow(Object screen) {
        int[] st = TOOLTIP17_STATE.get();
        int depth = st[0];
        if (depth <= 0) {
            return;
        }
        if (depth > 1) {
            st[0] = depth - 1;
            return;
        }
        int saved = st[1];
        st[0] = 0;
        tooltip17ActiveCount = TOOLTIP17_ACTIVE.decrementAndGet();
        if (screen == null) {
            return;
        }
        try {
            Field f = resolveTooltip17WidthField(screen.getClass());
            if (f != null) {
                f.setInt(screen, saved);
            }
        } catch (Throwable t) {
            reportError("onTooltip17Tail", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    private static Field resolveTooltip17WidthField(Class<?> cls) {
        String name = tooltip17WidthFieldName;
        if (name == null || name.isEmpty()) {
            return null;
        }
        if (tooltip17WidthClass == cls) {
            return tooltip17WidthField;
        }
        Field found = null;
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field candidate = c.getDeclaredField(name);
                if (candidate.getType() == int.class) {
                    candidate.setAccessible(true);
                    found = candidate;
                    break;
                }
            } catch (NoSuchFieldException e) {
                // Continue walking superclass chain for GuiScreen subclass instances.
            }
        }
        tooltip17WidthField = found;
        tooltip17WidthClass = cls;
        return found;
    }

    /**
     * Fast-path interceptor for patched {@code glUseProgram(int)} calls.
     * Exits on a single volatile read (13 bytes) when inactive so HotSpot inlines it.
     */
    // Render-thread OpenGL binding shadow trackers (plain ints; render-thread only).
    public static int trackedGlProgram;
    public static boolean trackedGlProgramValid = true;
    public static int trackedGlDrawFbo;
    public static int trackedGlReadFbo;
    public static boolean trackedGlFboValid;
    public static int trackedGlVao;
    public static int trackedGlArrayBuf;
    public static int trackedGlElementBuf;
    public static boolean trackedGlVaoBufValid = true;
    public static boolean trackedGlElementBufValid = true;
    public static int trackedGlBlendEq = 0x8006; // GL_FUNC_ADD
    public static int trackedGlActiveUnit;
    public static boolean trackedGlActiveJavaDirty;
    public static int trackedGlTexJavaDirtyMask;

    public static void recordGlUseProgram(int program) {
        trackedGlProgram = program >= 0 ? program : 0;
        trackedGlProgramValid = true;
    }

    public static void recordGlBindFramebuffer(int target, int fbo) {
        int id = fbo >= 0 ? fbo : 0;
        if (target == 0x8D40) { // GL_FRAMEBUFFER
            trackedGlDrawFbo = id;
            trackedGlReadFbo = id;
            trackedGlFboValid = true;
        } else if (target == 0x8CA9) { // GL_DRAW_FRAMEBUFFER
            trackedGlDrawFbo = id;
        } else if (target == 0x8CA8) { // GL_READ_FRAMEBUFFER
            trackedGlReadFbo = id;
        }
    }

    public static void onGlBindVertexArray(int vao) {
        trackedGlVao = vao >= 0 ? vao : 0;
        trackedGlElementBufValid = (vao == 0);
        if (vao == 0) {
            trackedGlElementBuf = 0;
        }
    }

    public static void onGlBindBuffer(int target, int buf) {
        int id = buf >= 0 ? buf : 0;
        if (target == 0x8892) { // GL_ARRAY_BUFFER
            trackedGlArrayBuf = id;
        } else if (target == 0x8893) { // GL_ELEMENT_ARRAY_BUFFER
            trackedGlElementBuf = id;
            trackedGlElementBufValid = true;
        }
    }

    public static void onGlBlendEquation(int mode) {
        if (mode > 0) {
            trackedGlBlendEq = mode;
        }
    }

    public static void onGlActiveTexture(int glEnum) {
        int u = glEnum - 0x84C0; // GL_TEXTURE0
        if (u >= 0 && u < 32) {
            trackedGlActiveUnit = u;
            trackedGlActiveJavaDirty = true;
        }
    }

    public static void onGlBindTexture(int tex) {
        int u = trackedGlActiveUnit;
        if (u >= 0 && u < 12) {
            trackedGlTexJavaDirtyMask |= (1 << u);
        }
    }

    public static void onGlDeleteTexture(int tex) {
        trackedGlTexJavaDirtyMask = 0xFFF;
    }

    public static void onGlDeleteVertexArrays(int vao) {
        if (vao > 0 && trackedGlVao == vao) {
            trackedGlVao = 0;
            trackedGlElementBuf = 0;
            trackedGlElementBufValid = true;
        }
    }

    public static void onGlDeleteBuffers(int buf) {
        if (buf > 0) {
            if (trackedGlArrayBuf == buf) {
                trackedGlArrayBuf = 0;
            }
            if (trackedGlElementBuf == buf) {
                trackedGlElementBuf = 0;
            }
        }
    }

    public static int onGlUseProgram(int program) {
        int eff = !gbufferInterceptActive ? program : onGlUseProgramSlow(program);
        trackedGlProgram = eff >= 0 ? eff : 0;
        trackedGlProgramValid = true;
        return eff;
    }

    private static int onGlUseProgramSlow(int program) {
        GbufferListener l = gbufferListener;
        if (l == null) {
            return program;
        }
        try {
            return l.onGlUseProgram(program);
        } catch (Throwable t) {
            reportError("onGlUseProgram", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return program;
        }
    }

    /**
     * Fast-path interceptor for patched {@code glBindFramebuffer(int, int)} calls.
     * Exits on a single volatile read (14 bytes) when inactive so HotSpot inlines it.
     */
    public static int onGlBindFramebuffer(int target, int fbo) {
        int eff = ((!gbufferInterceptActive && !gbufferFboLockActive) || gbufferDrawDetachPending)
            ? fbo
            : onGlBindFramebufferSlow(target, fbo);
        recordGlBindFramebuffer(target, eff);
        return eff;
    }

    private static int onGlBindFramebufferSlow(int target, int fbo) {
        if (gbufferDrawDetachPending) {
            return fbo;
        }
        GbufferListener l = gbufferInterceptActive ? gbufferListener : gbufferDrawListener;
        if (l == null) {
            l = gbufferListener;
        }
        if (l == null) {
            return fbo;
        }
        try {
            return l.onGlBindFramebuffer(target, fbo);
        } catch (Throwable t) {
            reportError("onGlBindFramebuffer", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return fbo;
        }
    }

    /**
     * Fast-path head-veto for patched {@code RenderTarget._bindWrite(boolean)} calls.
     * Exits on volatile reads when inactive or when listener detach is pending.
     */
    public static boolean shouldSuppressBindWrite(Object renderTarget) {
        if ((!gbufferInterceptActive && !gbufferFboLockActive) || gbufferDrawDetachPending) {
            return false;
        }
        return shouldSuppressBindWriteSlow(renderTarget);
    }

    /** Render-thread start timestamp of the active {@code LevelRenderer.renderLevel} call ({@code 0} when idle). */
    public static long renderLevelBeginNs;
    /** Accumulated {@code LevelRenderer.renderLevel} duration in nanoseconds since the last frame reset. */
    public static long renderLevelAccumNs;

    /** Bootstrap hook at {@code LevelRenderer.renderLevel} entry to hold FBO redirection across the world pass. */
    public static void onRenderLevelBegin() {
        renderLevelBeginNs = System.nanoTime();
        if (gbufferDrawDetachPending || (gbufferDrawListener == null && gbufferListener == null)) {
            return;
        }
        onRenderLevelBeginSlow();
    }

    private static void onRenderLevelBeginSlow() {
        final GbufferListener l;
        synchronized (GBUFFER_LISTENER_LOCK) {
            if (gbufferDrawDetachPending) {
                return;
            }
            l = gbufferDrawListener != null ? gbufferDrawListener : gbufferListener;
            if (l == null) {
                return;
            }
            if (gbufferRenderLevelEnterDepth == 0 && !gbufferFboLockActive && !gbufferRenderLevelPending) {
                gbufferActiveRenderLevelOwner = l;
            }
            gbufferRenderLevelEnterDepth++;
        }
        try {
            l.onRenderLevelBegin();
        } catch (Throwable t) {
            reportError("onRenderLevelBegin", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        } finally {
            synchronized (GBUFFER_LISTENER_LOCK) {
                gbufferRenderLevelEnterDepth--;
                if (gbufferRenderLevelEnterDepth == 0 && !gbufferFboLockActive && !gbufferRenderLevelPending) {
                    gbufferActiveRenderLevelOwner = null;
                }
                if (gbufferDrawDetachPending) {
                    finishPendingGbufferDetachLocked(l);
                }
            }
        }
    }

    /** Bootstrap hook at {@code LevelRenderer.renderLevel} exit (before {@code onWorldPost}) to release FBO lock. */
    public static void onRenderLevelEnd() {
        try {
            if (!gbufferFboLockActive && !gbufferRenderLevelPending && gbufferDrawListener == null && gbufferListener == null) {
                return;
            }
            onRenderLevelEndSlow();
        } finally {
            long start = renderLevelBeginNs;
            if (start != 0L) {
                renderLevelBeginNs = 0L;
                long elapsed = System.nanoTime() - start;
                if (elapsed > 0L) {
                    renderLevelAccumNs += elapsed;
                }
            }
        }
    }

    private static void onRenderLevelEndSlow() {
        final GbufferListener l;
        synchronized (GBUFFER_LISTENER_LOCK) {
            if (gbufferDrawDetachPending && !gbufferFboLockActive && !gbufferRenderLevelPending) {
                if (gbufferRenderLevelEnterDepth == 0) {
                    gbufferActiveRenderLevelOwner = null;
                }
                finishPendingGbufferDetachLocked(null);
                return;
            }
            l = gbufferActiveRenderLevelOwner != null
                ? gbufferActiveRenderLevelOwner
                : (gbufferDrawListener != null ? gbufferDrawListener : gbufferListener);
            if (l == null) {
                gbufferFboLockActive = false;
                gbufferRenderLevelPending = false;
                if (gbufferDrawDetachPending) {
                    finishPendingGbufferDetachLocked(null);
                }
                return;
            }
        }
        try {
            l.onRenderLevelEnd();
        } catch (Throwable t) {
            reportError("onRenderLevelEnd", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        } finally {
            synchronized (GBUFFER_LISTENER_LOCK) {
                gbufferFboLockActive = false;
                gbufferRenderLevelPending = false;
                if (gbufferRenderLevelEnterDepth == 0) {
                    gbufferActiveRenderLevelOwner = null;
                }
                if (gbufferDrawDetachPending) {
                    finishPendingGbufferDetachLocked(l);
                }
            }
        }
    }

    private static boolean shouldSuppressBindWriteSlow(Object renderTarget) {
        if (gbufferDrawDetachPending) {
            return false;
        }
        GbufferListener l = gbufferDrawListener;
        if (l == null) {
            l = gbufferListener;
        }
        if (l == null) {
            return false;
        }
        try {
            return l.shouldSuppressBindWrite(renderTarget);
        } catch (Throwable t) {
            reportError("shouldSuppressBindWrite", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    /**
     * Fast-path hook before patched {@code GlStateManager._drawElements} calls.
     * Exits on volatile reads when inactive or when listener detach is pending.
     */
    public static void onBeforeDraw() {
        if (!gbufferInterceptActive || gbufferDrawDetachPending) {
            return;
        }
        onBeforeDrawSlow();
    }

    private static void onBeforeDrawSlow() {
        final GbufferListener l;
        synchronized (GBUFFER_LISTENER_LOCK) {
            if (!gbufferInterceptActive || gbufferDrawDetachPending) {
                return;
            }
            l = gbufferDrawListener != null ? gbufferDrawListener : gbufferListener;
            if (l == null) {
                return;
            }
            if (gbufferDrawEnterDepth == 0 && !gbufferDrawSwapped) {
                gbufferActiveDrawOwner = l;
            }
            gbufferDrawEnterDepth++;
        }
        try {
            l.onBeforeDraw();
        } catch (Throwable t) {
            reportError("onBeforeDraw", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        } finally {
            synchronized (GBUFFER_LISTENER_LOCK) {
                gbufferDrawEnterDepth--;
                if (gbufferDrawEnterDepth == 0 && !gbufferDrawSwapped) {
                    gbufferActiveDrawOwner = null;
                }
                if (gbufferDrawDetachPending) {
                    finishPendingGbufferDetachLocked(l);
                }
            }
        }
    }

    /**
     * Fast-path hook after patched {@code GlStateManager._drawElements} calls.
     * Checks {@link #gbufferDrawSwapped} so a concurrent disable mid-draw still restores the vanilla program.
     */
    public static void onAfterDraw() {
        if (!gbufferDrawSwapped) {
            return;
        }
        onAfterDrawSlow();
    }

    private static void onAfterDrawSlow() {
        final GbufferListener l;
        synchronized (GBUFFER_LISTENER_LOCK) {
            if (!gbufferDrawSwapped) {
                if (gbufferDrawEnterDepth == 0) {
                    gbufferActiveDrawOwner = null;
                }
                return;
            }
            l = gbufferActiveDrawOwner != null
                ? gbufferActiveDrawOwner
                : (gbufferDrawListener != null ? gbufferDrawListener : gbufferListener);
            if (l == null) {
                gbufferDrawSwapped = false;
                if (gbufferDrawDetachPending) {
                    finishPendingGbufferDetachLocked(null);
                }
                return;
            }
        }
        try {
            l.onAfterDraw();
        } catch (Throwable t) {
            reportError("onAfterDraw", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        } finally {
            synchronized (GBUFFER_LISTENER_LOCK) {
                gbufferDrawSwapped = false;
                if (gbufferDrawEnterDepth == 0) {
                    gbufferActiveDrawOwner = null;
                }
                if (gbufferDrawDetachPending) {
                    finishPendingGbufferDetachLocked(l);
                }
            }
        }
    }

    /** Fast-path observer for patched {@code GlStateManager._glUniform1i(int, int)} calls. */
    public static void onGlUniform1i(int location, int value) {
        if (!gbufferInterceptActive || gbufferDrawDetachPending) {
            return;
        }
        onGlUniform1iSlow(location, value);
    }

    private static void onGlUniform1iSlow(int location, int value) {
        if (gbufferDrawDetachPending) {
            return;
        }
        GbufferListener l = gbufferDrawListener;
        if (l == null) {
            l = gbufferListener;
        }
        if (l == null) {
            return;
        }
        try {
            l.onGlUniform1i(location, value);
        } catch (Throwable t) {
            reportError("onGlUniform1i", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Fast-path observer for patched {@code GlStateManager._glUniform3(int, FloatBuffer)} calls. */
    public static void onGlUniform3f(int location, FloatBuffer values) {
        if (!gbufferInterceptActive || gbufferDrawDetachPending) {
            return;
        }
        onGlUniform3fSlow(location, values);
    }

    private static void onGlUniform3fSlow(int location, FloatBuffer values) {
        if (gbufferDrawDetachPending) {
            return;
        }
        GbufferListener l = gbufferDrawListener;
        if (l == null) {
            l = gbufferListener;
        }
        if (l == null) {
            return;
        }
        try {
            l.onGlUniform3f(location, values);
        } catch (Throwable t) {
            reportError("onGlUniform3f", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Fast-path observer for patched {@code GlStateManager._glUniform4(int, FloatBuffer)} calls. */
    public static void onGlUniform4f(int location, FloatBuffer values) {
        if (!gbufferInterceptActive || gbufferDrawDetachPending) {
            return;
        }
        onGlUniform4fSlow(location, values);
    }

    private static void onGlUniform4fSlow(int location, FloatBuffer values) {
        if (gbufferDrawDetachPending) {
            return;
        }
        GbufferListener l = gbufferDrawListener;
        if (l == null) {
            l = gbufferListener;
        }
        if (l == null) {
            return;
        }
        try {
            l.onGlUniform4f(location, values);
        } catch (Throwable t) {
            reportError("onGlUniform4f", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Fast-path observer for patched {@code GlStateManager._glUniformMatrix4(int, boolean, FloatBuffer)} calls. */
    public static void onGlUniformMatrix4fv(int location, boolean transpose, FloatBuffer values) {
        if (!gbufferInterceptActive || gbufferDrawDetachPending) {
            return;
        }
        onGlUniformMatrix4fvSlow(location, transpose, values);
    }

    private static void onGlUniformMatrix4fvSlow(int location, boolean transpose, FloatBuffer values) {
        if (gbufferDrawDetachPending) {
            return;
        }
        GbufferListener l = gbufferDrawListener;
        if (l == null) {
            l = gbufferListener;
        }
        if (l == null) {
            return;
        }
        try {
            l.onGlUniformMatrix4fv(location, transpose, values);
        } catch (Throwable t) {
            reportError("onGlUniformMatrix4fv", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Bootstrap trampoline for canonical G-buffer and shadow stage transitions. */
    public static void onGbufferPhase(int stage, boolean enter) {
        GbufferListener l = gbufferListener;
        if (l == null) {
            return;
        }
        try {
            l.onGbufferPhase(stage, enter);
        } catch (Throwable t) {
            reportError("onGbufferPhase", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Bootstrap trampoline for Minecraft 1.7.10 terrain render pass ({@code 0 -> 14}, non-zero {@code -> 23}). */
    public static void onGbufferTerrainPass(int pass, boolean enter) {
        onGbufferPhase(pass == 0 ? 14 : 23, enter);
    }

    /** Bootstrap trampoline for dynamic {@code RenderType} or {@code ChunkSectionLayerGroup} stage transitions. */
    public static void onGbufferRenderType(Object renderTypeOrName, boolean enter) {
        GbufferListener l = gbufferListener;
        if (l == null) {
            return;
        }
        try {
            l.onGbufferRenderType(renderTypeOrName, enter);
        } catch (Throwable t) {
            reportError("onGbufferRenderType", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /**
     * Bootstrap trampoline to set or clear ({@code -1}) the active
     * {@code MC_RENDER_STAGE_*} override for sub-draws within a shader stage.
     * Exits immediately when listener detach is pending or no listener is attached.
     */
    public static void onRenderStage(int mcRenderStage) {
        if (gbufferDrawDetachPending) {
            return;
        }
        GbufferListener l = gbufferDrawListener;
        if (l == null) {
            l = gbufferListener;
        }
        if (l == null) {
            return;
        }
        try {
            l.onRenderStage(mcRenderStage);
        } catch (Throwable t) {
            reportError("onRenderStage", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /**
     * Bootstrap trampoline to publish or clear the layer-derived {@code MC_RENDER_STAGE_*} for a
     * render type. Exits immediately when listener detach is pending or no listener is attached.
     */
    public static void onRenderType(Object renderTypeOrName, boolean enter) {
        if (gbufferDrawDetachPending) {
            return;
        }
        GbufferListener l = gbufferDrawListener;
        if (l == null) {
            l = gbufferListener;
        }
        if (l == null) {
            return;
        }
        try {
            l.onRenderType(renderTypeOrName, enter);
        } catch (Throwable t) {
            reportError("onRenderType", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Installs or clears the optional {@link ExtraDispatcher} for render and input callbacks. */
    public static void setExtraDispatcher(ExtraDispatcher listener) {
        extraDispatcher = listener;
    }

    /** Bootstrap delegate for {@code LevelRenderer.setSectionDirty(int, int, int)}. */
    public static void onSectionDirty(Object levelRenderer, int sx, int sy, int sz, int versionTag) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onSectionDirty(levelRenderer, sx, sy, sz, versionTag);
        } catch (Throwable t) {
            reportError("onSectionDirty", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Bootstrap delegate for {@code Gui.render(GuiGraphics, DeltaTracker)}. */
    public static void onGuiRender(Object gui, Object guiGraphics, Object deltaTracker, int versionTag) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onGuiRender(gui, guiGraphics, deltaTracker, versionTag);
        } catch (Throwable t) {
            reportError("onGuiRender", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Bootstrap head-veto delegate for {@code KeyboardHandler.keyPress(long, int, int, int, int)}. */
    public static boolean onKey(long window, int key, int scancode, int action, int mods) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onKey(window, key, scancode, action, mods);
        } catch (Throwable t) {
            reportError("onKey", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    /** Bootstrap head-veto delegate for {@code KeyboardHandler.charTyped(long, int, int)}. */
    public static boolean onChar(long window, int codepoint, int mods) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onChar(window, codepoint, mods);
        } catch (Throwable t) {
            reportError("onChar", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    /** Bootstrap delegate for {@code MouseHandler.onMove(long, double, double)}. */
    public static void onMouseMove(long window, double xpos, double ypos) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onMouseMove(window, xpos, ypos);
        } catch (Throwable t) {
            reportError("onMouseMove", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    /** Bootstrap head-veto delegate for {@code MouseHandler.onPress(long, int, int, int)}. */
    public static boolean onMouseButton(long window, int button, int action, int mods) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onMouseButton(window, button, action, mods);
        } catch (Throwable t) {
            reportError("onMouseButton", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    /** Bootstrap head-veto delegate for {@code MouseHandler.onScroll(long, double, double)}. */
    public static boolean onScroll(long window, double dx, double dy) {
        ExtraDispatcher d = extraDispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onScroll(window, dx, dy);
        } catch (Throwable t) {
            reportError("onScroll", t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return false;
        }
    }

    // Minecraft 26.1.2 bootstrap delegates (Bridge26).

    /** Installs or clears the optional {@link Bridge26} listener for Minecraft 26.1.2 hooks. */
    public static void setBridge26(Bridge26 listener) {
        bridge26 = listener;
    }

    private static void reportBridge26Error(String hook, Throwable t) {
        reportError(hook, t);
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
    }

    public static void onMinecraftInit(Object mc) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onMinecraftInit(mc);
        } catch (Throwable t) {
            reportBridge26Error("onMinecraftInit", t);
        }
    }

    public static void onClientTickHook(Object mc) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onClientTickHook(mc);
        } catch (Throwable t) {
            reportBridge26Error("onClientTickHook", t);
        }
    }

    public static void onRunTickHead(Object mc, boolean advanceTime) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onRunTickHead(mc, advanceTime);
        } catch (Throwable t) {
            reportBridge26Error("onRunTickHead", t);
        }
    }

    public static void onRunTickTail(Object mc, boolean advanceTime) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onRunTickTail(mc, advanceTime);
        } catch (Throwable t) {
            reportBridge26Error("onRunTickTail", t);
        }
    }

    public static void onRenderFrameHead(Object mc, boolean renderLevel) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onRenderFrameHead(mc, renderLevel);
        } catch (Throwable t) {
            reportBridge26Error("onRenderFrameHead", t);
        }
    }

    public static void onPreFlipFrame(Object mc) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onPreFlipFrame(mc);
        } catch (Throwable t) {
            reportBridge26Error("onPreFlipFrame", t);
        }
    }

    public static void onRenderFrameTail(Object mc, boolean renderLevel) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onRenderFrameTail(mc, renderLevel);
        } catch (Throwable t) {
            reportBridge26Error("onRenderFrameTail", t);
        }
    }

    public static void onResizeDisplay(Object mc) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onResizeDisplay(mc);
        } catch (Throwable t) {
            reportBridge26Error("onResizeDisplay", t);
        }
    }

    public static void onMinecraftClose(Object mc) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onMinecraftClose(mc);
        } catch (Throwable t) {
            reportBridge26Error("onMinecraftClose", t);
        }
    }

    public static void onSetLevel(Object mc, Object level) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onSetLevel(mc, level);
        } catch (Throwable t) {
            reportBridge26Error("onSetLevel", t);
        }
    }

    public static boolean onStartUseItem(Object mc) {
        Bridge26 b = bridge26;
        if (b == null) {
            return false;
        }
        try {
            return b.onStartUseItem(mc);
        } catch (Throwable t) {
            reportBridge26Error("onStartUseItem", t);
            return false;
        }
    }

    public static void onLevelRenderTail(
        Object levelRenderer, Object deltaTracker, Object cameraRenderState, Object modelViewMatrix, Object chunkSectionsToRender
    ) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onLevelRenderTail(
                levelRenderer, deltaTracker, cameraRenderState, modelViewMatrix, chunkSectionsToRender
            );
        } catch (Throwable t) {
            reportBridge26Error("onLevelRenderTail", t);
        }
    }

    public static void onSectionDirty(Object levelRenderer, int sx, int sy, int sz) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onSectionDirty(levelRenderer, sx, sy, sz);
        } catch (Throwable t) {
            reportBridge26Error("onSectionDirty", t);
        }
    }

    public static void onSectionDirtyImmediate(Object levelRenderer, int sx, int sy, int sz, boolean immediate) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onSectionDirtyImmediate(levelRenderer, sx, sy, sz, immediate);
        } catch (Throwable t) {
            reportBridge26Error("onSectionDirtyImmediate", t);
        }
    }

    public static boolean onTerrainDraw(Object sections, Object group, Object sampler) {
        Bridge26 b = bridge26;
        if (b == null) {
            return false;
        }
        try {
            return b.onTerrainDraw(sections, group, sampler);
        } catch (Throwable t) {
            reportBridge26Error("onTerrainDraw", t);
            return false;
        }
    }

    public static void onGameRenderLevelHead(Object gameRenderer, Object deltaTracker) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onGameRenderLevelHead(gameRenderer, deltaTracker);
        } catch (Throwable t) {
            reportBridge26Error("onGameRenderLevelHead", t);
        }
    }

    public static void onGameRenderLevelTail(Object gameRenderer, Object deltaTracker) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onGameRenderLevelTail(gameRenderer, deltaTracker);
        } catch (Throwable t) {
            reportBridge26Error("onGameRenderLevelTail", t);
        }
    }

    public static void onExtractCamera(
        Object gameRenderer, Object deltaTracker, float partialTick, float fovPartialTick
    ) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onExtractCamera(gameRenderer, deltaTracker, partialTick, fovPartialTick);
        } catch (Throwable t) {
            reportBridge26Error("onExtractCamera", t);
        }
    }

    public static void onGameRendererResize(Object gameRenderer, int width, int height) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onGameRendererResize(gameRenderer, width, height);
        } catch (Throwable t) {
            reportBridge26Error("onGameRendererResize", t);
        }
    }

    public static float redirectGetFov(Object camera) {
        Bridge26 b = bridge26;
        if (b == null) {
            return DEFAULT_FOV_DEG;
        }
        try {
            return b.redirectGetFov(camera);
        } catch (Throwable t) {
            reportBridge26Error("redirectGetFov", t);
            return DEFAULT_FOV_DEG;
        }
    }

    public static void onCameraUpdate(Object camera, Object deltaTracker) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onCameraUpdate(camera, deltaTracker);
        } catch (Throwable t) {
            reportBridge26Error("onCameraUpdate", t);
        }
    }

    public static void onCameraExtractRenderState(Object camera, Object cameraRenderState, float partialTick) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onCameraExtractRenderState(camera, cameraRenderState, partialTick);
        } catch (Throwable t) {
            reportBridge26Error("onCameraExtractRenderState", t);
        }
    }

    public static void redirectSetupPerspective(
        Object projection, float zNear, float zFar, float fov, float width, float height
    ) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.redirectSetupPerspective(projection, zNear, zFar, fov, width, height);
        } catch (Throwable t) {
            reportBridge26Error("redirectSetupPerspective", t);
        }
    }

    public static void onHudCachePre(Object gui, Object graphics, Object deltaTracker) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onHudCachePre(gui, graphics, deltaTracker);
        } catch (Throwable t) {
            reportBridge26Error("onHudCachePre", t);
        }
    }

    public static void onGuiExtractTail(Object gui, Object graphics, Object deltaTracker) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onGuiExtractTail(gui, graphics, deltaTracker);
        } catch (Throwable t) {
            reportBridge26Error("onGuiExtractTail", t);
        }
    }

    public static boolean onKeyPress(Object handler, long window, int action, Object keyEvent) {
        Bridge26 b = bridge26;
        if (b == null) {
            return false;
        }
        try {
            return b.onKeyPress(handler, window, action, keyEvent);
        } catch (Throwable t) {
            reportBridge26Error("onKeyPress", t);
            return false;
        }
    }

    public static boolean onCharTyped(Object handler, long window, Object charEvent) {
        Bridge26 b = bridge26;
        if (b == null) {
            return false;
        }
        try {
            return b.onCharTyped(handler, window, charEvent);
        } catch (Throwable t) {
            reportBridge26Error("onCharTyped", t);
            return false;
        }
    }

    public static void onMouseMove(Object handler, long window, double xpos, double ypos) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onMouseMove(handler, window, xpos, ypos);
        } catch (Throwable t) {
            reportBridge26Error("onMouseMove", t);
        }
    }

    public static boolean onMouseButton(Object handler, long window, Object buttonInfo, int action) {
        Bridge26 b = bridge26;
        if (b == null) {
            return false;
        }
        try {
            return b.onMouseButton(handler, window, buttonInfo, action);
        } catch (Throwable t) {
            reportBridge26Error("onMouseButton", t);
            return false;
        }
    }

    public static boolean onMouseScroll(Object handler, long window, double xoffset, double yoffset) {
        Bridge26 b = bridge26;
        if (b == null) {
            return false;
        }
        try {
            return b.onMouseScroll(handler, window, xoffset, yoffset);
        } catch (Throwable t) {
            reportBridge26Error("onMouseScroll", t);
            return false;
        }
    }

    public static void onWindowFocus(Object window, long handle, boolean focused) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onWindowFocus(window, handle, focused);
        } catch (Throwable t) {
            reportBridge26Error("onWindowFocus", t);
        }
    }

    public static void onWindowIconify(Object window, long handle, boolean iconified) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onWindowIconify(window, handle, iconified);
        } catch (Throwable t) {
            reportBridge26Error("onWindowIconify", t);
        }
    }

    public static void onFramebufferResize(Object window, long handle, int width, int height) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onFramebufferResize(window, handle, width, height);
        } catch (Throwable t) {
            reportBridge26Error("onFramebufferResize", t);
        }
    }

    public static void onServerLoadLevel(Object server) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onServerLoadLevel(server);
        } catch (Throwable t) {
            reportBridge26Error("onServerLoadLevel", t);
        }
    }

    public static void onServerTickHook(Object server, Object haveTime) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onServerTickHook(server, haveTime);
        } catch (Throwable t) {
            reportBridge26Error("onServerTickHook", t);
        }
    }

    public static void onSaveEverything(Object server, boolean suppressLog, boolean flush, boolean forced) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onSaveEverything(server, suppressLog, flush, forced);
        } catch (Throwable t) {
            reportBridge26Error("onSaveEverything", t);
        }
    }

    public static void onStopServer(Object server) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onStopServer(server);
        } catch (Throwable t) {
            reportBridge26Error("onStopServer", t);
        }
    }

    public static void onServerLevelTick(Object serverLevel, Object haveTime) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onServerLevelTick(serverLevel, haveTime);
        } catch (Throwable t) {
            reportBridge26Error("onServerLevelTick", t);
        }
    }

    public static void onBlockStateChange(Object serverLevel, Object pos, Object oldState, Object newState) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onBlockStateChange(serverLevel, pos, oldState, newState);
        } catch (Throwable t) {
            reportBridge26Error("onBlockStateChange", t);
        }
    }

    public static void onChunkLoad(Object serverLevel, Object chunk) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onChunkLoad(serverLevel, chunk);
        } catch (Throwable t) {
            reportBridge26Error("onChunkLoad", t);
        }
    }

    public static void onChunkUnload(Object serverLevel, Object chunk) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onChunkUnload(serverLevel, chunk);
        } catch (Throwable t) {
            reportBridge26Error("onChunkUnload", t);
        }
    }

    public static void onLevelSetBlock(Object level, Object pos, Object newState, int flags, int recursionLeft) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onLevelSetBlock(level, pos, newState, flags, recursionLeft);
        } catch (Throwable t) {
            reportBridge26Error("onLevelSetBlock", t);
        }
    }

    public static void onPlayerJoinHook(Object playerList, Object connection, Object serverPlayer, Object cookie) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onPlayerJoinHook(playerList, connection, serverPlayer, cookie);
        } catch (Throwable t) {
            reportBridge26Error("onPlayerJoinHook", t);
        }
    }

    public static void onPlayerLeaveHook(Object playerList, Object serverPlayer) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onPlayerLeaveHook(playerList, serverPlayer);
        } catch (Throwable t) {
            reportBridge26Error("onPlayerLeaveHook", t);
        }
    }

    public static void onCustomPayload(Object listener, Object packet) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onCustomPayload(listener, packet);
        } catch (Throwable t) {
            reportBridge26Error("onCustomPayload", t);
        }
    }

    public static Object redirectUseItemOn(
        Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
    ) {
        Bridge26 b = bridge26;
        if (b == null) {
            return null;
        }
        try {
            return b.redirectUseItemOn(gameMode, player, level, stack, hand, hitResult);
        } catch (Throwable t) {
            reportBridge26Error("redirectUseItemOn", t);
            return null;
        }
    }

    public static void onUseItemOnHead(
        Object gameMode, Object player, Object level, Object stack, Object hand, Object hitResult
    ) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onUseItemOnHead(gameMode, player, level, stack, hand, hitResult);
        } catch (Throwable t) {
            reportBridge26Error("onUseItemOnHead", t);
        }
    }

    public static boolean onDestroyBlockHead(Object gameMode, Object pos) {
        Bridge26 b = bridge26;
        if (b == null) {
            return false;
        }
        try {
            return b.onDestroyBlockHead(gameMode, pos);
        } catch (Throwable t) {
            reportBridge26Error("onDestroyBlockHead", t);
            return false;
        }
    }

    public static void onDestroyBlockTail(Object gameMode, Object pos) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onDestroyBlockTail(gameMode, pos);
        } catch (Throwable t) {
            reportBridge26Error("onDestroyBlockTail", t);
        }
    }

    public static void onRegisterContentHook() {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onRegisterContentHook();
        } catch (Throwable t) {
            reportBridge26Error("onRegisterContentHook", t);
        }
    }

    /** Bootstrap trampoline for 0-arg {@code ModelManager.reload} entry (opens reload deduplication). */
    public static void onModelReloadBegin() {
        GbufferListener gdl = gbufferDrawDetachPending ? null : gbufferDrawListener;
        if (gdl != null) {
            try {
                gdl.onInvalidateUniformCache();
            } catch (Throwable t) {
                reportError("onModelReloadBegin.gbufferCache", t);
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
            }
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onModelReloadBegin();
            } catch (Throwable t) {
                reportError("onModelReloadBegin", t);
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
            }
            return;
        }
        Bridge26 b = bridge26;
        if (b != null) {
            try {
                b.onModelReloadBegin(null);
            } catch (Throwable t) {
                reportBridge26Error("onModelReloadBegin", t);
            }
        }
    }

    public static void onModelReloadBegin(Object modelManager) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onModelReloadBegin(modelManager);
        } catch (Throwable t) {
            reportBridge26Error("onModelReloadBegin", t);
        }
    }

    public static void onModelApplyTail(Object modelManager, Object reloadState) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onModelApplyTail(modelManager, reloadState);
        } catch (Throwable t) {
            reportBridge26Error("onModelApplyTail", t);
        }
    }

    public static void onComputeFogColor(
        Object fogRenderer, Object camera, float partialTick, Object level, int renderDistanceChunks, float darkenWorldAmount, Object outColor
    ) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onComputeFogColor(
                fogRenderer, camera, partialTick, level, renderDistanceChunks, darkenWorldAmount, outColor
            );
        } catch (Throwable t) {
            reportBridge26Error("onComputeFogColor", t);
        }
    }

    public static void onSetupFog(
        Object fogRenderer, Object camera, int renderDistanceChunks, Object deltaTracker, float darkenWorldAmount, Object level
    ) {
        Bridge26 b = bridge26;
        if (b == null) {
            return;
        }
        try {
            b.onSetupFog(fogRenderer, camera, renderDistanceChunks, deltaTracker, darkenWorldAmount, level);
        } catch (Throwable t) {
            reportBridge26Error("onSetupFog", t);
        }
    }

    public static int onHook(long hookBit) {
        if ((activeHooksMask & hookBit) == 0L) {
            return 0;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return 0;
        }
        try {
            return d.onHook(hookBit);
        } catch (Throwable t) {
            reportError("onHook", t);
            return 0;
        }
    }

    public static void onInit(Object mc, int tag) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onInit(mc, tag);
            } catch (Throwable t) {
                reportError("onInit", t);
            }
        }
    }

    public static void onTick(Object mc, int tag) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onTick(mc, tag);
            } catch (Throwable t) {
                reportError("onTick", t);
            }
        }
    }

    public static void onShutdown(Object mc) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onShutdown(mc);
            } catch (Throwable t) {
                reportError("onShutdown", t);
            }
        }
    }

    public static void onResize(Object target, int w, int h) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onResize(target, w, h);
            } catch (Throwable t) {
                reportError("onResize", t);
            }
        }
    }

    public static void onServerTick(Object srv) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onServerTick(srv);
            } catch (Throwable t) {
                reportError("onServerTick", t);
            }
        }
    }

    public static void onRegisterContent(int tag) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onRegisterContent(tag);
            } catch (Throwable t) {
                reportError("onRegisterContent", t);
            }
        }
    }

    public static void onFrameBegin(Object mc) {
        if ((activeHooksMask & (1L << 4)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onFrameBegin(mc);
            } catch (Throwable t) {
                reportError("onFrameBegin", t);
            }
        }
    }

    public static void onWorldPost(Object target, Object mv, Object proj, int tag) {
        if ((activeHooksMask & (1L << 5)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onWorldPost(target, mv, proj, tag);
            } catch (Throwable t) {
                reportError("onWorldPost", t);
            }
        }
    }

    public static void onHud(Object target, float pt, int tag) {
        if ((activeHooksMask & (1L << 6)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onHud(target, pt, tag);
            } catch (Throwable t) {
                reportError("onHud", t);
            }
        }
    }

    public static void onFrameEnd(Object mc) {
        if ((activeHooksMask & (1L << 7)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onFrameEnd(mc);
            } catch (Throwable t) {
                reportError("onFrameEnd", t);
            }
        }
    }

    public static void onPlayerJoin(Object p) {
        if ((activeHooksMask & (1L << 11)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onPlayerJoin(p);
            } catch (Throwable t) {
                reportError("onPlayerJoin", t);
            }
        }
    }

    public static void onPlayerLeave(Object p) {
        if ((activeHooksMask & (1L << 12)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onPlayerLeave(p);
            } catch (Throwable t) {
                reportError("onPlayerLeave", t);
            }
        }
    }

    public static void onNetC2S(Object pkt) {
        if ((activeHooksMask & (1L << 13)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onNetC2S(pkt);
            } catch (Throwable t) {
                reportError("onNetC2S", t);
            }
        }
    }

    /** Forwards a client-to-server custom payload and its listener when a {@link Dispatcher} is attached. */
    public static void onNetC2SWithListener(Object listener, Object packet) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onNetC2SWithListener(listener, packet);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onNetC2SWithListener", t);
        }
    }

    /**
     * Forwards a server-to-client custom payload and its listener when a {@link Dispatcher} is
     * attached. Returns {@code true} when Marrow consumed the payload and vetoes vanilla handling.
     */
    public static boolean onNetS2C(Object listener, Object packet) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onNetS2C(listener, packet);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onNetS2C", t);
            return false;
        }
    }

    /** Exits an active player block-destroy scope on every {@code destroyBlock} return path. */
    public static void onDestroyBlockTail(int versionTag) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onDestroyBlockTail(versionTag);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onDestroyBlockTail", t);
        }
    }

    /**
     * Returns {@code true} when vanilla {@code Block.playerDestroy} drops should be suppressed for
     * the current scoped break at {@code (level, pos)}.
     */
    public static boolean shouldSuppressPlayerDestroy(Object level, Object pos, int versionTag) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.shouldSuppressPlayerDestroy(level, pos, versionTag);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("shouldSuppressPlayerDestroy", t);
            return false;
        }
    }

    /**
     * Bootstrap trampoline fired at {@code MinecraftServer.loadLevel} entry before spawn chunks
     * are loaded (never gated by {@link #activeHooksMask}).
     */
    public static void onBeforeWorldLoad(Object server, int versionTag) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onBeforeWorldLoad(server, versionTag);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onBeforeWorldLoad", t);
        }
    }

    /** Forwards a client-to-server custom payload and its handler when a {@link Dispatcher} is attached. */
    public static void onCustomPayloadC2sWithHandler(Object handler, Object packet) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onCustomPayloadC2sWithHandler(handler, packet);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onCustomPayloadC2sWithHandler", t);
        }
    }

    /** Forwards a Minecraft 1.7.10 server-to-client custom payload and its handler when attached. */
    public static void onCustomPayloadS2c17(Object handler, Object packet) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return;
        }
        try {
            d.onCustomPayloadS2c17(handler, packet);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onCustomPayloadS2c17", t);
        }
    }

    public static int onBlockEvent(int kind, Object a, Object b, Object c, Object d0, int tag) {
        long bit = kind == 6 ? (1L << 20) : kind == 5 ? (1L << 21) : (1L << 22);
        if ((activeHooksMask & bit) == 0L) {
            return 0;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return 0;
        }
        try {
            return d.onBlockEvent(kind, a, b, c, d0, tag);
        } catch (Throwable t) {
            reportError("onBlockEvent", t);
            return 0;
        }
    }

    public static void onChunkEvent(int kind, Object level, Object chunkOrPos, int tag) {
        long bit = kind == 9 ? (1L << 23) : (1L << 24);
        if ((activeHooksMask & bit) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onChunkEvent(kind, level, chunkOrPos, tag);
            } catch (Throwable t) {
                reportError("onChunkEvent", t);
            }
        }
    }

    public static void onWorldEvent(int hookBitIdx, Object server, int tag) {
        int bitIdx = hookBitIdx & 63;
        boolean isLifecycle = (bitIdx == 25 || bitIdx == 26);
        if (!isLifecycle && hooks17 == null && (activeHooksMask & (1L << bitIdx)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onWorldEvent(hookBitIdx, server, tag);
            } catch (Throwable t) {
                reportError("onWorldEvent", t);
            }
        }
    }

    public static void onWorldRenderInstanced(Object target, Object mv, Object proj, int tag) {
        if ((activeHooksMask & (1L << 27)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onWorldRenderInstanced(target, mv, proj, tag);
            } catch (Throwable t) {
                reportError("onWorldRenderInstanced", t);
            }
        }
    }

    /**
     * Terrain draw head-veto delegate for Minecraft 1.21.1 {@code LevelRenderer.renderSectionLayer}.
     * Forwards directly to {@link VesselRuntime#onTerrainDraw} after the {@link #activeHooksMask} fast-path.
     */
    public static boolean onTerrainDraw(
        Object levelRenderer,
        Object renderType,
        double camX,
        double camY,
        double camZ,
        Object modelView,
        Object projection,
        int versionTag
    ) {
        GbufferListener gb = gbufferListener;
        if (gb != null) {
            try {
                gb.onShadowPass121(levelRenderer, renderType, camX, camY, camZ, modelView, projection);
            } catch (Throwable t) {
                reportError("onShadowPass121", t);
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
            }
        }
        return false;
    }

    /**
     * Terrain draw head-veto delegate for Minecraft 26.1.2 {@code ChunkSectionsToRender.renderGroup}.
     * Forwards directly to {@link VesselRuntime#onTerrainDraw} after the {@link #activeHooksMask} fast-path.
     */
    public static boolean onTerrainDraw(
        Object sectionsToRender,
        Object layerGroup,
        Object sampler,
        int versionTag
    ) {
        return false;
    }

    public static void onScreenOverlay(Object screen, Object gfx, int mx, int my, float pt, int tag) {
        if ((activeHooksMask & (1L << 6)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onScreenOverlay(screen, gfx, mx, my, pt, tag);
            } catch (Throwable t) {
                reportError("onScreenOverlay", t);
            }
        }
    }

    public static void onCommandExec(Object source, String cmd, int tag) {
        if ((activeHooksMask & (1L << 39)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onCommandExec(source, cmd, tag);
            } catch (Throwable t) {
                reportError("onCommandExec", t);
            }
        }
    }

    /**
     * Dispatches a command execution veto check when {@link #HOOK_COMMAND_EXEC_BIT} is active and a
     * {@link Dispatcher} is attached. Returns {@code false} when inactive, unattached, or on error.
     */
    public static boolean onCommandExecVeto(Object source, String command) {
        if ((activeHooksMask & HOOK_COMMAND_EXEC_BIT) == 0L) {
            return false;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onCommandExecVeto(source, command);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onCommandExecVeto", t);
            return false;
        }
    }

    /**
     * Dispatches a living-entity damage veto check when {@link #HOOK_COMBAT_DAMAGE_BIT} is active
     * and a {@link Dispatcher} is attached. Exits on a single volatile read when inactive.
     */
    public static boolean onCombatDamage(Object victim, Object damageSource, float amount) {
        if ((activeHooksMask & HOOK_COMBAT_DAMAGE_BIT) == 0L) {
            return false;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onCombatDamage(victim, damageSource, amount);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onCombatDamage", t);
            return false;
        }
    }

    /**
     * Dispatches a server-level living-entity damage veto check when {@link #HOOK_COMBAT_DAMAGE_BIT}
     * is active and a {@link Dispatcher} is attached. Exits on a single volatile read when inactive.
     */
    public static boolean onCombatDamageServer(Object victim, Object serverLevel, Object damageSource, float amount) {
        if ((activeHooksMask & HOOK_COMBAT_DAMAGE_BIT) == 0L) {
            return false;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return false;
        }
        try {
            return d.onCombatDamageServer(victim, serverLevel, damageSource, amount);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onCombatDamageServer", t);
            return false;
        }
    }

    public static byte[] queryAsset(long pathHash) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return null;
        }
        try {
            return d.queryAsset(pathHash);
        } catch (Throwable t) {
            reportError("queryAsset", t);
            return null;
        }
    }

    public static byte[] queryClotSection(long sectionId) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return null;
        }
        try {
            return d.queryClotSection(sectionId);
        } catch (Throwable t) {
            reportError("queryClotSection", t);
            return null;
        }
    }

    /** Installs or clears the optional 1.21.1 {@link ChunkEntityHook21} callback. */
    public static void setChunkEntityHook21(ChunkEntityHook21 hook) {
        chunkEntityHook21 = hook;
        if (hook == null) {
            chunkEntityUploadActive = false;
        }
    }

    /** Clears {@link #chunkEntityHook21} only if it currently references {@code expected}. */
    public static void clearChunkEntityHook21If(ChunkEntityHook21 expected) {
        if (expected != null && chunkEntityHook21 == expected) {
            chunkEntityHook21 = null;
            chunkEntityUploadActive = false;
        }
    }

    /** Updates the fast-path gate guarding {@code VertexBuffer.upload}/{@code close} trampolines. */
    public static void setChunkEntityUploadActive(boolean active) {
        chunkEntityUploadActive = active && chunkEntityHook21 != null;
    }

    /** Installs or clears fallback {@code SectionCompiler.compile} invokers. */
    public static void setSectionCompilerFallback21(SectionCompilerFallback21 fallback) {
        sectionCompilerFallback21 = fallback;
    }

    /**
     * Redirect trampoline replacing {@code BlockRenderDispatcher.renderLiquid} inside patched
     * Minecraft 1.21.1 {@code SectionCompiler.compile}.
     */
    public static void redirectSectionRenderLiquid(
        Object dispatcher, Object pos, Object level, Object consumer, Object blockState, Object fluidState
    ) {
        ChunkEntityHook21 h = chunkEntityHook21;
        if (h != null) {
            try {
                h.renderLiquid(dispatcher, pos, level, consumer, blockState, fluidState);
                return;
            } catch (Throwable t) {
                throw sneakyThrow(t);
            }
        }
        SectionCompilerFallback21 fb = sectionCompilerFallback21;
        if (fb != null && fb.renderLiquid != null && dispatcher != null
                && (fb.dispatcherClass == null || fb.dispatcherClass.isInstance(dispatcher))) {
            try {
                fb.renderLiquid.invokeExact(dispatcher, pos, level, consumer, blockState, fluidState);
            } catch (Throwable t) {
                throw sneakyThrow(t);
            }
        }
    }

    /**
     * Redirect trampoline replacing {@code BlockRenderDispatcher.renderBatched} inside patched
     * Minecraft 1.21.1 {@code SectionCompiler.compile}.
     */
    public static void redirectSectionRenderBatched(
        Object dispatcher, Object blockState, Object pos, Object level,
        Object poseStack, Object consumer, boolean checkSides, Object random
    ) {
        ChunkEntityHook21 h = chunkEntityHook21;
        if (h != null) {
            try {
                h.renderBatched(dispatcher, blockState, pos, level, poseStack, consumer, checkSides, random);
                return;
            } catch (Throwable t) {
                throw sneakyThrow(t);
            }
        }
        SectionCompilerFallback21 fb = sectionCompilerFallback21;
        if (fb != null && fb.renderBatched != null && dispatcher != null
                && (fb.dispatcherClass == null || fb.dispatcherClass.isInstance(dispatcher))) {
            try {
                fb.renderBatched.invokeExact(
                    dispatcher, blockState, pos, level, poseStack, consumer, checkSides, random);
            } catch (Throwable t) {
                throw sneakyThrow(t);
            }
        }
    }

    /**
     * Redirect trampoline replacing {@code BufferBuilder.build()} inside patched
     * Minecraft 1.21.1 {@code SectionCompiler.compile}.
     */
    public static Object redirectSectionBuildMesh(Object bufferBuilder) {
        ChunkEntityHook21 h = chunkEntityHook21;
        if (h != null) {
            try {
                return h.buildMesh(bufferBuilder);
            } catch (Throwable t) {
                throw sneakyThrow(t);
            }
        }
        SectionCompilerFallback21 fb = sectionCompilerFallback21;
        if (fb != null && fb.buildMesh != null && bufferBuilder != null
                && (fb.bufferBuilderClass == null || fb.bufferBuilderClass.isInstance(bufferBuilder))) {
            try {
                return fb.buildMesh.invokeExact(bufferBuilder);
            } catch (Throwable t) {
                throw sneakyThrow(t);
            }
        }
        return null;
    }

    /** {@code HEAD} trampoline for Minecraft 1.21.1 {@code VertexBuffer.upload(MeshData)}. */
    public static void onVertexBufferUploadHead(Object vertexBuffer, Object meshData) {
        if (!chunkEntityUploadActive) {
            return;
        }
        ChunkEntityHook21 h = chunkEntityHook21;
        if (h == null) {
            return;
        }
        try {
            h.onVertexBufferUploadHead(vertexBuffer, meshData);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onVertexBufferUploadHead", t);
        }
    }

    /** {@code TAIL} trampoline for Minecraft 1.21.1 {@code VertexBuffer.upload(MeshData)}. */
    public static void onVertexBufferUploadTail(Object vertexBuffer) {
        if (!chunkEntityUploadActive) {
            return;
        }
        ChunkEntityHook21 h = chunkEntityHook21;
        if (h == null) {
            return;
        }
        try {
            h.onVertexBufferUploadTail(vertexBuffer);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onVertexBufferUploadTail", t);
        }
    }

    /** {@code HEAD} trampoline for Minecraft 1.21.1 {@code VertexBuffer.close()}. */
    public static void onVertexBufferClose(Object vertexBuffer) {
        if (!chunkEntityUploadActive) {
            return;
        }
        ChunkEntityHook21 h = chunkEntityHook21;
        if (h == null) {
            return;
        }
        try {
            h.onVertexBufferClose(vertexBuffer);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onVertexBufferClose", t);
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> RuntimeException sneakyThrow(Throwable t) throws E {
        throw (E) t;
    }

    /** Installs or clears the optional {@link KeybindHook} callback. */
    public static void setKeybindHook(KeybindHook hook) {
        keybindHook = hook;
    }

    /**
     * Bootstrap trampoline invoked at the tail of patched {@code KeyMapping.resetMapping()}
     * and {@code KeyBinding.resetKeyBindingArrayAndHash()}.
     */
    public static void onKeybindResetMapping() {
        KeybindHook h = keybindHook;
        if (h == null) {
            return;
        }
        try {
            h.onResetMapping();
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onKeybindResetMapping", t);
        }
    }

    /**
     * Bootstrap trampoline invoked at the head of patched {@code KeyMapping.same(KeyMapping)}.
     * Returns {@code true} to veto the comparison to {@code false}.
     */
    public static boolean shouldSuppressKeybindConflict(Object first, Object second) {
        KeybindHook h = keybindHook;
        if (h == null || first == null || second == null || first == second) {
            return false;
        }
        try {
            return h.shouldSuppressConflict(first, second);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("shouldSuppressKeybindConflict", t);
            return false;
        }
    }

    /** Installs or clears the optional {@link WorldLoadHook} callback, retaining a fallback for redirected invokes. */
    public static void setWorldLoadHook(WorldLoadHook hook) {
        worldLoadHook = hook;
        if (hook != null) {
            worldLoadFallback = hook;
        }
    }

    /** Bootstrap trampoline invoked at the head of {@code MinecraftServer.initializeKeyPair()}. */
    public static boolean shouldDeferKeyPair(Object server) {
        WorldLoadHook h = worldLoadHook;
        if (h == null || server == null) {
            return false;
        }
        try {
            return h.shouldDeferKeyPair(server);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("shouldDeferKeyPair", t);
            return false;
        }
    }

    /** Bootstrap trampoline invoked at the head of {@code IntegratedServer.publishServer(...)}. */
    public static void onBeforePublishServer(Object server) {
        WorldLoadHook h = worldLoadHook;
        if (h == null) {
            h = worldLoadFallback;
        }
        if (h == null || server == null) {
            return;
        }
        try {
            h.onBeforePublishServer(server);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onBeforePublishServer", t);
        }
    }

    /** Bootstrap trampoline replacing {@code MinecraftServer.prepareLevels(ChunkProgressListener)} in {@code loadLevel()}. */
    public static void invokePrepareLevels(Object server, Object listener) {
        WorldLoadHook h = worldLoadHook;
        if (h == null) {
            h = worldLoadFallback;
        }
        if (h == null) {
            reportError("invokePrepareLevels", new IllegalStateException("WorldLoadHook is not installed"));
            return;
        }
        h.invokePrepareLevels(server, listener);
    }

    /** Bootstrap trampoline replacing {@code MinecraftServer.waitUntilNextTick()} inside {@code prepareLevels}. */
    public static void invokePrepareLevelsWait(Object server) {
        WorldLoadHook h = worldLoadHook;
        if (h == null) {
            h = worldLoadFallback;
        }
        if (h == null) {
            return;
        }
        h.invokePrepareLevelsWait(server);
    }

    /** Bootstrap trampoline invoked at the head of {@code Minecraft.doWorldLoad(...)}. */
    public static void onDoWorldLoadStart() {
        WorldLoadHook h = worldLoadHook;
        if (h == null) {
            return;
        }
        try {
            h.onDoWorldLoadStart();
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onDoWorldLoadStart", t);
        }
    }

    /** Bootstrap trampoline replacing {@code Thread.sleep(long)} inside {@code Minecraft.doWorldLoad(...)}. */
    public static void sleepWorldLoadPoll(long millis) throws InterruptedException {
        WorldLoadHook h = worldLoadHook;
        if (h == null) {
            Thread.sleep(millis);
            return;
        }
        h.sleepWorldLoadPoll(millis);
    }

    /** Bootstrap trampoline invoked before the {@code Can't keep up!} log in {@code MinecraftServer.runServer()}. */
    public static void onServerCantKeepUp() {
        WorldLoadHook h = worldLoadHook;
        if (h == null) {
            return;
        }
        try {
            h.onServerCantKeepUp();
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onServerCantKeepUp", t);
        }
    }

    /** Bootstrap trampoline replacing {@code WorldLoader.load(...)} in singleplayer 1.21.1 world-load flows. */
    public static CompletableFuture<?> invokeWorldLoaderLoad(
        Object initConfig, Object dataSupplier, Object resultFactory, Executor backgroundExecutor, Executor gameExecutor
    ) {
        WorldLoadHook h = worldLoadHook;
        if (h == null) {
            h = worldLoadFallback;
        }
        if (h == null) {
            IllegalStateException err = new IllegalStateException("WorldLoadHook is not installed");
            reportError("invokeWorldLoaderLoad", err);
            CompletableFuture<Object> failed = new CompletableFuture<Object>();
            failed.completeExceptionally(err);
            return failed;
        }
        return h.invokeWorldLoaderLoad(initConfig, dataSupplier, resultFactory, backgroundExecutor, gameExecutor);
    }

    /** Installs or clears the optional {@link CustomPayloadCodecMapWrapper} callback. */
    public static void setCustomPayloadCodecMapWrapper(CustomPayloadCodecMapWrapper wrapper) {
        customPayloadCodecMapWrapper = wrapper;
    }

    /**
     * Bootstrap trampoline invoked by patched {@code CustomPacketPayload.codec(FallbackProvider, List)}
     * in place of {@code Stream.collect(Collector)}. Returns the collected vanilla map unchanged
     * when no wrapper is installed, when the collected object is not a {@link Map}, or when the
     * wrapper returns {@code null} or throws.
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    public static Object wrapCustomPayloadCodecMap(Stream<?> stream, Collector<?, ?, ?> collector) {
        Object vanilla = stream.collect((Collector) collector);
        if (!(vanilla instanceof Map)) {
            return vanilla;
        }
        CustomPayloadCodecMapWrapper w = customPayloadCodecMapWrapper;
        if (w == null) {
            return vanilla;
        }
        try {
            Map<?, ?> wrapped = w.wrap((Map<?, ?>) vanilla);
            return wrapped != null ? wrapped : vanilla;
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("wrapCustomPayloadCodecMap", t);
            return vanilla;
        }
    }

    /** Installs or clears the optional {@link DefaultAttributesWrapper} callback. */
    public static void setDefaultAttributesWrapper(DefaultAttributesWrapper wrapper) {
        defaultAttributesWrapper = wrapper;
    }

    /**
     * Bootstrap trampoline invoked by patched {@code DefaultAttributes.<clinit>} immediately before
     * storing the {@code static final SUPPLIERS} map. Returns {@code vanillaSuppliers} unchanged
     * when no wrapper is installed or when the wrapper returns {@code null} or throws.
     */
    public static Map<?, ?> wrapDefaultAttributes(Map<?, ?> vanillaSuppliers) {
        DefaultAttributesWrapper w = defaultAttributesWrapper;
        if (w == null) {
            return vanillaSuppliers;
        }
        try {
            Map<?, ?> wrapped = w.wrap(vanillaSuppliers);
            return wrapped != null ? wrapped : vanillaSuppliers;
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("wrapDefaultAttributes", t);
            return vanillaSuppliers;
        }
    }

    public static Object[] wrapPackSources(Object[] sources, int tag) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return sources;
        }
        try {
            Object[] out = d.wrapPackSources(sources, tag);
            return out != null ? out : sources;
        } catch (Throwable t) {
            reportError("wrapPackSources", t);
            return sources;
        }
    }

    public static Object getProxyContainer(int defId, Object state, Object level, Object pos) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return null;
        }
        try {
            return d.getProxyContainer(defId, state, level, pos);
        } catch (Throwable t) {
            reportError("getProxyContainer", t);
            return null;
        }
    }

    public static void initBlockState(Object builder, int tag) {
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.initBlockState(builder, tag);
            } catch (Throwable t) {
                reportError("initBlockState", t);
            }
        }
    }

    public static Object interactionResult(int code, int tag) {
        Dispatcher d = dispatcher;
        if (d == null) {
            return null;
        }
        try {
            return d.interactionResult(code, tag);
        } catch (Throwable t) {
            reportError("interactionResult", t);
            return null;
        }
    }

    public static int onBlockUse(int defId, Object state, Object level, Object pos, Object player, Object hit, int tag) {
        if ((activeHooksMask & (1L << 22)) == 0L) {
            return 0;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return 0;
        }
        try {
            return d.onBlockUse(defId, state, level, pos, player, hit, tag);
        } catch (Throwable t) {
            reportError("onBlockUse", t);
            return 0;
        }
    }

    public static int onBlockInteract(
        int defId, Object stack, Object state, Object level, Object pos,
        Object player, Object hand, Object hit, int tag
    ) {
        if ((activeHooksMask & (1L << 22)) == 0L) {
            return 0;
        }
        Dispatcher d = dispatcher;
        if (d == null) {
            return 0;
        }
        try {
            return d.onBlockInteract(defId, stack, state, level, pos, player, hand, hit, tag);
        } catch (Throwable t) {
            reportError("onBlockInteract", t);
            return 0;
        }
    }

    public static void onBlockPlace(int defId, Object state, Object level, Object pos, Object placer, Object stack, int tag) {
        if ((activeHooksMask & (1L << 20)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onBlockPlace(defId, state, level, pos, placer, stack, tag);
            } catch (Throwable t) {
                reportError("onBlockPlace", t);
            }
        }
    }

    public static void onBlockBreak(int defId, Object state, Object level, Object pos, boolean moved, int tag) {
        if ((activeHooksMask & (1L << 21)) == 0L) {
            return;
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                d.onBlockBreak(defId, state, level, pos, moved, tag);
            } catch (Throwable t) {
                reportError("onBlockBreak", t);
            }
        }
    }

    // Legacy 1.7.10 trampolines (previously MarrowBridge17).

    public static void onReloadResources(Object resourceManager, Object packList) {
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onReloadResources(resourceManager, packList);
            } catch (Throwable t) {
                reportError("onReloadResources", t);
            }
        }
    }

    public static void onRegisterBlocks() {
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onRegisterBlocks(Thread.currentThread().getContextClassLoader());
            } catch (Throwable t) {
                reportError("onRegisterBlocks", t);
            }
        }
    }

    public static void onRegisterItems() {
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onRegisterItems(Thread.currentThread().getContextClassLoader());
            } catch (Throwable t) {
                reportError("onRegisterItems", t);
            }
        }
    }

    public static void onWorldPre(Object entityRenderer, float partialTick) {
        if ((activeHooksMask & (1L << 16)) == 0L && gbufferListener == null) {
            return;
        }
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onWorldPre(entityRenderer, partialTick);
            } catch (Throwable t) {
                reportError("onWorldPre", t);
            }
        }
    }

    public static void onFogColor(Object entityRenderer) {
        int rgba = fogOverrideRgba;
        if ((rgba & 0xFF) == 0) {
            return;
        }
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onFogColor(entityRenderer, rgba);
            } catch (Throwable t) {
                reportError("onFogColor", t);
            }
        }
    }

    public static void onBeforeDisplayCreate() {
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onBeforeDisplayCreate();
            } catch (Throwable t) {
                reportError("onBeforeDisplayCreate", t);
            }
        }
    }

    /** Bootstrap trampoline fired before 1.7.10 chunks load (never gated by {@link #activeHooksMask}). */
    public static void onWorldBeforeChunksLoad(Object saveDir) {
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onWorldBeforeChunksLoad(saveDir);
            } catch (Throwable t) {
                reportError("onWorldBeforeChunksLoad", t);
            }
        }
    }

    /** Bootstrap trampoline fired at 1.7.10 {@code loadAllWorlds} entry before chunks load. */
    public static void onWorldBeforeChunksLoad(Object server, String folderName) {
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onWorldBeforeChunksLoad(server, folderName);
            } catch (Throwable t) {
                reportError("onWorldBeforeChunksLoad", t);
            }
        }
    }

    public static void onChunkLoad(Object chunk) {
        if ((activeHooksMask & (1L << 23)) == 0L) {
            return;
        }
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onChunkLoad(chunk);
            } catch (Throwable t) {
                reportError("onChunkLoad", t);
            }
        }
    }

    public static void onChunkUnload(Object chunk) {
        if ((activeHooksMask & (1L << 24)) == 0L) {
            return;
        }
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                h.onChunkUnload(chunk);
            } catch (Throwable t) {
                reportError("onChunkUnload", t);
            }
        }
    }

    /** Bootstrap trampoline fired at Minecraft 1.7.10 {@code ItemInWorldManager.tryHarvestBlock} entry. */
    public static boolean onTryHarvestBlock17Head(Object iiwm, int x, int y, int z) {
        Hooks17 h = hooks17;
        if (h == null) {
            return false;
        }
        try {
            return h.onTryHarvestBlock17Head(iiwm, x, y, z);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onTryHarvestBlock17Head", t);
            return false;
        }
    }

    /** Bootstrap trampoline fired on every Minecraft 1.7.10 {@code ItemInWorldManager.tryHarvestBlock} exit. */
    public static void onTryHarvestBlock17Tail() {
        Hooks17 h = hooks17;
        if (h == null) {
            return;
        }
        try {
            h.onTryHarvestBlock17Tail();
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("onTryHarvestBlock17Tail", t);
        }
    }

    /**
     * Bootstrap trampoline fired at Minecraft 1.7.10 {@code Block.harvestBlock} entry to suppress
     * vanilla drops when the active break set {@code OUT_SUPPRESS_VANILLA_DROPS}.
     */
    public static boolean shouldSuppressBlockDrops17(Object world, int x, int y, int z) {
        Hooks17 h = hooks17;
        if (h == null) {
            return false;
        }
        try {
            return h.shouldSuppressBlockDrops17(world, x, y, z);
        } catch (Throwable t) {
            reportErrorAndRethrowFatal("shouldSuppressBlockDrops17", t);
            return false;
        }
    }

    public static boolean onBlockInteract(
        Object player, Object world, Object stack, int x, int y, int z, int face
    ) {
        if ((activeHooksMask & (1L << 22)) == 0L) {
            return false;
        }
        Hooks17 h = hooks17;
        if (h != null) {
            try {
                return isInteractCancelled(h.onBlockInteract(player, world, stack, x, y, z, face));
            } catch (Throwable t) {
                reportError("onBlockInteract17", t);
            }
        }
        return false;
    }

    public static synchronized void registerBlockShape(
        int blockDefId, double minX, double minY, double minZ, double maxX, double maxY, double maxZ
    ) {
        if (blockDefId < 0 || blockDefId >= 65536) {
            return;
        }
        double[][] cur = shapeBoxes;
        int n = blockDefId >= cur.length
            ? Math.min(Math.max(16, Integer.highestOneBit(blockDefId) << 1), 65536)
            : cur.length;
        double[][] next = new double[n][];
        System.arraycopy(cur, 0, next, 0, cur.length);
        next[blockDefId] = new double[] { minX, minY, minZ, maxX, maxY, maxZ };
        shapeBoxes = next;
        shapeGeneration++;
    }

    public static synchronized void clearBlockShapes() {
        shapeBoxes = new double[0][];
        shapeGeneration++;
    }

    public static double[] getBlockShapeBox(int blockDefId) {
        double[][] cur = shapeBoxes;
        if (blockDefId >= 0 && blockDefId < cur.length && cur[blockDefId] != null) {
            return cur[blockDefId];
        }
        Dispatcher d = dispatcher;
        if (d != null) {
            try {
                double[] b = d.getBlockShapeBox(blockDefId);
                if (b != null && b.length >= 6) {
                    return b;
                }
            } catch (Throwable t) {
                reportError("getBlockShapeBox", t);
            }
        }
        return FULL_CUBE;
    }

    public static int setActiveRenderLayer(Object block) {
        if (!hasRenderLayers) {
            return 0;
        }
        Dispatcher d = dispatcher;
        int layer = 0;
        if (d != null) {
            try {
                layer = d.getBlockRenderLayer(block);
            } catch (Throwable t) {
                reportError("getBlockRenderLayer", t);
            }
        }
        if (layer != 0) {
            ACTIVE_RENDER_LAYER.get()[0] = layer;
        }
        return layer;
    }

    public static void clearActiveRenderLayer(int layer) {
        if (layer != 0) {
            ACTIVE_RENDER_LAYER.get()[0] = 0;
        }
    }

    public static int activeRenderLayer() {
        return hasRenderLayers ? ACTIVE_RENDER_LAYER.get()[0] : 0;
    }

    private static final AtomicReference<String> HEADLESS_CLIPBOARD = new AtomicReference<>("");

    /** Stores UTF-16 text in the in-memory clipboard used during headless SDL3 runs. */
    public static boolean setHeadlessClipboardText(CharSequence text) {
        HEADLESS_CLIPBOARD.set(text == null ? "" : text.toString());
        return true;
    }

    /**
     * Stores a null-terminated UTF-8 {@link ByteBuffer} in the in-memory clipboard used during
     * headless SDL3 runs without modifying the caller's buffer position or limit.
     */
    public static boolean setHeadlessClipboardText(ByteBuffer utf8) {
        HEADLESS_CLIPBOARD.set(decodeUtf8CString(utf8));
        return true;
    }

    /** Returns the current in-memory headless clipboard text (never {@code null}). */
    public static String getHeadlessClipboardText() {
        return HEADLESS_CLIPBOARD.get();
    }

    /** Returns {@code true} when the in-memory headless clipboard contains non-empty text. */
    public static boolean hasHeadlessClipboardText() {
        String cur = HEADLESS_CLIPBOARD.get();
        return cur != null && !cur.isEmpty();
    }

    /** Clears the in-memory headless clipboard. */
    public static boolean clearHeadlessClipboardData() {
        HEADLESS_CLIPBOARD.set("");
        return true;
    }

    /**
     * Logs a message box in place of showing it in headless mode. Returns {@code false}, which tells the caller that
     * nobody answered it.
     */
    public static boolean suppressHeadlessMessageBox(CharSequence title, CharSequence message) {
        System.err.println("[Marrow] Suppressed message box in headless mode: " + title + ": " + message);
        return false;
    }

    /** {@link #suppressHeadlessMessageBox(CharSequence, CharSequence)} for SDL's NUL terminated UTF-8. */
    public static boolean suppressHeadlessMessageBox(ByteBuffer title, ByteBuffer message) {
        return suppressHeadlessMessageBox(decodeUtf8CString(title), decodeUtf8CString(message));
    }

    /** Suppresses {@code SDLMisc.SDL_OpenURL(CharSequence)} in headless mode and logs the target. */
    public static boolean suppressHeadlessOpenUrl(CharSequence url) {
        System.err.println("[Marrow] Suppressed SDL_OpenURL in headless mode: " + (url == null ? "<null>" : url));
        return true;
    }

    /** Suppresses {@code SDLMisc.SDL_OpenURL(ByteBuffer)} in headless mode and logs the target. */
    public static boolean suppressHeadlessOpenUrl(ByteBuffer utf8) {
        System.err.println("[Marrow] Suppressed SDL_OpenURL in headless mode: " + decodeUtf8CString(utf8));
        return true;
    }

    private static String decodeUtf8CString(ByteBuffer utf8) {
        if (utf8 == null) {
            return "";
        }
        ByteBuffer dup = utf8.duplicate();
        byte[] bytes = new byte[dup.remaining()];
        dup.get(bytes);
        int len = 0;
        while (len < bytes.length && bytes[len] != 0) {
            len++;
        }
        return new String(bytes, 0, len, StandardCharsets.UTF_8);
    }

    public static void setFogOverride(int rgba) {
        fogOverrideRgba = rgba;
    }

    public static float blendFog(float base, int rgba, int shift) {
        float a = (rgba & 0xFF) / 255f;
        return (Float.isFinite(base) ? base : 0f) * (1f - a) + (((rgba >>> shift) & 0xFF) / 255f) * a;
    }

    private static void reportErrorAndRethrowFatal(String hook, Throwable t) {
        reportError(hook, t);
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
    }

    private static void reportError(String hook, Throwable t) {
        lastError = t;
        long count = ERROR_COUNT.incrementAndGet();
        ErrorSink sink = errorSink;
        if (sink != null) {
            try {
                sink.onHookError(hook, t);
            } catch (Throwable sinkErr) {
                System.err.println("[Marrow] errorSink failed in " + hook + ": " + sinkErr);
            }
        }
        if (count <= MAX_LOGGED_ERRORS) {
            System.err.println("[Marrow] hook error in " + hook + " (#" + count + "): " + t);
        } else if (count == MAX_LOGGED_ERRORS + 1L) {
            System.err.println("[Marrow] further hook errors suppressed on stderr (see errorCount/errorSink)");
        }
    }
}
