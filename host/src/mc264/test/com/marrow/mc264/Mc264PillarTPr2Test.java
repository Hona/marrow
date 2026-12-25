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

    public static void main(String[] args) throws Exception {
        testConstantsAndHooks();
        testSetBiomeBytecodeInvariants();
        boolean rt = hasRuntimeCp();
        if (rt) {
            testRuntimeBehavior();
            SetBiomeRuntime.run();
        }
        System.out.println("[Mc264PillarTPr2Test] PASS (" + checks + " checks, runtimeCp=" + rt + ")");
    }
}