package com.marrow.mc264;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.AttachedStemBlock;
import net.minecraft.world.level.block.AzaleaBlock;
import net.minecraft.world.level.block.BambooSaplingBlock;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.BigDripleafBlock;
import net.minecraft.world.level.block.BigDripleafStemBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.CactusFlowerBlock;
import net.minecraft.world.level.block.CaveVinesBlock;
import net.minecraft.world.level.block.CaveVinesPlantBlock;
import net.minecraft.world.level.block.ChorusFlowerBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CoralFanBlock;
import net.minecraft.world.level.block.CoralPlantBlock;
import net.minecraft.world.level.block.CoralWallFanBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FlowerBedBlock;
import net.minecraft.world.level.block.FlowerBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.GlowLichenBlock;
import net.minecraft.world.level.block.HangingMossBlock;
import net.minecraft.world.level.block.HangingRootsBlock;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.KelpPlantBlock;
import net.minecraft.world.level.block.LeafLitterBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LilyPadBlock;
import net.minecraft.world.level.block.MangrovePropaguleBlock;
import net.minecraft.world.level.block.MossyCarpetBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.PitcherCropBlock;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.SculkVeinBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SeagrassBlock;
import net.minecraft.world.level.block.SporeBlossomBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.TallSeagrassBlock;
import net.minecraft.world.level.block.TwistingVinesBlock;
import net.minecraft.world.level.block.TwistingVinesPlantBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.WeepingVinesBlock;
import net.minecraft.world.level.block.WeepingVinesPlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.WallSide;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.WaterFluid;
import org.lwjgl.system.MemoryUtil;

