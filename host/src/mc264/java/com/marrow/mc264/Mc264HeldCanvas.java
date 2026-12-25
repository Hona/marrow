package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.BlockModelResolver;
import net.minecraft.client.renderer.entity.state.ItemFrameRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureProvider;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemStack;

/**
 * Client-only, per-mod-slot dynamic {@code Gpu} texture canvas renderer for:
 * <ul>
 *   <li>First-person map-style held items ({@code Gpu.set_held_canvas},
 *       {@link ClientMediaCodec#SYNC_OP_SET_HELD_CANVAS}) on
 *       {@code FirstPersonHandsAndItemsRenderer} (1-hand / 2-hand pose, tilt, swing, lighting,
 *       optional paper frame backing, and {@code stack_count} {@code 1..=3} peeking cards).</li>
 *   <li>Vanilla {@code ItemFrame} and {@code GlowItemFrame} dynamic-texture bindings
 *       ({@code Gpu.set_item_frame_canvas}, {@link ClientMediaCodec#SYNC_OP_SET_ITEM_FRAME_CANVAS},
 *       capped at {@code 64} entries per mod slot).</li>
 *   <li>{@code AnvilScreen.slotChanged} rename-box {@code maxLength} sync for {@code MIT2}
 *       {@code max_anvil_name_len}.</li>
 * </ul>
 *
 * <p>Uses a strictly bounded pool of {@link #TEX_POOL_SIZE} ({@code 256}) reusable
 * {@link Identifier}s registered via {@link TextureManager#registerProvider} with mutable
 * {@link TextureHandle} wrappers so {@link RenderTypes#text(Identifier)}'s memoization cache and
 * {@link TextureManager} never grow unboundedly. Zero OpenGL; never closes mod-owned
 * {@link GpuTextureView}s.
 */
public final class Mc264HeldCanvas {
    static final int TEX_POOL_SIZE = 256;
    private static final float VANILLA_MAP_SCALE = 0.38f;
    private static final float INV_128 = 1.0f / 128.0f;
    private static final float FRAME_INSET_SCALE = 10.0f / 16.0f;
    private static final int FULL_BRIGHT = 15_728_880;

    /** Active held-canvas specification owned by one mod slot. */
    record HeldBinding(int ownerSlot, int texId, int frameTexId, int mode, float scale, int stackCount) {}

    /** Key for an item-frame canvas binding: {@code (item_hash, meta_id)}. */
    record FrameKey(long itemHash, int metaId) {}

    /** Active item-frame canvas specification owned by one mod slot. */
    record FrameBinding(int ownerSlot, int texId, int frameTexId, int flags) {
        boolean inset() { return (flags & ClientMediaCodec.ITEM_FRAME_CANVAS_FLAG_INSET) != 0; }
        boolean linear() { return (flags & ClientMediaCodec.ITEM_FRAME_CANVAS_FLAG_LINEAR) != 0; }
    }

    private static final class EmptyResources implements TextureProvider.IntermediaryResources {
        static final EmptyResources INSTANCE = new EmptyResources();
        @Override public void close() {
            // No intermediary CPU resources; GPU textures are owned by RenderpearlWorldBridge.
        }
    }

    private static final class MutableCanvasHandle implements TextureHandle {
        volatile GpuTextureView view;
        volatile GpuSampler sampler;

        @Override public GpuTextureView textureView() { return view; }
        @Override public GpuSampler sampler() { return sampler; }
    }

    private static final class CanvasTextureProvider
        implements TextureProvider<EmptyResources, MutableCanvasHandle> {
        final MutableCanvasHandle handle;

        CanvasTextureProvider(MutableCanvasHandle handle) {
            this.handle = handle;
        }

        @Override
        public EmptyResources prepareState(ResourceManager rm, Identifier id) {
            return EmptyResources.INSTANCE;
        }

        @Override
        public EmptyResources missingState() {
            return EmptyResources.INSTANCE;
        }

        @Override
        public MutableCanvasHandle createTexture(EmptyResources res, Identifier id) {
            return handle;
        }

        @Override
        public void dumpContents(Identifier id, Path dir, MutableCanvasHandle h) {
            // Dynamic mod-owned GPU canvas; skip debug atlas dump.
        }

        @Override
        public void releaseTexture(MutableCanvasHandle h) {
            // Do not close h.view or h.sampler: RenderpearlWorldBridge owns their lifetimes.
        }
    }

