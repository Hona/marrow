package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.marrow.hostcore.HostAbi;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.marrow.hostcore.HostAssetsCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.client.gui.contextualbar.ContextualBar;
import net.minecraft.client.gui.contextualbar.ExperienceBar;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiItemRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Scoreboard;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fStack;

/**
 * Client-only Minecraft {@code 26.4.1} bridge for {@link HostAbi#HOOK_HUD_PHASE} stratum
 * rendering ({@code MHP1}), vanilla HUD bar snapshots ({@code MHB1}), per-mod HUD element
 * suppression and vertical inset offsets ({@code MHC1}), and strictly local client messages.
 *
 * <p>Never reference this class from dedicated-server execution paths.
 */
public final class Mc264HudPhases {
    /** Indexed texture entry resolved from {@code xxh64} sprite keys for {@code MHP_CMD_SPRITE}. */
    record SpriteRef(Identifier textureId, int width, int height) {}

    private static final byte[] CTX_SCRATCH = new byte[HudPhaseCodec.HUD_PHASE_CONTEXT_BYTES];
    private static final byte[] BARS_SCRATCH = new byte[HudPhaseCodec.HUD_BARS_INFO_BYTES];
    private static final byte[] PNG_HDR_SCRATCH = new byte[24];

    // Render-thread cached bar anchors captured directly from vanilla Hud extraction calls.
    private static int lastHealthLeft;
    private static int lastHealthTop;
    private static int lastHealthRowHeight = 10;
    private static int lastRegenHeartIndex = -1;
    private static int lastHealth;
    private static int lastDisplayHealth;
    private static int lastAbsorption;
    private static float lastHealthMax = 20.0f;
    private static boolean lastHealthBlinking;
    private static boolean hasHeartsSample;
    private static int lastArmorLeft;
    private static int lastArmorTop;
    private static boolean hasArmorSample;
    private static int lastFoodRight;
    private static int lastFoodTop;
    private static boolean hasFoodSample;
    private static int lastAirTop;
    private static boolean hasAirSample;

    // Render-thread pose-push tracking so HEAD/FINALLY insets are always strictly balanced.
    private static boolean bossbarInsetPushed;
    private static boolean effectsInsetPushed;
    private static boolean subtitlesInsetPushed;

    // Render-thread sprite alias index (rebuilt lazily when MSPR reloads or on first sprite draw).
    private static volatile boolean spriteIndexDirty = true;
    private static volatile Map<Long, SpriteRef> spriteIndex = Map.of();
    private static boolean warnedStreamDrop;
    private static boolean warnedStreamCorrupt;

    // Active replay target (render thread only, guarded by HostCoreRuntime.hudPhaseGuard).
    private static GuiGraphicsExtractor activeGraphics;
    private static Mc264Adapter activeReplayAdapter;
    private static Minecraft activeReplayMc;
    private static int activeReplayPhase;
    private static final HostCoreRuntime.HudPhaseStreamConsumer REPLAY_CONSUMER =
        Mc264HudPhases::replayStream;
    // Preallocated save stack for MHP1 CMD_PUSH_POSE/CMD_POP_POSE so mods get the full
    // 16-level depth without consuming any of GuiGraphicsExtractor's Matrix3x2fStack(16) slots.
    private static final Matrix3x2f[] POSE_SAVE = new Matrix3x2f[HudPhaseCodec.MHP_MAX_POSE_DEPTH];
    static {
        for (int i = 0; i < POSE_SAVE.length; i++) {
            POSE_SAVE[i] = new Matrix3x2f();
        }
    }
    // Per-frame premultiplied ARGB tint table for MHP1 CMD_ITEM_EX (render thread only).
    private static int pendingItemTintPremulArgb = -1;
    private static final IdentityHashMap<GuiItemRenderState, Integer> TINTED_ITEMS = new IdentityHashMap<>();
    // Direct handle to public DefaultPlayerSkin.get(UUID) so javac does not need authlib's
    // GameProfile on the compile classpath to disambiguate the get(GameProfile) overload.
    private static final MethodHandle DEFAULT_SKIN_BY_UUID = lookupDefaultSkinByUuid();

    private static MethodHandle lookupDefaultSkinByUuid() {
        try {
            return MethodHandles.publicLookup().findStatic(
                DefaultPlayerSkin.class, "get", MethodType.methodType(PlayerSkin.class, UUID.class));
        } catch (ReflectiveOperationException ex) {
            return null;
        }
    }

    static PlayerSkin defaultSkinForUuid(UUID uuid) {
        if (DEFAULT_SKIN_BY_UUID != null && uuid != null) {
            try {
                return (PlayerSkin) DEFAULT_SKIN_BY_UUID.invokeExact(uuid);
            } catch (Throwable ignored) {
                // Fall through to static default skin.
            }
        }
        return DefaultPlayerSkin.getDefaultSkin();
    }

    private Mc264HudPhases() {}