/**
 * Client-only, zero-reflection, zero-allocation-per-quad classifier that stamps Marrow's
 * standardized 32-bit per-face material metadata word (v1) into Minecraft {@code 26.4.1}'s
 * {@code TerrainVertexBuffer} at byte offset {@code +24} ({@code packedData2.z}).
 *
 * <p>Byte offset {@code +28} ({@code packedData2.w}) is intentionally left untouched and reserved
 * for auxiliary per-face metadata (such as opt-in quad subdivision).
 *
 * <p>Bit layout of {@code packedData2.z} (v1, all 32 bits disjoint):
 * <ul>
 *   <li>Bits {@code 0..4}: material class ({@code 0..10} defined, {@code 11..31} reserved).</li>
 *   <li>Bit {@code 5}: {@link #FLAG_WALKTHROUGH} (empty collision shape).</li>
 *   <li>Bit {@code 6}: {@link #FLAG_TOP_ANCHORED} (anchored from above).</li>
 *   <li>Bit {@code 7}: {@link #FLAG_WALL_ATTACHED} (attached to at least one of N/S/W/E/UP).</li>
 *   <li>Bits {@code 8..11}: {@code colIdx} ({@code 0..15} from anchor; leaf {@code DISTANCE} {@code 1..7} for {@link #MAT_LEAVES}).</li>
 *   <li>Bits {@code 12..15}: {@code colHeight} ({@code 0..15}; {@code 7} for {@link #MAT_LEAVES} with {@code DISTANCE}).</li>
 *   <li>Bits {@code 16..20}: {@code baseY16} ({@code 0..16} anchor Y in sixteenths of a block; {@code 6} for flower pot rim, {@code 16} for top-anchored).</li>
 *   <li>Bits {@code 21..24}: {@code growthScale} ({@code 0} for rigid/unset, {@code 1..15} normalized growth).</li>
 *   <li>Bits {@code 25..29}: wall-attachment face mask (N/S/W/E/UP, toward the supporting block).</li>
 *   <li>Bit {@code 30}: {@link #FLAG_WATERLOGGED} (waterlogged or submerged in water).</li>
 *   <li>Bit {@code 31}: {@link #FLAG_HAS_TAG} sentinel ({@code 1 << 31}).</li>
 * </ul>
 *
 * <p>Never loaded on a dedicated server; listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class TerrainMaterialClassifier {
    /** Canonical {@code packedData2.z} bit-layout version. */
    public static final int FORMAT_VERSION = 1;

    /** Byte offset of {@code packedData2.z} inside each 32-byte {@code TerrainVertexBuffer} face record. */
    public static final long FACE_META_OFFSET = 24L;
    /** Byte offset of reserved {@code packedData2.w} inside each 32-byte face record (never written here). */
    public static final long FACE_AUX_OFFSET = 28L;
    /** Expected byte size of each {@code 26.4.1} {@code TerrainVertexBuffer} face record. */
    public static final int FACE_RECORD_BYTES = 32;

    // Material classes (bits 0..4; 11..31 reserved).
    /** Rigid / non-vegetation block or direct non-block face (such as fluids). */
    public static final int MAT_RIGID = 0;
    /** Single-block grass, fern, bush, dry vegetation, roots, sprouts, and small fungi. */
    public static final int MAT_GRASS_FOLIAGE = 1;
    /** Single-block flowers (including eyeblossoms and cactus flower). */
    public static final int MAT_FLOWER = 2;
    /** Multi-block grounded plants (double plants, sugar cane, bamboo, twisting vines, dripleaf). */
    public static final int MAT_TALL_PLANT = 3;
    /** Crops, stems, nether wart, sweet berry bushes, pitcher crops, and cocoa pods. */
    public static final int MAT_CROP = 4;
    /** Saplings, bamboo saplings, grounded mangrove propagules, and azalea bushes. */
    public static final int MAT_SAPLING = 5;
    /** Plant quads inside a non-empty {@link FlowerPotBlock} (pot walls and dirt stay {@link #MAT_RIGID}). */
    public static final int MAT_POTTED_PLANT = 6;
    /** Leaf blocks (tinted and untinted, including cherry, azalea, pale oak, and poplar). */
    public static final int MAT_LEAVES = 7;
    /** Top-anchored hanging plants and vines (cave/weeping vines, hanging moss, roots, spore blossom, vines, hanging propagules). */
    public static final int MAT_HANGING = 8;
    /** Low ground/surface cover (pink petals, wildflowers, leaf litter, lily pad, moss carpets, glow lichen, sculk vein). */
    public static final int MAT_GROUND_COVER = 9;
    /** Aquatic vegetation and live corals (kelp, seagrass, tall seagrass, sea pickle, live coral plants/fans). */
    public static final int MAT_UNDERWATER = 10;

    // Bit shifts and masks (total = 32 bits, 0xFFFF_FFFF, zero overlap).
    /** Shift of the 5-bit material class field. */
    public static final int MAT_SHIFT = 0;
    /** Mask of the 5-bit material class field (bits {@code 0..4}). */
    public static final int MAT_MASK = 0x1F;

    /** Flag: block has an empty collision shape (bit {@code 5}). */
    public static final int FLAG_WALKTHROUGH = 1 << 5;
    /** Flag: plant is anchored from the top of the block/chain (bit {@code 6}). */
    public static final int FLAG_TOP_ANCHORED = 1 << 6;
    /** Flag: block is attached to at least one supporting face in {@link #WALL_FACE_MASK} (bit {@code 7}). */
    public static final int FLAG_WALL_ATTACHED = 1 << 7;

    /** Shift of the 4-bit {@code colIdx} field (bits {@code 8..11}). */
    public static final int COL_IDX_SHIFT = 8;
    /** Shifted mask of the 4-bit {@code colIdx} field. */
    public static final int COL_IDX_MASK = 0xF << COL_IDX_SHIFT;

    /** Shift of the 4-bit {@code colHeight} field (bits {@code 12..15}). */
    public static final int COL_HEIGHT_SHIFT = 12;
    /** Shifted mask of the 4-bit {@code colHeight} field. */
    public static final int COL_HEIGHT_MASK = 0xF << COL_HEIGHT_SHIFT;

    /** Shift of the 5-bit {@code baseY16} field (bits {@code 16..20}). */
    public static final int BASE_Y16_SHIFT = 16;
    /** Shifted mask of the 5-bit {@code baseY16} field. */
    public static final int BASE_Y16_MASK = 0x1F << BASE_Y16_SHIFT;

    /** Shift of the 4-bit {@code growthScale} field (bits {@code 21..24}). */
    public static final int GROWTH_SHIFT = 21;
    /** Shifted mask of the 4-bit {@code growthScale} field. */
    public static final int GROWTH_MASK = 0xF << GROWTH_SHIFT;

    /** Flag: attached to the north ({@code -Z}) neighbor (bit {@code 25}). */
    public static final int FLAG_WALL_NORTH = 1 << 25;
    /** Flag: attached to the south ({@code +Z}) neighbor (bit {@code 26}). */
    public static final int FLAG_WALL_SOUTH = 1 << 26;
    /** Flag: attached to the west ({@code -X}) neighbor (bit {@code 27}). */
    public static final int FLAG_WALL_WEST = 1 << 27;
    /** Flag: attached to the east ({@code +X}) neighbor (bit {@code 28}). */
    public static final int FLAG_WALL_EAST = 1 << 28;
    /** Flag: attached to the up ({@code +Y}) neighbor (bit {@code 29}). */
    public static final int FLAG_WALL_UP = 1 << 29;
    /** Combined mask of the five wall-attachment face bits (bits {@code 25..29}). */
    public static final int WALL_FACE_MASK =
        FLAG_WALL_NORTH | FLAG_WALL_SOUTH | FLAG_WALL_WEST | FLAG_WALL_EAST | FLAG_WALL_UP;

    /** Flag: block is waterlogged or submerged in water (bit {@code 30}). */
    public static final int FLAG_WATERLOGGED = 1 << 30;
    /** Sentinel bit set on every Marrow-tagged face record (bit {@code 31}). */
    public static final int FLAG_HAS_TAG = 1 << 31;

    /** Combined mask of all caller-supplied flag bits (excluding {@link #FLAG_HAS_TAG}). */
    public static final int ALL_FLAGS_MASK =
        FLAG_WALKTHROUGH | FLAG_TOP_ANCHORED | FLAG_WALL_ATTACHED | WALL_FACE_MASK | FLAG_WATERLOGGED;

    /** Canonical tagged word for rigid blocks, flower pot terracotta/dirt, and fluids. */
    public static final int TAG_RIGID = FLAG_HAS_TAG | MAT_RIGID;

    /** Maximum vertical chain height encoded in 4 bits. */
    public static final int MAX_CHAIN_HEIGHT = 15;
    /** Maximum {@code baseY16} value (top of block, {@code 16/16 = 1.0}). */
    public static final int MAX_BASE_Y16 = 16;
    /** Vanilla flower pot rim height in sixteenths of a block ({@code 6/16 = 0.375}). */
    public static final int POT_RIM_Y16 = 6;
    /** Maximum normalized {@code growthScale} value (mature / full height). */
    public static final int MAX_GROWTH = 15;

    private static final float POT_RIM_Y_EPS = (POT_RIM_Y16 / 16.0f) + 1.0e-4f;
    private static final int PITCHER_DOUBLE_AGE = 3;

    // Vertical chain families (integer tag avoids allocating lambdas/predicates on compiler threads).
    private static final int CHAIN_SUGAR_CANE = 1;
    private static final int CHAIN_BAMBOO = 2;
    private static final int CHAIN_TWISTING_VINES = 3;
    private static final int CHAIN_BIG_DRIPLEAF = 4;
    private static final int CHAIN_KELP = 5;
    private static final int CHAIN_CAVE_VINES = 6;
    private static final int CHAIN_WEEPING_VINES = 7;
    private static final int CHAIN_HANGING_MOSS = 8;
    private static final int CHAIN_VINE = 9;

    /** Per-thread mutable scratch state; allocated once per thread, zero allocations in steady state. */
    private static final class ThreadState {
        int tag = TAG_RIGID;
        BlockPos.MutableBlockPos cursor;

        BlockPos.MutableBlockPos cursor() {
            BlockPos.MutableBlockPos c = this.cursor;
            if (c == null) {
                c = new BlockPos.MutableBlockPos();
                this.cursor = c;
            }
            return c;
        }
    }

    private static final ThreadLocal<ThreadState> TL_STATE = ThreadLocal.withInitial(ThreadState::new);

    private TerrainMaterialClassifier() {}

    // -------------------------------------------------------------------------
    // Pack / unpack helpers
    // -------------------------------------------------------------------------

    /**
     * Packs a v1 {@code packedData2.z} metadata word, always setting {@link #FLAG_HAS_TAG}.
     * Out-of-range numeric fields are clamped and unknown bits in {@code flags} are masked off.
     */
    public static int pack(int material, int flags, int colIdx, int colHeight, int baseY16, int growthScale) {
        int m = material & MAT_MASK;
        int f = flags & ALL_FLAGS_MASK;
        int ci = clamp(colIdx, 0, MAX_CHAIN_HEIGHT);
        int ch = clamp(colHeight, 0, MAX_CHAIN_HEIGHT);
        int by = clamp(baseY16, 0, MAX_BASE_Y16);
        int gs = clamp(growthScale, 0, MAX_GROWTH);
        return FLAG_HAS_TAG
            | m
            | f
            | (ci << COL_IDX_SHIFT)
            | (ch << COL_HEIGHT_SHIFT)
            | (by << BASE_Y16_SHIFT)
            | (gs << GROWTH_SHIFT);
    }

    /** Returns {@code true} when {@link #FLAG_HAS_TAG} is set. */
    public static boolean hasTag(int word) {
        return (word & FLAG_HAS_TAG) != 0;
    }

    /** Extracts the 5-bit material class ({@code 0..31}). */
    public static int unpackMaterial(int word) {
        return word & MAT_MASK;
    }

    /** Extracts all flag bits (excluding {@link #FLAG_HAS_TAG}). */
    public static int unpackFlags(int word) {
        return word & ALL_FLAGS_MASK;
    }

    /** Extracts the 4-bit {@code colIdx} (or leaf {@code DISTANCE} for {@link #MAT_LEAVES}). */
    public static int unpackColIdx(int word) {
        return (word & COL_IDX_MASK) >>> COL_IDX_SHIFT;
    }

    /** Extracts the 4-bit {@code colHeight}. */
    public static int unpackColHeight(int word) {
        return (word & COL_HEIGHT_MASK) >>> COL_HEIGHT_SHIFT;
    }

    /** Extracts the 5-bit {@code baseY16} anchor offset. */
    public static int unpackBaseY16(int word) {
        return (word & BASE_Y16_MASK) >>> BASE_Y16_SHIFT;
    }

    /** Extracts the 4-bit normalized {@code growthScale}. */
    public static int unpackGrowthScale(int word) {
        return (word & GROWTH_MASK) >>> GROWTH_SHIFT;
    }

    /**
     * Normalizes a discrete growth {@code age} in {@code [0, maxAge]} into {@code [1, 15]}.
     * Returns {@code 15} when {@code maxAge <= 0}.
     */
    public static int normalizeGrowth(int age, int maxAge) {
        if (maxAge <= 0) {
            return MAX_GROWTH;
        }
        int clamped = clamp(age, 0, maxAge);
        return 1 + (clamped * (MAX_GROWTH - 1) + (maxAge >>> 1)) / maxAge;
    }

    private static int clamp(int v, int lo, int hi) {
        if (v < lo) return lo;
        if (v > hi) return hi;
        return v;
    }

    // -------------------------------------------------------------------------
    // Bytecode-hook entrypoints (called from Mc264Hooks on the client only)
    // -------------------------------------------------------------------------

    /**
     * Hook at the head of {@code ModelBlockRenderer.tesselateBlock}. Classifies {@code state}
     * into the current thread's slot and returns the previous tag for {@link #endBlock(int)}.
     */
    public static int beginBlock(BlockAndTintGetter getter, BlockPos pos, BlockState state) {
        ThreadState ts = TL_STATE.get();
        int prev = ts.tag;
        ts.tag = classifyInternal(state, getter, pos, ts);
        return prev;
    }

    /**
     * Hook at the head of {@code SectionBufferBuilder.addFluidQuad}. Forces {@link #TAG_RIGID}
     * for the fluid quad and returns the previous tag for {@link #endBlock(int)}.
     */
    public static int beginRigid() {
        ThreadState ts = TL_STATE.get();
        int prev = ts.tag;
        ts.tag = TAG_RIGID;
        return prev;
    }

    /**
     * Restores the previous thread-local tag on every normal or exceptional exit of
     * {@code ModelBlockRenderer.tesselateBlock} or {@code SectionBufferBuilder.addFluidQuad}.
     */
    public static void endBlock(int previousTag) {
        TL_STATE.get().tag = previousTag;
    }

    /** Resets the current thread's active tag to {@link #TAG_RIGID}. */
    public static void clear() {
        TL_STATE.get().tag = TAG_RIGID;
    }

    /** Returns the current thread's active block-level tag (defaults to {@link #TAG_RIGID}). */
    public static int currentTag() {
        return TL_STATE.get().tag;
    }

    /**
     * Resolves the effective tag for {@code quad} under the current thread's active block tag,
     * downgrading terracotta flower pot walls, rims, and dirt quads to {@link #TAG_RIGID}.
     */
    public static int resolveQuadTag(BakedQuad quad) {
        int tag = TL_STATE.get().tag;
        if ((tag & MAT_MASK) == MAT_POTTED_PLANT) {
            return isPottedPlantQuad(quad) ? tag : TAG_RIGID;
        }
        return tag;
    }

    /**
     * Hook inside {@code SectionBufferBuilder.addQuad} immediately after
     * {@code ByteBufferBuilder.reserve(int)}. Writes {@code packedData2.z} at
     * {@code facePtr + 24} and leaves {@code packedData2.w} ({@code facePtr + 28}) untouched.
     */
    public static void stampFace(long facePtr, BakedQuad quad) {
        MemoryUtil.memPutInt(facePtr + FACE_META_OFFSET, resolveQuadTag(quad));
    }

    /**
     * Returns {@code true} when {@code quad} belongs to the plant inside a {@link FlowerPotBlock}
     * rather than its terracotta walls, rim, bottom, or dirt.
     *
     * <p>In vanilla {@code 26.4.1}, every pot wall, rim, and dirt quad uses
     * {@code minecraft:block/flower_pot} or {@code minecraft:block/dirt} and stays within
     * {@code y <= 6/16}, while every potted plant quad (cross, emissive cross, bamboo stalk/leaf,
     * azalea stem/canopy, and mangrove propagule hypocotyl/leaves) rises above {@code 6/16}.
     */
    public static boolean isPottedPlantQuad(BakedQuad quad) {
        if (quad == null) {
            return false;
        }
        BakedQuad.MaterialInfo info = quad.materialInfo();
        if (info != null) {
            TextureAtlasSprite sprite = info.sprite();
            if (sprite != null) {
                SpriteContents contents = sprite.contents();
                if (contents != null) {
                    Identifier name = contents.name();
                    if (name != null && isPotOrDirtSprite(name.getNamespace(), name.getPath())) {
                        return false;
                    }
                }
            }
        }
        float y0 = quad.position0().y();
        float y1 = quad.position1().y();
        float y2 = quad.position2().y();
        float y3 = quad.position3().y();
        float maxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
        return maxY > POT_RIM_Y_EPS;
    }

    static boolean isPotOrDirtSprite(String namespace, String path) {
        return Identifier.DEFAULT_NAMESPACE.equals(namespace)
            && ("block/flower_pot".equals(path) || "block/dirt".equals(path));
    }

    // -------------------------------------------------------------------------
    // Block classification
    // -------------------------------------------------------------------------

    /**
     * Classifies {@code state} at {@code pos} within {@code getter} into a v1 {@code packedData2.z}
     * word. {@code getter} and {@code pos} may be {@code null} (chains then report height {@code 1}
     * and {@link VineBlock} reads its face properties directly without neighbor checks).
     */
    public static int classify(BlockState state, BlockGetter getter, BlockPos pos) {
        return classifyInternal(state, getter, pos, TL_STATE.get());
    }

    private static int classifyInternal(BlockState state, BlockGetter getter, BlockPos pos, ThreadState ts) {
        if (state == null || state.isAir()) {
            return TAG_RIGID;
        }
        Block block = state.getBlock();

        // 1. Flower pots (per-quad filter separates terracotta/dirt from the potted plant).
        if (block instanceof FlowerPotBlock pot) {
            Block potted = pot.getPotted();
            if (potted == null || potted == Blocks.AIR || potted instanceof CactusBlock) {
                return TAG_RIGID;
            }
            return pack(MAT_POTTED_PLANT, commonFlags(state, getter, pos), 0, 1, POT_RIM_Y16, MAX_GROWTH);
        }

        // 2. Leaves (before BlockTags.FLOWERS, which contains cherry_leaves & flowering_azalea_leaves).
        if (block instanceof LeavesBlock || state.is(BlockTags.LEAVES)) {
            int dist = 0;
            int maxDist = 0;
            if (state.hasProperty(BlockStateProperties.DISTANCE)) {
                dist = state.getValue(BlockStateProperties.DISTANCE);
                maxDist = BlockStateProperties.MAX_DISTANCE;
            }
            return pack(MAT_LEAVES, commonFlags(state, getter, pos), dist, maxDist, 0, MAX_GROWTH);
        }

        // 3. Fast reject for opaque full-cube non-leaf blocks (stone, dirt, logs, planks, ores).
        if (state.isSolidRender()) {
            return TAG_RIGID;
        }

        // 4. Underwater plants and live corals (before DoublePlantBlock and VegetationBlock).
        if (block instanceof KelpBlock || block instanceof KelpPlantBlock) {
            int chain = scanChain(getter, pos, ts, CHAIN_KELP, false);
            return pack(MAT_UNDERWATER, commonFlags(state, getter, pos) | FLAG_WATERLOGGED,
                chain & 0xF, chain >>> 4, 0, MAX_GROWTH);
        }
        if (block instanceof TallSeagrassBlock) {
            int idx = state.getValue(TallSeagrassBlock.HALF) == DoubleBlockHalf.UPPER ? 1 : 0;
            return pack(MAT_UNDERWATER, commonFlags(state, getter, pos) | FLAG_WATERLOGGED,
                idx, 2, 0, MAX_GROWTH);
        }
        if (block instanceof SeagrassBlock) {
            return pack(MAT_UNDERWATER, commonFlags(state, getter, pos) | FLAG_WATERLOGGED,
                0, 1, 0, MAX_GROWTH);
        }
        if (block instanceof SeaPickleBlock) {
            return pack(MAT_UNDERWATER, commonFlags(state, getter, pos), 0, 1, 0, MAX_GROWTH);
        }
        if (block instanceof CoralWallFanBlock || state.is(BlockTags.WALL_CORALS)) {
            int flags = commonFlags(state, getter, pos) | facingWallMask(state, true);
            return pack(MAT_UNDERWATER, flags, 0, 1, 0, MAX_GROWTH);
        }
        if (block instanceof CoralPlantBlock || block instanceof CoralFanBlock || state.is(BlockTags.CORALS)) {
            return pack(MAT_UNDERWATER, commonFlags(state, getter, pos), 0, 1, 0, MAX_GROWTH);
        }

        // 5. Hanging plants and vines (before SaplingBlock and BlockTags.FLOWERS).
        if (block instanceof MangrovePropaguleBlock && state.getValue(MangrovePropaguleBlock.HANGING)) {
            int growth = normalizeGrowth(state.getValue(MangrovePropaguleBlock.AGE), MangrovePropaguleBlock.MAX_AGE);
            return pack(MAT_HANGING, commonFlags(state, getter, pos) | FLAG_TOP_ANCHORED,
                0, 1, MAX_BASE_Y16, growth);
        }
        if (block instanceof CaveVinesBlock || block instanceof CaveVinesPlantBlock) {
            int chain = scanChain(getter, pos, ts, CHAIN_CAVE_VINES, true);
            return pack(MAT_HANGING, commonFlags(state, getter, pos) | FLAG_TOP_ANCHORED,
                chain & 0xF, chain >>> 4, MAX_BASE_Y16, MAX_GROWTH);
        }
        if (block instanceof WeepingVinesBlock || block instanceof WeepingVinesPlantBlock) {
            int chain = scanChain(getter, pos, ts, CHAIN_WEEPING_VINES, true);
            return pack(MAT_HANGING, commonFlags(state, getter, pos) | FLAG_TOP_ANCHORED,
                chain & 0xF, chain >>> 4, MAX_BASE_Y16, MAX_GROWTH);
        }
        if (block instanceof HangingMossBlock) {
            int chain = scanChain(getter, pos, ts, CHAIN_HANGING_MOSS, true);
            return pack(MAT_HANGING, commonFlags(state, getter, pos) | FLAG_TOP_ANCHORED,
                chain & 0xF, chain >>> 4, MAX_BASE_Y16, MAX_GROWTH);
        }
        if (block instanceof HangingRootsBlock || block instanceof SporeBlossomBlock) {
            return pack(MAT_HANGING, commonFlags(state, getter, pos) | FLAG_TOP_ANCHORED,
                0, 1, MAX_BASE_Y16, MAX_GROWTH);
        }
        if (block instanceof VineBlock) {
            int chain = scanChain(getter, pos, ts, CHAIN_VINE, true);
            int wall = vineWallMask(state, getter, pos, ts);
            int flags = commonFlags(state, getter, pos) | FLAG_TOP_ANCHORED | wall;
            return pack(MAT_HANGING, flags, chain & 0xF, chain >>> 4, MAX_BASE_Y16, MAX_GROWTH);
        }

        // 6. Crops (before DoublePlantBlock because PitcherCropBlock extends DoublePlantBlock).
        if (block instanceof PitcherCropBlock) {
            int age = state.getValue(PitcherCropBlock.AGE);
            boolean upper = state.getValue(PitcherCropBlock.HALF) == DoubleBlockHalf.UPPER;
            int height = (upper || age >= PITCHER_DOUBLE_AGE) ? 2 : 1;
            return pack(MAT_CROP, commonFlags(state, getter, pos),
                upper ? 1 : 0, height, 0, normalizeGrowth(age, PitcherCropBlock.MAX_AGE));
        }
        if (block instanceof CropBlock crop) {
            return pack(MAT_CROP, commonFlags(state, getter, pos),
                0, 1, 0, normalizeGrowth(crop.getAge(state), crop.getMaxAge()));
        }
        if (Mc264CraftBlockOps.isMarrowCrop(block)) {
            net.minecraft.world.level.block.state.properties.IntegerProperty ageProp =
                Mc264CraftBlockOps.findAgeProperty(state);
            int growth = MAX_GROWTH;
            if (ageProp != null) {
                int age = state.getValue(ageProp).intValue();
                int maxAge = ageProp.getPossibleValues().getLast().intValue();
                growth = maxAge > 0 ? normalizeGrowth(age, maxAge) : MAX_GROWTH;
            }
            return pack(MAT_CROP, commonFlags(state, getter, pos), 0, 1, 0, growth);
        }
        if (block instanceof StemBlock) {
            return pack(MAT_CROP, commonFlags(state, getter, pos),
                0, 1, 0, normalizeGrowth(state.getValue(StemBlock.AGE), StemBlock.MAX_AGE));
        }
        if (block instanceof AttachedStemBlock) {
            return pack(MAT_CROP, commonFlags(state, getter, pos), 0, 1, 0, MAX_GROWTH);
        }
        if (block instanceof NetherWartBlock) {
            return pack(MAT_CROP, commonFlags(state, getter, pos),
                0, 1, 0, normalizeGrowth(state.getValue(NetherWartBlock.AGE), NetherWartBlock.MAX_AGE));
        }
        if (block instanceof SweetBerryBushBlock) {
            return pack(MAT_CROP, commonFlags(state, getter, pos),
                0, 1, 0, normalizeGrowth(state.getValue(SweetBerryBushBlock.AGE), SweetBerryBushBlock.MAX_AGE));
        }
        if (block instanceof CocoaBlock) {
            // CocoaBlock.FACING points toward the supporting jungle log.
            int flags = commonFlags(state, getter, pos) | facingWallMask(state, false);
            return pack(MAT_CROP, flags, 0, 1, 0,
                normalizeGrowth(state.getValue(CocoaBlock.AGE), CocoaBlock.MAX_AGE));
        }
        if (state.is(BlockTags.CROPS)) {
            int idx = 0;
            int height = 1;
            if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
                idx = state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER ? 1 : 0;
                height = 2;
            }
            return pack(MAT_CROP, commonFlags(state, getter, pos), idx, height, 0, detectAgeGrowth(state));
        }

        // 7. Ground / surface cover (before BlockTags.FLOWERS, which contains pink_petals & wildflowers).
        if (block instanceof FlowerBedBlock || block instanceof LeafLitterBlock
            || block instanceof LilyPadBlock || block == Blocks.MOSS_CARPET) {
            return pack(MAT_GROUND_COVER, commonFlags(state, getter, pos), 0, 1, 0, MAX_GROWTH);
        }
        if (block instanceof MossyCarpetBlock) {
            int wall = mossyCarpetWallMask(state);
            return pack(MAT_GROUND_COVER, commonFlags(state, getter, pos) | wall, 0, 1, 0, MAX_GROWTH);
        }
        if (block instanceof GlowLichenBlock || block instanceof SculkVeinBlock) {
            int wall = multifaceWallMask(state);
            int flags = commonFlags(state, getter, pos) | wall;
            int baseY = 0;
            if ((wall & FLAG_WALL_UP) != 0 && !MultifaceBlock.hasFace(state, Direction.DOWN)) {
                flags |= FLAG_TOP_ANCHORED;
                baseY = MAX_BASE_Y16;
            }
            return pack(MAT_GROUND_COVER, flags, 0, 1, baseY, MAX_GROWTH);
        }

        // 8. Saplings (before BlockTags.FLOWERS, which contains flowering_azalea & mangrove_propagule).
        if (block instanceof SaplingBlock || block instanceof BambooSaplingBlock
            || block instanceof AzaleaBlock || state.is(BlockTags.SAPLINGS)) {
            return pack(MAT_SAPLING, commonFlags(state, getter, pos), 0, 1, 0, MAX_GROWTH);
        }

        // 9. Multi-block grounded plants (before BlockTags.FLOWERS, which contains tall flowers).
        if (block instanceof DoublePlantBlock) {
            int idx = state.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.UPPER ? 1 : 0;
            return pack(MAT_TALL_PLANT, commonFlags(state, getter, pos), idx, 2, 0, MAX_GROWTH);
        }
        if (block instanceof SugarCaneBlock) {
            int chain = scanChain(getter, pos, ts, CHAIN_SUGAR_CANE, false);
            return pack(MAT_TALL_PLANT, commonFlags(state, getter, pos), chain & 0xF, chain >>> 4, 0, MAX_GROWTH);
        }
        if (block instanceof BambooStalkBlock) {
            int chain = scanChain(getter, pos, ts, CHAIN_BAMBOO, false);
            return pack(MAT_TALL_PLANT, commonFlags(state, getter, pos), chain & 0xF, chain >>> 4, 0, MAX_GROWTH);
        }
        if (block instanceof TwistingVinesBlock || block instanceof TwistingVinesPlantBlock) {
            int chain = scanChain(getter, pos, ts, CHAIN_TWISTING_VINES, false);
            return pack(MAT_TALL_PLANT, commonFlags(state, getter, pos), chain & 0xF, chain >>> 4, 0, MAX_GROWTH);
        }
        if (block instanceof BigDripleafBlock || block instanceof BigDripleafStemBlock) {
            int chain = scanChain(getter, pos, ts, CHAIN_BIG_DRIPLEAF, false);
            return pack(MAT_TALL_PLANT, commonFlags(state, getter, pos), chain & 0xF, chain >>> 4, 0, MAX_GROWTH);
        }

        // 10. Rigid blocks that happen to appear in BlockTags.FLOWERS.
        if (block instanceof ChorusFlowerBlock) {
            return TAG_RIGID;
        }

        // 11. Flowers.
        if (block instanceof FlowerBlock || block instanceof CactusFlowerBlock
            || state.is(BlockTags.SMALL_FLOWERS)) {
            return pack(MAT_FLOWER, commonFlags(state, getter, pos), 0, 1, 0, MAX_GROWTH);
        }
        if (state.is(BlockTags.FLOWERS)) {
            if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
                int idx = state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER ? 1 : 0;
                return pack(MAT_TALL_PLANT, commonFlags(state, getter, pos), idx, 2, 0, MAX_GROWTH);
            }
            return pack(MAT_FLOWER, commonFlags(state, getter, pos), 0, 1, 0, MAX_GROWTH);
        }

        // 12. Remaining single-block vegetation (short grass, fern, bushes, dry grass, roots, sprouts, fungi).
        if (block instanceof VegetationBlock) {
            return pack(MAT_GRASS_FOLIAGE, commonFlags(state, getter, pos), 0, 1, 0, MAX_GROWTH);
        }

        return TAG_RIGID;
    }

    private static int commonFlags(BlockState state, BlockGetter getter, BlockPos pos) {
        int flags = 0;
        BlockGetter bg = (getter != null && pos != null) ? getter : EmptyBlockGetter.INSTANCE;
        BlockPos bp = (getter != null && pos != null) ? pos : BlockPos.ZERO;
        if (state.getCollisionShape(bg, bp).isEmpty()) {
            flags |= FLAG_WALKTHROUGH;
        }
        if (isWaterlogged(state)) {
            flags |= FLAG_WATERLOGGED;
        }
        return flags;
    }

    private static boolean isWaterlogged(BlockState state) {
        if (state.hasProperty(BlockStateProperties.WATERLOGGED)
            && state.getValue(BlockStateProperties.WATERLOGGED)) {
            return true;
        }
        FluidState fs = state.getFluidState();
        if (fs.isEmpty()) {
            return false;
        }
        Fluid type = fs.getType();
        return type == Fluids.WATER || type instanceof WaterFluid;
    }

    private static int detectAgeGrowth(BlockState state) {
        if (state.hasProperty(BlockStateProperties.AGE_7)) {
            return normalizeGrowth(state.getValue(BlockStateProperties.AGE_7), BlockStateProperties.MAX_AGE_7);
        }
        if (state.hasProperty(BlockStateProperties.AGE_5)) {
            return normalizeGrowth(state.getValue(BlockStateProperties.AGE_5), BlockStateProperties.MAX_AGE_5);
        }
        if (state.hasProperty(BlockStateProperties.AGE_4)) {
            return normalizeGrowth(state.getValue(BlockStateProperties.AGE_4), BlockStateProperties.MAX_AGE_4);
        }
        if (state.hasProperty(BlockStateProperties.AGE_3)) {
            return normalizeGrowth(state.getValue(BlockStateProperties.AGE_3), BlockStateProperties.MAX_AGE_3);
        }
        if (state.hasProperty(BlockStateProperties.AGE_2)) {
            return normalizeGrowth(state.getValue(BlockStateProperties.AGE_2), BlockStateProperties.MAX_AGE_2);
        }
        if (state.hasProperty(BlockStateProperties.AGE_1)) {
            return normalizeGrowth(state.getValue(BlockStateProperties.AGE_1), BlockStateProperties.MAX_AGE_1);
        }
        if (state.hasProperty(BlockStateProperties.AGE_15)) {
            return normalizeGrowth(state.getValue(BlockStateProperties.AGE_15), BlockStateProperties.MAX_AGE_15);
        }
        if (state.hasProperty(BlockStateProperties.AGE_25)) {
            return normalizeGrowth(state.getValue(BlockStateProperties.AGE_25), BlockStateProperties.MAX_AGE_25);
        }
        return MAX_GROWTH;
    }

    private static int wallBit(Direction dir) {
        return switch (dir) {
            case NORTH -> FLAG_WALL_NORTH;
            case SOUTH -> FLAG_WALL_SOUTH;
            case WEST -> FLAG_WALL_WEST;
            case EAST -> FLAG_WALL_EAST;
            case UP -> FLAG_WALL_UP;
            case DOWN -> 0;
        };
    }

    private static int facingWallMask(BlockState state, boolean invert) {
        Direction facing = null;
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        } else if (state.hasProperty(BlockStateProperties.FACING)) {
            facing = state.getValue(BlockStateProperties.FACING);
        }
        if (facing == null) {
            return FLAG_WALL_ATTACHED;
        }
        int bit = wallBit(invert ? facing.getOpposite() : facing);
        return bit != 0 ? (FLAG_WALL_ATTACHED | bit) : 0;
    }

    private static int mossyCarpetWallMask(BlockState state) {
        int mask = 0;
        if (state.getValue(MossyCarpetBlock.NORTH) != WallSide.NONE) mask |= FLAG_WALL_NORTH;
        if (state.getValue(MossyCarpetBlock.SOUTH) != WallSide.NONE) mask |= FLAG_WALL_SOUTH;
        if (state.getValue(MossyCarpetBlock.WEST) != WallSide.NONE) mask |= FLAG_WALL_WEST;
        if (state.getValue(MossyCarpetBlock.EAST) != WallSide.NONE) mask |= FLAG_WALL_EAST;
        return mask != 0 ? (FLAG_WALL_ATTACHED | mask) : 0;
    }

    private static int multifaceWallMask(BlockState state) {
        int mask = 0;
        if (MultifaceBlock.hasFace(state, Direction.NORTH)) mask |= FLAG_WALL_NORTH;
        if (MultifaceBlock.hasFace(state, Direction.SOUTH)) mask |= FLAG_WALL_SOUTH;
        if (MultifaceBlock.hasFace(state, Direction.WEST)) mask |= FLAG_WALL_WEST;
        if (MultifaceBlock.hasFace(state, Direction.EAST)) mask |= FLAG_WALL_EAST;
        if (MultifaceBlock.hasFace(state, Direction.UP)) mask |= FLAG_WALL_UP;
        return mask != 0 ? (FLAG_WALL_ATTACHED | mask) : 0;
    }

    /**
     * Computes the attached-face mask for a {@link VineBlock}. When {@code getter} and {@code pos}
     * are provided, each enabled face is verified against its neighbor via
     * {@link VineBlock#isAcceptableNeighbour} so vines dangling freely in open air stay
     * unpinned (only {@link #FLAG_TOP_ANCHORED}) while vines backed by a solid block are pinned.
     */
    private static int vineWallMask(BlockState state, BlockGetter getter, BlockPos pos, ThreadState ts) {
        int mask = 0;
        boolean checkNeighbor = getter != null && pos != null;
        BlockPos.MutableBlockPos cur = checkNeighbor ? ts.cursor() : null;
        int x = checkNeighbor ? pos.getX() : 0;
        int y = checkNeighbor ? pos.getY() : 0;
        int z = checkNeighbor ? pos.getZ() : 0;
        int maxY = checkNeighbor ? (getter.getMinY() + getter.getHeight() - 1) : 0;

        if (state.getValue(VineBlock.NORTH)
            && (!checkNeighbor || VineBlock.isAcceptableNeighbour(getter, cur.set(x, y, z - 1), Direction.NORTH))) {
            mask |= FLAG_WALL_NORTH;
        }
        if (state.getValue(VineBlock.SOUTH)
            && (!checkNeighbor || VineBlock.isAcceptableNeighbour(getter, cur.set(x, y, z + 1), Direction.SOUTH))) {
            mask |= FLAG_WALL_SOUTH;
        }
        if (state.getValue(VineBlock.WEST)
            && (!checkNeighbor || VineBlock.isAcceptableNeighbour(getter, cur.set(x - 1, y, z), Direction.WEST))) {
            mask |= FLAG_WALL_WEST;
        }
        if (state.getValue(VineBlock.EAST)
            && (!checkNeighbor || VineBlock.isAcceptableNeighbour(getter, cur.set(x + 1, y, z), Direction.EAST))) {
            mask |= FLAG_WALL_EAST;
        }
        if (state.getValue(VineBlock.UP)
            && (!checkNeighbor || (y + 1 <= maxY
                && VineBlock.isAcceptableNeighbour(getter, cur.set(x, y + 1, z), Direction.UP)))) {
            mask |= FLAG_WALL_UP;
        }
        return mask != 0 ? (FLAG_WALL_ATTACHED | mask) : 0;
    }

    /**
     * Scans a contiguous vertical plant chain and returns {@code (colHeight << 4) | colIdx},
     * with {@code 1 <= colHeight <= 15} and {@code 0 <= colIdx < colHeight}.
     *
     * <p>At most {@code MAX_CHAIN_HEIGHT - 1} ({@code 14}) steps are taken from {@code pos},
     * keeping every lookup strictly inside {@code RenderSectionRegion}'s {@code 3x3x3} section
     * window ({@code +-16} blocks around the compiled center section) and within world height.
     */
    private static int scanChain(BlockGetter getter, BlockPos pos, ThreadState ts, int kind, boolean topAnchored) {
        if (getter == null || pos == null) {
            return 1 << 4;
        }
        int minY = getter.getMinY();
        int maxY = minY + getter.getHeight() - 1;
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        int anchorStep = topAnchored ? 1 : -1;
        int tipStep = -anchorStep;
        int budget = MAX_CHAIN_HEIGHT - 1;
        BlockPos.MutableBlockPos cur = ts.cursor();

        int towardAnchor = 0;
        while (towardAnchor < budget) {
            int ny = y + (towardAnchor + 1) * anchorStep;
            if (ny < minY || ny > maxY) {
                break;
            }
            if (!matchesChain(getter.getBlockState(cur.set(x, ny, z)).getBlock(), kind)) {
                break;
            }
            towardAnchor++;
        }

        int towardTip = 0;
        int rem = budget - towardAnchor;
        while (towardTip < rem) {
            int ny = y + (towardTip + 1) * tipStep;
            if (ny < minY || ny > maxY) {
                break;
            }
            if (!matchesChain(getter.getBlockState(cur.set(x, ny, z)).getBlock(), kind)) {
                break;
            }
            towardTip++;
        }

        int height = towardAnchor + 1 + towardTip;
        return (height << 4) | towardAnchor;
    }

    private static boolean matchesChain(Block block, int kind) {
        return switch (kind) {
            case CHAIN_SUGAR_CANE -> block instanceof SugarCaneBlock;
            case CHAIN_BAMBOO -> block instanceof BambooStalkBlock;
            case CHAIN_TWISTING_VINES -> block instanceof TwistingVinesBlock
                || block instanceof TwistingVinesPlantBlock;
            case CHAIN_BIG_DRIPLEAF -> block instanceof BigDripleafBlock
                || block instanceof BigDripleafStemBlock;
            case CHAIN_KELP -> block instanceof KelpBlock || block instanceof KelpPlantBlock;
            case CHAIN_CAVE_VINES -> block instanceof CaveVinesBlock || block instanceof CaveVinesPlantBlock;
            case CHAIN_WEEPING_VINES -> block instanceof WeepingVinesBlock
                || block instanceof WeepingVinesPlantBlock;
            case CHAIN_HANGING_MOSS -> block instanceof HangingMossBlock;
            case CHAIN_VINE -> block instanceof VineBlock;
            default -> false;
        };
    }
}
