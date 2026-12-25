package com.marrow.mc264;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Interval;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

/**
 * Deterministic, world-seed-salted, zero-allocation 2D/3D domain-warped jittered Voronoi
 * {@link DensityFunction} registered as {@code marrow:cellular} in
 * {@link BuiltInRegistries#DENSITY_FUNCTION_TYPE}.
 *
 * <p>Shares {@link Mc264BiomeRegions#sampleCellular} bit-for-bit so biome {@code cell_range}
 * overlays (for example rare deep-cave biomes) and {@code Aquifer.Config.exclusion} masks match
 * identically across the entire world.
 *
 * <p>When {@code cell_range} is omitted, outputs the raw cell value in {@code [0.0, 1.0)}.
 * When {@code cell_range: [min, max]} is supplied, outputs {@code 1.0} inside the range (and
 * inside optional {@code y_range: [minY, maxY]}) and {@code 0.0} outside.
 */
public final class MarrowCellularDensityFunction implements DensityFunction {
    /** Registry ID for {@code marrow:cellular} in {@link BuiltInRegistries#DENSITY_FUNCTION_TYPE}. */
    public static final Identifier TYPE_ID = Identifier.fromNamespaceAndPath("marrow", "cellular");

    private static final Interval UNIT_RANGE = Interval.of(0.0f, 1.0f);
    private static volatile long activeWorldSeed;

    /** Registered {@link MapCodec} for {@code marrow:cellular}. */
    public static final MapCodec<MarrowCellularDensityFunction> MAP_CODEC = RecordCodecBuilder.<MarrowCellularDensityFunction>mapCodec(
        inst -> inst.group(
            Codec.doubleRange(1.0, Mc264BiomeRegions.MAX_CELL_SIZE).optionalFieldOf("cell_size", 500.0).forGetter(f -> f.cellSize),
            Codec.doubleRange(0.0, Mc264BiomeRegions.MAX_CELL_SIZE).optionalFieldOf("cell_height", 0.0).forGetter(f -> f.cellHeight),
            Codec.doubleRange(0.0, 1.0).optionalFieldOf("jitter", Mc264BiomeRegions.DEFAULT_JITTER).forGetter(f -> f.jitter),
            Codec.doubleRange(0.0, 1.0).optionalFieldOf("warp", 0.0).forGetter(f -> f.warp),
            Codec.LONG.optionalFieldOf("salt", 0L).forGetter(f -> f.salt),
            Codec.DOUBLE.listOf().optionalFieldOf("cell_range", List.of()).forGetter(MarrowCellularDensityFunction::cellRangeList),
            Codec.INT.listOf().optionalFieldOf("y_range", List.of()).forGetter(MarrowCellularDensityFunction::yRangeList)
        ).apply(inst, MarrowCellularDensityFunction::fromCodec)
    ).validate(MarrowCellularDensityFunction::validate);

    private final double cellSize;
    private final double cellHeight;
    private final double jitter;
    private final double warp;
    private final long salt;
    private final boolean hasCellRange;
    private final double cellMin;
    private final double cellMax;
    private final int minY;
    private final int maxY;
    private final boolean hasFixedSeed;
    private final long fixedSeed;
    private final String validationError;

    /** Creates a {@code marrow:cellular} function reading the active server world seed on compile. */
    public MarrowCellularDensityFunction(
        double cellSize,
        double cellHeight,
        double jitter,
        double warp,
        long salt,
        boolean hasCellRange,
        double cellMin,
        double cellMax,
        int minY,
        int maxY
    ) {
        this(cellSize, cellHeight, jitter, warp, salt, hasCellRange, cellMin, cellMax, minY, maxY, false, 0L, null);
    }

    /** Creates a {@code marrow:cellular} function pinned to an explicit {@code worldSeed}. */
    public static MarrowCellularDensityFunction withSeed(
        long worldSeed,
        double cellSize,
        double cellHeight,
        double jitter,
        double warp,
        long salt,
        boolean hasCellRange,
        double cellMin,
        double cellMax,
        int minY,
        int maxY
    ) {
        return new MarrowCellularDensityFunction(
            cellSize, cellHeight, jitter, warp, salt, hasCellRange, cellMin, cellMax, minY, maxY, true, worldSeed, null);
    }

