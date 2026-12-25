package com.marrow.mc264;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.ObjIntConsumer;
import java.util.function.ToIntFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

/**
 * One {@code Act.dig}: takes a ball or a beam out of the ground, or burns a cone of its surface.
 * Leaves what the player may not break: spawn protection, the world border and bedrock.
 *
 * <p>A front runs outwards and only the blocks between the old and the new front are looked at,
 * so the work of a dig is its volume once, and never more than a few milliseconds in a tick.
 * When there is much to dig the front slows down, as a real one would.
 */
final class Digging {
    /** Blocks that change in one tick at most: the client has to rebuild what they touch. */
    private static final int CHANGES_PER_TICK = 6000;
    static final int MOST_KINDS = 96;
    static final int MOST_STACKS = 48;
    private static final int MOST_FLOWS = 600;
    /** Clients only, no neighbor updates, no side effects of block entities, no {@code onPlace}. */
    private static final int SET_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE
        | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS | Block.UPDATE_SKIP_ON_PLACE;
    static final int MOST_DROPS_PER_ITEM = MOST_STACKS * 64;
    static final int DROP_NONE = 0;
    static final int DROP_OTHER = 1;
    static final int DROP_PRIORITY = 2;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final Map<Block, Boolean> ORES = new IdentityHashMap<>();

    /**
     * Resolved block-tag filter for one {@code Act.dig}. A {@code null} set means that field was
     * unset ({@code 0}); a non-null empty set means a known block tag with zero members.
     */
    record TagFilter(Set<Block> only, Set<Block> never, Set<Block> drops) {
        static final TagFilter NONE = new TagFilter(null, null, null);

        boolean allows(Block block) {
            return allows(only != null, only != null && only.contains(block),
                never != null && never.contains(block));
        }

        static boolean allows(boolean hasOnly, boolean inOnly, boolean inNever) {
            return (!hasOnly || inOnly) && !inNever;
        }

        boolean dropsTagged(Block block) {
            return drops != null && drops.contains(block);
        }

        /** Returns {@link #DROP_NONE}, {@link #DROP_OTHER}, or {@link #DROP_PRIORITY} for a dug block. */
        static int dropMode(boolean dropsBlocks, int flags, boolean isOre, boolean taggedDrop) {
            if (!dropsBlocks) {
                return DROP_NONE;
            }
            if (taggedDrop) {
                return DROP_PRIORITY;
            }
            if ((flags & 1) != 0 || ((flags & 2) != 0 && isOre)) {
                return DROP_OTHER;
            }
            return DROP_NONE;
        }

        /** Returns {@code true} when a detached dependent or cone-cleared non-solid block should drop. */
        static boolean dropsDependent(boolean dropsBlocks, boolean taggedDrop) {
            return dropsBlocks && taggedDrop;
        }
    }

    /**
     * Deterministic two-bucket drop accumulator. Items from blocks matching {@code Dig.drops} sit
     * in their own {@link #MOST_KINDS}-capped bucket and are emitted before {@code DIG_ORES} and
     * {@code DIG_DROPS} items under the {@link #MOST_STACKS} cap.
     */
    static final class DropBag<K> {
        private final Map<K, Integer> priority = new LinkedHashMap<>();
        private final Map<K, Integer> other = new LinkedHashMap<>();

        void add(K item, int count, boolean prioritized) {
            if (item == null || count <= 0) {
                return;
            }
            Map<K, Integer> bucket = prioritized ? priority : other;
            if (bucket.size() < MOST_KINDS || bucket.containsKey(item)) {
                bucket.merge(item, Math.min(count, MOST_DROPS_PER_ITEM),
                    (prev, add) -> (int) Math.min((long) prev + add, MOST_DROPS_PER_ITEM));
            }
        }

        boolean isEmpty() {
            return priority.isEmpty() && other.isEmpty();
        }

        void clear() {
            priority.clear();
            other.clear();
        }

        int emit(int maxStacks, ToIntFunction<K> maxStackSize, ObjIntConsumer<K> out) {
            int stacks = emitBucket(priority, 0, maxStacks, maxStackSize, out);
            return emitBucket(other, stacks, maxStacks, maxStackSize, out);
        }

