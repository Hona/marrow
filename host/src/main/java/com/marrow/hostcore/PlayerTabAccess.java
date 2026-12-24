package com.marrow.hostcore;

import java.util.List;

/**
 * Zero-reflection bridge interface implemented on Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.gui.components.PlayerTabOverlay} by {@link Mc264Hooks} via
 * {@code java.lang.classfile}.
 */
public interface PlayerTabAccess {
    /**
     * Invokes {@code PlayerTabOverlay.getPlayerInfos()} ({@code List<PlayerInfo>}): the listed players in the
     * order the game shows them, at most 80. Needs a local player.
     */
    List<?> marrow$playerInfos();
}
