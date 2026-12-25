package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WorldGenCodec;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.ServerLevelData;
import net.minecraft.world.phys.Vec3;

/**
 * Host hooks and sync-op handler for {@code WorldWrite.set_world_spawn} and the
 * {@code .WorldSpawn} extended hook ({@code MinecraftServer.setInitialSpawn} and
 * {@code PlayerSpawnFinder.findSpawn}).
 */
public final class Mc264WorldSpawn {
    private Mc264WorldSpawn() {}

    /**
     * Head-veto hook on {@code MinecraftServer.setInitialSpawn}. Returns {@code true} when a
     * {@code .WorldSpawn} mod supplied an explicit initial spawn via {@code WorldWrite.set_world_spawn},
     * applying {@link ServerLevelData#setSpawn} and skipping vanilla's surface scan.
     */
    public static boolean onSetInitialSpawn(
        ServerLevel level,
        ServerLevelData levelData,
        boolean bonusChest,
        boolean debugWorld
    ) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || level == null || levelData == null) return false;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isShutdown()) return false;
        MinecraftServer srv = level.getServer();
        if (srv == null || !srv.isSameThread()) return false;
        ad.ensureWorldGenMetaPublished(srv, level);
        if (!rt.isInitialized() || !rt.hasActiveExtHooks()) return false;

        ServerChunkCache cs = level.getChunkSource();
        ChunkPos origin = cs.getGenerator().getOrigin(cs.randomState());
        int candX = origin.getMinBlockX() + 8;
        int candZ = origin.getMinBlockZ() + 8;
        int candY = cs.getGenerator().getSpawnHeight(level);
        int flags = (bonusChest ? WorldGenCodec.WORLD_SPAWN_FLAG_BONUS_CHEST : 0)
            | (debugWorld ? WorldGenCodec.WORLD_SPAWN_FLAG_DEBUG_WORLD : 0);
        int dim = Mc264Adapter.dimensionId(level);
        HostCoreRuntime.WorldSpawnResult res = rt.dispatchWorldSpawn(
            WorldGenCodec.WORLD_SPAWN_INITIAL, flags, dim, candX, candY, candZ, level.getSeed());
        if (res == null) return false;

        ServerLevel target = res.dim() == dim ? level : ad.levelForDim(res.dim());
        if (target == null) return false;
        BlockPos pos = new BlockPos(res.x(), res.y(), res.z());
        if (!target.isInValidBounds(pos)) return false;
        levelData.setSpawn(LevelData.RespawnData.of(target.dimension(), pos, res.yaw(), res.pitch()));
        return true;
    }

    /**
     * Head-override hook on {@code PlayerSpawnFinder.findSpawn}. Returns a completed future with
     * {@link Vec3#atBottomCenterOf} when a {@code .WorldSpawn} mod calls
     * {@code WorldWrite.set_world_spawn}, or {@code null} to fall through to vanilla.
     */
    public static CompletableFuture<Vec3> onFindSpawn(ServerLevel level, BlockPos spawnPos) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || level == null || spawnPos == null) return null;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isShutdown() || !rt.isInitialized() || !rt.hasActiveExtHooks()) return null;
        MinecraftServer srv = level.getServer();
        if (srv == null || !srv.isSameThread()) return null;

        int dim = Mc264Adapter.dimensionId(level);
        HostCoreRuntime.WorldSpawnResult res = rt.dispatchWorldSpawn(
            WorldGenCodec.WORLD_SPAWN_FIND, 0, dim,
            spawnPos.getX(), spawnPos.getY(), spawnPos.getZ(), level.getSeed());
        if (res == null || res.dim() != dim) return null;
        BlockPos pos = new BlockPos(res.x(), res.y(), res.z());
        if (!level.isInValidBounds(pos)) return null;
        return CompletableFuture.completedFuture(Vec3.atBottomCenterOf(pos));
    }

    /** Handles {@link WorldGenCodec#SYNC_OP_SET_WORLD_SPAWN}. */
    static int syncSetWorldSpawn(
        MinecraftServer srv,
        Mc264Adapter ad,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != WorldGenCodec.SET_WORLD_SPAWN_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        out[0] = 0;
        if (srv == null || ad == null || !srv.isSameThread()) {
            return 1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        float yaw = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 16));
        float pitch = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 20));
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return 1;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) return 1;
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) return 1;

        int activeKind = HostCoreRuntime.activeWorldSpawnKind();
        if (activeKind == WorldGenCodec.WORLD_SPAWN_FIND) {
            if (dim != HostCoreRuntime.activeWorldSpawnDim()) return 1;
            out[0] = (byte) (HostCoreRuntime.setActiveWorldSpawnResult(
                new HostCoreRuntime.WorldSpawnResult(dim, x, y, z, yaw, pitch)) ? 1 : 0);
            return 1;
        }
        if (activeKind == WorldGenCodec.WORLD_SPAWN_INITIAL) {
            out[0] = (byte) (HostCoreRuntime.setActiveWorldSpawnResult(
                new HostCoreRuntime.WorldSpawnResult(dim, x, y, z, yaw, pitch)) ? 1 : 0);
            return 1;
        }
        lvl.setRespawnData(LevelData.RespawnData.of(lvl.dimension(), pos, yaw, pitch));
        out[0] = 1;
        return 1;
    }
}