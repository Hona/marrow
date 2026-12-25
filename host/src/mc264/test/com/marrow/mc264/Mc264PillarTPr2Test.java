package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WorldGenCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Unit checks for Pillar T PR 2 (staged {@code HOOK_CHUNK_DECORATE}, {@link WorldGenCodec}
 * {@code 700..706}, {@code SUB_SET_SPAWNER_ENTITY = 31}, {@code .WorldSpawn} {@code MWS1},
 * spawner entity allowlist & deadlock-free write, and malformed-payload rejection).
 */
public final class Mc264PillarTPr2Test {
    private static int checks;

    private Mc264PillarTPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarTPr2Test] FAIL: " + msg);
        }
    }

    private static boolean hasRuntimeCp() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException");
            Class.forName("org.slf4j.LoggerFactory");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    private static void testConstantsAndHooks() {
        check(WorldGenCodec.WORLDGEN_SYNC_OP_BASE == 700 && WorldGenCodec.WORLDGEN_SYNC_OP_END == 799, "range 700..799");
        check(WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTION == 700, "700");
        check(WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS == 701, "701");
        check(WorldGenCodec.SYNC_OP_CHUNK_STRUCTURE_REFS == 702, "702");
        check(WorldGenCodec.SYNC_OP_SET_WORLD_SPAWN == 703, "703");
        check(WorldGenCodec.SYNC_OP_READ_STAGED_BLOCKS == 704, "704");
        check(WorldGenCodec.SYNC_OP_STAGED_SET_LOOT_TABLE == 705, "705");
        check(WorldGenCodec.SYNC_OP_SET_SPAWNER_ENTITY == 706, "706");
        check(WorldGenCodec.isWorldGenSyncOp(700) && WorldGenCodec.isWorldGenSyncOp(706), "in range");
        check(!WorldGenCodec.isWorldGenSyncOp(699) && !WorldGenCodec.isWorldGenSyncOp(800), "out of range");
        check(PlayerOpsCodec.SUB_SET_SPAWNER_ENTITY == 31, "SUB_SET_SPAWNER_ENTITY == 31");

        check(HostCoreRuntime.EXT_HOOK_ID_WORLD_SPAWN == 17, "EXT_HOOK_ID_WORLD_SPAWN == 17");
        check(HostCoreRuntime.WORLD_SPAWN_MAGIC == 0x3153_574D, "MWS1 magic");
        check(HostCoreRuntime.WORLD_SPAWN_VERSION == 1, "MWS1 version");
        check(HostAbi.isHookWired(Long.numberOfTrailingZeros(HostAbi.HOOK_CHUNK_DECORATE)),
            "HOOK_CHUNK_DECORATE marked wired on 26.4.1");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_CHUNK_DECORATE) != 0L,
            "HOOK_CHUNK_DECORATE in server domain");

        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CHUNK_STATUS_TASKS, true), "server targets ChunkStatusTasks");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SERVER, true), "server targets MinecraftServer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER_SPAWN_FINDER, true), "server targets PlayerSpawnFinder");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER_SPAWN_FINDER, false), "client targets PlayerSpawnFinder");

        // Outside active .WorldSpawn dispatch, override helpers fail closed.
        check(HostCoreRuntime.activeWorldSpawnKind() == 0, "no active world spawn kind");
        check(!HostCoreRuntime.setActiveWorldSpawnResult(
            new HostCoreRuntime.WorldSpawnResult(0, 1, 64, 1, 0f, 0f)),
            "setActiveWorldSpawnResult fails closed outside dispatch");

        // Malformed sync/cmd payloads fail closed.
        byte[] out = new byte[16];
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTION, new byte[10], 10, out, 16) == -1,
            "write_chunk_section rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS, new byte[4], 4, out, 16) == -1,
            "sample_gen_columns rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_CHUNK_STRUCTURE_REFS, new byte[8], 8, out, 16) == -1,
            "chunk_structure_refs rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_WORLD_SPAWN, new byte[12], 12, out, 16) == -1,
            "set_world_spawn rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SPAWNER_ENTITY, new byte[12], 12, out, 16) == -1,
            "sync set_spawner_entity rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, 799, new byte[0], 0, out, 16) == -1,
            "unknown 799 returns -1");

        // read_staged_blocks outside active stage fills BLOCK_UNLOADED.
        byte[] rreq = new byte[WorldGenCodec.READ_STAGED_BLOCKS_REQ_BYTES];
        ByteBuffer.wrap(rreq).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(16, 2).putInt(20, 1).putInt(24, 1);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_READ_STAGED_BLOCKS, rreq, rreq.length, out, 16) == 8,
            "read_staged_blocks returns 8 B for 2 cells");
        check(PlayerOpsCodec.le32(out, 0) == WorldGenCodec.BLOCK_UNLOADED
            && PlayerOpsCodec.le32(out, 4) == WorldGenCodec.BLOCK_UNLOADED,
            "read_staged_blocks fills BLOCK_UNLOADED outside stage");

        // Queued spawner command rejects short / zero-len / mismatched slen.
        check(!Mc264SpawnerOps.handleSetSpawnerEntity(null, new byte[35], 0, 35), "spawner rejects short");
        check(!Mc264SpawnerOps.handleSetSpawnerEntity(null, new byte[36], 0, 36), "spawner rejects empty id");
        byte[] badSlen = new byte[40];
        PlayerOpsCodec.putLe32(badSlen, 32, 9);
        check(!Mc264SpawnerOps.handleSetSpawnerEntity(null, badSlen, 0, 40), "spawner rejects mismatched slen");
    }

    private static final class RecordingSpawner extends SpawnerBlockEntity {
        int setChangedCount;

        RecordingSpawner() {
            super(BlockPos.ZERO, Blocks.SPAWNER.defaultBlockState());
        }

        @Override
        public void setChanged() {
            setChangedCount++;
        }
    }

    private static final class RecordingChunk extends LevelChunk {
        BlockEntity be;
        int markUnsavedCount;

        RecordingChunk() {
            super(null, null);
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos, EntityCreationType type) {
            return be;
        }

        @Override
        public void markUnsaved() {
            markUnsavedCount++;
        }
    }

    private static void testRuntimeBehavior() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        // Heightmap mapping (including _WG variants).
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_WORLD_SURFACE) == Heightmap.Types.WORLD_SURFACE, "hm 0");
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_OCEAN_FLOOR) == Heightmap.Types.OCEAN_FLOOR, "hm 1");
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_MOTION_BLOCKING) == Heightmap.Types.MOTION_BLOCKING, "hm 2");
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES) == Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, "hm 3");
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_WORLD_SURFACE_WG) == Heightmap.Types.WORLD_SURFACE_WG, "hm 4");
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_OCEAN_FLOOR_WG) == Heightmap.Types.OCEAN_FLOOR_WG, "hm 5");
        check(Mc264StagedChunkGen.heightmapType(6) == null, "hm 6 null");

        // Spawner entity allowlist: valid mobs pass; player, command_block_minecart, unknown (no pig fallback!), bad ID, unsummonable fail.
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:spider") == EntityTypes.SPIDER, "allow spider");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("blaze") == EntityTypes.BLAZE, "allow bare blaze");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:witch") == EntityTypes.WITCH, "allow witch");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:player") == null, "deny player");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("player") == null, "deny bare player");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:command_block_minecart") == null, "deny command_block_minecart");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:fishing_bobber") == null, "deny unsummonable fishing_bobber");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:does_not_exist_xyz") == null, "deny unknown (no pig fallback)");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("BAD!!ID") == null, "deny bad syntax");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("") == null, "deny empty");

        // Invalid Identifier on queued command fails closed.
        byte[] bad = "BAD!!ID".getBytes(StandardCharsets.UTF_8);
        byte[] pkt = new byte[36 + bad.length];
        PlayerOpsCodec.putLe32(pkt, 32, bad.length);
        System.arraycopy(bad, 0, pkt, 36, bad.length);
        check(!Mc264SpawnerOps.handleSetSpawnerEntity(null, pkt, 0, pkt.length), "queued spawner rejects invalid id");

        // applySpawnerToChunk(notifyLevel=false) skips setChanged() and calls markUnsaved().
        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        java.lang.reflect.Field f = unsafeCls.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        java.lang.reflect.Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

        RecordingChunk chunk = (RecordingChunk) alloc.invoke(unsafe, RecordingChunk.class);
        RecordingSpawner spawner = new RecordingSpawner();
        chunk.be = spawner;
        check(Mc264SpawnerOps.applySpawnerToChunk(null, chunk, BlockPos.ZERO, EntityTypes.SPIDER, 123L, false),
            "applySpawnerToChunk(notify=false) succeeds");
        check(chunk.markUnsavedCount == 1 && spawner.setChangedCount == 0,
            "notify=false calls markUnsaved without setChanged");

        check(Mc264SpawnerOps.applySpawnerToChunk(null, chunk, BlockPos.ZERO, EntityTypes.BLAZE, 456L, true),
            "applySpawnerToChunk(notify=true) succeeds");
        check(spawner.setChangedCount == 1, "notify=true calls setChanged");

        chunk.be = new ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState());
        check(!Mc264SpawnerOps.applySpawnerToChunk(null, chunk, BlockPos.ZERO, EntityTypes.ZOMBIE, 1L, false),
            "non-spawner returns false without dirtying chunk");
        check(chunk.markUnsavedCount == 1, "non-spawner leaves markUnsavedCount unchanged");
    }

    public static void main(String[] args) throws Exception {
        testConstantsAndHooks();
        boolean rt = hasRuntimeCp();
        if (rt) {
            testRuntimeBehavior();
        }
        System.out.println("[Mc264PillarTPr2Test] PASS (" + checks + " checks, runtimeCp=" + rt + ")");
    }
}