        private static <K> int emitBucket(
            Map<K, Integer> bucket, int stacks, int maxStacks,
            ToIntFunction<K> maxStackSize, ObjIntConsumer<K> out
        ) {
            for (Map.Entry<K, Integer> e : bucket.entrySet()) {
                if (stacks >= maxStacks) {
                    break;
                }
                int max = Math.max(1, maxStackSize.applyAsInt(e.getKey()));
                int left = e.getValue();
                while (left > 0 && stacks < maxStacks) {
                    int n = Math.min(left, max);
                    left -= n;
                    stacks++;
                    out.accept(e.getKey(), n);
                }
            }
            return stacks;
        }
    }

    final int id;
    final int owner;
    final ServerPlayer player;
    final ServerLevel level;
    boolean cancelled;
    private final RandomSource random = RandomSource.create();
    private final Vec3 at;
    private final Vec3 dir;
    private final int shape;
    private final int flags;
    private final int crust;
    private final float radius;
    private final float length;
    private final float force;
    private final boolean dropsBlocks;
    private final ItemStack tool = new ItemStack(Items.DIAMOND_PICKAXE);
    private final float pace;
    private final float rough;
    private final int seed;
    /** Where the player stood, and the ground under them stays; {@code null} when all of it goes. */
    private final Vec3 spared;
    private final int throwsPerTick;
    private int throwsLeft;
    private int throwsNow;
    private int flows;

    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos side = new BlockPos.MutableBlockPos();
    private final TagFilter filter;
    private final DropBag<Item> drops = new DropBag<>();
    private LevelChunk chunk;
    private int chunkX = Integer.MIN_VALUE;
    private int chunkZ;

    private boolean finishing;
    private float front;
    private int gone;
    private int changes;

    Digging(WorldActs.Act a, int owner, ServerPlayer player, ServerLevel level, TagFilter filter) {
        this.id = a.id();
        this.owner = owner;
        this.player = player;
        this.level = level;
        this.filter = filter != null ? filter : TagFilter.NONE;
        at = a.at();
        shape = a.ints()[0];
        flags = a.ints()[1];
        crust = Math.clamp(a.ints()[2], 0, 3);
        double rawLen = a.to().length();
        length = (float) Math.min(rawLen, shape == 2 ? 128.0 : 256.0);
        dir = rawLen > 1.0e-3 ? a.to().scale(1.0 / rawLen) : new Vec3(0.0, 1.0, 0.0);
        radius = shape == 2
            ? Math.clamp(a.num()[0], 0.05f, (float) Math.PI)
            : Math.clamp(a.num()[0], 0.3f, shape == 1 ? 12.0f : 72.0f);
        // Bedrock, barriers and the like are far above this, and gives() also rejects destroySpeed < 0.
        force = Math.clamp(a.num()[1], 0.0f, 1200.0f);
        dropsBlocks = level.getGameRules().get(GameRules.BLOCK_DROPS);
        pace = Math.clamp(a.num()[2], 0.25f, 64.0f);
        rough = Math.clamp(a.num()[3], 0.0f, 0.5f);
        seed = random.nextInt();
        spared = (flags & 8) != 0 ? player.position() : null;
        throwsLeft = Math.clamp(a.ints()[3], 0, 256);
        throwsPerTick = Math.max(1, (int) Math.ceil(throwsLeft * pace / extent()));
        if ((flags & 4) != 0 && shape != 2) {
            finishing = true;
        }
    }

    int gone() {
        return gone;
    }

    float front() {
        return finishing ? extent() : Math.min(front, extent());
    }

    Vec3 middle() {
        return shape == 1 ? at.add(dir.scale(front())) : at;
    }

    private float extent() {
        return shape == 0 ? radius : Math.max(length, 0.5f);
    }

    /** Goes on until {@code end} or until this tick's share is done. Returns {@code true} when finished. */
    boolean tick(long end) {
        if (cancelled) {
            drops.clear();
            return true;
        }
        changes = 0;
        throwsNow = Math.min(throwsPerTick, throwsLeft);
        chunkX = Integer.MIN_VALUE;
        if (!finishing) {
            float last = shape == 0 ? radius * (1.0f + rough) : extent();
            if (!run(Math.min(front + pace, last), 1.0f, end) || front < last) {
                if (cancelled) {
                    drops.clear();
                    return true;
                }
                return false;
            }
            finishing = true;
            // A cone has its crust already.
            front = shape == 0 ? Math.max(radius * (1.0f - rough) - 1.0f, 0.0f) : 0.0f;
            return shape == 2 && finish();
        }
        float last = shape == 0 ? radius * (1.0f + rough) + 2.0f : extent();
        return run(last, shape == 1 ? 2.0f : 1.0f, end) && finish();
    }

