package com.marrow.mc264;

import com.marrow.hostcore.NativeBackend;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Answers {@code Entity.collide} on the server from the runtime's own copy of the block shapes.
 *
 * <p>The answer is the game's answer, bit for bit. Whatever the copy cannot know is left to the
 * game: a null answer makes the hook step aside. That covers the world border, solid entities such
 * as boats, minecarts, mobs that stand on fluid, blocks whose shape depends on who asks, and
 * chunks that are not loaded.
 *
 * <p>A section is copied the first time something moves through it. From then on every block change
 * goes to the copy in the same call that changed the block, so a later move never sees old blocks.
 *
 * <p>Off unless the game starts with {@code -Dmarrow.moves=true}.
 */
public final class EntityMoves {
    static final boolean ENABLED = Boolean.getBoolean("marrow.moves");

    /** Shape id of a state the game has to answer for. Never given out by the runtime. */
    private static final int ASK_GAME = 0xFFFF;
    private static final int CUBE = 1;
    private static final int SECTION_BLOCKS = 16 * 16 * 16;
    private static final int MOST_LEVELS = 1024;
    private static final int MOST_CUTS = 33;
    private static final int MOST_CELLS = 32 * 32 * 32;
    /** A move of a few blocks meets at most this many sections. */
    private static final int MOST_FILLS = 64;

    private static final int DONE = 1;
    private static final int MISSING = 2;

    private static final long MOVE_BYTES = 128;
    private static final long CUT_BYTES = 3L * MOST_CUTS * Double.BYTES;

    private static final int STANDS_ON_FLUID = 1;
    private static final int PICKS_COLLISIONS = 2;
    private static final int IS_SOLID = 4;

    private static final ClassValue<Integer> TRAITS = new ClassValue<>() {
        @Override
        protected Integer computeValue(Class<?> type) {
            int traits = 0;
            if (LivingEntity.class.isAssignableFrom(type)
                && overrides(type, LivingEntity.class, "canStandOnFluid", FluidState.class)) {
                traits |= STANDS_ON_FLUID;
            }
            if (overrides(type, Entity.class, "canCollideWith", Entity.class)) {
                traits |= PICKS_COLLISIONS;
            }
            if (overrides(type, Entity.class, "canBeCollidedWith", Entity.class)) {
                traits |= IS_SOLID;
            }
            return traits;
        }
    };

    private static final class LevelState {
        final int id;
        /** Tracked entities whose class can be solid. While zero, no move has to look for them. */
        int solid;
        /** Widest section Y range stored for this level, including air markers past build height. */
        int seenMinY = Integer.MAX_VALUE;
        int seenMaxY = Integer.MIN_VALUE;

        LevelState(int id) {
            this.id = id;
        }
    }

    // One server at a time, and only its own thread mutates the state below. The four volatile
    // fields are read before the thread check in hooks that other threads can also enter.
    private static volatile MinecraftServer server;
    private static volatile Thread serverThread;
    /** The server that has stopped or cannot use move worlds (weak so teardown can GC it). */
    private static volatile WeakReference<MinecraftServer> closed;
    private static NativeBackend backend;
    private static volatile long world;
    private static final Map<ServerLevel, LevelState> LEVELS = new IdentityHashMap<>();
    private static ServerLevel lastLevel;
    private static LevelState lastState;

    /** Chunks changed from another thread; the server thread forgets their sections before the next move. */
    private static final ConcurrentLinkedQueue<LevelChunk> STALE = new ConcurrentLinkedQueue<>();
    private static volatile boolean hasStale;

    /** Shape id plus one for each block state id; zero where it was not looked up yet. */
    private static int[] shapes = new int[0];
    private static final Map<String, Integer> SHAPE_IDS = new HashMap<>();
    private static final short[] IDS = new short[SECTION_BLOCKS];

    private static MemorySegment memory;
    private static long memoryAddr;

    private EntityMoves() {}

    /** Hook at the head of {@code Entity.collide}. Null leaves the move to the game. */
    public static Vec3 collide(Entity entity, Vec3 move) {
        // Kept tiny so the JIT always inlines and folds this call away when disabled.
        if (!ENABLED) {
            return null;
        }
        return collideEnabled(entity, move);
    }

