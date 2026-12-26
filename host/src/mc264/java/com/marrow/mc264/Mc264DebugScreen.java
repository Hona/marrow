package com.marrow.mc264;

import com.marrow.bridge.MarrowRegistryReset;
import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.InputDpiNormalizer;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.GpuDevice;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.client.ClientBrandRetriever;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.client.gui.components.debug.DebugColumn;
import net.minecraft.client.gui.components.debug.DebugCustomRenderer;
import net.minecraft.client.gui.components.debug.DebugEntrySystemSpecs;
import net.minecraft.client.gui.components.debug.DebugFact;
import net.minecraft.client.gui.components.debug.DebugGroup;
import net.minecraft.client.gui.components.debug.DebugGroupContents;
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer;
import net.minecraft.client.gui.components.debug.DebugScreenEntry;
import net.minecraft.client.gui.components.debug.DebugScreenEntryList;
import net.minecraft.client.gui.components.debug.DebugScreenEntryStatus;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Util;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateHolder;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Client-only Minecraft {@code 26.4.1} bridge for the F3 debug screen:
 * {@link DebugScreenOverlay} state/control, vanilla {@link DebugColumn} text suppression
 * (preserving {@code F3+1/2/3/4} charts/custom renderers and {@code ALWAYS_ON} entries),
 * {@link BuiltInClientRegistries#DEBUG_SCREEN_ENTRY} registration and {@code MDE1} snapshots,
 * lazy host-redacted {@code MDT1} telemetry, {@code MDG1} 20-block target pick,
 * {@link HostAbi#HOOK_DEBUG_KEY} ({@code KeyboardHandler.handleDebugKeys}), and bounded
 * {@link Options} render/simulation distance access.
 *
 * <p>Never reference this class from dedicated-server execution paths.
 */
public final class Mc264DebugScreen {
    private static final long SLIME_CHUNK_SALT = 0x3ad8025fL;
    private static final long ALLOC_SAMPLE_WINDOW_NS = 500_000_000L;
    private static final AtomicInteger RESET_SEQ = new AtomicInteger(0);
    private static final Object REG_LOCK = new Object();
    private static final ConcurrentHashMap<Long, MarrowDebugScreenEntry> MOD_ENTRIES = new ConcurrentHashMap<>();
    private static final List<MarrowDebugScreenEntry> DEFAULT_IN_OVERLAY_ENTRIES = new ArrayList<>();
    private static volatile boolean bootstrapped;

    // Non-blocking integrated-server chunk cache (render thread only, mirrors DebugScreenOverlay).
    private static ResourceKey<Level> cachedServerDim;
    private static ChunkPos cachedServerPos;
    private static CompletableFuture<LevelChunk> cachedServerChunkFuture;

    // Per-frame lazy telemetry cache (render thread only; invalidated on tick/frame/reset).
    private static long lastAllocSampleNs;
    private static long lastAllocUsedBytes;
    private static long lastAllocGcCount;
    private static long lastAllocRateBps;
    private static final int[] SOUND_CH_SCRATCH = new int[4];

    private Mc264DebugScreen() {}

    /** Clears transient per-world facts and cached server-chunk futures on disconnect. */
    static void onDisconnect() {
        cachedServerDim = null;
        cachedServerPos = null;
        cachedServerChunkFuture = null;
        for (MarrowDebugScreenEntry e : MOD_ENTRIES.values()) {
            e.clearFacts();
        }
    }

    /** Clears all mod entry facts and deactivates entries on adapter uninstall/shutdown. */
    static void resetAll() {
        onDisconnect();
        for (MarrowDebugScreenEntry e : MOD_ENTRIES.values()) {
            e.active = false;
        }
        synchronized (REG_LOCK) {
            DEFAULT_IN_OVERLAY_ENTRIES.clear();
        }
        lastAllocSampleNs = 0L;
        lastAllocUsedBytes = 0L;
        lastAllocGcCount = 0L;
        lastAllocRateBps = 0L;
    }

    // ---- Bytecode hooks ----

    /** {@code TAIL} on {@code DebugScreenOverlay.<init>} and {@code DebugScreenOverlay.reset()}. */
    public static void onDebugOverlayReset() {
        RESET_SEQ.incrementAndGet();
        cachedServerDim = null;
        cachedServerPos = null;
        cachedServerChunkFuture = null;
    }

    /** {@code TAIL} on {@code DebugScreenEntries.bootstrap(WritableRegistry)}. */
    public static void onDebugEntriesBootstrap(WritableRegistry<DebugScreenEntry> registry) {
        if (registry == null) {
            return;
        }
        synchronized (REG_LOCK) {
            bootstrapped = true;
            for (MarrowDebugScreenEntry e : MOD_ENTRIES.values()) {
                if (!e.registeredInRegistry && !registry.containsKey(e.key)) {
                    Registry.register(registry, e.key, e);
                    e.registeredInRegistry = true;
                }
            }
        }
    }

    /**
     * {@code HEAD} on {@code DebugScreenEntryList.rebuildCurrentList()}: seeds
     * {@link DebugScreenEntryStatus#IN_OVERLAY} for mod entries registered with
     * {@link DebugScreenCodec#ENTRY_FLAG_DEFAULT_IN_OVERLAY} only when the player has not
     * explicitly configured a status (preserving user {@code NEVER} choices and never calling {@code save()}).
     */
    @SuppressWarnings("unchecked")
    public static void onBeforeRebuildEntryList(Map<?, ?> rawStatuses) {
        if (rawStatuses == null) {
            return;
        }
        synchronized (REG_LOCK) {
            if (DEFAULT_IN_OVERLAY_ENTRIES.isEmpty()) {
                return;
            }
            Map<ResourceKey<DebugScreenEntry>, DebugScreenEntryStatus> statuses =
                (Map<ResourceKey<DebugScreenEntry>, DebugScreenEntryStatus>) rawStatuses;
            for (MarrowDebugScreenEntry e : DEFAULT_IN_OVERLAY_ENTRIES) {
                if (e.active && !statuses.containsKey(e.key)) {
                    statuses.put(e.key, DebugScreenEntryStatus.IN_OVERLAY);
                }
            }
        }
    }

    /**
     * {@code HEAD_VETO} on {@code DebugColumn.add(DebugGroupContents, GuiGraphicsExtractor, Font, int)}.
     * Suppresses vanilla text/fact groups strictly while {@code isOverlayVisible()} is {@code true}
     * and {@link HudPhaseCodec#SUPPRESS_DEBUG_TEXT} is active, preserving {@code ALWAYS_ON} entries
     * when F3 is closed, {@code DebugCustomRenderer} groups (such as {@code F3+4} lightmap), and
     * {@code F3+1/2/3} charts (which render outside {@code DebugColumn}).
     */
    public static boolean shouldSuppressDebugColumnAdd(DebugGroupContents contents) {
        if (contents == null) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || (rt.hudSuppressMask() & HudPhaseCodec.SUPPRESS_DEBUG_TEXT) == 0) {
            return false;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null || mc.debugEntries == null || !mc.debugEntries.isOverlayVisible()) {
            return false;
        }
        if (contents.customRenderers().isEmpty()) {
            return true;
        }
        // Keep custom renderers (e.g. F3+4 lightmap texture) while clearing companion text lines/facts.
        if (!contents.lines().isEmpty()) {
            try {
                contents.lines().clear();
            } catch (UnsupportedOperationException ignored) {
                // Immutable list: allow the custom-renderer group through unchanged.
            }
        }
        if (!contents.facts().isEmpty()) {
            try {
                contents.facts().clear();
            } catch (UnsupportedOperationException ignored) {
                // Immutable list: allow the custom-renderer group through unchanged.
            }
        }
        return false;
    }

    /**
     * {@code HEAD_VETO} (with {@code vetoReturnTrue = true}) on
     * {@code KeyboardHandler.handleDebugKeys(KeyEvent)}. Returning {@code true} makes vanilla
     * set {@code usedDebugKeyAsModifier = true} and honors rebound {@code Options.keyDebugModifier}.
     */
    public static boolean onDebugKey(KeyEvent event) {
        if (event == null) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_DEBUG_KEY) == 0L) {
            return false;
        }
        int scancode = event.key();
        int key = InputDpiNormalizer.sdlKey(scancode);
        if (key < 0) {
            return false;
        }
        int mods = InputDpiNormalizer.maskKeyMods(InputDpiNormalizer.sdlMods(event.modifiers()));
        int outFlags = rt.dispatchDebugKey(key, scancode, mods);
        return outFlags > 0 && (outFlags & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    // ---- Synchronous host upcall dispatcher (CFG_HOST_SYNC_CALL ops 200..210) ----

    /** Handles client-only debug-screen sync calls (no client types in signature for dedicated-server safety). */
    static int handleSyncCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (ad == null || ad.hostRuntime() == null || ad.hostRuntime().isDedicatedServer()) {
            return -1;
        }
        Minecraft mc = ad.clientInstance();
        return switch (op) {
            case DebugScreenCodec.SYNC_OP_DEBUG_OVERLAY_STATE -> handleOverlayState(mc, out, outCap);
            case DebugScreenCodec.SYNC_OP_DEBUG_OVERLAY_CONTROL -> handleOverlayControl(mc, in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_DEBUG_REGISTER_ENTRY -> handleRegisterEntry(ad, mc, in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_DEBUG_SET_FACT -> handleSetFact(in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_DEBUG_CLEAR_ENTRY -> handleClearEntry(in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_DEBUG_CLEAR_SLOT -> handleClearSlot(in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_DEBUG_ENTRIES_SNAPSHOT -> handleEntriesSnapshot(mc, in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_DEBUG_TELEMETRY -> handleTelemetry(mc, in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_DEBUG_TARGET -> handleTarget(mc, in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_GET -> handleOptionGet(mc, in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_SET -> handleOptionSet(mc, in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_CLIPBOARD_GET, DebugScreenCodec.SYNC_OP_CLIPBOARD_SET ->
                Mc264Clipboard.handleSyncCall(ad, mc, op, in, inLen, out, outCap);
            case DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET, DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET ->
                Mc264ScreenText.handleChatInputSyncCall(ad, mc, op, in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (out == null || outCap < 1) {
            return -1;
        }
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    private static int handleOverlayState(Minecraft mc, byte[] out, int outCap) {
        if (mc == null || mc.getWindow() == null || mc.debugEntries == null) {
            return -1;
        }
        Window win = mc.getWindow();
        int guiScale = Math.max(1, win.getGuiScale());
        int winW = Math.max(0, win.getWidth());
        int winH = Math.max(0, win.getHeight());
        int rawDgs = mc.options != null ? mc.options.debugGuiScale().get().intValue() : -1;
        boolean unicode = mc.isEnforceUnicode();
        int resolved;
        if (rawDgs == -1) {
            resolved = guiScale;
        } else if (rawDgs == 0) {
            resolved = win.calculateScale(0, unicode) / 2;
        } else {
            resolved = win.calculateScale(rawDgs, unicode);
        }
        int debugScale;
        int debugW;
        int debugH;
        if (resolved > 0 && resolved < guiScale) {
            debugScale = resolved;
            debugW = winW / resolved;
            debugH = winH / resolved;
        } else {
            debugScale = guiScale;
            debugW = win.getGuiScaledWidth();
            debugH = win.getGuiScaledHeight();
        }
        DebugScreenOverlay ov = mc.getDebugOverlay();
        int flags = 0;
        if (mc.debugEntries.isOverlayVisible()) flags |= DebugScreenCodec.STATE_OVERLAY_VISIBLE;
        if (ov != null && ov.showDebugScreen()) flags |= DebugScreenCodec.STATE_SHOW_DEBUG_SCREEN;
        if (mc.showOnlyReducedInfo()) flags |= DebugScreenCodec.STATE_REDUCED_DEBUG_INFO;
        if (ov != null && ov.showProfilerChart()) flags |= DebugScreenCodec.STATE_PROFILER_CHART;
        if (ov != null && ov.showFpsCharts()) flags |= DebugScreenCodec.STATE_FPS_CHARTS;
        if (ov != null && ov.showNetworkCharts()) flags |= DebugScreenCodec.STATE_NETWORK_CHARTS;
        if (ov != null && ov.showLightmapTexture()) flags |= DebugScreenCodec.STATE_LIGHTMAP_TEXTURE;
        if (mc.gui != null && mc.gui.hud != null && mc.gui.hud.isHidden()) flags |= DebugScreenCodec.STATE_HUD_HIDDEN;
        if (mc.gui != null && mc.gui.screen() instanceof ChatScreen) flags |= DebugScreenCodec.STATE_CHAT_OPEN;
        if (mc.gui != null && mc.gui.overlay() != null) flags |= DebugScreenCodec.STATE_OVERLAY_OPEN;
        if (mc.level != null) flags |= DebugScreenCodec.STATE_IN_LEVEL;
        if (mc.isLocalServer()) flags |= DebugScreenCodec.STATE_LOCAL_SERVER;
        if (mc.isGameLoadFinished()) flags |= DebugScreenCodec.STATE_GAME_LOAD_FINISHED;
        return DebugScreenCodec.encodeOverlayState(
            out, outCap, flags, guiScale, debugScale, debugW, debugH, winW, winH, RESET_SEQ.get());
    }

    private static int handleOverlayControl(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (mc == null || mc.debugEntries == null || in == null || inLen != 8) {
            return replyBool(out, outCap, false);
        }
        int setMask = le32(in, 0);
        int values = le32(in, 4);
        if ((setMask & ~DebugScreenCodec.CTRL_MASK) != 0 || (values & ~DebugScreenCodec.CTRL_MASK) != 0) {
            return -1;
        }
        DebugScreenEntryList list = mc.debugEntries;
        DebugScreenOverlay ov = mc.getDebugOverlay();
        boolean setVis = (setMask & DebugScreenCodec.CTRL_OVERLAY_VISIBLE) != 0;
        boolean wantVis = (values & DebugScreenCodec.CTRL_OVERLAY_VISIBLE) != 0;
        if (setVis && wantVis && !list.isOverlayVisible()) {
            list.setOverlayVisible(true);
        }
        if (ov != null) {
            if ((setMask & DebugScreenCodec.CTRL_PROFILER_CHART) != 0) {
                boolean want = (values & DebugScreenCodec.CTRL_PROFILER_CHART) != 0;
                if (ov.showProfilerChart() != want) {
                    ov.toggleProfilerChart();
                }
            }
            if ((setMask & DebugScreenCodec.CTRL_FPS_CHARTS) != 0) {
                boolean want = (values & DebugScreenCodec.CTRL_FPS_CHARTS) != 0;
                if (ov.showFpsCharts() != want) {
                    ov.toggleFpsCharts();
                }
            }
            if ((setMask & DebugScreenCodec.CTRL_NETWORK_CHARTS) != 0) {
                boolean want = (values & DebugScreenCodec.CTRL_NETWORK_CHARTS) != 0;
                if (ov.showNetworkCharts() != want) {
                    ov.toggleNetworkCharts();
                }
            }
        }
        if (setVis && !wantVis && list.isOverlayVisible()) {
            list.setOverlayVisible(false);
        }
        return replyBool(out, outCap, true);
    }

    @SuppressWarnings("unchecked")
    private static int handleRegisterEntry(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 12) {
            return -1;
        }
        int slot = le32(in, 0);
        int flags = in[4] & 0xFF;
        int idLen = le16(in, 6);
        int titleLen = le16(in, 8);
        if (!DebugScreenCodec.isValidEntryFlags(flags)
            || idLen <= 0 || idLen > DebugScreenCodec.ENTRY_MAX_ID_BYTES
            || titleLen < 0 || titleLen > DebugScreenCodec.ENTRY_MAX_TITLE_BYTES
            || 12 + idLen + titleLen != inLen) {
            return replyBool(out, outCap, false);
        }
        String idStr = new String(in, 12, idLen, StandardCharsets.UTF_8);
        String title = titleLen == 0 ? "" : new String(in, 12 + idLen, titleLen, StandardCharsets.UTF_8);
        Identifier id = Identifier.tryParse(idStr);
        if (id == null || "minecraft".equals(id.getNamespace())) {
            return replyBool(out, outCap, false);
        }
        long hash = Xxh64.hash(id.toString());
        ResourceKey<DebugScreenEntry> key = ResourceKey.create(ClientRegistries.DEBUG_SCREEN_ENTRY, id);
        boolean defaultInOverlay = (flags & DebugScreenCodec.ENTRY_FLAG_DEFAULT_IN_OVERLAY) != 0;
        synchronized (REG_LOCK) {
            MarrowDebugScreenEntry existing = MOD_ENTRIES.get(Long.valueOf(hash));
            if (existing != null) {
                existing.configure(slot, title, flags);
                DEFAULT_IN_OVERLAY_ENTRIES.remove(existing);
                if (defaultInOverlay) {
                    DEFAULT_IN_OVERLAY_ENTRIES.add(existing);
                }
            } else {
                if (MOD_ENTRIES.size() >= DebugScreenCodec.ENTRY_MAX_COUNT) {
                    return replyBool(out, outCap, false);
                }
                MarrowDebugScreenEntry entry = new MarrowDebugScreenEntry(key, slot, title, flags);
                Registry<DebugScreenEntry> reg = BuiltInClientRegistries.DEBUG_SCREEN_ENTRY;
                if (reg.containsKey(key)) {
                    // Already registered by something outside Marrow.
                    return replyBool(out, outCap, false);
                }
                if (bootstrapped || (reg instanceof MarrowRegistryReset rr && rr.marrow$isFrozen())) {
                    if (!(reg instanceof WritableRegistry<?>)) {
                        ad.hostRuntime().diagnostics().warn("DEBUG_ENTRY_REG_FAIL",
                            "DEBUG_SCREEN_ENTRY is not writable for " + id);
                        return replyBool(out, outCap, false);
                    }
                    WritableRegistry<DebugScreenEntry> writable = (WritableRegistry<DebugScreenEntry>) reg;
                    boolean frozen = reg instanceof MarrowRegistryReset rr && rr.marrow$isFrozen();
                    if (frozen) {
                        Object savedTags = Mc264RegistrySwap.unfreezeForAppend(reg, false);
                        try {
                            Registry.register(writable, key, entry);
                        } finally {
                            Mc264RegistrySwap.freezeAfterAppend(reg, savedTags);
                        }
                    } else {
                        Registry.register(writable, key, entry);
                    }
                    entry.registeredInRegistry = true;
                }
                MOD_ENTRIES.put(Long.valueOf(hash), entry);
                if (defaultInOverlay) {
                    DEFAULT_IN_OVERLAY_ENTRIES.add(entry);
                }
            }
        }
        if (mc != null && mc.debugEntries != null) {
            mc.debugEntries.rebuildCurrentList();
        }
        return replyBool(out, outCap, true);
    }

    private static int handleSetFact(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 16) {
            return -1;
        }
        int slot = le32(in, 0);
        int lblLen = le16(in, 4);
        int valLen = le16(in, 6);
        long hash = le64(in, 8);
        if (lblLen <= 0 || lblLen > DebugScreenCodec.FACT_MAX_LABEL_BYTES
            || valLen < 0 || valLen > DebugScreenCodec.FACT_MAX_VALUE_BYTES
            || 16 + lblLen + valLen != inLen) {
            return replyBool(out, outCap, false);
        }
        MarrowDebugScreenEntry entry = MOD_ENTRIES.get(Long.valueOf(hash));
        if (entry == null || !entry.active || entry.ownerSlot != slot) {
            return replyBool(out, outCap, false);
        }
        String label = new String(in, 16, lblLen, StandardCharsets.UTF_8);
        String value = valLen == 0 ? "" : new String(in, 16 + lblLen, valLen, StandardCharsets.UTF_8);
        return replyBool(out, outCap, entry.setFact(label, value));
    }

    private static int handleClearEntry(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12) {
            return -1;
        }
        int slot = le32(in, 0);
        long hash = le64(in, 4);
        MarrowDebugScreenEntry entry = MOD_ENTRIES.get(Long.valueOf(hash));
        if (entry == null || entry.ownerSlot != slot) {
            return replyBool(out, outCap, false);
        }
        entry.clearFacts();
        return replyBool(out, outCap, true);
    }

    private static int handleClearSlot(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 4) {
            return -1;
        }
        int slot = le32(in, 0);
        for (MarrowDebugScreenEntry entry : MOD_ENTRIES.values()) {
            if (entry.ownerSlot == slot) {
                entry.active = false;
                entry.clearFacts();
            }
        }
        return replyBool(out, outCap, true);
    }

    private static int handleEntriesSnapshot(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (mc == null || mc.debugEntries == null || in == null || inLen != 4) {
            return -1;
        }
        boolean includeVanilla = in[0] != 0;
        boolean reduced = mc.showOnlyReducedInfo();
        ClientLevel clientLevel = mc.level;
        Entity cam = mc.getCameraEntity();
        ServerLevel serverLevel = resolveServerLevel(mc, clientLevel);
        Level displayLevel = serverLevel != null ? serverLevel : clientLevel;
        LevelChunk clientChunk = null;
        LevelChunk serverChunk = null;
        if (cam != null && clientLevel != null) {
            BlockPos bp = cam.blockPosition();
            int cx = bp.getX() >> 4;
            int cz = bp.getZ() >> 4;
            clientChunk = clientLevel.getChunk(cx, cz);
            if (serverLevel != null) {
                serverChunk = pollServerChunk(serverLevel, cx, cz);
            }
        }
        Collection<ResourceKey<DebugScreenEntry>> enabled = mc.debugEntries.getCurrentlyEnabled();
        ArrayList<DebugScreenCodec.EntryGroup> captured = new ArrayList<>();
        for (ResourceKey<DebugScreenEntry> key : enabled) {
            if (key == null) continue;
            Identifier id = key.identifier();
            boolean isVanilla = "minecraft".equals(id.getNamespace());
            if (isVanilla && !includeVanilla) {
                continue;
            }
            DebugScreenEntry entry = BuiltInClientRegistries.DEBUG_SCREEN_ENTRY.getValue(key);
            if (entry == null) continue;
            boolean allowReduced = entry.isAllowed(true);
            if (!entry.isAllowed(reduced)) {
                continue;
            }
            CapturingDisplayer disp = new CapturingDisplayer();
            try {
                entry.display(disp, displayLevel, clientChunk, serverChunk);
            } catch (RuntimeException ex) {
                continue;
            }
            int baseFlags = (allowReduced ? DebugScreenCodec.REC_ALLOWED_IN_REDUCED : 0)
                | (isVanilla ? DebugScreenCodec.REC_IS_VANILLA : 0);
            String idStr = id.toString();
            if (!disp.priorityLines.isEmpty()) {
                captured.add(new DebugScreenCodec.EntryGroup(
                    DebugScreenCodec.SIDE_LEFT, baseFlags | DebugScreenCodec.REC_PRIORITY,
                    idStr, "", disp.priorityLines, List.of()));
            }
            for (Map.Entry<DebugGroup, CapturingGroup> ge : disp.groups.entrySet()) {
                CapturingGroup cg = ge.getValue();
                if (cg.lines.isEmpty() && cg.facts.isEmpty()) {
                    continue;
                }
                DebugGroup grp = ge.getKey();
                int side = DebugScreenCodec.SIDE_AUTO;
                Optional<DebugColumn.Side> pref = grp.preferredColumn();
                if (pref != null && pref.isPresent()) {
                    side = pref.get() == DebugColumn.Side.LEFT
                        ? DebugScreenCodec.SIDE_LEFT
                        : DebugScreenCodec.SIDE_RIGHT;
                }
                Component titleComp = grp.title();
                String title = titleComp != null ? titleComp.getString() : "";
                captured.add(new DebugScreenCodec.EntryGroup(side, baseFlags, idStr, title, cg.lines, cg.facts));
            }
            if (captured.size() >= DebugScreenCodec.ENTRY_MAX_COUNT) {
                break;
            }
        }
        return DebugScreenCodec.encodeEntriesSnapshot(captured, reduced, out, outCap);
    }

    private static int handleTelemetry(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (mc == null || in == null || inLen != 4) {
            return -1;
        }
        boolean hasWorldRead = in[0] != 0;
        boolean reduced = mc.showOnlyReducedInfo();
        DebugScreenCodec.Telemetry t = new DebugScreenCodec.Telemetry();

        // Version & brand
        t.mcVersion = safeStr(SharedConstants.getCurrentVersion().name());
        t.launchedVersion = safeStr(mc.getLaunchedVersion());
        t.clientBrand = safeStr(ClientBrandRetriever.getClientModName());

        // FPS & graphics
        t.fps = mc.getFps();
        t.unlimitedFpsCutoff = Options.UNLIMITED_FRAMERATE_CUTOFF;
        if (mc.options != null) {
            t.fpsLimit = mc.options.framerateLimit().get().intValue();
            if (Boolean.TRUE.equals(mc.options.enableVsync().get())) {
                t.flags |= DebugScreenCodec.MDT1_VSYNC;
            }
            t.biomeBlendRadius = mc.options.biomeBlendRadius().get().intValue();
            if (!reduced) {
                GraphicsPreset gp = mc.options.graphicsPreset().get();
                if (gp != null) {
                    t.graphicsPresetOrd = gp.ordinal();
                    t.graphicsPreset = safeStr(gp.getSerializedName());
                }
                CloudStatus cs = mc.options.cloudStatus().get();
                if (cs != null) {
                    t.cloudStatus = cs.ordinal();
                }
            }
        }
        if (mc.levelExtractor != null) {
            t.lastViewDistance = mc.levelExtractor.lastViewDistance();
            t.renderedSections = mc.levelExtractor.countRenderedSections();
        }
        if (!reduced && mc.smartCull) {
            t.flags |= DebugScreenCodec.MDT1_SMART_CULL;
        }
        if (!reduced && mc.gameRenderer != null) {
            List<Identifier> fx = mc.gameRenderer.getAppliedPostEffects();
            if (fx != null && !fx.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < fx.size(); i++) {
                    if (i > 0) sb.append('\n');
                    sb.append(fx.get(i));
                }
                t.postEffects = sb.toString();
            }
        }

        // Server & connection
        IntegratedServer srv = mc.getSingleplayerServer();
        if (srv != null) {
            t.flags |= DebugScreenCodec.MDT1_HAS_INTEGRATED_SERVER;
            t.serverTickMs = srv.getCurrentSmoothedTickTime();
            if (srv.tickRateManager() != null && srv.tickRateManager().isSprinting()) {
                t.flags |= DebugScreenCodec.MDT1_TICK_SPRINTING;
            }
        }
        ClientPacketListener cpl = mc.getConnection();
        if (cpl != null) {
            t.serverBrand = safeStr(cpl.serverBrand());
            Connection conn = cpl.getConnection();
            if (conn != null) {
                t.flags |= DebugScreenCodec.MDT1_HAS_CONNECTION;
                t.avgSentPackets = conn.getAverageSentPackets();
                t.avgRecvPackets = conn.getAverageReceivedPackets();
            }
        }

        // Renderer section stats & particles
        if (mc.levelRenderer != null) {
            ViewArea va = mc.levelRenderer.viewArea();
            if (va != null) {
                t.viewAreaSize = va.size();
            }
            SectionRenderDispatcher srd = mc.levelRenderer.sectionRenderDispatcher();
            if (srd != null) {
                t.compileQueueSize = srd.getCompileQueueSize();
                t.freeBufferCount = srd.getFreeBufferCount();
            }
        }
        if (mc.particleEngine != null) {
            t.particles = safeStr(mc.particleEngine.countParticles());
        }

        // Level, camera, chunks, location, entities (only sample sensitive fields when permitted!).
        ClientLevel level = mc.level;
        if (level != null) {
            t.flags |= DebugScreenCodec.MDT1_IN_LEVEL;
            TickRateManager trm = level.tickRateManager();
            if (trm != null) {
                t.tickRate = trm.tickrate();
                if (trm.isFrozen()) t.flags |= DebugScreenCodec.MDT1_TICK_FROZEN;
                if (trm.isSteppingForward()) t.flags |= DebugScreenCodec.MDT1_TICK_STEPPING;
            }
            if (hasWorldRead) {
                if (mc.gameRenderer != null && mc.gameRenderer.gameRenderState() != null
                    && mc.gameRenderer.gameRenderState().levelRenderState != null) {
                    t.renderedEntities = mc.gameRenderer.gameRenderState().levelRenderState.entityRenderStates.size();
                }
                t.totalEntities = level.getEntityCount();
                Entity cam = mc.getCameraEntity();
                if (cam != null) {
                    t.flags |= DebugScreenCodec.MDT1_HAS_CAMERA;
                    BlockPos bp = cam.blockPosition();
                    t.chunkRelX = bp.getX() & 15;
                    t.chunkRelY = bp.getY() & 15;
                    t.chunkRelZ = bp.getZ() & 15;
                    if (!reduced) {
                        t.camX = cam.getX();
                        t.camY = cam.getY();
                        t.camZ = cam.getZ();
                        t.camYaw = cam.getYRot();
                        t.camPitch = cam.getXRot();
                        Entity root = cam.getRootVehicle();
                        if (root != null && root != cam) {
                            t.flags |= DebugScreenCodec.MDT1_HAS_VEHICLE;
                            t.vehX = root.getX();
                            t.vehY = root.getY();
                            t.vehZ = root.getZ();
                        }
                        sampleLocation(mc, level, srv, bp, t);
                    }
                }
                if (!reduced) {
                    t.dimensionId = level.dimension().identifier().toString();
                    t.overworldClockTime = level.getOverworldClockTime();
                    ClientChunkCache ccc = level.getChunkSource();
                    if (ccc != null) {
                        t.clientChunksMax = ccc.getMaxChunksCount();
                        t.clientChunksLoaded = ccc.getLoadedChunksCount();
                    }
                    ServerLevel sl = resolveServerLevel(mc, level);
                    if (sl != null) {
                        t.forceloadedChunks = sl.getForceLoadedChunks().size();
                        ServerChunkCache scc = sl.getChunkSource();
                        if (scc != null) {
                            t.serverChunksLoaded = scc.getLoadedChunksCount();
                            NaturalSpawner.SpawnState ss = scc.getLastSpawnState();
                            if (ss != null) {
                                t.flags |= DebugScreenCodec.MDT1_HAS_SPAWN_STATE;
                                t.spawnableChunks = ss.getSpawnableChunkCount();
                                Object2IntMap<MobCategory> counts = ss.getMobCategoryCounts();
                                MobCategory[] cats = MobCategory.values();
                                int lim = Math.min(cats.length, t.mobCounts.length);
                                for (int i = 0; i < lim; i++) {
                                    t.mobCounts[i] = counts.getInt(cats[i]);
                                }
                            }
                        }
                    }
                    if (mc.player != null) {
                        t.mood = mc.player.getCurrentMood();
                    }
                }
            }
        }

        // Sound channels (omitted under reducedDebugInfo).
        if (!reduced) {
            SoundManager sm = mc.getSoundManager();
            if (sm != null) {
                DebugFact fact = new DebugFact();
                sm.fillChannelDebug(fact);
                String chText = fact.result().getString();
                if (DebugScreenCodec.parseSoundChannels(chText, SOUND_CH_SCRATCH)) {
                    t.flags |= DebugScreenCodec.MDT1_HAS_SOUND_CHANNELS;
                    t.soundStaticUsed = SOUND_CH_SCRATCH[0];
                    t.soundStaticMax = SOUND_CH_SCRATCH[1];
                    t.soundStreamUsed = SOUND_CH_SCRATCH[2];
                    t.soundStreamMax = SOUND_CH_SCRATCH[3];
                }
            }
        }

        // JVM memory, GC, CPU, Renderpearl DeviceInfo, GPU util, local wall clock.
        t.javaVersion = safeStr(System.getProperty("java.version"));
        Runtime jvm = Runtime.getRuntime();
        t.memMax = jvm.maxMemory();
        t.memTotal = jvm.totalMemory();
        t.memFree = jvm.freeMemory();
        long gcSum = 0L;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = gc.getCollectionCount();
            if (c > 0L) gcSum += c;
        }
        t.gcCount = gcSum;
        t.allocRateBps = updateAllocRate(t.memTotal - t.memFree, gcSum);
        t.cpuInfo = safeStr(DebugEntrySystemSpecs.getCpuInfo());
        Window win = mc.getWindow();
        if (win != null) {
            t.windowW = win.getWidth();
            t.windowH = win.getHeight();
        }
        GpuDevice dev = RenderSystem.tryGetDevice();
        if (dev != null) {
            DeviceInfo di = dev.getDeviceInfo();
            if (di != null) {
                t.gpuVendor = safeStr(di.vendorName());
                t.gpuName = safeStr(di.name());
                t.graphicsApi = safeStr(di.backendName());
                t.gpuDriver = safeStr(di.driverInfo());
            }
        }
        t.gpuUtilPct = mc.getGpuUtilization();

        LocalDateTime now = LocalDateTime.now();
        t.clockYear = now.getYear();
        t.clockMonth = now.getMonthValue();
        t.clockDay = now.getDayOfMonth();
        t.clockHour = now.getHour();
        t.clockMinute = now.getMinute();
        t.clockSecond = now.getSecond();
        t.clockDayOfWeek = now.getDayOfWeek().getValue();
        t.clockMillis = now.getNano() / 1_000_000;

        // Defense-in-depth redaction inside DebugScreenCodec.
        return DebugScreenCodec.encodeTelemetry(t, reduced, hasWorldRead, out, outCap);
    }

    private static void sampleLocation(
        Minecraft mc,
        ClientLevel level,
        IntegratedServer srv,
        BlockPos bp,
        DebugScreenCodec.Telemetry t
    ) {
        int cx = bp.getX() >> 4;
        int cz = bp.getZ() >> 4;
        int lx = bp.getX() & 15;
        int lz = bp.getZ() & 15;
        boolean insideY = level.isInsideBuildHeight(bp.getY());
        if (insideY) {
            t.flags |= DebugScreenCodec.MDT1_INSIDE_BUILD_HEIGHT;
        }
        LevelChunk cc = level.getChunk(cx, cz);
        if (cc.isEmpty()) {
            t.flags |= DebugScreenCodec.MDT1_CHUNK_EMPTY;
        } else {
            Heightmap.Types[] hts = Heightmap.Types.values();
            int lim = Math.min(hts.length, 6);
            for (int i = 0; i < lim; i++) {
                if (hts[i].sendToClient()) {
                    t.clientHeightmapMask |= (1 << i);
                    t.clientHeightmaps[i] = cc.getHeight(hts[i], lx, lz);
                }
            }
            if (insideY) {
                Identifier biomeKey = level.registryAccess()
                    .lookupOrThrow(Registries.BIOME)
                    .getKey(level.getBiome(bp).value());
                if (biomeKey != null) {
                    t.biomeId = biomeKey.toString();
                }
                LevelLightEngine cle = level.getChunkSource().getLightEngine();
                t.rawBrightness = cle.getRawBrightness(bp, 0);
                t.clientSkyLight = level.getBrightness(LightLayer.SKY, bp);
                t.clientBlockLight = level.getBrightness(LightLayer.BLOCK, bp);
            }
        }
        ServerLevel sl = srv != null ? srv.getLevel(level.dimension()) : null;
        if (sl != null) {
            if (sl.dimension() == Level.OVERWORLD) {
                boolean isSlime = WorldgenRandom.seedSlimeChunk(cx, cz, sl.getSeed(), SLIME_CHUNK_SALT).nextInt(10) == 0;
                t.slimeChunk = isSlime ? DebugScreenCodec.SLIME_YES : DebugScreenCodec.SLIME_NO;
            }
            LevelChunk sc = pollServerChunk(sl, cx, cz);
            if (sc != null) {
                t.flags |= DebugScreenCodec.MDT1_HAS_SERVER_CHUNK;
                Heightmap.Types[] hts = Heightmap.Types.values();
                int lim = Math.min(hts.length, 6);
                for (int i = 0; i < lim; i++) {
                    if (hts[i].keepAfterWorldgen()) {
                        t.serverHeightmapMask |= (1 << i);
                        t.serverHeightmaps[i] = sc.getHeight(hts[i], lx, lz);
                    }
                }
                if (insideY) {
                    LevelLightEngine sle = sl.getChunkSource().getLightEngine();
                    t.serverSkyLight = sle.getLayerListener(LightLayer.SKY).getLightValue(bp);
                    t.serverBlockLight = sle.getLayerListener(LightLayer.BLOCK).getLightValue(bp);
                    float moon = sl.getMoonBrightness(bp);
                    DifficultyInstance di = new DifficultyInstance(
                        sl.getDifficulty(), sl.getOverworldClockTime(), sc.getInhabitedTime(), moon);
                    t.localDifficulty = di.getEffectiveDifficulty();
                    t.clampedDifficulty = di.getSpecialMultiplier();
                    t.flags |= DebugScreenCodec.MDT1_HAS_LOCAL_DIFFICULTY;
                }
            }
        }
    }

    private static ServerLevel resolveServerLevel(Minecraft mc, ClientLevel clientLevel) {
        if (mc == null || clientLevel == null) {
            return null;
        }
        IntegratedServer srv = mc.getSingleplayerServer();
        return srv != null ? srv.getLevel(clientLevel.dimension()) : null;
    }

    private static LevelChunk pollServerChunk(ServerLevel sl, int cx, int cz) {
        ChunkPos pos = new ChunkPos(cx, cz);
        ResourceKey<Level> dim = sl.dimension();
        if (cachedServerChunkFuture == null || !pos.equals(cachedServerPos) || dim != cachedServerDim) {
            cachedServerDim = dim;
            cachedServerPos = pos;
            CompletableFuture<ChunkResult<ChunkAccess>> fut =
                sl.getChunkSource().getChunkFuture(cx, cz, ChunkStatus.FULL, false);
            cachedServerChunkFuture = fut.thenApply(r -> r.orElse(null) instanceof LevelChunk lc ? lc : null);
        }
        return cachedServerChunkFuture.getNow(null);
    }

    private static long updateAllocRate(long usedBytes, long gcCount) {
        long now = System.nanoTime();
        if (lastAllocSampleNs == 0L || gcCount != lastAllocGcCount || usedBytes < lastAllocUsedBytes) {
            lastAllocSampleNs = now;
            lastAllocUsedBytes = usedBytes;
            lastAllocGcCount = gcCount;
            return lastAllocRateBps;
        }
        long dt = now - lastAllocSampleNs;
        if (dt >= ALLOC_SAMPLE_WINDOW_NS) {
            long delta = usedBytes - lastAllocUsedBytes;
            lastAllocRateBps = (long) ((double) delta * 1_000_000_000.0d / (double) dt);
            lastAllocSampleNs = now;
            lastAllocUsedBytes = usedBytes;
        }
        return lastAllocRateBps;
    }

    private static int handleTarget(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (mc == null || in == null || inLen != 4) {
            return -1;
        }
        // Strict fair-play invariant: never leak targeted block/fluid/entity under reducedDebugInfo.
        if (mc.showOnlyReducedInfo()) {
            return 0;
        }
        ClientLevel level = mc.level;
        Entity cam = mc.getCameraEntity();
        if (level == null || cam == null) {
            return 0;
        }
        float rawDist = Float.intBitsToFloat(le32(in, 0));
        if (!Float.isFinite(rawDist)) {
            return -1;
        }
        double dist = Math.clamp(rawDist, 0.0f, DebugScreenCodec.TARGET_MAX_DIST);
        DebugScreenCodec.TargetState blk = null;
        DebugScreenCodec.TargetState fld = null;
        if (dist > 0.0d) {
            HitResult bh = cam.pick(dist, 0.0f, false);
            if (bh instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                BlockPos bp = bhr.getBlockPos();
                BlockState bs = level.getBlockState(bp);
                Identifier id = BuiltInRegistries.BLOCK.getKey(bs.getBlock());
                if (id != null) {
                    blk = new DebugScreenCodec.TargetState(
                        bp.getX(), bp.getY(), bp.getZ(), id.toString(),
                        collectProps(bs), collectTags(bs.tags()));
                }
            }
            HitResult fh = cam.pick(dist, 0.0f, true);
            if (fh instanceof BlockHitResult fhr && fhr.getType() == HitResult.Type.BLOCK) {
                BlockPos fp = fhr.getBlockPos();
                FluidState fs = level.getFluidState(fp);
                if (!fs.isEmpty()) {
                    Identifier id = BuiltInRegistries.FLUID.getKey(fs.getType());
                    if (id != null) {
                        fld = new DebugScreenCodec.TargetState(
                            fp.getX(), fp.getY(), fp.getZ(), id.toString(),
                            collectProps(fs), collectTags(fs.tags()));
                    }
                }
            }
        }
        DebugScreenCodec.TargetEntity ent = null;
        Entity picked = mc.crosshairPickEntity;
        if (picked != null) {
            Identifier eid = BuiltInRegistries.ENTITY_TYPE.getKey(picked.getType());
            if (eid != null) {
                ent = new DebugScreenCodec.TargetEntity(eid.toString(), collectTags(picked.tags()));
            }
        }
        return DebugScreenCodec.encodeTarget(false, blk, fld, ent, out, outCap);
    }

    private static List<DebugScreenCodec.StateProp> collectProps(StateHolder<?, ?> holder) {
        ArrayList<DebugScreenCodec.StateProp> out = new ArrayList<>();
        holder.getValues().forEach(pv -> out.add(formatProp(pv)));
        return out;
    }

    private static <T extends Comparable<T>> DebugScreenCodec.StateProp formatProp(Property.Value<T> pv) {
        Property<T> prop = pv.property();
        T val = pv.value();
        int bk = DebugScreenCodec.PROP_OTHER;
        if (Boolean.TRUE.equals(val)) {
            bk = DebugScreenCodec.PROP_TRUE;
        } else if (Boolean.FALSE.equals(val)) {
            bk = DebugScreenCodec.PROP_FALSE;
        }
        return new DebugScreenCodec.StateProp(prop.getName(), Util.getPropertyName(prop, val), bk);
    }

    private static List<String> collectTags(java.util.stream.Stream<? extends TagKey<?>> stream) {
        ArrayList<String> out = new ArrayList<>();
        stream.forEach(tk -> out.add(tk.location().toString()));
        Collections.sort(out);
        return out;
    }

    private static OptionInstance<Integer> resolveIntOption(Minecraft mc, int optId) {
        if (mc == null || mc.options == null) {
            return null;
        }
        return switch (optId) {
            case DebugScreenCodec.OPT_RENDER_DISTANCE -> mc.options.renderDistance();
            case DebugScreenCodec.OPT_SIMULATION_DISTANCE -> mc.options.simulationDistance();
            case DebugScreenCodec.OPT_BIOME_BLEND_RADIUS -> mc.options.biomeBlendRadius();
            case DebugScreenCodec.OPT_WEATHER_RADIUS -> mc.options.weatherRadius();
            default -> null;
        };
    }

    static int encodeBooleanOption(Boolean value) {
        if (value == null) {
            return -1;
        }
        return value.booleanValue() ? 1 : 0;
    }

    static int handleOptionGet(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 4 || out == null || outCap < 4) {
            return -1;
        }
        int optId = le32(in, 0);
        int v;
        if (optId == DebugScreenCodec.OPT_PARTICLES) {
            if (mc == null || mc.options == null || mc.options.particles() == null) {
                return -1;
            }
            net.minecraft.server.level.ParticleStatus st = mc.options.particles().get();
            if (st == null) {
                return -1;
            }
            v = st.ordinal();
        } else if (optId == DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES) {
            if (mc == null || mc.options == null) {
                return -1;
            }
            OptionInstance<Boolean> opt = mc.options.hideLightningFlash();
            v = encodeBooleanOption(opt != null ? opt.get() : null);
            if (v < 0) {
                return -1;
            }
        } else {
            OptionInstance<Integer> opt = resolveIntOption(mc, optId);
            if (opt == null) {
                return -1;
            }
            v = opt.get().intValue();
        }
        out[0] = (byte) v;
        out[1] = (byte) (v >>> 8);
        out[2] = (byte) (v >>> 16);
        out[3] = (byte) (v >>> 24);
        return 4;
    }

    static int handleOptionSet(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8) {
            return -1;
        }
        int optId = le32(in, 0);
        if (!DebugScreenCodec.isWritableClientOption(optId)) {
            return replyBool(out, outCap, false);
        }
        int val = le32(in, 4);
        if (optId == DebugScreenCodec.OPT_PARTICLES) {
            if (mc == null || mc.options == null || mc.options.particles() == null) {
                return replyBool(out, outCap, false);
            }
            net.minecraft.server.level.ParticleStatus[] vals = net.minecraft.server.level.ParticleStatus.values();
            if (vals.length == 0) {
                return replyBool(out, outCap, false);
            }
            mc.options.particles().set(vals[Math.clamp(val, 0, vals.length - 1)]);
            return replyBool(out, outCap, true);
        }
        OptionInstance<Integer> opt = resolveIntOption(mc, optId);
        if (opt == null) {
            return replyBool(out, outCap, false);
        }
        int lo = switch (optId) {
            case DebugScreenCodec.OPT_RENDER_DISTANCE -> 2;
            case DebugScreenCodec.OPT_BIOME_BLEND_RADIUS -> 0;
            default -> 5;
        };
        int hi = optId == DebugScreenCodec.OPT_BIOME_BLEND_RADIUS ? 7 : 32;
        if (opt.values() instanceof OptionInstance.IntRange range) {
            lo = range.minInclusive();
            hi = range.maxInclusive();
        }
        int clamped = Math.clamp(val, lo, hi);
        opt.set(Integer.valueOf(clamped));
        return replyBool(out, outCap, true);
    }

    // ---- Mod-owned DebugScreenEntry & capturing displayer ----

    private static final class MarrowDebugScreenEntry implements DebugScreenEntry {
        final ResourceKey<DebugScreenEntry> key;
        volatile int ownerSlot;
        volatile boolean active;
        volatile boolean allowReduced;
        volatile DebugGroup group;
        volatile boolean registeredInRegistry;
        private final LinkedHashMap<String, String> facts = new LinkedHashMap<>();

        MarrowDebugScreenEntry(ResourceKey<DebugScreenEntry> key, int ownerSlot, String title, int flags) {
            this.key = key;
            configure(ownerSlot, title, flags);
        }

        void configure(int slot, String title, int flags) {
            this.ownerSlot = slot;
            this.active = true;
            this.allowReduced = (flags & DebugScreenCodec.ENTRY_FLAG_ALLOW_REDUCED) != 0;
            DebugGroup.Builder b = (title == null || title.isEmpty())
                ? DebugGroup.Builder.titleless()
                : DebugGroup.Builder.titled(title);
            if ((flags & DebugScreenCodec.ENTRY_FLAG_PREFER_LEFT) != 0) {
                b.withPreferredColumn(DebugColumn.Side.LEFT);
            } else if ((flags & DebugScreenCodec.ENTRY_FLAG_PREFER_RIGHT) != 0) {
                b.withPreferredColumn(DebugColumn.Side.RIGHT);
            }
            this.group = b.build();
        }

        synchronized boolean setFact(String label, String value) {
            if (!facts.containsKey(label) && facts.size() >= DebugScreenCodec.ENTRY_MAX_FACTS) {
                return false;
            }
            facts.put(label, value);
            return true;
        }

        synchronized void clearFacts() {
            facts.clear();
        }

        @Override
        public boolean isAllowed(boolean reducedDebug) {
            return !reducedDebug || allowReduced;
        }

        @Override
        public void display(DebugScreenDisplayer displayer, Level level, LevelChunk clientChunk, LevelChunk serverChunk) {
            if (!active || displayer == null || level == null) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            DebugGroup g = this.group;
            if (g == null) {
                return;
            }
            ArrayList<Map.Entry<String, String>> snap;
            synchronized (this) {
                if (facts.isEmpty()) {
                    return;
                }
                snap = new ArrayList<>(facts.entrySet());
            }
            for (Map.Entry<String, String> e : snap) {
                final String val = e.getValue();
                displayer.addFactToGroup(g, e.getKey(), f -> f.text(val));
            }
        }
    }

    private static final class CapturingGroup {
        final ArrayList<String> lines = new ArrayList<>();
        final ArrayList<DebugScreenCodec.Fact> facts = new ArrayList<>();
    }

    private static final class CapturingDisplayer implements DebugScreenDisplayer {
        final ArrayList<String> priorityLines = new ArrayList<>();
        final LinkedHashMap<DebugGroup, CapturingGroup> groups = new LinkedHashMap<>();

        private CapturingGroup group(DebugGroup g) {
            return groups.computeIfAbsent(g, k -> new CapturingGroup());
        }

        @Override
        public void addPriorityLine(String line) {
            if (line != null) priorityLines.add(line);
        }

        @Override
        public void addToGroup(DebugGroup g, Collection<String> lines) {
            if (g == null || lines == null) return;
            CapturingGroup cg = group(g);
            for (String s : lines) {
                if (s != null) cg.lines.add(s);
            }
        }

        @Override
        public void addToGroup(DebugGroup g, String line) {
            if (g != null && line != null) group(g).lines.add(line);
        }

        @Override
        public void addFactToGroup(DebugGroup g, String label, Consumer<DebugFact> consumer) {
            if (g == null || label == null || consumer == null) return;
            DebugFact fact = new DebugFact();
            consumer.accept(fact);
            Component res = fact.result();
            group(g).facts.add(new DebugScreenCodec.Fact(label, res != null ? res.getString() : ""));
        }

        @Override
        public void addToGroup(DebugGroup g, DebugCustomRenderer renderer) {
            // Custom renderers (e.g. F3+4 lightmap) stay rendered by vanilla DebugColumn.
        }
    }

    private static String safeStr(String s) {
        return s != null ? s : "";
    }

    private static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    private static long le64(byte[] b, int off) {
        return (le32(b, off) & 0xFFFF_FFFFL) | (((long) le32(b, off + 4)) << 32);
    }
}
