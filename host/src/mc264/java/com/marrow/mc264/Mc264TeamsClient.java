package com.marrow.mc264;

import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.scores.PlayerTeam;

/**
 * Client-only {@code PlayerTeam} lookup for {@link Mc264Teams}. Kept separate so dedicated
 * servers never load {@code net.minecraft.client.*} classes, and avoids any {@code authlib}
 * compile dependency by reusing {@link PlayerTabOverlay#getNameForDisplay(PlayerInfo)}.
 */
final class Mc264TeamsClient {
    private Mc264TeamsClient() {}

    static int queryClient(Mc264Adapter adapter, UUID uuid, byte[] out, int outCap) {
        Minecraft mc = adapter.clientInstance();
        if (mc == null || !mc.isSameThread()) {
            return -1;
        }
        ClientPacketListener conn = mc.getConnection();
        PlayerInfo info = conn != null ? conn.getPlayerInfo(uuid) : null;
        if (info != null) {
            PlayerTeam team = info.getTeam();
            Component formatted = resolveFormattedName(mc, uuid, info, team);
            return Mc264Teams.encode(team, formatted, out, outCap);
        }
        if (mc.player != null && uuid.equals(mc.player.getUUID())) {
            PlayerTeam team = mc.player.getTeam();
            Component formatted = PlayerTeam.formatNameForTeam(team, Component.literal(mc.player.getScoreboardName()));
            return Mc264Teams.encode(team, formatted, out, outCap);
        }
        return 0;
    }

    private static Component resolveFormattedName(Minecraft mc, UUID uuid, PlayerInfo info, PlayerTeam team) {
        if (mc.player != null && uuid.equals(mc.player.getUUID())) {
            return PlayerTeam.formatNameForTeam(team, Component.literal(mc.player.getScoreboardName()));
        }
        Component tabName = info.getTabListDisplayName();
        if (tabName == null && mc.gui != null && mc.gui.hud != null) {
            PlayerTabOverlay overlay = mc.gui.hud.getTabList();
            if (overlay != null) {
                return overlay.getNameForDisplay(info);
            }
        }
        if (mc.level != null) {
            Player p = mc.level.getPlayerByUUID(uuid);
            if (p != null) {
                return PlayerTeam.formatNameForTeam(team, Component.literal(p.getScoreboardName()));
            }
        }
        return tabName != null ? tabName : Component.empty();
    }
}