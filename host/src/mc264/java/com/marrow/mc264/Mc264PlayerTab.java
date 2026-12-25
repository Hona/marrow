package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudBridgeCodec;
import com.marrow.hostcore.PlayerTabAccess;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.Collection;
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
 * <p>Packet hooks only mark state dirty, so an unchanged list does no work and a list updated many times in one
 * tick is read and published at most once per client tick. Ordering and the 80-entry cap come directly from
 * {@code PlayerTabOverlay.getPlayerInfos()} via {@link PlayerTabAccess}, with zero reflection and no
 * {@code authlib} compile dependency.
 */
final class Mc264PlayerTab {
    /** Tracks the last snapshot accepted by the HUD mirror ring so unchanged state is not resent. */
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
            if (newLen <= 0) {
                return;
            }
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

    /** Retains the latest header and footer even while no mod holds {@code .Hud}, as servers may send them once. */
    void setText(Component header, Component footer) {
        this.header = header;
        this.footer = footer;
        text.dirty = true;
    }

    /** Drops cached header/footer components and forgets published snapshots on disconnect, close, or uninstall. */
    void clear() {
        header = null;
        footer = null;
        resetSent();
    }

    /** Forgets published snapshots after {@link HostCoreRuntime#clearHudMirror()} so active state is resent. */
    void resetSent() {
        list.reset();
        text.reset();
    }

    boolean isDirty() {
        return list.dirty || text.dirty;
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
        if (mc == null || mc.player == null || mc.level == null || mc.gui == null || mc.gui.hud == null) {
            return List.of();
        }
        ClientPacketListener connection = mc.getConnection();
        PlayerTabOverlay overlay = mc.gui.hud.getTabList();
        if (connection == null || overlay == null) {
            return List.of();
        }
        if (!(overlay instanceof PlayerTabAccess access)) {
            if (!warnedMissingAccess) {
                warnedMissingAccess = true;
                runtime.diagnostics().warn("PLAYER_TAB_ACCESS_MISSING",
                    "PlayerTabOverlay is missing PlayerTabAccess bridge; player tab entries skipped");
            }
            return List.of();
        }
        List<?> sorted = access.marrow$playerInfos();
        if (sorted == null || sorted.isEmpty()) {
            return List.of();
        }
        Collection<UUID> onlineIds = connection.getOnlinePlayerIds();
        Map<PlayerInfo, UUID> ids = new IdentityHashMap<>(onlineIds.size());
        for (UUID id : onlineIds) {
            if (id == null) {
                continue;
            }
            PlayerInfo info = connection.getPlayerInfo(id);
            if (info != null) {
                ids.put(info, id);
            }
        }
        int limit = Math.min(sorted.size(), HudBridgeCodec.PLAYER_TAB_MAX_ENTRIES);
        List<HudBridgeCodec.PlayerTabEntry> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            if (!(sorted.get(i) instanceof PlayerInfo info)) {
                continue;
            }
            UUID id = ids.get(info);
            if (id == null) {
                continue;
            }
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