    /** Returns {@code true} when any active, non-quarantined mod subscribes to {@code HOOK_HUD_PHASE}. */
    public static boolean hasHudPhaseSubscriber() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        return rt != null && !rt.isDedicatedServer() && rt.isInitialized()
            && (rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) != 0L;
    }

    /** Marks the {@code xxh64 -> Identifier} sprite index dirty after a resource reload. */
    static void markSpriteIndexDirty() {
        spriteIndexDirty = true;
    }

    /** {@code HEAD} on {@code GuiRenderState.addItem(GuiItemRenderState)}. */
    public static void onGuiRenderStateAddItem(GuiItemRenderState state) {
        int tint = pendingItemTintPremulArgb;
        if (tint != -1 && state != null) {
            TINTED_ITEMS.put(state, Integer.valueOf(tint));
        }
    }

    /** {@code HEAD} on {@code GuiRenderState.reset()}. */
    public static void onGuiRenderStateReset() {
        pendingItemTintPremulArgb = -1;
        if (!TINTED_ITEMS.isEmpty()) {
            TINTED_ITEMS.clear();
        }
    }

    /**
     * Redirects {@code GuiRenderState.addBlitToCurrentLayer} inside
     * {@code GuiRenderer.submitBlitFromItemAtlas} to apply {@code Ui.item_ex}'s premultiplied tint.
     */
    public static void onItemAtlasAddBlit(
        GuiRenderState renderState,
        BlitRenderState blit,
        GuiItemRenderState itemState
    ) {
        if (renderState == null || blit == null) {
            return;
        }
        if (!TINTED_ITEMS.isEmpty() && itemState != null) {
            Integer tint = TINTED_ITEMS.remove(itemState);
            if (tint != null && tint.intValue() != -1) {
                blit = new BlitRenderState(
                    blit.pipeline(),
                    blit.textureSetup(),
                    blit.pose(),
                    blit.x0(),
                    blit.y0(),
                    blit.x1(),
                    blit.y1(),
                    blit.u0(),
                    blit.u1(),
                    blit.v0(),
                    blit.v1(),
                    tint.intValue(),
                    blit.scissorArea(),
                    blit.bounds()
                );
            }
        }
        renderState.addBlitToCurrentLayer(blit);
    }

    /** Resets cached anchors and replay state on disconnect, uninstall, or shutdown. */
    static void reset() {
        pendingItemTintPremulArgb = -1;
        TINTED_ITEMS.clear();
        lastHealthLeft = 0;
        lastHealthTop = 0;
        lastHealthRowHeight = 10;
        lastRegenHeartIndex = -1;
        lastHealth = 0;
        lastDisplayHealth = 0;
        lastAbsorption = 0;
        lastHealthMax = 20.0f;
        lastHealthBlinking = false;
        hasHeartsSample = false;
        lastArmorLeft = 0;
        lastArmorTop = 0;
        hasArmorSample = false;
        lastFoodRight = 0;
        lastFoodTop = 0;
        hasFoodSample = false;
        lastAirTop = 0;
        hasAirSample = false;
        bossbarInsetPushed = false;
        effectsInsetPushed = false;
        subtitlesInsetPushed = false;
        warnedStreamDrop = false;
        warnedStreamCorrupt = false;
    }

    /** Clears cached sprite references across adapter shutdown/uninstall. */
    static void resetAll() {
        reset();
        spriteIndex = Map.of();
        spriteIndexDirty = true;
    }

    /** Ensures {@code marrow.hud_state_region} is bound and refreshes {@code MHB1} on client tick. */
    static void onClientTick(Mc264Adapter ad, Minecraft mc) {
        if (ad == null || mc == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || !rt.isHudMirrorActive()) {
            return;
        }
        rt.ensureHudStateRegion();
        if (mc.gui != null && mc.gui.hud != null && mc.getWindow() != null && mc.level != null) {
            publishBars(rt, mc, mc.gui.hud,
                mc.getWindow().getGuiScaledWidth(),
                mc.getWindow().getGuiScaledHeight());
        }
    }

    /** Refreshes {@code MHB1} right before {@code HOOK_HUD_2D}. */
    static void onBeforeHud2d(Mc264Adapter ad, Minecraft mc, Gui gui) {
        if (ad == null || mc == null || gui == null || gui.hud == null || mc.getWindow() == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || !rt.isHudMirrorActive()) {
            return;
        }
        publishBars(rt, mc, gui.hud,
            mc.getWindow().getGuiScaledWidth(),
            mc.getWindow().getGuiScaledHeight());
    }

    // ---- Suppression & vertical inset hooks ----

    /** {@code HEAD_VETO} on {@code DebugScreenEntryList.isCurrentlyEnabled(ResourceKey)}. */
    public static boolean shouldSuppressDebugEntry(ResourceKey<?> key) {
        if (key != DebugScreenEntries.THREE_DIMENSIONAL_CROSSHAIR) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        return rt != null && (rt.hudSuppressMask() & HudPhaseCodec.SUPPRESS_DEBUG_CROSSHAIR) != 0;
    }

    /** {@code HEAD_VETO} on {@code Hud.displayScoreboardSidebar(GuiGraphicsExtractor, Objective)}. */
    public static boolean shouldSuppressSidebar() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        return rt != null && (rt.hudSuppressMask() & HudPhaseCodec.SUPPRESS_SIDEBAR) != 0;
    }

    /** {@code HEAD_VETO} on {@code Hud.extractTextureOverlay(GuiGraphicsExtractor, Identifier, float)}. */
    public static boolean shouldSuppressTextureOverlay() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        return rt != null && (rt.hudSuppressMask() & HudPhaseCodec.SUPPRESS_TEXTURE_OVERLAY) != 0;
    }

    /** {@code HEAD_VETO} on {@code Hud.extractCrosshair(GuiGraphicsExtractor)}. */
    public static boolean shouldSuppressCrosshair() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        HostCoreRuntime rt = ad != null ? ad.hostRuntime() : null;
        return rt != null && (rt.hudSuppressMask() & HudPhaseCodec.SUPPRESS_CROSSHAIR) != 0;
    }

    /** {@code HEAD_VETO} on {@code Hud.extractHotbarAndDecorations(GuiGraphicsExtractor)}. */
    public static boolean shouldSuppressHotbar() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        HostCoreRuntime rt = ad != null ? ad.hostRuntime() : null;
        return rt != null && (rt.hudSuppressMask() & HudPhaseCodec.SUPPRESS_HOTBAR) != 0;
    }

    /** {@code HEAD_VETO} on {@code Hud.extractRenderState(GuiGraphicsExtractor)}; {@code HOOK_HUD_2D} still runs. */
    public static boolean shouldSuppressAllVanillaHud() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        HostCoreRuntime rt = ad != null ? ad.hostRuntime() : null;
        return rt != null && (rt.hudSuppressMask() & HudPhaseCodec.SUPPRESS_ALL_VANILLA) != 0;
    }

    /** {@code HEAD_VETO} on {@code EffectsInInventory.extractRenderState(GuiGraphicsExtractor)}. */
    public static boolean shouldSuppressInventoryEffects() {
        return (activeSuppressMask() & HudPhaseCodec.SUPPRESS_INVENTORY_EFFECTS) != 0;
    }

    /** Returns {@code true} when {@link HudPhaseCodec#SUPPRESS_HEALTH} is active. */
    public static boolean shouldSuppressHealth() {
        return (activeSuppressMask() & HudPhaseCodec.SUPPRESS_HEALTH) != 0;
    }

    /** Returns {@code true} when {@link HudPhaseCodec#SUPPRESS_ARMOR} is active. */
    public static boolean shouldSuppressArmor() {
        return (activeSuppressMask() & HudPhaseCodec.SUPPRESS_ARMOR) != 0;
    }

    /** Returns {@code true} when {@link HudPhaseCodec#SUPPRESS_FOOD} is active. */
    public static boolean shouldSuppressFood() {
        return (activeSuppressMask() & HudPhaseCodec.SUPPRESS_FOOD) != 0;
    }

    /** Returns {@code true} when {@link HudPhaseCodec#SUPPRESS_AIR} is active. */
    public static boolean shouldSuppressAir() {
        return (activeSuppressMask() & HudPhaseCodec.SUPPRESS_AIR) != 0;
    }

    /** {@code HEAD_VETO} on {@code Hud.extractVehicleHealth(GuiGraphicsExtractor)}. */
    public static boolean shouldSuppressVehicleHealth() {
        return (activeSuppressMask() & HudPhaseCodec.SUPPRESS_VEHICLE_HEALTH) != 0;
    }

    /** Returns {@code true} when {@link HudPhaseCodec#SUPPRESS_XP} is active. */
    public static boolean shouldSuppressXp() {
        return (activeSuppressMask() & HudPhaseCodec.SUPPRESS_XP) != 0;
    }

    /** Returns {@code true} when {@link HudPhaseCodec#SUPPRESS_ATTACK_INDICATOR} is active. */
    public static boolean shouldSuppressAttackIndicator() {
        return (activeSuppressMask() & HudPhaseCodec.SUPPRESS_ATTACK_INDICATOR) != 0;
    }

    /** Returns {@code true} only for {@link ExperienceBar} when {@link HudPhaseCodec#SUPPRESS_XP} is set. */
    static boolean shouldSuppressContextualBar(ContextualBar bar, int suppressMask) {
        return (suppressMask & HudPhaseCodec.SUPPRESS_XP) != 0 && bar instanceof ExperienceBar;
    }

    /**
     * {@code redirectInvoke} for {@code ContextualBar.extractBackground(GuiGraphicsExtractor)} in
     * {@code Hud.extractHotbarAndDecorations}. Skips only {@link ExperienceBar} when
     * {@link HudPhaseCodec#SUPPRESS_XP} is active, keeping {@code JumpableVehicleBar} and
     * {@code LocatorBar} visible.
     */
    public static void extractContextualBarBackground(ContextualBar bar, GuiGraphicsExtractor graphics) {
        if (shouldSuppressContextualBar(bar, activeSuppressMask())) {
            return;
        }
        bar.extractBackground(graphics);
    }

    /**
     * {@code redirectInvoke} for {@code ContextualBar.extractRenderState(GuiGraphicsExtractor)} in
     * {@code Hud.extractHotbarAndDecorations}. Skips only {@link ExperienceBar} when
     * {@link HudPhaseCodec#SUPPRESS_XP} is active, keeping {@code JumpableVehicleBar} and
     * {@code LocatorBar} visible.
     */
    public static void extractContextualBarRenderState(ContextualBar bar, GuiGraphicsExtractor graphics) {
        if (shouldSuppressContextualBar(bar, activeSuppressMask())) {
            return;
        }
        bar.extractRenderState(graphics);
    }

    /**
     * {@code redirectInvoke} for {@code ContextualBar.extractExperienceLevel} in
     * {@code Hud.extractHotbarAndDecorations}.
     */
    public static void extractExperienceLevel(GuiGraphicsExtractor graphics, Font font, int level) {
        if (shouldSuppressXp()) {
            return;
        }
        ContextualBar.extractExperienceLevel(graphics, font, level);
    }

    /** Resolves the HUD-only attack indicator option without mutating {@code Options.attackIndicator()}. */
    static Object resolveHudAttackIndicator(OptionInstance<?> option, int suppressMask) {
        if ((suppressMask & HudPhaseCodec.SUPPRESS_ATTACK_INDICATOR) != 0) {
            return AttackIndicatorStatus.OFF;
        }
        return option.get();
    }

    /**
     * {@code redirectInvoke} for {@code Options.attackIndicator().get()} in
     * {@code Hud.extractCrosshair} and {@code Hud.extractItemHotbar}. Returns
     * {@link AttackIndicatorStatus#OFF} when {@link HudPhaseCodec#SUPPRESS_ATTACK_INDICATOR} is
     * active so both indicator styles are skipped while {@link #publishBars} still reports the
     * player's configured setting.
     */
    public static Object getHudAttackIndicator(OptionInstance<?> option) {
        return resolveHudAttackIndicator(option, activeSuppressMask());
    }

    private static int activeSuppressMask() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        HostCoreRuntime rt = ad != null ? ad.hostRuntime() : null;
        return rt != null ? rt.hudSuppressMask() : 0;
    }

    /** {@code HEAD_VETO} on {@code BossHealthOverlay.extractRenderState(GuiGraphicsExtractor)}. */
    public static boolean shouldSuppressBossbar() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        return rt != null && (rt.hudSuppressMask() & HudPhaseCodec.SUPPRESS_BOSSBAR) != 0;
    }

    /** {@code HEAD} on {@code BossHealthOverlay.extractRenderState} (runs after {@link #shouldSuppressBossbar}). */
    public static void onBossbarExtractHead(GuiGraphicsExtractor graphics) {
        bossbarInsetPushed = pushVerticalInset(graphics, HudPhaseCodec.INSET_BOSSBAR_TOP, 1);
    }

    /** {@code FINALLY} on {@code BossHealthOverlay.extractRenderState}. */
    public static void onBossbarExtractExit(GuiGraphicsExtractor graphics) {
        if (bossbarInsetPushed) {
            bossbarInsetPushed = false;
            if (graphics != null) {
                graphics.pose().popMatrix();
            }
        }
    }

    /** {@code HEAD} on {@code Hud.extractEffects(GuiGraphicsExtractor)}. */
    public static void onEffectsExtractHead(GuiGraphicsExtractor graphics) {
        effectsInsetPushed = pushVerticalInset(graphics, HudPhaseCodec.INSET_EFFECTS_TOP, 1);
    }

    /** {@code FINALLY} on {@code Hud.extractEffects(GuiGraphicsExtractor)}. */
    public static void onEffectsExtractExit(GuiGraphicsExtractor graphics) {
        if (effectsInsetPushed) {
            effectsInsetPushed = false;
            if (graphics != null) {
                graphics.pose().popMatrix();
            }
        }
    }

    /** {@code HEAD} on {@code SubtitleOverlay.extractRenderState(GuiGraphicsExtractor)}. */
    public static void onSubtitlesExtractHead(GuiGraphicsExtractor graphics) {
        subtitlesInsetPushed = pushVerticalInset(graphics, HudPhaseCodec.INSET_SUBTITLES_BOTTOM, -1);
    }

    /** {@code FINALLY} on {@code SubtitleOverlay.extractRenderState(GuiGraphicsExtractor)}. */
    public static void onSubtitlesExtractExit(GuiGraphicsExtractor graphics) {
        if (subtitlesInsetPushed) {
            subtitlesInsetPushed = false;
            if (graphics != null) {
                graphics.pose().popMatrix();
            }
        }
    }

    private static boolean pushVerticalInset(GuiGraphicsExtractor graphics, int target, int sign) {
        if (graphics == null) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null) {
            return false;
        }
        int px = rt.hudInsetPx(target);
        if (px <= 0) {
            return false;
        }
        Matrix3x2fStack pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(0.0f, (float) (sign * px));
        return true;
    }

    // ---- HUD phase hooks (Hud.*) ----

    /** {@code HEAD} on {@code Hud.extractRenderState(GuiGraphicsExtractor)}. */
    public static void onHudExtractHead(Hud hud, GuiGraphicsExtractor graphics) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || hud == null || graphics == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || !rt.isHudMirrorActive()) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null || mc.gui == null) {
            return;
        }
        hasHeartsSample = false;
        hasArmorSample = false;
        hasFoodSample = false;
        hasAirSample = false;
        int gw = graphics.guiWidth();
        int gh = graphics.guiHeight();
        publishBars(rt, mc, hud, gw, gh);
        if (mc.gui.screen() instanceof LevelLoadingScreen || hud.isHidden()) {
            return;
        }
        if ((rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) == 0L) {
            return;
        }
        ad.syncViewport(mc);
        ad.syncScreenOpenFlag(mc);
        ad.syncCameraForHud(mc);
        dispatchPhase(ad, rt, mc, hud, graphics, HudPhaseCodec.PHASE_PRE_HUD,
            0, 0, 0, -1, 0, 0, 0, vehicleMaxHearts(cameraPlayer(mc)), 0.0f, false);
    }

    /** {@code TAIL} on {@code Hud.extractRenderState(GuiGraphicsExtractor)}. */
    public static void onHudExtractTail(Hud hud, GuiGraphicsExtractor graphics) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || hud == null || graphics == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) == 0L) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null || mc.gui == null || mc.gui.screen() instanceof LevelLoadingScreen || hud.isHidden()) {
            return;
        }
        dispatchPhase(ad, rt, mc, hud, graphics, HudPhaseCodec.PHASE_POST_HUD,
            0, 0, 0, -1, 0, 0, 0, vehicleMaxHearts(cameraPlayer(mc)), 0.0f, false);
    }

    /** {@code HEAD} on {@code Hud.extractItemHotbar(GuiGraphicsExtractor)}. */
    public static void onHotbarHead(Hud hud, GuiGraphicsExtractor graphics) {
        dispatchSimpleHotbarPhase(hud, graphics, HudPhaseCodec.PHASE_PRE_HOTBAR);
    }

    /** {@code TAIL} on {@code Hud.extractItemHotbar(GuiGraphicsExtractor)}. */
    public static void onHotbarTail(Hud hud, GuiGraphicsExtractor graphics) {
        dispatchSimpleHotbarPhase(hud, graphics, HudPhaseCodec.PHASE_POST_HOTBAR);
    }

    /** {@code TAIL} on {@code Hud.extractHotbarAndDecorations(GuiGraphicsExtractor)}. */
    public static void onHotbarDecorationsTail(Hud hud, GuiGraphicsExtractor graphics) {
        dispatchSimpleHotbarPhase(hud, graphics, HudPhaseCodec.PHASE_POST_HOTBAR_DECORATIONS);
    }

    private static void dispatchSimpleHotbarPhase(Hud hud, GuiGraphicsExtractor graphics, int phase) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || hud == null || graphics == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) == 0L) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null) {
            return;
        }
        int left = graphics.guiWidth() / 2 - 91;
        int top = graphics.guiHeight() - 22;
        dispatchPhase(ad, rt, mc, hud, graphics, phase,
            left, top, 0, -1, lastHealth, lastDisplayHealth, lastAbsorption,
            vehicleMaxHearts(cameraPlayer(mc)), lastHealthMax, lastHealthBlinking);
    }

    /**
     * {@code HEAD_VETO} on static {@code Hud.extractArmor(GuiGraphicsExtractor, Player, int, int, int, int)}.
     * Always runs {@link HudPhaseCodec#PHASE_PRE_ARMOR}; when {@link HudPhaseCodec#SUPPRESS_ARMOR}
     * is active, also runs {@link #onArmorTail} ({@link HudPhaseCodec#PHASE_POST_ARMOR}) and
     * returns {@code true} to skip the vanilla armor draw (since {@code HEAD_VETO} bypasses {@code TAIL}).
     */
    public static boolean onArmorHead(
        GuiGraphicsExtractor graphics,
        Player player,
        int healthTop,
        int heartRows,
        int rowHeight,
        int left
    ) {
        onArmor(graphics, player, healthTop, heartRows, rowHeight, left, HudPhaseCodec.PHASE_PRE_ARMOR);
        if (shouldSuppressArmor()) {
            onArmorTail(graphics, player, healthTop, heartRows, rowHeight, left);
            return true;
        }
        return false;
    }

    /** {@code TAIL} on static {@code Hud.extractArmor(GuiGraphicsExtractor, Player, int, int, int, int)}. */
    public static void onArmorTail(
        GuiGraphicsExtractor graphics,
        Player player,
        int healthTop,
        int heartRows,
        int rowHeight,
        int left
    ) {
        onArmor(graphics, player, healthTop, heartRows, rowHeight, left, HudPhaseCodec.PHASE_POST_ARMOR);
    }

    private static void onArmor(
        GuiGraphicsExtractor graphics,
        Player player,
        int healthTop,
        int heartRows,
        int rowHeight,
        int left,
        int phase
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || graphics == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || !rt.isHudMirrorActive()) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null || mc.gui == null || mc.gui.hud == null) {
            return;
        }
        int armorTop = healthTop - (heartRows - 1) * rowHeight - 10;
        if (phase == HudPhaseCodec.PHASE_PRE_ARMOR) {
            lastArmorLeft = left;
            lastArmorTop = armorTop;
            hasArmorSample = true;
            publishBars(rt, mc, mc.gui.hud, graphics.guiWidth(), graphics.guiHeight());
        }
        if ((rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) == 0L) {
            return;
        }
        dispatchPhase(ad, rt, mc, mc.gui.hud, graphics, phase,
            left, armorTop, rowHeight, -1, lastHealth, lastDisplayHealth, lastAbsorption,
            vehicleMaxHearts(player), lastHealthMax, lastHealthBlinking);
    }

    /**
     * {@code HEAD_VETO} on {@code Hud.extractHearts(...)}. Always runs
     * {@link HudPhaseCodec#PHASE_PRE_HEALTH}; when {@link HudPhaseCodec#SUPPRESS_HEALTH} is active,
     * also runs {@link #onHeartsTail} ({@link HudPhaseCodec#PHASE_POST_HEALTH}) and returns
     * {@code true} to skip vanilla hearts while keeping {@code extractPlayerHealth}'s layout intact.
     */
    public static boolean onHeartsHead(
        Hud hud,
        GuiGraphicsExtractor graphics,
        Player player,
        int left,
        int top,
        int rowHeight,
        int regenHeartIndex,
        float maxHealth,
        int health,
        int displayHealth,
        int absorption,
        boolean blinking
    ) {
        onHearts(hud, graphics, player, left, top, rowHeight, regenHeartIndex,
            maxHealth, health, displayHealth, absorption, blinking, HudPhaseCodec.PHASE_PRE_HEALTH);
        if (shouldSuppressHealth()) {
            onHeartsTail(hud, graphics, player, left, top, rowHeight, regenHeartIndex,
                maxHealth, health, displayHealth, absorption, blinking);
            return true;
        }
        return false;
    }

    /** {@code TAIL} on {@code Hud.extractHearts(...)}. */
    public static void onHeartsTail(
        Hud hud,
        GuiGraphicsExtractor graphics,
        Player player,
        int left,
        int top,
        int rowHeight,
        int regenHeartIndex,
        float maxHealth,
        int health,
        int displayHealth,
        int absorption,
        boolean blinking
    ) {
        onHearts(hud, graphics, player, left, top, rowHeight, regenHeartIndex,
            maxHealth, health, displayHealth, absorption, blinking, HudPhaseCodec.PHASE_POST_HEALTH);
    }

    private static void onHearts(
        Hud hud,
        GuiGraphicsExtractor graphics,
        Player player,
        int left,
        int top,
        int rowHeight,
        int regenHeartIndex,
        float maxHealth,
        int health,
        int displayHealth,
        int absorption,
        boolean blinking,
        int phase
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || hud == null || graphics == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || !rt.isHudMirrorActive()) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null) {
            return;
        }
        if (phase == HudPhaseCodec.PHASE_PRE_HEALTH) {
            lastHealthLeft = left;
            lastHealthTop = top;
            lastHealthRowHeight = rowHeight;
            lastRegenHeartIndex = regenHeartIndex;
            lastHealthMax = maxHealth;
            lastHealth = health;
            lastDisplayHealth = displayHealth;
            lastAbsorption = absorption;
            lastHealthBlinking = blinking;
            hasHeartsSample = true;
            publishBars(rt, mc, hud, graphics.guiWidth(), graphics.guiHeight());
        }
        if ((rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) == 0L) {
            return;
        }
        dispatchPhase(ad, rt, mc, hud, graphics, phase,
            left, top, rowHeight, regenHeartIndex, health, displayHealth, absorption,
            vehicleMaxHearts(player), maxHealth, blinking);
    }

    /**
     * {@code HEAD_VETO} on {@code Hud.extractFood(GuiGraphicsExtractor, Player, int top, int right)}.
     * Always runs {@link HudPhaseCodec#PHASE_PRE_FOOD}; when {@link HudPhaseCodec#SUPPRESS_FOOD} is
     * active, also runs {@link #onFoodTail} ({@link HudPhaseCodec#PHASE_POST_FOOD}) and returns
     * {@code true} to skip the vanilla food bar while keeping the caller's air-bubble Y offset.
     */
    public static boolean onFoodHead(Hud hud, GuiGraphicsExtractor graphics, Player player, int top, int right) {
        onFood(hud, graphics, player, top, right, HudPhaseCodec.PHASE_PRE_FOOD);
        if (shouldSuppressFood()) {
            onFoodTail(hud, graphics, player, top, right);
            return true;
        }
        return false;
    }

    /** {@code TAIL} on {@code Hud.extractFood(GuiGraphicsExtractor, Player, int top, int right)}. */
    public static void onFoodTail(Hud hud, GuiGraphicsExtractor graphics, Player player, int top, int right) {
        onFood(hud, graphics, player, top, right, HudPhaseCodec.PHASE_POST_FOOD);
    }

    private static void onFood(Hud hud, GuiGraphicsExtractor graphics, Player player, int top, int right, int phase) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || hud == null || graphics == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || !rt.isHudMirrorActive()) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null) {
            return;
        }
        if (phase == HudPhaseCodec.PHASE_PRE_FOOD) {
            lastFoodRight = right;
            lastFoodTop = top;
            hasFoodSample = true;
            publishBars(rt, mc, hud, graphics.guiWidth(), graphics.guiHeight());
        }
        if ((rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) == 0L) {
            return;
        }
        dispatchPhase(ad, rt, mc, hud, graphics, phase,
            right, top, lastHealthRowHeight, lastRegenHeartIndex,
            lastHealth, lastDisplayHealth, lastAbsorption,
            vehicleMaxHearts(player), lastHealthMax, lastHealthBlinking);
    }

    /**
     * {@code HEAD_VETO} on {@code Hud.extractAirBubbles(GuiGraphicsExtractor, Player, int, int, int)}.
     * Always runs {@link HudPhaseCodec#PHASE_PRE_AIR}; when {@link HudPhaseCodec#SUPPRESS_AIR} is
     * active, also runs {@link #onAirTail} ({@link HudPhaseCodec#PHASE_POST_AIR}) and returns
     * {@code true} to skip the vanilla air-bubble bar (even when no mod subscribes to
     * {@code HOOK_HUD_PHASE}).
     */
    public static boolean onAirHead(
        Hud hud,
        GuiGraphicsExtractor graphics,
        Player player,
        int vehicleHearts,
        int yLine,
        int right
    ) {
        onAirPre(hud, graphics, player, vehicleHearts, yLine, right);
        if (shouldSuppressAir()) {
            onAirTail(hud, graphics, player, vehicleHearts, yLine, right);
            return true;
        }
        return false;
    }

    private static void onAirPre(
        Hud hud,
        GuiGraphicsExtractor graphics,
        Player player,
        int vehicleHearts,
        int yLine,
        int right
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || hud == null || graphics == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || !rt.isHudMirrorActive()) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null) {
            return;
        }
        int rows = (int) Math.ceil((double) vehicleHearts / 10.0d) - 1;
        int airTop = yLine - rows * 10;
        lastAirTop = airTop;
        hasAirSample = true;
        publishBars(rt, mc, hud, graphics.guiWidth(), graphics.guiHeight());
        if ((rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) == 0L) {
            return;
        }
        dispatchPhase(ad, rt, mc, hud, graphics, HudPhaseCodec.PHASE_PRE_AIR,
            right, airTop, 0, -1, lastHealth, lastDisplayHealth, lastAbsorption,
            vehicleHearts, lastHealthMax, lastHealthBlinking);
    }

    /** {@code TAIL} on {@code Hud.extractAirBubbles(GuiGraphicsExtractor, Player, int, int, int)}. */
    public static void onAirTail(
        Hud hud,
        GuiGraphicsExtractor graphics,
        Player player,
        int vehicleHearts,
        int yLine,
        int right
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || hud == null || graphics == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) == 0L) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null) {
            return;
        }
        int airTop = hasAirSample ? lastAirTop : yLine;
        dispatchPhase(ad, rt, mc, hud, graphics, HudPhaseCodec.PHASE_POST_AIR,
            right, airTop, 0, -1, lastHealth, lastDisplayHealth, lastAbsorption,
            vehicleHearts, lastHealthMax, lastHealthBlinking);
    }

    /** {@code HEAD} on {@code Hud.extractDebugOverlay(GuiGraphicsExtractor)}. */
    public static void onDebugHead(Hud hud, GuiGraphicsExtractor graphics) {
        onDebug(hud, graphics, HudPhaseCodec.PHASE_PRE_DEBUG);
    }

    /** {@code TAIL} on {@code Hud.extractDebugOverlay(GuiGraphicsExtractor)}. */
    public static void onDebugTail(Hud hud, GuiGraphicsExtractor graphics) {
        onDebug(hud, graphics, HudPhaseCodec.PHASE_POST_DEBUG);
    }

    /**
     * {@code TAIL} on {@code AbstractContainerScreen.extractContents(GuiGraphicsExtractor)}:
     * fires {@link HudPhaseCodec#PHASE_CONTAINER_WIDGETS} after background, widgets, labels, and
     * slots, strictly before {@code extractCarriedItem} and deferred vanilla tooltips, including
     * while F1 {@code hudHidden} is active.
     */
    public static void onContainerContentsTail(
        net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> screen,
        GuiGraphicsExtractor graphics
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || screen == null || graphics == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) == 0L) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null || mc.gui == null || !mc.isGameLoadFinished()) {
            return;
        }
        Hud hud = mc.gui.hud;
        ad.syncViewport(mc);
        ad.syncScreenOpenFlag(mc);
        if (rt.isMenuMetaMirrorActive()) {
            ad.syncMenuMirrorNow(mc);
        }
        int leftPos = 0;
        int topPos = 0;
        if (screen instanceof com.marrow.hostcore.ContainerScreenAccess csa) {
            leftPos = csa.marrow$leftPos();
            topPos = csa.marrow$topPos();
        }
        dispatchPhase(ad, rt, mc, hud, graphics, HudPhaseCodec.PHASE_CONTAINER_WIDGETS,
            leftPos, topPos, 0, -1, lastHealth, lastDisplayHealth, lastAbsorption,
            vehicleMaxHearts(cameraPlayer(mc)), lastHealthMax, lastHealthBlinking);
    }

    private static void onDebug(Hud hud, GuiGraphicsExtractor graphics, int phase) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || hud == null || graphics == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_HUD_PHASE) == 0L) {
            return;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null || mc.gui == null || !mc.isGameLoadFinished()) {
            return;
        }
        if (hud.isHidden() && mc.gui.screen() == null) {
            return;
        }
        if (phase == HudPhaseCodec.PHASE_PRE_DEBUG) {
            ad.syncViewport(mc);
            ad.syncScreenOpenFlag(mc);
            publishBars(rt, mc, hud, graphics.guiWidth(), graphics.guiHeight());
        }
        dispatchPhase(ad, rt, mc, hud, graphics, phase,
            0, 0, 0, -1, lastHealth, lastDisplayHealth, lastAbsorption,
            vehicleMaxHearts(cameraPlayer(mc)), lastHealthMax, lastHealthBlinking);
    }

    // ---- MHB1 snapshot publishing ----

    private static Player cameraPlayer(Minecraft mc) {
        if (mc == null) {
            return null;
        }
        Entity cam = mc.getCameraEntity();
        return cam instanceof Player p ? p : null;
    }

    private static int vehicleMaxHearts(Player player) {
        if (player == null) {
            return 0;
        }
        Entity vehicle = player.getVehicle();
        if (!(vehicle instanceof LivingEntity living) || !living.showVehicleHealth()) {
            return 0;
        }
        int hearts = (int) (living.getMaxHealth() + 0.5f) / 2;
        return Math.min(30, Math.max(0, hearts));
    }

    /** Returns {@code true} when {@code scoreboard} has an active {@link DisplaySlot#BELOW_NAME} objective. */
    static boolean hasBelowNameObjective(Scoreboard scoreboard) {
        return scoreboard != null && scoreboard.getDisplayObjective(DisplaySlot.BELOW_NAME) != null;
    }

    /**
     * Captures the local client's primitive-only viewer snapshot for {@code MEM1} client-only
     * entity visibility flags ({@link Mc264EntityInspect#clientVisibilityFlags}).
     */
    static Mc264EntityInspect.LocalViewSnapshot captureLocalView(Minecraft mc) {
        if (mc == null || mc.level == null || mc.player == null) {
            return Mc264EntityInspect.LocalViewSnapshot.NONE;
        }
        Entity camEntity = mc.getCameraEntity();
        EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
        Camera cam = erd != null ? erd.camera : null;
        Entity crosshair = (erd != null && cam != null) ? erd.crosshairPickEntity : mc.crosshairPickEntity;
        if ((cam == null || !cam.isInitialized()) && mc.gameRenderer != null) {
            cam = mc.gameRenderer.mainCamera();
        }
        boolean hasCamPos = false;
        double cx = 0.0;
        double cy = 0.0;
        double cz = 0.0;
        if (cam != null && cam.isInitialized()) {
            Vec3 pos = cam.position();
            if (pos != null) {
                hasCamPos = true;
                cx = pos.x;
                cy = pos.y;
                cz = pos.z;
            }
        } else if (camEntity != null) {
            hasCamPos = true;
            cx = camEntity.getX();
            cy = camEntity.getEyeY();
            cz = camEntity.getZ();
        }
        boolean hudHidden = mc.gui != null && mc.gui.hud != null && mc.gui.hud.isHidden();
        return new Mc264EntityInspect.LocalViewSnapshot(
            true,
            mc.player.getId(),
            camEntity != null,
            camEntity != null ? camEntity.getId() : 0,
            crosshair != null,
            crosshair != null ? crosshair.getId() : 0,
            Mc264Adapter.dimensionId(mc.level),
            hudHidden,
            hasCamPos,
            cx,
            cy,
            cz
        );
    }

    private static void publishBars(HostCoreRuntime rt, Minecraft mc, Hud hud, int gw, int gh) {
        if (gw <= 0 || gh <= 0) {
            return;
        }
        int guiScale = mc.getWindow() != null ? Math.max(1, mc.getWindow().getGuiScale()) : 1;
        int guiTicks = hud.getGuiTicks();
        Entity cam = mc.getCameraEntity();
        Player camPlayer = cam instanceof Player p ? p : null;
        long camEntityId = cam != null ? Integer.toUnsignedLong(cam.getId()) : 0L;
        boolean canHurt = mc.gameMode != null && mc.gameMode.canHurtPlayer();
        boolean spectator = mc.gameMode != null && mc.gameMode.getPlayerMode() == GameType.SPECTATOR;
        boolean healthVis = camPlayer != null && canHurt;
        int vehHearts = vehicleMaxHearts(camPlayer);
        boolean foodVis = healthVis && vehHearts == 0;
        int armorVal = camPlayer != null ? camPlayer.getArmorValue() : 0;
        boolean armorVis = healthVis && armorVal > 0;
        boolean hardcore = mc.level != null && mc.level.getLevelData() != null && mc.level.getLevelData().isHardcore();
        DebugScreenOverlay dbg = hud.getDebugOverlay();
        boolean debugOpen = dbg != null && dbg.showDebugScreen();
        Screen screen = mc.gui != null ? mc.gui.screen() : null;
        boolean overlayOpen = mc.gui != null && mc.gui.overlay() != null;

        int hotbarLeft = gw / 2 - 91;
        int hotbarTop = gh - 22;
        int baseLeft = gw / 2 - 91;
        int baseRight = gw / 2 + 91;
        int baseTop = gh - 39;

        int health;
        int displayHealth;
        int absorption;
        float healthMax;
        int rowHeight;
        int regenIdx;
        int healthLeft;
        int healthTop;
        boolean blinking;
        if (hasHeartsSample) {
            healthLeft = lastHealthLeft;
            healthTop = lastHealthTop;
            rowHeight = lastHealthRowHeight;
            regenIdx = lastRegenHeartIndex;
            health = lastHealth;
            displayHealth = lastDisplayHealth;
            absorption = lastAbsorption;
            healthMax = lastHealthMax;
            blinking = lastHealthBlinking;
        } else if (camPlayer != null) {
            healthLeft = baseLeft;
            healthTop = baseTop;
            health = Mth.ceil(camPlayer.getHealth());
            displayHealth = health;
            absorption = Mth.ceil(camPlayer.getAbsorptionAmount());
            float attrMax = (float) camPlayer.getAttributeValue(Attributes.MAX_HEALTH);
            healthMax = Math.max(attrMax, (float) Math.max(displayHealth, health));
            int rows = Mth.ceil((healthMax + (float) absorption) / 2.0f / 10.0f);
            rowHeight = Math.max(10 - (rows - 2), 3);
            regenIdx = -1;
            blinking = false;
        } else {
            healthLeft = baseLeft;
            healthTop = baseTop;
            health = 0;
            displayHealth = 0;
            absorption = 0;
            healthMax = 0.0f;
            rowHeight = 10;
            regenIdx = -1;
            blinking = false;
        }

        int heartRows = Math.max(1, Mth.ceil((healthMax + (float) absorption) / 2.0f / 10.0f));
        int armorLeft = hasArmorSample ? lastArmorLeft : healthLeft;
        int armorTop = hasArmorSample ? lastArmorTop : (healthTop - (heartRows - 1) * rowHeight - 10);
        int foodRight = hasFoodSample ? lastFoodRight : baseRight;
        int foodTop = hasFoodSample ? lastFoodTop : baseTop;
        int airTop;
        if (hasAirSample) {
            airTop = lastAirTop;
        } else {
            int yLine = vehHearts == 0 ? baseTop - 20 : baseTop - 10;
            int vRows = (int) Math.ceil((double) vehHearts / 10.0d) - 1;
            airTop = yLine - vRows * 10;
        }

        HumanoidArm arm = camPlayer != null
            ? camPlayer.getMainArm()
            : (mc.options != null ? mc.options.mainHand().get() : HumanoidArm.RIGHT);
        int mainArm = arm == HumanoidArm.LEFT ? HudPhaseCodec.MAIN_ARM_LEFT : HudPhaseCodec.MAIN_ARM_RIGHT;
        AttackIndicatorStatus ais = mc.options != null ? mc.options.attackIndicator().get() : AttackIndicatorStatus.CROSSHAIR;
        int atkInd = switch (ais) {
            case OFF -> HudPhaseCodec.ATTACK_INDICATOR_OFF;
            case HOTBAR -> HudPhaseCodec.ATTACK_INDICATOR_HOTBAR;
            default -> HudPhaseCodec.ATTACK_INDICATOR_CROSSHAIR;
        };
        Player atkPlayer = camPlayer != null ? camPlayer : mc.player;
        float atkScale = atkPlayer != null ? atkPlayer.getAttackStrengthScale(0.0f) : 1.0f;

        int flags = 0;
        if (healthVis) flags |= HudPhaseCodec.BAR_FLAG_HEALTH_VISIBLE;
        if (foodVis) flags |= HudPhaseCodec.BAR_FLAG_FOOD_VISIBLE;
        if (blinking) flags |= HudPhaseCodec.BAR_FLAG_HEALTH_BLINKING;
        if (hud.isHidden()) flags |= HudPhaseCodec.BAR_FLAG_HUD_HIDDEN;
        if (debugOpen) flags |= HudPhaseCodec.BAR_FLAG_DEBUG_OPEN;
        if (overlayOpen) flags |= HudPhaseCodec.BAR_FLAG_OVERLAY_OPEN;
        if (screen instanceof ChatScreen) flags |= HudPhaseCodec.BAR_FLAG_CHAT_OPEN;
        if (hardcore) flags |= HudPhaseCodec.BAR_FLAG_HARDCORE;
        if (camPlayer != null) flags |= HudPhaseCodec.BAR_FLAG_CAMERA_IS_PLAYER;
        if (armorVis) flags |= HudPhaseCodec.BAR_FLAG_ARMOR_VISIBLE;
        if (screen != null) flags |= HudPhaseCodec.BAR_FLAG_SCREEN_OPEN;
        if (spectator) flags |= HudPhaseCodec.BAR_FLAG_SPECTATOR;
        if (mc.showOnlyReducedInfo()) flags |= HudPhaseCodec.BAR_FLAG_REDUCED_DEBUG;
        if (mc.isPaused()) flags |= HudPhaseCodec.BAR_FLAG_PAUSED;
        if (mc.level != null && hasBelowNameObjective(mc.level.getScoreboard())) {
            flags |= HudPhaseCodec.BAR_FLAG_BELOW_NAME;
        }

        if (HudPhaseCodec.encodeHudBars(
            BARS_SCRATCH, 0,
            flags, guiTicks, gw, gh, guiScale,
            hotbarLeft, hotbarTop,
            healthLeft, healthTop, rowHeight, regenIdx,
            health, displayHealth, absorption, healthMax,
            armorLeft, armorTop, armorVal,
            foodRight, foodTop, airTop, vehHearts,
            atkScale, mainArm, atkInd, camEntityId
        )) {
            rt.publishHudBars(BARS_SCRATCH);
        }
    }

    // ---- MHP1 dispatch & GuiGraphicsExtractor replay ----

    private static void dispatchPhase(
        Mc264Adapter ad,
        HostCoreRuntime rt,
        Minecraft mc,
        Hud hud,
        GuiGraphicsExtractor graphics,
        int phase,
        int x,
        int y,
        int rowHeight,
        int regenHeartIndex,
        int health,
        int displayHealth,
        int absorption,
        int vehicleHearts,
        float maxHealth,
        boolean blinking
    ) {
        int flags = 0;
        if (blinking) flags |= HudPhaseCodec.PHASE_FLAG_BLINKING;
        if (mc.level != null && mc.level.getLevelData() != null && mc.level.getLevelData().isHardcore()) {
            flags |= HudPhaseCodec.PHASE_FLAG_HARDCORE;
        }
        float pt = mc.getDeltaTracker() != null
            ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false)
            : 0.0f;
        if (!HudPhaseCodec.encodePhaseContext(
            CTX_SCRATCH, 0,
            phase, flags,
            graphics.guiWidth(), graphics.guiHeight(), hud != null ? hud.getGuiTicks() : 0,
            x, y, rowHeight, regenHeartIndex,
            health, displayHealth, absorption, vehicleHearts,
            maxHealth, pt
        )) {
            return;
        }
        activeGraphics = graphics;
        activeReplayAdapter = ad;
        activeReplayMc = mc;
        activeReplayPhase = phase;
        try {
            rt.dispatchHudPhase(CTX_SCRATCH, REPLAY_CONSUMER);
        } finally {
            activeGraphics = null;
            activeReplayAdapter = null;
            activeReplayMc = null;
        }
    }

    private static void replayStream(byte[] buf, int cmdBytes, int cmdCount, int droppedCount) {
        GuiGraphicsExtractor g = activeGraphics;
        Mc264Adapter ad = activeReplayAdapter;
        Minecraft mc = activeReplayMc;
        if (g == null || ad == null || mc == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (droppedCount > 0 && !warnedStreamDrop && rt != null) {
            warnedStreamDrop = true;
            rt.diagnostics().warn("HUD_PHASE_OVERFLOW",
                "Dropped " + droppedCount + " MHP1 draw command(s) in phase " + activeReplayPhase + " (128 KiB cap)");
        }
        if (cmdBytes <= 0 || cmdCount <= 0) {
            return;
        }
        if (HudPhaseCodec.validateStream(buf, cmdBytes, cmdCount) < 0) {
            if (!warnedStreamCorrupt && rt != null) {
                warnedStreamCorrupt = true;
                rt.diagnostics().warn("HUD_PHASE_CORRUPT",
                    "Rejected malformed MHP1 draw stream in phase " + activeReplayPhase
                        + " (bytes=" + cmdBytes + ", count=" + cmdCount + ")");
            }
            return;
        }
        if (activeReplayPhase == HudPhaseCodec.PHASE_PRE_DEBUG) {
            // Sit cleanly in the debug stratum above screens/toasts while remaining strictly
            // below DebugScreenOverlay's own nextStratum() columns and F3+1/2/3/4 charts.
            g.nextStratum();
        }
        Font font = mc.font;
        Player player = cameraPlayer(mc);
        if (player == null) {
            player = mc.player;
        }
        int scissorDepth = 0;
        int poseDepth = 0;
        int itemSeed = 1;
        int pos = 0;
        try {
            while (pos < cmdBytes) {
                int kind = buf[pos] & 0xFF;
                int flags = buf[pos + 1] & 0xFF;
                int recLen = le32(buf, pos + 4);
                switch (kind) {
                    case HudPhaseCodec.CMD_FILL -> replayFill(g, buf, pos, flags);
                    case HudPhaseCodec.CMD_SPRITE -> replaySprite(g, rt, mc, buf, pos, flags);
                    case HudPhaseCodec.CMD_TEXT -> {
                        if (font != null) {
                            replayText(g, font, buf, pos, flags);
                        }
                    }
                    case HudPhaseCodec.CMD_ITEM -> replayItem(g, ad, mc, font, player, buf, pos, flags, itemSeed++, false);
                    case HudPhaseCodec.CMD_ITEM_EX -> replayItem(g, ad, mc, font, player, buf, pos, flags, itemSeed++, true);
                    case HudPhaseCodec.CMD_PLAYER_HEAD -> replayPlayerHead(g, mc, buf, pos, flags);
                    case HudPhaseCodec.CMD_GPU_TEX -> replayGpuTex(g, ad, rt, mc, buf, pos, flags);
                    case HudPhaseCodec.CMD_PUSH_CLIP -> {
                        float cx = Float.intBitsToFloat(le32(buf, pos + 8));
                        float cy = Float.intBitsToFloat(le32(buf, pos + 12));
                        float cw = Float.intBitsToFloat(le32(buf, pos + 16));
                        float ch = Float.intBitsToFloat(le32(buf, pos + 20));
                        int x0 = Mth.floor(cx);
                        int y0 = Mth.floor(cy);
                        int x1 = cw > 0.0f ? Mth.ceil(cx + cw) : x0;
                        int y1 = ch > 0.0f ? Mth.ceil(cy + ch) : y0;
                        g.enableScissor(x0, y0, x1, y1);
                        scissorDepth++;
                    }
                    case HudPhaseCodec.CMD_POP_CLIP -> {
                        if (scissorDepth > 0) {
                            g.disableScissor();
                            scissorDepth--;
                        }
                    }
                    case HudPhaseCodec.CMD_PUSH_POSE -> {
                        if (poseDepth < HudPhaseCodec.MHP_MAX_POSE_DEPTH) {
                            float tx = Float.intBitsToFloat(le32(buf, pos + 8));
                            float ty = Float.intBitsToFloat(le32(buf, pos + 12));
                            float sx = Float.intBitsToFloat(le32(buf, pos + 16));
                            float sy = Float.intBitsToFloat(le32(buf, pos + 20));
                            float rot = Float.intBitsToFloat(le32(buf, pos + 24));
                            if (Float.isFinite(tx) && Float.isFinite(ty) && Float.isFinite(sx)
                                && Float.isFinite(sy) && Float.isFinite(rot)
                                && sx != 0.0f && sy != 0.0f) {
                                Matrix3x2fStack pose = g.pose();
                                POSE_SAVE[poseDepth++].set(pose);
                                pose.translate(tx, ty);
                                if (rot != 0.0f) {
                                    pose.rotate(rot);
                                }
                                if (sx != 1.0f || sy != 1.0f) {
                                    pose.scale(sx, sy);
                                }
                            }
                        }
                    }
                    case HudPhaseCodec.CMD_POP_POSE -> {
                        if (poseDepth > 0) {
                            g.pose().set(POSE_SAVE[--poseDepth]);
                        }
                    }
                    default -> {
                        // Unreachable after validateStream.
                    }
                }
                pos += recLen;
            }
        } finally {
            if (poseDepth > 0) {
                g.pose().set(POSE_SAVE[0]);
                poseDepth = 0;
            }
            while (scissorDepth > 0) {
                g.disableScissor();
                scissorDepth--;
            }
        }
    }

    private static void replayFill(GuiGraphicsExtractor g, byte[] buf, int pos, int flags) {
        float x = Float.intBitsToFloat(le32(buf, pos + 8));
        float y = Float.intBitsToFloat(le32(buf, pos + 12));
        float w = Float.intBitsToFloat(le32(buf, pos + 16));
        float h = Float.intBitsToFloat(le32(buf, pos + 20));
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(w) || !Float.isFinite(h)
            || w <= 0.0f || h <= 0.0f) {
            return;
        }
        int rgba0 = le32(buf, pos + 24);
        int rgba1 = le32(buf, pos + 28);
        int borderHalfPx = buf[pos + 33] & 0xFF;
        int argb0 = HudPhaseCodec.rgbaToArgb(rgba0);
        if ((flags & HudPhaseCodec.SURF_FLAG_BORDER) != 0) {
            if ((rgba0 & 0xFF) == 0) {
                return;
            }
            float bw = Math.max(1.0f, Math.min(Math.min(w, h) * 0.5f, Math.max(1, (borderHalfPx + 1) / 2)));
            fillRectFloat(g, x, y, w, bw, argb0);
            fillRectFloat(g, x, y + h - bw, w, bw, argb0);
            float midH = h - bw * 2.0f;
            if (midH > 0.0f) {
                fillRectFloat(g, x, y + bw, bw, midH, argb0);
                fillRectFloat(g, x + w - bw, y + bw, bw, midH, argb0);
            }
            return;
        }
        boolean grad = (rgba1 & 0xFF) != 0 && rgba1 != rgba0;
        if (!grad) {
            if ((rgba0 & 0xFF) == 0) {
                return;
            }
            fillRectFloat(g, x, y, w, h, argb0);
            return;
        }
        int argb1 = HudPhaseCodec.rgbaToArgb(rgba1);
        if ((flags & HudPhaseCodec.SURF_FLAG_GRAD_H) != 0) {
            // Rotate a vertical 1x1 gradient -90 deg so argb0 sits on the left and argb1 on the right.
            Matrix3x2fStack pose = g.pose();
            pose.pushMatrix();
            try {
                pose.translate(x, y + h);
                pose.rotate(-Mth.HALF_PI);
                pose.scale(h, w);
                g.fillGradient(0, 0, 1, 1, argb0, argb1);
            } finally {
                pose.popMatrix();
            }
            return;
        }
        if (isExactInt(x) && isExactInt(y) && isExactInt(w) && isExactInt(h)) {
            int ix = (int) x;
            int iy = (int) y;
            g.fillGradient(ix, iy, ix + (int) w, iy + (int) h, argb0, argb1);
        } else {
            Matrix3x2fStack pose = g.pose();
            pose.pushMatrix();
            try {
                pose.translate(x, y);
                pose.scale(w, h);
                g.fillGradient(0, 0, 1, 1, argb0, argb1);
            } finally {
                pose.popMatrix();
            }
        }
    }

    private static void fillRectFloat(GuiGraphicsExtractor g, float x, float y, float w, float h, int argb) {
        if (w <= 0.0f || h <= 0.0f) {
            return;
        }
        if (isExactInt(x) && isExactInt(y) && isExactInt(w) && isExactInt(h)) {
            int ix = (int) x;
            int iy = (int) y;
            g.fill(ix, iy, ix + (int) w, iy + (int) h, argb);
            return;
        }
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(w, h);
            g.fill(0, 0, 1, 1, argb);
        } finally {
            pose.popMatrix();
        }
    }

    private static void replaySprite(
        GuiGraphicsExtractor g,
        HostCoreRuntime rt,
        Minecraft mc,
        byte[] buf,
        int pos,
        int transform
    ) {
        long spriteKey = le64(buf, pos + 8);
        float srcX = Float.intBitsToFloat(le32(buf, pos + 16));
        float srcY = Float.intBitsToFloat(le32(buf, pos + 20));
        float srcW = Float.intBitsToFloat(le32(buf, pos + 24));
        float srcH = Float.intBitsToFloat(le32(buf, pos + 28));
        float dstX = Float.intBitsToFloat(le32(buf, pos + 32));
        float dstY = Float.intBitsToFloat(le32(buf, pos + 36));
        float dstW = Float.intBitsToFloat(le32(buf, pos + 40));
        float dstH = Float.intBitsToFloat(le32(buf, pos + 44));
        int tintRgba = le32(buf, pos + 48);
        if ((tintRgba & 0xFF) == 0 || dstW <= 0.0f || dstH <= 0.0f || srcW <= 0.0f || srcH <= 0.0f) {
            return;
        }
        SpriteRef ref = resolveSprite(rt, mc, spriteKey);
        if (ref == null) {
            return;
        }
        float sx0 = Math.clamp(srcX, 0.0f, (float) ref.width());
        float sy0 = Math.clamp(srcY, 0.0f, (float) ref.height());
        float sx1 = Math.clamp(srcX + srcW, sx0, (float) ref.width());
        float sy1 = Math.clamp(srcY + srcH, sy0, (float) ref.height());
        float sw = sx1 - sx0;
        float sh = sy1 - sy0;
        if (sw <= 0.0f || sh <= 0.0f) {
            return;
        }
        int rot = transform & HudPhaseCodec.SPRITE_ROT_MASK;
        boolean flipX = (transform & HudPhaseCodec.SPRITE_FLIP_X) != 0;
        boolean flipY = (transform & HudPhaseCodec.SPRITE_FLIP_Y) != 0;
        float rw = (rot & 1) != 0 ? dstH : dstW;
        float rh = (rot & 1) != 0 ? dstW : dstH;
        int uvScale = (isExactInt(sw) && isExactInt(sh)) ? 1 : 16;
        int uWidth = Math.max(1, Math.round(sw * uvScale));
        int vHeight = Math.max(1, Math.round(sh * uvScale));
        float u = (flipX ? sx1 : sx0) * uvScale;
        float v = (flipY ? sy1 : sy0) * uvScale;
        if (flipX) uWidth = -uWidth;
        if (flipY) vHeight = -vHeight;
        int texW = ref.width() * uvScale;
        int texH = ref.height() * uvScale;
        int argb = HudPhaseCodec.rgbaToArgb(tintRgba);

        boolean exactDst = isExactInt(dstX) && isExactInt(dstY) && isExactInt(rw) && isExactInt(rh);
        if (rot == 0 && exactDst) {
            g.blit(GuiPipeline.TEXTURED, ref.textureId(),
                (int) dstX, (int) dstY, u, v, (int) rw, (int) rh, uWidth, vHeight, texW, texH, argb);
            return;
        }
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        try {
            switch (rot) {
                case 1 -> {
                    pose.translate(dstX + dstW, dstY);
                    pose.rotate(Mth.HALF_PI);
                }
                case 2 -> {
                    pose.translate(dstX + dstW, dstY + dstH);
                    pose.rotate(Mth.PI);
                }
                case 3 -> {
                    pose.translate(dstX, dstY + dstH);
                    pose.rotate(-Mth.HALF_PI);
                }
                default -> pose.translate(dstX, dstY);
            }
            int drawW;
            int drawH;
            if (isExactInt(rw) && isExactInt(rh)) {
                drawW = (int) rw;
                drawH = (int) rh;
            } else {
                drawW = Math.max(1, Math.round(rw));
                drawH = Math.max(1, Math.round(rh));
                pose.scale(rw / (float) drawW, rh / (float) drawH);
            }
            g.blit(GuiPipeline.TEXTURED, ref.textureId(),
                0, 0, u, v, drawW, drawH, uWidth, vHeight, texW, texH, argb);
        } finally {
            pose.popMatrix();
        }
    }

    private static void replayText(GuiGraphicsExtractor g, Font font, byte[] buf, int pos, int flags) {
        float x = Float.intBitsToFloat(le32(buf, pos + 8));
        float y = Float.intBitsToFloat(le32(buf, pos + 12));
        float scale = Float.intBitsToFloat(le32(buf, pos + 16));
        int rgba = le32(buf, pos + 20);
        int tlen = le32(buf, pos + 24);
        if ((rgba & 0xFF) == 0 || tlen <= 0 || !Float.isFinite(x) || !Float.isFinite(y)
            || !Float.isFinite(scale) || scale <= 0.0f) {
            return;
        }
        String text = new String(buf, pos + 28, tlen, StandardCharsets.UTF_8);
        boolean shadow = (flags & HudPhaseCodec.GLYPH_FLAG_SHADOW) != 0;
        boolean italic = (flags & HudPhaseCodec.GLYPH_FLAG_ITALIC) != 0;
        boolean bold = (flags & HudPhaseCodec.GLYPH_FLAG_BOLD) != 0;
        boolean rich = (flags & HudPhaseCodec.GLYPH_FLAG_RICH) != 0;
        int argb = HudPhaseCodec.rgbaToArgb(rgba);

        boolean needPose = scale != 1.0f || !isExactInt(x) || !isExactInt(y);
        int baseX = needPose ? 0 : (int) x;
        int baseY = needPose ? 0 : (int) y;
        if (needPose) {
            Matrix3x2fStack pose = g.pose();
            pose.pushMatrix();
            pose.translate(x, y);
            if (scale != 1.0f) {
                pose.scale(scale, scale);
            }
        }
        try {
            if (text.indexOf('\n') < 0) {
                drawSingleTextLine(g, font, text, baseX, baseY, argb, shadow, bold, italic, rich);
            } else {
                int start = 0;
                int lineY = baseY;
                int n = text.length();
                while (start <= n) {
                    int nl = text.indexOf('\n', start);
                    int end = nl < 0 ? n : nl;
                    int trimEnd = (end > start && text.charAt(end - 1) == '\r') ? end - 1 : end;
                    if (trimEnd > start) {
                        drawSingleTextLine(g, font, text.substring(start, trimEnd),
                            baseX, lineY, argb, shadow, bold, italic, rich);
                    }
                    if (nl < 0) {
                        break;
                    }
                    start = nl + 1;
                    lineY += font.lineHeight;
                }
            }
        } finally {
            if (needPose) {
                g.pose().popMatrix();
            }
        }
    }

    private static void drawSingleTextLine(
        GuiGraphicsExtractor g,
        Font font,
        String line,
        int x,
        int y,
        int argb,
        boolean shadow,
        boolean bold,
        boolean italic,
        boolean rich
    ) {
        if (!rich && !bold && !italic) {
            g.text(font, line, x, y, argb, shadow);
            return;
        }
        Component comp = rich
            ? parseFormattedText(line, bold, italic)
            : Component.literal(line).withStyle(Style.EMPTY.withBold(bold).withItalic(italic));
        g.text(font, comp, x, y, argb, shadow);
    }

    private static void replayGpuTex(
        GuiGraphicsExtractor g, Mc264Adapter ad, HostCoreRuntime rt, Minecraft mc, byte[] buf, int pos, int flags
    ) {
        if (ad == null || ad.worldBridge() == null) {
            return;
        }
        long handle = Integer.toUnsignedLong(le32(buf, pos + 8));
        int rgba = le32(buf, pos + 12);
        int argb = ((rgba & 0xFF) << 24) | (rgba >>> 8);
        float dx = Float.intBitsToFloat(le32(buf, pos + 16));
        float dy = Float.intBitsToFloat(le32(buf, pos + 20));
        float dw = Float.intBitsToFloat(le32(buf, pos + 24));
        float dh = Float.intBitsToFloat(le32(buf, pos + 28));
        float u0 = Float.intBitsToFloat(le32(buf, pos + 32));
        float v0 = Float.intBitsToFloat(le32(buf, pos + 36));
        float u1 = Float.intBitsToFloat(le32(buf, pos + 40));
        float v1 = Float.intBitsToFloat(le32(buf, pos + 44));
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || !Float.isFinite(dw) || !Float.isFinite(dh)
            || !(dw > 0.0f) || !(dh > 0.0f)
            || !Float.isFinite(u0) || !Float.isFinite(v0) || !Float.isFinite(u1) || !Float.isFinite(v1)) {
            return;
        }
        int x0 = Math.round(dx);
        int y0 = Math.round(dy);
        int x1 = Math.round(dx + dw);
        int y1 = Math.round(dy + dh);
        boolean linear = (flags & HudPhaseCodec.GPU_TEX_FLAG_LINEAR) != 0;
        ad.worldBridge().blitGpuTex(mc, rt, g, handle, x0, y0, x1, y1, u0, v0, u1, v1, argb, linear);
    }

    private static void replayPlayerHead(
        GuiGraphicsExtractor g,
        Minecraft mc,
        byte[] buf,
        int pos,
        int flags
    ) {
        long hi = le64(buf, pos + 8);
        long lo = le64(buf, pos + 16);
        float x = Float.intBitsToFloat(le32(buf, pos + 24));
        float y = Float.intBitsToFloat(le32(buf, pos + 28));
        float w = Float.intBitsToFloat(le32(buf, pos + 32));
        float h = Float.intBitsToFloat(le32(buf, pos + 36));
        int tintRgba = le32(buf, pos + 40);
        if ((hi == 0L && lo == 0L) || (tintRgba & 0xFF) == 0
            || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(w) || !Float.isFinite(h)
            || w <= 0.0f || h <= 0.0f) {
            return;
        }
        UUID uuid = new UUID(hi, lo);
        ClientPacketListener conn = mc.getConnection();
        PlayerInfo info = conn != null ? conn.getPlayerInfo(uuid) : null;
        PlayerSkin skin = info != null ? info.getSkin() : null;
        if (skin == null && (flags & HudPhaseCodec.PLAYER_HEAD_FLAG_DEFAULT_FALLBACK) != 0) {
            skin = defaultSkinForUuid(uuid);
        }
        if (skin == null || skin.body() == null || skin.body().texturePath() == null) {
            return;
        }
        boolean drawHat = (flags & HudPhaseCodec.PLAYER_HEAD_FLAG_HAT) != 0;
        boolean upsideDown = (flags & HudPhaseCodec.PLAYER_HEAD_FLAG_UPSIDE_DOWN) != 0;
        int argb = HudPhaseCodec.rgbaToArgb(tintRgba);
        Matrix3x2fStack pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(w / 8.0f, h / 8.0f);
            PlayerFaceExtractor.extractRenderState(
                g, skin.body().texturePath(), 0, 0, 8, drawHat, upsideDown, argb);
        } finally {
            pose.popMatrix();
        }
    }

    private static void replayItem(
        GuiGraphicsExtractor g,
        Mc264Adapter ad,
        Minecraft mc,
        Font font,
        Player player,
        byte[] buf,
        int pos,
        int flags,
        int seed,
        boolean isEx
    ) {
        if ((flags & HudPhaseCodec.ITEM_FLAG_FLUID) != 0) {
            return;
        }
        int tintRgba = isEx ? le32(buf, pos + 56) : 0xFFFF_FFFF;
        if ((tintRgba & 0xFF) == 0) {
            return;
        }
        long key = le64(buf, pos + 8);
        long count = le64(buf, pos + 16);
        float x = Float.intBitsToFloat(le32(buf, pos + 24));
        float y = Float.intBitsToFloat(le32(buf, pos + 28));
        float w = Float.intBitsToFloat(le32(buf, pos + 32));
        float h = Float.intBitsToFloat(le32(buf, pos + 36));
        int damage = le32(buf, pos + 40);
        int maxDamage = le32(buf, pos + 44);
        int idLen = le32(buf, pos + 52);
        int idOff = isEx ? HudPhaseCodec.CMD_ITEM_EX_HDR_BYTES : HudPhaseCodec.CMD_ITEM_HDR_BYTES;
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(w) || !Float.isFinite(h)
            || w <= 0.0f || h <= 0.0f) {
            return;
        }
        ItemStack stack = ItemStack.EMPTY;
        if (key != 0L) {
            ItemStack resolved = ad.resolveItemStackForIcon(key);
            if (resolved != null && !resolved.isEmpty()) {
                stack = resolved;
            }
        }
        if (stack.isEmpty() && idLen > 0) {
            String idStr = new String(buf, pos + idOff, idLen, StandardCharsets.UTF_8);
            Identifier id = Identifier.tryParse(idStr);
            if (id != null) {
                Item item = BuiltInRegistries.ITEM.getValue(id);
                if (item != null && item != Items.AIR) {
                    stack = new ItemStack(item);
                }
            }
        }
        if (stack.isEmpty()) {
            return;
        }
        boolean wantGlint = (flags & HudPhaseCodec.ITEM_FLAG_GLINT) != 0;
        if (wantGlint && !stack.hasFoil()) {
            stack = stack.copy();
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
        }
        if (maxDamage > 0 && damage > 0 && !stack.isDamaged()) {
            stack = stack.copy();
            if (stack.getMaxDamage() != maxDamage) {
                stack.set(DataComponents.MAX_DAMAGE, maxDamage);
            }
            stack.set(DataComponents.DAMAGE, Math.min(damage, maxDamage));
        }

        // Match ui.item centering for >= 18x18 slot rects; otherwise scale 16x16 to (w, h).
        float ix = x;
        float iy = y;
        float iw = w;
        float ih = h;
        boolean exactSize = isEx && (flags & HudPhaseCodec.ITEM_FLAG_EXACT_SIZE) != 0;
        boolean noDeco = isEx && (flags & HudPhaseCodec.ITEM_FLAG_NO_DECORATIONS) != 0;
        boolean noPop = isEx && (flags & HudPhaseCodec.ITEM_FLAG_NO_POP) != 0;
        if (!exactSize && w >= 18.0f && h >= 18.0f) {
            ix = x + Mth.floor((w - 16.0f) * 0.5f);
            iy = y + Mth.floor((h - 16.0f) * 0.5f);
            iw = 16.0f;
            ih = 16.0f;
        }
        float pop = noPop ? 0.0f : findMatchingPopTime(player, stack, mc);
        boolean needPose = iw != 16.0f || ih != 16.0f || !isExactInt(ix) || !isExactInt(iy) || pop > 0.0f;
        int drawX = needPose ? 0 : (int) ix;
        int drawY = needPose ? 0 : (int) iy;
        if (needPose) {
            Matrix3x2fStack pose = g.pose();
            pose.pushMatrix();
            pose.translate(ix, iy);
            if (iw != 16.0f || ih != 16.0f) {
                pose.scale(iw / 16.0f, ih / 16.0f);
            }
            if (pop > 0.0f) {
                float squeeze = 1.0f + pop / 5.0f;
                pose.translate(8.0f, 12.0f);
                pose.scale(1.0f / squeeze, (squeeze + 1.0f) / 2.0f);
                pose.translate(-8.0f, -12.0f);
            }
        }
        int premulTint = isEx ? HudPhaseCodec.rgbaToPremultipliedArgb(tintRgba) : -1;
        pendingItemTintPremulArgb = premulTint;
        try {
            if (player != null) {
                g.item(player, stack, drawX, drawY, seed);
            } else {
                g.item(stack, drawX, drawY, seed);
            }
        } finally {
            pendingItemTintPremulArgb = -1;
            if (needPose) {
                g.pose().popMatrix();
            }
        }
        if (font != null && !noDeco) {
            // Preserve broken-elytra / damage-based item models above, while letting callers hide
            // the vanilla durability bar by passing max_damage == 0 (matching ui.item).
            ItemStack decoStack = stack;
            if (maxDamage == 0 && stack.isDamaged()) {
                decoStack = stack.copy();
                decoStack.set(DataComponents.DAMAGE, 0);
            }
            String countLabel = (count > 1L || count < 0L) ? formatCompactCount(count) : "";
            boolean decoPose = iw != 16.0f || ih != 16.0f || !isExactInt(ix) || !isExactInt(iy);
            if (decoPose) {
                Matrix3x2fStack pose = g.pose();
                pose.pushMatrix();
                pose.translate(ix, iy);
                if (iw != 16.0f || ih != 16.0f) {
                    pose.scale(iw / 16.0f, ih / 16.0f);
                }
            }
            try {
                g.itemDecorations(font, decoStack, decoPose ? 0 : (int) ix, decoPose ? 0 : (int) iy, countLabel);
            } finally {
                if (decoPose) {
                    g.pose().popMatrix();
                }
            }
        }
    }

    private static float findMatchingPopTime(Player player, ItemStack target, Minecraft mc) {
        if (player == null || mc == null || mc.getDeltaTracker() == null) {
            return 0.0f;
        }
        Inventory inv = player.getInventory();
        int n = inv.getContainerSize();
        for (int i = 0; i < n; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.getPopTime() > 0 && ItemStack.isSameItemSameComponents(s, target)) {
                float rem = (float) s.getPopTime() - mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
                return rem > 0.0f ? rem : 0.0f;
            }
        }
        return 0.0f;
    }

    private static String formatCompactCount(long count) {
        long abs = count == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(count);
        if (abs < 10_000L) {
            return Long.toString(count);
        }
        if (abs < 1_000_000L) {
            return (count / 1_000L) + "K";
        }
        if (abs < 1_000_000_000L) {
            return (count / 1_000_000L) + "M";
        }
        return (count / 1_000_000_000L) + "B";
    }

    // ---- Sprite alias index (xxh64 -> Identifier + PNG IHDR dimensions) ----

    private static SpriteRef resolveSprite(HostCoreRuntime rt, Minecraft mc, long spriteKey) {
        if (spriteKey == 0L || mc == null) {
            return null;
        }
        if (spriteIndexDirty) {
            rebuildSpriteIndex(rt, mc);
        }
        return spriteIndex.get(Long.valueOf(spriteKey));
    }

    private static void rebuildSpriteIndex(HostCoreRuntime rt, Minecraft mc) {
        ResourceManager rm = mc.getResourceManager();
        if (rm == null) {
            return;
        }
        HashMap<Long, SpriteRef> map = new HashMap<>(1024);
        // Match Mc264HostAssets priority order (GUI sprites first, then mod textures, fluids, GUI sheets).
        indexResourceMap(map, rm.listResources("textures/gui/sprites", id -> id.getPath().endsWith(".png")));
        indexResourceMap(map, rm.listResources("textures/block", id -> HostAssetsCodec.isAnimatedFluidPath(id.getPath())));
        indexResourceMap(map, rm.listResources("textures/fluid", id -> id.getPath().endsWith(".png")));
        indexResourceMap(map, rm.listResources("textures/mob_effect", id -> id.getPath().endsWith(".png")));
        indexResourceMap(map, rm.listResources("textures/gui", id ->
            id.getPath().endsWith(".png")
                && !id.getPath().startsWith("textures/gui/sprites/")
                && !id.getPath().startsWith("textures/gui/title/background/")));
        // Also index all non-minecraft PNGs under textures/ (e.g. appleskin:textures/icons.png)
        // and any root-level mod PNGs in VirtualPackV2 (e.g. ukus-armor-hud:warn.png).
        indexResourceMap(map, rm.listResources("textures", id ->
            !"minecraft".equals(id.getNamespace()) && id.getPath().endsWith(".png")));
        VirtualPackV2 vpack = rt != null ? rt.getVirtualPack() : null;
        if (vpack != null) {
            for (String ns : vpack.getNamespaces(false)) {
                for (String path : vpack.listPaths(false, ns, "")) {
                    if (!path.endsWith(".png")) {
                        continue;
                    }
                    Identifier id = Identifier.tryBuild(ns, path);
                    if (id == null) {
                        continue;
                    }
                    byte[] raw = vpack.getResource(false, ns, path);
                    long dims = raw != null ? HudPhaseCodec.readPngDimensions(raw, raw.length) : 0L;
                    if (dims == 0L) {
                        continue;
                    }
                    putSpriteAliases(map, id, (int) (dims >>> 32), (int) dims);
                }
            }
        }
        spriteIndex = map;
        spriteIndexDirty = false;
    }

    private static void indexResourceMap(HashMap<Long, SpriteRef> map, Map<Identifier, Resource> found) {
        if (found == null || found.isEmpty()) {
            return;
        }
        for (Map.Entry<Identifier, Resource> e : found.entrySet()) {
            Identifier id = e.getKey();
            Resource res = e.getValue();
            if (id == null || res == null) {
                continue;
            }
            long dims = readResourcePngDims(res);
            if (dims == 0L) {
                continue;
            }
            putSpriteAliases(map, id, (int) (dims >>> 32), (int) dims);
        }
    }

    private static void putSpriteAliases(HashMap<Long, SpriteRef> map, Identifier id, int w, int h) {
        SpriteRef ref = new SpriteRef(id, w, h);
        List<String> aliases = HostAssetsCodec.aliasesForResource(id.getNamespace(), id.getPath());
        for (String alias : aliases) {
            long key = Xxh64.hash(alias);
            if (key != 0L) {
                map.putIfAbsent(Long.valueOf(key), ref);
            }
        }
    }

    private static long readResourcePngDims(Resource res) {
        try (InputStream in = res.open()) {
            int total = 0;
            while (total < PNG_HDR_SCRATCH.length) {
                int n = in.read(PNG_HDR_SCRATCH, total, PNG_HDR_SCRATCH.length - total);
                if (n < 0) {
                    break;
                }
                total += n;
            }
            return HudPhaseCodec.readPngDimensions(PNG_HDR_SCRATCH, total);
        } catch (IOException | RuntimeException ex) {
            return 0L;
        }
    }

    // ---- Strictly local client messages (CMD_CHAT with CHAT_FLAG_LOCAL) ----

    /**
     * Handles a client-ring {@link HostAbi#CMD_CHAT} record carrying {@link HostAbi#CHAT_FLAG_LOCAL}.
     * Never transmits anything to a server, even when the text begins with {@code '/'}.
     */
    static boolean handleLocalClientMessage(
        Minecraft mc,
        int flags,
        byte[] payload,
        int offset,
        int length,
        HostDiagRing diag
    ) {
        if (!HudPhaseCodec.isLocalChatCommand(flags)) {
            return false;
        }
        int kind = HudPhaseCodec.decodeLocalChatKind(flags);
        int maxBytes = HudPhaseCodec.maxLocalChatBytes(flags);
        if (kind < 0 || payload == null || offset < 0 || length <= 0
            || length > maxBytes || offset > payload.length - length) {
            if (diag != null) {
                diag.warn("CMD_LOCAL_MSG_BAD", "Dropped malformed local client message flags=" + flags + " len=" + length);
            }
            return true;
        }
        if (mc == null || mc.gui == null || mc.gui.hud == null) {
            return true;
        }
        String text = new String(payload, offset, length, StandardCharsets.UTF_8);
        final Component comp;
        if (HudPhaseCodec.isLocalChatJson(flags)) {
            DynamicOps<JsonElement> ops = JsonOps.INSTANCE;
            if (mc.level != null) {
                ops = mc.level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
            } else if (mc.getConnection() != null) {
                ops = mc.getConnection().registryAccess().createSerializationContext(JsonOps.INSTANCE);
            }
            comp = Mc264PlayerOps.parseClientJsonComponent(ops, text, diag);
            if (comp == null) {
                return true;
            }
        } else {
            comp = text.indexOf('\u00a7') >= 0
                ? parseFormattedText(text, false, false)
                : Component.literal(text);
        }
        switch (kind) {
            case HudPhaseCodec.CLIENT_MSG_SYSTEM -> mc.gui.hud.getChat().addClientSystemMessage(comp);
            case HudPhaseCodec.CLIENT_MSG_DEBUG -> {
                Component decorated = Component.empty()
                    .append(Component.translatable("debug.prefix").withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD))
                    .append(CommonComponents.SPACE)
                    .append(comp);
                mc.showDebugChat(decorated);
            }
            case HudPhaseCodec.CLIENT_MSG_ACTIONBAR -> mc.gui.hud.setOverlayMessage(comp, false);
            default -> {
                // Unreachable after decodeLocalChatKind.
            }
        }
        return true;
    }

    /**
     * Parses legacy {@code §0..§f}, {@code §k..§o}, {@code §r}, {@code §#RRGGBB}, and
     * {@code §x§R§R§G§G§B§B} formatting codes into a {@link Component} preserving 24-bit RGB.
     */
    static Component parseFormattedText(String src, boolean baseBold, boolean baseItalic) {
        Style base = Style.EMPTY;
        if (baseBold) base = base.withBold(true);
        if (baseItalic) base = base.withItalic(true);
        if (src.indexOf('\u00a7') < 0) {
            return Component.literal(src).withStyle(base);
        }
        MutableComponent root = Component.empty();
        Style cur = base;
        int n = src.length();
        int segStart = 0;
        int i = 0;
        while (i < n) {
            if (src.charAt(i) != '\u00a7' || i + 1 >= n) {
                i++;
                continue;
            }
            if (i > segStart) {
                root.append(Component.literal(src.substring(segStart, i)).withStyle(cur));
            }
            char code = Character.toLowerCase(src.charAt(i + 1));
            if (code == '#' && i + 8 <= n) {
                int rgb = parseHex6(src, i + 2);
                if (rgb >= 0) {
                    cur = base.withColor(rgb);
                    i += 8;
                    segStart = i;
                    continue;
                }
            } else if (code == 'x' && i + 14 <= n) {
                int rgb = parseSpigotHex(src, i + 2);
                if (rgb >= 0) {
                    cur = base.withColor(rgb);
                    i += 14;
                    segStart = i;
                    continue;
                }
            }
            ChatFormatting fmt = ChatFormatting.getByCode(code);
            if (fmt != null) {
                if (fmt == ChatFormatting.RESET) {
                    cur = base;
                } else if (fmt.ordinal() <= ChatFormatting.WHITE.ordinal()) {
                    cur = base.applyFormat(fmt);
                } else {
                    cur = cur.applyFormat(fmt);
                }
            }
            i += 2;
            segStart = i;
        }
        if (segStart < n) {
            root.append(Component.literal(src.substring(segStart, n)).withStyle(cur));
        }
        return root;
    }

    private static int parseHex6(String s, int off) {
        int v = 0;
        for (int k = 0; k < 6; k++) {
            int d = Character.digit(s.charAt(off + k), 16);
            if (d < 0) {
                return -1;
            }
            v = (v << 4) | d;
        }
        return v;
    }

    private static int parseSpigotHex(String s, int off) {
        int v = 0;
        for (int k = 0; k < 6; k++) {
            if (s.charAt(off + k * 2) != '\u00a7') {
                return -1;
            }
            int d = Character.digit(s.charAt(off + k * 2 + 1), 16);
            if (d < 0) {
                return -1;
            }
            v = (v << 4) | d;
        }
        return v;
    }

    private static boolean isExactInt(float v) {
        return v >= -1_000_000.0f && v <= 1_000_000.0f && v == Math.rint(v);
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