    private static final class PoolSlot {
        final Identifier id;
        final MutableCanvasHandle handle = new MutableCanvasHandle();
        final CanvasTextureProvider provider = new CanvasTextureProvider(handle);
        long boundKey; // (texId << 1) | (linear ? 1 : 0)
        long lastUseSeq;
        TextureManager registeredOn;

        PoolSlot(int index) {
            this.id = Identifier.fromNamespaceAndPath("marrow", "dynamic/canvas_" + index);
        }
    }

    private static final Object LOCK = new Object();
    // Per-hand insertion-ordered (last writer wins) slot -> binding.
    private static final LinkedHashMap<Integer, HeldBinding> MAIN_HAND_BY_SLOT = new LinkedHashMap<>();
    private static final LinkedHashMap<Integer, HeldBinding> OFF_HAND_BY_SLOT = new LinkedHashMap<>();
    private static volatile HeldBinding activeMain;
    private static volatile HeldBinding activeOff;

    // Per-slot item-frame bindings (capped at 64/slot) + flattened effective lookup (last writer wins).
    private static final LinkedHashMap<Integer, LinkedHashMap<FrameKey, FrameBinding>> FRAMES_BY_SLOT =
        new LinkedHashMap<>();
    private static volatile Map<FrameKey, FrameBinding> effectiveFrames = Map.of();
    private static volatile Map<Long, Boolean> boundItemHashes = Map.of();
    private static volatile boolean hasAnyFrameBindings;

    // Render-thread-only state connecting ItemFrameRenderer.extractRenderState -> submit.
    private static final WeakHashMap<ItemFrameRenderState, FrameBinding> EXTRACTED_FRAMES = new WeakHashMap<>();
    // Render-thread-only bounded TextureManager pool.
    private static final PoolSlot[] POOL = new PoolSlot[TEX_POOL_SIZE];
    private static final HashMap<Long, Integer> POOL_BY_KEY = new HashMap<>();
    private static long poolUseSeq;
    private static volatile boolean pendingPoolRelease;

    private Mc264HeldCanvas() {}