    private boolean run(float goal, float stride, long end) {
        while (front < goal) {
            if (cancelled) {
                return true;
            }
            float next = Math.min(front + stride, goal);
            switch (shape) {
                case 0 -> shell(front, next);
                case 1 -> slab(front, next);
                default -> arc(front, next);
            }
            front = next;
            if (changes >= CHANGES_PER_TICK || System.nanoTime() >= end) {
                return front >= goal;
            }
        }
        return true;
    }

    /** All cells whose middle is between two distances from the middle of the ball. */
    private void shell(float from, float to) {
        double cx = at.x - 0.5;
        double cy = at.y - 0.5;
        double cz = at.z - 0.5;
        int y0 = Math.max(Mth.ceil(cy - to), level.getMinY());
        int y1 = Math.min(Mth.floor(cy + to), level.getMaxY());
        double out2 = to * to;
        double in2 = from * from;
        for (int z = Mth.ceil(cz - to); z <= Mth.floor(cz + to); z++) {
            double dz = z - cz;
            for (int y = y0; y <= y1; y++) {
                double dy = y - cy;
                double flat = dz * dz + dy * dy;
                if (flat >= out2) {
                    continue;
                }
                double wide = Math.sqrt(out2 - flat);
                double hole = in2 > flat ? Math.sqrt(in2 - flat) : -1.0;
                for (int x = Mth.ceil(cx - wide); x < cx + wide; x++) {
                    double dx = x - cx;
                    if (Math.abs(dx) < hole) {
                        // Jump over the hole to its other side.
                        x = Math.max(x, Mth.ceil(cx + hole) - 1);
                        continue;
                    }
                    cell(x, y, z, (float) Math.sqrt(dx * dx + flat));
                }
            }
        }
    }

    /** A slice of the beam. */
    private void slab(float from, float to) {
        float wide = radius * (1.0f + rough) + (finishing ? 1.6f : 0.0f);
        Vec3 a = at.add(dir.scale(from));
        Vec3 b = at.add(dir.scale(to));
        int x0 = Mth.floor(Math.min(a.x, b.x) - wide);
        int x1 = Mth.floor(Math.max(a.x, b.x) + wide);
        int y0 = Math.max(Mth.floor(Math.min(a.y, b.y) - wide), level.getMinY());
        int y1 = Math.min(Mth.floor(Math.max(a.y, b.y) + wide), level.getMaxY());
        int z0 = Mth.floor(Math.min(a.z, b.z) - wide);
        int z1 = Mth.floor(Math.max(a.z, b.z) + wide);
        for (int z = z0; z <= z1; z++) {
            for (int y = y0; y <= y1; y++) {
                for (int x = x0; x <= x1; x++) {
                    double ox = x + 0.5 - at.x;
                    double oy = y + 0.5 - at.y;
                    double oz = z + 0.5 - at.z;
                    double s = ox * dir.x + oy * dir.y + oz * dir.z;
                    double d2 = ox * ox + oy * oy + oz * oz - s * s;
                    if (s >= from && s < to && d2 <= wide * wide) {
                        cell(x, y, z, (float) Math.sqrt(Math.max(d2, 0.0)));
                    }
                }
            }
        }
    }

    /** One cell at distance {@code d} from the middle of a ball or beam. */
    private void cell(int x, int y, int z, float d) {
        // A thin beam is at least one block wide.
        float edge = Math.max(radius * (1.0f + rough * (2.0f * noise(x, y, z) - 1.0f)), 0.7f);
        if (finishing) {
            if ((d <= edge + 2.0f || spares(x, y, z)) && load(x, z)) {
                finishCell(x, y, z);
            }
            return;
        }
        if (d > edge || (flags & 4) != 0 || spares(x, y, z) || !load(x, z)) {
            return;
        }
        BlockState state = stateAt(x, y, z);
        if (state.isAir() || !gives(state, x, y, z) || !may(x, y, z)) {
            return;
        }
        pos.set(x, y, z);
        int dropMode = TagFilter.dropMode(
            dropsBlocks, flags, (flags & 2) != 0 && isOre(state), filter.dropsTagged(state.getBlock()));
        if (dropMode != DROP_NONE) {
            collectDrops(state, x, y, z, dropMode == DROP_PRIORITY);
        }
        if (throwsNow > 0 && random.nextInt(6) == 0 && state.isSolidRender() && isAir(x, y + 1, z) && neighborsLoaded(x, z)) {
            fling(state);
        } else {
            set(x, y, z, state, AIR);
        }
        gone++;
    }

