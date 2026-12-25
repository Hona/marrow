package com.marrow.mc264;

import com.marrow.hostcore.ChunkIngestQueue;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WorldGenCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Least-privilege {@code WorldWrite.set_spawner_entity} handler (no {@code .Admin} required,
 * no arbitrary NBT accepted). Safe during both {@code HOOK_CHUNK_DECORATE} (worker-thread
 * {@code ProtoChunk}) and {@code HOOK_CHUNK_GEN} (promoting {@code LevelChunk}).
 */
final class Mc264SpawnerOps {
    private static final int MAX_DEFERRED_SPAWNERS = 4096;

    private record DeferredSpawner(int x, int y, int z, EntityType<?> type, long seed) {}

    private static final Map<ChunkIngestQueue.ColumnKey, ArrayDeque<DeferredSpawner>> DEFERRED = new HashMap<>();
    private static int deferredCount;

    private Mc264SpawnerOps() {}

    /**
     * Resolves {@code raw} to a registered, summonable, non-privileged {@link EntityType},
     * or returns {@code null} if invalid, unknown, unsummonable, {@code player}, or
     * {@code command_block_minecart}. Uses {@code getOptional} so {@code DefaultedRegistry}
     * never silently falls back to {@code minecraft:pig}.
     */
    static EntityType<?> resolveAllowedSpawnerEntity(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > WorldGenCodec.SPAWNER_ENTITY_ID_MAX_BYTES) {
            return null;
        }
        Identifier id = Identifier.tryParse(raw);
        if (id == null) {
            return null;
        }
        Optional<EntityType<?>> opt = BuiltInRegistries.ENTITY_TYPE.getOptional(id);
        if (opt.isEmpty()) {
            return null;
        }
        EntityType<?> type = opt.get();
        if (type == EntityTypes.PLAYER || type == EntityTypes.COMMAND_BLOCK_MINECART || !type.canSummon()) {
            return null;
        }
        return type;
    }

    /** Handles queued {@link PlayerOpsCodec#SUB_SET_SPAWNER_ENTITY} (server thread). */
    static boolean handleSetSpawnerEntity(Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (payload == null || offset < 0
            || length < WorldGenCodec.SET_SPAWNER_ENTITY_CMD_HDR_BYTES
            || offset > payload.length - length) {
            return false;
        }
        int dim = PlayerOpsCodec.le32(payload, offset + 8);
        int x = PlayerOpsCodec.le32(payload, offset + 12);
        int y = PlayerOpsCodec.le32(payload, offset + 16);
        int z = PlayerOpsCodec.le32(payload, offset + 20);
        long seed = PlayerOpsCodec.le64(payload, offset + 24);
        int slen = PlayerOpsCodec.le32(payload, offset + 32);
        if (slen <= 0 || slen > WorldGenCodec.SPAWNER_ENTITY_ID_MAX_BYTES
            || WorldGenCodec.SET_SPAWNER_ENTITY_CMD_HDR_BYTES + slen != length) {
            return false;
        }
        String raw = new String(payload, offset + 36, slen, StandardCharsets.UTF_8);
        if (Identifier.tryParse(raw) == null || adapter == null) {
            return false;
        }
        EntityType<?> type = resolveAllowedSpawnerEntity(raw);
        if (type == null) {
            adapter.runtime().diagnostics().warn(
                "SPAWNER_ENTITY_DENIED",
                "Rejected set_spawner_entity for unknown, unsummonable, or denied entity type '" + raw + "'");
            return true;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            return false;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) {
            return false;
        }
        int cx = x >> 4;
        int cz = z >> 4;
        LevelChunk target = adapter.activeChunkGenTarget();
        if (target != null) {
            if (lvl == target.getLevel()) {
                ChunkPos tp = target.getPos();
                if (cx == tp.x() && cz == tp.z()) {
                    applySpawnerToChunk(lvl, target, pos, type, seed, false);
                    return true;
                }
            }
            LevelChunk loaded = lvl.getChunkSource().getChunkNow(cx, cz);
            if (loaded != null && !loaded.isEmpty()) {
                applySpawnerToChunk(lvl, loaded, pos, type, seed, false);
                return true;
            }
            enqueueDeferred(Mc264Adapter.dimensionId(lvl), cx, cz, new DeferredSpawner(x, y, z, type, seed));
            adapter.markDeferredChunkGenTracked();
            return true;
        }
        LevelChunk loaded = lvl.getChunkSource().getChunkNow(cx, cz);
        if (loaded == null || loaded.isEmpty()) {
            // Chunk unloaded before queued command drained; treat as consumed.
            return true;
        }
        applySpawnerToChunk(lvl, loaded, pos, type, seed, true);
        return true;
    }

    /** Handles synchronous {@link WorldGenCodec#SYNC_OP_SET_SPAWNER_ENTITY} inside {@code HOOK_CHUNK_DECORATE}. */
    static int syncSetSpawnerEntity(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1) return -1;
        out[0] = 0;
        if (adapter == null || in == null || inLen < WorldGenCodec.SET_SPAWNER_ENTITY_CMD_HDR_BYTES) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 8);
        int x = PlayerOpsCodec.le32(in, 12);
        int y = PlayerOpsCodec.le32(in, 16);
        int z = PlayerOpsCodec.le32(in, 20);
        long seed = PlayerOpsCodec.le64(in, 24);
        int slen = PlayerOpsCodec.le32(in, 32);
        if (slen <= 0 || slen > WorldGenCodec.SPAWNER_ENTITY_ID_MAX_BYTES
            || WorldGenCodec.SET_SPAWNER_ENTITY_CMD_HDR_BYTES + slen != inLen) {
            return -1;
        }
        String raw = new String(in, 36, slen, StandardCharsets.UTF_8);
        EntityType<?> type = resolveAllowedSpawnerEntity(raw);
        if (type == null) {
            return 1;
        }
        ServerLevel lvl = Mc264StagedChunkGen.resolveLevel(adapter, dim);
        if (lvl == null) return 1;
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) return 1;
        ChunkAccess chunk = Mc264StagedChunkGen.resolveWritableChunk(adapter, lvl, x >> 4, z >> 4);
        if (chunk == null) return 1;
        out[0] = (byte) (applySpawnerToChunk(lvl, chunk, pos, type, seed, false) ? 1 : 0);
        return 1;
    }

    /**
     * Applies {@code type} to a {@link SpawnerBlockEntity} in {@code chunk}.
     * When {@code notifyLevel} is {@code false}, calls {@code BaseSpawner.setEntityId(type, null, rng, pos)}
     * directly (avoiding {@code SpawnerBlockEntity.setEntityId}'s {@code setChanged()} and
     * {@code SpawnerBlockEntity$1.setNextSpawnData}'s {@code level.getBlockState}/{@code sendBlockUpdated})
     * and marks {@code chunk} unsaved so chunk generation never deadlocks.
     */
    static boolean applySpawnerToChunk(
        ServerLevel lvl,
        ChunkAccess chunk,
        BlockPos pos,
        EntityType<?> type,
        long seed,
        boolean notifyLevel
    ) {
        BlockEntity be = Mc264StagedChunkGen.getOrCreateBlockEntity(chunk, pos);
        if (!(be instanceof SpawnerBlockEntity spawner)) {
            return false;
        }
        RandomSource rng = seed != 0L ? RandomSource.create(seed) : RandomSource.create();
        if (notifyLevel) {
            spawner.setEntityId(type, rng);
            if (lvl != null) {
                BlockState state = chunk.getBlockState(pos);
                lvl.sendBlockUpdated(pos, state, state, Block.UPDATE_ALL);
            }
        } else {
            spawner.getSpawner().setEntityId(type, null, rng, pos);
            chunk.markUnsaved();
            if (lvl != null && chunk instanceof LevelChunk && lvl.getServer() != null && lvl.getServer().isSameThread()) {
                Mc264Adapter.onBlockEntityChanged(lvl, pos, be.getBlockState());
            }
        }
        return true;
    }

    private static void enqueueDeferred(int dim, int cx, int cz, DeferredSpawner entry) {
        if (deferredCount >= MAX_DEFERRED_SPAWNERS) return;
        ChunkIngestQueue.ColumnKey ck = new ChunkIngestQueue.ColumnKey(dim, cx, cz);
        DEFERRED.computeIfAbsent(ck, k -> new ArrayDeque<>()).addLast(entry);
        deferredCount++;
    }

    static boolean hasDeferredSpawners() {
        return deferredCount > 0;
    }

    static void flushDeferredSpawnersForChunk(ServerLevel sl, LevelChunk chunk) {
        if (deferredCount == 0 || sl == null || chunk == null || chunk.isEmpty()) return;
        ChunkPos cp = chunk.getPos();
        ChunkIngestQueue.ColumnKey ck = new ChunkIngestQueue.ColumnKey(Mc264Adapter.dimensionId(sl), cp.x(), cp.z());
        ArrayDeque<DeferredSpawner> q = DEFERRED.remove(ck);
        if (q == null) return;
        deferredCount -= q.size();
        while (!q.isEmpty()) {
            DeferredSpawner d = q.pollFirst();
            applySpawnerToChunk(sl, chunk, new BlockPos(d.x(), d.y(), d.z()), d.type(), d.seed(), false);
        }
    }

    static void drainDeferredSpawners(Mc264Adapter adapter) {
        if (deferredCount == 0 || DEFERRED.isEmpty() || adapter == null) return;
        ArrayList<ChunkIngestQueue.ColumnKey> keys = new ArrayList<>(DEFERRED.keySet());
        for (ChunkIngestQueue.ColumnKey ck : keys) {
            ServerLevel lvl = adapter.levelForDim(ck.dim());
            if (lvl == null) continue;
            LevelChunk chunk = lvl.getChunkSource().getChunkNow(ck.cx(), ck.cz());
            if (chunk == null || chunk.isEmpty()) continue;
            flushDeferredSpawnersForChunk(lvl, chunk);
        }
    }

    static void resetDeferredSpawners() {
        DEFERRED.clear();
        deferredCount = 0;
    }
}