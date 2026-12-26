package com.marrow.mc264;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Zero-reflection accessor interface woven onto Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState} by
 * {@code Mc264Hooks} to read its private {@code blockState} field during
 * {@code ChestRenderer.submit} and {@code ShulkerBoxRenderer.submit}.
 *
 * <p>Client-only: listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public interface BlockEntityRenderStateAccess {
    /** Reads private {@code BlockEntityRenderState.blockState}. */
    BlockState marrow$getBlockState();
}
