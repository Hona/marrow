package com.marrow.hostcore;

/**
 * Zero-reflection bridge interface implemented on Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.renderer.entity.state.LivingEntityRenderState} by
 * {@link Mc264Hooks} via {@code java.lang.classfile}.
 *
 * <p>Carries the extracted {@code Entity.getId()} ({@code 0} when unset, matching
 * {@code ServerLevel.getNextEntityId()}) from {@code GameRenderer.extract} into
 * {@code GameRenderer.render} with zero allocation and zero frame lag.
 */
public interface EntityRenderStateAccess {
    /** Returns the extracted Minecraft entity ID, or {@code 0} when unset. */
    int marrow$entityId();

    /** Stores the extracted Minecraft entity ID ({@code 0} when unset). */
    void marrow$setEntityId(int entityId);
}