    private static Vec3 collideEnabled(Entity entity, Vec3 move) {
        if (!(entity.level() instanceof ServerLevel level)) {
            return null;
        }
        MinecraftServer srv = level.getServer();
        if (srv == null || isClosed(srv)) {
            return null;
        }
        Thread cur = Thread.currentThread();
        if (srv == server ? cur != serverThread : cur != srv.getRunningThread()) {
            return null;
        }
        if (move.lengthSqr() == 0.0) {
            return move;
        }
        LevelState state = stateOf(srv, level);
        if (state == null || !open(srv)) {
            return null;
        }
        AABB box = entity.getBoundingBox();
        double reach = Math.max(1.0, Math.max(
            box.getXsize() + Math.abs(move.x), box.getZsize() + Math.abs(move.z)));
        // Read directly so mid-tick border changes take effect at once; negate so NaN bails out.
        WorldBorder border = level.getWorldBorder();
        double margin = 2.0 * reach + 1.0;
        double ex = entity.getX();
        double ez = entity.getZ();
        if (!(ex - border.getMinX() >= margin && border.getMaxX() - ex >= margin
            && ez - border.getMinZ() >= margin && border.getMaxZ() - ez >= margin)) {
            return null;
        }
        int traits = TRAITS.get(entity.getClass());
        if ((traits & STANDS_ON_FLUID) != 0 || Mc264EntityTraits.hasFluidWalkTrait(entity)
            || Mc264EntityTraits.hasPhaseWallsTrait(entity) || entity instanceof AbstractMinecart) {
            return null;
        }
        float step = entity.maxUpStep();
        if ((state.solid > 0 || (traits & PICKS_COLLISIONS) != 0)
            && !level.getEntityCollisions(entity, box.expandTowards(move).expandTowards(0.0, step, 0.0)).isEmpty()) {
            return null;
        }
        if (hasStale) {
            dropStale();
        }
        MemorySegment m = memory;
        put(m, 0, box.minX);
        put(m, 1, box.minY);
        put(m, 2, box.minZ);
        put(m, 3, box.maxX);
        put(m, 4, box.maxY);
        put(m, 5, box.maxZ);
        put(m, 6, move.x);
        put(m, 7, move.y);
        put(m, 8, move.z);
        put(m, 9, step);
        put(m, 10, entity.onGround() ? 1.0 : 0.0);
        put(m, 11, state.id);
        for (int fills = 0; fills <= MOST_FILLS; fills++) {
            int answer = backend.move(world, memoryAddr);
            if (answer == DONE) {
                double rx = get(m, 12);
                double ry = get(m, 13);
                double rz = get(m, 14);
                if (Double.doubleToRawLongBits(rx) == Double.doubleToRawLongBits(move.x)
                    && Double.doubleToRawLongBits(ry) == Double.doubleToRawLongBits(move.y)
                    && Double.doubleToRawLongBits(rz) == Double.doubleToRawLongBits(move.z)) {
                    return move;
                }
                return new Vec3(rx, ry, rz);
            }
            if (answer != MISSING || !fill(level, state, (int) get(m, 12), (int) get(m, 13), (int) get(m, 14))) {
                return null;
            }
        }
        return null;
    }

    /** Hook right after a loaded chunk changed one of its blocks. */
    public static void onBlockSet(LevelChunk chunk, BlockPos pos, BlockState now) {
        if (!ENABLED || world == 0L || !(chunk.getLevel() instanceof ServerLevel level)) {
            return;
        }
        MinecraftServer srv = level.getServer();
        if (srv == null || srv != server) {
            return;
        }
        if (Thread.currentThread() != serverThread) {
            STALE.add(chunk);
            hasStale = true;
            return;
        }
        LevelState state = stateOf(srv, level);
        if (state != null) {
            int wx = (chunk.getPos().x() << 4) | (pos.getX() & 15);
            int wz = (chunk.getPos().z() << 4) | (pos.getZ() & 15);
            backend.moveBlock(world, state.id, wx, pos.getY(), wz, shapeOf(now));
        }
    }