    private boolean spares(int x, int y, int z) {
        if (spared == null || y >= spared.y) {
            return false;
        }
        double dx = x + 0.5 - spared.x;
        double dz = z + 0.5 - spared.z;
        double wide = 2.1 + 0.16 * (spared.y - y) + 0.9 * noise(x, y, z);
        return dx * dx + dz * dz < wide * wide;
    }

    /** Whether the player may change this block. */
    private boolean may(int x, int y, int z) {
        return level.mayInteract(player, side.set(x, y, z));
    }

    private void collectDrops(BlockState state, int x, int y, int z, boolean prioritized) {
        pos.set(x, y, z);
        for (ItemStack s : Block.getDrops(state, level, pos, null, player, tool)) {
            if (!s.isEmpty()) {
                drops.add(s.getItem(), s.getCount(), prioritized);
            }
        }
    }

    static boolean givesState(BlockState state, TagFilter filter, float force, float destroySpeed) {
        if (state.hasBlockEntity() || !filter.allows(state.getBlock())) {
            return false;
        }
        if (state.getBlock() instanceof LiquidBlock) {
            return force >= 20.0f;
        }
        if (state.getBlock().defaultDestroyTime() < 0.0f || destroySpeed < 0.0f) {
            return false;
        }
        return state.getBlock().getExplosionResistance() <= force;
    }

    static boolean canScheduleFall(BlockState state, TagFilter filter) {
        return state.getBlock() instanceof FallingBlock && filter.allows(state.getBlock());
    }

    private boolean gives(BlockState state, int x, int y, int z) {
        if (state.hasBlockEntity() || !filter.allows(state.getBlock())) {
            return false;
        }
        if (state.getBlock() instanceof LiquidBlock) {
            return force >= 20.0f;
        }
        if (state.getBlock().defaultDestroyTime() < 0.0f) {
            return false;
        }
        return givesState(state, filter, force, state.getDestroySpeed(chunk, side.set(x, y, z)));
    }

