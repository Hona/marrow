package com.marrow.mc264;

import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.gui.GuiPipeline;

/**
 * Client-only, zero-reflection bridge interface implemented on Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.gui.GuiGraphicsExtractor} by {@code Mc264Hooks} to invoke
 * {@code innerBlit} with an explicit {@link GpuTextureView}, {@link GpuSampler}, and ARGB tint.
 */
public interface GuiGraphicsBlitAccess {
    /** Invokes {@code GuiGraphicsExtractor.innerBlit} with an explicit ARGB tint color. */
    void marrow$innerBlit(
        GuiPipeline pipeline,
        GpuTextureView textureView,
        GpuSampler sampler,
        int x0,
        int y0,
        int x1,
        int y1,
        float u0,
        float u1,
        float v0,
        float v1,
        int argb
    );
}