    private MarrowCellularDensityFunction(
        double cellSize,
        double cellHeight,
        double jitter,
        double warp,
        long salt,
        boolean hasCellRange,
        double cellMin,
        double cellMax,
        int minY,
        int maxY,
        boolean hasFixedSeed,
        long fixedSeed,
        String validationError
    ) {
        this.cellSize = cellSize;
        this.cellHeight = cellHeight >= 4.0 ? cellHeight : 0.0;
        this.jitter = jitter;
        this.warp = warp;
        this.salt = salt;
        this.hasCellRange = hasCellRange;
        this.cellMin = cellMin;
        this.cellMax = cellMax;
        this.minY = minY;
        this.maxY = maxY;
        this.hasFixedSeed = hasFixedSeed;
        this.fixedSeed = fixedSeed;
        this.validationError = validationError;
    }

    private static MarrowCellularDensityFunction fromCodec(
        double cellSize,
        double cellHeight,
        double jitter,
        double warp,
        long salt,
        List<Double> cellRange,
        List<Integer> yRange
    ) {
        boolean hasCr = false;
        double cMin = 0.0;
        double cMax = 1.0;
        String err = null;
        if (!cellRange.isEmpty()) {
            if (cellRange.size() != 2) {
                err = "marrow:cellular: cell_range must have 2 elements [min, max]";
            } else {
                cMin = cellRange.get(0).doubleValue();
                cMax = cellRange.get(1).doubleValue();
                if (!Double.isFinite(cMin) || !Double.isFinite(cMax) || cMin < 0.0 || cMax > 1.0 || cMin > cMax) {
                    err = "marrow:cellular: cell_range must satisfy 0 <= min <= max <= 1";
                } else {
                    hasCr = true;
                }
            }
        }
        int yMin = Integer.MIN_VALUE;
        int yMax = Integer.MAX_VALUE;
        if (err == null && !yRange.isEmpty()) {
            if (yRange.size() != 2 || yRange.get(0).intValue() > yRange.get(1).intValue()) {
                err = "marrow:cellular: y_range must have 2 elements [min, max] with min <= max";
            } else {
                yMin = yRange.get(0).intValue();
                yMax = yRange.get(1).intValue();
            }
        }
        return new MarrowCellularDensityFunction(
            cellSize, cellHeight, jitter, warp, salt, hasCr, cMin, cMax, yMin, yMax, false, 0L, err);
    }

    private static DataResult<MarrowCellularDensityFunction> validate(MarrowCellularDensityFunction fn) {
        if (fn.validationError != null) {
            return DataResult.error(() -> fn.validationError);
        }
        return DataResult.success(fn);
    }

    private List<Double> cellRangeList() {
        return hasCellRange ? List.of(Double.valueOf(cellMin), Double.valueOf(cellMax)) : List.of();
    }

    private List<Integer> yRangeList() {
        return hasYRange() ? List.of(Integer.valueOf(minY), Integer.valueOf(maxY)) : List.of();
    }

    private boolean hasYRange() {
        return minY != Integer.MIN_VALUE || maxY != Integer.MAX_VALUE;
    }

    /** Sets the active world seed used when compiling datapack {@code marrow:cellular} functions. */
    public static void setActiveWorldSeed(long seed) {
        activeWorldSeed = seed;
    }