    private void set(int x, int y, int z, BlockState old, BlockState now) {
        if (level.isOutsideBuildHeight(y)) {
            return;
        }
        pos.set(x, y, z);
        if (PoiTypes.hasPoi(old) || PoiTypes.hasPoi(now)) {
            level.setBlock(pos, now, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        } else {
            chunk.setBlockState(pos, now, SET_FLAGS);
            level.getChunkSource().blockChanged(pos);
        }
        changes++;
    }

    private void fling(BlockState state) {
        throwsNow--;
        throwsLeft--;
        FallingBlockEntity block = FallingBlockEntity.fall(level, pos.immutable(), state);
        block.dropItem = false;
        double strong = 0.35 + 0.05 * Math.sqrt(extent());
        Vec3 away = shape == 1 ? dir.scale(-1.0) : new Vec3(pos.getX() + 0.5 - at.x, 0.0, pos.getZ() + 0.5 - at.z);
        double len = Math.max(away.horizontalDistance(), 0.5);
        double fast = strong * (0.5 + random.nextDouble());
        block.setDeltaMovement(away.x / len * fast + random.nextGaussian() * 0.08, strong * (1.0 + 1.3 * random.nextDouble()),
            away.z / len * fast + random.nextGaussian() * 0.08);
        changes++;
    }

    // -----------------------------------------------------------------------
    // The ground around it
    // -----------------------------------------------------------------------

    private void finishCell(int x, int y, int z) {
        BlockState state = stateAt(x, y, z);
        if (state.isAir()) {
            return;
        }
        if (!state.getFluidState().isEmpty()) {
            if (flows < MOST_FLOWS && touchesAir(x, y, z) && may(x, y, z)) {
                flows++;
                level.scheduleTick(new BlockPos(x, y, z), state.getFluidState().getType(), 2 + random.nextInt(12));
            }
            return;
        }
        if (canScheduleFall(state, filter) && flows < MOST_FLOWS && isAir(x, y - 1, z) && may(x, y, z)) {
            flows++;
            level.scheduleTick(new BlockPos(x, y, z), state.getBlock(), 2 + random.nextInt(8));
        }
        if (!state.isSolidRender()) {
            if (gives(state, x, y, z) && neighborsLoaded(x, z) && may(x, y, z) && !state.canSurvive(level, pos.set(x, y, z))) {
                if (TagFilter.dropsDependent(dropsBlocks, filter.dropsTagged(state.getBlock()))) {
                    collectDrops(state, x, y, z, true);
                }
                set(x, y, z, state, AIR);
            }
            return;
        }
        if (crust != 0 && gives(state, x, y, z) && touchesAir(x, y, z) && may(x, y, z)) {
            burn(x, y, z, state, 1.0f);
        }
    }

    private void burn(int x, int y, int z, BlockState state, float much) {
        BlockState to = random.nextFloat() < much ? burnt(state) : null;
        if (to != null) {
            set(x, y, z, state, to);
        }
        if (crust == 1 && y < level.getMaxY() && random.nextFloat() < 0.07f + (shape == 2 ? 0.08f * much : 0.0f) && isAir(x, y + 1, z)) {
            set(x, y + 1, z, AIR, Blocks.FIRE.defaultBlockState());
        }
    }

    private BlockState burnt(BlockState state) {
        float r = random.nextFloat();
        Block b = state.getBlock();
        boolean sand = b == Blocks.SAND || b == Blocks.RED_SAND;
        Block to = switch (crust) {
            case 1 -> sand && r < 0.6f ? Blocks.GLASS
                : r < 0.14f ? Blocks.MAGMA_BLOCK : r < 0.40f ? Blocks.SMOOTH_BASALT : r < 0.70f ? Blocks.BLACKSTONE : r < 0.85f ? Blocks.COARSE_DIRT : null;
            case 2 -> sand ? Blocks.GLASS
                : r < 0.03f ? Blocks.AMETHYST_BLOCK : r < 0.22f ? Blocks.CALCITE : r < 0.60f ? Blocks.SMOOTH_BASALT : null;
            default -> r < 0.05f ? Blocks.CRYING_OBSIDIAN : r < 0.22f ? Blocks.OBSIDIAN : r < 0.55f ? Blocks.BLACKSTONE : null;
        };
        return to == null ? null : to.defaultBlockState();
    }

    /** Burns the surface between two distances, inside the cone's angle. */
    private void arc(float from, float to) {
        double yaw = Math.atan2(dir.z, dir.x);
        double cx = at.x - 0.5;
        double cz = at.z - 0.5;
        double out2 = to * to;
        double in2 = from * from;
        for (int x = Mth.ceil(cx - to); x <= Mth.floor(cx + to); x++) {
            double dx = x - cx;
            double dx2 = dx * dx;
            if (dx2 >= out2) {
                continue;
            }
            double wide = Math.sqrt(out2 - dx2);
            double hole = in2 > dx2 ? Math.sqrt(in2 - dx2) : -1.0;
            for (int z = Mth.ceil(cz - wide); z < cz + wide; z++) {
                double dz = z - cz;
                if (Math.abs(dz) < hole) {
                    z = Math.max(z, Mth.ceil(cz + hole) - 1);
                    continue;
                }
                double d = Math.sqrt(dx2 + dz * dz);
                // A fire that spares its caster begins a few steps away from them.
                if (d < from || d >= to || (spared != null && d < 3.6)) {
                    continue;
                }
                double turn = Math.abs(Math.IEEEremainder(Math.atan2(dz, dx) - yaw, Math.PI * 2.0));
                if (turn <= radius * (0.85 + 0.3 * noise(x, 0, z)) && load(x, z)) {
                    column(x, z, 1.0f - 0.7f * (float) (d / extent()));
                }
            }
        }
    }

    private void column(int x, int z, float much) {
        int top = Math.min(Mth.floor(at.y) + 8, level.getMaxY());
        for (int y = top; y > top - 24 && y >= level.getMinY(); y--) {
            BlockState state = stateAt(x, y, z);
            if (state.isAir()) {
                continue;
            }
            if (state.isSolidRender()) {
                if (crust != 0 && gives(state, x, y, z) && may(x, y, z)) {
                    burn(x, y, z, state, much);
                }
                return;
            }
            if (!state.getFluidState().isEmpty()) {
                return;
            }
            if ((flags & 4) == 0 && gives(state, x, y, z) && may(x, y, z)) {
                if (TagFilter.dropsDependent(dropsBlocks, filter.dropsTagged(state.getBlock()))) {
                    collectDrops(state, x, y, z, true);
                }
                set(x, y, z, state, AIR);
                gone++;
            }
        }
    }

    /** Gives out what was gathered, as few stacks that jump up in the middle. */
    private boolean finish() {
        if (!cancelled && !drops.isEmpty() && level.getWorldBorder().isWithinBounds(at)
            && level.getChunkSource().getChunkNow(Mth.floor(at.x) >> 4, Mth.floor(at.z) >> 4) != null) {
            drops.emit(MOST_STACKS, Item::getDefaultMaxStackSize, (item, n) -> {
                ItemEntity entity = new ItemEntity(level, at.x, at.y + 0.5, at.z, new ItemStack(item, n),
                    random.nextGaussian() * 0.14, 0.35 + random.nextDouble() * 0.25, random.nextGaussian() * 0.14);
                entity.setDefaultPickUpDelay();
                level.addFreshEntity(entity);
            });
        }
        drops.clear();
        return true;
    }

    // -----------------------------------------------------------------------
    // Blocks
    // -----------------------------------------------------------------------

    private boolean load(int x, int z) {
        int cx = SectionPos.blockToSectionCoord(x);
        int cz = SectionPos.blockToSectionCoord(z);
        if (cx != chunkX || cz != chunkZ) {
            chunkX = cx;
            chunkZ = cz;
            chunk = level.getChunkSource().getChunkNow(cx, cz);
        }
        return chunk != null;
    }

    private BlockState stateAt(int x, int y, int z) {
        int index = chunk.getSectionIndex(y);
        if (index < 0 || index >= chunk.getSectionsCount()) {
            return AIR;
        }
        LevelChunkSection section = chunk.getSection(index);
        return section.hasOnlyAir() ? AIR : section.getBlockState(x & 15, y & 15, z & 15);
    }

    /** Returns {@code true} when every cardinal horizontal neighbor of {@code (x, z)} is in a loaded chunk. */
    private boolean neighborsLoaded(int x, int z) {
        int lx = x & 15;
        int lz = z & 15;
        if (lx != 0 && lx != 15 && lz != 0 && lz != 15) {
            return true;
        }
        int cx = x >> 4;
        int cz = z >> 4;
        if (lx == 0 && level.getChunkSource().getChunkNow(cx - 1, cz) == null) {
            return false;
        }
        if (lx == 15 && level.getChunkSource().getChunkNow(cx + 1, cz) == null) {
            return false;
        }
        if (lz == 0 && level.getChunkSource().getChunkNow(cx, cz - 1) == null) {
            return false;
        }
        return lz != 15 || level.getChunkSource().getChunkNow(cx, cz + 1) != null;
    }

    private boolean isAir(int x, int y, int z) {
        if (level.isOutsideBuildHeight(y)) {
            return true;
        }
        if (x >> 4 == chunkX && z >> 4 == chunkZ) {
            return stateAt(x, y, z).isAir();
        }
        LevelChunk other = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        return other != null && other.getBlockState(side.set(x, y, z)).isAir();
    }

    private boolean touchesAir(int x, int y, int z) {
        return isAir(x, y + 1, z) || isAir(x, y - 1, z) || isAir(x + 1, y, z) || isAir(x - 1, y, z) || isAir(x, y, z + 1) || isAir(x, y, z - 1);
    }

    static boolean isOre(BlockState state) {
        return ORES.computeIfAbsent(state.getBlock(), b -> {
            String name = BuiltInRegistries.BLOCK.getKey(b).getPath();
            return name.endsWith("_ore") || name.equals("ancient_debris");
        });
    }

    /** Two sizes of lumps, the same for a cell each time. */
    private float noise(int x, int y, int z) {
        return 0.65f * lump(x >> 2, y >> 2, z >> 2) + 0.35f * lump(x, y, z);
    }

    private float lump(int x, int y, int z) {
        int h = x * 0x9E3779B1 + y * 0x85EBCA77 + z * 0xC2B2AE3D + seed;
        h = (h ^ h >>> 15) * 0x2C1B3C6D;
        h = (h ^ h >>> 12) * 0x297A2D39;
        return ((h ^ h >>> 15) >>> 8) / 16777216.0f;
    }
}
