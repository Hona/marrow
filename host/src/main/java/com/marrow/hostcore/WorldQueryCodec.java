package com.marrow.hostcore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Canonical little-endian {@code MWQ1} v1 async world-query sideband ring codec, {@code MTS1} v1
 * terrain-sample grid codec, read-only Anvil {@code .mca} discovery/header helpers, operator
 * {@code marrow.worldgen_preview.*} policy parser, and bounded priority scheduler queue (#363, #364).
 *
 * <p>Matches {@code packages/core/wire/mts1.blood}, {@code packages/sdk/world_query.blood}, and
 * {@code packages/runtime/world_query_bridge.blood} byte-for-byte. Zero Minecraft dependencies and
 * zero reflection so every invariant is testable without {@code MARROW_MC264_CP}.
 */
public final class WorldQueryCodec {

    /** Little-endian FourCC magic for {@code MWQ1} sideband ring records ({@code "MWQ1"}). */
    public static final int MWQ1_MAGIC = 0x3151_574D;
    /** Current {@code MWQ1} wire version. */
    public static final int MWQ1_VERSION = 1;

    // MWQ1 request ops (native -> JVM).
    public static final int REQ_REGIONS = 1;
    public static final int REQ_REGION_MASK = 2;
    public static final int REQ_SAVED_CHUNK = 3;
    public static final int REQ_TERRAIN_SAMPLE = 4;
    public static final int REQ_CANCEL = 5;
    public static final int REQ_CANCEL_ALL = 6;

    // MWQ1 response ops (JVM -> native).
    public static final int RESP_DONE = 1;
    public static final int RESP_RESET = 2;

    // MWQ1 record sizes (bytes).
    public static final int CTRL_HDR_BYTES = 8;
    public static final int REQ_CANCEL_BYTES = 20;
    public static final int REQ_REGIONS_BYTES = 24;
    public static final int REQ_REGION_MASK_BYTES = 32;
    public static final int REQ_SAVED_CHUNK_BYTES = 44;
    public static final int REQ_TERRAIN_SAMPLE_BYTES = 44;
    public static final int MAX_REQ_RECORD_BYTES = 44;
    public static final int RESP_DONE_HDR_BYTES = 48;
    public static final int MAX_PAYLOAD_BYTES = ChunkSnapshotCodec.MAX_SNAPSHOT_BYTES;
    public static final int MAX_RESP_RECORD_BYTES = RESP_DONE_HDR_BYTES + MAX_PAYLOAD_BYTES;
    /** Free-space reserve kept in {@code marrow.world_query_resp_ring} for zero-payload/reset records. */
    public static final long RESP_RING_CONTROL_RESERVE_BYTES = 64L * 1024L;

    // WorldQueryDone.kind.
    public static final int KIND_REGIONS = 1;
    public static final int KIND_REGION_MASK = 2;
    public static final int KIND_SAVED_CHUNK = 3;
    public static final int KIND_TERRAIN_SAMPLE = 4;

    // WorldQueryDone.status.
    public static final int STATUS_OK = 0;
    public static final int STATUS_MISSING = 1;
    public static final int STATUS_BELOW_MIN = 2;
    public static final int STATUS_OLD_VERSION = 3;
    public static final int STATUS_NEWER_VERSION = 4;
    public static final int STATUS_CANCELLED = 5;
    public static final int STATUS_ERR = 6;

    // saved_chunk_req flags.
    public static final int SAVED_FLAG_ALLOW_UPGRADE = 1;
    public static final int SAVED_FLAG_NO_LIGHT = 2;
    public static final int SAVED_FLAG_NO_BIOMES = 4;
    public static final int SAVED_FLAG_VALID_MASK =
        SAVED_FLAG_ALLOW_UPGRADE | SAVED_FLAG_NO_LIGHT | SAVED_FLAG_NO_BIOMES;

    // TerrainSampleReq.detail.
    public static final int DETAIL_FAST_GRID = 0;
    public static final int DETAIL_TERRAIN = 1;
    /**
     * Internal {@code MWQ1_REQ_TERRAIN_SAMPLE} flag (native runtime to JVM only; rejected on public
     * {@code TerrainSampleReq.flags}): skip the vanilla {@code ChunkGenerator} step and return only
     * {@code (dim, sea_level, min_y, seed)} with an empty payload for a {@code REPLACE_DIM} provider.
     */
    public static final int TERRAIN_FLAG_SKIP_VANILLA = 0x8000_0000;
    public static final int TERRAIN_FLAG_VALID_MASK = TERRAIN_FLAG_SKIP_VANILLA;
    public static final int TERRAIN_MIN_CHUNK_COORD = -134_217_728;
    public static final int TERRAIN_MAX_CHUNK_COORD = 134_217_727;

    // Anvil region constants.
    public static final int REGION_MASK_BYTES = 128;
    public static final int REGION_COORD_BYTES = 8;
    public static final int MCA_HEADER_BYTES = 4096;
    public static final int MCA_CHUNKS_PER_REGION = 1024;
    public static final int MAX_REGIONS = MAX_PAYLOAD_BYTES / REGION_COORD_BYTES;

    // Queue and concurrency limits.
    public static final int MAX_QUEUED_PER_MOD = 256;
    public static final int MAX_QUEUED_GLOBAL = 512;
    public static final int MAX_CONCURRENT_READS = 8;
    public static final long MAX_UNCLAIMED_BYTES_PER_MOD = 64L * 1024L * 1024L;
    public static final double DEFAULT_MAX_MSPT = 35.0;

    // Canonical MTS1 v1 constants.
    /** Little-endian FourCC magic for {@code MTS1} terrain-sample grids ({@code "MTS1"}). */
    public static final int MTS1_MAGIC = 0x3153_544D;
    /** Current {@code MTS1} format version. */
    public static final int MTS1_VERSION = 1;
    /** Fixed {@code MTS1} header length in bytes. */
    public static final int MTS1_HEADER_BYTES = 32;
    /** Fixed {@code MTS1} per-column sample record length in bytes. */
    public static final int MTS1_RECORD_BYTES = 16;
    /** Maximum samples ({@code count_x * count_z}) per {@code MTS1} payload. */
    public static final int MTS1_MAX_SAMPLES = 1024;
    /** Maximum byte length of one {@code MTS1} payload ({@code 16,416}). */
    public static final int MTS1_MAX_BYTES = MTS1_HEADER_BYTES + MTS1_MAX_SAMPLES * MTS1_RECORD_BYTES;

    public static final int MTS1_FLAG_PREVIEW_ONLY = ChunkSnapshotCodec.FLAG_PREVIEW_ONLY;
    public static final int MTS1_FLAG_HAS_MOD_PREVIEW = ChunkSnapshotCodec.FLAG_HAS_MOD_PREVIEW;
    public static final int MTS1_FLAG_UNPREVIEWED_GEN_MOD = ChunkSnapshotCodec.FLAG_UNPREVIEWED_GEN_MOD;
    public static final int MTS1_FLAG_PREVIEW_PARTIAL = ChunkSnapshotCodec.FLAG_PREVIEW_PARTIAL;
    public static final int MTS1_FLAG_VALID_MASK =
        MTS1_FLAG_PREVIEW_ONLY
        | MTS1_FLAG_HAS_MOD_PREVIEW
        | MTS1_FLAG_UNPREVIEWED_GEN_MOD
        | MTS1_FLAG_PREVIEW_PARTIAL;
    public static final int MTS1_ACCURACY_BASE_NOISE = ChunkSnapshotCodec.ACCURACY_BASE_NOISE;

    // Host-only system properties.
    public static final String PROP_PREFIX = "marrow.worldgen_preview.";
    public static final String PROP_MAX_CONCURRENT = "marrow.worldgen_preview.max_concurrent";
    public static final String PROP_MAX_MSPT = "marrow.worldgen_preview.max_mspt";
    public static final String PROP_ENABLED = "marrow.worldgen_preview.enabled";
    private static final Set<String> KNOWN_PROPERTIES = Set.of(
        PROP_MAX_CONCURRENT,
        PROP_MAX_MSPT,
        PROP_ENABLED
    );

    private static final Pattern REGION_FILE_PATTERN =
        Pattern.compile("^r\\.(0|-?[1-9][0-9]{0,9})\\.(0|-?[1-9][0-9]{0,9})\\.mca$");
    private static final byte[] EMPTY_BYTES = new byte[0];

    private WorldQueryCodec() {}

    /** Returns {@code true} when {@code name} is a recognized {@code marrow.worldgen_preview.*} property. */
    public static boolean isKnownProperty(String name) {
        return name != null && KNOWN_PROPERTIES.contains(name);
    }

    /** Returns the default {@code DETAIL_TERRAIN} concurrency {@code clamp(cpus / 4, 1, 2)}. */
    public static int defaultMaxConcurrent(int availableProcessors) {
        int q = Math.max(1, availableProcessors) / 4;
        return Math.max(1, Math.min(2, q));
    }

    /** Operator-configurable worldgen preview throttling policy. */
    public record Policy(int maxConcurrent, double maxMspt, boolean enabled) {
        public Policy {
            if (maxConcurrent < 1 || maxConcurrent > 8) {
                throw new IllegalArgumentException("maxConcurrent out of range 1..8: " + maxConcurrent);
            }
            if (!Double.isFinite(maxMspt) || maxMspt < 1.0 || maxMspt > 1000.0) {
                throw new IllegalArgumentException("maxMspt out of range 1..1000: " + maxMspt);
            }
        }

        /** Returns the default policy for the current host CPU count. */
        public static Policy defaults() {
            return new Policy(
                defaultMaxConcurrent(Runtime.getRuntime().availableProcessors()),
                DEFAULT_MAX_MSPT,
                true
            );
        }

        /** Parses {@code marrow.worldgen_preview.*} from {@code props}, warning on malformed values. */
        public static Policy fromProperties(Properties props, Consumer<String> warn) {
            int defConc = defaultMaxConcurrent(Runtime.getRuntime().availableProcessors());
            int conc = defConc;
            double mspt = DEFAULT_MAX_MSPT;
            boolean enabled = true;
            if (props == null) {
                return new Policy(conc, mspt, enabled);
            }
            String rawConc = props.getProperty(PROP_MAX_CONCURRENT);
            if (rawConc != null && !rawConc.isBlank()) {
                try {
                    int parsed = Integer.parseInt(rawConc.trim());
                    if (parsed < 1 || parsed > 8) {
                        if (warn != null) {
                            warn.accept("Clamping " + PROP_MAX_CONCURRENT + "=" + parsed + " to 1..8");
                        }
                        parsed = Math.max(1, Math.min(8, parsed));
                    }
                    conc = parsed;
                } catch (NumberFormatException e) {
                    if (warn != null) {
                        warn.accept("Invalid " + PROP_MAX_CONCURRENT + " '" + rawConc + "'; using " + defConc);
                    }
                }
            }
            String rawMspt = props.getProperty(PROP_MAX_MSPT);
            if (rawMspt != null && !rawMspt.isBlank()) {
                try {
                    double parsed = Double.parseDouble(rawMspt.trim());
                    if (!Double.isFinite(parsed)) {
                        if (warn != null) {
                            warn.accept("Non-finite " + PROP_MAX_MSPT + " '" + rawMspt + "'; using " + DEFAULT_MAX_MSPT);
                        }
                    } else if (parsed < 1.0 || parsed > 1000.0) {
                        if (warn != null) {
                            warn.accept("Clamping " + PROP_MAX_MSPT + "=" + parsed + " to 1..1000");
                        }
                        mspt = Math.max(1.0, Math.min(1000.0, parsed));
                    } else {
                        mspt = parsed;
                    }
                } catch (NumberFormatException e) {
                    if (warn != null) {
                        warn.accept("Invalid " + PROP_MAX_MSPT + " '" + rawMspt + "'; using " + DEFAULT_MAX_MSPT);
                    }
                }
            }
            String rawEnabled = props.getProperty(PROP_ENABLED);
            if (rawEnabled != null && !rawEnabled.isBlank()) {
                String t = rawEnabled.trim();
                if ("true".equalsIgnoreCase(t)) {
                    enabled = true;
                } else if ("false".equalsIgnoreCase(t)) {
                    enabled = false;
                } else if (warn != null) {
                    warn.accept("Invalid " + PROP_ENABLED + " '" + rawEnabled + "'; using true");
                }
            }
            return new Policy(conc, mspt, enabled);
        }
    }

    /** Returns {@code true} when terrain-preview dequeuing must pause due to server tick load. */
    public static boolean shouldPauseTerrain(double serverMspt, Policy policy) {
        Objects.requireNonNull(policy, "policy");
        return Double.isNaN(serverMspt) || serverMspt > policy.maxMspt();
    }

    /** Outcome of comparing a saved chunk's {@code DataVersion} against the running game. */
    public enum DataVersionAction {
        /** Matches the running game; parse directly. */
        CURRENT,
        /** Older than the running game and {@link #SAVED_FLAG_ALLOW_UPGRADE} is set; upgrade in memory only. */
        UPGRADE,
        /** Older than the running game and upgrade was not requested; return {@link #STATUS_OLD_VERSION}. */
        OLD_VERSION,
        /** Newer than the running game; return {@link #STATUS_NEWER_VERSION}. */
        NEWER_VERSION
    }

    /** Classifies a saved chunk {@code DataVersion} against {@code currentDataVersion} and request {@code flags}. */
    public static DataVersionAction classifyDataVersion(int chunkDataVersion, int currentDataVersion, int flags) {
        if (chunkDataVersion > currentDataVersion) {
            return DataVersionAction.NEWER_VERSION;
        }
        if (chunkDataVersion < currentDataVersion) {
            return (flags & SAVED_FLAG_ALLOW_UPGRADE) != 0
                ? DataVersionAction.UPGRADE
                : DataVersionAction.OLD_VERSION;
        }
        return DataVersionAction.CURRENT;
    }

    /** Converts a raw {@code DataVersion} ({@code -1} when absent) into the unsigned {@code aux} field. */
    public static int sanitizeDataVersionAux(int chunkDataVersion) {
        return Math.max(0, chunkDataVersion);
    }

    /** Anvil region coordinate {@code (rx, rz)}, ordered by ascending {@code rx} then {@code rz}. */
    public record RegionCoord(int rx, int rz) implements Comparable<RegionCoord> {
        @Override
        public int compareTo(RegionCoord o) {
            int c = Integer.compare(this.rx, o.rx);
            return c != 0 ? c : Integer.compare(this.rz, o.rz);
        }
    }

    /** Result of reading a 4 KiB {@code .mca} location header and OR-ing currently loaded chunks. */
    public record RegionMaskResult(boolean exists, byte[] mask128, int presentCount) {}

    /**
     * Strictly parses an Anvil region file name {@code r.<rx>.<rz>.mca}, rejecting leading zeros,
     * {@code -0}, {@code +}, extra suffixes, and 32-bit integer overflow.
     */
    public static RegionCoord parseRegionFileName(String fileName) {
        if (fileName == null || fileName.length() < 9 || fileName.length() > 32) {
            return null;
        }
        Matcher m = REGION_FILE_PATTERN.matcher(fileName);
        if (!m.matches()) {
            return null;
        }
        try {
            int rx = Integer.parseInt(m.group(1));
            int rz = Integer.parseInt(m.group(2));
            return new RegionCoord(rx, rz);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Lists regular, non-symlink {@code r.<rx>.<rz>.mca} files in {@code regionDir}, sorted by
     * ascending {@code (rx, rz)}. Returns an empty list when {@code regionDir} is {@code null},
     * missing, or a symlink.
     */
    public static List<RegionCoord> listRegionFiles(Path regionDir) throws IOException {
        if (regionDir == null || !Files.isDirectory(regionDir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        List<RegionCoord> out = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(regionDir)) {
            for (Path entry : stream) {
                Path namePath = entry.getFileName();
                if (namePath == null) {
                    continue;
                }
                RegionCoord coord = parseRegionFileName(namePath.toString());
                if (coord == null) {
                    continue;
                }
                BasicFileAttributes attrs;
                try {
                    attrs = Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                } catch (NoSuchFileException e) {
                    continue;
                }
                if (attrs.isRegularFile() && !attrs.isSymbolicLink() && !attrs.isOther()) {
                    out.add(coord);
                }
            }
        } catch (NoSuchFileException e) {
            return List.of();
        }
        Collections.sort(out);
        return out;
    }

    /** Encodes a sorted region list into packed little-endian {@code (rx: i32, rz: i32)[]}, or {@code null} if oversized. */
    public static byte[] encodeRegionList(List<RegionCoord> regions) {
        Objects.requireNonNull(regions, "regions");
        if (regions.size() > MAX_REGIONS) {
            return null;
        }
        if (regions.isEmpty()) {
            return EMPTY_BYTES;
        }
        byte[] out = new byte[regions.size() * REGION_COORD_BYTES];
        for (int i = 0; i < regions.size(); i++) {
            RegionCoord rc = regions.get(i);
            int off = i * REGION_COORD_BYTES;
            putI32(out, off, rc.rx());
            putI32(out, off + 4, rc.rz());
        }
        return out;
    }

    /**
     * Reads the 4 KiB Anvil location header of {@code r.<rx>.<rz>.mca} read-only (never creating
     * files, never following symlinks) into a 128-byte bitmask (bit {@code lz * 32 + lx}), OR-ing
     * {@code loadedMask128} when non-null.
     */
    public static RegionMaskResult readRegionMask(Path regionDir, int rx, int rz, byte[] loadedMask128)
        throws IOException {
        if (loadedMask128 != null && loadedMask128.length != REGION_MASK_BYTES) {
            throw new IllegalArgumentException("loadedMask128 must be 128 bytes");
        }
        byte[] mask = new byte[REGION_MASK_BYTES];
        boolean mcaFound = false;
        if (regionDir != null && Files.isDirectory(regionDir, LinkOption.NOFOLLOW_LINKS)) {
            Path file = regionDir.resolve("r." + rx + "." + rz + ".mca");
            BasicFileAttributes attrs = null;
            try {
                attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException e) {
                attrs = null;
            }
            if (attrs != null && attrs.isRegularFile() && !attrs.isSymbolicLink() && !attrs.isOther()) {
                byte[] header = new byte[MCA_HEADER_BYTES];
                int totalRead = 0;
                try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                    mcaFound = true;
                    ByteBuffer bb = ByteBuffer.wrap(header);
                    while (bb.hasRemaining()) {
                        int n = ch.read(bb);
                        if (n < 0) {
                            break;
                        }
                        totalRead += n;
                    }
                } catch (NoSuchFileException e) {
                    mcaFound = false;
                }
                if (mcaFound) {
                    int entries = Math.min(MCA_CHUNKS_PER_REGION, totalRead >>> 2);
                    for (int i = 0; i < entries; i++) {
                        int off = i << 2;
                        int sectorOffset = ((header[off] & 0xFF) << 16)
                            | ((header[off + 1] & 0xFF) << 8)
                            | (header[off + 2] & 0xFF);
                        int sectorCount = header[off + 3] & 0xFF;
                        if (sectorOffset != 0 && sectorCount != 0) {
                            mask[i >>> 3] |= (byte) (1 << (i & 7));
                        }
                    }
                }
            }
        }
        int present = 0;
        for (int i = 0; i < REGION_MASK_BYTES; i++) {
            int b = mask[i] & 0xFF;
            if (loadedMask128 != null) {
                b |= (loadedMask128[i] & 0xFF);
                mask[i] = (byte) b;
            }
            present += Integer.bitCount(b);
        }
        boolean exists = mcaFound || present > 0;
        return new RegionMaskResult(exists, exists ? mask : EMPTY_BYTES, present);
    }

    /** Sets bit {@code lz * 32 + lx} in a 128-byte region mask. */
    public static void setRegionMaskBit(byte[] mask128, int lx, int lz) {
        if (mask128 == null || mask128.length != REGION_MASK_BYTES || (lx & ~31) != 0 || (lz & ~31) != 0) {
            throw new IllegalArgumentException("Invalid region mask bit coordinates");
        }
        int bit = (lz << 5) | lx;
        mask128[bit >>> 3] |= (byte) (1 << (bit & 7));
    }

    /** Tests bit {@code lz * 32 + lx} in a 128-byte region mask. */
    public static boolean hasRegionMaskBit(byte[] mask128, int lx, int lz) {
        if (mask128 == null || mask128.length != REGION_MASK_BYTES || (lx & ~31) != 0 || (lz & ~31) != 0) {
            return false;
        }
        int bit = (lz << 5) | lx;
        return (mask128[bit >>> 3] & (1 << (bit & 7))) != 0;
    }

    // --- MTS1 v1 validation and encoding ---

    /** Parsed 32-byte {@code MTS1} v1 header. */
    public record Mts1Header(
        int version,
        int flags,
        int dim,
        int originX,
        int originZ,
        int step,
        int countX,
        int countZ,
        int accuracy,
        short seaLevel,
        short minY
    ) {}

    /** Parsed 16-byte {@code MTS1} v1 column sample record. */
    public record Mts1Sample(
        short surfaceY,
        short floorY,
        int topState,
        int fluidState,
        int biomeId
    ) {}

    /** Returns {@code true} when {@code step} is {@code 1, 2, 4, 8,} or {@code 16}. */
    public static boolean isValidStep(int step) {
        return step == 1 || step == 2 || step == 4 || step == 8 || step == 16;
    }

    /** Returns {@code true} when {@code countX >= 1}, {@code countZ >= 1}, and {@code countX * countZ <= 1024}. */
    public static boolean isValidDims(int countX, int countZ) {
        if (countX < 1 || countZ < 1) {
            return false;
        }
        return (long) countX * (long) countZ <= MTS1_MAX_SAMPLES;
    }

    /** Returns {@code true} when {@code origin + (count - 1) * step} fits in signed 32-bit {@code int}. */
    public static boolean axisFitsI32(int origin, int count, int step) {
        if (count < 1 || !isValidStep(step)) {
            return false;
        }
        long end = (long) origin + (long) (count - 1) * (long) step;
        return end >= Integer.MIN_VALUE && end <= Integer.MAX_VALUE;
    }

    /** Validates {@code TerrainSampleReq} parameters (rejecting {@code detail > 1}). */
    public static boolean isValidTerrainSampleReq(
        int originX, int originZ, int detail, int step, int countX, int countZ, int flags
    ) {
        if ((flags & ~TERRAIN_FLAG_VALID_MASK) != 0) {
            return false;
        }
        if (detail == DETAIL_FAST_GRID) {
            return isValidStep(step)
                && countX >= 1 && countX <= 255
                && countZ >= 1 && countZ <= 255
                && isValidDims(countX, countZ)
                && axisFitsI32(originX, countX, step)
                && axisFitsI32(originZ, countZ, step);
        }
        if (detail == DETAIL_TERRAIN) {
            return step == 1 && countX == 16 && countZ == 16
                && originX >= TERRAIN_MIN_CHUNK_COORD && originX <= TERRAIN_MAX_CHUNK_COORD
                && originZ >= TERRAIN_MIN_CHUNK_COORD && originZ <= TERRAIN_MAX_CHUNK_COORD;
        }
        return false;
    }

    /** Clamps an {@code int} block Y coordinate to signed 16-bit {@code short}. */
    public static short clampI16(int v) {
        if (v < Short.MIN_VALUE) {
            return Short.MIN_VALUE;
        }
        if (v > Short.MAX_VALUE) {
            return Short.MAX_VALUE;
        }
        return (short) v;
    }

    /** Writes a validated 32-byte {@code MTS1} v1 header at {@code dst[off..off+32]}. */
    public static void writeMts1Header(
        byte[] dst,
        int off,
        int flags,
        int dim,
        int originX,
        int originZ,
        int step,
        int countX,
        int countZ,
        int accuracy,
        short seaLevel,
        short minY
    ) {
        Objects.requireNonNull(dst, "dst");
        if (off < 0 || dst.length - off < MTS1_HEADER_BYTES) {
            throw new IllegalArgumentException("Buffer too small for MTS1 header");
        }
        if ((flags & ~MTS1_FLAG_VALID_MASK) != 0) {
            throw new IllegalArgumentException("Invalid MTS1 flags: " + flags);
        }
        if (!isValidStep(step) || !isValidDims(countX, countZ)) {
            throw new IllegalArgumentException("Invalid MTS1 grid step/dims");
        }
        if (!axisFitsI32(originX, countX, step) || !axisFitsI32(originZ, countZ, step)) {
            throw new IllegalArgumentException("MTS1 grid coordinate overflows i32");
        }
        if (accuracy != MTS1_ACCURACY_BASE_NOISE) {
            throw new IllegalArgumentException("Invalid MTS1 accuracy: " + accuracy);
        }
        putI32(dst, off, MTS1_MAGIC);
        putU16(dst, off + 4, MTS1_VERSION);
        putU16(dst, off + 6, flags);
        putI32(dst, off + 8, dim);
        putI32(dst, off + 12, originX);
        putI32(dst, off + 16, originZ);
        putU16(dst, off + 20, step);
        putU16(dst, off + 22, countX);
        putU16(dst, off + 24, countZ);
        dst[off + 26] = (byte) accuracy;
        dst[off + 27] = 0;
        putU16(dst, off + 28, seaLevel & 0xFFFF);
        putU16(dst, off + 30, minY & 0xFFFF);
    }

    /** Writes one 16-byte {@code MTS1} sample record at {@code dst[off..off+16]}. */
    public static void writeMts1Record(
        byte[] dst, int off, short surfaceY, short floorY, int topState, int fluidState, int biomeId
    ) {
        Objects.requireNonNull(dst, "dst");
        if (off < 0 || dst.length - off < MTS1_RECORD_BYTES) {
            throw new IllegalArgumentException("Buffer too small for MTS1 record");
        }
        putU16(dst, off, surfaceY & 0xFFFF);
        putU16(dst, off + 2, floorY & 0xFFFF);
        putI32(dst, off + 4, topState);
        putI32(dst, off + 8, fluidState);
        putI32(dst, off + 12, biomeId);
    }

    /** Strictly validates an {@code MTS1} v1 buffer and returns its header, or throws {@link IllegalArgumentException}. */
    public static Mts1Header validateMts1(byte[] buf, int off, int len) {
        Objects.requireNonNull(buf, "buf");
        if (off < 0 || len < MTS1_HEADER_BYTES || len > MTS1_MAX_BYTES || buf.length - off < len) {
            throw new IllegalArgumentException("Invalid MTS1 slice bounds: len=" + len);
        }
        if (getI32(buf, off) != MTS1_MAGIC) {
            throw new IllegalArgumentException("Bad MTS1 magic");
        }
        int ver = getU16(buf, off + 4);
        if (ver != MTS1_VERSION) {
            throw new IllegalArgumentException("Unsupported MTS1 version: " + ver);
        }
        int flags = getU16(buf, off + 6);
        if ((flags & ~MTS1_FLAG_VALID_MASK) != 0) {
            throw new IllegalArgumentException("Invalid MTS1 flags: " + flags);
        }
        int dim = getI32(buf, off + 8);
        int originX = getI32(buf, off + 12);
        int originZ = getI32(buf, off + 16);
        int step = getU16(buf, off + 20);
        int countX = getU16(buf, off + 22);
        int countZ = getU16(buf, off + 24);
        if (!isValidStep(step) || !isValidDims(countX, countZ)) {
            throw new IllegalArgumentException("Invalid MTS1 step/dims");
        }
        if (!axisFitsI32(originX, countX, step) || !axisFitsI32(originZ, countZ, step)) {
            throw new IllegalArgumentException("MTS1 coordinate overflow");
        }
        int accuracy = buf[off + 26] & 0xFF;
        if (accuracy != MTS1_ACCURACY_BASE_NOISE) {
            throw new IllegalArgumentException("Invalid MTS1 accuracy: " + accuracy);
        }
        if (buf[off + 27] != 0) {
            throw new IllegalArgumentException("Non-zero MTS1 reserved byte");
        }
        int expected = MTS1_HEADER_BYTES + countX * countZ * MTS1_RECORD_BYTES;
        if (len != expected) {
            throw new IllegalArgumentException("MTS1 length mismatch: got " + len + ", expected " + expected);
        }
        short seaLevel = (short) getU16(buf, off + 28);
        short minY = (short) getU16(buf, off + 30);
        return new Mts1Header(ver, flags, dim, originX, originZ, step, countX, countZ, accuracy, seaLevel, minY);
    }

    /** Reads sample {@code idx} from a validated {@code MTS1} buffer starting at {@code off}. */
    public static Mts1Sample readMts1Sample(byte[] buf, int off, int idx) {
        int roff = off + MTS1_HEADER_BYTES + idx * MTS1_RECORD_BYTES;
        return new Mts1Sample(
            (short) getU16(buf, roff),
            (short) getU16(buf, roff + 2),
            getI32(buf, roff + 4),
            getI32(buf, roff + 8),
            getI32(buf, roff + 12)
        );
    }

    // --- MWQ1 v1 request / response codec ---

    /** Decoded {@code MWQ1} request record (native -> JVM). */
    public record Request(
        int op,
        long id,
        int modSlot,
        int dim,
        int x,
        int z,
        int param0,
        int step,
        int countX,
        int countZ,
        int flags,
        int priority
    ) {}

    /** Decoded {@code MWQ1_RESP_DONE} header (JVM -> native). */
    public record ResponseHeader(
        int op,
        long id,
        int kind,
        int status,
        int chunkStatus,
        int accuracy,
        int payloadLen,
        int aux,
        int flags,
        int dim,
        short seaLevel,
        short minY,
        long seed
    ) {}

    /** Strictly decodes one {@code MWQ1} request record, or returns {@code null} if malformed. */
    public static Request decodeRequest(byte[] buf) {
        if (buf == null || buf.length < CTRL_HDR_BYTES || buf.length > MAX_REQ_RECORD_BYTES) {
            return null;
        }
        if (getI32(buf, 0) != MWQ1_MAGIC || (buf[4] & 0xFF) != MWQ1_VERSION || getU16(buf, 6) != 0) {
            return null;
        }
        int op = buf[5] & 0xFF;
        return switch (op) {
            case REQ_CANCEL_ALL -> buf.length == CTRL_HDR_BYTES
                ? new Request(op, 0L, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
                : null;
            case REQ_CANCEL -> buf.length == REQ_CANCEL_BYTES
                ? new Request(op, getI64(buf, 8), getI32(buf, 16), 0, 0, 0, 0, 0, 0, 0, 0, 0)
                : null;
            case REQ_REGIONS -> {
                if (buf.length != REQ_REGIONS_BYTES) {
                    yield null;
                }
                long id = getI64(buf, 8);
                if (id == 0L) {
                    yield null;
                }
                yield new Request(op, id, getI32(buf, 16), getI32(buf, 20), 0, 0, 0, 0, 0, 0, 0, 0);
            }
            case REQ_REGION_MASK -> {
                if (buf.length != REQ_REGION_MASK_BYTES) {
                    yield null;
                }
                long id = getI64(buf, 8);
                if (id == 0L) {
                    yield null;
                }
                yield new Request(
                    op, id, getI32(buf, 16), getI32(buf, 20),
                    getI32(buf, 24), getI32(buf, 28), 0, 0, 0, 0, 0, 0
                );
            }
            case REQ_SAVED_CHUNK -> {
                if (buf.length != REQ_SAVED_CHUNK_BYTES
                    || buf[33] != 0 || buf[34] != 0 || buf[35] != 0) {
                    yield null;
                }
                long id = getI64(buf, 8);
                int flags = getI32(buf, 36);
                if (id == 0L || (flags & ~SAVED_FLAG_VALID_MASK) != 0) {
                    yield null;
                }
                yield new Request(
                    op, id, getI32(buf, 16), getI32(buf, 20),
                    getI32(buf, 24), getI32(buf, 28),
                    buf[32] & 0xFF, 0, 0, 0, flags, getI32(buf, 40)
                );
            }
            case REQ_TERRAIN_SAMPLE -> {
                if (buf.length != REQ_TERRAIN_SAMPLE_BYTES) {
                    yield null;
                }
                long id = getI64(buf, 8);
                if (id == 0L) {
                    yield null;
                }
                yield new Request(
                    op, id, getI32(buf, 16), getI32(buf, 20),
                    getI32(buf, 24), getI32(buf, 28),
                    buf[32] & 0xFF, buf[33] & 0xFF, buf[34] & 0xFF, buf[35] & 0xFF,
                    getI32(buf, 36), getI32(buf, 40)
                );
            }
            default -> null;
        };
    }

    /** Encodes an {@code MWQ1_REQ_SAVED_CHUNK} record (44 bytes). */
    public static byte[] encodeReqSavedChunk(
        long id, int modSlot, int dim, int cx, int cz, int minStatus, int flags, int priority
    ) {
        byte[] out = new byte[REQ_SAVED_CHUNK_BYTES];
        putHdr(out, REQ_SAVED_CHUNK);
        putI64(out, 8, id);
        putI32(out, 16, modSlot);
        putI32(out, 20, dim);
        putI32(out, 24, cx);
        putI32(out, 28, cz);
        out[32] = (byte) minStatus;
        putI32(out, 36, flags);
        putI32(out, 40, priority);
        return out;
    }

    /** Encodes an {@code MWQ1_REQ_TERRAIN_SAMPLE} record (44 bytes). */
    public static byte[] encodeReqTerrainSample(
        long id, int modSlot, int dim, int originX, int originZ,
        int detail, int step, int countX, int countZ, int flags, int priority
    ) {
        byte[] out = new byte[REQ_TERRAIN_SAMPLE_BYTES];
        putHdr(out, REQ_TERRAIN_SAMPLE);
        putI64(out, 8, id);
        putI32(out, 16, modSlot);
        putI32(out, 20, dim);
        putI32(out, 24, originX);
        putI32(out, 28, originZ);
        out[32] = (byte) detail;
        out[33] = (byte) step;
        out[34] = (byte) countX;
        out[35] = (byte) countZ;
        putI32(out, 36, flags);
        putI32(out, 40, priority);
        return out;
    }

    /** Encodes an {@code MWQ1_REQ_CANCEL} record (20 bytes). */
    public static byte[] encodeReqCancel(long id, int modSlot) {
        byte[] out = new byte[REQ_CANCEL_BYTES];
        putHdr(out, REQ_CANCEL);
        putI64(out, 8, id);
        putI32(out, 16, modSlot);
        return out;
    }

    /** Encodes an {@code MWQ1_RESP_RESET} marker record (8 bytes). */
    public static byte[] encodeRespReset() {
        byte[] out = new byte[CTRL_HDR_BYTES];
        putHdr(out, RESP_RESET);
        return out;
    }

    /**
     * Encodes an {@code MWQ1_RESP_DONE} record (48-byte header + optional payload).
     *
     * <p>{@code seed} is strictly server-side-only metadata for {@code #365} terrain-preview
     * composition and is populated only for {@link #KIND_TERRAIN_SAMPLE}; callers must pass
     * {@code 0L} for all other kinds.
     */
    public static byte[] encodeRespDone(
        long id,
        int kind,
        int status,
        int chunkStatus,
        int accuracy,
        int aux,
        int flags,
        int dim,
        short seaLevel,
        short minY,
        long seed,
        byte[] payload
    ) {
        if (id == 0L || kind < KIND_REGIONS || kind > KIND_TERRAIN_SAMPLE
            || status < STATUS_OK || status > STATUS_ERR) {
            throw new IllegalArgumentException("Invalid MWQ1_RESP_DONE metadata");
        }
        int plen = (status == STATUS_OK && payload != null) ? payload.length : 0;
        if (plen > MAX_PAYLOAD_BYTES) {
            status = STATUS_ERR;
            plen = 0;
        }
        long wireSeed = (kind == KIND_TERRAIN_SAMPLE) ? seed : 0L;
        byte[] out = new byte[RESP_DONE_HDR_BYTES + plen];
        putHdr(out, RESP_DONE);
        putI64(out, 8, id);
        out[16] = (byte) kind;
        out[17] = (byte) status;
        out[18] = (byte) chunkStatus;
        out[19] = (byte) accuracy;
        putI32(out, 20, plen);
        putI32(out, 24, aux);
        putI32(out, 28, flags);
        putI32(out, 32, dim);
        putU16(out, 36, seaLevel & 0xFFFF);
        putU16(out, 38, minY & 0xFFFF);
        putI64(out, 40, wireSeed);
        if (plen > 0) {
            System.arraycopy(payload, 0, out, RESP_DONE_HDR_BYTES, plen);
        }
        return out;
    }

    /** Decodes an {@code MWQ1} response header and validates its exact length, or returns {@code null}. */
    public static ResponseHeader decodeResponseHeader(byte[] buf) {
        if (buf == null || buf.length < CTRL_HDR_BYTES) {
            return null;
        }
        if (getI32(buf, 0) != MWQ1_MAGIC || (buf[4] & 0xFF) != MWQ1_VERSION || getU16(buf, 6) != 0) {
            return null;
        }
        int op = buf[5] & 0xFF;
        if (op == RESP_RESET) {
            return buf.length == CTRL_HDR_BYTES
                ? new ResponseHeader(op, 0L, 0, 0, 0, 0, 0, 0, 0, 0, (short) 0, (short) 0, 0L)
                : null;
        }
        if (op != RESP_DONE || buf.length < RESP_DONE_HDR_BYTES) {
            return null;
        }
        int plen = getI32(buf, 20);
        if (plen < 0 || plen > MAX_PAYLOAD_BYTES || buf.length - RESP_DONE_HDR_BYTES != plen) {
            return null;
        }
        int kind = buf[16] & 0xFF;
        int status = buf[17] & 0xFF;
        if (kind < KIND_REGIONS || kind > KIND_TERRAIN_SAMPLE || status > STATUS_ERR) {
            return null;
        }
        if (status != STATUS_OK && plen != 0) {
            return null;
        }
        return new ResponseHeader(
            op,
            getI64(buf, 8),
            kind,
            status,
            buf[18] & 0xFF,
            buf[19] & 0xFF,
            plen,
            getI32(buf, 24),
            getI32(buf, 28),
            getI32(buf, 32),
            (short) getU16(buf, 36),
            (short) getU16(buf, 38),
            getI64(buf, 40)
        );
    }

    // --- Bounded priority min-heap scheduler queue ---

    /** One cancellable task tracked by {@link QueryQueue}. */
    public static final class QueuedTask<T> {
        private final long id;
        private final int modSlot;
        private final int kind;
        private final int priority;
        private final T payload;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private volatile Runnable onCancel;

        QueuedTask(long id, int modSlot, int kind, int priority, T payload) {
            this.id = id;
            this.modSlot = modSlot;
            this.kind = kind;
            this.priority = priority;
            this.payload = payload;
        }

        public long id() { return id; }
        public int modSlot() { return modSlot; }
        public int kind() { return kind; }
        public int priority() { return priority; }
        public T payload() { return payload; }
        public boolean isCancelled() { return cancelled.get(); }

        /** Registers an optional callback invoked when this task is cancelled while running. */
        public void setOnCancel(Runnable hook) {
            this.onCancel = hook;
            if (hook != null && cancelled.get()) {
                hook.run();
            }
        }

        void markCancelled() {
            if (cancelled.compareAndSet(false, true)) {
                Runnable hook = this.onCancel;
                if (hook != null) {
                    hook.run();
                }
            }
        }
    }

    /**
     * Thread-safe bounded priority min-heap (unsigned {@code priority} ascending, unsigned
     * {@code id} tie-break) with split I/O and terrain heaps so MSPT throttling pauses
     * {@link #KIND_TERRAIN_SAMPLE} without stalling saved-chunk/region reads, plus eager drop on cancel.
     */
    public static final class QueryQueue<T> {
        private static final Comparator<QueuedTask<?>> ORDER = (a, b) -> {
            int c = Integer.compareUnsigned(a.priority, b.priority);
            return c != 0 ? c : Long.compareUnsigned(a.id, b.id);
        };

        private final int maxPerMod;
        private final int maxGlobal;
        private final PriorityQueue<QueuedTask<T>> ioHeap = new PriorityQueue<>(ORDER);
        private final PriorityQueue<QueuedTask<T>> terrainHeap = new PriorityQueue<>(ORDER);
        private final Map<Long, QueuedTask<T>> queuedById = new HashMap<>();
        private final Map<Long, QueuedTask<T>> runningById = new HashMap<>();
        private final Map<Integer, Integer> perModQueued = new HashMap<>();

        public QueryQueue() {
            this(MAX_QUEUED_PER_MOD, MAX_QUEUED_GLOBAL);
        }

        public QueryQueue(int maxPerMod, int maxGlobal) {
            if (maxPerMod < 1 || maxGlobal < 1) {
                throw new IllegalArgumentException("Queue limits must be >= 1");
            }
            this.maxPerMod = maxPerMod;
            this.maxGlobal = maxGlobal;
        }

        /** Enqueues a task, or returns {@code null} when per-mod/global caps are full or {@code id} is duplicate. */
        public synchronized QueuedTask<T> offer(long id, int modSlot, int kind, int priority, T payload) {
            if (id == 0L || queuedById.size() >= maxGlobal
                || queuedById.containsKey(id) || runningById.containsKey(id)) {
                return null;
            }
            int cur = perModQueued.getOrDefault(modSlot, 0);
            if (cur >= maxPerMod) {
                return null;
            }
            QueuedTask<T> task = new QueuedTask<>(id, modSlot, kind, priority, payload);
            queuedById.put(id, task);
            perModQueued.put(modSlot, cur + 1);
            if (kind == KIND_TERRAIN_SAMPLE) {
                terrainHeap.add(task);
            } else {
                ioHeap.add(task);
            }
            notifyAll();
            return task;
        }

        /** Eagerly drops a queued task or marks a running task cancelled. */
        public boolean cancel(long id, int modSlot) {
            QueuedTask<T> target;
            synchronized (this) {
                QueuedTask<T> q = queuedById.get(id);
                if (q != null && q.modSlot == modSlot) {
                    queuedById.remove(id);
                    decModLocked(modSlot);
                    if (q.kind == KIND_TERRAIN_SAMPLE) {
                        terrainHeap.remove(q);
                    } else {
                        ioHeap.remove(q);
                    }
                    target = q;
                } else {
                    QueuedTask<T> r = runningById.get(id);
                    if (r != null && r.modSlot == modSlot) {
                        target = r;
                    } else {
                        return false;
                    }
                }
            }
            target.markCancelled();
            return true;
        }

        /** Eagerly drops all queued tasks and marks all running tasks cancelled for {@code modSlot}. */
        public int cancelMod(int modSlot) {
            List<QueuedTask<T>> toCancel = new ArrayList<>();
            synchronized (this) {
                Iterator<QueuedTask<T>> it = queuedById.values().iterator();
                while (it.hasNext()) {
                    QueuedTask<T> q = it.next();
                    if (q.modSlot == modSlot) {
                        it.remove();
                        toCancel.add(q);
                    }
                }
                if (!toCancel.isEmpty()) {
                    perModQueued.remove(modSlot);
                    ioHeap.removeIf(t -> t.modSlot == modSlot);
                    terrainHeap.removeIf(t -> t.modSlot == modSlot);
                }
                for (QueuedTask<T> r : runningById.values()) {
                    if (r.modSlot == modSlot) {
                        toCancel.add(r);
                    }
                }
            }
            for (QueuedTask<T> t : toCancel) {
                t.markCancelled();
            }
            return toCancel.size();
        }

        /** Eagerly drops all queued tasks and marks all running tasks cancelled across all mods. */
        public int cancelAll() {
            List<QueuedTask<T>> toCancel;
            synchronized (this) {
                toCancel = new ArrayList<>(queuedById.size() + runningById.size());
                toCancel.addAll(queuedById.values());
                toCancel.addAll(runningById.values());
                queuedById.clear();
                perModQueued.clear();
                ioHeap.clear();
                terrainHeap.clear();
                notifyAll();
            }
            for (QueuedTask<T> t : toCancel) {
                t.markCancelled();
            }
            return toCancel.size();
        }

        /** Pops the highest-priority eligible task and moves it to the running set, or returns {@code null}. */
        public synchronized QueuedTask<T> pollNext(boolean pauseTerrain, boolean pauseAll) {
            if (pauseAll) {
                return null;
            }
            pruneCancelledLocked(ioHeap);
            QueuedTask<T> ioTop = ioHeap.peek();
            QueuedTask<T> trTop = null;
            if (!pauseTerrain) {
                pruneCancelledLocked(terrainHeap);
                trTop = terrainHeap.peek();
            }
            QueuedTask<T> chosen;
            if (ioTop == null && trTop == null) {
                return null;
            } else if (trTop == null || (ioTop != null && ORDER.compare(ioTop, trTop) <= 0)) {
                chosen = ioHeap.poll();
            } else {
                chosen = terrainHeap.poll();
            }
            if (chosen == null) {
                return null;
            }
            queuedById.remove(chosen.id);
            decModLocked(chosen.modSlot);
            runningById.put(chosen.id, chosen);
            return chosen;
        }

        /** Waits up to {@code timeoutMs} for an eligible task, returning {@code null} on timeout or stop. */
        public synchronized QueuedTask<T> awaitNext(
            long timeoutMs,
            BooleanSupplier pauseTerrain,
            BooleanSupplier pauseAll,
            BooleanSupplier stopped
        ) throws InterruptedException {
            if (stopped.getAsBoolean()) {
                return null;
            }
            QueuedTask<T> next = pollNext(pauseTerrain.getAsBoolean(), pauseAll.getAsBoolean());
            if (next != null) {
                return next;
            }
            if (timeoutMs > 0L) {
                wait(timeoutMs);
            }
            if (stopped.getAsBoolean()) {
                return null;
            }
            return pollNext(pauseTerrain.getAsBoolean(), pauseAll.getAsBoolean());
        }

        /** Marks a previously polled task finished, removing it from the running set. */
        public synchronized void finish(QueuedTask<T> task) {
            if (task != null) {
                runningById.remove(task.id, task);
                task.onCancel = null;
            }
        }

        /** Wakes any worker threads waiting in {@link #awaitNext}. */
        public synchronized void signal() {
            notifyAll();
        }

        public synchronized int queuedSize() {
            return queuedById.size();
        }

        public synchronized int runningSize() {
            return runningById.size();
        }

        public synchronized int queuedForMod(int modSlot) {
            return perModQueued.getOrDefault(modSlot, 0);
        }

        private void pruneCancelledLocked(PriorityQueue<QueuedTask<T>> heap) {
            while (!heap.isEmpty() && heap.peek().isCancelled()) {
                QueuedTask<T> dead = heap.poll();
                if (queuedById.remove(dead.id, dead)) {
                    decModLocked(dead.modSlot);
                }
            }
        }

        private void decModLocked(int modSlot) {
            Integer cur = perModQueued.get(modSlot);
            if (cur == null || cur <= 1) {
                perModQueued.remove(modSlot);
            } else {
                perModQueued.put(modSlot, cur - 1);
            }
        }
    }

    // --- Little-endian primitives ---

    private static void putHdr(byte[] dst, int op) {
        putI32(dst, 0, MWQ1_MAGIC);
        dst[4] = (byte) MWQ1_VERSION;
        dst[5] = (byte) op;
        putU16(dst, 6, 0);
    }

    private static void putU16(byte[] dst, int off, int v) {
        dst[off] = (byte) (v & 0xFF);
        dst[off + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void putI32(byte[] dst, int off, int v) {
        dst[off] = (byte) (v & 0xFF);
        dst[off + 1] = (byte) ((v >>> 8) & 0xFF);
        dst[off + 2] = (byte) ((v >>> 16) & 0xFF);
        dst[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void putI64(byte[] dst, int off, long v) {
        putI32(dst, off, (int) v);
        putI32(dst, off + 4, (int) (v >>> 32));
    }

    private static int getU16(byte[] src, int off) {
        return (src[off] & 0xFF) | ((src[off + 1] & 0xFF) << 8);
    }

    private static int getI32(byte[] src, int off) {
        return (src[off] & 0xFF)
            | ((src[off + 1] & 0xFF) << 8)
            | ((src[off + 2] & 0xFF) << 16)
            | ((src[off + 3] & 0xFF) << 24);
    }

    private static long getI64(byte[] src, int off) {
        return (getI32(src, off) & 0xFFFF_FFFFL) | ((long) getI32(src, off + 4) << 32);
    }
}