    /** Registers {@code marrow:cellular} into {@link BuiltInRegistries#DENSITY_FUNCTION_TYPE} before freeze. */
    public static void registerType() {
        if (!BuiltInRegistries.DENSITY_FUNCTION_TYPE.containsKey(TYPE_ID)) {
            ResourceKey<MapCodec<? extends DensityFunction>> key =
                ResourceKey.create(Registries.DENSITY_FUNCTION_TYPE, TYPE_ID);
            Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, key, MAP_CODEC);
        }
    }

    /** Evaluates this function at {@code (x, y, z)} for {@code worldSeed}. */
    public float eval(long worldSeed, int x, int y, int z) {
        if (y < minY || y > maxY) {
            return 0.0f;
        }
        double v = Mc264BiomeRegions.sampleCellular(worldSeed, salt, x, y, z, cellSize, cellHeight, jitter, warp);
        if (hasCellRange) {
            return (v >= cellMin && v <= cellMax) ? 1.0f : 0.0f;
        }
        return (float) v;
    }

    @Override
    public DensitySampler compileSampler(CompileContext context) {
        long seed = hasFixedSeed ? fixedSeed : activeWorldSeed;
        return new Compiled(this, seed);
    }

    @Override
    public DensityFunction rewriteChildren(DfRewriteRule rule) {
        return this;
    }

    @Override
    public Interval range() {
        return UNIT_RANGE;
    }

    @Override
    public int domainAxes() {
        return (cellHeight > 0.0 || hasYRange()) ? (AXIS_X | AXIS_Y | AXIS_Z) : (AXIS_X | AXIS_Z);
    }

    @Override
    public MapCodec<? extends DensityFunction> codec() {
        return MAP_CODEC;
    }

    @Override
    public String getDebugName() {
        return "marrow:cellular(size=" + cellSize + ",salt=" + salt + ")";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MarrowCellularDensityFunction other)) return false;
        return Double.compare(cellSize, other.cellSize) == 0
            && Double.compare(cellHeight, other.cellHeight) == 0
            && Double.compare(jitter, other.jitter) == 0
            && Double.compare(warp, other.warp) == 0
            && salt == other.salt
            && hasCellRange == other.hasCellRange
            && Double.compare(cellMin, other.cellMin) == 0
            && Double.compare(cellMax, other.cellMax) == 0
            && minY == other.minY
            && maxY == other.maxY
            && hasFixedSeed == other.hasFixedSeed
            && fixedSeed == other.fixedSeed;
    }

    @Override
    public int hashCode() {
        return Objects.hash(
            Double.valueOf(cellSize), Double.valueOf(cellHeight), Double.valueOf(jitter),
            Double.valueOf(warp), Long.valueOf(salt), Boolean.valueOf(hasCellRange),
            Double.valueOf(cellMin), Double.valueOf(cellMax),
            Integer.valueOf(minY), Integer.valueOf(maxY),
            Boolean.valueOf(hasFixedSeed), Long.valueOf(fixedSeed));
    }

    private record Compiled(MarrowCellularDensityFunction fn, long seed) implements DensitySampler {
        @Override
        public float sampleValue(SamplerContext context, int x, int y, int z) {
            return fn.eval(seed, x, y, z);
        }

        @Override
        public void sampleVolume(SamplerContext context, DensityBuffer buffer, DensityVolume volume) {
            int sizeY = volume.sizeY();
            if (sizeY <= 0) return;
            int sizeX = volume.sizeX();
            int sizeZ = volume.sizeZ();
            boolean flatY = fn.cellHeight <= 0.0 && !fn.hasYRange();
            for (int ix = 0; ix < sizeX; ix++) {
                int bx = volume.blockX(ix);
                for (int iz = 0; iz < sizeZ; iz++) {
                    int bz = volume.blockZ(iz);
                    if (flatY) {
                        buffer.setRange(volume.indexUnchecked(ix, 0, iz), sizeY, fn.eval(seed, bx, 0, bz));
                    } else if (fn.cellHeight <= 0.0) {
                        double raw = Mc264BiomeRegions.sampleCellular(
                            seed, fn.salt, bx, 0, bz, fn.cellSize, 0.0, fn.jitter, fn.warp);
                        float inVal = fn.hasCellRange ? ((raw >= fn.cellMin && raw <= fn.cellMax) ? 1.0f : 0.0f) : (float) raw;
                        for (int iy = 0; iy < sizeY; iy++) {
                            int by = volume.blockY(iy);
                            buffer.set(volume.indexUnchecked(ix, iy, iz), (by >= fn.minY && by <= fn.maxY) ? inVal : 0.0f);
                        }
                    } else {
                        for (int iy = 0; iy < sizeY; iy++) {
                            buffer.set(volume.indexUnchecked(ix, iy, iz), fn.eval(seed, bx, volume.blockY(iy), bz));
                        }
                    }
                }
            }
        }
    }
}