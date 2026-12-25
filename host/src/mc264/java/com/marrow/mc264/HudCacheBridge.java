package com.marrow.mc264;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.client.gui.components.debug.DebugScreenEntryList;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.GuiItemAtlas;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import net.minecraft.client.renderer.state.WindowRenderState;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.ColoredRectangleRenderState;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiItemRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.client.renderer.state.gui.TiledBlitRenderState;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.FormattedCharSink;
import org.joml.Matrix3x2fc;
import org.joml.Matrix4f;

/**
 * Exact-equality prepared-mesh and draw-list cache for {@link GuiRenderer}, plus mathematical
 * no-op vignette skipping for Minecraft 26.4.1 (hook bit 43, {@code HOOK_HUD_CACHE}).
 *
 * <p>Unlike an offscreen RGBA8 HUD texture, this retains the already-uploaded {@link GpuBuffer}
 * vertex buffer and draw list directly, avoiding full-screen fillrate overhead while skipping
 * {@code prepareText}, {@code sortElements}, {@code addElementsToMeshes}, and
 * {@code StagedVertexBuffer.upload} whenever {@link GuiRenderState} is bit-for-bit identical to
 * the previous frame.
 *
 * <p>Disabled by default on bare Marrow. Enabled via {@link #enabled} or {@code -Dmarrow.accel.force=true}.
 * Ablate with {@code -Dmarrow.accel.disable=hud_cache,vignette_skip}.
 */
public final class HudCacheBridge {
    /** Canonical hook bit backing this bridge ({@code HOOK_HUD_CACHE}). */
    public static final int HOOK_BIT = 43;

    private static final boolean FORCE = Boolean.getBoolean("marrow.accel.force");
    private static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    /** Master enable switch; defaults to {@code false} on bare Marrow. */
    public static volatile boolean enabled = FORCE;

    private static volatile boolean disableHudCache;
    private static volatile boolean disableVignetteSkip;

    private static final int MAX_TOKENS = 16384;
    private static final int MAX_REFS = 4096;
    private static final int MAX_CACHED_DRAWS = 512;

    private static final int TAG_STRATUM = 0x10;
    private static final int TAG_NODE = 0x11;
    private static final int TAG_BLIT = 0x21;
    private static final int TAG_RECT = 0x22;
    private static final int TAG_TILED = 0x23;
    private static final int TAG_ITEM = 0x24;
    private static final int TAG_TEXT = 0x25;
    private static final int TAG_TEXT_STYLE = 0x26;
    private static final int TAG_TEXT_END = 0x27;

    private static final GpuTextureView[] EMPTY_VIEWS = new GpuTextureView[0];
    private static final Supplier<String> PASS_LABEL = () -> "GUI (cached)";
    private static final Matrix4f GUI_TRANSFORM = new Matrix4f().setTranslation(0.0f, 0.0f, -11000.0f);

    private static final VarHandle VH_GRS_STRATA;
    private static final VarHandle VH_GRS_FIRST_AFTER_BLUR;
    private static final VarHandle VH_NODE_UP;
    private static final VarHandle VH_NODE_ELEMENTS;
    private static final VarHandle VH_NODE_GLYPHS;
    private static final VarHandle VH_NODE_ITEMS;
    private static final VarHandle VH_NODE_TEXTS;
    private static final VarHandle VH_NODE_PIPS;
    private static final VarHandle VH_TEXT_FONT;
    private static final VarHandle VH_TEXT_SEQ;
    private static final VarHandle VH_TEXT_X;
    private static final VarHandle VH_TEXT_Y;
    private static final VarHandle VH_TEXT_COLOR;
    private static final VarHandle VH_TEXT_BG;
    private static final VarHandle VH_TEXT_SHADOW;
    private static final VarHandle VH_TEXT_EMPTY;
    private static final VarHandle VH_DRAW_SVB;
    private static final VarHandle VH_DRAW_PIPE;
    private static final VarHandle VH_DRAW_TEX;
    private static final VarHandle VH_DRAW_SCISSOR;
    private static final VarHandle VH_SVB_CUR_VB;
    private static final VarHandle VH_SVB_CUR_IB;
    private static final VarHandle VH_SVB_VB_POOL;
    private static final VarHandle VH_POOL_USED;
    private static final boolean HANDLES_OK;

    private record CachedDraw(
        RenderPipeline pipeline,
        GpuTextureView tex0,
        GpuSampler smp0,
        GpuTextureView tex1,
        GpuSampler smp1,
        GpuTextureView tex2,
        GpuSampler smp2,
        boolean hasScissor,
        int scissorX,
        int scissorY,
        int scissorW,
        int scissorH,
        int baseVertex,
        int firstIndex,
        int indexCount,
        PrimitiveTopology topology
    ) {}

    // Exact-equality snapshot buffers (render thread only; swapped on capture, zero-alloc in steady state).
    private static int[] prevTokens = new int[1024];
    private static int prevTokenLen;
    private static Object[] prevRefs = new Object[256];
    private static byte[] prevRefEqMode = new byte[256]; // 0 = identity (==), 1 = Objects.equals
    private static int prevRefLen;

    private static int[] currTokens = new int[1024];
    private static int currTokenLen;
    private static Object[] currRefs = new Object[256];
    private static byte[] currRefEqMode = new byte[256];
    private static int currRefLen;
    private static boolean currOverflow;
    private static boolean currHasItems;

