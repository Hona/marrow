package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.WorldIdentity;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Server-safe Minecraft {@code 26.4.1} bridge for {@link WorldIdentity}.
 *
 * <p>Contains zero {@code net.minecraft.client.*} references so it verifies and loads cleanly on a
 * dedicated server (see {@code DedicatedServerTest}). Client packet hooks live in
 * {@link Mc264WorldIdentityClient}.
 */
public final class Mc264WorldIdentity {
    private final WorldIdentity.Tracker tracker = new WorldIdentity.Tracker();

    /** Creates an empty identity bridge. */
    public Mc264WorldIdentity() {}

    /** Returns the underlying thread-safe {@link WorldIdentity.Tracker}. */
    public WorldIdentity.Tracker tracker() {
        return tracker;
    }

    /** Maps a {@link Level}'s dimension key to Marrow's compact integer dimension ID. */
    public static int dimensionId(Level level) {
        if (level == null) {
            return 0;
        }
        return dimensionId(level.dimension());
    }

    /** Maps a {@link ResourceKey} for a {@link Level} to Marrow's compact integer dimension ID. */
    public static int dimensionId(ResourceKey<Level> key) {
        if (key == null || Level.OVERWORLD.equals(key)) {
            return 0;
        }
        if (Level.NETHER.equals(key)) {
            return -1;
        }
        if (Level.END.equals(key)) {
            return 1;
        }
        return WorldIdentity.guardCustomDimensionId(key.identifier().toString().hashCode());
    }

    /** Extracts the canonical {@code ns:path} string for a dimension {@link ResourceKey}, or {@code ""}. */
    static String dimKeyName(ResourceKey<Level> key) {
        if (key == null || key.identifier() == null) {
            return "";
        }
        return key.identifier().toString();
    }

    /** Extracts the canonical {@code ns:path} string for a {@link DimensionType} holder, or {@code ""}. */
    static String dimTypeName(Holder<DimensionType> holder) {
        if (holder == null) {
            return "";
        }
        return holder.unwrapKey()
            .map(k -> k.identifier() != null ? k.identifier().toString() : "")
            .orElse("");
    }

    /** Converts a collection of dimension {@link ResourceKey}s into canonical {@code ns:path} strings. */
    static List<String> dimKeyNames(Collection<ResourceKey<Level>> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        ArrayList<String> out = new ArrayList<>(keys.size());
        for (ResourceKey<Level> k : keys) {
            String s = dimKeyName(k);
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    /**
     * Loads or mints {@code <worldDir>/.marrow/world_id} for an integrated or dedicated server and
     * publishes {@code MWM1} dimension names and {@code WorldIdentity} into {@code runtime}.
     */
    public void onServerLoadLevel(MinecraftServer srv, HostCoreRuntime runtime) {
        if (srv == null || runtime == null) {
            return;
        }
        Path worldDir = srv.getWorldPath(LevelResource.ROOT);
        UUID uuid = WorldIdentity.loadOrCreateLocalId(worldDir, runtime.diagnostics());
        ServerLevel overworld = srv.overworld();
        String activeKey = overworld != null ? dimKeyName(overworld.dimension()) : WorldIdentity.DIM_OVERWORLD;
        String activeType = overworld != null ? dimTypeName(overworld.dimensionTypeRegistration()) : "";
        boolean isFlat = overworld != null && overworld.isFlat();
        boolean hardcore = srv.isHardcore();
        List<String> allKeys = dimKeyNames(srv.levelKeys());
        tracker.onLocalServerLoad(uuid, activeKey, activeType, allKeys, isFlat, hardcore);
        tracker.flush(runtime);
    }

    /**
     * Sends the optional 24-byte {@code marrow:world_id} ({@code MWI1}) S2C packet to a joining
     * remote or LAN player right after {@code MHS1}. Skips the local integrated-server owner.
     */
    public void sendWorldIdOnJoin(MinecraftServer srv, ServerPlayer player, HostCoreRuntime runtime) {
        if (player == null || player.connection == null) {
            return;
        }
        MinecraftServer effective = srv != null ? srv : player.level().getServer();
        if (effective != null && !effective.isDedicatedServer()
            && effective.isSingleplayerOwner(player.nameAndId())) {
            return;
        }
        UUID uuid = tracker.localServerUuid();
        if (uuid == null && effective != null) {
            uuid = WorldIdentity.loadOrCreateLocalId(
                effective.getWorldPath(LevelResource.ROOT),
                runtime != null ? runtime.diagnostics() : null
            );
        }
        byte[] frame = WorldIdentity.encodeMwi1(uuid, 0);
        if (frame == null) {
            return;
        }
        player.connection.send(new ClientboundCustomPayloadPacket(
            new MarrowPayload(MarrowPayload.typeFor(WorldIdentity.CHANNEL), frame)
        ));
    }

    /** Forces the active identity and dimension names back into {@code runtime}'s {@code MWM1} ring. */
    public void republish(HostCoreRuntime runtime) {
        tracker.markDirty();
        tracker.flush(runtime);
    }

    /** Flushes any pending update or republishes after {@link HostCoreRuntime#clearWorldMetaMirror()}. */
    public void flushIfDirty(HostCoreRuntime runtime) {
        tracker.flush(runtime);
    }

    /** Advances the 40-tick remote handshake timer and flushes pending updates before chunk ingest/tick. */
    public void onClientTick(HostCoreRuntime runtime) {
        tracker.tickClientHandshake();
        tracker.flush(runtime);
    }

    /** Clears client-side identity on disconnect (preserving integrated-server state until stop). */
    public void onClientDisconnect(HostCoreRuntime runtime, boolean hasLocalServer) {
        if (hasLocalServer) {
            tracker.clearClientRefsOnly();
        } else {
            tracker.clearAndPublish(runtime);
        }
    }

    /** Clears identity on server stop or adapter uninstall and publishes a zeroed record if allocated. */
    public void clear(HostCoreRuntime runtime) {
        tracker.clearAndPublish(runtime);
    }
}