package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WorldGenCodec;
import com.marrow.hostcore.Xxh64;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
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
        check(WorldGenCodec.SYNC_OP_SET_BIOME == 707, "707");
        check(WorldGenCodec.SYNC_OP_STRUCTURES_AT == 709, "709");
        check(WorldGenCodec.STRUCTURES_AT_MAX == 64, "STRUCTURES_AT_MAX == 64");
        check(WorldGenCodec.STRUCTURES_AT_REQ_BYTES == 24, "STRUCTURES_AT_REQ_BYTES == 24");
        check(WorldGenCodec.STRUCTURE_AT_BYTES == 32, "STRUCTURE_AT_BYTES == 32");
        check(WorldGenCodec.STRUCTURES_AT_FLAG_PIECES == 1, "STRUCTURES_AT_FLAG_PIECES == 1");
        check(WorldGenCodec.STRUCTURES_AT_FLAGS_MASK == 1, "STRUCTURES_AT_FLAGS_MASK == 1");
        check(WorldGenCodec.isWorldGenSyncOp(709), "709 in range");
        check(WorldGenCodec.SET_BIOME_REQ_BYTES == 24, "SET_BIOME_REQ_BYTES == 24");
        check(WorldGenCodec.SET_BIOME_RESP_BYTES == 5, "SET_BIOME_RESP_BYTES == 5");
        check(WorldGenCodec.isWorldGenSyncOp(700) && WorldGenCodec.isWorldGenSyncOp(707), "in range");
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
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, null, 24, out, 16) == -1,
            "set_biome rejects null req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, new byte[23], 23, out, 16) == -1,
            "set_biome rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, new byte[25], 25, out, 16) == -1,
            "set_biome rejects long req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, new byte[24], 24, null, 5) == -1,
            "set_biome rejects null out");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, new byte[24], 24, out, 4) == -1,
            "set_biome rejects short out");
        out[0] = 9;
        PlayerOpsCodec.putLe32(out, 1, 123);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, new byte[24], 24, out, 5) == 5
            && out[0] == 0 && PlayerOpsCodec.le32(out, 1) == 0,
            "set_biome with null server/adapter fails closed with 5-byte zero reply");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, null, 24, out, 16) == -1,
            "structures_at rejects null req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[23], 23, out, 16) == -1,
            "structures_at rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[25], 25, out, 16) == -1,
            "structures_at rejects long req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[12], 24, out, 16) == -1,
            "structures_at rejects backing array shorter than inLen");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[24], 24, null, 4) == -1,
            "structures_at rejects null out");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[24], 24, out, 3) == -1,
            "structures_at rejects short outCap");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[24], 24, new byte[3], 4) == -1,
            "structures_at rejects short out array");
        byte[] badFlagsReq = structuresAtReq(0, 0, 64, 0, 2, 8);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, badFlagsReq, 24, out, 16) == -1,
            "structures_at rejects unknown flags bit");
        PlayerOpsCodec.putLe32(out, 0, 99);
        byte[] okStructReq = structuresAtReq(0, 0, 64, 0, WorldGenCodec.STRUCTURES_AT_FLAG_PIECES, 8);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, okStructReq, 24, out, 16) == 4
            && PlayerOpsCodec.le32(out, 0) == 0,
            "structures_at with null server/adapter fails closed with 4-byte zero count");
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

        // #1026: set_sign_text constants and malformed-payload rejection.
        check(WorldGenCodec.SYNC_OP_SET_SIGN_TEXT == 708, "708");
        check(WorldGenCodec.SET_SIGN_TEXT_CMD_HDR_BYTES == 36, "SET_SIGN_TEXT_CMD_HDR_BYTES == 36");
        check(WorldGenCodec.isWorldGenSyncOp(708), "708 in range");
        check(PlayerOpsCodec.SUB_SET_SIGN_TEXT == 32, "SUB_SET_SIGN_TEXT == 32");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, null, 36, out, 16) == -1,
            "sync set_sign_text rejects null req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, new byte[35], 35, out, 16) == -1,
            "sync set_sign_text rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, new byte[36], 36, null, 1) == -1,
            "sync set_sign_text rejects null out");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, new byte[36], 36, out, 0) == -1,
            "sync set_sign_text rejects zero outCap");
        byte[] badSign = new byte[36];
        badSign[24] = 2;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, badSign, 36, out, 16) == -1,
            "sync set_sign_text rejects front=2");
        check(!Mc264SignOps.handleSetSignText(null, badSign, 0, 36), "queued set_sign_text rejects front=2");
        badSign[24] = 1;
        badSign[25] = 1;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, badSign, 36, out, 16) == -1,
            "sync set_sign_text rejects non-zero pad");
        badSign[25] = 0;
        PlayerOpsCodec.putLe32(badSign, 32, 4);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, badSign, 36, out, 16) == -1,
            "sync set_sign_text rejects mismatched slen");
        byte[] overSign = new byte[36 + 513];
        PlayerOpsCodec.putLe32(overSign, 32, 513);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, overSign, overSign.length, out, 16) == -1,
            "sync set_sign_text rejects slen=513");
        check(!Mc264SignOps.handleSetSignText(null, overSign, 0, overSign.length), "queued set_sign_text rejects slen=513");
        out[0] = 9;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, new byte[36], 36, out, 1) == 1
            && out[0] == WorldGenCodec.SET_SIGN_TEXT_REJECTED,
            "sync set_sign_text with null server/adapter returns REJECTED");
        byte[] badLine = new byte[36];
        PlayerOpsCodec.putLe32(badLine, 28, 4);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, badLine, 36, out, 1) == 1
            && out[0] == WorldGenCodec.SET_SIGN_TEXT_REJECTED,
            "sync set_sign_text rejects line=4");
        check(!Mc264SignOps.handleSetSignText(null, badLine, 0, 36), "queued set_sign_text rejects line=4");
        byte[] badUtf8Sign = new byte[38];
        PlayerOpsCodec.putLe32(badUtf8Sign, 32, 2);
        badUtf8Sign[36] = (byte) 0xC3;
        badUtf8Sign[37] = 0x28;
        check(!Mc264SignOps.handleSetSignText(null, badUtf8Sign, 0, 38), "queued set_sign_text rejects bad UTF-8");
        badUtf8Sign[36] = (byte) 0xC2;
        badUtf8Sign[37] = (byte) 0xA7;
        check(!Mc264SignOps.handleSetSignText(null, badUtf8Sign, 0, 38), "queued set_sign_text rejects section sign");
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

    private static ClassModel readClassModel(String resource) throws IOException {
        try (InputStream is = Mc264PillarTPr2Test.class.getClassLoader().getResourceAsStream(resource)) {
            check(is != null, "class resource present: " + resource);
            return ClassFile.of().parse(is.readAllBytes());
        }
    }

    private static void testSetBiomeBytecodeInvariants() throws IOException {
        ClassModel scg = readClassModel("com/marrow/mc264/Mc264StagedChunkGen.class");
        boolean sawSyncGetChunkNow = false;
        boolean sawSyncActiveTarget = false;
        boolean sawFlushGetChunkNow = false;
        boolean sawFlushResend = false;
        for (MethodModel mm : scg.methods()) {
            String mn = mm.methodName().stringValue();
            if (!mn.equals("syncSetBiome") && !mn.equals("flushPendingBiomeResends")
                && !mn.equals("setSectionBiome") && !mn.equals("resolveBiomeByHash")) {
                continue;
            }
            var codeOpt = mm.code();
            if (codeOpt.isEmpty()) continue;
            for (CodeElement ce : codeOpt.get()) {
                if (ce instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    check(!owner.startsWith("java/lang/reflect/"),
                        "i997: no reflection in " + mn + " (" + owner + "." + name + ")");
                    check(!name.equals("getChunk") && !name.equals("getChunkAt"),
                        "i997: no synchronous chunk load in " + mn + " (" + owner + "." + name + ")");
                    if (mn.equals("syncSetBiome")) {
                        if (name.equals("getChunkNow")) sawSyncGetChunkNow = true;
                        if (owner.equals("com/marrow/mc264/Mc264Adapter") && name.equals("activeChunkGenTarget")) {
                            sawSyncActiveTarget = true;
                        }
                    } else if (mn.equals("flushPendingBiomeResends")) {
                        if (name.equals("getChunkNow")) sawFlushGetChunkNow = true;
                        if (name.equals("resendBiomesForChunks")) sawFlushResend = true;
                    }
                }
            }
        }
        check(sawSyncGetChunkNow && sawSyncActiveTarget,
            "i997: syncSetBiome uses activeChunkGenTarget and getChunkNow");
        check(sawFlushGetChunkNow && sawFlushResend,
            "i997: flushPendingBiomeResends uses getChunkNow and resendBiomesForChunks");

        ClassModel ad = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        boolean sawTickFlush = false;
        for (MethodModel mm : ad.methods()) {
            if (!mm.methodName().stringValue().equals("onServerTick") || mm.code().isEmpty()) continue;
            for (CodeElement ce : mm.code().get()) {
                if (ce instanceof InvokeInstruction inv
                    && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264StagedChunkGen")
                    && inv.name().stringValue().equals("flushPendingBiomeResends")) {
                    sawTickFlush = true;
                }
            }
        }
        check(sawTickFlush, "i997: Mc264Adapter.onServerTick calls flushPendingBiomeResends");
    }

    private static byte[] setBiomeReq(int dim, int x, int y, int z, long biomeHash) {
        byte[] req = new byte[WorldGenCodec.SET_BIOME_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, dim);
        PlayerOpsCodec.putLe32(req, 4, x);
        PlayerOpsCodec.putLe32(req, 8, y);
        PlayerOpsCodec.putLe32(req, 12, z);
        PlayerOpsCodec.putLe64(req, 16, biomeHash);
        return req;
    }

    /** Isolated nested class so compile-only CP runs never eagerly verify full MC server classes. */
    private static final class SetBiomeRuntime {
        private static final class StubChunkMap extends net.minecraft.server.level.ChunkMap {
            List<List<net.minecraft.world.level.chunk.ChunkAccess>> batches;

            StubChunkMap() {
                super(null, null, null, null, null, null, null, null, null, null, 0, false);
            }

            @Override
            public void resendBiomesForChunks(List<net.minecraft.world.level.chunk.ChunkAccess> chunks) {
                batches.add(new ArrayList<>(chunks));
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("i997: unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubServerLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            StubChunkCache cache;
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf;
            net.minecraft.core.RegistryAccess regAccess;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            int minY;
            int height;

            StubServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public net.minecraft.server.MinecraftServer getServer() {
                return srv;
            }

            @Override
            public net.minecraft.server.level.ServerChunkCache getChunkSource() {
                return cache;
            }

            @Override
            public net.minecraft.world.level.chunk.PalettedContainerFactory palettedContainerFactory() {
                return pcf;
            }

            @Override
            public net.minecraft.core.RegistryAccess registryAccess() {
                return regAccess;
            }

            @Override
            public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() {
                return dimKey;
            }

            @Override
            public int getMinY() {
                return minY;
            }

            @Override
            public int getHeight() {
                return height;
            }

            @Override
            public LevelChunk getChunkAt(BlockPos pos) {
                throw new AssertionError("i997: unexpected getChunkAt(" + pos + ")");
            }
        }

        private static final class CountingLevelChunk extends LevelChunk {
            int unsavedCalls;

            CountingLevelChunk(
                net.minecraft.server.level.ServerLevel lvl,
                net.minecraft.world.level.chunk.ProtoChunk proto
            ) {
                super(lvl, proto, null);
            }

            @Override
            public void markUnsaved() {
                unsavedCalls++;
                super.markUnsaved();
            }
        }

        private static final class EmptyStubChunk extends LevelChunk {
            EmptyStubChunk(net.minecraft.world.level.Level lvl, net.minecraft.world.level.ChunkPos pos) {
                super(lvl, pos);
            }

            @Override
            public boolean isEmpty() {
                return true;
            }
        }

        private static final class ReadOnlyBiomeWrapper<T>
            implements net.minecraft.world.level.chunk.PalettedContainerRO<T> {
            private final net.minecraft.world.level.chunk.PalettedContainerRO<T> delegate;

            ReadOnlyBiomeWrapper(net.minecraft.world.level.chunk.PalettedContainerRO<T> delegate) {
                this.delegate = delegate;
            }

            @Override public T get(int x, int y, int z) { return delegate.get(x, y, z); }
            @Override public void getAll(Consumer<T> c) { delegate.getAll(c); }
            @Override public void write(net.minecraft.network.FriendlyByteBuf buf) { delegate.write(buf); }
            @Override public int getSerializedSize() { return delegate.getSerializedSize(); }
            @Override public int bitsPerEntry() { return delegate.bitsPerEntry(); }
            @Override public boolean maybeHas(Predicate<T> p) { return delegate.maybeHas(p); }
            @Override public void forEachInPalette(Consumer<T> c) { delegate.forEachInPalette(c); }
            @Override public void count(net.minecraft.world.level.chunk.PalettedContainer.CountConsumer<T> c) {
                delegate.count(c);
            }
            @Override public net.minecraft.world.level.chunk.PalettedContainer<T> copy() { return delegate.copy(); }
            @Override public net.minecraft.world.level.chunk.PalettedContainer<T> recreate() {
                return delegate.recreate();
            }
            @Override public net.minecraft.world.level.chunk.PalettedContainer<T> recreate(T v, int bits) {
                return delegate.recreate(v, bits);
            }
            @Override public PackedData<T> pack(net.minecraft.world.level.chunk.Strategy<T> s) {
                return delegate.pack(s);
            }
        }

        private static CountingLevelChunk newChunk(
            StubServerLevel lvl,
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf,
            int cx,
            int cz,
            net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> fill
        ) {
            var cp = new net.minecraft.world.level.ChunkPos(cx, cz);
            var proto = new net.minecraft.world.level.chunk.ProtoChunk(
                cp, net.minecraft.world.level.chunk.UpgradeData.EMPTY, lvl, pcf, null);
            proto.fillBiomes((bx, by, bz) -> fill);
            CountingLevelChunk lc = new CountingLevelChunk(lvl, proto);
            lc.unsavedCalls = 0;
            return lc;
        }

        private static int callSetBiome(
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter ad,
            int dim, int x, int y, int z, long hash,
            byte[] out
        ) {
            byte[] req = setBiomeReq(dim, x, y, z, hash);
            return Mc264StagedChunkGen.handleSyncCall(
                srv, ad, WorldGenCodec.SYNC_OP_SET_BIOME, req, req.length, out, out.length);
        }

        private static void deleteRecursive(Path root) {
            if (root == null || !Files.exists(root)) return;
            try (Stream<Path> walk = Files.walk(root)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            } catch (IOException ignored) {}
        }

        static void run() throws Exception {
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var biomeLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var biomeReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
            var plains = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.PLAINS,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            var forest = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.FOREST,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.FOREST).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            var desert = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.DESERT,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.DESERT).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            var customKey = net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.BIOME,
                net.minecraft.resources.Identifier.fromNamespaceAndPath("mymod", "crystal_grove"));
            var custom = biomeReg.register(
                customKey,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.SNOWY_PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            biomeReg.freeze();

            // Confirm 26.4.1 stores biomes at 16x16x16 per-block resolution.
            var pcf = net.minecraft.world.level.chunk.PalettedContainerFactory.create(biomeReg);
            check(pcf.biomeStrategy().countPerAxis() == 16 && pcf.biomeStrategy().entryCount() == 4096,
                "i997: 26.4.1 biomeStrategy is 16x16x16 (4096 entries)");
            check(pcf.noiseBiomeStrategy().countPerAxis() == 4 && pcf.noiseBiomeStrategy().entryCount() == 64,
                "i997: 26.4.1 noiseBiomeStrategy is 4x4x4 (64 entries)");

            var regAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of(biomeReg));
            long plainsH = Xxh64.hash("minecraft:plains");
            long forestH = Xxh64.hash("minecraft:forest");
            long desertH = Xxh64.hash("minecraft:desert");
            long customH = Xxh64.hash("mymod:crystal_grove");
            long unknownH = Xxh64.hash("minecraft:does_not_exist_xyz");

            Path tmp = Files.createTempDirectory("marrow-mc264-i997-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field targetField = Mc264Adapter.class.getDeclaredField("activeChunkGenTarget");
            targetField.setAccessible(true);
            Field notifyField = Mc264Adapter.class.getDeclaredField("activeChunkGenNotifyClients");
            notifyField.setAccessible(true);
            Field chunkMapField = net.minecraft.server.level.ServerChunkCache.class.getDeclaredField("chunkMap");
            chunkMapField.setAccessible(true);
            Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
            threadField.setAccessible(true);
            Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
            levelsField.setAccessible(true);

            try {
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                Field uf = unsafeCls.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

                var server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                threadField.set(server, Thread.currentThread());

                StubChunkMap owMap = (StubChunkMap) alloc.invoke(unsafe, StubChunkMap.class);
                owMap.batches = new ArrayList<>();
                StubChunkCache owCache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
                owCache.loaded = new HashMap<>();
                chunkMapField.set(owCache, owMap);
                StubServerLevel overworld = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
                overworld.srv = server;
                overworld.cache = owCache;
                overworld.pcf = pcf;
                overworld.regAccess = regAccess;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;
                overworld.minY = -64;
                overworld.height = 384;

                StubChunkMap neMap = (StubChunkMap) alloc.invoke(unsafe, StubChunkMap.class);
                neMap.batches = new ArrayList<>();
                StubChunkCache neCache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
                neCache.loaded = new HashMap<>();
                chunkMapField.set(neCache, neMap);
                StubServerLevel nether = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
                nether.srv = server;
                nether.cache = neCache;
                nether.pcf = pcf;
                nether.regAccess = regAccess;
                nether.dimKey = net.minecraft.world.level.Level.NETHER;
                nether.minY = 0;
                nether.height = 256;

                Map<Object, Object> levels = new LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
                levels.put(net.minecraft.world.level.Level.NETHER, nether);
                levelsField.set(server, levels);
                serverField.set(adapter, server);
                Mc264StagedChunkGen.reset();

                CountingLevelChunk negChunk = newChunk(overworld, pcf, -3, -1, plains);
                CountingLevelChunk zeroChunk = newChunk(overworld, pcf, 0, 0, plains);
                CountingLevelChunk neChunk = newChunk(nether, pcf, 0, 0, forest);
                owCache.loaded.put(negChunk.getPos().pack(), negChunk);
                owCache.loaded.put(zeroChunk.getPos().pack(), zeroChunk);
                owCache.loaded.put(net.minecraft.world.level.ChunkPos.pack(5, 5),
                    new EmptyStubChunk(overworld, new net.minecraft.world.level.ChunkPos(5, 5)));
                neCache.loaded.put(neChunk.getPos().pack(), neChunk);

                byte[] out = new byte[5];

                // 1. Fail-closed paths (no mutation, no plains fallback, no unsaved, no pending resend).
                check(callSetBiome(server, adapter, 0, -33, 64, -1, 0L, out) == 5 && out[0] == 0, "zero hash rejected");
                check(callSetBiome(server, adapter, -1, 0, 64, 0, unknownH, out) == 5 && out[0] == 0, "unknown hash rejected");
                check(neChunk.getBiome(0, 64, 0).is(forest.key()), "unknown hash does not fall back to plains");
                check(callSetBiome(server, adapter, 0, 16, 64, 0, desertH, out) == 5 && out[0] == 0, "unloaded chunk rejected");
                check(callSetBiome(server, adapter, 0, 80, 64, 80, desertH, out) == 5 && out[0] == 0, "empty chunk rejected");
                check(callSetBiome(server, adapter, 99, 0, 64, 0, desertH, out) == 5 && out[0] == 0, "unknown dim rejected");
                check(callSetBiome(server, adapter, 0, 0, -65, 0, desertH, out) == 5 && out[0] == 0, "ow y=-65 rejected");
                check(callSetBiome(server, adapter, 0, 0, 320, 0, desertH, out) == 5 && out[0] == 0, "ow y=320 rejected");
                check(callSetBiome(server, adapter, -1, 0, -1, 0, desertH, out) == 5 && out[0] == 0, "nether y=-1 rejected");
                check(callSetBiome(server, adapter, -1, 0, 256, 0, desertH, out) == 5 && out[0] == 0, "nether y=256 rejected");
                check(callSetBiome(server, adapter, 0, -30_000_001, 64, 0, desertH, out) == 5 && out[0] == 0, "x < -MAX rejected");
                check(callSetBiome(server, adapter, 0, 30_000_000, 64, 0, desertH, out) == 5 && out[0] == 0, "x >= MAX rejected");
                check(callSetBiome(server, adapter, 0, 0, 64, -30_000_001, desertH, out) == 5 && out[0] == 0, "z < -MAX rejected");
                check(callSetBiome(server, adapter, 0, 0, 64, 30_000_000, desertH, out) == 5 && out[0] == 0, "z >= MAX rejected");
                check(callSetBiome(server, adapter, 0, Integer.MIN_VALUE, 64, Integer.MAX_VALUE, desertH, out) == 5 && out[0] == 0,
                    "int extremes rejected");

                // Off-server-thread caller fails closed.
                threadField.set(server, new Thread("not-server"));
                check(callSetBiome(server, adapter, 0, 0, 64, 0, desertH, out) == 5 && out[0] == 0, "off-thread rejected");
                threadField.set(server, Thread.currentThread());

                check(negChunk.unsavedCalls == 0 && zeroChunk.unsavedCalls == 0 && neChunk.unsavedCalls == 0,
                    "failed calls do not markUnsaved");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 0, "failed calls do not enqueue resend");

                // 2. Per-block 16x16x16 write at negative coords (-33, 64, -1) leaves neighbors untouched.
                check(callSetBiome(server, adapter, 0, -33, 64, -1, desertH, out) == 5
                    && out[0] == 1 && PlayerOpsCodec.le32(out, 1) == biomeReg.getId(desert.value()),
                    "set_biome desert succeeds with raw ID");
                check(negChunk.getBiome(-33, 64, -1).is(desert.key()), "target block is desert");
                check(negChunk.getBiome(-34, 64, -1).is(plains.key()), "x-1 neighbor stays plains");
                check(negChunk.getBiome(-33, 65, -1).is(plains.key()), "y+1 neighbor stays plains");
                check(negChunk.getBiome(-33, 64, -2).is(plains.key()), "z-1 neighbor stays plains");
                check(negChunk.getBiome(-36, 64, -4).is(plains.key()), "quart origin stays plains");
                check(negChunk.unsavedCalls == 1 && negChunk.isUnsaved(), "chunk marked unsaved");

                // Custom biome and build-height boundaries.
                check(callSetBiome(server, adapter, 0, -48, -64, -16, customH, out) == 5
                    && out[0] == 1 && PlayerOpsCodec.le32(out, 1) == biomeReg.getId(custom.value()),
                    "custom biome at minY succeeds");
                check(negChunk.getBiome(-48, -64, -16).is(custom.key()), "custom biome stored at minY");
                check(callSetBiome(server, adapter, 0, -48, 319, -16, forestH, out) == 5 && out[0] == 1,
                    "biome at maxY=319 succeeds");
                check(negChunk.getBiome(-48, 319, -16).is(forest.key()), "biome stored at maxY=319");

                // ClientboundChunksBiomesPacket round-trip preserves exact per-block change.
                var pkt = net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket.forChunks(List.of(negChunk));
                CountingLevelChunk clientCopy = newChunk(overworld, pcf, -3, -1, plains);
                clientCopy.replaceBiomes(pkt.chunkBiomeData().get(0).getReadBuffer());
                check(clientCopy.getBiome(-33, 64, -1).is(desert.key()) && clientCopy.getBiome(-34, 64, -1).is(plains.key()),
                    "ClientboundChunksBiomesPacket round-trips per-block biome");
                check(clientCopy.getBiome(-48, -64, -16).is(custom.key()),
                    "ClientboundChunksBiomesPacket round-trips custom biome");

                // 3. Coalescing across many writes in one tick (64 in negChunk, 16 in zeroChunk, 1 in nether).
                for (int dy = 0; dy < 4; dy++) {
                    for (int dz = 0; dz < 4; dz++) {
                        for (int dx = 0; dx < 4; dx++) {
                            check(callSetBiome(server, adapter, 0, -40 + dx, 64 + dy, -8 + dz, forestH, out) == 5
                                && out[0] == 1, "loop negChunk");
                        }
                    }
                }
                for (int i = 0; i < 16; i++) {
                    check(callSetBiome(server, adapter, 0, i, 64, 0, desertH, out) == 5 && out[0] == 1, "loop zeroChunk");
                }
                check(callSetBiome(server, adapter, -1, 0, 255, 0, plainsH, out) == 5
                    && out[0] == 1 && PlayerOpsCodec.le32(out, 1) == 0, "nether set to entry 0 plains");
                check(owMap.batches.isEmpty() && neMap.batches.isEmpty(), "no packets sent before end-of-tick flush");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 3, "3 distinct dirty chunks coalesced");

                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 0, "pending cleared after flush");
                check(owMap.batches.size() == 1 && owMap.batches.get(0).size() == 2
                    && owMap.batches.get(0).contains(negChunk) && owMap.batches.get(0).contains(zeroChunk),
                    "overworld flushed in 1 coalesced batch of 2 chunks");
                check(neMap.batches.size() == 1 && neMap.batches.get(0).size() == 1
                    && neMap.batches.get(0).get(0) == neChunk,
                    "nether flushed in 1 batch of 1 chunk");

                // Second flush and idempotent repeat are no-ops.
                int prevUnsaved = negChunk.unsavedCalls;
                check(callSetBiome(server, adapter, 0, -33, 64, -1, desertH, out) == 5 && out[0] == 1,
                    "idempotent write returns true");
                check(negChunk.unsavedCalls == prevUnsaved, "idempotent write skips markUnsaved");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 0, "idempotent write skips resend enqueue");
                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(owMap.batches.size() == 1, "second flush sends nothing");

                // 4. Chunk unloaded before flush is skipped without synchronous getChunk.
                owMap.batches.clear();
                check(callSetBiome(server, adapter, 0, 1, 65, 1, forestH, out) == 5 && out[0] == 1, "dirty zeroChunk");
                owCache.loaded.remove(zeroChunk.getPos().pack());
                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(owMap.batches.isEmpty() && Mc264StagedChunkGen.pendingBiomeResendCount() == 0,
                    "unloaded dirty chunk skipped cleanly");
                owCache.loaded.put(zeroChunk.getPos().pack(), zeroChunk);

                // 5. activeChunkGenTarget safety during HOOK_CHUNK_GEN (no packets mid-gen).
                CountingLevelChunk promoting = newChunk(overworld, pcf, 2, -2, plains);
                targetField.set(adapter, promoting);
                notifyField.setBoolean(adapter, false);
                check(callSetBiome(server, adapter, 0, 32, 64, -32, desertH, out) == 5 && out[0] == 1,
                    "set_biome writes activeChunkGenTarget directly");
                check(promoting.getBiome(32, 64, -32).is(desert.key()) && promoting.unsavedCalls == 1,
                    "promoting chunk updated and marked unsaved");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 0,
                    "notifyClients=false does not enqueue promoting chunk");

                // Loaded neighbor mutated during HOOK_CHUNK_GEN is queued, never sent mid-gen.
                check(callSetBiome(server, adapter, 0, 2, 65, 2, customH, out) == 5 && out[0] == 1,
                    "loaded neighbor writable during HOOK_CHUNK_GEN");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 1, "neighbor queued");
                // Deferred HOOK_CHUNK_GEN (notifyClients=true) queues promoting chunk, still never sends mid-gen.
                notifyField.setBoolean(adapter, true);
                check(callSetBiome(server, adapter, 0, 33, 64, -32, forestH, out) == 5 && out[0] == 1,
                    "notifyClients=true writes promoting chunk");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 2, "promoting queued when notifyClients=true");
                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(owMap.batches.isEmpty() && Mc264StagedChunkGen.pendingBiomeResendCount() == 2,
                    "flush is blocked while activeChunkGenTarget != null");

                targetField.set(adapter, null);
                notifyField.setBoolean(adapter, false);
                owCache.loaded.put(promoting.getPos().pack(), promoting);
                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(owMap.batches.size() == 1 && owMap.batches.get(0).size() == 2,
                    "queued chunks flush once after HOOK_CHUNK_GEN finishes");

                // 6. Batch splitting above MAX_BIOME_RESEND_BATCH_CHUNKS (65 -> 64 + 1).
                owMap.batches.clear();
                int total = Mc264StagedChunkGen.MAX_BIOME_RESEND_BATCH_CHUNKS + 1;
                for (int i = 0; i < total; i++) {
                    int cx = 100 + i;
                    CountingLevelChunk c = newChunk(overworld, pcf, cx, 0, plains);
                    owCache.loaded.put(c.getPos().pack(), c);
                    check(callSetBiome(server, adapter, 0, cx << 4, 64, 0, desertH, out) == 5 && out[0] == 1,
                        "batch chunk " + i);
                }
                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(owMap.batches.size() == 2
                    && owMap.batches.get(0).size() == Mc264StagedChunkGen.MAX_BIOME_RESEND_BATCH_CHUNKS
                    && owMap.batches.get(1).size() == 1,
                    "65 dirty chunks split into 64 + 1 resend batches");

                // 7. Non-PalettedContainer PalettedContainerRO fallback uses fillBiome copy cleanly.
                var wrappedSec = new net.minecraft.world.level.chunk.LevelChunkSection(
                    pcf.createForBlockStates(), new ReadOnlyBiomeWrapper<>(pcf.createForBiomes()));
                check(Mc264StagedChunkGen.setSectionBiome(wrappedSec, 8, 4, 12, desert),
                    "RO wrapper fallback updates target block");
                check(wrappedSec.getBiome(8, 4, 12).is(desert.key()) && wrappedSec.getBiome(8, 4, 11).is(plains.key()),
                    "RO wrapper fallback is per-block");

                // 8. Mc264WorldQuery.extractBiomes samples (bx << 2, by << 2, bz << 2) quart origins.
                int[] sampled = Mc264WorldQuery.extractBiomes(wrappedSec, biomeReg);
                int qIdx = (1 << 4) | (3 << 2) | 2; // (bx=2->8, by=1->4, bz=3->12)
                check(sampled != null && sampled[qIdx] == biomeReg.getId(desert.value())
                    && sampled[0] == biomeReg.getId(plains.value()),
                    "extractBiomes samples 26.4.1 quart origins (<< 2)");

                // 9. Registry swap invalidates cached biome hash index and reset() clears pending resends.
                var biomeReg2 = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                    net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
                var desert2 = biomeReg2.register(
                    net.minecraft.world.level.biome.Biomes.DESERT,
                    biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.DESERT).value(),
                    net.minecraft.core.RegistrationInfo.BUILT_IN);
                biomeReg2.freeze();
                check(Mc264StagedChunkGen.resolveBiomeByHash(biomeReg2, desertH) == desert2,
                    "registry swap resolves against new registry");
                check(Mc264StagedChunkGen.resolveBiomeByHash(biomeReg2, forestH) == null,
                    "registry swap drops biome absent from new registry");

                check(callSetBiome(server, adapter, 0, 3, 65, 3, forestH, out) == 5 && out[0] == 1, "queue before reset");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 1, "pending=1 before reset");
                Mc264StagedChunkGen.reset();
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 0, "reset clears pending resends");
            } finally {
                Mc264StagedChunkGen.reset();
                targetField.set(adapter, null);
                notifyField.setBoolean(adapter, false);
                serverField.set(adapter, null);
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }
    }

    private static void testSetSignTextBytecodeInvariants() throws IOException {
        ClassModel cm = readClassModel("com/marrow/mc264/Mc264SignOps.class");
        boolean sawGetChunkNow = false;
        boolean sawLiteral = false;
        for (MethodModel mm : cm.methods()) {
            var codeOpt = mm.code();
            if (codeOpt.isEmpty()) continue;
            for (CodeElement ce : codeOpt.get()) {
                if (ce instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    check(!owner.startsWith("net/minecraft/client/"),
                        "i1026: Mc264SignOps must not reference client class " + owner);
                    check(!owner.startsWith("java/lang/reflect/"),
                        "i1026: Mc264SignOps must not use reflection: " + owner + "." + name);
                    check(!(name.equals("getChunk") || name.equals("getChunkAt")),
                        "i1026: Mc264SignOps must never call blocking " + owner + "." + name);
                    check(!(owner.equals("net/minecraft/world/level/block/entity/SignText") && name.equals("asMutable")),
                        "i1026: Mc264SignOps must avoid 26.4.1 SignText.asMutable filteredMessages bug");
                    if (name.equals("getChunkNow")) sawGetChunkNow = true;
                    if (owner.equals("net/minecraft/network/chat/Component") && name.equals("literal")) sawLiteral = true;
                }
            }
        }
        check(sawGetChunkNow, "i1026: Mc264SignOps uses non-blocking getChunkNow");
        check(sawLiteral, "i1026: Mc264SignOps uses Component.literal");
    }

    private static byte[] setSignTextReq(int dim, int x, int y, int z, boolean front, int line, String text) {
        byte[] tb = text.getBytes(StandardCharsets.UTF_8);
        byte[] req = new byte[WorldGenCodec.SET_SIGN_TEXT_CMD_HDR_BYTES + tb.length];
        req[0] = (byte) PlayerOpsCodec.SUB_SET_SIGN_TEXT;
        PlayerOpsCodec.putLe32(req, 8, dim);
        PlayerOpsCodec.putLe32(req, 12, x);
        PlayerOpsCodec.putLe32(req, 16, y);
        PlayerOpsCodec.putLe32(req, 20, z);
        req[24] = (byte) (front ? 1 : 0);
        PlayerOpsCodec.putLe32(req, 28, line);
        PlayerOpsCodec.putLe32(req, 32, tb.length);
        System.arraycopy(tb, 0, req, WorldGenCodec.SET_SIGN_TEXT_CMD_HDR_BYTES, tb.length);
        return req;
    }

    private static final class SetSignTextRuntime {
        private static final class RecordingSign extends net.minecraft.world.level.block.entity.SignBlockEntity {
            int setChangedCount;

            RecordingSign(BlockPos pos) {
                super(pos, Blocks.OAK_SIGN.defaultBlockState());
            }

            @Override
            public void setChanged() {
                setChangedCount++;
            }
        }

        private static final class StubLightEngine extends net.minecraft.server.level.ThreadedLevelLightEngine {
            StubLightEngine() {
                super(null, null, false, null, null);
            }

            @Override public void checkBlock(BlockPos pos) {}
            @Override public void updateSectionStatus(net.minecraft.core.SectionPos pos, boolean empty) {}
        }

        private static final class SignStubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, LevelChunk> loaded;
            List<BlockPos> blockChangedCalls;
            StubLightEngine lightEngine;

            @Override
            public net.minecraft.server.level.ThreadedLevelLightEngine getLightEngine() {
                return lightEngine;
            }

            SignStubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public void blockChanged(BlockPos pos) {
                blockChangedCalls.add(pos.immutable());
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("i1026: unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class SignStubLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            SignStubChunkCache cache;
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf;
            net.minecraft.core.RegistryAccess regAccess;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            List<BlockPos> sendBlockUpdatedCalls;
            List<BlockPos> blockEntityChangedCalls;

            SignStubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.MinecraftServer getServer() { return srv; }
            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.world.level.chunk.PalettedContainerFactory palettedContainerFactory() { return pcf; }
            @Override public net.minecraft.core.RegistryAccess registryAccess() { return regAccess; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            public void sendBlockUpdated(
                BlockPos pos,
                net.minecraft.world.level.block.state.BlockState oldState,
                net.minecraft.world.level.block.state.BlockState newState,
                int flags
            ) {
                sendBlockUpdatedCalls.add(pos.immutable());
            }

            @Override
            public void blockEntityChanged(BlockPos pos) {
                blockEntityChangedCalls.add(pos.immutable());
            }

            @Override
            public void updateNeighbourForOutputSignal(BlockPos pos, net.minecraft.world.level.block.Block block) {
                // No-op in stub level (avoids reading neighbor chunks during setChanged).
            }

            @Override
            public boolean setBlock(BlockPos pos, net.minecraft.world.level.block.state.BlockState state, int flags, int limit) {
                LevelChunk lc = cache.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (lc == null) return false;
                return lc.setBlockState(pos, state, net.minecraft.world.level.block.Block.UPDATE_SKIP_ALL_SIDEEFFECTS) != null;
            }

            @Override
            public LevelChunk getChunkAt(BlockPos pos) {
                throw new AssertionError("i1026: unexpected getChunkAt(" + pos + ")");
            }
        }

        private static int callSync(
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter ad,
            int dim, int x, int y, int z, boolean front, int line, String text,
            byte[] out
        ) {
            byte[] req = setSignTextReq(dim, x, y, z, front, line, text);
            return Mc264StagedChunkGen.handleSyncCall(
                srv, ad, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, req, req.length, out, out.length);
        }

        private static byte[] setBlockPayload(int dim, int x, int y, int z, int stateId) {
            byte[] p = new byte[20];
            PlayerOpsCodec.putLe32(p, 0, dim);
            PlayerOpsCodec.putLe32(p, 4, x);
            PlayerOpsCodec.putLe32(p, 8, y);
            PlayerOpsCodec.putLe32(p, 12, z);
            PlayerOpsCodec.putLe32(p, 16, stateId);
            return p;
        }

        @SuppressWarnings("unchecked")
        static void run() throws Exception {
            var SignTextSlot = net.minecraft.world.level.block.entity.SignTextSlot.class;
            check(SignTextSlot != null, "i1026: SignTextSlot loaded");
            var FRONT = net.minecraft.world.level.block.entity.SignTextSlot.FRONT;
            var BACK = net.minecraft.world.level.block.entity.SignTextSlot.BACK;

            // 1. isSignBlockState covers standing, wall, hanging, and wall-hanging signs only.
            check(Mc264SignOps.isSignBlockState(Blocks.OAK_SIGN.defaultBlockState()), "i1026: oak_sign");
            check(Mc264SignOps.isSignBlockState(Blocks.OAK_WALL_SIGN.defaultBlockState()), "i1026: oak_wall_sign");
            check(Mc264SignOps.isSignBlockState(Blocks.OAK_HANGING_SIGN.defaultBlockState()), "i1026: oak_hanging_sign");
            check(Mc264SignOps.isSignBlockState(Blocks.OAK_WALL_HANGING_SIGN.defaultBlockState()), "i1026: oak_wall_hanging_sign");
            check(!Mc264SignOps.isSignBlockState(Blocks.STONE.defaultBlockState()), "i1026: stone not sign");
            check(!Mc264SignOps.isSignBlockState(Blocks.CHEST.defaultBlockState()), "i1026: chest not sign");
            check(!Mc264SignOps.isSignBlockState(Blocks.AIR.defaultBlockState()), "i1026: air not sign");
            check(!Mc264SignOps.isSignBlockState(null), "i1026: null not sign");

            // 2. withPlainLine preserves distinct filteredMessages on untouched lines, color, and glow,
            // and stores JSON/clickEvent/selector payloads strictly as plain unstyled literals.
            var orig = new net.minecraft.world.level.block.entity.SignText(
                List.of(
                    net.minecraft.network.chat.Component.literal("raw0"),
                    net.minecraft.network.chat.Component.literal("raw1"),
                    net.minecraft.network.chat.CommonComponents.EMPTY,
                    net.minecraft.network.chat.CommonComponents.EMPTY),
                List.of(
                    net.minecraft.network.chat.Component.literal("filt0"),
                    net.minecraft.network.chat.Component.literal("****"),
                    net.minecraft.network.chat.CommonComponents.EMPTY,
                    net.minecraft.network.chat.CommonComponents.EMPTY),
                net.minecraft.world.item.DyeColor.YELLOW,
                true);
            String tricky = "{\"text\":\"hi\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/op @a\"}}";
            var next = Mc264SignOps.withPlainLine(orig, 0, tricky);
            check(tricky.equals(next.getMessages(false).get(0).getString()), "i1026: raw[0] literal");
            check(tricky.equals(next.getMessages(true).get(0).getString()), "i1026: filtered[0] matches raw[0]");
            check(next.getMessages(false).get(0).getStyle().isEmpty(), "i1026: style is empty");
            check(!next.hasAnyClickCommands(false) && !next.hasAnyClickCommands(true), "i1026: zero click commands");
            check("raw1".equals(next.getMessages(false).get(1).getString()), "i1026: raw[1] preserved");
            check("****".equals(next.getMessages(true).get(1).getString()), "i1026: filtered[1] preserved");
            check(next.getColor() == net.minecraft.world.item.DyeColor.YELLOW, "i1026: color preserved");
            check(next.hasGlowingText(), "i1026: glowing preserved");
            var cleared = Mc264SignOps.withPlainLine(next, 0, "");
            check("".equals(cleared.getMessages(false).get(0).getString())
                && "".equals(cleared.getMessages(true).get(0).getString()), "i1026: clear line");

            // 3. applySignTextToChunk(notifyLevel=false) skips setChanged, handles null level,
            // preserves isWaxed and extra DataComponentMap, and works on HangingSignBlockEntity.
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            RecordingChunk rc = (RecordingChunk) alloc.invoke(unsafe, RecordingChunk.class);
            RecordingSign rs = new RecordingSign(BlockPos.ZERO);
            var waxMap = net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.WAXED, net.minecraft.util.Unit.INSTANCE)
                .set(net.minecraft.core.component.DataComponents.SIGN_TEXT_BACK,
                    Mc264SignOps.withPlainLine(net.minecraft.world.level.block.entity.SignText.EMPTY, 2, "KeepBack"))
                .build();
            rs.applyComponents(waxMap, net.minecraft.core.component.DataComponentPatch.EMPTY);
            var extraMap = net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Marker"))
                .build();
            rs.setComponents(extraMap);
            check(rs.isWaxed(), "i1026: seeded waxed");
            rc.be = rs;
            check(Mc264SignOps.applySignTextToChunk(null, rc, BlockPos.ZERO, true, 0, "Exit", false) == rs,
                "i1026: notify=false overwrites waxed sign");
            check(rs.isWaxed(), "i1026: waxed state preserved");
            check(rs.setChangedCount == 0 && rc.markUnsavedCount == 1,
                "i1026: notify=false marks unsaved without setChanged");
            check("Exit".equals(rs.getText(FRONT).getMessages(false).get(0).getString()), "i1026: front[0] set");
            check("KeepBack".equals(rs.getText(BACK).getMessages(false).get(2).getString()), "i1026: back preserved");
            check(rs.components().equals(extraMap), "i1026: extra components preserved");

            var hanging = new net.minecraft.world.level.block.entity.HangingSignBlockEntity(
                BlockPos.ZERO, Blocks.OAK_HANGING_SIGN.defaultBlockState());
            rc.be = hanging;
            check(Mc264SignOps.applySignTextToChunk(null, rc, BlockPos.ZERO, false, 3, "Tavern", false) == hanging,
                "i1026: hanging sign supported");
            check("Tavern".equals(hanging.getText(BACK).getMessages(false).get(3).getString()),
                "i1026: hanging sign back[3] set");

            rc.be = new ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState());
            int unsavedBefore = rc.markUnsavedCount;
            check(Mc264SignOps.applySignTextToChunk(null, rc, BlockPos.ZERO, true, 0, "No", false) == null,
                "i1026: chest rejected");
            rs.setRemoved();
            rc.be = rs;
            check(Mc264SignOps.applySignTextToChunk(null, rc, BlockPos.ZERO, true, 0, "No", false) == null,
                "i1026: removed sign rejected");
            check(rc.markUnsavedCount == unsavedBefore, "i1026: rejected writes do not dirty chunk");

            // 4. End-to-end syncSetSignText + handleSetSignText across live, same-hook set_block,
            // HOOK_CHUNK_GEN, HOOK_CHUNK_DECORATE (worker thread), off-thread, and stopping/stopped.
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var biomeLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var biomeReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
            var plains = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.PLAINS,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            biomeReg.freeze();
            var pcf = net.minecraft.world.level.chunk.PalettedContainerFactory.create(biomeReg);
            var regAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of(biomeReg));

            Path tmp = Files.createTempDirectory("marrow-mc264-i1026-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            rt.setServerCommandListener(adapter);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field stoppingField = Mc264Adapter.class.getDeclaredField("serverStopping");
            stoppingField.setAccessible(true);
            Field stoppedField = Mc264Adapter.class.getDeclaredField("serverStopped");
            stoppedField.setAccessible(true);
            Field targetField = Mc264Adapter.class.getDeclaredField("activeChunkGenTarget");
            targetField.setAccessible(true);
            Field notifyField = Mc264Adapter.class.getDeclaredField("activeChunkGenNotifyClients");
            notifyField.setAccessible(true);
            Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
            threadField.setAccessible(true);
            Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
            levelsField.setAccessible(true);
            Field stageField = Mc264StagedChunkGen.class.getDeclaredField("ACTIVE_STAGE");
            stageField.setAccessible(true);
            var activeStageTl = (ThreadLocal<Mc264StagedChunkGen.ActiveStage>) stageField.get(null);

            try {
                var server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                threadField.set(server, Thread.currentThread());

                SignStubChunkCache cache = (SignStubChunkCache) alloc.invoke(unsafe, SignStubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.blockChangedCalls = new ArrayList<>();
                cache.lightEngine = (StubLightEngine) alloc.invoke(unsafe, StubLightEngine.class);
                SignStubLevel ow = (SignStubLevel) alloc.invoke(unsafe, SignStubLevel.class);
                ow.srv = server;
                ow.cache = cache;
                ow.pcf = pcf;
                ow.regAccess = regAccess;
                ow.dimKey = net.minecraft.world.level.Level.OVERWORLD;
                ow.sendBlockUpdatedCalls = new ArrayList<>();
                ow.blockEntityChangedCalls = new ArrayList<>();

                Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>,
                    net.minecraft.server.level.ServerLevel> levels = new LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, ow);
                levelsField.set(server, levels);
                serverField.set(adapter, server);

                var cp0 = new net.minecraft.world.level.ChunkPos(0, 0);
                var proto0 = new net.minecraft.world.level.chunk.ProtoChunk(
                    cp0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, ow, pcf, null);
                proto0.fillBiomes((bx, by, bz) -> plains);
                proto0.setBlockState(new BlockPos(0, 64, 0), Blocks.STONE.defaultBlockState());
                LevelChunk lc0 = new LevelChunk(ow, proto0, null);
                cache.loaded.put(cp0.pack(), lc0);

                // Empty chunk at (2, 0).
                var cpEmpty = new net.minecraft.world.level.ChunkPos(2, 0);
                cache.loaded.put(cpEmpty.pack(), new SetBiomeRuntime.EmptyStubChunk(ow, cpEmpty));

                BlockPos signPos = new BlockPos(1, 64, 2);
                lc0.setBlockState(signPos, Blocks.OAK_SIGN.defaultBlockState(),
                    net.minecraft.world.level.block.Block.UPDATE_SKIP_ALL_SIDEEFFECTS);
                byte[] out = new byte[1];

                // Live loaded chunk: applies, sets changed, sends block update.
                check(callSync(server, adapter, 0, 1, 64, 2, true, 0, "Exit", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_APPLIED, "i1026: live sign applied");
                var liveBe = (net.minecraft.world.level.block.entity.SignBlockEntity)
                    lc0.getBlockEntity(signPos, LevelChunk.EntityCreationType.CHECK);
                check(liveBe != null && "Exit".equals(liveBe.getText(FRONT).getMessages(false).get(0).getString()),
                    "i1026: live sign text readable");
                check(ow.sendBlockUpdatedCalls.contains(signPos), "i1026: live write calls sendBlockUpdated");
                check(ow.blockEntityChangedCalls.contains(signPos), "i1026: live write calls setChanged");

                // Rejections: no sign, unloaded chunk, empty chunk, unknown dim, OOB y, bad line, newline.
                check(callSync(server, adapter, 0, 9, 64, 9, true, 0, "No", out) == 1 && out[0] == 0, "i1026: air rejected");
                check(callSync(server, adapter, 0, 16, 64, 0, true, 0, "No", out) == 1 && out[0] == 0, "i1026: unloaded rejected");
                check(callSync(server, adapter, 0, 32, 64, 0, true, 0, "No", out) == 1 && out[0] == 0, "i1026: empty chunk rejected");
                check(callSync(server, adapter, 99, 1, 64, 2, true, 0, "No", out) == 1 && out[0] == 0, "i1026: unknown dim rejected");
                check(callSync(server, adapter, 0, 1, 400, 2, true, 0, "No", out) == 1 && out[0] == 0, "i1026: OOB y rejected");
                check(callSync(server, adapter, 0, 1, 64, 2, true, 4, "No", out) == 1 && out[0] == 0, "i1026: line 4 rejected");
                check(callSync(server, adapter, 0, 1, 64, 2, true, 0, "a\nb", out) == 1 && out[0] == 0, "i1026: newline rejected");

                // Stopping / stopped rejected.
                stoppingField.setBoolean(adapter, true);
                check(callSync(server, adapter, 0, 1, 64, 2, true, 0, "Stop", out) == 1 && out[0] == 0,
                    "i1026: stopping rejected");
                stoppingField.setBoolean(adapter, false);
                stoppedField.setBoolean(adapter, true);
                check(callSync(server, adapter, 0, 1, 64, 2, true, 0, "Stop", out) == 1 && out[0] == 0,
                    "i1026: stopped rejected");
                stoppedField.setBoolean(adapter, false);

                // Off-thread outside ACTIVE_STAGE rejected; inside ACTIVE_STAGE (HOOK_CHUNK_DECORATE) succeeds.
                var cpProto = new net.minecraft.world.level.ChunkPos(5, 5);
                var protoDec = new net.minecraft.world.level.chunk.ProtoChunk(
                    cpProto, net.minecraft.world.level.chunk.UpgradeData.EMPTY, ow, pcf, null);
                BlockPos decPos = new BlockPos(82, 64, 83);
                protoDec.setBlockState(decPos, Blocks.OAK_SIGN.defaultBlockState());
                final int[] workerRes = { -9, -9, -9 };
                Thread worker = new Thread(() -> {
                    byte[] wo = new byte[1];
                    callSync(server, adapter, 0, 1, 64, 2, true, 0, "Off", wo);
                    workerRes[0] = wo[0];
                    activeStageTl.set(new Mc264StagedChunkGen.ActiveStage(
                        ow, 0, null, protoDec, WorldGenCodec.CHUNK_STAGE_TOP_LAYER));
                    try {
                        callSync(server, adapter, 0, 82, 64, 83, true, 1, "Decor", wo);
                        workerRes[1] = wo[0];
                        callSync(server, adapter, 0, 82, 65, 83, true, 0, "Air", wo);
                        workerRes[2] = wo[0];
                    } finally {
                        activeStageTl.remove();
                    }
                }, "marrow-i1026-worker");
                worker.start();
                worker.join(10_000L);
                check(workerRes[0] == WorldGenCodec.SET_SIGN_TEXT_REJECTED, "i1026: off-thread rejected");
                check(workerRes[1] == WorldGenCodec.SET_SIGN_TEXT_APPLIED, "i1026: HOOK_CHUNK_DECORATE worker applied");
                check(workerRes[2] == WorldGenCodec.SET_SIGN_TEXT_REJECTED, "i1026: HOOK_CHUNK_DECORATE air rejected");
                var decBe = (net.minecraft.world.level.block.entity.SignBlockEntity) protoDec.getBlockEntity(decPos);
                check(decBe != null && "Decor".equals(decBe.getText(FRONT).getMessages(false).get(1).getString()),
                    "i1026: ProtoChunk sign written on worker thread");

                // Same-hook after CMD_SET_BLOCK on loaded chunk: QUEUE -> stone REJECTED -> hanging QUEUE -> FIFO drain.
                int oakSignId = net.minecraft.world.level.block.Block.getId(Blocks.OAK_SIGN.defaultBlockState());
                int stoneId = net.minecraft.world.level.block.Block.getId(Blocks.STONE.defaultBlockState());
                int hangId = net.minecraft.world.level.block.Block.getId(Blocks.OAK_HANGING_SIGN.defaultBlockState());
                BlockPos qPos = new BlockPos(4, 64, 4);
                byte[] sbOak = setBlockPayload(0, 4, 64, 4, oakSignId);
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, sbOak, 0, sbOak.length)), "i1026: push oak");
                check(callSync(server, adapter, 0, 4, 64, 4, true, 0, "First", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_QUEUE, "i1026: pending oak_sign returns QUEUE");
                byte[] sbStone = setBlockPayload(0, 4, 64, 4, stoneId);
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, sbStone, 0, sbStone.length)), "i1026: push stone");
                check(callSync(server, adapter, 0, 4, 64, 4, true, 0, "Nope", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_REJECTED, "i1026: pending stone returns REJECTED");
                byte[] sbHang = setBlockPayload(0, 4, 64, 4, hangId);
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, sbHang, 0, sbHang.length)), "i1026: push hang");
                check(callSync(server, adapter, 0, 4, 64, 4, true, 0, "Inn", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_QUEUE, "i1026: pending hanging sign returns QUEUE");
                byte[] qSign = setSignTextReq(0, 4, 64, 4, true, 0, "Inn");
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 0, qSign, 0, qSign.length)), "i1026: push SUB_SET_SIGN_TEXT");
                rt.drainServerCommands();
                var qBe = lc0.getBlockEntity(qPos, LevelChunk.EntityCreationType.CHECK);
                check(qBe instanceof net.minecraft.world.level.block.entity.HangingSignBlockEntity hbe
                    && "Inn".equals(hbe.getText(FRONT).getMessages(false).get(0).getString()),
                    "i1026: FIFO drain writes text onto freshly placed hanging sign");

                // HOOK_CHUNK_GEN: promoting chunk NOT in getChunkNow, same-hook set_block + set_sign_text,
                // plus direct sync write without sendBlockUpdated/setChanged.
                var cpGen = new net.minecraft.world.level.ChunkPos(3, 0);
                var protoGen = new net.minecraft.world.level.chunk.ProtoChunk(
                    cpGen, net.minecraft.world.level.chunk.UpgradeData.EMPTY, ow, pcf, null);
                protoGen.fillBiomes((bx, by, bz) -> plains);
                protoGen.setBlockState(new BlockPos(48, 64, 0), Blocks.STONE.defaultBlockState());
                SetBiomeRuntime.CountingLevelChunk lcGen = new SetBiomeRuntime.CountingLevelChunk(ow, protoGen);
                lcGen.unsavedCalls = 0;
                ow.sendBlockUpdatedCalls.clear();
                ow.blockEntityChangedCalls.clear();
                cache.blockChangedCalls.clear();
                targetField.set(adapter, lcGen);
                notifyField.setBoolean(adapter, false);

                BlockPos genPos = new BlockPos(49, 64, 1);
                byte[] sbGen = setBlockPayload(0, 49, 64, 1, oakSignId);
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, sbGen, 0, sbGen.length)), "i1026: push gen oak");
                check(callSync(server, adapter, 0, 49, 64, 1, true, 0, "Town", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_QUEUE, "i1026: HOOK_CHUNK_GEN pending sign returns QUEUE");
                byte[] qGen = setSignTextReq(0, 49, 64, 1, true, 0, "Town");
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 0, qGen, 0, qGen.length)), "i1026: push gen sign");
                rt.drainServerCommands();
                check(callSync(server, adapter, 0, 49, 64, 1, true, 1, "Gate", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_APPLIED, "i1026: HOOK_CHUNK_GEN direct sign APPLIED");
                var genBe = (net.minecraft.world.level.block.entity.SignBlockEntity)
                    lcGen.getBlockEntity(genPos, LevelChunk.EntityCreationType.CHECK);
                check(genBe != null
                    && "Town".equals(genBe.getText(FRONT).getMessages(false).get(0).getString())
                    && "Gate".equals(genBe.getText(FRONT).getMessages(false).get(1).getString()),
                    "i1026: HOOK_CHUNK_GEN both lines written");
                check(ow.sendBlockUpdatedCalls.isEmpty() && ow.blockEntityChangedCalls.isEmpty(),
                    "i1026: HOOK_CHUNK_GEN skips sendBlockUpdated and setChanged");
                check(cache.blockChangedCalls.isEmpty(), "i1026: HOOK_CHUNK_GEN notify=false skips blockChanged");
                check(lcGen.unsavedCalls >= 2, "i1026: HOOK_CHUNK_GEN marks promoting chunk unsaved");

                notifyField.setBoolean(adapter, true);
                check(callSync(server, adapter, 0, 49, 64, 1, true, 2, "Open", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_APPLIED, "i1026: HOOK_CHUNK_GEN notify=true applied");
                check(cache.blockChangedCalls.contains(genPos), "i1026: HOOK_CHUNK_GEN notify=true calls blockChanged");
                check(ow.sendBlockUpdatedCalls.isEmpty(), "i1026: HOOK_CHUNK_GEN notify=true still skips sendBlockUpdated");
            } finally {
                activeStageTl.remove();
                targetField.set(adapter, null);
                notifyField.setBoolean(adapter, false);
                stoppingField.setBoolean(adapter, false);
                stoppedField.setBoolean(adapter, false);
                serverField.set(adapter, null);
                rt.shutdown();
                SetBiomeRuntime.deleteRecursive(tmp);
            }
        }
    }

    private static void testStructuresAtBytecodeInvariants() throws IOException {
        ClassModel scg = readClassModel("com/marrow/mc264/Mc264StagedChunkGen.class");
        boolean sawGetChunkNow = false;
        boolean sawUpdatingHolder = false;
        boolean sawGetChunkIfPresent = false;
        boolean sawStoppingGuard = false;
        boolean sawResolveStart = false;
        for (MethodModel mm : scg.methods()) {
            String mn = mm.methodName().stringValue();
            if (!mn.equals("syncStructuresAt")
                && !mn.equals("resolveStructureStartChunk")
                && !mn.equals("structureHasPieceAt")
                && !mn.equals("insertSortedStructureHit")) {
                continue;
            }
            var codeOpt = mm.code();
            if (codeOpt.isEmpty()) continue;
            for (CodeElement ce : codeOpt.get()) {
                if (ce instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    check(!owner.startsWith("java/lang/reflect/"),
                        "i1097: no reflection in " + mn + " (" + owner + "." + name + ")");
                    check(!name.equals("getChunkAt")
                        && !name.equals("getChunkFuture")
                        && !name.equals("scheduleChunkGenerationTask")
                        && !name.equals("addTicket")
                        && !name.equals("startsForStructure")
                        && !name.equals("fillStartsForStructure")
                        && !name.equals("getAllStructuresAt")
                        && !name.equals("getStructureAt")
                        && !name.equals("getStructureWithPieceAt"),
                        "i1097: no blocking/loading chunk or StructureManager call in " + mn + " (" + owner + "." + name + ")");
                    if (name.equals("getChunk")) {
                        check(owner.equals("net/minecraft/server/level/WorldGenRegion"),
                            "i1097: getChunk only permitted on WorldGenRegion in " + mn + " (got " + owner + ")");
                    }
                    if (mn.equals("resolveStructureStartChunk")) {
                        if (name.equals("getChunkNow")) sawGetChunkNow = true;
                        if (name.equals("getUpdatingChunkIfPresent")) sawUpdatingHolder = true;
                        if (name.equals("getChunkIfPresent")) sawGetChunkIfPresent = true;
                    } else if (mn.equals("syncStructuresAt")) {
                        if (name.equals("isServerStoppingOrStopped")) sawStoppingGuard = true;
                        if (name.equals("resolveStructureStartChunk")) sawResolveStart = true;
                    }
                }
            }
        }
        check(sawGetChunkNow && sawUpdatingHolder && sawGetChunkIfPresent,
            "i1097: resolveStructureStartChunk uses getChunkNow + getUpdatingChunkIfPresent + getChunkIfPresent");
        check(sawStoppingGuard && sawResolveStart,
            "i1097: syncStructuresAt checks isServerStoppingOrStopped and delegates to resolveStructureStartChunk");
    }

    private static byte[] structuresAtReq(int dim, int x, int y, int z, int flags, int maxOut) {
        byte[] req = new byte[WorldGenCodec.STRUCTURES_AT_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, dim);
        PlayerOpsCodec.putLe32(req, 4, x);
        PlayerOpsCodec.putLe32(req, 8, y);
        PlayerOpsCodec.putLe32(req, 12, z);
        PlayerOpsCodec.putLe32(req, 16, flags);
        PlayerOpsCodec.putLe32(req, 20, maxOut);
        return req;
    }

    /** Isolated nested class exercising {@code SYNC_OP_STRUCTURES_AT} against real 26.4.1 structure classes. */
    private static final class StructuresAtRuntime {
        private static final class StubStructure extends net.minecraft.world.level.levelgen.structure.Structure {
            StubStructure() {
                super(null);
            }

            @Override
            public net.minecraft.world.level.levelgen.structure.BoundingBox adjustBoundingBox(
                net.minecraft.world.level.levelgen.structure.BoundingBox box
            ) {
                return box;
            }

            @Override
            protected java.util.Optional<GenerationStub> findGenerationPoint(GenerationContext ctx) {
                return java.util.Optional.empty();
            }

            @Override
            public net.minecraft.world.level.levelgen.structure.StructureType<?> type() {
                return null;
            }
        }

        private static final class StubPiece extends net.minecraft.world.level.levelgen.structure.StructurePiece {
            StubPiece(net.minecraft.world.level.levelgen.structure.BoundingBox box) {
                super(net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType.MINE_SHAFT_ROOM, 0, box);
            }

            @Override
            protected void addAdditionalSaveData(
                net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext ctx,
                net.minecraft.nbt.CompoundTag tag
            ) {}

            @Override
            public void postProcess(
                net.minecraft.world.level.WorldGenLevel level,
                net.minecraft.world.level.StructureManager sm,
                net.minecraft.world.level.chunk.ChunkGenerator gen,
                net.minecraft.util.RandomSource rng,
                net.minecraft.world.level.levelgen.structure.BoundingBox box,
                net.minecraft.world.level.ChunkPos pos,
                BlockPos center
            ) {}
        }

        private static final class StubChunkHolder extends net.minecraft.server.level.ChunkHolder {
            net.minecraft.world.level.chunk.ChunkAccess startsChunk;

            StubChunkHolder() {
                super(null, 0, null, null, null, null);
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunkIfPresent(
                net.minecraft.world.level.chunk.status.ChunkStatus status
            ) {
                if (status == net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS) {
                    return startsChunk;
                }
                return null;
            }

            @Override
            public java.util.concurrent.CompletableFuture<net.minecraft.server.level.ChunkResult<net.minecraft.world.level.chunk.ChunkAccess>>
            scheduleChunkGenerationTask(
                net.minecraft.world.level.chunk.status.ChunkStatus status,
                net.minecraft.server.level.ChunkMap map
            ) {
                throw new AssertionError("i1097: unexpected scheduleChunkGenerationTask(" + status + ")");
            }
        }

        private static final class StubChunkMap extends net.minecraft.server.level.ChunkMap {
            Map<Long, net.minecraft.server.level.ChunkHolder> holders;

            StubChunkMap() {
                super(null, null, null, null, null, null, null, null, null, null, 0, false);
            }

            @Override
            public net.minecraft.server.level.ChunkHolder getUpdatingChunkIfPresent(long packed) {
                return holders.get(packed);
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("i1097: unexpected synchronous getChunk(" + cx + ", " + cz + ", " + status + ", " + load + ")");
            }

            @Override
            public java.util.concurrent.CompletableFuture<net.minecraft.server.level.ChunkResult<net.minecraft.world.level.chunk.ChunkAccess>>
            getChunkFuture(int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load) {
                throw new AssertionError("i1097: unexpected getChunkFuture(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubServerLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            StubChunkCache cache;
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf;
            net.minecraft.core.RegistryAccess regAccess;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;

            StubServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.MinecraftServer getServer() { return srv; }
            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.world.level.chunk.PalettedContainerFactory palettedContainerFactory() { return pcf; }
            @Override public net.minecraft.core.RegistryAccess registryAccess() { return regAccess; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }
            @Override public LevelChunk getChunkAt(BlockPos pos) {
                throw new AssertionError("i1097: unexpected getChunkAt(" + pos + ")");
            }
        }

        private static final class EmptyStubChunk extends LevelChunk {
            EmptyStubChunk(net.minecraft.world.level.Level lvl, net.minecraft.world.level.ChunkPos pos) {
                super(lvl, pos);
            }

            @Override public boolean isEmpty() { return true; }
        }

        private static net.minecraft.world.level.chunk.ProtoChunk newProto(
            StubServerLevel lvl,
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf,
            int cx,
            int cz,
            net.minecraft.world.level.chunk.status.ChunkStatus status
        ) {
            var proto = new net.minecraft.world.level.chunk.ProtoChunk(
                new net.minecraft.world.level.ChunkPos(cx, cz),
                net.minecraft.world.level.chunk.UpgradeData.EMPTY,
                lvl,
                pcf,
                null);
            proto.setPersistedStatus(status);
            return proto;
        }

        private static LevelChunk newFullChunk(
            StubServerLevel lvl,
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf,
            int cx,
            int cz
        ) {
            return new LevelChunk(lvl, newProto(lvl, pcf, cx, cz, net.minecraft.world.level.chunk.status.ChunkStatus.FULL), null);
        }

        private static net.minecraft.world.level.levelgen.structure.StructureStart makeStart(
            net.minecraft.world.level.levelgen.structure.Structure st,
            int cx,
            int cz,
            net.minecraft.world.level.levelgen.structure.BoundingBox... boxes
        ) {
            List<net.minecraft.world.level.levelgen.structure.StructurePiece> pieces = new ArrayList<>(boxes.length);
            for (var b : boxes) {
                pieces.add(new StubPiece(b));
            }
            return new net.minecraft.world.level.levelgen.structure.StructureStart(
                st,
                new net.minecraft.world.level.ChunkPos(cx, cz),
                0,
                new net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer(pieces));
        }

        private static int call(
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter ad,
            int dim, int x, int y, int z, boolean pieces, int maxOut,
            byte[] out, int outCap
        ) {
            byte[] req = structuresAtReq(dim, x, y, z, pieces ? WorldGenCodec.STRUCTURES_AT_FLAG_PIECES : 0, maxOut);
            return Mc264StagedChunkGen.handleSyncCall(
                srv, ad, WorldGenCodec.SYNC_OP_STRUCTURES_AT, req, req.length, out, outCap);
        }

        private static void checkEntry(
            byte[] out, int idx, long hash, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String label
        ) {
            int at = 4 + idx * WorldGenCodec.STRUCTURE_AT_BYTES;
            check(PlayerOpsCodec.le64(out, at) == hash, label + ": id_hash");
            check(PlayerOpsCodec.le32(out, at + 8) == minX, label + ": minX");
            check(PlayerOpsCodec.le32(out, at + 12) == minY, label + ": minY");
            check(PlayerOpsCodec.le32(out, at + 16) == minZ, label + ": minZ");
            check(PlayerOpsCodec.le32(out, at + 20) == maxX, label + ": maxX");
            check(PlayerOpsCodec.le32(out, at + 24) == maxY, label + ": maxY");
            check(PlayerOpsCodec.le32(out, at + 28) == maxZ, label + ": maxZ");
        }

        static void run() throws Exception {
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var biomeLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var biomeReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
            biomeReg.register(
                net.minecraft.world.level.biome.Biomes.PLAINS,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            biomeReg.freeze();
            var pcf = net.minecraft.world.level.chunk.PalettedContainerFactory.create(biomeReg);

            // Pick two IDs spanning the signed 64-bit boundary so unsigned Xxh64 ordering is exercised.
            String loId = null;
            String hiId = null;
            for (int i = 0; i < 64 && (loId == null || hiId == null); i++) {
                String cand = "mymod:struct_" + i;
                long h = Xxh64.hash(cand);
                if (h >= 0L && loId == null) loId = cand;
                if (h < 0L && hiId == null) hiId = cand;
            }
            check(loId != null && hiId != null, "i1097: found positive and negative signed Xxh64 IDs");
            long loH = Xxh64.hash(loId);
            long hiH = Xxh64.hash(hiId);
            check(Long.compareUnsigned(loH, hiH) < 0 && loH > hiH, "i1097: unsigned order differs from signed");

            var structReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.levelgen.structure.Structure>(
                net.minecraft.core.registries.Registries.STRUCTURE, com.mojang.serialization.Lifecycle.stable());
            var village = new StubStructure();
            var fortress = new StubStructure();
            var mineshaft = new StubStructure();
            var loStruct = new StubStructure();
            var hiStruct = new StubStructure();
            structReg.register(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "village_plains")),
                village, net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.register(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "fortress")),
                fortress, net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.register(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "mineshaft")),
                mineshaft, net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.register(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.Identifier.parse(loId)),
                loStruct, net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.register(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.Identifier.parse(hiId)),
                hiStruct, net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.freeze();

            long villageH = Xxh64.hash("minecraft:village_plains");
            long fortressH = Xxh64.hash("minecraft:fortress");
            long mineshaftH = Xxh64.hash("minecraft:mineshaft");

            var regAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of(biomeReg, structReg));

            Path tmp = Files.createTempDirectory("marrow-mc264-i1097-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field stoppingField = Mc264Adapter.class.getDeclaredField("serverStopping");
            stoppingField.setAccessible(true);
            Field stoppedField = Mc264Adapter.class.getDeclaredField("serverStopped");
            stoppedField.setAccessible(true);
            Field targetField = Mc264Adapter.class.getDeclaredField("activeChunkGenTarget");
            targetField.setAccessible(true);
            Field chunkMapField = net.minecraft.server.level.ServerChunkCache.class.getDeclaredField("chunkMap");
            chunkMapField.setAccessible(true);
            Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
            threadField.setAccessible(true);
            Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
            levelsField.setAccessible(true);
            Field activeStageField = Mc264StagedChunkGen.class.getDeclaredField("ACTIVE_STAGE");
            activeStageField.setAccessible(true);
            @SuppressWarnings("unchecked")
            ThreadLocal<Mc264StagedChunkGen.ActiveStage> activeStageTl =
                (ThreadLocal<Mc264StagedChunkGen.ActiveStage>) activeStageField.get(null);

            try {
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                Field uf = unsafeCls.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

                var server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                threadField.set(server, Thread.currentThread());

                StubChunkMap owMap = (StubChunkMap) alloc.invoke(unsafe, StubChunkMap.class);
                owMap.holders = new HashMap<>();
                StubChunkCache owCache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
                owCache.loaded = new HashMap<>();
                chunkMapField.set(owCache, owMap);
                StubServerLevel overworld = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
                overworld.srv = server;
                overworld.cache = owCache;
                overworld.pcf = pcf;
                overworld.regAccess = regAccess;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                Map<Object, Object> levels = new LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
                levelsField.set(server, levels);
                serverField.set(adapter, server);

                // Chunk (0, 0) holds a 2-piece village: [0..3, 60..65, 0..3] and [8..10, 60..65, 0..3].
                // Outer box is [0..10, 60..65, 0..3]; (5, 62, 1) is in the gap; (15, 62, 1) is outside in the same chunk.
                LevelChunk c00 = newFullChunk(overworld, pcf, 0, 0);
                var vStart = makeStart(village, 0, 0,
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(0, 60, 0, 3, 65, 3),
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(8, 60, 0, 10, 65, 3));
                c00.setStartForStructure(village, vStart);
                c00.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(0, 0));
                // Also reference an unloaded neighbor (9, 9) and an EMPTY-only holder (8, 8) and a corrupt MIN_VALUE pos.
                c00.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(9, 9));
                c00.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(8, 8));
                c00.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(Integer.MIN_VALUE, 0));
                StubChunkHolder emptyHolder = (StubChunkHolder) alloc.invoke(unsafe, StubChunkHolder.class);
                emptyHolder.startsChunk = null;
                owMap.holders.put(net.minecraft.world.level.ChunkPos.pack(8, 8), emptyHolder);

                // Neighbor (1, 0) is NOT FULL; it is only present at STRUCTURE_STARTS via ChunkHolder.
                var p10 = newProto(overworld, pcf, 1, 0,
                    net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS);
                var fStart = makeStart(fortress, 1, 0,
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(2, 50, 0, 20, 70, 10));
                p10.setStartForStructure(fortress, fStart);
                StubChunkHolder startsHolder = (StubChunkHolder) alloc.invoke(unsafe, StubChunkHolder.class);
                startsHolder.startsChunk = p10;
                owMap.holders.put(net.minecraft.world.level.ChunkPos.pack(1, 0), startsHolder);
                c00.addReferenceForStructure(fortress, net.minecraft.world.level.ChunkPos.pack(1, 0));

                // Neighbor (-1, -1) is FULL and holds a negative-coord mineshaft + unsigned-sort/dedup test.
                LevelChunk cNeg = newFullChunk(overworld, pcf, -1, -1);
                var mStart = makeStart(mineshaft, -1, -1,
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(-12, 10, -12, -4, 20, -4));
                cNeg.setStartForStructure(mineshaft, mStart);
                cNeg.addReferenceForStructure(mineshaft, net.minecraft.world.level.ChunkPos.pack(-1, -1));

                // Chunk (2, 0) and (2, 1) and (2, 2) test unsigned hash ordering, tie-break by min coords, and dedup.
                LevelChunk c20 = newFullChunk(overworld, pcf, 2, 0);
                LevelChunk c21 = newFullChunk(overworld, pcf, 2, 1);
                LevelChunk c22 = newFullChunk(overworld, pcf, 2, 2);
                var loBoxB = new net.minecraft.world.level.levelgen.structure.BoundingBox(32, 60, 0, 40, 70, 8);
                var loBoxA = new net.minecraft.world.level.levelgen.structure.BoundingBox(30, 60, 0, 40, 70, 8);
                var hiBox = new net.minecraft.world.level.levelgen.structure.BoundingBox(33, 60, 0, 40, 70, 8);
                c20.setStartForStructure(loStruct, makeStart(loStruct, 2, 0, loBoxB));
                c21.setStartForStructure(loStruct, makeStart(loStruct, 2, 1, loBoxA));
                // Duplicate box in c22 for loStruct should be deduplicated.
                c22.setStartForStructure(loStruct, makeStart(loStruct, 2, 2, loBoxA));
                c20.setStartForStructure(hiStruct, makeStart(hiStruct, 2, 0, hiBox));
                c20.addReferenceForStructure(hiStruct, net.minecraft.world.level.ChunkPos.pack(2, 0));
                c20.addReferenceForStructure(loStruct, net.minecraft.world.level.ChunkPos.pack(2, 0));
                c20.addReferenceForStructure(loStruct, net.minecraft.world.level.ChunkPos.pack(2, 1));
                c20.addReferenceForStructure(loStruct, net.minecraft.world.level.ChunkPos.pack(2, 2));

                owCache.loaded.put(c00.getPos().pack(), c00);
                owCache.loaded.put(cNeg.getPos().pack(), cNeg);
                owCache.loaded.put(c20.getPos().pack(), c20);
                owCache.loaded.put(c21.getPos().pack(), c21);
                owCache.loaded.put(c22.getPos().pack(), c22);
                owCache.loaded.put(net.minecraft.world.level.ChunkPos.pack(5, 5),
                    new EmptyStubChunk(overworld, new net.minecraft.world.level.ChunkPos(5, 5)));

                // Verify parity with vanilla StructureManager.structureHasPieceAt.
                var vanillaSm = new net.minecraft.world.level.StructureManager(null, null, null);
                check(vanillaSm.structureHasPieceAt(1, 62, 1, vStart)
                    == Mc264StagedChunkGen.structureHasPieceAt(vStart.getPieces(), 1, 62, 1),
                    "i1097: matches StructureManager.structureHasPieceAt (inside)");
                check(!vanillaSm.structureHasPieceAt(5, 62, 1, vStart)
                    && !Mc264StagedChunkGen.structureHasPieceAt(vStart.getPieces(), 5, 62, 1),
                    "i1097: matches StructureManager.structureHasPieceAt (gap)");

                byte[] out = new byte[4 + WorldGenCodec.STRUCTURES_AT_MAX * WorldGenCodec.STRUCTURE_AT_BYTES];

                // 1. Same chunk (0, 0), 15 blocks outside village & fortress -> 0.
                check(call(server, adapter, 0, 15, 62, 15, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0,
                    "i1097: outside box in same chunk returns 0");

                // 2. Inclusive corner (0, 60, 0): inside village piece 1, outside fortress (minX=2).
                check(call(server, adapter, 0, 0, 60, 0, true, 16, out, out.length) == 36
                    && PlayerOpsCodec.le32(out, 0) == 1,
                    "i1097: inclusive corner hits village with pieces=true");
                checkEntry(out, 0, villageH, 0, 60, 0, 10, 65, 3, "i1097: village corner");

                // 3. Gap (5, 62, 1): inside village outer box AND fortress (STRUCTURE_STARTS neighbor).
                //    pieces=false -> both (sorted unsigned); pieces=true -> fortress only!
                check(call(server, adapter, 0, 5, 62, 1, false, 16, out, out.length) == 68
                    && PlayerOpsCodec.le32(out, 0) == 2,
                    "i1097: gap with pieces=false returns village + STRUCTURE_STARTS fortress");
                long firstH = Long.compareUnsigned(villageH, fortressH) < 0 ? villageH : fortressH;
                long secondH = firstH == villageH ? fortressH : villageH;
                check(PlayerOpsCodec.le64(out, 4) == firstH && PlayerOpsCodec.le64(out, 36) == secondH,
                    "i1097: village and fortress sorted unsigned");
                check(call(server, adapter, 0, 5, 62, 1, true, 16, out, out.length) == 36
                    && PlayerOpsCodec.le32(out, 0) == 1,
                    "i1097: gap with pieces=true excludes village and keeps fortress");
                checkEntry(out, 0, fortressH, 2, 50, 0, 20, 70, 10, "i1097: fortress from STRUCTURE_STARTS holder");

                // 4. Negative coordinates: inside (-12, 10, -12) and 1 block outside (-13, 10, -12).
                check(call(server, adapter, 0, -12, 10, -12, true, 16, out, out.length) == 36
                    && PlayerOpsCodec.le32(out, 0) == 1,
                    "i1097: negative coords inclusive hit");
                checkEntry(out, 0, mineshaftH, -12, 10, -12, -4, 20, -4, "i1097: mineshaft");
                check(call(server, adapter, 0, -13, 10, -12, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0,
                    "i1097: negative coords 1 block outside misses");

                // 5. Unsigned hash sort, min-coord tie-break, dedup, and truncation (reqMax, outCap, 0xFFFFFFFF).
                check(call(server, adapter, 0, 35, 65, 4, false, -1, out, out.length) == 4 + 3 * 32
                    && PlayerOpsCodec.le32(out, 0) == 3,
                    "i1097: unsigned reqMax=0xFFFFFFFF clamps to max and deduplicates 4 -> 3");
                checkEntry(out, 0, loH, 30, 60, 0, 40, 70, 8, "i1097: sort[0] loBoxA");
                checkEntry(out, 1, loH, 32, 60, 0, 40, 70, 8, "i1097: sort[1] loBoxB");
                checkEntry(out, 2, hiH, 33, 60, 0, 40, 70, 8, "i1097: sort[2] hiBox");

                check(call(server, adapter, 0, 35, 65, 4, false, 2, out, out.length) == 4 + 2 * 32
                    && PlayerOpsCodec.le32(out, 0) == 2,
                    "i1097: reqMax=2 keeps lexicographically smallest 2");
                checkEntry(out, 0, loH, 30, 60, 0, 40, 70, 8, "i1097: trunc[0]");
                checkEntry(out, 1, loH, 32, 60, 0, 40, 70, 8, "i1097: trunc[1]");

                check(call(server, adapter, 0, 35, 65, 4, false, 16, out, 40) == 36
                    && PlayerOpsCodec.le32(out, 0) == 1,
                    "i1097: outCap=40 fits 1 entry");
                check(call(server, adapter, 0, 35, 65, 4, false, 0, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0,
                    "i1097: reqMax=0 returns 0");

                // 6. Unloaded query chunk, empty chunk, unknown dim, out-of-range x/z.
                check(call(server, adapter, 0, 1000, 64, 1000, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: unloaded chunk returns 0");
                check(call(server, adapter, 0, 80, 64, 80, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: empty chunk returns 0");
                check(call(server, adapter, 99, 0, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: unknown dim returns 0");
                check(call(server, adapter, 0, Integer.MAX_VALUE, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: invalid chunk coord returns 0");

                // 7. Guards: null server, off-thread, stopping, stopped.
                check(call(null, adapter, 0, 0, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: null server returns 0");
                threadField.set(server, new Thread("i1097-other"));
                check(call(server, adapter, 0, 0, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: off-thread returns 0");

                // 8. ACTIVE_STAGE (HOOK_CHUNK_DECORATE) on a worker thread reads center chunk without touching ServerChunkCache.
                var stageProto = newProto(overworld, pcf, 4, 4,
                    net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_REFERENCES);
                stageProto.setStartForStructure(village, makeStart(village, 4, 4,
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(64, 60, 64, 70, 70, 70)));
                stageProto.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(4, 4));
                stageProto.addReferenceForStructure(fortress, net.minecraft.world.level.ChunkPos.pack(9, 9));
                activeStageTl.set(new Mc264StagedChunkGen.ActiveStage(
                    overworld, 0, null, stageProto, WorldGenCodec.CHUNK_STAGE_RAW_GEN));
                try {
                    check(call(server, adapter, 0, 66, 65, 66, true, 16, out, out.length) == 36
                        && PlayerOpsCodec.le32(out, 0) == 1,
                        "i1097: ACTIVE_STAGE worker reads center chunk without touching ServerChunkCache");
                    checkEntry(out, 0, villageH, 64, 60, 64, 70, 70, 70, "i1097: staged village");
                    check(call(server, adapter, -1, 66, 65, 66, false, 16, out, out.length) == 4
                        && PlayerOpsCodec.le32(out, 0) == 0,
                        "i1097: ACTIVE_STAGE rejects other dimension");
                    // Chunk below STRUCTURE_REFERENCES fails closed.
                    stageProto.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS);
                    check(call(server, adapter, 0, 66, 65, 66, false, 16, out, out.length) == 4
                        && PlayerOpsCodec.le32(out, 0) == 0,
                        "i1097: query chunk below STRUCTURE_REFERENCES returns 0");
                } finally {
                    activeStageTl.remove();
                }

                threadField.set(server, Thread.currentThread());
                // 9. HOOK_CHUNK_GEN activeChunkGenTarget (not yet in getChunkNow).
                LevelChunk genChunk = newFullChunk(overworld, pcf, 6, 6);
                genChunk.setStartForStructure(village, makeStart(village, 6, 6,
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(96, 60, 96, 100, 65, 100)));
                genChunk.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(6, 6));
                targetField.set(adapter, genChunk);
                check(call(server, adapter, 0, 98, 62, 98, false, 16, out, out.length) == 36
                    && PlayerOpsCodec.le32(out, 0) == 1,
                    "i1097: activeChunkGenTarget readable during HOOK_CHUNK_GEN");
                targetField.set(adapter, null);

                stoppingField.setBoolean(adapter, true);
                check(call(server, adapter, 0, 0, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: serverStopping returns 0");
                stoppingField.setBoolean(adapter, false);
                stoppedField.setBoolean(adapter, true);
                check(call(server, adapter, 0, 0, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: serverStopped returns 0");
                stoppedField.setBoolean(adapter, false);
            } finally {
                activeStageTl.remove();
                targetField.set(adapter, null);
                stoppingField.setBoolean(adapter, false);
                stoppedField.setBoolean(adapter, false);
                serverField.set(adapter, null);
                rt.shutdown();
                SetBiomeRuntime.deleteRecursive(tmp);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        testConstantsAndHooks();
        testSetBiomeBytecodeInvariants();
        testSetSignTextBytecodeInvariants();
        testStructuresAtBytecodeInvariants();
        boolean rt = hasRuntimeCp();
        if (rt) {
            testRuntimeBehavior();
            SetBiomeRuntime.run();
            SetSignTextRuntime.run();
            StructuresAtRuntime.run();
        }
        System.out.println("[Mc264PillarTPr2Test] PASS (" + checks + " checks, runtimeCp=" + rt + ")");
    }
}