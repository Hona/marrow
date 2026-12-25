package com.marrow.mc264;

import net.minecraft.world.phys.Vec3;

/**
 * Zero-reflection accessor interface woven onto
 * {@code net.minecraft.server.network.ServerGamePacketListenerImpl} by {@code Mc264Hooks}.
 * Common (safe on dedicated servers; zero client imports).
 */
public interface ServerGameNetAccess {
    /** Reads private {@code ServerGamePacketListenerImpl.awaitingPositionFromClient} ({@code null} once confirmed). */
    Vec3 marrow$getAwaitingPositionFromClient();
}