    // Reused text-sequence visitor (render thread only, zero-alloc).
    private static Style sinkLastStyle;
    private static boolean sinkAbort;
    private static final FormattedCharSink TEXT_SINK = (index, style, codePoint) -> {
        if (style != null && style.isObfuscated()) {
            sinkAbort = true;
            return false;
        }
        if (style != sinkLastStyle) {
            sinkLastStyle = style;
            pushInt(TAG_TEXT_STYLE);
            pushRef(style, true);
        }
        pushInt(codePoint + 0x100);
        return !currOverflow;
    };

    // Cached GPU vertex buffer and draw list (render thread only).
    private static boolean cacheValid;
    private static GuiRenderer cachedRenderer;
    private static GuiItemAtlas cachedItemAtlas;
    private static int cachedWidth;
    private static int cachedHeight;
    private static int cachedScale;
    private static boolean cachedHasItems;
    private static GpuBuffer cachedVb;
    private static GpuBufferSlice cachedVbSlice;
    private static CachedDraw[] cachedDraws = new CachedDraw[32];
    private static int cachedDrawCount;

    // Pending capture state between onRenderHead and onBeforeEndDraw.
    private static boolean pendingCapture;
    private static int pendingWidth;
    private static int pendingHeight;
    private static int pendingScale;
    private static boolean pendingHasItems;

    // Telemetry counters.
    private static long cacheHits;
    private static long cacheMisses;
    private static long cacheEmptyHits;
    private static long bypasses;
    private static long invalidations;
    private static long drawsReplayed;
    private static long vignetteSkipped;
    private static long vignetteDrawn;
    private static long handleErrors;

    static {
        reloadFlags();
        VarHandle grsStrata = null;
        VarHandle grsBlur = null;
        VarHandle nUp = null;
        VarHandle nEl = null;
        VarHandle nGl = null;
        VarHandle nIt = null;
        VarHandle nTx = null;
        VarHandle nPip = null;
        VarHandle tFont = null;
        VarHandle tSeq = null;
        VarHandle tX = null;
        VarHandle tY = null;
        VarHandle tCol = null;
        VarHandle tBg = null;
        VarHandle tSh = null;
        VarHandle tEm = null;
        VarHandle dSvb = null;
        VarHandle dPipe = null;
        VarHandle dTex = null;
        VarHandle dSci = null;
        VarHandle sVb = null;
        VarHandle sIb = null;
        VarHandle sPool = null;
        VarHandle pUsed = null;
        boolean ok = false;
        MethodHandles.Lookup self = MethodHandles.lookup();
        try {
            MethodHandles.Lookup gl = MethodHandles.privateLookupIn(GuiRenderState.class, self);
            grsStrata = gl.findVarHandle(GuiRenderState.class, "strata", List.class);
            grsBlur = gl.findVarHandle(GuiRenderState.class, "firstStratumAfterBlur", int.class);

            Class<?> nodeCls = Class.forName("net.minecraft.client.renderer.state.gui.GuiRenderState$Node");
            MethodHandles.Lookup nl = MethodHandles.privateLookupIn(nodeCls, self);
            nUp = nl.findVarHandle(nodeCls, "up", nodeCls);
            nEl = nl.findVarHandle(nodeCls, "elementStates", List.class);
            nGl = nl.findVarHandle(nodeCls, "glyphStates", List.class);
            nIt = nl.findVarHandle(nodeCls, "itemStates", List.class);
            nTx = nl.findVarHandle(nodeCls, "textStates", List.class);
            nPip = nl.findVarHandle(nodeCls, "picturesInPictureStates", List.class);

            MethodHandles.Lookup tl = MethodHandles.privateLookupIn(GuiTextRenderState.class, self);
            tFont = tl.findVarHandle(GuiTextRenderState.class, "font", Font.class);
            tSeq = tl.findVarHandle(GuiTextRenderState.class, "text", FormattedCharSequence.class);
            tX = tl.findVarHandle(GuiTextRenderState.class, "x", int.class);
            tY = tl.findVarHandle(GuiTextRenderState.class, "y", int.class);
            tCol = tl.findVarHandle(GuiTextRenderState.class, "color", int.class);
            tBg = tl.findVarHandle(GuiTextRenderState.class, "backgroundColor", int.class);
            tSh = tl.findVarHandle(GuiTextRenderState.class, "dropShadow", boolean.class);
            tEm = tl.findVarHandle(GuiTextRenderState.class, "includeEmpty", boolean.class);

            Class<?> drawCls = Class.forName("net.minecraft.client.gui.render.GuiRenderer$Draw");
            MethodHandles.Lookup dl = MethodHandles.privateLookupIn(drawCls, self);
            dSvb = dl.findVarHandle(drawCls, "draw", StagedVertexBuffer.Draw.class);
            dPipe = dl.findVarHandle(drawCls, "pipeline", RenderPipeline.class);
            dTex = dl.findVarHandle(drawCls, "textureSetup", TextureSetup.class);
            dSci = dl.findVarHandle(drawCls, "scissorArea", ScreenRectangle.class);

            Class<?> poolCls = Class.forName("net.minecraft.client.renderer.StagedVertexBuffer$GpuBufferPool");
            MethodHandles.Lookup sl = MethodHandles.privateLookupIn(StagedVertexBuffer.class, self);
            sVb = sl.findVarHandle(StagedVertexBuffer.class, "currentVertexBuffer", GpuBuffer.class);
            sIb = sl.findVarHandle(StagedVertexBuffer.class, "currentIndexBuffer", GpuBuffer.class);
            sPool = sl.findVarHandle(StagedVertexBuffer.class, "vertexBufferPool", poolCls);

            MethodHandles.Lookup pl = MethodHandles.privateLookupIn(poolCls, self);
            pUsed = pl.findVarHandle(poolCls, "usedThisFrame", List.class);
            ok = true;
        } catch (ReflectiveOperationException ignored) {
            ok = false;
        }
        VH_GRS_STRATA = grsStrata;
        VH_GRS_FIRST_AFTER_BLUR = grsBlur;
        VH_NODE_UP = nUp;
        VH_NODE_ELEMENTS = nEl;
        VH_NODE_GLYPHS = nGl;
        VH_NODE_ITEMS = nIt;
        VH_NODE_TEXTS = nTx;
        VH_NODE_PIPS = nPip;
        VH_TEXT_FONT = tFont;
        VH_TEXT_SEQ = tSeq;
        VH_TEXT_X = tX;
        VH_TEXT_Y = tY;
        VH_TEXT_COLOR = tCol;
        VH_TEXT_BG = tBg;
        VH_TEXT_SHADOW = tSh;
        VH_TEXT_EMPTY = tEm;
        VH_DRAW_SVB = dSvb;
        VH_DRAW_PIPE = dPipe;
        VH_DRAW_TEX = dTex;
        VH_DRAW_SCISSOR = dSci;
        VH_SVB_CUR_VB = sVb;
        VH_SVB_CUR_IB = sIb;
        VH_SVB_VB_POOL = sPool;
        VH_POOL_USED = pUsed;
        HANDLES_OK = ok;

        if (STATS) {
            Runtime.getRuntime().addShutdownHook(new Thread(
                () -> EntityCullBridge.printStatsLine(statsSummary()),
                "marrow-hud-cache-stats"
            ));
        }
    }