    /** A chunk was loaded or unloaded: what was copied from the one before it at that place is void. */
    static void onChunkSetLoaded(LevelChunk chunk) {
        if (!ENABLED || world == 0L || !(chunk.getLevel() instanceof ServerLevel level)) {
            return;
        }
        MinecraftServer srv = level.getServer();
        if (srv == null || srv != server) {
            return;
        }
        if (Thread.currentThread() != serverThread) {
            STALE.add(chunk);
            hasStale = true;
        } else {
            drop(level, chunk.getPos().x(), chunk.getPos().z());
        }
    }

    /** Hook at the head of {@code OreFeature.place}, the one feature that writes past the chunk. */
    public static void onOrePlace(LevelAccessor access, BlockPos origin) {
        if (!ENABLED || world == 0L || !(access instanceof ServerLevel level)) {
            return;
        }
        MinecraftServer srv = level.getServer();
        if (srv == null || srv != server || Thread.currentThread() != serverThread) {
            return;
        }
        int cx = SectionPos.blockToSectionCoord(origin.getX());
        int cz = SectionPos.blockToSectionCoord(origin.getZ());
        for (int x = cx - 2; x <= cx + 2; x++) {
            for (int z = cz - 2; z <= cz + 2; z++) {
                drop(level, x, z);
            }
        }
    }

    /** Hook when a server level starts to track an entity. */
    public static void onTrackingStart(Entity entity) {
        countSolid(entity, 1);
    }

    /** Hook when a server level stops tracking an entity. */
    public static void onTrackingEnd(Entity entity) {
        countSolid(entity, -1);
    }

    private static void countSolid(Entity entity, int by) {
        if (!ENABLED || (TRAITS.get(entity.getClass()) & IS_SOLID) == 0
            || !(entity.level() instanceof ServerLevel level)) {
            return;
        }
        MinecraftServer srv = level.getServer();
        if (srv == null || isClosed(srv)) {
            return;
        }
        Thread cur = Thread.currentThread();
        if (srv == server ? cur != serverThread : cur != srv.getRunningThread()) {
            return;
        }
        LevelState state = stateOf(srv, level);
        if (state != null) {
            int next = state.solid + by;
            state.solid = Math.max(0, next);
        }
    }

    /** The server has stopped: gives back the native memory. */
    static void stop(MinecraftServer srv) {
        if (!ENABLED) {
            return;
        }
        MinecraftServer cur = server;
        if (srv != null && cur != null && srv != cur) {
            return;
        }
        closed = srv != null ? new WeakReference<>(srv) : null;
        forget();
    }

    private static boolean isClosed(MinecraftServer srv) {
        WeakReference<MinecraftServer> ref = closed;
        return ref != null && ref.get() == srv;
    }

    private static void forget() {
        long w = world;
        NativeBackend b = backend;
        world = 0L;
        backend = null;
        if (w != 0L && b != null) {
            b.moveFree(w);
        }
        server = null;
        serverThread = null;
        lastLevel = null;
        lastState = null;
        LEVELS.clear();
        STALE.clear();
        hasStale = false;
        SHAPE_IDS.clear();
        shapes = new int[0];
    }

    private static LevelState stateOf(MinecraftServer srv, ServerLevel level) {
        if (level == lastLevel) {
            return lastState;
        }
        if (srv != server) {
            forget();
            serverThread = srv.getRunningThread();
            server = srv;
            closed = null;
        }
        LevelState state = LEVELS.get(level);
        if (state == null) {
            if (LEVELS.size() >= MOST_LEVELS) {
                return null;
            }
            state = new LevelState(LEVELS.size());
            LEVELS.put(level, state);
        }
        lastLevel = level;
        lastState = state;
        return state;
    }

    /** Makes the native copy on the first move. A runtime without one closes the matter for this server. */
    private static boolean open(MinecraftServer srv) {
        if (world != 0L) {
            return true;
        }
        Mc264Adapter adapter = Mc264Adapter.active();
        if (adapter == null) {
            return false;
        }
        NativeBackend b = adapter.runtime().backend();
        if (b == null || !b.isBound()) {
            return false;
        }
        if (memory == null) {
            memory = Arena.global().allocate(MOVE_BYTES + CUT_BYTES + MOST_CELLS, 64);
            memoryAddr = memory.address();
        }
        long created = b.moveNew();
        if (created == 0L) {
            closed = new WeakReference<>(srv);
            return false;
        }
        backend = b;
        world = created;
        return true;
    }

