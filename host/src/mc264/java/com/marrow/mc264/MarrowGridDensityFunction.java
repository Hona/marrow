package com.marrow.mc264;

import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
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
 * Immutable, server-safe, data-only 2D grid {@link DensityFunction} registered as
 * {@code marrow:grid} in {@link BuiltInRegistries#DENSITY_FUNCTION_TYPE}.
 *
 * <p>Reads a row-major ({@code z * width + x}) raw binary grid once at codec decode time from
 * the mounted {@link VirtualPackV2} at {@code data/<ns>/marrow_worldgen/<path>}, where
 * {@code <ns>:<path>} is the {@code file} identifier (must end in {@code .bin}). Never reads
 * arbitrary filesystem paths and never executes mod code on world generation threads.
 *
 * <p>Each in-bounds cell is decoded as unsigned 8-bit ({@code "u8"}, default) or signed
 * little-endian 16-bit ({@code "i16_le"}), mapped as {@code (float) (raw * scale + offset)}, and
 * returned identically for every {@code y} coordinate ({@link #domainAxes()} is
 * {@code AXIS_X | AXIS_Z}). Coordinates outside {@code [originX, originX + width * cell)} by
 * {@code [originZ, originZ + height * cell)} return {@code (float) outside}.
 *
 * <p>Contains zero client-only references, zero reflection, and performs zero heap allocations
 * per {@link #sampleValue} or {@link #sampleVolume} call.
 */
public final class MarrowGridDensityFunction implements DensityFunction, DensitySampler {
    /** Registry ID for {@code marrow:grid} in {@link BuiltInRegistries#DENSITY_FUNCTION_TYPE}. */
    public static final Identifier TYPE_ID = Identifier.fromNamespaceAndPath("marrow", "grid");

    /** Server-data directory prefix (relative to {@code data/<ns>/}) containing raw grid files. */
    public static final String WORLDGEN_DIR_PREFIX = "marrow_worldgen/";

    /** Required file extension for {@code marrow:grid} binary payloads. */
    public static final String BIN_SUFFIX = ".bin";

    /** Maximum allowed grid {@code width} or {@code height} in cells. */
    public static final int MAX_DIMENSION = 65_536;

    /** Maximum allowed {@code cell} side length in blocks. */
    public static final int MAX_CELL = 65_536;

    /** Maximum allowed raw grid payload size in bytes (64 MiB, matching {@link VirtualPackV2#MAX_SECTION_BYTES}). */
    public static final long MAX_GRID_BYTES = VirtualPackV2.MAX_SECTION_BYTES;

    private static final int DATA_PREFIX_LEN = "data/".length();
    private static final List<Integer> DEFAULT_ORIGIN = List.of(Integer.valueOf(0), Integer.valueOf(0));

    /** Supported raw cell encodings for {@code marrow:grid}. */
    public enum Format {
        /** Unsigned 8-bit integer per cell ({@code 0..255}). */
        U8("u8", 1),
        /** Signed little-endian 16-bit integer per cell ({@code -32768..32767}). */
        I16_LE("i16_le", 2);

        private final String id;
        private final int bytesPerCell;

        Format(String id, int bytesPerCell) {
            this.id = id;
            this.bytesPerCell = bytesPerCell;
        }

        /** Canonical JSON {@code format} string. */
        public String id() {
            return id;
        }

        /** Encoded width of one grid cell in bytes. */
        public int bytesPerCell() {
            return bytesPerCell;
        }

        /** Parses a canonical format string, rejecting unknown names. */
        public static DataResult<Format> parse(String raw) {
            if ("u8".equals(raw)) {
                return DataResult.success(U8);
            }
            if ("i16_le".equals(raw)) {
                return DataResult.success(I16_LE);
            }
            return DataResult.error(
                () -> "marrow:grid: unsupported format '" + raw + "' (expected 'u8' or 'i16_le')"
            );
        }
    }

    private static final Codec<Format> FORMAT_CODEC = Codec.STRING.comapFlatMap(Format::parse, Format::id);

    private static final Codec<List<Integer>> ORIGIN_CODEC = Codec.INT.listOf().validate(
        list -> list.size() == 2
            ? DataResult.success(list)
            : DataResult.error(
                () -> "marrow:grid: 'origin' must be a 2-element [x, z] integer list, got " + list.size()
            )
    );

    private static Codec<Double> finiteDoubleCodec(String field) {
        return Codec.DOUBLE.validate(
            value -> value != null && Double.isFinite(value.doubleValue())
                ? DataResult.success(value)
                : DataResult.error(() -> "marrow:grid: '" + field + "' must be finite, got " + value)
        );
    }

    /** Decoded, immutable JSON configuration for a {@code marrow:grid} node. */
    record Spec(
        Identifier file,
        int width,
        int height,
        Format format,
        int cell,
        int originX,
        int originZ,
        double outside,
        double scale,
        double offset
    ) {
        List<Integer> originList() {
            if (originX == 0 && originZ == 0) {
                return DEFAULT_ORIGIN;
            }
            return List.of(Integer.valueOf(originX), Integer.valueOf(originZ));
        }
    }

    private static final MapCodec<Spec> SPEC_CODEC = RecordCodecBuilder.mapCodec(instance ->
        instance.group(
            Identifier.CODEC.fieldOf("file").forGetter(Spec::file),
            Codec.INT.fieldOf("width").forGetter(Spec::width),
            Codec.INT.fieldOf("height").forGetter(Spec::height),
            FORMAT_CODEC.optionalFieldOf("format", Format.U8).forGetter(Spec::format),
            Codec.INT.optionalFieldOf("cell", Integer.valueOf(1)).forGetter(Spec::cell),
            ORIGIN_CODEC.optionalFieldOf("origin", DEFAULT_ORIGIN).forGetter(Spec::originList),
            finiteDoubleCodec("outside").optionalFieldOf("outside", Double.valueOf(0.0)).forGetter(Spec::outside),
            finiteDoubleCodec("scale").optionalFieldOf("scale", Double.valueOf(1.0)).forGetter(Spec::scale),
            finiteDoubleCodec("offset").optionalFieldOf("offset", Double.valueOf(0.0)).forGetter(Spec::offset)
        ).apply(instance, (file, width, height, format, cell, origin, outside, scale, offset) ->
            new Spec(
                file,
                width.intValue(),
                height.intValue(),
                format,
                cell.intValue(),
                origin.get(0).intValue(),
                origin.get(1).intValue(),
                outside.doubleValue(),
                scale.doubleValue(),
                offset.doubleValue()
            )
        )
    );

    /** Registered {@link MapCodec} backed by {@link Mc264Adapter}'s active {@link VirtualPackV2}. */
    public static final MapCodec<MarrowGridDensityFunction> MAP_CODEC =
        mapCodec(Mc264Adapter::activeVirtualPack);

    private final Spec spec;
    private final int width;
    private final int height;
    private final boolean i16Le;
    private final int cell;
    private final long originX;
    private final long originZ;
    private final float outsideF;
    private final double scale;
    private final double offset;
    private final byte[] data;
    private final Interval range;
    private final long dataHash;
    private final int cachedHash;

    private MarrowGridDensityFunction(Spec spec, float outsideF, byte[] data, Interval range) {
        this.spec = spec;
        this.width = spec.width();
        this.height = spec.height();
        this.i16Le = spec.format() == Format.I16_LE;
        this.cell = spec.cell();
        this.originX = spec.originX();
        this.originZ = spec.originZ();
        this.outsideF = outsideF;
        this.scale = spec.scale();
        this.offset = spec.offset();
        this.data = data;
        this.range = range;
        this.dataHash = Xxh64.hash(data, 0, data.length, 0L);
        this.cachedHash = 31 * spec.hashCode() + Long.hashCode(this.dataHash);
    }

    /** Builds a {@link MapCodec} resolving grid files against {@code packSupplier}. */
    static MapCodec<MarrowGridDensityFunction> mapCodec(Supplier<VirtualPackV2> packSupplier) {
        Objects.requireNonNull(packSupplier, "packSupplier");
        return SPEC_CODEC.flatXmap(
            spec -> load(spec, packSupplier.get()),
            fn -> DataResult.success(fn.spec)
        );
    }

    /** Registers {@code marrow:grid} into {@link BuiltInRegistries#DENSITY_FUNCTION_TYPE} once before freeze. */
    public static void registerType() {
        if (!BuiltInRegistries.DENSITY_FUNCTION_TYPE.containsKey(TYPE_ID)) {
            ResourceKey<MapCodec<? extends DensityFunction>> key =
                ResourceKey.create(Registries.DENSITY_FUNCTION_TYPE, TYPE_ID);
            Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, key, MAP_CODEC);
        }
    }

    /** Validates {@code spec} and loads its immutable grid payload from {@code vpack}. */
    static DataResult<MarrowGridDensityFunction> load(Spec spec, VirtualPackV2 vpack) {
        if (spec == null || spec.file() == null) {
            return DataResult.error(() -> "marrow:grid: missing 'file'");
        }
        Identifier file = spec.file();
        String pathErr = validateFileId(file);
        if (pathErr != null) {
            return DataResult.error(() -> "marrow:grid: invalid file '" + file + "': " + pathErr);
        }
        Format format = spec.format();
        if (format == null) {
            return DataResult.error(() -> "marrow:grid '" + file + "': missing 'format'");
        }
        int width = spec.width();
        int height = spec.height();
        if (width < 1 || width > MAX_DIMENSION) {
            return DataResult.error(
                () -> "marrow:grid '" + file + "': 'width' must be in 1.." + MAX_DIMENSION + ", got " + width
            );
        }
        if (height < 1 || height > MAX_DIMENSION) {
            return DataResult.error(
                () -> "marrow:grid '" + file + "': 'height' must be in 1.." + MAX_DIMENSION + ", got " + height
            );
        }
        int cell = spec.cell();
        if (cell < 1 || cell > MAX_CELL) {
            return DataResult.error(
                () -> "marrow:grid '" + file + "': 'cell' must be in 1.." + MAX_CELL + ", got " + cell
            );
        }
        double outside = spec.outside();
        double scale = spec.scale();
        double offset = spec.offset();
        if (!Double.isFinite(outside)) {
            return DataResult.error(() -> "marrow:grid '" + file + "': 'outside' must be finite, got " + outside);
        }
        if (!Double.isFinite(scale)) {
            return DataResult.error(() -> "marrow:grid '" + file + "': 'scale' must be finite, got " + scale);
        }
        if (!Double.isFinite(offset)) {
            return DataResult.error(() -> "marrow:grid '" + file + "': 'offset' must be finite, got " + offset);
        }
        float outsideF = (float) outside;
        if (!Float.isFinite(outsideF)) {
            return DataResult.error(
                () -> "marrow:grid '" + file + "': 'outside' overflows finite float range: " + outside
            );
        }

        // width and height are in 1..65536 and bytesPerCell is 1 or 2, so this cannot overflow long.
        long expectedBytes = (long) width * (long) height * (long) format.bytesPerCell();
        if (expectedBytes > MAX_GRID_BYTES) {
            return DataResult.error(
                () -> "marrow:grid '" + file + "': expected size " + expectedBytes + " bytes ("
                    + width + "x" + height + " " + format.id() + ") exceeds maximum " + MAX_GRID_BYTES + " bytes"
            );
        }

        String ns = file.getNamespace();
        String relPath = WORLDGEN_DIR_PREFIX + file.getPath();
        String vfsKey = "data/" + ns + "/" + relPath;
        if (vpack == null) {
            return DataResult.error(
                () -> "marrow:grid: missing file '" + file + "' (" + vfsKey
                    + "): no virtual pack mounted (expected " + expectedBytes + " bytes, actual 0 bytes)"
            );
        }
        // VirtualPackV2 always returns a freshly copied byte[] (or shared empty array, rejected below).
        byte[] raw = readGridBytes(vpack, ns, relPath);
        if (raw == null) {
            return DataResult.error(
                () -> "marrow:grid: missing file '" + file + "' (" + vfsKey
                    + "): expected " + expectedBytes + " bytes, actual 0 bytes"
            );
        }
        if (raw.length != expectedBytes) {
            int actualBytes = raw.length;
            return DataResult.error(
                () -> "marrow:grid: size mismatch for file '" + file + "' (" + vfsKey
                    + "): expected " + expectedBytes + " bytes (" + width + "x" + height + " "
                    + format.id() + "), actual " + actualBytes + " bytes"
            );
        }

        int minRaw;
        int maxRaw;
        if (format == Format.I16_LE) {
            int first = readI16Le(raw, 0);
            minRaw = first;
            maxRaw = first;
            for (int off = 2; off < raw.length; off += 2) {
                int v = readI16Le(raw, off);
                if (v < minRaw) {
                    minRaw = v;
                } else if (v > maxRaw) {
                    maxRaw = v;
                }
            }
        } else {
            int first = raw[0] & 0xFF;
            minRaw = first;
            maxRaw = first;
            for (int off = 1; off < raw.length; off++) {
                int v = raw[off] & 0xFF;
                if (v < minRaw) {
                    minRaw = v;
                } else if (v > maxRaw) {
                    maxRaw = v;
                }
            }
        }

        // raw -> (float) (raw * scale + offset) is monotonic for finite scale and offset,
        // so checking both endpoints gives the exact mapped range (including negative scale).
        float mappedA = mapRaw(minRaw, scale, offset);
        float mappedB = mapRaw(maxRaw, scale, offset);
        if (!Float.isFinite(mappedA) || !Float.isFinite(mappedB)) {
            return DataResult.error(
                () -> "marrow:grid '" + file + "': scaled cell values overflow finite float range"
            );
        }
        float lo = Math.min(outsideF, Math.min(mappedA, mappedB));
        float hi = Math.max(outsideF, Math.max(mappedA, mappedB));
        Interval range = Interval.of(lo, hi);
        return DataResult.success(new MarrowGridDensityFunction(spec, outsideF, raw, range));
    }

    private static String validateFileId(Identifier file) {
        String ns = file.getNamespace();
        String path = file.getPath();
        if (!VirtualPackV2.isSafeBuiltinPackId(ns) || !VirtualPackV2.isSafeNamespace(ns)) {
            return "namespace must be lowercase [a-z0-9_.-]+ (1..128 chars, no leading/trailing '.' or '..')";
        }
        if (!VirtualPackV2.isSafePath(path) || path.contains("..")) {
            return "path must be a safe relative path without traversal or empty segments";
        }
        int segStart = 0;
        int len = path.length();
        for (int i = 0; i < len; i++) {
            char c = path.charAt(i);
            if (i == segStart && c == '.') {
                return "hidden dot-prefixed path segment is not allowed";
            }
            if (c == '/') {
                segStart = i + 1;
            }
        }
        int baseLen = len - segStart;
        if (baseLen <= BIN_SUFFIX.length() || !path.endsWith(BIN_SUFFIX)) {
            return "path must end with '" + BIN_SUFFIX + "' and have a non-empty file name";
        }
        long fullLen = (long) DATA_PREFIX_LEN + ns.length() + 1L + WORLDGEN_DIR_PREFIX.length() + len;
        if (fullLen > VirtualPackV2.MAX_PATH_BYTES) {
            return "resolved VFS path exceeds " + VirtualPackV2.MAX_PATH_BYTES + " bytes";
        }
        return null;
    }

    private static byte[] readGridBytes(VirtualPackV2 vpack, String namespace, String relPath) {
        int extra = vpack.extraDataLayerCount();
        for (int layer = extra; layer >= 1; layer--) {
            byte[] hit = vpack.getExtraDataLayerResource(layer, namespace, relPath);
            if (hit != null) {
                return hit;
            }
        }
        return vpack.getResource(true, namespace, relPath);
    }

    private static int readI16Le(byte[] buf, int off) {
        return (short) ((buf[off] & 0xFF) | ((buf[off + 1] & 0xFF) << 8));
    }

    private static float mapRaw(int raw, double scale, double offset) {
        return (float) (raw * scale + offset);
    }

    /** Returns the configured {@code file} identifier. */
    public Identifier file() {
        return spec.file();
    }

    /** Returns the grid width in cells (along X). */
    public int width() {
        return width;
    }

    /** Returns the grid height in cells (along Z). */
    public int height() {
        return height;
    }

    /** Returns the cell encoding format. */
    public Format format() {
        return spec.format();
    }

    /** Returns the cell side length in blocks. */
    public int cell() {
        return cell;
    }

    /** Returns the minimum block X coordinate covered by cell column 0. */
    public int originX() {
        return spec.originX();
    }

    /** Returns the minimum block Z coordinate covered by cell row 0. */
    public int originZ() {
        return spec.originZ();
    }

    /** Returns the configured out-of-bounds value. */
    public double outside() {
        return spec.outside();
    }

    /** Returns the configured in-bounds multiplier. */
    public double scale() {
        return scale;
    }

    /** Returns the configured in-bounds additive offset. */
    public double offset() {
        return offset;
    }

    /** Evaluates the grid at block column {@code (x, z)} with zero allocations. */
    public float sampleXz(int x, int z) {
        long dx = (long) x - originX;
        if (dx < 0L) {
            return outsideF;
        }
        long cx = dx / cell;
        if (cx >= width) {
            return outsideF;
        }
        return sampleColumn((int) cx, z);
    }

    private float sampleColumn(int col, int z) {
        long dz = (long) z - originZ;
        if (dz < 0L) {
            return outsideF;
        }
        long cz = dz / cell;
        if (cz >= height) {
            return outsideF;
        }
        int cellIdx = (int) cz * width + col;
        int raw = i16Le ? readI16Le(data, cellIdx << 1) : (data[cellIdx] & 0xFF);
        return mapRaw(raw, scale, offset);
    }

    @Override
    public DensitySampler compileSampler(CompileContext context) {
        return this;
    }

    @Override
    public DensityFunction rewriteChildren(DfRewriteRule rule) {
        return this;
    }

    @Override
    public Interval range() {
        return range;
    }

    @Override
    public int domainAxes() {
        return AXIS_X | AXIS_Z;
    }

    @Override
    public MapCodec<? extends DensityFunction> codec() {
        return MAP_CODEC;
    }

    @Override
    public String getDebugName() {
        return "marrow:grid(" + spec.file() + ")";
    }

    @Override
    public float sampleValue(SamplerContext context, int x, int y, int z) {
        return sampleXz(x, z);
    }

    @Override
    public void sampleVolume(SamplerContext context, DensityBuffer buffer, DensityVolume volume) {
        int sizeY = volume.sizeY();
        if (sizeY <= 0) {
            return;
        }
        int sizeX = volume.sizeX();
        int sizeZ = volume.sizeZ();
        for (int ix = 0; ix < sizeX; ix++) {
            long dx = (long) volume.blockX(ix) - originX;
            long cx = dx < 0L ? -1L : dx / cell;
            if (cx < 0L || cx >= width) {
                for (int iz = 0; iz < sizeZ; iz++) {
                    buffer.setRange(volume.indexUnchecked(ix, 0, iz), sizeY, outsideF);
                }
                continue;
            }
            int col = (int) cx;
            for (int iz = 0; iz < sizeZ; iz++) {
                float v = sampleColumn(col, volume.blockZ(iz));
                buffer.setRange(volume.indexUnchecked(ix, 0, iz), sizeY, v);
            }
        }
    }

    @Override
    public int hashCode() {
        return cachedHash;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof MarrowGridDensityFunction other)) {
            return false;
        }
        return cachedHash == other.cachedHash
            && dataHash == other.dataHash
            && spec.equals(other.spec)
            && Arrays.equals(data, other.data);
    }

    @Override
    public String toString() {
        return "MarrowGridDensityFunction[file=" + spec.file()
            + ", width=" + width
            + ", height=" + height
            + ", format=" + spec.format().id()
            + ", cell=" + cell
            + ", origin=[" + spec.originX() + ", " + spec.originZ() + "]"
            + ", outside=" + spec.outside()
            + ", scale=" + scale
            + ", offset=" + offset + "]";
    }
}
