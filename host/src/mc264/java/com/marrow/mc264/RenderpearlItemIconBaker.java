package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PendingBakeQueue;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.LongFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.item.TrackingItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/**
 * On-demand GPU item/block icon baker backed by vanilla Minecraft {@code 26.4.1}'s
 * {@code ItemModelResolver} and {@link FeatureRenderDispatcher} (the same pipeline as
 * {@code GuiItemAtlas}, without duplicating model parsing, tints, or 3D lighting).
 *
 * <p>Renders each requested icon into a reusable {@code 64x64} scratch target (with
 * {@code D32_FLOAT} depth) and copies it via {@link CommandEncoder#copyTextureToTexture} into
 * its deterministic cell of the lazily allocated {@code 4096x4096} {@code HANDLE_TEX_UI_ITEM}
 * atlas ({@code 64 x 64 = 4,096} slots, matching {@code ui.ITEM_ATLAS_SLOTS}).
 */
final class RenderpearlItemIconBaker implements AutoCloseable {
    static final int ATLAS_DIM = 4096;
    static final int CELL_PX = 64;
    static final int COLS = ATLAS_DIM / CELL_PX;
    static final int MAX_SLOTS = COLS * COLS;
    static final int MAX_BAKES_PER_FRAME = 64;
    private static final int FULL_BRIGHT = 0x00F0_00F0;
    private static final Vector4fc CLEAR_TRANSPARENT = new Vector4f(0f, 0f, 0f, 0f);

    private final PendingBakeQueue pending = new PendingBakeQueue(MAX_SLOTS);
    private final SubmitNodeStorage submitNodes = new SubmitNodeStorage();
    private final PoseStack poseStack = new PoseStack();
    private final Projection projection = new Projection();
    private ProjectionMatrixBuffer projBuf;
    private GpuTexture atlasTex;
    private GpuTexture scratchColor;
    private GpuTextureView scratchColorView;
    private GpuTexture scratchDepth;
    private GpuTextureView scratchDepthView;
    private volatile LongFunction<ItemStack> resolver;

    void setResolver(LongFunction<ItemStack> resolver) {
        this.resolver = resolver;
    }

    void enqueue(int slot, long itemKey) {
        pending.enqueue(slot, itemKey);
    }

    void cancel(int slot) {
        pending.remove(slot);
    }

    boolean hasPending() {
        return !pending.isEmpty();
    }

    /** Lazily allocates and registers the shared {@code HANDLE_TEX_UI_ITEM} atlas if absent. */
    GpuTexture ensureAtlas(GpuDevice device, CommandEncoder encoder, RenderpearlWorldBridge bridge) {
        if (atlasTex == null || atlasTex.isClosed()) {
            atlasTex = device.createTexture(
                "marrow_ui_item_atlas",
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_RENDER_ATTACHMENT,
                GpuFormat.RGBA8_UNORM, ATLAS_DIM, ATLAS_DIM, 1, 1);
            GpuTextureView atlasView = device.createTextureView(atlasTex);
            CommandEncoder initEnc = encoder != null ? encoder : device.createCommandEncoder();
            initEnc.clearColorTexture(atlasTex, CLEAR_TRANSPARENT);
            bridge.registerTexture(RenderpearlWorldBridge.HANDLE_TEX_UI_ITEM, atlasTex, atlasView);
        }
        return atlasTex;
    }

    private void ensureTargets(GpuDevice device, RenderpearlWorldBridge bridge) {
        ensureAtlas(device, null, bridge);
        if (scratchColor == null) {
            scratchColor = device.createTexture(
                "marrow_ui_item_scratch",
                GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA8_UNORM, CELL_PX, CELL_PX, 1, 1);
            scratchColorView = device.createTextureView(scratchColor);
            scratchDepth = device.createTexture(
                "marrow_ui_item_scratch_depth",
                GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_COPY_DST,
                GpuFormat.D32_FLOAT, CELL_PX, CELL_PX, 1, 1);
            scratchDepthView = device.createTextureView(scratchDepth);
        }
        if (projBuf == null) {
            projBuf = new ProjectionMatrixBuffer("marrow_item_icons");
        }
    }