    /** Handles {@link ClientMediaCodec#SYNC_OP_SET_HELD_CANVAS}. */
    static int handleSyncSetHeldCanvas(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.HELD_CANVAS_SYNC_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        int texId = PlayerOpsCodec.le32(in, 4);
        int frameTexId = PlayerOpsCodec.le32(in, 8);
        float scale = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 12));
        int hand = in[16] & 0xFF;
        int mode = in[17] & 0xFF;
        int stackCount = in[18] & 0xFF;
        int pad = in[19] & 0xFF;
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS || pad != 0
            || !ClientMediaCodec.isValidHeldCanvas(hand, texId, frameTexId, mode, scale, stackCount)) {
            return -1;
        }
        out[0] = setHeldCanvas(modSlot, hand, texId, frameTexId, mode, scale, stackCount) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_SET_ITEM_FRAME_CANVAS}. */
    static int handleSyncSetItemFrameCanvas(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.ITEM_FRAME_CANVAS_SYNC_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        int metaId = PlayerOpsCodec.le32(in, 4);
        long itemHash = PlayerOpsCodec.le64(in, 8);
        int texId = PlayerOpsCodec.le32(in, 16);
        int frameTexId = PlayerOpsCodec.le32(in, 20);
        int flags = PlayerOpsCodec.le32(in, 24);
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || !ClientMediaCodec.isValidItemFrameCanvas(itemHash, metaId, texId, frameTexId, flags)) {
            return -1;
        }
        out[0] = setItemFrameCanvas(modSlot, itemHash, metaId, texId, frameTexId, flags) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Sets or clears ({@code mode == 0}) one mod slot's held-canvas binding for {@code hand}. */
    static boolean setHeldCanvas(
        int modSlot, int hand, int texId, int frameTexId, int mode, float scale, int stackCount
    ) {
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || !ClientMediaCodec.isValidHeldCanvas(hand, texId, frameTexId, mode, scale, stackCount)) {
            return false;
        }
        synchronized (LOCK) {
            LinkedHashMap<Integer, HeldBinding> map =
                hand == ClientMediaCodec.HELD_CANVAS_HAND_MAIN ? MAIN_HAND_BY_SLOT : OFF_HAND_BY_SLOT;
            Integer key = Integer.valueOf(modSlot);
            map.remove(key);
            if (mode != ClientMediaCodec.HELD_CANVAS_MODE_OFF) {
                map.put(key, new HeldBinding(modSlot, texId, frameTexId, mode, scale, stackCount));
            }
            recomputeHeldLocked();
        }
        return true;
    }

    /** Sets, removes ({@code texId == 0}), or clears all ({@code itemHash == 0 && texId == 0}) frame bindings. */
    static boolean setItemFrameCanvas(
        int modSlot, long itemHash, int metaId, int texId, int frameTexId, int flags
    ) {
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || !ClientMediaCodec.isValidItemFrameCanvas(itemHash, metaId, texId, frameTexId, flags)) {
            return false;
        }
        synchronized (LOCK) {
            Integer slotKey = Integer.valueOf(modSlot);
            if (itemHash == 0L && texId == 0) {
                if (FRAMES_BY_SLOT.remove(slotKey) != null) {
                    recomputeFramesLocked();
                }
                return true;
            }
            FrameKey fk = new FrameKey(itemHash, metaId);
            if (texId == 0) {
                LinkedHashMap<FrameKey, FrameBinding> slotMap = FRAMES_BY_SLOT.get(slotKey);
                if (slotMap != null && slotMap.remove(fk) != null) {
                    if (slotMap.isEmpty()) {
                        FRAMES_BY_SLOT.remove(slotKey);
                    }
                    recomputeFramesLocked();
                }
                return true;
            }
            LinkedHashMap<FrameKey, FrameBinding> slotMap = FRAMES_BY_SLOT.get(slotKey);
            if (slotMap == null) {
                slotMap = new LinkedHashMap<>();
                FRAMES_BY_SLOT.put(slotKey, slotMap);
            } else if (!slotMap.containsKey(fk)
                && slotMap.size() >= ClientMediaCodec.ITEM_FRAME_CANVAS_MAX_PER_SLOT) {
                return false;
            } else {
                // Move slot to tail so latest writer wins when two slots bind the same key.
                FRAMES_BY_SLOT.remove(slotKey);
                FRAMES_BY_SLOT.put(slotKey, slotMap);
            }
            slotMap.put(fk, new FrameBinding(modSlot, texId, frameTexId, flags));
            recomputeFramesLocked();
            return true;
        }
    }

    static HeldBinding activeHeld(int hand) {
        return hand == ClientMediaCodec.HELD_CANVAS_HAND_MAIN ? activeMain : activeOff;
    }

    static FrameBinding lookupFrameBinding(long itemHash, int metaId) {
        if (!hasAnyFrameBindings) {
            return null;
        }
        return effectiveFrames.get(new FrameKey(itemHash, metaId));
    }

    /** Thread-safely clears all held-canvas and item-frame bindings owned by {@code modSlot}. */
    static void clearSlot(int modSlot) {
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS) {
            return;
        }
        Integer key = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            boolean heldChanged = MAIN_HAND_BY_SLOT.remove(key) != null;
            heldChanged |= OFF_HAND_BY_SLOT.remove(key) != null;
            if (heldChanged) {
                recomputeHeldLocked();
            }
            if (FRAMES_BY_SLOT.remove(key) != null) {
                recomputeFramesLocked();
            }
        }
    }

    /** Thread-safely clears all bindings across all slots (world swap, disconnect, shutdown). */
    static void reset() {
        synchronized (LOCK) {
            MAIN_HAND_BY_SLOT.clear();
            OFF_HAND_BY_SLOT.clear();
            activeMain = null;
            activeOff = null;
            FRAMES_BY_SLOT.clear();
            effectiveFrames = Map.of();
            boundItemHashes = Map.of();
            hasAnyFrameBindings = false;
        }
        pendingPoolRelease = true;
    }

    /** Render-thread tick maintenance: releases pooled {@link TextureManager} providers after {@link #reset()}. */
    static void onClientTick(Minecraft mc) {
        if (!pendingPoolRelease || mc == null || !mc.isSameThread()) {
            return;
        }
        pendingPoolRelease = false;
        EXTRACTED_FRAMES.clear();
        POOL_BY_KEY.clear();
        for (int i = 0; i < POOL.length; i++) {
            PoolSlot ps = POOL[i];
            if (ps == null) {
                continue;
            }
            ps.handle.view = null;
            ps.handle.sampler = null;
            ps.boundKey = 0L;
            ps.lastUseSeq = 0L;
            if (ps.registeredOn != null) {
                try {
                    ps.registeredOn.release(ps.id);
                } catch (Throwable ignored) {
                    // Best-effort provider release during disconnect/shutdown.
                }
                ps.registeredOn = null;
            }
        }
    }

    private static void recomputeHeldLocked() {
        activeMain = lastValue(MAIN_HAND_BY_SLOT);
        activeOff = lastValue(OFF_HAND_BY_SLOT);
    }

    private static HeldBinding lastValue(LinkedHashMap<Integer, HeldBinding> map) {
        HeldBinding last = null;
        for (HeldBinding b : map.values()) {
            last = b;
        }
        return last;
    }

    private static void recomputeFramesLocked() {
        if (FRAMES_BY_SLOT.isEmpty()) {
            effectiveFrames = Map.of();
            boundItemHashes = Map.of();
            hasAnyFrameBindings = false;
            return;
        }
        HashMap<FrameKey, FrameBinding> flat = new HashMap<>();
        HashMap<Long, Boolean> items = new HashMap<>();
        for (LinkedHashMap<FrameKey, FrameBinding> slotMap : FRAMES_BY_SLOT.values()) {
            for (Map.Entry<FrameKey, FrameBinding> e : slotMap.entrySet()) {
                flat.put(e.getKey(), e.getValue());
                items.put(Long.valueOf(e.getKey().itemHash()), Boolean.TRUE);
            }
        }
        effectiveFrames = flat;
        boundItemHashes = items;
        hasAnyFrameBindings = !flat.isEmpty();
    }

    // ---- FirstPersonHandsAndItemsRenderer hooks ----

    /**
     * {@code REDIRECT_INVOKE} on {@code ItemStack.has(DataComponents.MAP_ID)} inside
     * {@code FirstPersonHandsAndItemsRenderer.submitArmWithItem}.
     */
    public static boolean shouldTreatAsMap(ItemStack stack, DataComponentType<?> type, InteractionHand hand) {
        if (type == DataComponents.MAP_ID && hand != null && stack != null && !stack.isEmpty()) {
            HeldBinding b = hand == InteractionHand.MAIN_HAND ? activeMain : activeOff;
            if (b != null && hasLiveModTex(b.texId())) {
                return true;
            }
        }
        return stack != null && stack.has(type);
    }

    /**
     * {@code REDIRECT_INVOKE} on {@code offHandItem.isEmpty()} (ordinal 1) inside
     * {@code FirstPersonHandsAndItemsRenderer.submitArmWithItem}. Forces one-handed map pose when
     * the main-hand canvas requests {@link ClientMediaCodec#HELD_CANVAS_MODE_ONE_HANDED}.
     */
    public static boolean shouldUseTwoHandedMap(ItemStack offHand, InteractionHand hand) {
        boolean empty = offHand == null || offHand.isEmpty();
        if (hand == InteractionHand.MAIN_HAND) {
            HeldBinding b = activeMain;
            if (b != null && b.mode() == ClientMediaCodec.HELD_CANVAS_MODE_ONE_HANDED && hasLiveModTex(b.texId())) {
                return false;
            }
        }
        return empty;
    }

    /**
     * {@code HEAD_VETO} on {@code FirstPersonHandsAndItemsRenderer.submitMap}. Draws the active
     * mod-owned dynamic {@code Gpu} canvas (with optional {@code frame_tex_id} and
     * {@code stack_count} {@code 1..=3} peeking backing cards) in vanilla's map pose and lighting.
     */
    public static boolean onSubmitMap(
        PoseStack poseStack, SubmitNodeCollector collector, int light, boolean isMainHand
    ) {
        HeldBinding b = isMainHand ? activeMain : activeOff;
        if (b == null || poseStack == null || collector == null) {
            return false;
        }
        Identifier texLoc = bindPooledTexture(b.texId(), false);
        if (texLoc == null) {
            return false;
        }
        Identifier frameLoc = b.frameTexId() != 0 ? bindPooledTexture(b.frameTexId(), false) : null;
        float s = VANILLA_MAP_SCALE * b.scale();
        poseStack.rotateDegrees(Axis.YP, 180.0f);
        poseStack.rotateDegrees(Axis.ZP, 180.0f);
        poseStack.scale(s, s, s);
        poseStack.translate(-0.5f, -0.5f, 0.0f);
        poseStack.scale(INV_128, INV_128, INV_128);

        int count = Math.max(1, Math.min(ClientMediaCodec.HELD_CANVAS_MAX_STACK, b.stackCount()));
        // Draw peeking backing cards from back to front (positive Z is farther from viewer after YP 180).
        Identifier backLoc = frameLoc != null ? frameLoc : texLoc;
        for (int idx = count - 1; idx >= 1; idx--) {
            poseStack.pushPose();
            float dir = (idx % 2 == 1) ? 1.0f : -1.0f;
            poseStack.translate(64.0f + dir * (5.0f * idx), 64.0f - (3.5f * idx), 0.35f * idx);
            poseStack.rotateDegrees(Axis.ZP, dir * (4.5f * idx));
            poseStack.translate(-64.0f, -64.0f, 0.0f);
            int tint = idx == 1 ? 0xFFD8_D8D8 : 0xFFB8_B8B8;
            float x0 = frameLoc != null ? -7.0f : 0.0f;
            float x1 = frameLoc != null ? 135.0f : 128.0f;
            submitQuad(poseStack, collector, RenderTypes.text(backLoc), x0, x0, x1, x1, 0.0f, tint, light);
            poseStack.popPose();
        }
        if (frameLoc != null) {
            submitQuad(poseStack, collector, RenderTypes.text(frameLoc), -7.0f, -7.0f, 135.0f, 135.0f, 0.0f, -1, light);
        }
        submitQuad(poseStack, collector, RenderTypes.text(texLoc), 0.0f, 0.0f, 128.0f, 128.0f, -0.05f, -1, light);
        return true;
    }

    // ---- ItemFrameRenderer hooks ----

    /** {@code HEAD} hook on {@code ItemFrameRenderer.extractRenderState(ItemFrame, ItemFrameRenderState, float)}. */
    public static void onExtractItemFrame(ItemFrame frame, ItemFrameRenderState state) {
        if (state == null) {
            return;
        }
        if (!hasAnyFrameBindings || frame == null) {
            if (!EXTRACTED_FRAMES.isEmpty()) {
                EXTRACTED_FRAMES.remove(state);
            }
            return;
        }
        ItemStack stack = frame.getItem();
        if (stack == null || stack.isEmpty()) {
            EXTRACTED_FRAMES.remove(state);
            return;
        }
        Identifier itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (itemId == null) {
            EXTRACTED_FRAMES.remove(state);
            return;
        }
        long itemHash = Xxh64.hash(itemId.toString());
        if (!boundItemHashes.containsKey(Long.valueOf(itemHash))) {
            EXTRACTED_FRAMES.remove(state);
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        int metaId = ComponentInternBridge.META_ID_EMPTY;
        if (ad != null) {
            long looked = ad.lookupItemStackMeta(stack);
            if (looked == Mc264ServerState.META_ID_ABSENT
                || looked == Integer.toUnsignedLong(ComponentInternBridge.META_ID_INVALID)) {
                EXTRACTED_FRAMES.remove(state);
                return;
            }
            metaId = (int) looked;
        } else if (!stack.getComponentsPatch().isEmpty()) {
            EXTRACTED_FRAMES.remove(state);
            return;
        }
        FrameBinding b = effectiveFrames.get(new FrameKey(itemHash, metaId));
        if (b != null && hasLiveModTex(b.texId())) {
            EXTRACTED_FRAMES.put(state, b);
        } else {
            EXTRACTED_FRAMES.remove(state);
        }
    }

    /**
     * {@code REDIRECT_INVOKE} on {@code BlockModelResolver.updateForItemFrame} inside
     * {@code ItemFrameRenderer.extractRenderState}: switches to the full-block map frame model
     * when a non-inset dynamic canvas is bound to this frame's stack.
     */
    public static void onUpdateItemFrameModel(
        BlockModelResolver resolver,
        BlockModelRenderState frameModel,
        boolean isGlow,
        boolean isMap,
        ItemFrameRenderState state
    ) {
        boolean useMapFrame = isMap;
        if (!useMapFrame && state != null && !EXTRACTED_FRAMES.isEmpty()) {
            FrameBinding b = EXTRACTED_FRAMES.get(state);
            if (b != null && !b.inset()) {
                useMapFrame = true;
            }
        }
        resolver.updateForItemFrame(frameModel, isGlow, useMapFrame);
    }

    /**
     * {@code REDIRECT_INVOKE} on {@code ItemStackRenderState.submit} inside
     * {@code ItemFrameRenderer.submit}. Replaces the 2D item icon with the bound dynamic
     * {@code Gpu} canvas quad (fullbright on {@code GlowItemFrame}).
     */
    public static void onSubmitItemFrameItem(
        ItemStackRenderState itemState,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int light,
        int overlay,
        int outlineColor,
        ItemFrameRenderState state
    ) {
        FrameBinding b = (state != null && !EXTRACTED_FRAMES.isEmpty()) ? EXTRACTED_FRAMES.remove(state) : null;
        if (b != null && poseStack != null && collector != null) {
            Identifier texLoc = bindPooledTexture(b.texId(), b.linear());
            if (texLoc != null) {
                Identifier frameLoc = b.frameTexId() != 0 ? bindPooledTexture(b.frameTexId(), b.linear()) : null;
                int effLight = state.isGlowFrame ? FULL_BRIGHT : light;
                poseStack.pushPose();
                // Undo ItemFrameRenderer's 0.5x item scale and match vanilla map-in-frame orientation.
                float span = b.inset() ? FRAME_INSET_SCALE : 1.0f;
                poseStack.scale(2.0f * span, 2.0f * span, 2.0f);
                poseStack.rotateDegrees(Axis.ZP, 180.0f);
                poseStack.scale(INV_128, INV_128, INV_128);
                poseStack.translate(-64.0f, -64.0f, -1.0f);
                if (frameLoc != null) {
                    // Fit frame + inner photo inside 0..128 so full-block frames never bleed past the block edge.
                    submitQuad(poseStack, collector, RenderTypes.text(frameLoc), 0.0f, 0.0f, 128.0f, 128.0f, 0.0f, -1, effLight);
                    submitQuad(poseStack, collector, RenderTypes.text(texLoc), 6.0f, 6.0f, 122.0f, 122.0f, -0.08f, -1, effLight);
                } else {
                    submitQuad(poseStack, collector, RenderTypes.text(texLoc), 0.0f, 0.0f, 128.0f, 128.0f, -0.02f, -1, effLight);
                }
                poseStack.popPose();
                return;
            }
        }
        itemState.submit(poseStack, collector, light, overlay, outlineColor);
    }

    // ---- AnvilScreen hook ----

    /**
     * {@code HEAD} hook on {@code AnvilScreen.slotChanged(AbstractContainerMenu, int, ItemStack)V}.
     * Updates {@code EditBox.setMaxLength} before vanilla calls {@code setValue(hoverName)} so
     * existing extended names are not truncated to 50 characters.
     *
     * <p>In Minecraft {@code 26.4.1}, {@link EditBox#setMaxLength(int)} truncates {@code value}
     * with {@code substring(0, maxLength)} and calls {@code onValueChange} (which invokes
     * {@code updateTextPosition() -> value.substring(displayPos)}) without clamping
     * {@code displayPos}, {@code cursorPos}, or {@code highlightPos}, and without guarding UTF-16
     * surrogate pairs. When shrinking below the current value length, update the box to the
     * incoming slot's name (truncated without splitting a surrogate pair) via
     * {@link EditBox#setValue(String)} first so offsets stay in bounds and the responder never
     * sees a truncated prefix of the previous item's name or a split surrogate (#849).
     */
    public static void onAnvilSlotChanged(AnvilScreen screen, int slotIndex, ItemStack stack) {
        if (slotIndex != 0 || !(screen instanceof AnvilScreenAccess acc)) {
            return;
        }
        EditBox box = acc.marrow$getNameBox();
        if (box != null) {
            int maxLen = Mc264ItemDisplay.maxAnvilNameLen(stack);
            if (shouldResetAnvilCursor(box.getValue().length(), maxLen)) {
                String next = (stack == null || stack.isEmpty()) ? "" : stack.getHoverName().getString();
                box.setValue(truncateUtf16CodePointSafe(next, maxLen));
            }
            box.setMaxLength(maxLen);
        }
    }

    static boolean shouldResetAnvilCursor(int currentLen, int maxLen) {
        return currentLen > maxLen;
    }

    /**
     * Truncates {@code text} to at most {@code maxChars} UTF-16 code units without leaving a
     * trailing high surrogate at the cut boundary (matching {@link EditBox#insertText}).
     */
    static String truncateUtf16CodePointSafe(String text, int maxChars) {
        if (text == null || maxChars <= 0) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        int end = maxChars;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    // ---- TextureManager pool helpers ----

    private static boolean hasLiveModTex(int texId) {
        if (texId <= 0 || (texId & ~HostQueryCodec.GPU_STREAM_MAX_HANDLE) != 0) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || ad.worldBridge() == null) {
            return false;
        }
        long handle = HostQueryCodec.MRHI_NS_TEXTURE | Integer.toUnsignedLong(texId);
        return ad.worldBridge().resolveModGpuTexView(ad.clientInstance(), ad.hostRuntime(), handle) != null;
    }

    private static Identifier bindPooledTexture(int texId, boolean linear) {
        if (texId <= 0 || (texId & ~HostQueryCodec.GPU_STREAM_MAX_HANDLE) != 0) {
            return null;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return null;
        }
        Minecraft mc = ad.clientInstance();
        RenderpearlWorldBridge wb = ad.worldBridge();
        if (mc == null || wb == null) {
            return null;
        }
        TextureManager tm = mc.getTextureManager();
        if (tm == null) {
            return null;
        }
        long mrhiHandle = HostQueryCodec.MRHI_NS_TEXTURE | Integer.toUnsignedLong(texId);
        GpuTextureView view = wb.resolveModGpuTexView(mc, ad.hostRuntime(), mrhiHandle);
        if (view == null) {
            return null;
        }
        GpuSampler sampler = wb.resolveBuiltinSampler(linear);
        if (sampler == null) {
            return null;
        }
        long key = (Integer.toUnsignedLong(texId) << 1) | (linear ? 1L : 0L);
        long seq = ++poolUseSeq;
        Integer existing = POOL_BY_KEY.get(Long.valueOf(key));
        PoolSlot slot;
        if (existing != null) {
            slot = POOL[existing.intValue()];
        } else {
            int pick = -1;
            long oldest = Long.MAX_VALUE;
            for (int i = 0; i < POOL.length; i++) {
                PoolSlot cand = POOL[i];
                if (cand == null || cand.boundKey == 0L) {
                    pick = i;
                    break;
                }
                if (cand.lastUseSeq < oldest) {
                    oldest = cand.lastUseSeq;
                    pick = i;
                }
            }
            slot = POOL[pick];
            if (slot == null) {
                slot = new PoolSlot(pick);
                POOL[pick] = slot;
            } else if (slot.boundKey != 0L) {
                POOL_BY_KEY.remove(Long.valueOf(slot.boundKey));
            }
            slot.boundKey = key;
            POOL_BY_KEY.put(Long.valueOf(key), Integer.valueOf(pick));
        }
        slot.handle.view = view;
        slot.handle.sampler = sampler;
        slot.lastUseSeq = seq;
        if (slot.registeredOn != tm) {
            tm.registerProvider(slot.id, slot.provider);
            slot.registeredOn = tm;
        }
        return slot.id;
    }

    private static void submitQuad(
        PoseStack poseStack,
        SubmitNodeCollector collector,
        RenderType renderType,
        float x0,
        float y0,
        float x1,
        float y1,
        float z,
        int argb,
        int light
    ) {
        collector.submitCustomGeometry(poseStack, renderType, (pose, vc) -> {
            vc.addVertex(pose, x0, y1, z).setColor(argb).setUv(0.0f, 1.0f).setLight(light);
            vc.addVertex(pose, x1, y1, z).setColor(argb).setUv(1.0f, 1.0f).setLight(light);
            vc.addVertex(pose, x1, y0, z).setColor(argb).setUv(1.0f, 0.0f).setLight(light);
            vc.addVertex(pose, x0, y0, z).setColor(argb).setUv(0.0f, 0.0f).setLight(light);
        });
    }

    /** Clears unused iterator warning guard; returns current active frame-binding count (for tests). */
    static int effectiveFrameBindingCount() {
        return effectiveFrames.size();
    }

    static int slotFrameBindingCount(int modSlot) {
        synchronized (LOCK) {
            LinkedHashMap<FrameKey, FrameBinding> m = FRAMES_BY_SLOT.get(Integer.valueOf(modSlot));
            return m != null ? m.size() : 0;
        }
    }
}
