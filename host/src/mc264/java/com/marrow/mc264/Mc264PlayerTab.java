package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudBridgeCodec;
import com.marrow.hostcore.PlayerTabAccess;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;

/**
 * Client-only publisher of the player tab list, its header, and its footer into the {@code MHD1} HUD mirror.
 *
 * <p>Packets only mark the list dirty, so a list that does not change costs nothing, and one that changes many
 * times per tick is read, sorted, and sent once. The order and the limit are the game's own, read through
 * {@link PlayerTabAccess}.
 */
final class Mc264PlayerTab {
    /** What the runtime holds for one record kind, so that only changes are sent. */
    private static final class Sent {
        private final int emptyLen;
        private boolean dirty = true;
        private int len;
        private long hash;

        Sent(int emptyLen) {
            this.emptyLen = emptyLen;
            this.len = emptyLen;
        }

        void reset() {
            dirty = true;
            len = emptyLen;
            hash = 0L;
        }

        void publish(HostCoreRuntime runtime, byte[] buf, int newLen) {
            long newHash = newLen == emptyLen ? 0L : Xxh64.hash(buf, 0, newLen, 0L);
            if (newLen != len || newHash != hash) {
                if (!runtime.publishPlayerTabRecord(buf, 0, newLen)) {
                    return;
                }
                len = newLen;
                hash = newHash;
            }
            dirty = false;
        }
    }

    private final Sent list = new Sent(HudBridgeCodec.MHD1_LIST_HEADER_BYTES);
    private final Sent text = new Sent(HudBridgeCodec.MHD1_PLAYER_TAB_TEXT_HEADER_BYTES);
    private Component header;
    private Component footer;
    private boolean warnedMissingAccess;

    void markListDirty() {
        list.dirty = true;
    }

    /** Kept even while no mod reads it, because servers may send it only once. */
    void setText(Component header, Component footer) {
        this.header = header;
        this.footer = footer;
        text.dirty = true;
    }

    /** Forgets what was sent after {@link HostCoreRuntime#clearHudMirror()}, so that it is sent again. */
    void resetSent() {
        list.reset();
        text.reset();
    }

    boolean hasSent() {
        return list.len != list.emptyLen || text.len != text.emptyLen;
    }

    void sync(Minecraft mc, HostCoreRuntime runtime, byte[] buf) {
        if (list.dirty) {
            list.publish(runtime, buf, HudBridgeCodec.encodePlayerTab(buf, 0, entries(mc, runtime)));
        }
        if (text.dirty) {
            text.publish(runtime, buf, HudBridgeCodec.encodePlayerTabText(
                buf, 0, Mc264Adapter.plainHudText(header), Mc264Adapter.plainHudText(footer)));
        }
    }

    private List<HudBridgeCodec.PlayerTabEntry> entries(Minecraft mc, HostCoreRuntime runtime) {
        ClientPacketListener connection = mc.getConnection();
        if (connection == null || mc.level == null) {
            return List.of();
        }
        PlayerTabOverlay overlay = mc.gui.hud.getTabList();
        if (!(overlay instanceof PlayerTabAccess access)) {
            if (!warnedMissingAccess) {
                warnedMissingAccess = true;
                runtime.diagnostics().warn("PLAYER_TAB_ACCESS_MISSING",
                    "PlayerTabOverlay is missing PlayerTabAccess bridge; player tab entries skipped");
            }
            return List.of();
        }
        Map<PlayerInfo, UUID> ids = new IdentityHashMap<>();
        for (UUID id : connection.getOnlinePlayerIds()) {
            ids.put(connection.getPlayerInfo(id), id);
        }
        List<HudBridgeCodec.PlayerTabEntry> out = new ArrayList<>();
        for (Object listed : access.marrow$playerInfos()) {
            PlayerInfo info = (PlayerInfo) listed;
            UUID id = ids.get(info);
            out.add(new HudBridgeCodec.PlayerTabEntry(
                id.getMostSignificantBits(),
                id.getLeastSignificantBits(),
                info.getLatency(),
                Mc264Adapter.plainHudText(overlay.getNameForDisplay(info))
            ));
        }
        return out;
    }
}