    private HudCacheBridge() {}

    /** Reloads {@code -Dmarrow.accel.disable} ablation tokens. */
    public static void reloadFlags() {
        String raw = System.getProperty("marrow.accel.disable", "");
        disableHudCache = EntityCullBridge.hasToken(raw, "hud_cache");
        disableVignetteSkip = EntityCullBridge.hasToken(raw, "vignette_skip");
    }

    private static boolean isActive() {
        return enabled || FORCE;
    }

    /** Returns {@code true} when the prepared HUD mesh/draw-list cache is active. */
    public static boolean isHudCacheActive() {
        return isActive() && !disableHudCache && HANDLES_OK;
    }

    /** Returns {@code true} when mathematical no-op vignette skipping is active. */
    public static boolean isVignetteSkipActive() {
        return isActive() && !disableVignetteSkip;
    }

    /**
     * Redirect target for {@code Hud.extractVignette}'s {@code GuiGraphicsExtractor.blit} call.
     *
     * <p>{@code GuiRenderPipelineVariant.VIGNETTE} blends with
     * {@code (ZERO, ONE_MINUS_SRC_COLOR, ZERO, ONE)} and {@code position_tex_color.fsh} outputs
     * {@code texture(Sampler0, uv) * vertexColor * ColorModulator}. When {@code vertexColor.rgb}
     * is exact {@code (0, 0, 0)}, {@code out.rgb = dst.rgb * (1 - 0) = dst.rgb} and
     * {@code out.a = dst.a}, so the draw is an exact mathematical no-op.
     */
    public static void blitVignette(
        GuiGraphicsExtractor gfx,
        GuiPipeline pipeline,
        Identifier texture,
        int x,
        int y,
        float u,
        float v,
        int width,
        int height,
        int texWidth,
        int texHeight,
        int color
    ) {
        if (isVignetteSkipActive() && pipeline == GuiPipeline.VIGNETTE && (color & 0x00FFFFFF) == 0) {
            vignetteSkipped++;
            return;
        }
        if (isVignetteSkipActive()) {
            vignetteDrawn++;
        }
        gfx.blit(pipeline, texture, x, y, u, v, width, height, texWidth, texHeight, color);
    }

    /**
     * Hooked at {@code GuiRenderer.render} head (veto).
     * Returns {@code true} when the cached vertex buffer and draw list were replayed and
     * {@code renderState} was reset.
     */
    public static boolean onRenderHead(
        GuiRenderer renderer,
        GuiRenderState renderState,
        StagedVertexBuffer vertexBuffer,
        Projection guiProjection,
        ProjectionMatrixBuffer guiProjectionMatrixBuffer,
        GuiItemAtlas itemAtlas,
        int rendererCachedGuiScale
    ) {
        pendingCapture = false;
        if (!isHudCacheActive()) {
            if (cacheValid || cachedVb != null) {
                invalidateAndClose();
            }
            return false;
        }
        if (SharedConstants.DEBUG_SHUFFLE_UI_RENDERING_ORDER || renderState.panoramaRenderState != null) {
            markBypass();
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.gui == null
            || mc.gui.screen() != null || mc.gui.overlay() != null
            || mc.gameRenderer == null) {
            markBypass();
            return false;
        }
        WindowRenderState wrs = mc.gameRenderer.gameRenderState().windowRenderState;
        int width = wrs.width;
        int height = wrs.height;
        int scale = wrs.guiScale;
        if (width <= 0 || height <= 0 || scale <= 0) {
            markBypass();
            return false;
        }

        boolean cacheable;
        try {
            cacheable = recordSnapshot(renderState, width, height, scale);
        } catch (RuntimeException ex) {
            handleErrors++;
            clearCurrRefs();
            markBypass();
            return false;
        }
        if (!cacheable) {
            clearCurrRefs();
            markBypass();
            return false;
        }

        if (canReplay(renderer, itemAtlas, rendererCachedGuiScale, width, height, scale)) {
            try {
                replay(mc, guiProjection, guiProjectionMatrixBuffer, width, height, scale);
                vertexBuffer.endFrame();
                renderState.reset();
                clearCurrRefs();
                cacheHits++;
                if (cachedDrawCount == 0) {
                    cacheEmptyHits++;
                }
                return true;
            } catch (RuntimeException ex) {
                handleErrors++;
                invalidateAndClose();
                clearCurrRefs();
                return false;
            }
        }

        // Cache miss on a cacheable HUD frame: let vanilla prepare, upload, and draw, then capture.
        pendingCapture = true;
        pendingWidth = width;
        pendingHeight = height;
        pendingScale = scale;
        pendingHasItems = currHasItems;
        return false;
    }