    /** Bakes up to {@link #MAX_BAKES_PER_FRAME} queued icons before the post-GUI {@code ui48} pass. */
    int drain(Minecraft mc, GpuDevice device, RenderpearlWorldBridge bridge, HostCoreRuntime runtime) {
        LongFunction<ItemStack> res = this.resolver;
        if (pending.isEmpty() || mc == null || mc.gameRenderer == null || res == null) return 0;
        FeatureRenderDispatcher frd = mc.gameRenderer.featureRenderDispatcher();
        if (frd == null || mc.getItemModelResolver() == null) return 0;
        ensureTargets(device, bridge);

        int baked = 0;
        RenderSystem.backupProjectionMatrix();
        try {
            projection.setupOrtho(-1000f, 1000f, (float) CELL_PX, (float) CELL_PX, true);
            RenderSystem.setProjectionMatrix(projBuf.getBuffer(projection), ProjectionType.ORTHOGRAPHIC);
            CommandEncoder encoder = device.createCommandEncoder();
            PendingBakeQueue.BakeReq req;
            while (baked < MAX_BAKES_PER_FRAME && (req = pending.poll()) != null) {
                int dx = (req.slot() & (COLS - 1)) * CELL_PX;
                int dy = (req.slot() / COLS) * CELL_PX;
                try {
                    ItemStack stack = res.apply(req.itemKey());
                    if (stack == null || stack.isEmpty()) {
                        encoder.clearColorTexture(scratchColor, CLEAR_TRANSPARENT);
                        encoder.copyTextureToTexture(scratchColor, atlasTex, 0, dx, dy, 0, 0, CELL_PX, CELL_PX);
                        baked++;
                        continue;
                    }
                    TrackingItemStackRenderState state = new TrackingItemStackRenderState();
                    mc.getItemModelResolver().updateForTopItem(state, stack, ItemDisplayContext.GUI, mc.level, null, 0);
                    poseStack.pushPose();
                    try {
                        poseStack.translate(CELL_PX * 0.5f, CELL_PX * 0.5f, 0f);
                        poseStack.scale((float) CELL_PX, (float) -CELL_PX, (float) CELL_PX);
                        Lighting.Entry light = state.usesBlockLight() ? Lighting.Entry.ITEMS_3D : Lighting.Entry.ITEMS_FLAT;
                        mc.gameRenderer.lighting().setupFor(light);
                        state.submit(poseStack, submitNodes, FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0);
                        try (FeatureRenderDispatcher.PreparedFrame prepared = frd.prepareFrame(submitNodes);
                             RenderPass pass = encoder.createRenderPass(
                                 () -> "marrow_item_icon",
                                 RenderPassLayouts.COLOR_DEPTH,
                                 scratchColorView, Optional.of(CLEAR_TRANSPARENT),
                                 scratchDepthView, OptionalDouble.of(0.0))) {
                            RenderSystem.bindDefaultUniforms(pass);
                            FeatureRenderDispatcher.renderAllFeatures(pass, prepared);
                        }
                    } finally {
                        poseStack.popPose();
                    }
                    encoder.copyTextureToTexture(scratchColor, atlasTex, 0, dx, dy, 0, 0, CELL_PX, CELL_PX);
                    baked++;
                } catch (RuntimeException ex) {
                    if (runtime != null) {
                        runtime.diagnostics().warn(
                            "MRHI_ICON_BAKE_FAIL",
                            "Failed baking item icon slot=" + req.slot() + " key=0x" + Long.toHexString(req.itemKey()) + ": " + ex.getMessage());
                    }
                }
            }
            // No synchronous readback follows; Minecraft.renderFrame() submits the singleton encoder.
        } finally {
            RenderSystem.restoreProjectionMatrix();
        }
        return baked;
    }

    /**
     * Clears queued icon bake requests and invalidates baked atlas contents without leaking GPU
     * memory. Safe when the atlas has not been allocated yet.
     *
     * <p>When {@link RenderpearlWorldBridge#resetUserResources()} has already closed
     * {@code HANDLE_TEX_UI_ITEM}, drops the stale reference so {@link #ensureAtlas} lazily
     * allocates and clears a fresh atlas on next use. When called while the atlas is still open,
     * clears it to transparent in place if a {@link GpuDevice} is active, or drops the reference
     * otherwise so {@link #ensureAtlas} replaces and closes the old entry on next use.
     */
    void reset() {
        pending.clear();
        GpuTexture tex = this.atlasTex;
        if (tex == null) {
            return;
        }
        if (tex.isClosed()) {
            this.atlasTex = null;
            return;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device != null) {
            device.createCommandEncoder().clearColorTexture(tex, CLEAR_TRANSPARENT);
        } else {
            this.atlasTex = null;
        }
    }

    @Override
    public void close() {
        pending.clear();
        // atlasTex + atlasView are owned and closed by RenderpearlWorldBridge.textures/views.
        atlasTex = null;
        if (scratchColorView != null) { scratchColorView.close(); scratchColorView = null; }
        if (scratchColor != null) { scratchColor.close(); scratchColor = null; }
        if (scratchDepthView != null) { scratchDepthView.close(); scratchDepthView = null; }
        if (scratchDepth != null) { scratchDepth.close(); scratchDepth = null; }
        if (projBuf != null) { projBuf.close(); projBuf = null; }
    }
}