    private static void drop(ServerLevel level, int x, int z) {
        LevelState state = LEVELS.get(level);
        if (state != null) {
            int minY = Math.min(level.getMinSectionY(), state.seenMinY);
            int maxY = Math.max(level.getMaxSectionY(), state.seenMaxY);
            backend.moveDrop(world, state.id, x, z, minY, maxY);
        }
    }

    private static void dropStale() {
        hasStale = false;
        for (LevelChunk chunk = STALE.poll(); chunk != null; chunk = STALE.poll()) {
            if (chunk.getLevel() instanceof ServerLevel level) {
                drop(level, chunk.getPos().x(), chunk.getPos().z());
            }
        }
    }

    private static boolean fill(ServerLevel level, LevelState state, int x, int y, int z) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
        if (chunk == null) {
            return false;
        }
        int index = level.getSectionIndexFromSectionY(y);
        LevelChunkSection[] sections = chunk.getSections();
        boolean ok;
        // Above and below the world there is only air, whatever the chunk does.
        if (index < 0 || index >= sections.length || sections[index].hasOnlyAir()) {
            ok = backend.moveSection(world, state.id, x, y, z, memoryAddr, 0);
        } else {
            LevelChunkSection section = sections[index];
            BlockState last = null;
            int id = 0;
            boolean any = false;
            // The runtime's block order: y, then z, then x.
            for (int i = 0; i < SECTION_BLOCKS; i++) {
                BlockState now = section.getBlockState(i & 15, i >> 8, (i >> 4) & 15);
                if (now != last) {
                    last = now;
                    id = shapeOf(now);
                    any |= id != 0;
                }
                IDS[i] = (short) id;
            }
            if (any) {
                long at = MOVE_BYTES + CUT_BYTES;
                MemorySegment.copy(IDS, 0, memory, ValueLayout.JAVA_SHORT, at, SECTION_BLOCKS);
                ok = backend.moveSection(world, state.id, x, y, z, memoryAddr + at, SECTION_BLOCKS);
            } else {
                ok = backend.moveSection(world, state.id, x, y, z, memoryAddr, 0);
            }
        }
        if (ok) {
            if (y < state.seenMinY) {
                state.seenMinY = y;
            }
            if (y > state.seenMaxY) {
                state.seenMaxY = y;
            }
        }
        return ok;
    }

    private static int shapeOf(BlockState state) {
        int key = Block.BLOCK_STATE_REGISTRY.getId(state);
        if (key < 0) {
            return ASK_GAME;
        }
        if (key >= shapes.length) {
            shapes = Arrays.copyOf(shapes, Math.max(key + 1, Block.BLOCK_STATE_REGISTRY.size()));
        }
        int known = shapes[key];
        if (known == 0) {
            known = readShape(state) + 1;
            shapes[key] = known;
        }
        return known - 1;
    }

    private static int readShape(BlockState state) {
        // Solid only for those that stand on fluid, and those moves never get here.
        Block block = state.getBlock();
        if (block.getClass() == LiquidBlock.class) {
            return 0;
        }
        if (block.hasDynamicShape()) {
            return ASK_GAME;
        }
        Asked asked = new Asked();
        VoxelShape shape;
        try {
            shape = state.getCollisionShape(asked, BlockPos.ZERO, asked.context);
        } catch (RuntimeException e) {
            return ASK_GAME;
        }
        if (asked.any || shape == null) {
            return ASK_GAME;
        }
        if (shape.isEmpty()) {
            return 0;
        }
        if (state.hasOffsetFunction()) {
            return ASK_GAME;
        }
        return shape == Shapes.block() ? CUBE : addShape(shape);
    }

    private static int addShape(VoxelShape shape) {
        DoubleList xs = shape.getCoords(Direction.Axis.X);
        DoubleList ys = shape.getCoords(Direction.Axis.Y);
        DoubleList zs = shape.getCoords(Direction.Axis.Z);
        int nx = xs.size() - 1;
        int ny = ys.size() - 1;
        int nz = zs.size() - 1;
        if (nx <= 0 || ny <= 0 || nz <= 0 || Math.max(nx, Math.max(ny, nz)) >= MOST_CUTS) {
            return ASK_GAME;
        }
        byte[] cells = new byte[nx * ny * nz];
        boolean[] bad = new boolean[1];
        shape.forAllBoxes((x1, y1, z1, x2, y2, z2) -> {
            int ix1 = xs.indexOf(x1);
            int ix2 = xs.indexOf(x2);
            int iy1 = ys.indexOf(y1);
            int iy2 = ys.indexOf(y2);
            int iz1 = zs.indexOf(z1);
            int iz2 = zs.indexOf(z2);
            if (ix1 < 0 || ix2 < ix1 || iy1 < 0 || iy2 < iy1 || iz1 < 0 || iz2 < iz1) {
                bad[0] = true;
                return;
            }
            for (int x = ix1; x < ix2; x++) {
                for (int y = iy1; y < iy2; y++) {
                    for (int z = iz1; z < iz2; z++) {
                        cells[(x * ny + y) * nz + z] = 1;
                    }
                }
            }
        });
        if (bad[0]) {
            return ASK_GAME;
        }
        String key = xs + "/" + ys + "/" + zs + "/" + Arrays.toString(cells);
        Integer known = SHAPE_IDS.get(key);
        if (known != null) {
            return known;
        }
        long at = MOVE_BYTES;
        for (DoubleList cuts : new DoubleList[] {xs, ys, zs}) {
            for (int i = 0; i < cuts.size(); i++) {
                memory.set(ValueLayout.JAVA_DOUBLE, at, cuts.getDouble(i));
                at += Double.BYTES;
            }
        }
        long cellsAt = MOVE_BYTES + CUT_BYTES;
        MemorySegment.copy(cells, 0, memory, ValueLayout.JAVA_BYTE, cellsAt, cells.length);
        int id = backend.moveShape(
            world, memoryAddr + MOVE_BYTES, nx + 1, ny + 1, nz + 1, memoryAddr + cellsAt, cells.length);
        if (id <= CUBE || id >= ASK_GAME) {
            id = ASK_GAME;
        }
        SHAPE_IDS.put(key, id);
        return id;
    }

    private static void put(MemorySegment m, int index, double value) {
        m.set(ValueLayout.JAVA_DOUBLE, (long) index * Double.BYTES, value);
    }

    private static double get(MemorySegment m, int index) {
        return m.get(ValueLayout.JAVA_DOUBLE, (long) index * Double.BYTES);
    }

    private static boolean overrides(Class<?> type, Class<?> owner, String name, Class<?> argument) {
        try {
            return type.getMethod(name, argument).getDeclaringClass() != owner;
        } catch (NoSuchMethodException e) {
            return true;
        }
    }

    /** Stands in for the world and the mover, and notes whether a block's shape asks about either. */
    private static final class Asked implements BlockGetter {
        boolean any;
        final EntityCollisionContext context = new Context(this);

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            any = true;
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            any = true;
            return Blocks.AIR.defaultBlockState();
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            any = true;
            return Fluids.EMPTY.defaultFluidState();
        }

        @Override
        public int getHeight() {
            any = true;
            return 384;
        }

        @Override
        public int getMinY() {
            any = true;
            return -64;
        }
    }

    private static final class Context extends EntityCollisionContext {
        private final Asked asked;

        Context(Asked asked) {
            super(false, false, 0.0, ItemStack.EMPTY, false, null);
            this.asked = asked;
        }

        @Override
        public boolean isHoldingItem(Item item) {
            asked.any = true;
            return false;
        }

        @Override
        public boolean alwaysCollideWithFluid() {
            asked.any = true;
            return false;
        }

        @Override
        public boolean canStandOnFluid(FluidState above, FluidState fluid) {
            asked.any = true;
            return false;
        }

        @Override
        public boolean isDescending() {
            asked.any = true;
            return false;
        }

        @Override
        public boolean isAbove(VoxelShape shape, BlockPos pos, boolean otherwise) {
            asked.any = true;
            return otherwise;
        }

        @Override
        public Entity getEntity() {
            asked.any = true;
            return null;
        }

        @Override
        public boolean isPlacement() {
            asked.any = true;
            return false;
        }
    }
}