    /**
     * Hooked inside {@code GuiRenderer.render} immediately before {@code StagedVertexBuffer.endDraw()}.
     * Retires any previous cached vertex buffer safely through {@code StagedVertexBuffer}'s fence-guarded
     * pool, and detaches the freshly uploaded vertex buffer when capturing a new HUD snapshot.
     */
    @SuppressWarnings("unchecked")
    public static void onBeforeEndDraw(
        GuiRenderer renderer,
        List<?> draws,
        StagedVertexBuffer vertexBuffer,
        int firstDrawIndexAfterBlur,
        GuiItemAtlas itemAtlas
    ) {
        if (!HANDLES_OK) {
            return;
        }
        if (!pendingCapture && cachedVb == null) {
            return;
        }
        try {
            Object pool = VH_SVB_VB_POOL.get(vertexBuffer);
            List<GpuBuffer> used = (List<GpuBuffer>) VH_POOL_USED.get(pool);

            // Retire previous cached buffer via the pool's fence-guarded recycle path.
            if (cachedVb != null) {
                GpuBuffer old = cachedVb;
                cachedVb = null;
                cachedVbSlice = null;
                if (!old.isClosed()) {
                    if (cachedRenderer == renderer) {
                        used.add(old);
                    } else {
                        old.close();
                    }
                }
            }
            clearCachedDraws();
            cacheValid = false;

            if (!pendingCapture) {
                clearCurrRefs();
                clearPrevRefs();
                return;
            }
            pendingCapture = false;

            int drawCount = draws.size();
            if (firstDrawIndexAfterBlur < drawCount || drawCount > MAX_CACHED_DRAWS) {
                clearCurrRefs();
                bypasses++;
                return;
            }
            if (drawCount == 0) {
                commitSnapshot(renderer, itemAtlas, null, 0);
                cacheMisses++;
                return;
            }

            GpuBuffer curIb = (GpuBuffer) VH_SVB_CUR_IB.get(vertexBuffer);
            GpuBuffer curVb = (GpuBuffer) VH_SVB_CUR_VB.get(vertexBuffer);
            if (curIb != null) {
                clearCurrRefs();
                bypasses++;
                return;
            }
            if (curVb == null) {
                // All draws were empty (0 vertices uploaded).
                commitSnapshot(renderer, itemAtlas, null, 0);
                cacheMisses++;
                return;
            }

            if (cachedDraws.length < drawCount) {
                cachedDraws = new CachedDraw[Math.max(drawCount, cachedDraws.length * 2)];
            }
            int outCount = 0;
            for (int i = 0; i < drawCount; i++) {
                Object d = draws.get(i);
                StagedVertexBuffer.Draw svbDraw = (StagedVertexBuffer.Draw) VH_DRAW_SVB.get(d);
                StagedVertexBuffer.ExecuteInfo exec = vertexBuffer.getExecuteInfo(svbDraw);
                if (exec == null) {
                    continue;
                }
                if (exec.customIndexBuffer() != null || exec.vertexBuffer() != curVb) {
                    clearCachedDraws();
                    clearCurrRefs();
                    bypasses++;
                    return;
                }
                ScreenRectangle sci = (ScreenRectangle) VH_DRAW_SCISSOR.get(d);
                boolean hasSci = false;
                int sx = 0;
                int sy = 0;
                int sw = 0;
                int sh = 0;
                if (sci != null) {
                    hasSci = true;
                    int left = sci.left() * pendingScale;
                    int top = sci.top() * pendingScale;
                    int right = Math.min(sci.right() * pendingScale, pendingWidth);
                    int bottom = Math.min(sci.bottom() * pendingScale, pendingHeight);
                    sw = Math.max(0, right - left);
                    sh = Math.max(0, bottom - top);
                    if (sw == 0 || sh == 0) {
                        continue;
                    }
                    sx = left;
                    sy = pendingHeight - bottom;
                }
                RenderPipeline pipe = (RenderPipeline) VH_DRAW_PIPE.get(d);
                TextureSetup ts = (TextureSetup) VH_DRAW_TEX.get(d);
                cachedDraws[outCount++] = new CachedDraw(
                    pipe,
                    ts.texure0(), ts.sampler0(),
                    ts.texure1(), ts.sampler1(),
                    ts.texure2(), ts.sampler2(),
                    hasSci, sx, sy, sw, sh,
                    exec.baseVertex(),
                    exec.firstIndex(),
                    exec.indexCount(),
                    exec.topology()
                );
            }
            cachedDrawCount = outCount;

            if (outCount == 0) {
                commitSnapshot(renderer, itemAtlas, null, 0);
                cacheMisses++;
                return;
            }

            // Detach curVb from usedThisFrame so StagedVertexBuffer will not recycle or overwrite it.
            if (!removeIdentity(used, curVb)) {
                clearCachedDraws();
                clearCurrRefs();
                bypasses++;
                return;
            }
            commitSnapshot(renderer, itemAtlas, curVb, outCount);
            cacheMisses++;
        } catch (RuntimeException ex) {
            handleErrors++;
            pendingCapture = false;
            clearCurrRefs();
            invalidateAndClose();
        }
    }

