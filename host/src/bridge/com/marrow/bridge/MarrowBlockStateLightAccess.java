package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase}
 * at class-load time by {@code Mc264Hooks}.
 */
public interface MarrowBlockStateLightAccess {
    /**
     * Writes {@code BlockStateBase.lightEmission} directly (callers must validate {@code 0..=15}).
     */
    void marrow$setLightEmission(int light);
}