    /** Hooked at {@code GuiRenderer.invalidateItemAtlas} head. */
    public static void onInvalidate(GuiRenderer renderer) {
        if (renderer == null || renderer == cachedRenderer) {
            invalidateAndClose();
        }
    }

    /** Hooked at {@code GuiRenderer.close} head. */
    public static void onClose(GuiRenderer renderer) {
        if (renderer == null || renderer == cachedRenderer) {
            pendingCapture = false;
            clearCurrRefs();
            invalidateAndClose();
        }
    }

    private static void markBypass() {
        bypasses++;
        if (cacheValid) {
            cacheValid = false;
            clearPrevRefs();
            clearCachedDraws();
            invalidations++;
        }
        // Any retained cachedVb is returned to the pool safely in onBeforeEndDraw.
    }

    private static void invalidateAndClose() {
        if (cacheValid || cachedVb != null) {
            invalidations++;
        }
        cacheValid = false;
        cachedRenderer = null;
        cachedItemAtlas = null;
        cachedHasItems = false;
        clearCachedDraws();
        clearPrevRefs();
        GpuBuffer vb = cachedVb;
        cachedVb = null;
        cachedVbSlice = null;
        if (vb != null && !vb.isClosed()) {
            vb.close();
        }
    }

    private static void commitSnapshot(GuiRenderer renderer, GuiItemAtlas itemAtlas, GpuBuffer vb, int drawCount) {
        int[] tmpTok = prevTokens;
        prevTokens = currTokens;
        currTokens = tmpTok;
        prevTokenLen = currTokenLen;
        currTokenLen = 0;

        Object[] tmpRefs = prevRefs;
        int oldPrevRefLen = prevRefLen;
        prevRefs = currRefs;
        currRefs = tmpRefs;
        prevRefLen = currRefLen;
        currRefLen = 0;
        if (oldPrevRefLen > 0) {
            Arrays.fill(currRefs, 0, oldPrevRefLen, null);
        }

        byte[] tmpMode = prevRefEqMode;
        prevRefEqMode = currRefEqMode;
        currRefEqMode = tmpMode;

        cachedRenderer = renderer;
        cachedItemAtlas = itemAtlas;
        cachedWidth = pendingWidth;
        cachedHeight = pendingHeight;
        cachedScale = pendingScale;
        cachedHasItems = pendingHasItems;
        cachedVb = vb;
        cachedVbSlice = vb != null ? vb.slice() : null;
        cachedDrawCount = drawCount;
        cacheValid = true;
    }

    private static boolean canReplay(
        GuiRenderer renderer,
        GuiItemAtlas itemAtlas,
        int rendererCachedGuiScale,
        int width,
        int height,
        int scale
    ) {
        if (!cacheValid || cachedRenderer != renderer
            || cachedWidth != width || cachedHeight != height || cachedScale != scale) {
            return false;
        }
        if (cachedHasItems && (itemAtlas == null || itemAtlas != cachedItemAtlas || rendererCachedGuiScale != scale)) {
            return false;
        }
        if (currTokenLen != prevTokenLen || currRefLen != prevRefLen) {
            return false;
        }
        if (!Arrays.equals(currTokens, 0, currTokenLen, prevTokens, 0, prevTokenLen)) {
            return false;
        }
        for (int i = 0; i < currRefLen; i++) {
            Object a = currRefs[i];
            Object b = prevRefs[i];
            if (a == b) {
                continue;
            }
            if (currRefEqMode[i] != 1 || prevRefEqMode[i] != 1 || !Objects.equals(a, b)) {
                return false;
            }
        }
        if (cachedDrawCount > 0) {
            if (cachedVb == null || cachedVb.isClosed() || cachedVbSlice == null) {
                return false;
            }
            for (int i = 0; i < cachedDrawCount; i++) {
                CachedDraw d = cachedDraws[i];
                if (isViewClosed(d.tex0) || isViewClosed(d.tex1) || isViewClosed(d.tex2)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isViewClosed(GpuTextureView view) {
        return view != null && (view.isClosed() || view.texture().isClosed());
    }

    private static void replay(
        Minecraft mc,
        Projection guiProjection,
        ProjectionMatrixBuffer guiProjectionMatrixBuffer,
        int width,
        int height,
        int scale
    ) {
        int count = cachedDrawCount;
        if (count == 0) {
            return;
        }
        for (int i = 0; i < count; i++) {
            CachedDraw d = cachedDraws[i];
            RenderSystem.getSequentialBuffer(d.topology).requestIndexCount(d.indexCount);
        }
        RenderSystem.resizeAllAutoStorageIndexBuffers();

        guiProjection.setupOrtho(1000.0f, 11000.0f, (float) width / (float) scale, (float) height / (float) scale, true);
        RenderSystem.setProjectionMatrix(
            guiProjectionMatrixBuffer.getBuffer(guiProjection),
            ProjectionType.ORTHOGRAPHIC
        );
        RenderTarget target = mc.gameRenderer.mainRenderTarget();
        GpuBufferSlice dynTransform = RenderSystem.getDynamicUniforms().writeTransform(GUI_TRANSFORM);

        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
            PASS_LABEL, RenderPassLayouts.COLOR_ONLY, target.getColorTextureView(), EMPTY_VIEWS
        )) {
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", dynTransform);

            RenderPipeline lastPipe = null;
            GpuBuffer lastIb = null;
            IndexType lastIt = null;
            GpuTextureView lastT0 = null;
            GpuSampler lastS0 = null;
            GpuTextureView lastT1 = null;
            GpuSampler lastS1 = null;
            GpuTextureView lastT2 = null;
            GpuSampler lastS2 = null;
            boolean scissorKnown = false;
            boolean lastHasSci = false;
            int lastSx = 0;
            int lastSy = 0;
            int lastSw = 0;
            int lastSh = 0;

            for (int i = 0; i < count; i++) {
                CachedDraw d = cachedDraws[i];
                if (d.hasScissor) {
                    if (!scissorKnown || !lastHasSci
                        || d.scissorX != lastSx || d.scissorY != lastSy
                        || d.scissorW != lastSw || d.scissorH != lastSh) {
                        pass.enableScissor(d.scissorX, d.scissorY, d.scissorW, d.scissorH);
                        lastHasSci = true;
                        lastSx = d.scissorX;
                        lastSy = d.scissorY;
                        lastSw = d.scissorW;
                        lastSh = d.scissorH;
                        scissorKnown = true;
                    }
                } else if (!scissorKnown || lastHasSci) {
                    pass.disableScissor();
                    lastHasSci = false;
                    scissorKnown = true;
                }

                boolean pipeChanged = d.pipeline != lastPipe;
                if (pipeChanged) {
                    CompiledRenderPipeline compiled =
                        RenderSystem.getCompiledPipeline(d.pipeline, pass.activeSubpass());
                    pass.setPipeline(compiled);
                    pass.setVertexBuffer(0, cachedVbSlice);
                    lastPipe = d.pipeline;
                }
                if (d.tex0 != null && (pipeChanged || d.tex0 != lastT0 || d.smp0 != lastS0)) {
                    pass.setUniform("Sampler0", d.tex0, d.smp0);
                    lastT0 = d.tex0;
                    lastS0 = d.smp0;
                }
                if (d.tex1 != null && (pipeChanged || d.tex1 != lastT1 || d.smp1 != lastS1)) {
                    pass.setUniform("Sampler1", d.tex1, d.smp1);
                    lastT1 = d.tex1;
                    lastS1 = d.smp1;
                }
                if (d.tex2 != null && (pipeChanged || d.tex2 != lastT2 || d.smp2 != lastS2)) {
                    pass.setUniform("Sampler2", d.tex2, d.smp2);
                    lastT2 = d.tex2;
                    lastS2 = d.smp2;
                }

                RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(d.topology);
                GpuBuffer ib = seq.getBuffer();
                IndexType it = seq.type();
                if (pipeChanged || ib != lastIb || it != lastIt) {
                    pass.setIndexBuffer(ib, it);
                    lastIb = ib;
                    lastIt = it;
                }
                pass.drawIndexed(d.indexCount, 1, d.firstIndex, d.baseVertex, 0);
            }
        }
        drawsReplayed += count;
    }

    @SuppressWarnings("unchecked")
    private static boolean recordSnapshot(GuiRenderState state, int width, int height, int scale) {
        List<?> strata = (List<?>) VH_GRS_STRATA.get(state);
        int firstAfterBlur = (int) VH_GRS_FIRST_AFTER_BLUR.get(state);
        int strataCount = strata.size();
        if (firstAfterBlur < strataCount) {
            return false; // Blur active: fail open.
        }

        currTokenLen = 0;
        currRefLen = 0;
        currOverflow = false;
        currHasItems = false;

        pushInt(width);
        pushInt(height);
        pushInt(scale);
        pushInt(strataCount);

        for (int s = 0; s < strataCount; s++) {
            pushInt(TAG_STRATUM);
            Object node = strata.get(s);
            while (node != null) {
                List<?> pips = (List<?>) VH_NODE_PIPS.get(node);
                if (pips != null && !pips.isEmpty()) {
                    return false;
                }
                List<?> glyphs = (List<?>) VH_NODE_GLYPHS.get(node);
                if (glyphs != null && !glyphs.isEmpty()) {
                    return false;
                }
                pushInt(TAG_NODE);

                List<GuiElementRenderState> elements = (List<GuiElementRenderState>) VH_NODE_ELEMENTS.get(node);
                int elCount = elements == null ? 0 : elements.size();
                pushInt(elCount);
                for (int i = 0; i < elCount; i++) {
                    if (!recordElement(elements.get(i)) || currOverflow) {
                        return false;
                    }
                }

                List<GuiItemRenderState> items = (List<GuiItemRenderState>) VH_NODE_ITEMS.get(node);
                int itCount = items == null ? 0 : items.size();
                pushInt(itCount);
                for (int i = 0; i < itCount; i++) {
                    GuiItemRenderState item = items.get(i);
                    if (item.oversizedItemBounds() != null) {
                        return false;
                    }
                    TrackingItemStackRenderState isrs = item.itemStackRenderState();
                    if (isrs == null || isrs.isAnimated()) {
                        return false;
                    }
                    currHasItems = true;
                    pushInt(TAG_ITEM);
                    pushPose(item.pose());
                    pushInt(item.x());
                    pushInt(item.y());
                    pushScissor(item.scissorArea());
                    pushRef(isrs.getModelIdentity(), true);
                    if (currOverflow) {
                        return false;
                    }
                }

                List<GuiTextRenderState> texts = (List<GuiTextRenderState>) VH_NODE_TEXTS.get(node);
                int txCount = texts == null ? 0 : texts.size();
                pushInt(txCount);
                for (int i = 0; i < txCount; i++) {
                    if (!recordText(texts.get(i)) || currOverflow) {
                        return false;
                    }
                }

                node = VH_NODE_UP.get(node);
            }
        }
        return !currOverflow;
    }

    private static boolean recordElement(GuiElementRenderState el) {
        if (el instanceof BlitRenderState b) {
            GuiPipeline pipe = b.pipeline();
            if (pipe == GuiPipeline.END_PORTAL) {
                return false;
            }
            pushInt(TAG_BLIT);
            pushRef(pipe, false);
            pushTextureSetup(b.textureSetup());
            pushPose(b.pose());
            pushInt(b.x0());
            pushInt(b.y0());
            pushInt(b.x1());
            pushInt(b.y1());
            pushInt(Float.floatToRawIntBits(b.u0()));
            pushInt(Float.floatToRawIntBits(b.u1()));
            pushInt(Float.floatToRawIntBits(b.v0()));
            pushInt(Float.floatToRawIntBits(b.v1()));
            pushInt(b.color());
            pushScissor(b.scissorArea());
            return true;
        }
        if (el instanceof ColoredRectangleRenderState r) {
            GuiPipeline pipe = r.pipeline();
            if (pipe == GuiPipeline.END_PORTAL) {
                return false;
            }
            pushInt(TAG_RECT);
            pushRef(pipe, false);
            pushTextureSetup(r.textureSetup());
            pushPose(r.pose());
            pushInt(r.x0());
            pushInt(r.y0());
            pushInt(r.x1());
            pushInt(r.y1());
            pushInt(r.col1());
            pushInt(r.col2());
            pushScissor(r.scissorArea());
            return true;
        }
        if (el instanceof TiledBlitRenderState t) {
            GuiPipeline pipe = t.pipeline();
            if (pipe == GuiPipeline.END_PORTAL) {
                return false;
            }
            pushInt(TAG_TILED);
            pushRef(pipe, false);
            pushTextureSetup(t.textureSetup());
            pushPose(t.pose());
            pushInt(t.tileWidth());
            pushInt(t.tileHeight());
            pushInt(t.x0());
            pushInt(t.y0());
            pushInt(t.x1());
            pushInt(t.y1());
            pushInt(Float.floatToRawIntBits(t.u0()));
            pushInt(Float.floatToRawIntBits(t.u1()));
            pushInt(Float.floatToRawIntBits(t.v0()));
            pushInt(Float.floatToRawIntBits(t.v1()));
            pushInt(t.color());
            pushScissor(t.scissorArea());
            return true;
        }
        return false; // Unsupported element type: fail open.
    }

    private static boolean recordText(GuiTextRenderState txt) {
        Font font = (Font) VH_TEXT_FONT.get(txt);
        FormattedCharSequence seq = (FormattedCharSequence) VH_TEXT_SEQ.get(txt);
        int x = (int) VH_TEXT_X.get(txt);
        int y = (int) VH_TEXT_Y.get(txt);
        int color = (int) VH_TEXT_COLOR.get(txt);
        int bg = (int) VH_TEXT_BG.get(txt);
        boolean shadow = (boolean) VH_TEXT_SHADOW.get(txt);
        boolean includeEmpty = (boolean) VH_TEXT_EMPTY.get(txt);

        pushInt(TAG_TEXT);
        pushRef(font, false);
        pushPose(txt.pose);
        pushInt(x);
        pushInt(y);
        pushInt(color);
        pushInt(bg);
        pushInt((shadow ? 1 : 0) | (includeEmpty ? 2 : 0));
        pushScissor(txt.scissor);

        sinkLastStyle = null;
        sinkAbort = false;
        if (seq != null) {
            seq.accept(TEXT_SINK);
        }
        sinkLastStyle = null;
        if (sinkAbort || currOverflow) {
            return false;
        }
        pushInt(TAG_TEXT_END);
        return true;
    }

    private static void pushTextureSetup(TextureSetup ts) {
        pushRef(ts.texure0(), false);
        pushRef(ts.sampler0(), false);
        pushRef(ts.texure1(), false);
        pushRef(ts.sampler1(), false);
        pushRef(ts.texure2(), false);
        pushRef(ts.sampler2(), false);
    }

    private static void pushPose(Matrix3x2fc pose) {
        pushInt(Float.floatToRawIntBits(pose.m00()));
        pushInt(Float.floatToRawIntBits(pose.m01()));
        pushInt(Float.floatToRawIntBits(pose.m10()));
        pushInt(Float.floatToRawIntBits(pose.m11()));
        pushInt(Float.floatToRawIntBits(pose.m20()));
        pushInt(Float.floatToRawIntBits(pose.m21()));
    }

    private static void pushScissor(ScreenRectangle sci) {
        if (sci == null) {
            pushInt(0);
        } else {
            pushInt(1);
            pushInt(sci.left());
            pushInt(sci.top());
            pushInt(sci.width());
            pushInt(sci.height());
        }
    }

    private static void pushInt(int v) {
        int idx = currTokenLen;
        if (idx >= MAX_TOKENS) {
            currOverflow = true;
            return;
        }
        if (idx >= currTokens.length) {
            currTokens = Arrays.copyOf(currTokens, Math.min(MAX_TOKENS, currTokens.length * 2));
        }
        currTokens[idx] = v;
        currTokenLen = idx + 1;
    }

    private static void pushRef(Object ref, boolean valueEquals) {
        int idx = currRefLen;
        if (idx >= MAX_REFS) {
            currOverflow = true;
            return;
        }
        if (idx >= currRefs.length) {
            int next = Math.min(MAX_REFS, currRefs.length * 2);
            currRefs = Arrays.copyOf(currRefs, next);
            currRefEqMode = Arrays.copyOf(currRefEqMode, next);
        }
        currRefs[idx] = ref;
        currRefEqMode[idx] = valueEquals ? (byte) 1 : (byte) 0;
        currRefLen = idx + 1;
    }

    private static void clearCurrRefs() {
        if (currRefLen > 0) {
            Arrays.fill(currRefs, 0, currRefLen, null);
            currRefLen = 0;
        }
        currTokenLen = 0;
    }

    private static void clearPrevRefs() {
        if (prevRefLen > 0) {
            Arrays.fill(prevRefs, 0, prevRefLen, null);
            prevRefLen = 0;
        }
        prevTokenLen = 0;
    }

    private static void clearCachedDraws() {
        if (cachedDrawCount > 0) {
            Arrays.fill(cachedDraws, 0, cachedDrawCount, null);
            cachedDrawCount = 0;
        }
    }

    private static boolean removeIdentity(List<GpuBuffer> list, GpuBuffer target) {
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i) == target) {
                list.remove(i);
                return true;
            }
        }
        return false;
    }

    private static DebugScreenOverlay lastClearedDebugOverlay;
    private static DebugScreenEntryList lastDebugEntriesList;
    private static long lastDebugEntriesVersion = Long.MIN_VALUE;
    private static boolean lastDebugEntriesEmpty;

    /**
     * {@code HEAD_VETO} on {@code Hud.extractDebugOverlay(GuiGraphicsExtractor)}.
     *
     * <p>In Minecraft 26.4.1, {@code DebugScreenOverlay.extractRenderState} calls
     * {@code clearColumnCache()} (allocating 4 fresh {@code ArrayList}s) on every frame while the
     * HUD is hidden or no debug entries are enabled, and copies the enabled list via
     * {@code List.copyOf}. Once {@code clearColumnCache()} has run once for the inactive overlay,
     * subsequent inactive frames are exact no-ops.
     */
    public static boolean shouldSkipDebugOverlay(Hud hud, DebugScreenOverlay overlay) {
        if ((!enabled && !RenderAccelState.stateDedup) || RenderAccelState.DISABLE_DEBUG_OVERLAY
            || hud == null || overlay == null || Mc264HudPhases.hasHudPhaseSubscriber()) {
            lastClearedDebugOverlay = null;
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.gui == null) {
            lastClearedDebugOverlay = null;
            return false;
        }
        boolean inactive = !mc.isGameLoadFinished() || (hud.isHidden() && mc.gui.screen() == null);
        if (!inactive) {
            DebugScreenEntryList entries = mc.debugEntries;
            if (entries == null) {
                lastClearedDebugOverlay = null;
                return false;
            }
            long ver = entries.getCurrentlyEnabledVersion();
            if (entries != lastDebugEntriesList || ver != lastDebugEntriesVersion) {
                lastDebugEntriesList = entries;
                lastDebugEntriesVersion = ver;
                lastDebugEntriesEmpty = entries.getCurrentlyEnabled().isEmpty();
            }
            inactive = lastDebugEntriesEmpty;
        }
        if (inactive) {
            if (lastClearedDebugOverlay == overlay) {
                RenderAccelState.debugOverlaySkipped++;
                return true;
            }
            // Let vanilla execute clearColumnCache() once on transition to inactive.
            lastClearedDebugOverlay = overlay;
            return false;
        }
        lastClearedDebugOverlay = null;
        return false;
    }

    /** Resets all telemetry counters. */
    public static void resetStats() {
        cacheHits = 0L;
        cacheMisses = 0L;
        cacheEmptyHits = 0L;
        bypasses = 0L;
        invalidations = 0L;
        drawsReplayed = 0L;
        vignetteSkipped = 0L;
        vignetteDrawn = 0L;
        handleErrors = 0L;
    }

    /** Returns a single-line summary of HUD cache and vignette-skip counters. */
    public static String statsSummary() {
        long total = cacheHits + cacheMisses;
        String hitPct = total == 0L ? "0.0" : String.format(java.util.Locale.ROOT, "%.1f", (100.0 * cacheHits) / total);
        return "[marrow-accel] hud_cache"
            + " active=" + isHudCacheActive()
            + " vignette_skip=" + isVignetteSkipActive()
            + " hits=" + cacheHits
            + " emptyHits=" + cacheEmptyHits
            + " misses=" + cacheMisses
            + " hitRate=" + hitPct + "%"
            + " bypasses=" + bypasses
            + " invalidations=" + invalidations
            + " drawsReplayed=" + drawsReplayed
            + " vignetteSkipped=" + vignetteSkipped
            + " vignetteDrawn=" + vignetteDrawn
            + " handleErrs=" + handleErrors;
    }
}