package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;

/**
 * End-to-end byte-for-byte cross-language wire contract test between Java {@code host-core}
 * and live Blood workspace packages under {@code packages/**}.
 *
 * <p>Builds a throwaway Blood binary ({@code dumper-bin} / {@code dumper-bin.exe}) inside a
 * temporary directory against copied workspace packages using a private {@code --db}, exchanges
 * raw binary fixtures across all 8 shared wire contracts, reports exact byte offsets and values
 * on any divergence, and removes the temporary directory in {@code finally}:
 * <ol>
 *   <li>{@link ChunkIngestBridge} vs {@code packages/engine/chunk/ingest.blood}</li>
 *   <li>{@link PortMirrorContainer} vs {@code packages/engine/world_mirror/ports.blood}</li>
 *   <li>{@link Msh2ShapeReader} vs {@code packages/game/content} {@code Msh2Builder}</li>
 *   <li>{@link ItemDef88} vs {@code packages/game/content} {@code ItemDef}</li>
 *   <li>{@link VirtualPackV2} {@code pack.mcmeta} vs {@code packages/core/pack} {@code pack_mcmeta_json}</li>
 *   <li>{@link DualSpscRing} / {@link HostAbi} vs {@code packages/core/wire} {@code DualRingHeader}
 *       and {@code compute_abi_schema_hash}</li>
 *   <li>{@link HostAbi} {@code CMD_SYNTH_MOUSE} / {@code QUERY_SHADER_STATE} / {@code HF_DEPTHTEX1_FBO}
 *       vs {@code packages/core/wire}</li>
 *   <li>{@link VesselMmdl2Exporter} {@code MMD2} wire constants vs
 *       {@code packages/engine/chunk/mmdl2_codec.blood}</li>
 * </ol>
 *
 * <p>Flags: {@code --require-real} (fail if {@code blood} or workspace root is missing),
 * {@code --repo <dir>}, {@code --blood <exe>}.
 */
public final class CrossLangWireTest {
    private static final int PADDED_SIZE = 18;
    private static final int PADDED_VOL = 18 * 18 * 18;
    private static final int SECTION_SIZE = 16;
    private static final int SECTION_VOL = 16 * 16 * 16;
    private static final int HALO_STATE = 0x5A5A;
    private static final int HALO_SKY = 11;
    private static final int HALO_BLOCK = 5;
    private static final int BIOME_SENTINEL = 0xCAFE1234;
    private static final int FLAG_LEGACY_HAS_MSB = 1 << 3;

    private static final String[] INGEST_ERR_NAMES = {
        "None",
        "Truncated",
        "Unaligned",
        "WrapMarker",
        "UnknownOpMode",
        "InvalidBpe",
        "InvalidPaletteLen",
        "InvalidLongCount",
        "InvalidFlags",
        "LengthMismatch",
        "InvalidDestination",
        "BiomesBufferTooSmall",
        "InvalidRing",
        "CorruptWrap",
        "StateIdOverflow"
    };

    private static final String[] PACK_DESCS = {
        "Marrow",
        "JEI companion metadata for Marrow",
        "",
        "Hi \"Marrow\"\\line1\n\t\r\b\f\u0001\u001f",
        "Marrow pack (UTF-8): caf\u00e9 \u2603"
    };

    private static final int[][] CONNECTOR_NORTH = {
        { 20, 20, -8, 44, 44, -6 },
        { 21, 21, -6, 43, 43, 0 },
        { 20, 20, 0, 44, 44, 4 },
        { 26, 26, 4, 38, 38, 5 },
        { 27, 22, 4, 37, 26, 5 },
        { 38, 27, 4, 42, 37, 5 },
        { 27, 38, 4, 37, 42, 5 },
        { 22, 27, 4, 26, 37, 5 },
        { 28, 28, 4, 36, 36, 16 },
        { 31, 31, 20, 33, 33, 30 },
        { 27, 27, 16, 37, 37, 20 },
        { 26, 26, 17, 38, 38, 19 },
        { 29, 29, 20, 35, 35, 21 },
        { 30, 30, 21, 34, 34, 22 },
        { 30, 30, 30, 34, 34, 34 }
    };

    private static final int[][] COL_BASE_EAST = {
        { 4, 0, 12, 60, 48, 52 },
        { 16, 48, 20, 48, 64, 44 }
    };

    private static final int[][] RAY_BASE_NORTH = {
        { -32, 0, 0, 96, 16, 32 },
        { 8, 16, 8, 56, 40, 56 },
        { 24, 40, 24, 40, 64, 40 }
    };

    private static final Msh2ShapeReader.QuarterBox ASYM_BOX =
        Msh2ShapeReader.QuarterBox.of(-7, 3, 11, 29, 51, 75);

    private static int passed;
    private static int failed;
    private static final List<String> failures = new ArrayList<String>();

    private CrossLangWireTest() {}

    public static void main(String[] args) throws Exception {
        boolean requireReal = "1".equals(System.getenv("MARROW_REQUIRE_CROSS_TEST"))
            || "1".equals(System.getenv("MARROW_REQUIRE_REAL"));
        Path explicitRepo = null;
        Path explicitBlood = null;
        for (int i = 0; i < args.length; i++) {
            if ("--require-real".equals(args[i])) {
                requireReal = true;
            } else if ("--repo".equals(args[i]) && i + 1 < args.length) {
                explicitRepo = Paths.get(args[++i]).toAbsolutePath().normalize();
            } else if ("--blood".equals(args[i]) && i + 1 < args.length) {
                explicitBlood = Paths.get(args[++i]).toAbsolutePath().normalize();
            } else {
                throw new IllegalArgumentException("Unknown argument: " + args[i]);
            }
        }

        Path repoRoot = explicitRepo != null ? explicitRepo : findRepoRoot();
        Path bloodExe = explicitBlood != null ? explicitBlood : findBloodExecutable(repoRoot);
        if (repoRoot == null || bloodExe == null || !Files.isRegularFile(bloodExe)) {
            String msg = "[CrossLangWireTest] real Blood toolchain unavailable (repoRoot="
                + repoRoot + ", blood=" + bloodExe + ")";
            if (requireReal) {
                System.err.println(msg);
                System.exit(1);
            }
            System.out.println(msg + "; skipping (pass --require-real to enforce)");
            return;
        }

        System.out.println("[CrossLangWireTest] repo=" + repoRoot);
        System.out.println("[CrossLangWireTest] blood=" + bloodExe);

        NativeBackend backend = NativeBackend.create();
        Path tmp = Files.createTempDirectory("marrow-cross-wire-");
        try {
            Path ioDir = tmp.resolve("io");
            Files.createDirectories(ioDir);

            System.out.println("[CrossLangWireTest] backend=" + backend.backendName()
                + " java=" + NativeBackend.javaFeatureVersion());

            Fixtures fx = prepareJavaInputs(backend, ioDir);
            Path bin = buildBloodDumper(repoRoot, bloodExe, tmp);
            long t0 = System.nanoTime();
            HostSuite.runProcess(60, new ProcessBuilder(bin.toString()).directory(tmp.toFile()));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            System.out.println("[CrossLangWireTest] ran Blood dumper in " + elapsedMs + " ms");

            verifyContract1ChunkIngest(backend, ioDir, fx);
            verifyContract2PortMirror(ioDir, fx);
            verifyContract3Msh2(ioDir);
            verifyContract4ItemDef88(ioDir);
            verifyContract5PackMcmeta(ioDir);
            verifyContract6DualRingAndSchema(ioDir, fx);
            verifyHostAbiSourceIsGenerated(repoRoot, ioDir);
            verifyContract7SynthMouseAndShaderState(ioDir, fx);
            verifyContract9PackSyncWire(ioDir);
            verifyContract10ModSlotCapParity(repoRoot, ioDir);
            verifyContract11ClientOptionParity(repoRoot);
            verifyContract12PlayerOpenMenuParity(repoRoot);
            verifyContract13ExplodeParity(repoRoot);
            verifyContract14BlockEntitiesParity(repoRoot);
        } finally {
            try {
                backend.shutdown();
            } finally {
                deleteRecursive(tmp);
            }
        }

        System.out.println("[CrossLangWireTest] summary: passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.err.println("[CrossLangWireTest] MISMATCHES (" + failed + "):");
            for (int i = 0; i < failures.size(); i++) {
                System.err.println("  " + (i + 1) + ". " + failures.get(i));
            }
            System.exit(1);
        }
    }

    // -------------------------------------------------------------------------
    // Shared fixture data
    // -------------------------------------------------------------------------

    private static final class Fixtures {
        byte[] skyLight;
        byte[] blockLight;
        int[] biomes;
        short[] indirectPalette;
        long[] indirectLongs;
        int[] indirectExpected;
        long[] direct15Longs;
        int[] direct15Expected;
        long[] direct16Longs;
        int[] direct16Expected;
        long[] direct12Longs;
        int[] direct12Expected;
        int[] indirectU32Expected;
        int[] direct17Expected;
        int[] direct18Expected;
        int[] direct32Expected;
        boolean javaAcceptedDirect12Write;
        String javaDirect12WriteError;
        long javaRingFinalHead;
        byte[] wrapRingJava;
        byte[] legacyLsb;
        byte[] legacyMsb;
        byte[] legacyMeta;
        int[] legacyExpected;
        boolean javaAcceptedLegacyMsbWrite;
        String javaLegacyMsbWriteError;
        boolean legacyProbeBWritten;
        byte[] legacyProbeBBytes;
        String legacyProbeBError;
        boolean legacyProbeCWritten;
        byte[] legacyProbeCBytes;
        String legacyProbeCError;
        boolean legacyProbeDWritten;
        byte[] legacyProbeDBytes;
        String legacyProbeDError;
        PortMirrorContainer.Slot[] slots;
        byte[] slotsJavaBytes;
        byte[] negSlotIn;
        byte[] dualRingInitJava;
        byte[] dualRingHdrJava;
        byte[] synthMouseJavaBytes;
        byte[] chunkForceJavaBytes;
        byte[] shaderStateJavaBytes;
    }

    private static Fixtures prepareJavaInputs(NativeBackend backend, Path ioDir) throws IOException {
        Fixtures fx = new Fixtures();
        fx.skyLight = new byte[ChunkIngestBridge.LIGHT_ARRAY_BYTES];
        fx.blockLight = new byte[ChunkIngestBridge.LIGHT_ARRAY_BYTES];
        for (int i = 0; i < ChunkIngestBridge.LIGHT_ARRAY_BYTES; i++) {
            fx.skyLight[i] = (byte) ((i * 73 + 19) ^ (i >>> 3));
            fx.blockLight[i] = (byte) ((i * 41 + 97) ^ (i >>> 2));
        }
        fx.biomes = new int[ChunkIngestBridge.BIOME_COUNT];
        for (int i = 0; i < ChunkIngestBridge.BIOME_COUNT; i++) {
            fx.biomes[i] = (i == 0) ? 0x89ABCDEF : (0x01020300 + i * 0x00110007);
        }
        writeBytes(ioDir.resolve("c1_light_sky.bin"), fx.skyLight);
        writeBytes(ioDir.resolve("c1_light_blk.bin"), fx.blockLight);
        writeIntsLe(ioDir.resolve("c1_biomes.bin"), fx.biomes);

        // Indirect paletted bpe=4 with odd paletteLen=5 (10 B padded to 16 B with 6 zero bytes).
        fx.indirectPalette = new short[] { 0, (short) 1, (short) 0x0042, (short) 0x7FFF, (short) 0xBEEF };
        int[] indIndices = new int[SECTION_VOL];
        fx.indirectExpected = new int[SECTION_VOL];
        for (int i = 0; i < SECTION_VOL; i++) {
            int pIdx = (i * 13 + (i >>> 4) * 5 + (i >>> 8)) % 7; // 5 and 6 test OOB -> 0 air
            indIndices[i] = pIdx;
            fx.indirectExpected[i] = pIdx < fx.indirectPalette.length ? (fx.indirectPalette[pIdx] & 0xFFFF) : 0;
        }
        fx.indirectLongs = packSimpleBitStorage(indIndices, 4);

        // Direct global bpe=15 (epl=4, 1024 longs) and bpe=16 (epl=4, 1024 longs).
        fx.direct15Expected = new int[SECTION_VOL];
        fx.direct16Expected = new int[SECTION_VOL];
        fx.direct12Expected = new int[SECTION_VOL];
        for (int i = 0; i < SECTION_VOL; i++) {
            fx.direct15Expected[i] = (i % 19 == 0) ? 0 : ((i * 257 + 17) & 0x7FFF);
            fx.direct16Expected[i] = (i % 23 == 0) ? 0 : ((i * 521 + 0x8003) & 0xFFFF);
            fx.direct12Expected[i] = (i % 17 == 0) ? 0 : ((i * 131 + 0x0A5) & 0x0FFF);
        }
        fx.direct15Longs = packSimpleBitStorage(fx.direct15Expected, 15);
        fx.direct16Longs = packSimpleBitStorage(fx.direct16Expected, 16);
        fx.direct12Longs = packSimpleBitStorage(fx.direct12Expected, 12);
        writeLongsLe(ioDir.resolve("c1_direct12_longs.bin"), fx.direct12Longs);

        // Main 64 KiB ChunkIngestRing containing 7 records written via ChunkIngestBridge.
        int ringCap = 65536;
        OffHeapRegion ring = ChunkIngestBridge.allocateRing(backend, ringCap);
        check(ChunkIngestBridge.writeUniform(ring, -1, -12, 3, 77, 101, true, 0xBEEF, 13, 6, null, null, null),
            "C1 java write rec 0 (UNIFORM fill nibbles)");
        check(ChunkIngestBridge.writeUniform(ring, 0, 1, 2, 3, 102, false, 0x1234, 0, 0,
            fx.skyLight, fx.blockLight, fx.biomes),
            "C1 java write rec 1 (UNIFORM full light+biomes)");
        int indFlags = ChunkIngestBridge.packFlags(true, true, true, 3, 4, true);
        check(ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, 4, indFlags,
            1, -5, 15, 99, 103, fx.indirectPalette, fx.indirectLongs,
            fx.skyLight, fx.blockLight, fx.biomes),
            "C1 java write rec 2 (INDIRECT_PALETTED bpe=4)");
        int d15Flags = ChunkIngestBridge.packFlags(false, false, false, 9, 2, true);
        check(ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 15, d15Flags,
            0, 8, -4, -1, 104, null, fx.direct15Longs, null, null, fx.biomes),
            "C1 java write rec 3 (DIRECT_GLOBAL bpe=15)");
        int d16Flags = ChunkIngestBridge.packFlags(true, true, true, 0, 0, false);
        check(ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 16, d16Flags,
            2, -100, 7, 200, 105, null, fx.direct16Longs, fx.skyLight, fx.blockLight, null),
            "C1 java write rec 4 (DIRECT_GLOBAL bpe=16)");
        check(ChunkIngestBridge.writeUnloadSection(ring, 2, 10, 4, -9, 106),
            "C1 java write rec 5 (UNLOAD_SECTION)");
        check(ChunkIngestBridge.writeUnloadColumn(ring, -1, -3, 17, 107),
            "C1 java write rec 6 (UNLOAD_COLUMN)");
        fx.javaRingFinalHead = ChunkIngestBridge.head(ring);
        writeBytes(ioDir.resolve("c1_ring_in.bin"), dumpRegion(ring));

        // Wide u32 ChunkIngestRing (64 KiB) carrying 5 records with state IDs > 65535 (#674).
        int[] palU32 = new int[] { 0, 65536, 67088, 70000, 131072 };
        fx.indirectU32Expected = new int[SECTION_VOL];
        for (int i = 0; i < SECTION_VOL; i++) {
            int pIdx = indIndices[i];
            fx.indirectU32Expected[i] = pIdx < palU32.length ? palU32[pIdx] : 0;
        }
        fx.direct17Expected = new int[SECTION_VOL];
        fx.direct18Expected = new int[SECTION_VOL];
        fx.direct32Expected = new int[SECTION_VOL];
        for (int i = 0; i < SECTION_VOL; i++) {
            fx.direct17Expected[i] = (i % 13 == 0) ? 0 : (65536 + ((i * 19) & 0xFFFF));
            fx.direct18Expected[i] = (i % 11 == 0) ? 0 : (131072 + ((i * 37) & 0x1FFFF));
            fx.direct32Expected[i] = (i % 29 == 0) ? 0 : (0x0100_0000 + i * 0x10003);
        }
        fx.direct17Expected[SECTION_VOL - 1] = 131071;
        fx.direct18Expected[SECTION_VOL - 1] = 262143;
        fx.direct32Expected[SECTION_VOL - 1] = 0xFFFF_FFFE;
        OffHeapRegion u32Ring = ChunkIngestBridge.allocateRing(backend, 65536);
        check(ChunkIngestBridge.writeUniform(u32Ring, 0, 1, 2, 3, 501, true, 67088, 12, 5, null, null, null),
            "C1 u32 java write rec 0 (UNIFORM_U32 67088)");
        check(ChunkIngestBridge.writeSectionU32(u32Ring, ChunkIngestBridge.OP_INDIRECT_PALETTED_U32, 4, indFlags,
            0, -2, 4, 9, 502, palU32, fx.indirectLongs, fx.skyLight, fx.blockLight, fx.biomes),
            "C1 u32 java write rec 1 (INDIRECT_PALETTED_U32 bpe=4 pal=5)");
        check(ChunkIngestBridge.writeSection(u32Ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 17,
            ChunkIngestBridge.packFlags(false, false, false, 7, 1, false),
            -1, 3, 0, -4, 503, null, packSimpleBitStorage(fx.direct17Expected, 17), null, null, null),
            "C1 u32 java write rec 2 (DIRECT_GLOBAL bpe=17)");
        check(ChunkIngestBridge.writeSection(u32Ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 18,
            ChunkIngestBridge.packFlags(false, false, false, 15, 0, true),
            1, 0, 6, 0, 504, null, packSimpleBitStorage(fx.direct18Expected, 18), null, null, fx.biomes),
            "C1 u32 java write rec 3 (DIRECT_GLOBAL bpe=18)");
        check(ChunkIngestBridge.writeSection(u32Ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 32,
            ChunkIngestBridge.packFlags(true, true, true, 0, 0, true),
            0, 7, -1, 8, 505, null, packSimpleBitStorage(fx.direct32Expected, 32),
            fx.skyLight, fx.blockLight, fx.biomes),
            "C1 u32 java write rec 4 (DIRECT_GLOBAL bpe=32 20768 B)");
        writeBytes(ioDir.resolve("c1_u32_ring_in.bin"), dumpRegion(u32Ring));

        // 0xFFFFFFFF wrap marker ring (cap = 128 B, total = 320 B) + overflow drop.
        OffHeapRegion wr = ChunkIngestBridge.allocateRing(backend, 128L);
        wr.fillZero(ChunkIngestBridge.RING_HEADER_BYTES, 128L);
        ChunkIngestBridge.SectionRecord scratch = ChunkIngestBridge.SectionRecord.preallocated();
        check(ChunkIngestBridge.writeUniform(wr, 0, 1, 0, 0, 1, false, 0x0011, 1, 2, null, null, null),
            "C1 wrap write #1 (40 B)");
        check(ChunkIngestBridge.writeUniform(wr, 0, 2, 0, 0, 2, false, 0x0022, 3, 4, null, null, null),
            "C1 wrap write #2 (40 B)");
        check(ChunkIngestBridge.readSection(wr, scratch), "C1 wrap pop #1");
        check(ChunkIngestBridge.writeUnloadSection(wr, 0, 3, 4, 5, 3), "C1 wrap write #3 unload (32 B)");
        check(ChunkIngestBridge.readSection(wr, scratch), "C1 wrap pop #2");
        // head=112, tail=80, tailRem=16 -> next 40 B record writes 0xFFFFFFFF wrap marker at 112 and places record at 0.
        check(ChunkIngestBridge.writeUniform(wr, -1, 7, 8, 9, 4, true, 0xCAFE, 14, 7, null, null, null),
            "C1 wrap write #4 wrapped (40 B)");
        // head=168, tail=80, used=88, free=40 -> next 40 B fits at data offset 40 (ring offset 232).
        check(ChunkIngestBridge.writeUniform(wr, 1, -7, -8, -9, 5, false, 0xFACE, 5, 10, null, null, null),
            "C1 wrap write #5 post-wrap (40 B)");
        // head=208, tail=80, used=128, free=0 -> next 32 B must be dropped (dropped -> 1).
        check(!ChunkIngestBridge.writeUnloadSection(wr, 0, 9, 9, 9, 6),
            "C1 wrap write #6 overflow dropped");
        fx.wrapRingJava = dumpRegion(wr);
        writeBytes(ioDir.resolve("c1_wrap_java.bin"), fx.wrapRingJava);

        // Probe DIRECT_GLOBAL bpe=12 write via ChunkIngestBridge.
        OffHeapRegion d12Ring = ChunkIngestBridge.allocateRing(backend, 16384L);
        int d12Flags = ChunkIngestBridge.packFlags(false, true, true, 0, 0, true);
        try {
            boolean ok = ChunkIngestBridge.writeSection(d12Ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 12, d12Flags,
                0, 4, 5, 6, 200, null, fx.direct12Longs, fx.skyLight, fx.blockLight, fx.biomes);
            fx.javaAcceptedDirect12Write = ok;
            int len = (int) ChunkIngestBridge.head(d12Ring);
            byte[] raw = new byte[len];
            d12Ring.getBytes(ChunkIngestBridge.RING_HEADER_BYTES, raw, 0, len);
            writeBytes(ioDir.resolve("c1_direct12_java.bin"), raw);
        } catch (IllegalArgumentException e) {
            fx.javaAcceptedDirect12Write = false;
            fx.javaDirect12WriteError = e.getMessage();
            writeBytes(ioDir.resolve("c1_direct12_java.bin"), new byte[0]);
        }

        // Deterministic LEGACY_1710_SPLIT arrays (4096 B LSB, 2048 B MSB, 2048 B META).
        fx.legacyLsb = new byte[4096];
        fx.legacyMsb = new byte[2048];
        fx.legacyMeta = new byte[2048];
        fx.legacyExpected = new int[SECTION_VOL];
        for (int i = 0; i < 4096; i++) {
            fx.legacyLsb[i] = (byte) ((i * 29 + 7) & 0xFF);
        }
        for (int i = 0; i < 2048; i++) {
            fx.legacyMsb[i] = (byte) ((i * 53 + 0x91) & 0xFF);
            fx.legacyMeta[i] = (byte) ((i * 17 + 0x3E) & 0xFF);
        }
        for (int i = 0; i < 4096; i++) {
            int lsb = fx.legacyLsb[i] & 0xFF;
            int pair = i >>> 1;
            int shift = (i & 1) << 2;
            int msb = (fx.legacyMsb[pair] >>> shift) & 0x0F;
            int meta = (fx.legacyMeta[pair] >>> shift) & 0x0F;
            fx.legacyExpected[i] = (msb << 12) | (lsb << 4) | meta;
        }
        writeBytes(ioDir.resolve("c1_legacy_lsb.bin"), fx.legacyLsb);
        writeBytes(ioDir.resolve("c1_legacy_msb.bin"), fx.legacyMsb);
        writeBytes(ioDir.resolve("c1_legacy_meta.bin"), fx.legacyMeta);

        // Probes of ChunkIngestBridge.writeSection for LEGACY_1710_SPLIT.
        OffHeapRegion legRing = ChunkIngestBridge.allocateRing(backend, 16384L);
        try {
            fx.javaAcceptedLegacyMsbWrite = ChunkIngestBridge.writeSection(
                legRing, ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 0, FLAG_LEGACY_HAS_MSB,
                0, 0, 4, 0, 300, null, null, null, null, null);
        } catch (IllegalArgumentException e) {
            fx.javaAcceptedLegacyMsbWrite = false;
            fx.javaLegacyMsbWriteError = e.getMessage();
        }

        // Probe B: bpe=0, pal=0, longCount=0 (no HAS_MSB).
        ChunkIngestBridge.resetRing(legRing);
        try {
            fx.legacyProbeBWritten = ChunkIngestBridge.writeSection(
                legRing, ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 0, 0,
                0, 0, 4, 0, 301, null, null, null, null, null);
            fx.legacyProbeBBytes = extractFirstRecord(legRing);
        } catch (IllegalArgumentException e) {
            fx.legacyProbeBWritten = false;
            fx.legacyProbeBError = e.getMessage();
            fx.legacyProbeBBytes = new byte[0];
        }
        writeBytes(ioDir.resolve("c1_legacy_probe_b.bin"), fx.legacyProbeBBytes);

        // Probe C: bpe=0, pal=0, longCount=768 (6144 B body carried via longCount).
        long[] legacy768 = new long[768];
        for (int i = 0; i < 768; i++) {
            legacy768[i] = 0x0102030405060708L + i;
        }
        ChunkIngestBridge.resetRing(legRing);
        try {
            fx.legacyProbeCWritten = ChunkIngestBridge.writeSection(
                legRing, ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 0, 0,
                0, 0, 4, 0, 302, null, legacy768, null, null, null);
            fx.legacyProbeCBytes = extractFirstRecord(legRing);
        } catch (IllegalArgumentException e) {
            fx.legacyProbeCWritten = false;
            fx.legacyProbeCError = e.getMessage();
            fx.legacyProbeCBytes = new byte[0];
        }
        writeBytes(ioDir.resolve("c1_legacy_probe_c.bin"), fx.legacyProbeCBytes);

        // Probe D: bpe=12, pal=0, longCount=768 (pattern used by VirtualPackV2Test).
        ChunkIngestBridge.resetRing(legRing);
        try {
            fx.legacyProbeDWritten = ChunkIngestBridge.writeSection(
                legRing, ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 12, 0,
                0, 0, 4, 0, 303, null, legacy768, null, null, null);
            fx.legacyProbeDBytes = extractFirstRecord(legRing);
        } catch (IllegalArgumentException e) {
            fx.legacyProbeDWritten = false;
            fx.legacyProbeDError = e.getMessage();
            fx.legacyProbeDBytes = new byte[0];
        }
        writeBytes(ioDir.resolve("c1_legacy_probe_d.bin"), fx.legacyProbeDBytes);

        // Contract 2: PortMirrorContainer 40 B LE slots.
        fx.slots = new PortMirrorContainer.Slot[] {
            PortMirrorContainer.Slot.EMPTY,
            new PortMirrorContainer.Slot(
                0x1234,
                PortMirrorContainer.PORT_KIND_ITEM,
                PortMirrorContainer.PORT_DIR_BOTH,
                PortMirrorContainer.PORT_SLOT_FILTERED | PortMirrorContainer.PORT_SLOT_LOCKED | 0xA55A0000,
                0x0123456789ABCDEFL,
                0x000000123456789AL,
                0x7FFF112233445566L,
                0x80000042,
                0xFEDCBA98),
            new PortMirrorContainer.Slot(
                0x00AB,
                PortMirrorContainer.PORT_KIND_FLUID,
                PortMirrorContainer.PORT_DIR_INSERT,
                PortMirrorContainer.PORT_SLOT_FILTERED,
                0xFEDCBA9876543210L,
                0L,
                16000L,
                0x7FFFFFFE,
                0x00000009),
            new PortMirrorContainer.Slot(
                0xFFFF,
                PortMirrorContainer.PORT_KIND_ENERGY,
                PortMirrorContainer.PORT_DIR_EXTRACT,
                0,
                0xDEADBEEFCAFEBABEL,
                Long.MAX_VALUE,
                Long.MAX_VALUE,
                0,
                1)
        };
        fx.slotsJavaBytes = new byte[fx.slots.length * PortMirrorContainer.PORT_SLOT_LE_BYTES];
        for (int i = 0; i < fx.slots.length; i++) {
            check(fx.slots[i].encodeLe(fx.slotsJavaBytes, i * PortMirrorContainer.PORT_SLOT_LE_BYTES),
                "C2 java encode slot " + i);
        }
        writeBytes(ioDir.resolve("c2_slots_java.bin"), fx.slotsJavaBytes);

        // Negative amount/capacity raw 40 B buffer to verify matching clamp-to-0.
        fx.negSlotIn = new byte[PortMirrorContainer.PORT_SLOT_LE_BYTES];
        putU16Le(fx.negSlotIn, 0, 7);
        fx.negSlotIn[2] = (byte) PortMirrorContainer.PORT_KIND_FLUID;
        fx.negSlotIn[3] = (byte) PortMirrorContainer.PORT_DIR_BOTH;
        putU32Le(fx.negSlotIn, 4, PortMirrorContainer.PORT_SLOT_LOCKED);
        putI64Le(fx.negSlotIn, 8, 0x1122334455667788L);
        putI64Le(fx.negSlotIn, 16, -500L);
        putI64Le(fx.negSlotIn, 24, -1L);
        putU32Le(fx.negSlotIn, 32, 0x80000001);
        putU32Le(fx.negSlotIn, 36, 42);
        writeBytes(ioDir.resolve("c2_neg_in.bin"), fx.negSlotIn);

        // Contract 5: UTF-8 descriptions length-prefixed.
        ByteArrayOutputStream descOut = new ByteArrayOutputStream();
        writeU32Le(descOut, PACK_DESCS.length);
        for (int i = 0; i < PACK_DESCS.length; i++) {
            byte[] utf8 = PACK_DESCS[i].getBytes(StandardCharsets.UTF_8);
            writeU32Le(descOut, utf8.length);
            descOut.write(utf8);
        }
        writeBytes(ioDir.resolve("c5_descs.bin"), descOut.toByteArray());

        // Contract 6: DualSpscRing 192 B header.
        DualSpscRing dr = DualSpscRing.allocate(backend, 256L);
        fx.dualRingInitJava = new byte[(int) DualSpscRing.HEADER_BYTES];
        dr.region().getBytes(0L, fx.dualRingInitJava, 0, fx.dualRingInitJava.length);
        byte[] payload10 = new byte[] { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 };
        check(dr.tryPush(payload10), "C6 DualSpscRing push 10 B");
        byte[] popBuf = new byte[10];
        checkEq(10L, dr.tryPop(popBuf), "C6 DualSpscRing pop 10 B");
        check(!dr.tryPush(new byte[300]), "C6 DualSpscRing overflow push 300 B");
        fx.dualRingHdrJava = new byte[(int) DualSpscRing.HEADER_BYTES];
        dr.region().getBytes(0L, fx.dualRingHdrJava, 0, fx.dualRingHdrJava.length);
        writeBytes(ioDir.resolve("c6_hdr_java.bin"), fx.dualRingHdrJava);

        // Contract 7: CMD_SYNTH_MOUSE (3 x 16 B) + QUERY_SHADER_STATE (3 x 124 B).
        fx.synthMouseJavaBytes = new byte[3 * HostAbi.CMD_SYNTH_MOUSE_BYTES];
        Arrays.fill(fx.synthMouseJavaBytes, (byte) 0xCC);
        putSynthMouseJava(fx.synthMouseJavaBytes, 0,
            Float.floatToRawIntBits(128.0f), Float.floatToRawIntBits(256.5f),
            HostAbi.SYNTH_MOUSE_BUTTON_LEFT, HostAbi.SYNTH_MOUSE_ACTION_DOWN, 0);
        putSynthMouseJava(fx.synthMouseJavaBytes, 16,
            0x80000000, Float.floatToRawIntBits(-12.5f),
            HostAbi.SYNTH_MOUSE_BUTTON_RIGHT, HostAbi.SYNTH_MOUSE_ACTION_UP, 0xA55A0001);
        putSynthMouseJava(fx.synthMouseJavaBytes, 32,
            Float.floatToRawIntBits(640.25f), Float.floatToRawIntBits(360.75f),
            HostAbi.SYNTH_MOUSE_BUTTON_MIDDLE, HostAbi.SYNTH_MOUSE_ACTION_MOVE, 0xFFFFFFFF);
        writeBytes(ioDir.resolve("c7_mouse_java.bin"), fx.synthMouseJavaBytes);

        fx.chunkForceJavaBytes = new byte[3 * HostAbi.CMD_CHUNK_FORCE_BYTES];
        Arrays.fill(fx.chunkForceJavaBytes, (byte) 0xCC);
        putChunkForceJava(fx.chunkForceJavaBytes, 0, 0, 0, 0, 0);
        putChunkForceJava(fx.chunkForceJavaBytes, 16, -1, -42, 1024, 1);
        putChunkForceJava(fx.chunkForceJavaBytes, 32, Integer.MIN_VALUE, Integer.MAX_VALUE, -2147483647, 0xFF);
        writeBytes(ioDir.resolve("c7_chunk_force_java.bin"), fx.chunkForceJavaBytes);

        fx.shaderStateJavaBytes = new byte[3 * HostAbi.SHADER_STATE_WIRE_BYTES];
        Arrays.fill(fx.shaderStateJavaBytes, (byte) 0xCC);
        checkEq(124L, HostAbi.packShaderState(false, 0, 0, 0, 0, 0, null, fx.shaderStateJavaBytes, 0),
            "C7 java pack shader 0");
        int[] stages1 = new int[HostAbi.SHADER_STATE_STAGE_COUNT];
        for (int i = 0; i < stages1.length; i++) {
            stages1[i] = 100 + i * 3;
        }
        checkEq(124L, HostAbi.packShaderState(true,
            HostAbi.SHADER_STATE_FLAG_SHADOW | HostAbi.SHADER_STATE_FLAG_GBUFFERS | HostAbi.SHADER_STATE_FLAG_DEPTH_SNAPSHOT,
            2048, 7, 11, 19, stages1, fx.shaderStateJavaBytes, 124), "C7 java pack shader 1");
        int[] stages2 = new int[HostAbi.SHADER_STATE_STAGE_COUNT];
        for (int i = 0; i < stages2.length; i++) {
            stages2[i] = (i & 1) == 0 ? (Integer.MIN_VALUE + i) : (Integer.MAX_VALUE - i);
        }
        HostAbi.ShaderStateWire st2 = new HostAbi.ShaderStateWire(
            0xFF, 0xA5, 0xFFFF, -1, Integer.MIN_VALUE, Integer.MAX_VALUE, stages2);
        checkEq(124L, HostAbi.packShaderState(st2, fx.shaderStateJavaBytes, 248), "C7 java pack shader 2");
        writeBytes(ioDir.resolve("c7_shader_java.bin"), fx.shaderStateJavaBytes);

        return fx;
    }

    private static void putSynthMouseJava(
        byte[] dst, int off, int xBits, int yBits, int button, int action, int flags
    ) {
        putU32Le(dst, off + HostAbi.CMD_SYNTH_MOUSE_OFF_X, xBits);
        putU32Le(dst, off + HostAbi.CMD_SYNTH_MOUSE_OFF_Y, yBits);
        dst[off + HostAbi.CMD_SYNTH_MOUSE_OFF_BUTTON] = (byte) button;
        dst[off + HostAbi.CMD_SYNTH_MOUSE_OFF_ACTION] = (byte) action;
        putU16Le(dst, off + HostAbi.CMD_SYNTH_MOUSE_OFF_PAD, 0);
        putU32Le(dst, off + HostAbi.CMD_SYNTH_MOUSE_OFF_FLAGS, flags);
    }

    private static void putChunkForceJava(byte[] dst, int off, int dim, int cx, int cz, int force) {
        putU32Le(dst, off + HostAbi.CMD_CHUNK_FORCE_OFF_DIM, dim);
        putU32Le(dst, off + HostAbi.CMD_CHUNK_FORCE_OFF_CX, cx);
        putU32Le(dst, off + HostAbi.CMD_CHUNK_FORCE_OFF_CZ, cz);
        dst[off + HostAbi.CMD_CHUNK_FORCE_OFF_FORCE] = (byte) force;
        dst[off + HostAbi.CMD_CHUNK_FORCE_OFF_PAD] = 0;
        dst[off + HostAbi.CMD_CHUNK_FORCE_OFF_PAD + 1] = 0;
        dst[off + HostAbi.CMD_CHUNK_FORCE_OFF_PAD + 2] = 0;
    }

    private static byte[] extractFirstRecord(OffHeapRegion ring) {
        int len = (int) ChunkIngestBridge.head(ring);
        if (len <= 0) {
            return new byte[0];
        }
        byte[] out = new byte[len];
        ring.getBytes(ChunkIngestBridge.RING_HEADER_BYTES, out, 0, len);
        return out;
    }

    // -------------------------------------------------------------------------
    // Contract 1: ChunkIngestBridge <-> packages/engine/chunk/ingest.blood
    // -------------------------------------------------------------------------

    private static void verifyContract1ChunkIngest(NativeBackend backend, Path ioDir, Fixtures fx)
            throws IOException {
        System.out.println("[C1] ChunkIngestBridge <-> chunk/ingest.blood");
        byte[] meta = Files.readAllBytes(ioDir.resolve("c1_meta.bin"));
        int p = 0;
        long sizeofRec = le64(meta, p); p += 8;
        long bHdrBytes = le64(meta, p); p += 8;
        long bAlign = le64(meta, p); p += 8;
        int bWrap = le32(meta, p); p += 4;
        long bOffHead = le64(meta, p); p += 8;
        long bOffTail = le64(meta, p); p += 8;
        long bOffCap = le64(meta, p); p += 8;
        long bOffDrop = le64(meta, p); p += 8;
        long bRingHdr = le64(meta, p); p += 8;
        int bFlagEdit = le16u(meta, p); p += 2;
        int bFlagSky = le16u(meta, p); p += 2;
        int bFlagBlk = le16u(meta, p); p += 2;
        int bFlagMsb = le16u(meta, p); p += 2;
        int bSkyShift = le16u(meta, p); p += 2;
        int bBlkShift = le16u(meta, p); p += 2;
        int bFlagBio = le16u(meta, p); p += 2;

        checkEq(32L, sizeofRec, "C1 size_of<ChunkIngestRecord>");
        checkEq(bHdrBytes, ChunkIngestBridge.RECORD_HEADER_BYTES, "C1 RECORD_HEADER_BYTES");
        checkEq(bAlign, ChunkIngestBridge.RECORD_ALIGN_BYTES, "C1 RECORD_ALIGN_BYTES");
        checkEqHex32(bWrap, ChunkIngestBridge.WRAP_MARKER, "C1 WRAP_MARKER");
        checkEq(bOffHead, ChunkIngestBridge.RING_OFF_HEAD, "C1 RING_OFF_HEAD");
        checkEq(bOffTail, ChunkIngestBridge.RING_OFF_TAIL, "C1 RING_OFF_TAIL");
        checkEq(bOffCap, ChunkIngestBridge.RING_OFF_CAP, "C1 RING_OFF_CAP");
        checkEq(bOffDrop, ChunkIngestBridge.RING_OFF_DROPPED, "C1 RING_OFF_DROPPED");
        checkEq(bRingHdr, ChunkIngestBridge.RING_HEADER_BYTES, "C1 RING_HEADER_BYTES");
        checkEq(bFlagEdit, ChunkIngestBridge.FLAG_PLAYER_EDIT, "C1 FLAG_PLAYER_EDIT");
        checkEq(bFlagSky, ChunkIngestBridge.FLAG_HAS_SKY_ARRAY, "C1 FLAG_HAS_SKY_ARRAY");
        checkEq(bFlagBlk, ChunkIngestBridge.FLAG_HAS_BLOCK_ARRAY, "C1 FLAG_HAS_BLOCK_ARRAY");
        checkEq(bSkyShift, ChunkIngestBridge.FLAG_SKY_FILL_SHIFT, "C1 FLAG_SKY_FILL_SHIFT");
        checkEq(bBlkShift, ChunkIngestBridge.FLAG_BLOCK_FILL_SHIFT, "C1 FLAG_BLOCK_FILL_SHIFT");
        checkEq(bFlagBio, ChunkIngestBridge.FLAG_HAS_BIOMES_64, "C1 FLAG_HAS_BIOMES_64");
        checkEq(FLAG_LEGACY_HAS_MSB, bFlagMsb, "C1 Blood INGEST_FLAG_LEGACY_HAS_MSB == bit 3");

        if ((ChunkIngestBridge.VALID_FLAGS_MASK & bFlagMsb) == 0) {
            fail("C1 header offset 0x06..0x07 (flags): Java ChunkIngestBridge.VALID_FLAGS_MASK=0x"
                + Integer.toHexString(ChunkIngestBridge.VALID_FLAGS_MASK)
                + " omits bit 3 (INGEST_FLAG_LEGACY_HAS_MSB=0x" + Integer.toHexString(bFlagMsb)
                + "); Blood ingest.blood allows bit 3 for LEGACY_1710_SPLIT");
        } else {
            passed++;
        }

        int[] bloodLongs = new int[33];
        for (int bpe = 0; bpe <= 32; bpe++) {
            bloodLongs[bpe] = le16u(meta, p);
            p += 2;
        }
        long bloodExpLegNoMsb = le64(meta, p); p += 8;
        long bloodExpLegMsb = le64(meta, p); p += 8;
        long bloodExpDir12 = le64(meta, p); p += 8;
        long bloodExpDir15 = le64(meta, p); p += 8;
        int bOpUni32 = meta[p++] & 0xFF;
        int bOpInd32 = meta[p++] & 0xFF;
        int bMaxDirBpe = meta[p++] & 0xFF;
        int bMaxLongs = le16u(meta, p); p += 2;
        long bMaxRecBytes = le64(meta, p); p += 8;
        long bExpUni32 = le64(meta, p); p += 8;
        long bExpInd32 = le64(meta, p); p += 8;
        long bExpDir17 = le64(meta, p); p += 8;
        long bExpDir32Max = le64(meta, p); p += 8;

        for (int bpe = 0; bpe <= 32; bpe++) {
            try {
                int jLongs = ChunkIngestBridge.requiredLongCount(bpe);
                checkEq(bloodLongs[bpe], jLongs, "C1 requiredLongCount(bpe=" + bpe + ")");
            } catch (IllegalArgumentException e) {
                fail("C1 header offset 0x05 (bpe=" + bpe + "), 0x1A..0x1B (long_count): "
                    + "Java ChunkIngestBridge.requiredLongCount(" + bpe + ") threw '" + e.getMessage()
                    + "'; Blood ingest_simple_bit_storage_longs(" + bpe + ")=" + bloodLongs[bpe]);
            }
        }
        checkEq(6176L, bloodExpLegNoMsb, "C1 Blood expected bytes LEGACY no MSB");
        checkEq(8224L, bloodExpLegMsb, "C1 Blood expected bytes LEGACY with MSB");
        checkEq(6592L, bloodExpDir12, "C1 Blood expected bytes DIRECT bpe=12");
        checkEq(8224L, bloodExpDir15, "C1 Blood expected bytes DIRECT bpe=15");
        checkEq(bOpUni32, ChunkIngestBridge.OP_UNIFORM_U32, "C1 OP_UNIFORM_U32");
        checkEq(bOpInd32, ChunkIngestBridge.OP_INDIRECT_PALETTED_U32, "C1 OP_INDIRECT_PALETTED_U32");
        checkEq(bMaxDirBpe, ChunkIngestBridge.MAX_DIRECT_BPE, "C1 MAX_DIRECT_BPE");
        checkEq(bMaxLongs, ChunkIngestBridge.MAX_DIRECT_LONG_COUNT, "C1 MAX_DIRECT_LONG_COUNT");
        checkEq(bMaxRecBytes, ChunkIngestBridge.MAX_RECORD_BYTES, "C1 MAX_RECORD_BYTES");
        checkEq(bExpUni32, ChunkIngestBridge.computeRecordBytes(ChunkIngestBridge.OP_UNIFORM_U32, 1, 0, 0), "C1 exp UNIFORM_U32");
        checkEq(bExpInd32, ChunkIngestBridge.computeRecordBytes(ChunkIngestBridge.OP_INDIRECT_PALETTED_U32, 5, 256, 0), "C1 exp INDIRECT_U32 pal=5");
        checkEq(bExpDir17, ChunkIngestBridge.computeRecordBytes(ChunkIngestBridge.OP_DIRECT_GLOBAL, 0, 1366, 0), "C1 exp DIRECT bpe=17");
        checkEq(bExpDir32Max, ChunkIngestBridge.MAX_RECORD_BYTES, "C1 exp DIRECT bpe=32 max");

        // Verify the 7 valid records written by Java and decoded by Blood into PaddedSection.
        int[] uniformBeef = new int[SECTION_VOL];
        Arrays.fill(uniformBeef, 0xBEEF);
        int[] uniform1234 = new int[SECTION_VOL];
        Arrays.fill(uniform1234, 0x1234);
        int[] zeros = new int[SECTION_VOL];
        int[] sentinelBiomes = new int[ChunkIngestBridge.BIOME_COUNT];
        Arrays.fill(sentinelBiomes, BIOME_SENTINEL);

        verifyDecodedSection("C1 rec 0 UNIFORM fill", Files.readAllBytes(ioDir.resolve("c1_dec_0.bin")),
            40, ChunkIngestBridge.OP_UNIFORM, 0,
            ChunkIngestBridge.packFlags(true, false, false, 13, 6, false),
            -1, -12, 3, 77, 1, 0, 101,
            uniformBeef, 4096, null, 13, null, 6, sentinelBiomes);
        verifyDecodedSection("C1 rec 1 UNIFORM arrays", Files.readAllBytes(ioDir.resolve("c1_dec_1.bin")),
            4392, ChunkIngestBridge.OP_UNIFORM, 0,
            ChunkIngestBridge.packFlags(false, true, true, 0, 0, true),
            0, 1, 2, 3, 1, 0, 102,
            uniform1234, 4096, fx.skyLight, 0, fx.blockLight, 0, fx.biomes);
        verifyDecodedSection("C1 rec 2 INDIRECT bpe=4", Files.readAllBytes(ioDir.resolve("c1_dec_2.bin")),
            6448, ChunkIngestBridge.OP_INDIRECT_PALETTED, 4,
            ChunkIngestBridge.packFlags(true, true, true, 3, 4, true),
            1, -5, 15, 99, 5, 256, 103,
            fx.indirectExpected, countNonZero(fx.indirectExpected), fx.skyLight, 0, fx.blockLight, 0, fx.biomes);
        verifyDecodedSection("C1 rec 3 DIRECT bpe=15", Files.readAllBytes(ioDir.resolve("c1_dec_3.bin")),
            8480, ChunkIngestBridge.OP_DIRECT_GLOBAL, 15,
            ChunkIngestBridge.packFlags(false, false, false, 9, 2, true),
            0, 8, -4, -1, 0, 1024, 104,
            fx.direct15Expected, countNonZero(fx.direct15Expected), null, 9, null, 2, fx.biomes);
        verifyDecodedSection("C1 rec 4 DIRECT bpe=16", Files.readAllBytes(ioDir.resolve("c1_dec_4.bin")),
            12320, ChunkIngestBridge.OP_DIRECT_GLOBAL, 16,
            ChunkIngestBridge.packFlags(true, true, true, 0, 0, false),
            2, -100, 7, 200, 0, 1024, 105,
            fx.direct16Expected, countNonZero(fx.direct16Expected), fx.skyLight, 0, fx.blockLight, 0, sentinelBiomes);
        verifyDecodedSection("C1 rec 5 UNLOAD_SECTION", Files.readAllBytes(ioDir.resolve("c1_dec_5.bin")),
            32, ChunkIngestBridge.OP_UNLOAD_SECTION, 0, 0,
            2, 10, 4, -9, 0, 0, 106,
            zeros, 0, null, 0, null, 0, sentinelBiomes);
        verifyDecodedSection("C1 rec 6 UNLOAD_COLUMN", Files.readAllBytes(ioDir.resolve("c1_dec_6.bin")),
            32, ChunkIngestBridge.OP_UNLOAD_COLUMN, 0, 0,
            -1, -3, 0, 17, 0, 0, 107,
            zeros, 0, null, 0, null, 0, sentinelBiomes);

        byte[] rfin = Files.readAllBytes(ioDir.resolve("c1_ring_final.bin"));
        checkEq(fx.javaRingFinalHead, le64(rfin, 0), "C1 ring final head");
        checkEq(fx.javaRingFinalHead, le64(rfin, 8), "C1 ring final tail after 7 pops");
        checkEq(65536L, le64(rfin, 16), "C1 ring final cap");
        checkEq(0L, le64(rfin, 24), "C1 ring final dropped");
        checkEq(1L, rfin[32] & 0xFF, "C1 ring 8th pop is Empty");

        // Verify 0xFFFFFFFF wrap marker ring byte-for-byte against Blood-built ring.
        byte[] wrapBlood = Files.readAllBytes(ioDir.resolve("c1_wrap_blood.bin"));
        checkBytesEq("C1 wrap ring (320 B, incl. 192 B DualRingHeader + 0xFFFFFFFF wrap marker)",
            wrapBlood, fx.wrapRingJava);
        checkEqHex32(0xFFFFFFFF, le32(fx.wrapRingJava, 192 + 112), "C1 wrap marker at ring offset 304");
        checkEqHex32(0x00000000, le32(fx.wrapRingJava, 192 + 116), "C1 wrap marker zero pad at ring offset 308");

        byte[] wchk = Files.readAllBytes(ioDir.resolve("c1_wrap_check.bin"));
        checkEq(1L, wchk[0] & 0xFF, "C1 Blood ingest_ring_is_valid on Java wrapped ring");
        checkEq(128L, le64(wchk, 1), "C1 Blood ingest_ring_available on Java wrapped ring");
        checkEq(1L, le64(wchk, 9), "C1 Blood ingest_ring_dropped on Java wrapped ring");
        int wp = 17;
        // Entry 0: UNLOAD_SECTION at 192+80=272, len=32, wrapped=0, next_tail=112
        checkWrapEntry("C1 wrap pop 0 (unload)", wchk, wp, 2, 0, 272, 32, 112, 0, 0); wp += 62;
        // Entry 1: UNIFORM wrapped at 192+0=192, len=40, wrapped=1, next_tail=168
        checkWrapEntry("C1 wrap pop 1 (wrapped 0xCAFE)", wchk, wp, 2, 1, 192, 40, 168, 4096, 0xCAFE); wp += 62;
        // Entry 2: UNIFORM post-wrap at 192+40=232, len=40, wrapped=0, next_tail=208
        checkWrapEntry("C1 wrap pop 2 (post-wrap 0xFACE)", wchk, wp, 2, 0, 232, 40, 208, 4096, 0xFACE); wp += 62;
        // Entry 3: Empty (peek_kind=0)
        checkEq(0L, wchk[wp] & 0xFF, "C1 wrap pop 3 is Empty");

        // Also read Blood-built wrapped ring back via Java ChunkIngestBridge.readSection.
        OffHeapRegion wrFromBlood = backend.allocAligned(wrapBlood.length, HostAbi.ALIGNMENT);
        wrFromBlood.putBytes(0L, wrapBlood, 0, wrapBlood.length);
        ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.SectionRecord.preallocated();
        check(ChunkIngestBridge.readSection(wrFromBlood, rec), "C1 Java reads Blood wrap pop 0");
        checkEq(ChunkIngestBridge.OP_UNLOAD_SECTION, rec.opMode, "C1 Java wrap pop 0 op");
        check(ChunkIngestBridge.readSection(wrFromBlood, rec), "C1 Java reads Blood wrap pop 1");
        checkEq(ChunkIngestBridge.OP_UNIFORM, rec.opMode, "C1 Java wrap pop 1 op");
        checkEq(0xCAFE, rec.palette[0] & 0xFFFF, "C1 Java wrap pop 1 state");
        checkEq(4, rec.generation, "C1 Java wrap pop 1 gen");
        check(ChunkIngestBridge.readSection(wrFromBlood, rec), "C1 Java reads Blood wrap pop 2");
        checkEq(0xFACE, rec.palette[0] & 0xFFFF, "C1 Java wrap pop 2 state");
        check(!ChunkIngestBridge.readSection(wrFromBlood, rec), "C1 Java wrap pop 3 empty");

        // DIRECT_GLOBAL bpe=12 verification (both directions).
        byte[] d12BloodRec = Files.readAllBytes(ioDir.resolve("c1_direct12_blood.bin"));
        byte[] d12BloodDec = Files.readAllBytes(ioDir.resolve("c1_direct12_blood_dec.bin"));
        verifyDecodedSection("C1 Blood self-decode DIRECT bpe=12", d12BloodDec,
            32 + 820 * 8 + 2048 + 2048 + 256, ChunkIngestBridge.OP_DIRECT_GLOBAL, 12,
            ChunkIngestBridge.packFlags(false, true, true, 0, 0, true),
            0, 4, 5, 6, 0, 820, 200,
            fx.direct12Expected, countNonZero(fx.direct12Expected),
            fx.skyLight, 0, fx.blockLight, 0, fx.biomes);

        if (fx.javaAcceptedDirect12Write) {
            byte[] d12JavaRec = Files.readAllBytes(ioDir.resolve("c1_direct12_java.bin"));
            checkBytesEq("C1 DIRECT_GLOBAL bpe=12 raw record", d12BloodRec, d12JavaRec);
            byte[] d12JavaDec = Files.readAllBytes(ioDir.resolve("c1_direct12_java_dec.bin"));
            verifyDecodedSection("C1 Blood decode of Java DIRECT bpe=12", d12JavaDec,
                d12BloodRec.length, ChunkIngestBridge.OP_DIRECT_GLOBAL, 12,
                ChunkIngestBridge.packFlags(false, true, true, 0, 0, true),
                0, 4, 5, 6, 0, 820, 200,
                fx.direct12Expected, countNonZero(fx.direct12Expected),
                fx.skyLight, 0, fx.blockLight, 0, fx.biomes);
        } else {
            fail("C1 DIRECT_GLOBAL bpe=12 write mismatch (offset 0x05 bpe=0x0C, 0x1A..0x1B long_count=820, "
                + "0x00..0x03 total_bytes=" + d12BloodRec.length + "): Java ChunkIngestBridge.writeSection "
                + "rejected with '" + fx.javaDirect12WriteError
                + "'; Blood ingest.blood accepts bpe=9..16 (12 -> 820 longs)");
        }

        OffHeapRegion d12ReadRing = ChunkIngestBridge.allocateRing(backend, 16384L);
        d12ReadRing.putBytes(ChunkIngestBridge.RING_HEADER_BYTES, d12BloodRec, 0, d12BloodRec.length);
        d12ReadRing.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, d12BloodRec.length);
        try {
            boolean ok = ChunkIngestBridge.readSection(d12ReadRing, rec);
            check(ok && rec.bpe == 12 && rec.longCount == 820, "C1 Java reads Blood DIRECT bpe=12");
        } catch (IllegalStateException e) {
            fail("C1 DIRECT_GLOBAL bpe=12 read mismatch (offset 0x05 bpe=0x0C, 0x1A..0x1B long_count=820): "
                + "Java ChunkIngestBridge.readSection threw '" + e.getMessage()
                + "'; Blood emitted valid " + d12BloodRec.length + " B record");
        }

        // LEGACY_1710_SPLIT with flags bit 3 (HAS_MSB) verification.
        byte[] legBloodRec = Files.readAllBytes(ioDir.resolve("c1_legacy_msb_blood.bin"));
        byte[] legBloodDec = Files.readAllBytes(ioDir.resolve("c1_legacy_msb_blood_dec.bin"));
        int legFlags = FLAG_LEGACY_HAS_MSB | ChunkIngestBridge.packFlags(false, true, true, 0, 0, true);
        verifyDecodedSection("C1 Blood self-decode LEGACY_1710_SPLIT + HAS_MSB", legBloodDec,
            32 + 4096 + 2048 + 2048 + 2048 + 2048 + 256, ChunkIngestBridge.OP_LEGACY_1710_SPLIT, 0,
            legFlags, -1, 2, 3, -4, 0, 0, 300,
            fx.legacyExpected, countNonZero(fx.legacyExpected),
            fx.skyLight, 0, fx.blockLight, 0, fx.biomes);

        if (!fx.javaAcceptedLegacyMsbWrite) {
            fail("C1 LEGACY_1710_SPLIT HAS_MSB write mismatch (offset 0x06..0x07 flags=0x0008): "
                + "Java ChunkIngestBridge.writeSection threw '" + fx.javaLegacyMsbWriteError
                + "'; Blood ingest.blood requires bit 3 (0x0008) for 2048 B MSB array");
        } else {
            passed++;
        }

        byte[] probes = Files.readAllBytes(ioDir.resolve("c1_legacy_probes.bin"));
        reportLegacyProbe("B (bpe=0, pal=0, longCount=0)", false, fx.legacyProbeBWritten, fx.legacyProbeBBytes,
            fx.legacyProbeBError, probes, 0);
        reportLegacyProbe("C (bpe=0, pal=0, longCount=768)", true, fx.legacyProbeCWritten, fx.legacyProbeCBytes,
            fx.legacyProbeCError, probes, 10);
        reportLegacyProbe("D (bpe=12, pal=0, longCount=768)", true, fx.legacyProbeDWritten, fx.legacyProbeDBytes,
            fx.legacyProbeDError, probes, 20);

        OffHeapRegion legReadRing = ChunkIngestBridge.allocateRing(backend, 16384L);
        legReadRing.putBytes(ChunkIngestBridge.RING_HEADER_BYTES, legBloodRec, 0, legBloodRec.length);
        legReadRing.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, legBloodRec.length);
        try {
            boolean ok = ChunkIngestBridge.readSection(legReadRing, rec);
            check(ok && rec.opMode == ChunkIngestBridge.OP_LEGACY_1710_SPLIT
                && rec.flags == legFlags && rec.totalBytes == legBloodRec.length,
                "C1 Java reads Blood LEGACY_1710_SPLIT + HAS_MSB");
        } catch (IllegalStateException e) {
            fail("C1 LEGACY_1710_SPLIT + HAS_MSB read mismatch (offset 0x00..0x03 total_bytes="
                + legBloodRec.length + ", 0x06..0x07 flags=0x" + Integer.toHexString(legFlags)
                + "): Java ChunkIngestBridge.readSection threw '" + e.getMessage()
                + "'; Blood emitted valid " + legBloodRec.length + " B record (Java computeRecordBytes(0,0,flags)="
                + ChunkIngestBridge.computeRecordBytes(0, 0, legFlags) + ")");
        }

        // Verify wide u32 Java -> Blood (ingest_decode_into_u32 + PaddedSection StateIdOverflow).
        int[] uni67088 = new int[SECTION_VOL];
        Arrays.fill(uni67088, 67088);
        verifyDecodedU32("C1 u32 rec 0 UNIFORM_U32", Files.readAllBytes(ioDir.resolve("c1_u32_dec_0.bin")),
            ChunkIngestBridge.OP_UNIFORM_U32, 0, 501, uni67088, null, 12, null, 5, sentinelBiomes);
        verifyDecodedU32("C1 u32 rec 1 INDIRECT_U32", Files.readAllBytes(ioDir.resolve("c1_u32_dec_1.bin")),
            ChunkIngestBridge.OP_INDIRECT_PALETTED_U32, 4, 502, fx.indirectU32Expected, fx.skyLight, 0, fx.blockLight, 0, fx.biomes);
        verifyDecodedU32("C1 u32 rec 2 DIRECT bpe=17", Files.readAllBytes(ioDir.resolve("c1_u32_dec_2.bin")),
            ChunkIngestBridge.OP_DIRECT_GLOBAL, 17, 503, fx.direct17Expected, null, 7, null, 1, sentinelBiomes);
        verifyDecodedU32("C1 u32 rec 3 DIRECT bpe=18", Files.readAllBytes(ioDir.resolve("c1_u32_dec_3.bin")),
            ChunkIngestBridge.OP_DIRECT_GLOBAL, 18, 504, fx.direct18Expected, null, 15, null, 0, fx.biomes);
        verifyDecodedU32("C1 u32 rec 4 DIRECT bpe=32", Files.readAllBytes(ioDir.resolve("c1_u32_dec_4.bin")),
            ChunkIngestBridge.OP_DIRECT_GLOBAL, 32, 505, fx.direct32Expected, fx.skyLight, 0, fx.blockLight, 0, fx.biomes);

        // Verify wide u32 Blood -> Java (UNIFORM_U32 + INDIRECT_PALETTED_U32).
        byte[] u32BloodRingBytes = Files.readAllBytes(ioDir.resolve("c1_u32_blood_ring.bin"));
        OffHeapRegion u32FromBlood = backend.allocAligned(u32BloodRingBytes.length, HostAbi.ALIGNMENT);
        u32FromBlood.putBytes(0L, u32BloodRingBytes, 0, u32BloodRingBytes.length);
        int[] jStates = new int[SECTION_VOL];
        check(ChunkIngestBridge.readSection(u32FromBlood, rec), "C1 Java reads Blood UNIFORM_U32");
        checkEq(ChunkIngestBridge.OP_UNIFORM_U32, rec.opMode, "C1 Blood UNIFORM_U32 op");
        checkEq(131072, rec.paletteU32[0], "C1 Blood UNIFORM_U32 state");
        checkEq(SECTION_VOL, ChunkIngestBridge.unpackStatesU32(rec, jStates), "C1 Blood UNIFORM_U32 nonAir");
        check(ChunkIngestBridge.readSection(u32FromBlood, rec), "C1 Java reads Blood INDIRECT_PALETTED_U32");
        checkEq(ChunkIngestBridge.OP_INDIRECT_PALETTED_U32, rec.opMode, "C1 Blood INDIRECT_U32 op");
        checkEq(2, ChunkIngestBridge.unpackStatesU32(rec, jStates), "C1 Blood INDIRECT_U32 nonAir");
        checkEq(0, jStates[0], "C1 Blood INDIRECT_U32 v0");
        checkEq(65536, jStates[1], "C1 Blood INDIRECT_U32 v1");
        checkEq(70000, jStates[2], "C1 Blood INDIRECT_U32 v2");
        check(!ChunkIngestBridge.readSection(u32FromBlood, rec), "C1 Blood u32 ring empty after 2 pops");
    }

    private static void verifyDecodedU32(
            String label, byte[] raw, int wantOp, int wantBpe, int wantGen,
            int[] wantStates, byte[] wantSky, int wantSkyFill, byte[] wantBlk, int wantBlkFill,
            int[] wantBiomes) {
        int expectedLen = 4 + 32 + SECTION_VOL * 4 + 2048 + 2048 + 64 * 4;
        if (raw.length != expectedLen) {
            fail(label + ": unexpected dump size " + raw.length + " (want " + expectedLen + ")");
            return;
        }
        checkEq(0, raw[0] & 0xFF, label + " status");
        checkEq(0, raw[1] & 0xFF, label + " err");
        checkEq(14, raw[2] & 0xFF, label + " padded returns StateIdOverflow(14)");
        checkEq(1, raw[3] & 0xFF, label + " padded left unmutated");
        checkEq(wantOp, raw[4 + 4] & 0xFF, label + " op_mode");
        checkEq(wantBpe, raw[4 + 5] & 0xFF, label + " bpe");
        checkEq(wantGen, le32(raw, 4 + 28), label + " generation");
        int off = 36;
        boolean statesOk = true;
        for (int i = 0; i < SECTION_VOL; i++) {
            int got = le32(raw, off + i * 4);
            if (got != wantStates[i]) {
                fail(label + " state[" + i + "]: got " + Integer.toUnsignedString(got)
                    + " want " + Integer.toUnsignedString(wantStates[i]));
                statesOk = false;
                break;
            }
        }
        if (statesOk) {
            passed++;
        }
        off += SECTION_VOL * 4;
        byte[] expSky = wantSky != null ? wantSky : filledBytes(2048, (byte) ((wantSkyFill << 4) | wantSkyFill));
        byte[] expBlk = wantBlk != null ? wantBlk : filledBytes(2048, (byte) ((wantBlkFill << 4) | wantBlkFill));
        checkBytesEq(label + " sky_light", Arrays.copyOfRange(raw, off, off + 2048), expSky);
        off += 2048;
        checkBytesEq(label + " block_light", Arrays.copyOfRange(raw, off, off + 2048), expBlk);
        off += 2048;
        boolean bioOk = true;
        for (int i = 0; i < 64; i++) {
            int got = le32(raw, off + i * 4);
            if (got != wantBiomes[i]) {
                fail(label + " biome[" + i + "]: got " + got + " want " + wantBiomes[i]);
                bioOk = false;
                break;
            }
        }
        if (bioOk) {
            passed++;
        }
    }

    private static byte[] filledBytes(int len, byte v) {
        byte[] b = new byte[len];
        Arrays.fill(b, v);
        return b;
    }

    private static void reportLegacyProbe(String label, boolean expectReject, boolean written,
            byte[] raw, String javaErr, byte[] probes, int off) {
        if (!written) {
            if (expectReject) {
                passed++;
            } else {
                fail("C1 LEGACY_1710_SPLIT probe " + label + ": Java threw '" + javaErr + "'");
            }
            return;
        }
        int ok = probes[off] & 0xFF;
        int errCode = probes[off + 1] & 0xFF;
        long bloodExp = le64(probes, off + 2);
        if (ok == 1) {
            passed++;
            return;
        }
        int jTotal = raw.length >= 4 ? le32(raw, 0) : -1;
        int jBpe = raw.length >= 6 ? (raw[5] & 0xFF) : -1;
        int jPal = raw.length >= 26 ? le16u(raw, 24) : -1;
        int jLongs = raw.length >= 28 ? le16u(raw, 26) : -1;
        String errName = (errCode >= 0 && errCode < INGEST_ERR_NAMES.length)
            ? INGEST_ERR_NAMES[errCode] : ("code=" + errCode);
        fail("C1 LEGACY_1710_SPLIT probe " + label + ": Blood ingest_parse_header rejected with "
            + errName + " (Java header: 0x00 total_bytes=" + jTotal + ", 0x05 bpe=" + jBpe
            + ", 0x18 palette_len=" + jPal + ", 0x1A long_count=" + jLongs
            + "; Blood canonical: 0x00 total_bytes=" + bloodExp + ", 0x05 bpe=0, 0x18 palette_len=0, 0x1A long_count=0)");
    }

    private static void checkWrapEntry(String label, byte[] buf, int off, int wantKind, int wantWrapped,
            long wantRecOff, long wantRecLen, long wantNextTail, int wantNonAir, int wantSampleState) {
        checkEq(wantKind, buf[off] & 0xFF, label + " peek_kind");
        checkEq(wantWrapped, buf[off + 1] & 0xFF, label + " wrapped");
        checkEq(wantRecOff, le64(buf, off + 2), label + " record_offset");
        checkEq(wantRecLen, le64(buf, off + 10), label + " record_len");
        checkEq(wantNextTail, le64(buf, off + 18), label + " next_tail");
        checkEq(wantNonAir, le16u(buf, off + 58), label + " non_air_count");
        checkEq(wantSampleState, le16u(buf, off + 60), label + " sample_state");
    }

    private static void verifyDecodedSection(
            String label, byte[] raw,
            int totalBytes, int opMode, int bpe, int flags,
            int dim, int sx, int sy, int sz, int palLen, int longCount, int gen,
            int[] wantStates4096, int wantNonAir,
            byte[] wantSkyNibbles, int wantSkyFill,
            byte[] wantBlkNibbles, int wantBlkFill,
            int[] wantBiomes64) {
        int expectedLen = 2 + 32 + 2 + PADDED_VOL * 2 + PADDED_VOL + PADDED_VOL + 64 * 4;
        if (raw.length != expectedLen) {
            fail(label + ": unexpected dump size " + raw.length + " (want " + expectedLen + ")");
            return;
        }
        int status = raw[0] & 0xFF;
        int err = raw[1] & 0xFF;
        if (status != 0) {
            String errName = (err >= 0 && err < INGEST_ERR_NAMES.length) ? INGEST_ERR_NAMES[err] : ("code=" + err);
            fail(label + ": Blood decode status=" + status + " err=" + errName);
            return;
        }
        byte[] wantHdr = new byte[32];
        putU32Le(wantHdr, 0, totalBytes);
        wantHdr[4] = (byte) opMode;
        wantHdr[5] = (byte) bpe;
        putU16Le(wantHdr, 6, flags);
        putU32Le(wantHdr, 8, dim);
        putU32Le(wantHdr, 12, sx);
        putU32Le(wantHdr, 16, sy);
        putU32Le(wantHdr, 20, sz);
        putU16Le(wantHdr, 24, palLen);
        putU16Le(wantHdr, 26, longCount);
        putU32Le(wantHdr, 28, gen);
        byte[] gotHdr = Arrays.copyOfRange(raw, 2, 34);
        checkBytesEq(label + " 32 B header", gotHdr, wantHdr);

        int gotNonAir = le16u(raw, 34);
        checkEq(wantNonAir, gotNonAir, label + " non_air_count");

        int statesOff = 36;
        int skyOff = statesOff + PADDED_VOL * 2;
        int blkOff = skyOff + PADDED_VOL;
        int bioOff = blkOff + PADDED_VOL;

        byte[] wantStatesBytes = new byte[PADDED_VOL * 2];
        byte[] wantSkyBytes = new byte[PADDED_VOL];
        byte[] wantBlkBytes = new byte[PADDED_VOL];
        for (int py = 0; py < PADDED_SIZE; py++) {
            for (int pz = 0; pz < PADDED_SIZE; pz++) {
                for (int px = 0; px < PADDED_SIZE; px++) {
                    int pi = (py * PADDED_SIZE + pz) * PADDED_SIZE + px;
                    boolean interior = px >= 1 && px <= SECTION_SIZE
                        && py >= 1 && py <= SECTION_SIZE
                        && pz >= 1 && pz <= SECTION_SIZE;
                    if (!interior) {
                        putU16Le(wantStatesBytes, pi * 2, HALO_STATE);
                        wantSkyBytes[pi] = (byte) HALO_SKY;
                        wantBlkBytes[pi] = (byte) HALO_BLOCK;
                    } else {
                        int si = ((py - 1) << 8) | ((pz - 1) << 4) | (px - 1);
                        putU16Le(wantStatesBytes, pi * 2, wantStates4096[si]);
                        wantSkyBytes[pi] = (byte) (wantSkyNibbles != null
                            ? ((wantSkyNibbles[si >>> 1] >>> ((si & 1) << 2)) & 0x0F)
                            : wantSkyFill);
                        wantBlkBytes[pi] = (byte) (wantBlkNibbles != null
                            ? ((wantBlkNibbles[si >>> 1] >>> ((si & 1) << 2)) & 0x0F)
                            : wantBlkFill);
                    }
                }
            }
        }
        checkBytesEq(label + " PaddedSection.states (11664 B)",
            Arrays.copyOfRange(raw, statesOff, statesOff + PADDED_VOL * 2), wantStatesBytes);
        checkBytesEq(label + " PaddedSection.sky_light (5832 B)",
            Arrays.copyOfRange(raw, skyOff, skyOff + PADDED_VOL), wantSkyBytes);
        checkBytesEq(label + " PaddedSection.block_light (5832 B)",
            Arrays.copyOfRange(raw, blkOff, blkOff + PADDED_VOL), wantBlkBytes);

        byte[] wantBioBytes = new byte[64 * 4];
        for (int i = 0; i < 64; i++) {
            putU32Le(wantBioBytes, i * 4, wantBiomes64[i]);
        }
        checkBytesEq(label + " biomes (256 B)",
            Arrays.copyOfRange(raw, bioOff, bioOff + 256), wantBioBytes);
    }

    // -------------------------------------------------------------------------
    // Contract 2: PortMirrorContainer <-> packages/engine/world_mirror/ports.blood
    // -------------------------------------------------------------------------

    private static void verifyContract2PortMirror(Path ioDir, Fixtures fx) throws IOException {
        System.out.println("[C2] PortMirrorContainer <-> world_mirror/ports.blood");
        byte[] meta = Files.readAllBytes(ioDir.resolve("c2_meta.bin"));
        checkEq(le64(meta, 0), PortMirrorContainer.PORT_SLOT_LE_BYTES, "C2 PORT_SLOT_LE_BYTES");
        checkEq(meta[8] & 0xFF, PortMirrorContainer.PORT_KIND_ITEM, "C2 PORT_KIND_ITEM");
        checkEq(meta[9] & 0xFF, PortMirrorContainer.PORT_KIND_FLUID, "C2 PORT_KIND_FLUID");
        checkEq(meta[10] & 0xFF, PortMirrorContainer.PORT_KIND_ENERGY, "C2 PORT_KIND_ENERGY");
        checkEq(meta[11] & 0xFF, PortMirrorContainer.PORT_DIR_NONE, "C2 PORT_DIR_NONE");
        checkEq(meta[12] & 0xFF, PortMirrorContainer.PORT_DIR_INSERT, "C2 PORT_DIR_INSERT");
        checkEq(meta[13] & 0xFF, PortMirrorContainer.PORT_DIR_EXTRACT, "C2 PORT_DIR_EXTRACT");
        checkEq(meta[14] & 0xFF, PortMirrorContainer.PORT_DIR_BOTH, "C2 PORT_DIR_BOTH");
        checkEq(le32(meta, 15), PortMirrorContainer.PORT_SLOT_FILTERED, "C2 PORT_SLOT_FILTERED");
        checkEq(le32(meta, 19), PortMirrorContainer.PORT_SLOT_LOCKED, "C2 PORT_SLOT_LOCKED");
        checkEq(le64(meta, 23), PlayerInvSync.MAX_PLAYERS, "C2 MAX_PLAYERS");
        checkEq(le64(meta, 31), PlayerInvSync.DEFAULT_PLAYER_CAP, "C2 DEFAULT_PLAYER_CAP");
        checkEq(le32(meta, 39), PortMirrorContainer.PORT_SLOT_HOST_FILTERED, "C2 PORT_SLOT_HOST_FILTERED");
        checkEq(le32(meta, 43), PortMirrorContainer.PORT_SLOT_RECHECK_INSERT, "C2 PORT_SLOT_RECHECK_INSERT");
        checkEq(le32(meta, 47), PortMirrorContainer.PORT_SLOT_FILTER_KEY_SHIFT, "C2 PORT_SLOT_FILTER_KEY_SHIFT");
        checkEqHex32(le32(meta, 51), PortMirrorContainer.PORT_SLOT_FILTER_KEY_MASK, "C2 PORT_SLOT_FILTER_KEY_MASK");
        checkEqHex32(le32(meta, 55), PortMirrorContainer.PORT_FILTER_RECORD_MAGIC, "C2 PORT_FILTER_RECORD_MAGIC");
        checkEq(le64(meta, 59), PortMirrorContainer.PORT_FILTER_RECORD_BYTES, "C2 PORT_FILTER_RECORD_BYTES");
        checkEq(meta[67] & 0xFF, PortMirrorContainer.PORT_FILTER_OP_SET, "C2 PORT_FILTER_OP_SET");
        checkEq(meta[68] & 0xFF, PortMirrorContainer.PORT_FILTER_OP_CLEAR_ALL, "C2 PORT_FILTER_OP_CLEAR_ALL");
        checkEq(meta[69] & 0xFF, PortMirrorContainer.PORT_FILTER_OP_INVALIDATE, "C2 PORT_FILTER_OP_INVALIDATE");
        checkEq(meta[70] & 0xFF, PortMirrorContainer.PORT_FILTER_ALLOW_INSERT, "C2 PORT_FILTER_ALLOW_INSERT");
        checkEq(meta[71] & 0xFF, PortMirrorContainer.PORT_FILTER_ALLOW_MERGE, "C2 PORT_FILTER_ALLOW_MERGE");
        checkEq(meta[72] & 0xFF, PortMirrorContainer.PORT_FILTER_ALLOW_EXTRACT, "C2 PORT_FILTER_ALLOW_EXTRACT");
        checkEq(le64(meta, 73), ChunkIngestQueue.DEFAULT_MAX_MIRROR_SECTIONS, "C2 MAX_SECTIONS");
        checkEq(le64(meta, 81), ChunkIngestQueue.DEFAULT_SERVER_MAX_MIRROR_SECTIONS, "C2 DEFAULT_SERVER_MAX_SECTIONS");
        checkEq(le64(meta, 89), ChunkIngestQueue.MIN_CONFIGURABLE_MIRROR_SECTIONS, "C2 MIN_CONFIGURABLE_SECTIONS");
        checkEq(le64(meta, 97), ChunkIngestQueue.MAX_CONFIGURABLE_MIRROR_SECTIONS, "C2 MAX_CONFIGURABLE_SECTIONS");
        byte[] mpfBlood = Files.readAllBytes(ioDir.resolve("c2_mpf1_blood.bin"));
        byte[] mpfJava = new byte[PortMirrorContainer.PORT_FILTER_RECORD_BYTES * 3];
        check(PortMirrorContainer.encodeFilterRecord(new PortMirrorContainer.FilterRecord(
            PortMirrorContainer.PORT_FILTER_OP_SET, PortMirrorContainer.FACE_NORTH, 4, 3,
            PortMirrorContainer.PORT_FILTER_ALLOW_INSERT | PortMirrorContainer.PORT_FILTER_ALLOW_MERGE
                | PortMirrorContainer.PORT_FILTER_ALLOW_EXTRACT,
            64, 0x0123_4567_89AB_CDEFL, 0x8000_0042, 7), mpfJava, 0), "C2 MPF1 SET java");
        check(PortMirrorContainer.encodeFilterRecord(new PortMirrorContainer.FilterRecord(
            PortMirrorContainer.PORT_FILTER_OP_INVALIDATE, PortMirrorContainer.FACE_NONE, 6,
            PortMirrorContainer.PORT_FILTER_SLOT_ALL, 0, 0, 0xFEDC_BA98_7654_3210L, 5, 9), mpfJava, 32), "C2 MPF1 INV java");
        check(PortMirrorContainer.encodeFilterRecord(new PortMirrorContainer.FilterRecord(
            PortMirrorContainer.PORT_FILTER_OP_CLEAR_ALL, PortMirrorContainer.FACE_NONE, 0,
            PortMirrorContainer.PORT_FILTER_SLOT_ALL, 0, 0, 0L, 0, 11), mpfJava, 64), "C2 MPF1 CLR java");
        checkBytesEq("C2 3 x MPF1 (96 B) Blood vs Java encode", mpfBlood, mpfJava);

        byte[] bloodSlots = Files.readAllBytes(ioDir.resolve("c2_slots_blood.bin"));
        byte[] rtSlots = Files.readAllBytes(ioDir.resolve("c2_slots_rt.bin"));
        checkBytesEq("C2 4 x PortSlotDesc (160 B) Blood vs Java encode", bloodSlots, fx.slotsJavaBytes);
        checkBytesEq("C2 4 x PortSlotDesc (160 B) Blood round-trip of Java bytes", rtSlots, fx.slotsJavaBytes);

        // Decode each Blood-encoded slot with Java and verify every field (including meta_id).
        for (int i = 0; i < fx.slots.length; i++) {
            PortMirrorContainer.Slot dec = PortMirrorContainer.Slot.decodeLe(
                bloodSlots, i * PortMirrorContainer.PORT_SLOT_LE_BYTES);
            PortMirrorContainer.Slot exp = fx.slots[i];
            checkEq(exp.slotIndex, dec.slotIndex, "C2 slot " + i + " slotIndex");
            checkEq(exp.kind, dec.kind, "C2 slot " + i + " kind");
            checkEq(exp.access, dec.access, "C2 slot " + i + " access");
            checkEqHex32(exp.flags, dec.flags, "C2 slot " + i + " flags");
            checkEqHex64(exp.resourceHash, dec.resourceHash, "C2 slot " + i + " resourceHash");
            checkEqHex64(exp.amount, dec.amount, "C2 slot " + i + " amount");
            checkEqHex64(exp.capacity, dec.capacity, "C2 slot " + i + " capacity");
            checkEqHex32(exp.metaId, dec.metaId, "C2 slot " + i + " metaId");
            checkEqHex32(exp.generation, dec.generation, "C2 slot " + i + " generation");
        }

        // Negative amount/capacity clamping parity.
        PortMirrorContainer.Slot negJava = PortMirrorContainer.Slot.decodeLe(fx.negSlotIn, 0);
        byte[] negJavaRe = new byte[PortMirrorContainer.PORT_SLOT_LE_BYTES];
        check(negJava.encodeLe(negJavaRe, 0), "C2 java re-encode clamped slot");
        byte[] negBloodRe = Files.readAllBytes(ioDir.resolve("c2_neg_rt.bin"));
        checkBytesEq("C2 clamped negative amount/capacity (40 B)", negBloodRe, negJavaRe);

        // Non-zero offset guard check.
        byte[] guarded = new byte[17 + 40 + 13];
        Arrays.fill(guarded, (byte) 0xA5);
        check(fx.slots[1].encodeLe(guarded, 17), "C2 encodeLe at offset 17");
        checkBytesEq("C2 offset 17 payload", Arrays.copyOfRange(bloodSlots, 40, 80),
            Arrays.copyOfRange(guarded, 17, 57));
        check((guarded[16] & 0xFF) == 0xA5 && (guarded[57] & 0xFF) == 0xA5, "C2 guard bytes intact");
    }

    // -------------------------------------------------------------------------
    // Contract 3: Msh2ShapeReader <-> packages/game/content Msh2Builder
    // -------------------------------------------------------------------------

    private static void verifyContract3Msh2(Path ioDir) throws IOException {
        System.out.println("[C3] Msh2ShapeReader <-> content Msh2Builder");
        byte[] msh2 = Files.readAllBytes(ioDir.resolve("c3_msh2.bin"));
        check(Msh2ShapeReader.verify(msh2), "C3 Msh2ShapeReader.verify(standalone)");
        Msh2ShapeReader reader = Msh2ShapeReader.parse(msh2);
        // 6*3 (block 7) + 3 (block 1 state 0) + 2 (block 1 default) + 1 (block 1 state 2 empty) + 1 (block 0xFFFFFFFF) = 25
        checkEq(25L, reader.entryCount(), "C3 entryCount");
        // 6*(15+2+3)=120 + (2+1+1)=4 + (1+1)=2 + 0 + 1 = 127
        checkEq(127L, reader.boxCount(), "C3 boxCount");

        for (int dir = 0; dir < 6; dir++) {
            Msh2ShapeReader.QuarterBox[] outBoxes = reader.lookupQuarterBoxes(7, dir, Msh2ShapeReader.OUTLINE);
            checkRotatedMatch("C3 blk=7 dir=" + dir + " OUTLINE", outBoxes,
                CONNECTOR_NORTH, Msh2ShapeReader.FACE_NORTH, dir);
            double[][] outDbl = reader.lookup(7, dir, Msh2ShapeReader.OUTLINE);
            checkDoubleBoxesExact("C3 blk=7 dir=" + dir + " OUTLINE double", outBoxes, outDbl);

            Msh2ShapeReader.QuarterBox[] colBoxes = reader.lookupQuarterBoxes(7, dir, Msh2ShapeReader.COLLISION);
            checkRotatedMatch("C3 blk=7 dir=" + dir + " COLLISION", colBoxes,
                COL_BASE_EAST, Msh2ShapeReader.FACE_EAST, dir);

            Msh2ShapeReader.QuarterBox[] rayBoxes = reader.lookupQuarterBoxes(7, dir, Msh2ShapeReader.RAYCAST);
            checkRotatedMatch("C3 blk=7 dir=" + dir + " RAYCAST", rayBoxes,
                RAY_BASE_NORTH, Msh2ShapeReader.FACE_NORTH, dir);
        }

        // Per-channel separation, default fallback, explicit empty override, no cross-channel bleed.
        Msh2ShapeReader.QuarterBox[] b1s0o = reader.lookupQuarterBoxes(1, 0, Msh2ShapeReader.OUTLINE);
        check(b1s0o != null && b1s0o.length == 2
            && b1s0o[0].equals(Msh2ShapeReader.QuarterBox.of(0, 0, 0, 32, 64, 64))
            && b1s0o[1].equals(Msh2ShapeReader.QuarterBox.of(32, 0, 0, 64, 32, 64)),
            "C3 blk=1 state=0 OUTLINE");
        Msh2ShapeReader.QuarterBox[] b1s0c = reader.lookupQuarterBoxes(1, 0, Msh2ShapeReader.COLLISION);
        check(b1s0c != null && b1s0c.length == 1
            && b1s0c[0].equals(Msh2ShapeReader.QuarterBox.of(4, 0, 4, 60, 32, 60)),
            "C3 blk=1 state=0 COLLISION");
        Msh2ShapeReader.QuarterBox[] b1s0r = reader.lookupQuarterBoxes(1, 0, Msh2ShapeReader.RAYCAST);
        check(b1s0r != null && b1s0r.length == 1
            && b1s0r[0].equals(Msh2ShapeReader.QuarterBox.of(-4, -4, -4, 68, 68, 68)),
            "C3 blk=1 state=0 RAYCAST");

        Msh2ShapeReader.QuarterBox[] fbO = reader.lookupQuarterBoxes(1, 42, Msh2ShapeReader.OUTLINE);
        check(fbO != null && fbO.length == 1 && fbO[0].equals(Msh2ShapeReader.QuarterBox.FULL_CUBE),
            "C3 blk=1 state=42 OUTLINE falls back to default full cube");
        Msh2ShapeReader.QuarterBox[] fbC = reader.lookupQuarterBoxes(1, 42, Msh2ShapeReader.COLLISION);
        check(fbC != null && fbC.length == 1
            && fbC[0].equals(Msh2ShapeReader.QuarterBox.fromPixels((short) 0, (short) 0, (short) 0,
                (short) 16, (short) 8, (short) 16)),
            "C3 blk=1 state=42 COLLISION falls back to default slab");
        check(!reader.hasShape(1, 42, Msh2ShapeReader.RAYCAST)
            && reader.lookupQuarterBoxes(1, 42, Msh2ShapeReader.RAYCAST) == null,
            "C3 blk=1 state=42 RAYCAST has no cross-channel fallback");

        Msh2ShapeReader.QuarterBox[] emptyC = reader.lookupQuarterBoxes(1, 2, Msh2ShapeReader.COLLISION);
        check(emptyC != null && emptyC.length == 0,
            "C3 blk=1 state=2 COLLISION explicit empty shape overrides default");

        // Unsigned u32 block_idx = 0xFFFFFFFF and state_key = 63.
        Msh2ShapeReader.QuarterBox[] hi = reader.lookupQuarterBoxes(0xFFFFFFFF, 63, Msh2ShapeReader.RAYCAST);
        check(hi != null && hi.length == 1
            && hi[0].equals(Msh2ShapeReader.QuarterBox.of(10, 20, 30, 40, 50, 60)),
            "C3 blk=0xFFFFFFFF state=63 RAYCAST");

        byte[] tampered = msh2.clone();
        tampered[msh2.length / 2] ^= 0x01;
        check(!Msh2ShapeReader.verify(tampered), "C3 tampered MSH2 rejected");

        // A pack author can compute a correct checksum over a broken table, so structure is checked separately.
        check(Msh2ShapeReader.verify(withMsh2Crc(msh2.clone())), "C3 resealed MSH2 is still valid");
        byte[] duplicateKey = msh2.clone();
        System.arraycopy(msh2, 16, duplicateKey, 32, 8);
        check(!Msh2ShapeReader.verify(withMsh2Crc(duplicateKey)), "C3 two entries for one block, state and channel rejected");
        int firstBox = 16 + reader.entryCount() * 16;
        for (int axis = 0; axis < 3; axis++) {
            byte[] inverted = msh2.clone();
            putU16Le(inverted, firstBox + axis * 2, 100);
            putU16Le(inverted, firstBox + 6 + axis * 2, 99);
            check(!Msh2ShapeReader.verify(withMsh2Crc(inverted)), "C3 box with min > max rejected on axis " + axis);
        }

        // Full 6x6 rotation matrix parity (36 * 12 = 432 B).
        byte[] rotBlood = Files.readAllBytes(ioDir.resolve("c3_rot_matrix.bin"));
        byte[] rotJava = new byte[36 * 12];
        int rp = 0;
        for (int from = 0; from < 6; from++) {
            for (int to = 0; to < 6; to++) {
                Msh2ShapeReader.QuarterBox qb = Msh2ShapeReader.rotateFacing(ASYM_BOX, from, to);
                putU16Le(rotJava, rp, qb.minX & 0xFFFF); rp += 2;
                putU16Le(rotJava, rp, qb.minY & 0xFFFF); rp += 2;
                putU16Le(rotJava, rp, qb.minZ & 0xFFFF); rp += 2;
                putU16Le(rotJava, rp, qb.maxX & 0xFFFF); rp += 2;
                putU16Le(rotJava, rp, qb.maxY & 0xFFFF); rp += 2;
                putU16Le(rotJava, rp, qb.maxZ & 0xFFFF); rp += 2;
            }
        }
        checkBytesEq("C3 6x6 QuarterBox.rotateFacing matrix (432 B)", rotBlood, rotJava);

        // Embedded MSH2 inside MCNT.
        byte[] mcnt = Files.readAllBytes(ioDir.resolve("c3_mcnt.bin"));
        Msh2ShapeReader embedded = Msh2ShapeReader.parseFromMcnt(mcnt);
        check(embedded != null, "C3 Msh2ShapeReader.parseFromMcnt non-null");
        if (embedded != null) {
            checkEq(6L, embedded.entryCount(), "C3 embedded MSH2 entryCount");
            checkEq(90L, embedded.boxCount(), "C3 embedded MSH2 boxCount");
            for (int dir = 0; dir < 6; dir++) {
                checkRotatedMatch("C3 embedded blk=0 dir=" + dir,
                    embedded.lookupQuarterBoxes(0, dir, Msh2ShapeReader.OUTLINE),
                    CONNECTOR_NORTH, Msh2ShapeReader.FACE_NORTH, dir);
            }
        }
    }

    private static byte[] withMsh2Crc(byte[] msh2) {
        CRC32 crc = new CRC32();
        crc.update(msh2, 0, msh2.length - 4);
        putU32Le(msh2, msh2.length - 4, (int) crc.getValue());
        return msh2;
    }

    private static void checkRotatedMatch(String label, Msh2ShapeReader.QuarterBox[] got,
            int[][] base, int fromFace, int toFace) {
        if (got == null || got.length != base.length) {
            fail(label + ": expected " + base.length + " boxes, got " + (got == null ? "null" : got.length));
            return;
        }
        for (int i = 0; i < base.length; i++) {
            int[] b = base[i];
            Msh2ShapeReader.QuarterBox exp = Msh2ShapeReader.rotateFacing(
                Msh2ShapeReader.QuarterBox.of(b[0], b[1], b[2], b[3], b[4], b[5]), fromFace, toFace);
            if (!exp.equals(got[i])) {
                fail(label + " box[" + i + "]: Blood=" + got[i] + " Java=" + exp);
                return;
            }
        }
        passed++;
    }

    private static void checkDoubleBoxesExact(String label, Msh2ShapeReader.QuarterBox[] qbs, double[][] dbls) {
        if (qbs == null || dbls == null || qbs.length != dbls.length) {
            fail(label + ": length mismatch");
            return;
        }
        for (int i = 0; i < qbs.length; i++) {
            double[] d = dbls[i];
            Msh2ShapeReader.QuarterBox q = qbs[i];
            double[] exp = new double[] {
                q.minX / 64.0, q.minY / 64.0, q.minZ / 64.0,
                q.maxX / 64.0, q.maxY / 64.0, q.maxZ / 64.0
            };
            for (int c = 0; c < 6; c++) {
                if (Double.doubleToRawLongBits(d[c]) != Double.doubleToRawLongBits(exp[c])) {
                    fail(label + " box[" + i + "][" + c + "]: got=" + d[c] + " exp=" + exp[c]);
                    return;
                }
            }
        }
        passed++;
    }

    // -------------------------------------------------------------------------
    // Contract 4: ItemDef88 <-> packages/game/content ItemDef
    // -------------------------------------------------------------------------

    private static void verifyContract4ItemDef88(Path ioDir) throws IOException {
        System.out.println("[C4] ItemDef88 <-> content ItemDef (88 B)");
        byte[] meta = Files.readAllBytes(ioDir.resolve("c4_meta.bin"));
        int stride = le32(meta, 0);
        long bloodHashBlade = le64(meta, 4);
        long bloodHashApple = le64(meta, 12);
        checkEq(ItemDef88.STRIDE, stride, "C4 STRIDE_ITEM == 88");
        checkEqHex64(bloodHashBlade, Xxh64.hash("marrow_test:plasma_blade"), "C4 id_hash plasma_blade");
        checkEqHex64(bloodHashApple, Xxh64.hash("marrow_test:quantum_apple"), "C4 id_hash quantum_apple");
        checkEq(1L, meta[20] & 0xFF, "C4 Blood content.verify_digest(mcnt)");
        checkEq(1L, meta[21] & 0xFF, "C4 Blood content.find_item(mcnt)");
        checkEq(1L, meta[22] & 0xFF, "C4 Blood content.msh2_verify(standalone)");
        check(le32(meta, 23) > 0, "C4 Blood mcnt_msh2_slice non-empty");

        byte[] mcnt = Files.readAllBytes(ioDir.resolve("c3_mcnt.bin"));
        ItemDef88[] items = ItemDef88.decodeTableFromMcnt(mcnt);
        checkEq(2L, items.length, "C4 TBL_ITEM count");
        if (items.length != 2) {
            return;
        }
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        int tblOff = le32(mcnt, dirBase);

        Map<String, Integer> byId = new HashMap<String, Integer>();
        for (int i = 0; i < items.length; i++) {
            byId.put(items[i].id, Integer.valueOf(i));
        }
        Integer bladeIdx = byId.get("marrow_test:plasma_blade");
        Integer appleIdx = byId.get("marrow_test:quantum_apple");
        check(bladeIdx != null && appleIdx != null, "C4 both item IDs resolved from MCNT string pool");
        if (bladeIdx == null || appleIdx == null) {
            return;
        }

        ItemDef88 gotBlade = items[bladeIdx.intValue()];
        ItemDef88 expBlade = new ItemDef88(
            bladeIdx.intValue(), "marrow_test:plasma_blade", bloodHashBlade,
            gotBlade.nameOff, gotBlade.nameLen,
            1, 0x002A, 0x9ABCDEF0,
            ItemDef88.RARITY_EPIC, ItemDef88.ITEM_WEAPON, 7, ItemDef88.ARMOR_CHEST,
            12.75f, -2.375f, 9.125f, 6.5f, 3.25f, 0.875f,
            0x0407, 0, 1.625f,
            ItemDef88.ITEM_FIREPROOF | ItemDef88.ITEM_GLINT | ItemDef88.ITEM_STACKABLE_META,
            0x0123456789ABCDEFL,
            0x11223344, 0x55667788, 0x99AABBCC, 0);
        checkEq("marrow_test:plasma_blade".length(), gotBlade.nameLen, "C4 blade nameLen");
        check(expBlade.equals(gotBlade), "C4 blade all 88-byte fields equal");
        byte[] rawBlade = Arrays.copyOfRange(mcnt, tblOff + bladeIdx.intValue() * 88,
            tblOff + (bladeIdx.intValue() + 1) * 88);
        checkBytesEq("C4 blade raw 88 B Blood vs Java toBytes()", rawBlade, expBlade.toBytes());

        ItemDef88 gotApple = items[appleIdx.intValue()];
        ItemDef88 expApple = new ItemDef88(
            appleIdx.intValue(), "marrow_test:quantum_apple", bloodHashApple,
            gotApple.nameOff, gotApple.nameLen,
            0xCAFE, 0xBABE, 0,
            ItemDef88.RARITY_RARE, ItemDef88.ITEM_FOOD, 0xFF, ItemDef88.ARMOR_FEET,
            Float.intBitsToFloat(0x3F9E0419), Float.intBitsToFloat(0xC0490FDB),
            Float.intBitsToFloat(0x41C80000), Float.intBitsToFloat(0x00800000),
            Float.intBitsToFloat(0x3EAAAAAB), Float.intBitsToFloat(0x3DCCCCCD),
            0xFFFF, 0, Float.intBitsToFloat(0x402DF854),
            0xA55A0005,
            0xFEDCBA9876543210L,
            0xDEAD0001, 0xBEEF0002, 0xCAFE0003, 0);
        checkEq("marrow_test:quantum_apple".length(), gotApple.nameLen, "C4 apple nameLen");
        check(expApple.equals(gotApple), "C4 apple all 88-byte fields equal");
        byte[] rawApple = Arrays.copyOfRange(mcnt, tblOff + appleIdx.intValue() * 88,
            tblOff + (appleIdx.intValue() + 1) * 88);
        checkBytesEq("C4 apple raw 88 B Blood vs Java toBytes()", rawApple, expApple.toBytes());
        verifyMalformedItemTables(mcnt, dirBase, tblOff);

        // Cross-language MBLX v1 (legacy, no desc_key) and v2 (with desc_key) decode and flags_hi parity.
        checkEq(McntDefs.MBLX_FLAGS_MASK, le32(meta, 27), "C4 MBLX_FLAGS_MASK Blood == Java");
        checkEq(McntDefs.MBLX_FLAGS_HI_MASK, le32(meta, 31), "C4 MBLX_FLAGS_HI_MASK Blood == Java");
        byte[] mblxV1 = Files.readAllBytes(ioDir.resolve("c4_mblx_v1.bin"));
        int x1Off = le32(mblxV1, McntDefs.MCNT_MBLX_DIR_EXT_OFF);
        int x1Rec0 = x1Off + McntDefs.MBLX_HEADER_BYTES;
        checkEq(McntDefs.STRIDE_BLOCK_EXTRAS, le32(mblxV1, x1Off + 8), "C4 MBLX v1 stride == 48");
        checkEq(McntDefs.MBLX_VERSION, le32(mblxV1, x1Off + 12), "C4 MBLX v1 version == 1");
        checkEq(Float.floatToRawIntBits(0.75f), le32(mblxV1, x1Rec0 + 24), "C4 MBLX v1 bounce_other @ +24");
        checkEq(0L, le32(mblxV1, x1Rec0 + 28), "C4 MBLX v1 flags_hi @ +28 == 0");
        checkEqHex64(0x0102_0304_0506_0708L, le64(mblxV1, x1Rec0 + 32), "C4 MBLX v1 clone_item_hash @ +32");
        McntDefs.BlockDef[] b1 = McntDefs.decodeBlocksFromMcnt(mblxV1, 0);
        checkEq(1L, b1.length, "C4 MBLX v1 block count");
        check(b1[0].extras().hasFlag(McntDefs.MBLX_RANDOM_TICKS)
            && b1[0].extras().hasFlag(McntDefs.MBLX_DYNAMIC_SHAPE)
            && b1[0].extras().flagsHi() == 0
            && b1[0].extras().bounceOther() == 0.75f
            && b1[0].extras().cloneItemHash() == 0x0102_0304_0506_0708L
            && b1[0].extras().descKey().isEmpty(),
            "C4 MBLX v1 decodes flags, flagsHi == 0, and empty descKey");

        byte[] mblxV2 = Files.readAllBytes(ioDir.resolve("c4_mblx_v2.bin"));
        int x2Off = le32(mblxV2, McntDefs.MCNT_MBLX_DIR_EXT_OFF);
        int x2Rec0 = x2Off + McntDefs.MBLX_HEADER_BYTES;
        checkEq(McntDefs.STRIDE_BLOCK_EXTRAS_V2, le32(mblxV2, x2Off + 8), "C4 MBLX v2 stride == 56");
        checkEq(McntDefs.MBLX_VERSION_V2, le32(mblxV2, x2Off + 12), "C4 MBLX v2 version == 2");
        checkEq(0L, le32(mblxV2, x2Rec0 + 28), "C4 MBLX v2 rec 0 flags_hi @ +28 == 0");
        checkEq(0L, le32(mblxV2, x2Rec0 + McntDefs.STRIDE_BLOCK_EXTRAS_V2 + 28), "C4 MBLX v2 rec 1 flags_hi @ +28 == 0");
        McntDefs.BlockDef[] b2 = McntDefs.decodeBlocksFromMcnt(mblxV2, 0);
        checkEq(2L, b2.length, "C4 MBLX v2 block count");
        Map<String, McntDefs.BlockDef> b2ById = new HashMap<String, McntDefs.BlockDef>();
        for (McntDefs.BlockDef bd : b2) {
            b2ById.put(bd.id(), bd);
        }
        McntDefs.BlockDef glass = b2ById.get("enderio:clear_glass_a");
        McntDefs.BlockDef crop = b2ById.get("enderio:wild_crop");
        check(glass != null && !glass.extras().isNone()
            && glass.extras().flagsHi() == 0
            && "block.enderio.clear_glass".equals(glass.extras().descKey()),
            "C4 MBLX v2 clear_glass_a descKey and flagsHi == 0");
        check(crop != null && crop.extras().hasFlag(McntDefs.MBLX_RANDOM_TICKS)
            && crop.extras().flagsHi() == 0
            && "minecraft:dirt".equals(crop.extras().supportTag())
            && crop.extras().descKey().isEmpty(),
            "C4 MBLX v2 wild_crop supportTag, flagsHi == 0, and empty descKey");

        int unassignedHi = ~McntDefs.MBLX_FLAGS_HI_MASK;
        for (int probe : new int[] { 1, 1 << 31, unassignedHi }) {
            if ((probe & unassignedHi) == 0) continue;
            byte[] badV1 = mblxV1.clone();
            putU32Le(badV1, x1Rec0 + 28, probe);
            try {
                McntDefs.decodeBlocksFromMcnt(badV1, 0);
                fail("C4 MBLX v1 unassigned flags_hi 0x" + Integer.toHexString(probe) + " accepted");
            } catch (IllegalArgumentException expected) {
                passed++;
            }
            byte[] badV2 = mblxV2.clone();
            putU32Le(badV2, x2Rec0 + 28, probe);
            try {
                McntDefs.decodeBlocksFromMcnt(badV2, 0);
                fail("C4 MBLX v2 unassigned flags_hi 0x" + Integer.toHexString(probe) + " accepted");
            } catch (IllegalArgumentException expected) {
                passed++;
            }
        }

        // Cross-language MEXT/MVPR v1 (no hero gift, 48 B) and v2 (with hero gift, 56 B) decode.
        byte[] mvprV1 = Files.readAllBytes(ioDir.resolve("c4_mvpr_v1.bin"));
        McntExtDir.Parsed vp1 = McntExtDir.parse(mvprV1);
        McntExtDir.DirEntry ve1 = vp1.entries().get(Integer.valueOf(McntExtDir.MVPR_MAGIC));
        check(ve1 != null && ve1.version() == McntExtDir.MVPR_VERSION, "C4 MVPR v1 dir version == 1");
        if (ve1 != null) {
            checkEq(McntExtDir.STRIDE_VILLAGER_PROF, le32(mvprV1, ve1.offset() + 8), "C4 MVPR v1 stride == 48");
            checkEq(McntExtDir.MVPR_VERSION, le32(mvprV1, ve1.offset() + 12), "C4 MVPR v1 header version == 1");
        }
        checkEq(1L, vp1.villagerProfs().length, "C4 MVPR v1 count == 1");
        check("aa:engineer".equals(vp1.villagerProfs()[0].id())
            && vp1.villagerProfs()[0].heroGiftLootTable().isEmpty(),
            "C4 MVPR v1 decodes empty heroGiftLootTable");

        byte[] mvprV2 = Files.readAllBytes(ioDir.resolve("c4_mvpr_v2.bin"));
        McntExtDir.Parsed vp2 = McntExtDir.parse(mvprV2);
        McntExtDir.DirEntry ve2 = vp2.entries().get(Integer.valueOf(McntExtDir.MVPR_MAGIC));
        check(ve2 != null && ve2.version() == McntExtDir.MVPR_VERSION_V2, "C4 MVPR v2 dir version == 2");
        if (ve2 != null) {
            checkEq(McntExtDir.STRIDE_VILLAGER_PROF_V2, le32(mvprV2, ve2.offset() + 8), "C4 MVPR v2 stride == 56");
            checkEq(McntExtDir.MVPR_VERSION_V2, le32(mvprV2, ve2.offset() + 12), "C4 MVPR v2 header version == 2");
        }
        checkEq(2L, vp2.villagerProfs().length, "C4 MVPR v2 count == 2");
        Map<String, McntExtDir.VillagerProfDef> vpById = new HashMap<String, McntExtDir.VillagerProfDef>();
        for (McntExtDir.VillagerProfDef d : vp2.villagerProfs()) {
            vpById.put(d.id(), d);
        }
        McntExtDir.VillagerProfDef ind = vpById.get("modern_industrialization:industrialist");
        McntExtDir.VillagerProfDef eng = vpById.get("aa:engineer");
        check(ind != null
            && "modern_industrialization:forge_hammer".equals(ind.poiId())
            && "modern_industrialization:gameplay/hero_of_the_village/industrialist_gift".equals(ind.heroGiftLootTable()),
            "C4 MVPR v2 industrialist heroGiftLootTable");
        check(eng != null && eng.heroGiftLootTable().isEmpty(),
            "C4 MVPR v2 engineer empty heroGiftLootTable");

        // Cross-language MEXT/MBAP v1 (ungated, 24 B) and v2 (config-gated, 32 B) decode.
        byte[] mbapV1 = Files.readAllBytes(ioDir.resolve("c4_mbap_v1.bin"));
        McntExtDir.Parsed ap1 = McntExtDir.parse(mbapV1);
        McntExtDir.DirEntry ae1 = ap1.entries().get(Integer.valueOf(McntExtDir.MBAP_MAGIC));
        check(ae1 != null && ae1.version() == McntExtDir.MBAP_VERSION, "C4 MBAP v1 dir version == 1");
        if (ae1 != null) {
            checkEq(McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE, le32(mbapV1, ae1.offset() + 8), "C4 MBAP v1 stride == 24");
            checkEq(McntExtDir.MBAP_VERSION, le32(mbapV1, ae1.offset() + 12), "C4 MBAP v1 header version == 1");
        }
        checkEq(1L, ap1.blockAnimParticles().length, "C4 MBAP v1 count == 1");
        check(ap1.blockAnimParticles()[0].blockHash() == Xxh64.hash("dt:cherry_leaves")
            && ap1.blockAnimParticles()[0].cfgKey().isEmpty(),
            "C4 MBAP v1 decodes empty cfgKey");

        byte[] mbapV2 = Files.readAllBytes(ioDir.resolve("c4_mbap_v2.bin"));
        McntExtDir.Parsed ap2 = McntExtDir.parse(mbapV2);
        McntExtDir.DirEntry ae2 = ap2.entries().get(Integer.valueOf(McntExtDir.MBAP_MAGIC));
        check(ae2 != null && ae2.version() == McntExtDir.MBAP_VERSION_V2, "C4 MBAP v2 dir version == 2");
        if (ae2 != null) {
            checkEq(McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2, le32(mbapV2, ae2.offset() + 8), "C4 MBAP v2 stride == 32");
            checkEq(McntExtDir.MBAP_VERSION_V2, le32(mbapV2, ae2.offset() + 12), "C4 MBAP v2 header version == 2");
        }
        checkEq(4L, ap2.blockAnimParticles().length, "C4 MBAP v2 count == 4");
        Map<Long, McntExtDir.BlockAnimParticleDef> apByHash = new HashMap<Long, McntExtDir.BlockAnimParticleDef>();
        for (McntExtDir.BlockAnimParticleDef d : ap2.blockAnimParticles()) {
            apByHash.put(Long.valueOf(d.blockHash()), d);
        }
        McntExtDir.BlockAnimParticleDef apElv = apByHash.get(Long.valueOf(Xxh64.hash("quartzelv:elevator")));
        McntExtDir.BlockAnimParticleDef apPre = apByHash.get(Long.valueOf(Xxh64.hash("quartzelv:prefixed")));
        McntExtDir.BlockAnimParticleDef apSec = apByHash.get(Long.valueOf(Xxh64.hash("quartzelv:sectioned")));
        McntExtDir.BlockAnimParticleDef apOn = apByHash.get(Long.valueOf(Xxh64.hash("quartzelv:always_on")));
        check(apElv != null && "quartzelv.displayParticles".equals(apElv.cfgKey()) && apElv.chance() == 1.0f,
            "C4 MBAP v2 unprefixed cfgKey scoped to ns");
        check(apPre != null && "quartzelv.already".equals(apPre.cfgKey()),
            "C4 MBAP v2 already-prefixed cfgKey preserved");
        check(apSec != null && "quartzelv.client.sparkles".equals(apSec.cfgKey()),
            "C4 MBAP v2 section cfgKey scoped to ns");
        check(apOn != null && apOn.cfgKey().isEmpty(),
            "C4 MBAP v2 ungated sibling empty cfgKey");

        // Cross-language MBLB BLOCK_BASE_FALLING (19) and optional 24-bit RGB dust color parity.
        checkEq(McntDefs.BLOCK_BASE_FALLING, meta[35] & 0xFF, "C4 BLOCK_BASE_FALLING Blood == Java");
        checkEq(McntDefs.BLOCK_BASE_MAX, meta[36] & 0xFF, "C4 BLOCK_BASE_MAX Blood == Java");
        checkEq(McntDefs.BLOCK_BASE_FALLING_DUST_COLOR_SET, meta[37] & 0xFF,
            "C4 BLOCK_BASE_FALLING_DUST_COLOR_SET Blood == Java");
        checkEq(McntDefs.BLOCK_BASE_DUST_COLOR_MAX, le32(meta, 38), "C4 BLOCK_BASE_DUST_COLOR_MAX Blood == Java");
        byte[] mblbFall = Files.readAllBytes(ioDir.resolve("c4_mblb_falling.bin"));
        int fbOff = le32(mblbFall, McntDefs.MCNT_MBLB_DIR_EXT_OFF);
        checkEq(McntDefs.MBLB_MAGIC, le32(mblbFall, fbOff), "C4 MBLB magic");
        checkEq(4L, le32(mblbFall, fbOff + 4), "C4 MBLB falling count == 4");
        checkEq(McntDefs.STRIDE_BLOCK_BASE, le32(mblbFall, fbOff + 8), "C4 MBLB stride == 16");
        checkEq(McntDefs.MBLB_VERSION, le32(mblbFall, fbOff + 12), "C4 MBLB version == 1");
        McntDefs.BlockDef[] fbDefs = McntDefs.decodeBlocksFromMcnt(mblbFall, 0);
        Map<String, McntDefs.BlockDef> fbById = new HashMap<String, McntDefs.BlockDef>();
        for (McntDefs.BlockDef bd : fbDefs) {
            fbById.put(bd.id(), bd);
        }
        McntDefs.BlockDef fbDust = fbById.get("marrow_test:dust");
        McntDefs.BlockDef fbSilt = fbById.get("marrow_test:silt");
        McntDefs.BlockDef fbAsh = fbById.get("marrow_test:ash");
        McntDefs.BlockDef fbSign = fbById.get("marrow_test:sign");
        check(fbDust != null && fbDust.base().kind() == McntDefs.BLOCK_BASE_FALLING
            && fbDust.base().dustColorRgb() == -1 && fbDust.base().defaultTextColorId() == -1,
            "C4 MBLB falling default dustColorRgb == -1");
        check(fbSilt != null && fbSilt.base().kind() == McntDefs.BLOCK_BASE_FALLING
            && fbSilt.base().dustColorRgb() == 0xDBD3A0 && fbSilt.base().of().isEmpty(),
            "C4 MBLB falling explicit dustColorRgb == 0xDBD3A0");
        check(fbAsh != null && fbAsh.base().kind() == McntDefs.BLOCK_BASE_FALLING
            && fbAsh.base().dustColorRgb() == 0x000000,
            "C4 MBLB falling explicit black dustColorRgb == 0");
        check(fbSign != null && fbSign.base().kind() == McntDefs.BLOCK_BASE_STANDING_SIGN
            && fbSign.base().defaultTextColorId() == 1 && fbSign.base().dustColorRgb() == -1,
            "C4 MBLB sign dye 1 does not leak into dustColorRgb");
        byte[] badFall = mblbFall.clone();
        for (int i = 0; i < 4; i++) {
            int rec = fbOff + McntDefs.MBLB_HEADER_BYTES + i * McntDefs.STRIDE_BLOCK_BASE;
            if ((badFall[rec + 4] & 0xFF) == McntDefs.BLOCK_BASE_FALLING) {
                badFall[rec + 6] = (byte) McntDefs.BLOCK_BASE_FALLING_DUST_COLOR_SET;
                putU32Le(badFall, rec + 8, 0xFFDBD3A0);
                break;
            }
        }
        try {
            McntDefs.decodeBlocksFromMcnt(badFall, 0);
            fail("C4 MBLB falling out-of-range dust color accepted");
        } catch (IllegalArgumentException expected) {
            passed++;
        }
    }

    private static void verifyMalformedItemTables(byte[] mcnt, int dirBase, int tblOff) {
        byte[] totalPastEnd = mcnt.clone();
        putI64Le(totalPastEnd, 16, mcnt.length + 1L);
        checkItemTableRejected("C4 total length past the end of the blob", totalPastEnd);
        // The buffer is longer than the blob, as in a mapped pack, so reading one byte too far would go unnoticed.
        byte[] tablePastEnd = Arrays.copyOf(mcnt, mcnt.length + ItemDef88.STRIDE);
        putU32Le(tablePastEnd, dirBase, mcnt.length - 2 * ItemDef88.STRIDE + 1);
        checkItemTableRejected("C4 item table one byte past the end", tablePastEnd);

        // The first item's name is replaced; decoding must stay inside the string pool and refuse invalid UTF-8.
        int poolLen = le32(mcnt, 28);
        byte[] namePastPool = mcnt.clone();
        putU32Le(namePastPool, tblOff + 8, 1);
        putU32Le(namePastPool, tblOff + 12, poolLen);
        checkEq(0L, ItemDef88.decodeTableFromMcnt(namePastPool)[0].id.length(), "C4 name running past the string pool reads as empty");
        byte[] surrogateName = mcnt.clone();
        int nameAt = le32(mcnt, 24) + le32(mcnt, tblOff + 8);
        surrogateName[nameAt] = (byte) 0xED;
        surrogateName[nameAt + 1] = (byte) 0xA0;
        surrogateName[nameAt + 2] = (byte) 0x80;
        checkEq(0L, ItemDef88.decodeTableFromMcnt(surrogateName)[0].id.length(), "C4 name holding a UTF-16 surrogate reads as empty");
    }

    private static void checkItemTableRejected(String label, byte[] mcnt) {
        try {
            ItemDef88.decodeTableFromMcnt(mcnt);
            fail(label + ": decoded instead of being rejected");
        } catch (IllegalArgumentException expected) {
            passed++;
        }
    }

    // -------------------------------------------------------------------------
    // Contract 5: VirtualPackV2 pack.mcmeta <-> packages/core/pack pack_mcmeta_json
    // -------------------------------------------------------------------------

    private static void verifyContract5PackMcmeta(Path ioDir) throws IOException {
        System.out.println("[C5] VirtualPackV2 pack.mcmeta <-> pack/lib.blood pack_mcmeta_json");
        int[] versions = { HostAbi.MC_1_7_10, HostAbi.MC_1_21_1, HostAbi.MC_26_1_2 };
        String[] verNames = { "1.7.10", "1.21.1", "26.1.2" };
        int[] expectedFmts = { 1, 34, 84 };

        byte[] fmts = Files.readAllBytes(ioDir.resolve("c5_formats.bin"));
        for (int v = 0; v < versions.length; v++) {
            int bFmt = le32(fmts, v * 4);
            int jFmt = VirtualPackV2.packFormatForMc(versions[v]);
            checkEq(expectedFmts[v], bFmt, "C5 Blood pack_format " + verNames[v]);
            checkEq(bFmt, jFmt, "C5 Java vs Blood pack_format " + verNames[v]);
        }

        byte[] blob = Files.readAllBytes(ioDir.resolve("c5_mcmeta_blood.bin"));
        int count = le32(blob, 0);
        checkEq((long) versions.length * PACK_DESCS.length, count, "C5 entry count");
        int pos = 4;
        for (int v = 0; v < versions.length; v++) {
            for (int d = 0; d < PACK_DESCS.length; d++) {
                int len = le32(blob, pos);
                pos += 4;
                byte[] bloodBytes = Arrays.copyOfRange(blob, pos, pos + len);
                pos += len;
                byte[] javaSynth = VirtualPackV2.synthesizePackMcmeta(versions[v], PACK_DESCS[d]);
                checkBytesEq("C5 pack.mcmeta " + verNames[v] + " desc[" + d + "]", bloodBytes, javaSynth);
                VirtualPackV2 vp = new VirtualPackV2(versions[v], PACK_DESCS[d]);
                checkBytesEq("C5 VirtualPackV2.getPackMcmeta " + verNames[v] + " desc[" + d + "]",
                    bloodBytes, vp.getPackMcmeta());
            }
        }
        checkEq(blob.length, pos, "C5 consumed entire mcmeta blob");
    }

    // -------------------------------------------------------------------------
    // Contract 6: DualSpscRing 192 B header + HostAbi.ABI_SCHEMA_HASH <-> wire
    // -------------------------------------------------------------------------

    private static void verifyContract6DualRingAndSchema(Path ioDir, Fixtures fx) throws IOException {
        System.out.println("[C6] DualSpscRing 192 B header + ABI_SCHEMA_HASH <-> wire");
        byte[] w = Files.readAllBytes(ioDir.resolve("c6_wire.bin"));
        long cacheLine = le64(w, 0);
        long offHead = le64(w, 8);
        long offTail = le64(w, 16);
        long offCap = le64(w, 24);
        long offDrop = le64(w, 32);
        long hdrBytes = le64(w, 40);
        long sizeofHdr = le64(w, 48);
        long alignofHdr = le64(w, 56);
        long bloodHash = le64(w, 64);
        int schemaVer = le16u(w, 72);
        int javaHdrOk = w[74] & 0xFF;

        checkEq(64L, cacheLine, "C6 wire.RING_CACHE_LINE_BYTES");
        checkEq(0L, offHead, "C6 wire.RING_OFF_HEAD");
        checkEq(64L, offTail, "C6 wire.RING_OFF_TAIL");
        checkEq(128L, offCap, "C6 wire.RING_OFF_CAP");
        checkEq(136L, offDrop, "C6 wire.RING_OFF_DROPPED");
        checkEq(192L, hdrBytes, "C6 wire.RING_HEADER_BYTES");
        checkEq(192L, sizeofHdr, "C6 std.mem.size_of<wire.DualRingHeader>()");
        check(alignofHdr == 8L || alignofHdr == 64L, "C6 align_of<wire.DualRingHeader>()=" + alignofHdr);

        checkEq(cacheLine, HostAbi.RING_CACHE_LINE_BYTES, "C6 HostAbi.RING_CACHE_LINE_BYTES");
        checkEq(offHead, DualSpscRing.RING_OFF_HEAD, "C6 DualSpscRing.RING_OFF_HEAD");
        checkEq(offTail, DualSpscRing.RING_OFF_TAIL, "C6 DualSpscRing.RING_OFF_TAIL");
        checkEq(offCap, DualSpscRing.RING_OFF_CAP, "C6 DualSpscRing.RING_OFF_CAP");
        checkEq(offDrop, DualSpscRing.RING_OFF_DROPPED, "C6 DualSpscRing.RING_OFF_DROPPED");
        checkEq(hdrBytes, DualSpscRing.HEADER_BYTES, "C6 DualSpscRing.HEADER_BYTES");
        checkEq(schemaVer, HostAbi.ABI_SCHEMA_VERSION, "C6 HostAbi.ABI_SCHEMA_VERSION");
        checkEq(1L, javaHdrOk, "C6 Blood verified Java 192 B DualSpscRing header and zero padding");

        byte[] initBlood = Files.readAllBytes(ioDir.resolve("c6_hdr_init_blood.bin"));
        checkBytesEq("C6 initial 192 B header (cap=256) Blood vs DualSpscRing", initBlood, fx.dualRingInitJava);
        byte[] hdrBlood = Files.readAllBytes(ioDir.resolve("c6_hdr_blood.bin"));
        checkBytesEq("C6 active 192 B header (head=14,tail=14,cap=256,dropped=1)", hdrBlood, fx.dualRingHdrJava);

        checkEqHex64(bloodHash, HostAbi.ABI_SCHEMA_HASH,
            "C6 HostAbi.ABI_SCHEMA_HASH == wire.compute_abi_schema_hash(canonical_abi_schema())");
        checkEqHex64(bloodHash, HostCoreRuntime.COMPILED_ABI_SCHEMA_HASH,
            "C6 HostCoreRuntime.COMPILED_ABI_SCHEMA_HASH");
        if (bloodHash == HostAbi.ABI_SCHEMA_HASH) {
            HostAbi.verifySchemaHash(bloodHash);
            passed++;
        }
    }

    // -------------------------------------------------------------------------
    // Contract 7: CMD_SYNTH_MOUSE (16 B) + QUERY_SHADER_STATE (124 B) + HF_DEPTHTEX1_FBO
    // -------------------------------------------------------------------------

    /** Compares constants that Blood dumped back to back, {@code width} little-endian bytes each, with HostAbi fields. */
    private static int checkHostAbiConstants(byte[] blood, int pos, int width, String... names) {
        for (String name : names) {
            long want = 0L;
            for (int i = 0; i < width; i++) {
                want |= (blood[pos + i] & 0xFFL) << (8 * i);
            }
            try {
                long got = ((Number) HostAbi.class.getField(name).get(null)).longValue();
                checkEqHex64(want, width == 8 ? got : got & ((1L << (8 * width)) - 1L), "C7 HostAbi." + name);
            } catch (ReflectiveOperationException e) {
                fail("C7 HostAbi." + name + " is missing: " + e);
            }
            pos += width;
        }
        return pos;
    }

    /**
     * HostAbi.java is generated from the Blood schema and its offsets address memory that both sides share. A hand edit
     * or a forgotten regeneration must fail here and name the first line that differs.
     */
    private static void verifyHostAbiSourceIsGenerated(Path repoRoot, Path ioDir) throws IOException {
        List<String> generated = Files.readAllLines(ioDir.resolve("c7_abi_java.txt"), StandardCharsets.UTF_8);
        List<String> checkedIn = Files.readAllLines(
            repoRoot.resolve("host/src/main/java/com/marrow/hostcore/HostAbi.java"), StandardCharsets.UTF_8);
        for (int i = 0; i < Math.min(generated.size(), checkedIn.size()); i++) {
            if (!generated.get(i).equals(checkedIn.get(i))) {
                fail("C7 HostAbi.java:" + (i + 1) + " is not what wire.emit_java_host_abi generates: generated='"
                    + generated.get(i).trim() + "' checked in='" + checkedIn.get(i).trim() + "'");
                return;
            }
        }
        checkEq(generated.size(), checkedIn.size(), "C7 HostAbi.java line count");
    }

    private static void verifyContract7SynthMouseAndShaderState(Path ioDir, Fixtures fx) throws IOException {
        System.out.println("[C7] CMD_SYNTH_MOUSE (16 B) + QUERY_SHADER_STATE (124 B) + HF_DEPTHTEX1_FBO");
        byte[] c = Files.readAllBytes(ioDir.resolve("c7_consts.bin"));
        int p = checkHostAbiConstants(c, 0, 2, "CMD_SYNTH_MOUSE");
        p = checkHostAbiConstants(c, p, 8, "CMD_SYNTH_MOUSE_BYTES", "CMD_SYNTH_MOUSE_OFF_X", "CMD_SYNTH_MOUSE_OFF_Y",
            "CMD_SYNTH_MOUSE_OFF_BUTTON", "CMD_SYNTH_MOUSE_OFF_ACTION", "CMD_SYNTH_MOUSE_OFF_PAD", "CMD_SYNTH_MOUSE_OFF_FLAGS");
        p = checkHostAbiConstants(c, p, 1, "SYNTH_MOUSE_BUTTON_LEFT", "SYNTH_MOUSE_BUTTON_RIGHT", "SYNTH_MOUSE_BUTTON_MIDDLE",
            "SYNTH_MOUSE_ACTION_UP", "SYNTH_MOUSE_ACTION_DOWN", "SYNTH_MOUSE_ACTION_MOVE");
        p = checkHostAbiConstants(c, p, 4, "SYNTH_MOUSE_FLAG_FRAMEBUFFER");
        p = checkHostAbiConstants(c, p, 8, "QUERY_SHADER_STATE", "SHADER_STATE_STAGE_COUNT", "SHADER_STATE_WIRE_BYTES");
        p = checkHostAbiConstants(c, p, 1, "SHADER_STATE_FLAG_SHADOW", "SHADER_STATE_FLAG_GBUFFERS",
            "SHADER_STATE_FLAG_DEPTH_SNAPSHOT", "SHADER_STATE_FLAG_SUPPRESS_CLOUDS");
        p = checkHostAbiConstants(c, p, 8, "SHADER_STATE_OFF_ENABLED", "SHADER_STATE_OFF_FLAGS", "SHADER_STATE_OFF_SHADOW_RES",
            "SHADER_STATE_OFF_GBUFFER_FBO", "SHADER_STATE_OFF_SHADOW_FBO", "SHADER_STATE_OFF_DEPTHTEX1",
            "SHADER_STATE_OFF_STAGE_PROGRAMS", "HF_DEPTHTEX1_FBO", "HF_OUT_RIGHT_EXCL_X", "HF_TERRAIN_REQ_PASS_MASK",
            "HF_TERRAIN_DRAW_PASS_MASK");
        p = checkHostAbiConstants(c, p, 4, "TERRAIN_PASS_BIT_SOLID", "TERRAIN_PASS_BIT_CUTOUT", "TERRAIN_PASS_BIT_CUTOUT_MIPPED",
            "TERRAIN_PASS_BIT_TRANSLUCENT", "TERRAIN_PASS_BIT_TRIPWIRE");
        p = checkHostAbiConstants(c, p, 8, "QUERY_SHADER_STAGE_FBOS", "SHADER_STAGE_FBOS_COUNT", "SHADER_STAGE_FBOS_BYTES");
        p = checkHostAbiConstants(c, p, 4, "OUT_CANCEL_INTERACT", "OUT_SUPPRESS_VANILLA_DROPS", "OUT_TEXT_INPUT");
        p = checkHostAbiConstants(c, p, 2, "CMD_COMPONENT_INTERN", "CMD_CHUNK_FORCE", "CMD_ACT");
        p = checkHostAbiConstants(c, p, 8, "CMD_CHUNK_FORCE_BYTES", "CMD_CHUNK_FORCE_OFF_DIM", "CMD_CHUNK_FORCE_OFF_CX",
            "CMD_CHUNK_FORCE_OFF_CZ", "CMD_CHUNK_FORCE_OFF_FORCE", "CMD_CHUNK_FORCE_OFF_PAD",
            "CMD_ACT_BYTES", "CMD_ACT_TAGGED_BYTES", "ABI_SCHEMA_HASH");
        String[] tagIds = {
            "minecraft:base_stone_overworld",
            "minecraft:planks",
            "minecraft:doors",
            "arcana:natural_ground"
        };
        java.nio.ByteBuffer c7Buf = java.nio.ByteBuffer.wrap(c).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (String tagId : tagIds) {
            checkEqHex64(c7Buf.getLong(p), Xxh64.hash(tagId), "C7 prim.id_hash_full == Xxh64.hash(" + tagId + ")");
            p += 8;
        }
        checkEq(c.length, p, "C7 c7_consts.bin exact size");
        check(HostAbi.QUERY_SHADER_STATE != HostCoreRuntime.QUERY_ABI_SCHEMA_HASH
            && HostAbi.QUERY_SHADER_STAGE_FBOS != HostCoreRuntime.QUERY_ABI_SCHEMA_HASH,
            "C7 shader queries do not reuse the QUERY_ABI_SCHEMA_HASH code");

        byte[] mouseBlood = Files.readAllBytes(ioDir.resolve("c7_mouse_blood.bin"));
        byte[] mouseRt = Files.readAllBytes(ioDir.resolve("c7_mouse_rt.bin"));
        checkBytesEq("C7 CMD_SYNTH_MOUSE (3 x 16 B) Blood vs Java", mouseBlood, fx.synthMouseJavaBytes);
        checkBytesEq("C7 CMD_SYNTH_MOUSE (3 x 16 B) Blood decode->encode Java bytes", mouseRt, fx.synthMouseJavaBytes);

        byte[] cfBlood = Files.readAllBytes(ioDir.resolve("c7_chunk_force_blood.bin"));
        byte[] cfRt = Files.readAllBytes(ioDir.resolve("c7_chunk_force_rt.bin"));
        checkBytesEq("C7 CMD_CHUNK_FORCE (3 x 16 B) Blood vs Java", cfBlood, fx.chunkForceJavaBytes);
        checkBytesEq("C7 CMD_CHUNK_FORCE (3 x 16 B) Blood decode->encode Java bytes", cfRt, fx.chunkForceJavaBytes);

        byte[] shaderBlood = Files.readAllBytes(ioDir.resolve("c7_shader_blood.bin"));
        byte[] shaderRt = Files.readAllBytes(ioDir.resolve("c7_shader_rt.bin"));
        checkBytesEq("C7 ShaderStateWire (3 x 124 B) Blood vs Java", shaderBlood, fx.shaderStateJavaBytes);
        checkBytesEq("C7 ShaderStateWire (3 x 124 B) Blood decode->encode Java bytes", shaderRt, fx.shaderStateJavaBytes);

        // Unpack every Blood-encoded 124 B vector and verify all fields and stage programs.
        HostAbi.ShaderStateWire s0 = HostAbi.unpackShaderState(shaderBlood, 0, HostAbi.SHADER_STATE_WIRE_BYTES);
        check(s0 != null && !s0.isEnabled() && s0.flags == 0 && s0.shadowRes == 0
            && s0.gbufferFbo == 0 && s0.shadowFbo == 0 && s0.depthtex1 == 0, "C7 unpack shader 0 (off)");
        if (s0 != null) {
            for (int i = 0; i < HostAbi.SHADER_STATE_STAGE_COUNT; i++) {
                checkEq(0L, s0.stagePrograms[i], "C7 shader 0 stage " + i);
            }
        }
        HostAbi.ShaderStateWire s1 = HostAbi.unpackShaderState(shaderBlood, 124, HostAbi.SHADER_STATE_WIRE_BYTES);
        check(s1 != null && s1.isEnabled() && s1.enabled == 1 && s1.flags == 7 && s1.shadowRes == 2048
            && s1.gbufferFbo == 7 && s1.shadowFbo == 11 && s1.depthtex1 == 19, "C7 unpack shader 1 (active)");
        if (s1 != null) {
            for (int i = 0; i < HostAbi.SHADER_STATE_STAGE_COUNT; i++) {
                checkEq(100L + i * 3L, s1.stagePrograms[i], "C7 shader 1 stage " + i);
            }
        }
        HostAbi.ShaderStateWire s2 = HostAbi.unpackShaderState(shaderBlood, 248, HostAbi.SHADER_STATE_WIRE_BYTES);
        check(s2 != null && s2.enabled == 0xFF && s2.flags == 0xA5 && s2.shadowRes == 0xFFFF
            && s2.gbufferFbo == -1 && s2.shadowFbo == Integer.MIN_VALUE && s2.depthtex1 == Integer.MAX_VALUE,
            "C7 unpack shader 2 (extremes)");
        if (s2 != null) {
            for (int i = 0; i < HostAbi.SHADER_STATE_STAGE_COUNT; i++) {
                int want = (i & 1) == 0 ? (Integer.MIN_VALUE + i) : (Integer.MAX_VALUE - i);
                checkEq(want, s2.stagePrograms[i], "C7 shader 2 stage " + i);
            }
        }

        // Java invalid-length and out-of-bounds rejection (no destination mutation).
        byte[] shortDst = new byte[HostAbi.SHADER_STATE_WIRE_BYTES - 1];
        Arrays.fill(shortDst, (byte) 0x5A);
        checkEq(0L, HostAbi.packShaderState((HostAbi.ShaderStateWire) null, new byte[124], 0), "C7 pack null state");
        checkEq(0L, HostAbi.packShaderState(true, 1, 1024, 1, 2, 3, null, null, 0), "C7 pack null dst");
        checkEq(0L, HostAbi.packShaderState(true, 1, 1024, 1, 2, 3, null, shortDst, 0), "C7 pack short dst");
        checkEq(0x5AL, shortDst[0] & 0xFF, "C7 pack short dst untouched [0]");
        checkEq(0x5AL, shortDst[122] & 0xFF, "C7 pack short dst untouched [122]");
        checkEq(0L, HostAbi.packShaderState(true, 1, 1024, 1, 2, 3, null, new byte[124], -1), "C7 pack neg off");
        checkEq(0L, HostAbi.packShaderState(true, 1, 1024, 1, 2, 3, null, new byte[124], 1), "C7 pack overflow off");
        checkEq(0L, HostAbi.packShaderState(true, 1, 1024, 1, 2, 3, new int[26], new byte[124], 0), "C7 pack 26 stages");
        checkEq(0L, HostAbi.packShaderState(true, 1, 1024, 1, 2, 3, new int[28], new byte[124], 0), "C7 pack 28 stages");
        check(HostAbi.unpackShaderState(null) == null, "C7 unpack null");
        check(HostAbi.unpackShaderState(new byte[0]) == null, "C7 unpack 0 B");
        check(HostAbi.unpackShaderState(new byte[123]) == null, "C7 unpack 123 B");
        check(HostAbi.unpackShaderState(new byte[125]) == null, "C7 unpack 125 B");
        check(HostAbi.unpackShaderState(new byte[124], -1, 124) == null, "C7 unpack neg off");
        check(HostAbi.unpackShaderState(new byte[124], 1, 124) == null, "C7 unpack overflow off");
        check(HostAbi.unpackShaderState(new byte[128], 0, 123) == null, "C7 unpack len 123");
        check(HostAbi.unpackShaderState(new byte[128], 0, 125) == null, "C7 unpack len 125");

        byte[] rej = Files.readAllBytes(ioDir.resolve("c7_reject.bin"));
        checkEq(10L, rej.length, "C7 c7_reject.bin length");
        for (int i = 0; i < rej.length; i++) {
            checkEq(1L, rej[i] & 0xFF, "C7 Blood invalid-length rejection #" + i);
        }
    }

    // -------------------------------------------------------------------------
    // Contract 10: MAX_MOD_SLOTS / MAX_CLOT_SLOTS parity across Blood, C11, and Java
    // -------------------------------------------------------------------------

    private static void verifyContract10ModSlotCapParity(Path repoRoot, Path ioDir) throws IOException {
        System.out.println("[C10] MAX_MOD_SLOTS / MAX_CLOT_SLOTS parity (Blood <-> C11 <-> Java)");
        byte[] c9 = Files.readAllBytes(ioDir.resolve("c10_slot_cap.bin"));
        checkEq(56L, c9.length, "C10 c10_slot_cap.bin length");
        long bloodMaxSlots = le64(c9, 0);
        long slotShift = le64(c9, 8);
        long slotMask = le64(c9, 16);
        long enc300Low = le64(c9, 24);
        long enc300Hi = le64(c9, 32);
        long enc1023Low = le64(c9, 40);
        long enc1023Hi = le64(c9, 48);

        checkEq(1024L, bloodMaxSlots, "C9 abi_vtable.BMOD_MAX_MOD_SLOTS == 1024");
        checkEq(bloodMaxSlots, HostCoreRuntime.MAX_CLOT_SLOTS, "C9 HostCoreRuntime.MAX_CLOT_SLOTS");
        checkEq(bloodMaxSlots, VirtualPackV2.MAX_SLOTS, "C9 VirtualPackV2.MAX_SLOTS");
        checkEq(bloodMaxSlots, LodBridgeCodec.MAX_MOD_SLOTS, "C9 LodBridgeCodec.MAX_MOD_SLOTS");
        checkEq(48L, slotShift, "C9 BMOD_DISPATCH_SLOT_SHIFT");
        checkEqHex64(0x3FFFL, slotMask, "C9 BMOD_DISPATCH_SLOT_MASK");
        check(bloodMaxSlots - 1L <= slotMask, "C9 MAX_MOD_SLOTS - 1 fits in BMOD_DISPATCH_SLOT_MASK");

        long slotTag = 1L << 63;
        long idxTag = 1L << 62;
        checkEqHex64(slotTag | (300L << 48) | (1L << 2), enc300Low, "C9 encode slot 300 hook 2");
        checkEqHex64(slotTag | idxTag | (300L << 48) | 48L, enc300Hi, "C9 encode slot 300 hook 48");
        checkEqHex64(slotTag | (1023L << 48) | (1L << 2), enc1023Low, "C9 encode slot 1023 hook 2");
        checkEqHex64(slotTag | idxTag | (1023L << 48) | 48L, enc1023Hi, "C9 encode slot 1023 hook 48");

        String cap = Long.toString(bloodMaxSlots);
        String[][] expectedDecls = {
            { "packages/runtime/state.blood", "pub const MAX_MOD_SLOTS: u32 = " + cap + "u32" },
            { "packages/runtime/state.blood", "priv const MAX_MMAP_SLOTS: u32 = " + cap + "u32" },
            { "packages/runtime/state.blood", "pub const MOD_CFG_MAX_MODS: u64 = " + cap + "u64" },
            { "packages/runtime/c/rt_slot.c", "#define MRT_MOD_SLOTS " + cap + "u" },
            { "packages/engine/sys/c/dynload.c", "#define MSYS_DYN_MAX_SLOTS " + cap + "u" },
            { "packages/engine/sys/c/mmap_file.c", "#define MSYS_MMAP_MAX_SLOTS " + cap + "u" },
            { "packages/engine/sys/c/job_pool.c", "#define MSYS_JP_MAX_SLOTS " + cap + "u" },
            { "packages/engine/sys/c/cache_io.c", "#define MC_MAX_MOD_SLOTS " + cap + "u" },
            { "packages/core/manifest/codegen.blood", "priv const BMOD_MAX_MOD_SLOTS: u64 = " + cap + "u64" },
            { "packages/core/manifest/codegen.blood", "pub const BMOD_MAX_MOD_SLOTS: u32 = " + cap + "u32" },
            { "packages/core/diag/lib.blood", "pub const MAX_SLOTS: u64 = " + cap + "u64" },
            { "packages/core/save/world_store.blood", "pub const WORLD_SAVE_MAX_SLOTS: u64 = " + cap + "u64" },
            { "packages/agent/agent/lib.blood", "pub const MAX_SLOTS: u64 = " + cap + "u64" },
            { "packages/runtime/acts.blood", "pub const ACT_CMD_OWNER_MASK: u16 = 0x07FFu16" },
            { "host/src/mc264/java/com/marrow/mc264/WorldActs.java", "static final int FLAG_OWNER_MASK = 0x07FF;" },
            { "host/src/mc264/java/com/marrow/mc264/WorldActs.java", "private static final int MAX_OWNER = HostCoreRuntime.MAX_CLOT_SLOTS;" },
            { "host/src/mc264/java/com/marrow/mc264/WorldActs.java", "enum No { NONE, DEAD, TOO_FAR, PROTECTED, BUSY, NOT_ALONE, MISSING, NO_ROOM, UNKNOWN_TAG }" },
            { "packages/sdk/act.blood", ".UnknownTag => 8u32," },
            { "packages/sdk/act.blood", "8u32 => .UnknownTag," },
            { "host/src/mc264/java/com/marrow/mc264/Mc264PackSync.java", "public static final int MAX_CLOT_SLOTS = HostCoreRuntime.MAX_CLOT_SLOTS;" },
            { "host/src/mc264/java/com/marrow/mc264/Mc264PackSync.java", "public static final int MAX_MOD_SLOTS = HostCoreRuntime.MAX_CLOT_SLOTS;" }
        };
        for (int i = 0; i < expectedDecls.length; i++) {
            String rel = expectedDecls[i][0];
            String needle = expectedDecls[i][1];
            String src = new String(Files.readAllBytes(repoRoot.resolve(rel)), StandardCharsets.UTF_8);
            check(src.contains(needle), "C9 " + rel + " contains '" + needle + "'");
        }
    }

    // -------------------------------------------------------------------------
    // Contract 14: BLOCK_ENTIT* parity (Blood sdk/port_be_ops.blood <-> Java HostCallCodec)
    // -------------------------------------------------------------------------

    private static void verifyContract14BlockEntitiesParity(Path repoRoot) throws Exception {
        System.out.println("[C14] BLOCK_ENTIT* parity (Blood sdk/port_be_ops.blood <-> Java HostCallCodec)");
        String src = new String(
            Files.readAllBytes(repoRoot.resolve("packages/sdk/port_be_ops.blood")),
            StandardCharsets.UTF_8
        );
        Map<String, Integer> bloodConsts = new HashMap<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("(?m)^pub const (BLOCK_ENTIT(?:Y_POS|IES)_[A-Z0-9_]+):\\s*u(?:8|16|32|64)\\s*=\\s*(\\d+)u(?:8|16|32|64)\\s*$")
            .matcher(src);
        while (m.find()) {
            bloodConsts.put(m.group(1), Integer.valueOf(Integer.parseInt(m.group(2))));
        }
        checkEq(HostCallCodec.BLOCK_ENTITY_POS_WIRE_BYTES,
            bloodConsts.getOrDefault("BLOCK_ENTITY_POS_WIRE_BYTES", -1).longValue(),
            "C14 BLOCK_ENTITY_POS_WIRE_BYTES");
        checkEq(HostCallCodec.BLOCK_ENTITIES_REQ_WIRE_BYTES,
            bloodConsts.getOrDefault("BLOCK_ENTITIES_REQ_WIRE_BYTES", -1).longValue(),
            "C14 BLOCK_ENTITIES_REQ_WIRE_BYTES");
        checkEq(HostCallCodec.BLOCK_ENTITIES_MAX_BATCH,
            bloodConsts.getOrDefault("BLOCK_ENTITIES_MAX_BATCH", -1).longValue(),
            "C14 BLOCK_ENTITIES_MAX_BATCH");
        // Max response (4 + 16384 * 16 = 262,148 B) must stay strictly within the 1 MiB FFM sync-call cap.
        long maxResp = 4L + (long) HostCallCodec.BLOCK_ENTITIES_MAX_BATCH * HostCallCodec.BLOCK_ENTITY_POS_WIRE_BYTES;
        check(maxResp <= 1024L * 1024L, "C14 max HC_BLOCK_ENTITIES response fits in 1 MiB sync cap");
        // Verify deterministic (y, z, x) wire encoding for negative chunk (-1, -2) and wide u32 state_id.
        long[] keys = new long[] {
            HostCallCodec.packChunkBlockEntitySortKey(-1, 64, -17, 0),
            HostCallCodec.packChunkBlockEntitySortKey(-16, -64, -32, 1),
            HostCallCodec.packChunkBlockEntitySortKey(-1, -64, -32, 2),
        };
        int[] sids = new int[] { 0x0001_5F91, 0x8000_0005, 42 };
        byte[] out = new byte[4 + 3 * HostCallCodec.BLOCK_ENTITY_POS_WIRE_BYTES];
        int written = HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys, sids, 3, 0L, 3, out, out.length);
        checkEq(out.length, written, "C14 written bytes");
        checkEq(3, HostCallCodec.getLe32(out, 0), "C14 count");
        checkEq(-16, HostCallCodec.getLe32(out, 4), "C14[0].x");
        checkEq(-64, HostCallCodec.getLe32(out, 8), "C14[0].y");
        checkEq(-32, HostCallCodec.getLe32(out, 12), "C14[0].z");
        checkEq(0x8000_0005L, Integer.toUnsignedLong(HostCallCodec.getLe32(out, 16)), "C14[0].state_id");
        checkEq(-1, HostCallCodec.getLe32(out, 20), "C14[1].x");
        checkEq(42, HostCallCodec.getLe32(out, 32), "C14[1].state_id");
        checkEq(64, HostCallCodec.getLe32(out, 40), "C14[2].y");
        checkEq(0x0001_5F91, HostCallCodec.getLe32(out, 48), "C14[2].state_id");
    }

    // -------------------------------------------------------------------------
    // Contract 13: EXPLODE_* parity (Blood sdk/entity_combat_ops.blood <-> Java CombatEntityCodec)
    // -------------------------------------------------------------------------

    private static void verifyContract13ExplodeParity(Path repoRoot) throws Exception {
        System.out.println("[C13] EXPLODE_* parity (Blood sdk/entity_combat_ops.blood <-> Java CombatEntityCodec)");
        String src = new String(
            Files.readAllBytes(repoRoot.resolve("packages/sdk/entity_combat_ops.blood")),
            StandardCharsets.UTF_8
        );
        check(src.contains("pub const EXPLODE_BLOCKS: u32 = 1u32 << 0u32"), "C13 EXPLODE_BLOCKS");
        check(src.contains("pub const EXPLODE_FIRE: u32 = 1u32 << 1u32"), "C13 EXPLODE_FIRE");
        check(src.contains("pub const EXPLODE_DROPS: u32 = 1u32 << 2u32"), "C13 EXPLODE_DROPS");
        check(src.contains("pub const EXPLODE_FLAGS_MASK: u32 = 7u32"), "C13 EXPLODE_FLAGS_MASK");
        check(src.contains("pub const EXPLODE_MAX_POWER: f32 = 32.0f32"), "C13 EXPLODE_MAX_POWER");
        check(src.contains("pub const EXPLODE_MAX_XZ: f64 = 30000000.0f64"), "C13 EXPLODE_MAX_XZ");
        check(src.contains("pub const EXPLODE_MAX_Y: f64 = 20000000.0f64"), "C13 EXPLODE_MAX_Y");
        check(src.contains("pub const EXPLODE_REQ_BYTES: u64 = 44u64"), "C13 EXPLODE_REQ_BYTES");
        check(src.contains("pub const EXPLODE_RESP_BYTES: u64 = 1u64"), "C13 EXPLODE_RESP_BYTES");
        checkEq(1L, CombatEntityCodec.EXPLODE_BLOCKS, "C13 Java EXPLODE_BLOCKS");
        checkEq(2L, CombatEntityCodec.EXPLODE_FIRE, "C13 Java EXPLODE_FIRE");
        checkEq(4L, CombatEntityCodec.EXPLODE_DROPS, "C13 Java EXPLODE_DROPS");
        checkEq(7L, CombatEntityCodec.EXPLODE_FLAGS_MASK, "C13 Java EXPLODE_FLAGS_MASK");
        checkEq(44L, CombatEntityCodec.EXPLODE_REQ_BYTES, "C13 Java EXPLODE_REQ_BYTES");
        checkEq(1L, CombatEntityCodec.EXPLODE_RESP_BYTES, "C13 Java EXPLODE_RESP_BYTES");
        checkEq(Float.floatToRawIntBits(32.0f), Float.floatToRawIntBits(CombatEntityCodec.EXPLODE_MAX_POWER), "C13 Java EXPLODE_MAX_POWER");
        checkEq(Double.doubleToRawLongBits(30_000_000.0d), Double.doubleToRawLongBits(CombatEntityCodec.EXPLODE_MAX_XZ), "C13 Java EXPLODE_MAX_XZ");
        checkEq(Double.doubleToRawLongBits(20_000_000.0d), Double.doubleToRawLongBits(CombatEntityCodec.EXPLODE_MAX_Y), "C13 Java EXPLODE_MAX_Y");
        check(CombatEntityCodec.isValidExplodeArgs(-30_000_000.0d, -20_000_000.0d, -30_000_000.0d, 0.001f, 0), "C13 min valid");
        check(CombatEntityCodec.isValidExplodeArgs(29_999_999.9d, 20_000_000.0d, 29_999_999.9d, 32.0f, 7), "C13 max valid");
        check(!CombatEntityCodec.isValidExplodeArgs(30_000_000.0d, 64.0d, 0.0d, 4.0f, 0), "C13 x==MAX_XZ rejected");
        check(!CombatEntityCodec.isValidExplodeArgs(0.0d, 20_000_001.0d, 0.0d, 4.0f, 0), "C13 y>MAX_Y rejected");
        check(!CombatEntityCodec.isValidExplodeArgs(Double.NaN, 64.0d, 0.0d, 4.0f, 0), "C13 NaN x rejected");
        check(!CombatEntityCodec.isValidExplodeArgs(0.0d, 64.0d, Double.POSITIVE_INFINITY, 4.0f, 0), "C13 Inf z rejected");
        check(!CombatEntityCodec.isValidExplodeArgs(0.0d, 64.0d, 0.0d, 0.0f, 0), "C13 power 0 rejected");
        check(!CombatEntityCodec.isValidExplodeArgs(0.0d, 64.0d, 0.0d, -1.0f, 0), "C13 power <0 rejected");
        check(!CombatEntityCodec.isValidExplodeArgs(0.0d, 64.0d, 0.0d, 32.01f, 0), "C13 power >max rejected");
        check(!CombatEntityCodec.isValidExplodeArgs(0.0d, 64.0d, 0.0d, Float.NaN, 0), "C13 power NaN rejected");
        check(!CombatEntityCodec.isValidExplodeArgs(0.0d, 64.0d, 0.0d, 4.0f, 8), "C13 unknown flag rejected");
    }

    // -------------------------------------------------------------------------
    // Contract 12: PLAYER_OPEN_MENU_* parity (Blood sdk/open_menu.blood <-> Java PlayerOpsCodec)
    // -------------------------------------------------------------------------

    private static void verifyContract12PlayerOpenMenuParity(Path repoRoot) throws Exception {
        System.out.println("[C12] PLAYER_OPEN_MENU_* parity (Blood sdk/open_menu.blood <-> Java PlayerOpsCodec)");
        String src = new String(
            Files.readAllBytes(repoRoot.resolve("packages/sdk/open_menu.blood")),
            StandardCharsets.UTF_8
        );
        Map<String, Integer> bloodConsts = new HashMap<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("(?m)^pub const (PLAYER_OPEN_MENU_[A-Z0-9_]+):\\s*u(?:8|16|32|64)\\s*=\\s*(\\d+)u(?:8|16|32|64)\\s*$")
            .matcher(src);
        while (m.find()) {
            bloodConsts.put(m.group(1), Integer.valueOf(Integer.parseInt(m.group(2))));
        }
        checkEq(PlayerOpsCodec.PLAYER_OPEN_MENU_REQ_BYTES,
            bloodConsts.getOrDefault("PLAYER_OPEN_MENU_SYNC_REQ_BYTES", -1).longValue(),
            "C12 PLAYER_OPEN_MENU_SYNC_REQ_BYTES");
        checkEq(PlayerOpsCodec.PLAYER_OPEN_MENU_RESP_BYTES,
            bloodConsts.getOrDefault("PLAYER_OPEN_MENU_SYNC_RESP_BYTES", -1).longValue(),
            "C12 PLAYER_OPEN_MENU_SYNC_RESP_BYTES");
        checkEq(PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN,
            bloodConsts.getOrDefault("PLAYER_OPEN_MENU_FLAG_VANILLA", -1).longValue(),
            "C12 PLAYER_OPEN_MENU_FLAG_VANILLA");
        checkEq(PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_HAS_POS,
            bloodConsts.getOrDefault("PLAYER_OPEN_MENU_FLAG_HAS_POS", -1).longValue(),
            "C12 PLAYER_OPEN_MENU_FLAG_HAS_POS");
        checkEq(PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_MASK,
            bloodConsts.getOrDefault("PLAYER_OPEN_MENU_FLAG_MASK", -1).longValue(),
            "C12 PLAYER_OPEN_MENU_FLAG_MASK");

        // Verify PlayerOpsCodec.encodePlayerOpenMenu exact 28-byte LE layout and edge cases.
        byte[] buf = new byte[PlayerOpsCodec.PLAYER_OPEN_MENU_RESP_BYTES];
        checkEq(-1L, PlayerOpsCodec.encodePlayerOpenMenu(buf, 0, 27, 0, 0, 0, 0, 0, 0, 0, 0), "C12 short cap");
        checkEq(-1L, PlayerOpsCodec.encodePlayerOpenMenu(buf, 0, 28, 4, 0, 0, 0, 0, 0, 0, 0), "C12 unknown flag");
        int n = PlayerOpsCodec.encodePlayerOpenMenu(
            buf, 0, 28,
            PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN | PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_HAS_POS,
            7, 0x8000_0005, 42, -1, 120, -16, 300
        );
        checkEq(28L, n, "C12 encoded len");
        checkEq(3L, PlayerOpsCodec.le16(buf, 0), "C12 flags");
        checkEq(7L, PlayerOpsCodec.le16(buf, 2), "C12 containerId");
        checkEq(5L, PlayerOpsCodec.le32(buf, 4), "C12 vanillaGen masked to 31 bits");
        checkEq(42L, PlayerOpsCodec.le32(buf, 8), "C12 menuSeq");
        checkEq(-1L, PlayerOpsCodec.le32(buf, 12), "C12 dim");
        checkEq(120L, PlayerOpsCodec.le32(buf, 16), "C12 x");
        checkEq(-16L, PlayerOpsCodec.le32(buf, 20), "C12 y");
        checkEq(300L, PlayerOpsCodec.le32(buf, 24), "C12 z");
        // When vanillaOpen is false, HAS_POS and container/pos fields normalize to 0 while menuSeq stays.
        checkEq(28L, PlayerOpsCodec.encodePlayerOpenMenu(
            buf, 0, 28, PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_HAS_POS, 9, 3, 99, 1, 5, 6, 7), "C12 closed len");
        checkEq(0L, PlayerOpsCodec.le16(buf, 0), "C12 closed flags");
        checkEq(0L, PlayerOpsCodec.le16(buf, 2), "C12 closed cid");
        checkEq(0L, PlayerOpsCodec.le32(buf, 4), "C12 closed gen");
        checkEq(99L, PlayerOpsCodec.le32(buf, 8), "C12 closed menuSeq");
        checkEq(0L, PlayerOpsCodec.le32(buf, 16), "C12 closed x");
    }

    // -------------------------------------------------------------------------
    // Contract 11: CLIENT_OPT_* parity (Blood sdk/debug_screen.blood <-> Java DebugScreenCodec)
    // -------------------------------------------------------------------------

    private static void verifyContract11ClientOptionParity(Path repoRoot) throws Exception {
        System.out.println("[C11] CLIENT_OPT_* parity (Blood sdk/debug_screen.blood <-> Java DebugScreenCodec)");
        String src = new String(
            Files.readAllBytes(repoRoot.resolve("packages/sdk/debug_screen.blood")),
            StandardCharsets.UTF_8
        );
        Map<String, Integer> bloodOpts = new HashMap<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("(?m)^pub const CLIENT_OPT_([A-Z0-9_]+):\\s*u32\\s*=\\s*(\\d+)u32\\s*$")
            .matcher(src);
        while (m.find()) {
            String name = m.group(1);
            int val = Integer.parseInt(m.group(2));
            check(bloodOpts.put(name, Integer.valueOf(val)) == null, "C11 duplicate Blood CLIENT_OPT_" + name);
        }
        Map<String, Integer> javaOpts = new HashMap<>();
        for (java.lang.reflect.Field f : DebugScreenCodec.class.getFields()) {
            int mod = f.getModifiers();
            if (java.lang.reflect.Modifier.isStatic(mod)
                && java.lang.reflect.Modifier.isFinal(mod)
                && f.getType() == int.class
                && f.getName().startsWith("OPT_")) {
                javaOpts.put(f.getName().substring(4), Integer.valueOf(f.getInt(null)));
            }
        }
        checkEq(6L, bloodOpts.size(), "C11 Blood CLIENT_OPT_* count");
        checkEq(bloodOpts.size(), javaOpts.size(), "C11 Java DebugScreenCodec.OPT_* count");
        for (Map.Entry<String, Integer> e : bloodOpts.entrySet()) {
            Integer jv = javaOpts.get(e.getKey());
            check(jv != null, "C11 Java missing DebugScreenCodec.OPT_" + e.getKey());
            if (jv != null) {
                checkEq(e.getValue().longValue(), jv.longValue(), "C11 OPT_" + e.getKey());
            }
        }
        checkEq(5L, DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, "C11 OPT_HIDE_LIGHTNING_FLASHES == 5");
        check(!DebugScreenCodec.isWritableClientOption(DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES),
            "C11 OPT_HIDE_LIGHTNING_FLASHES is read-only");
    }

    // -------------------------------------------------------------------------
    // Throwaway Blood dumper build & execution
    // -------------------------------------------------------------------------

    private static void verifyContract9PackSyncWire(Path ioDir) throws IOException {
        System.out.println("[C9] MPS1 / MCS1_CFG / MXR1 wire constants (Blood wire/lib.blood vs Java PackSyncCodec)");
        String chans = new String(Files.readAllBytes(ioDir.resolve("c9_channels.txt")), StandardCharsets.UTF_8);
        String expectedChans = PackSyncCodec.CHANNEL_PACK_SYNC + "\n"
            + PackSyncCodec.CHANNEL_CFG_SYNC + "\n"
            + PackSyncCodec.CHANNEL_XRAY + "\n";
        check(expectedChans.equals(chans), "C9 channel names match: got " + chans.replace("\n", ","));

        byte[] raw = Files.readAllBytes(ioDir.resolve("c9_net_consts.bin"));
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        long[] expected = {
            PackSyncCodec.MAX_S2C_FRAME_BYTES,
            PackSyncCodec.MAX_C2S_FRAME_BYTES,
            Integer.toUnsignedLong(PackSyncCodec.MPS1_MAGIC),
            PackSyncCodec.MPS1_PROTO_VER,
            PackSyncCodec.MPS1_HEADER_BYTES,
            PackSyncCodec.MPS1_MSG_OFFER,
            PackSyncCodec.MPS1_MSG_HELLO,
            PackSyncCodec.MPS1_MSG_PROGRESS,
            PackSyncCodec.MPS1_MSG_READY,
            PackSyncCodec.MPS1_MSG_DECLINE,
            PackSyncCodec.MPS1_MSG_DATA_REQ,
            PackSyncCodec.MPS1_MSG_DATA_CHUNK,
            PackSyncCodec.HELLO_FLAG_SUPPORTS_DATA_ONLY,
            PackSyncCodec.HELLO_FLAG_ALLOW_SOURCE_MODS,
            PackSyncCodec.PHASE_PROMPT,
            PackSyncCodec.PHASE_PLANNING,
            PackSyncCodec.PHASE_DOWNLOADING,
            PackSyncCodec.PHASE_VERIFYING,
            PackSyncCodec.PHASE_SWAPPING,
            PackSyncCodec.PHASE_RELOADING,
            PackSyncCodec.PHASE_COMPILING,
            PackSyncCodec.DECLINE_USER_CANCEL,
            PackSyncCodec.DECLINE_POLICY_REJECT,
            PackSyncCodec.DECLINE_FETCH_FAIL,
            PackSyncCodec.DECLINE_VERIFY_FAIL,
            PackSyncCodec.DECLINE_ID_MISMATCH,
            PackSyncCodec.DECLINE_CDYLIB_BUDGET,
            PackSyncCodec.DECLINE_NO_CLI,
            PackSyncCodec.DECLINE_INCOMPATIBLE,
            PackSyncCodec.MPS1_MANIFEST_SCHEMA,
            PackSyncCodec.MPS1_MAX_MANIFEST_JSON_BYTES,
            PackSyncCodec.MPS1_MAX_DECLINE_MSG_BYTES,
            PackSyncCodec.MPS1_MAX_ENTRIES,
            PackSyncCodec.MPS1_MAX_DATA_CHUNK_BYTES,
            PackSyncCodec.MPS1_MAX_DATA_ENTRY_BYTES,
            PackSyncCodec.MPS1_MAX_DATA_TOTAL_BYTES,
            PackSyncCodec.MPS1_MAX_PATH_A_LAYER_BYTES,
            PackSyncCodec.MPS1_MAX_PATH_A_TOTAL_BYTES,
            Integer.toUnsignedLong(PackSyncCodec.MCS1_CFG_MAGIC),
            PackSyncCodec.MCS1_CFG_PROTO_VER,
            PackSyncCodec.MCS1_CFG_HEADER_BYTES,
            PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT,
            PackSyncCodec.MCS1_CFG_MSG_DELTA,
            PackSyncCodec.MCS1_CFG_FLAG_FIRE_RELOAD,
            PackSyncCodec.MCS1_CFG_MAX_SNAPSHOT_BYTES,
            PackSyncCodec.MCS1_CFG_MAX_DELTA_BYTES,
            Integer.toUnsignedLong(PackSyncCodec.MXR1_MAGIC),
            PackSyncCodec.MXR1_PROTO_VER,
            PackSyncCodec.MXR1_MSG_SUBSCRIBE,
            PackSyncCodec.MXR1_MSG_SNAPSHOT,
            PackSyncCodec.MXR1_MSG_DENIED,
            PackSyncCodec.MXR1_SUBSCRIBE_BYTES,
            PackSyncCodec.MXR1_SNAPSHOT_HEADER_BYTES,
            PackSyncCodec.MXR1_PORT_RECORD_BYTES,
            PackSyncCodec.MXR1_EDGE_RECORD_BYTES,
            PackSyncCodec.MXR1_DENIED_BYTES,
            PackSyncCodec.MXR1_MAX_PORTS,
            PackSyncCodec.MXR1_MAX_EDGES,
            PackSyncCodec.MXR1_MAX_SNAPSHOT_BYTES,
            PackSyncCodec.MXR1_MIN_RADIUS,
            PackSyncCodec.MXR1_MAX_SERVER_RADIUS,
            PackSyncCodec.MXR1_DOMAIN_MASK_ALL,
            PackSyncCodec.MXR1_STATE_IDLE,
            PackSyncCodec.MXR1_STATE_FLOWING,
            PackSyncCodec.MXR1_STATE_STARVED,
            PackSyncCodec.MXR1_STATE_BACKSTUFFED,
            PackSyncCodec.MXR1_STATE_QUARANTINED,
            PackSyncCodec.MXR1_PORT_FLAG_VANILLA,
            PackSyncCodec.MXR1_PORT_FLAG_ACCESS_SHIFT,
            PackSyncCodec.MXR1_PORT_FLAG_ACCESS_MASK,
            PackSyncCodec.MXR1_MAX_FILL_PERMILLE,
            PackSyncCodec.MXR1_DENIED_REQUIRES_OP
        };
        checkEq(expected.length * 8, raw.length, "C9 c9_net_consts.bin exact size");
        if (raw.length == expected.length * 8) {
            for (int i = 0; i < expected.length; i++) {
                long got = bb.getLong(i * 8);
                checkEq(expected[i], got, "C9 net const[" + i + "]");
            }
        }
    }

    private static Path buildBloodDumper(Path repoRoot, Path bloodExe, Path tmp) throws Exception {
        Path dbDir = tmp.resolve("db");
        Path dumperDir = tmp.resolve("dumper");
        Files.createDirectories(dbDir);
        Files.createDirectories(dumperDir);

        String[][] pkgs = {
            { "packages/core/prim", "prim" },
            { "packages/core/math", "math" },
            { "packages/core/bcfg", "bcfg" },
            { "packages/core/wire", "wire" },
            { "packages/core/abi_vtable", "abi_vtable" },
            { "packages/core/pack", "pack" },
            { "packages/engine/chunk", "chunk" },
            { "packages/engine/world_mirror", "world_mirror" },
            { "packages/game/content", "content" }
        };
        for (int i = 0; i < pkgs.length; i++) {
            copyTree(repoRoot.resolve(pkgs[i][0]), tmp.resolve(pkgs[i][1]));
        }

        String ws = "Workspace {\n"
            + "    members: [\"prim\", \"math\", \"bcfg\", \"wire\", \"abi_vtable\", \"pack\", "
            + "\"chunk\", \"world_mirror\", \"content\", \"dumper\"]\n"
            + "}\n";
        Files.write(tmp.resolve("workspace.blood"), ws.getBytes(StandardCharsets.UTF_8));

        String pkg = "Package {\n"
            + "    name: \"dumper\"\n"
            + "    caps: [.Fs, .Stdio]\n"
            + "    deps: [\n"
            + "        Dep { name: \"prim\", caps: [] },\n"
            + "        Dep { name: \"wire\", caps: [] },\n"
            + "        Dep { name: \"abi_vtable\", caps: [] },\n"
            + "        Dep { name: \"pack\", caps: [] },\n"
            + "        Dep { name: \"chunk\", caps: [] },\n"
            + "        Dep { name: \"world_mirror\", caps: [] },\n"
            + "        Dep { name: \"content\", caps: [] },\n"
            + "    ]\n"
            + "}\n";
        Files.write(dumperDir.resolve("package.blood"), pkg.getBytes(StandardCharsets.UTF_8));
        Files.write(dumperDir.resolve("main.blood"), bloodDumperSource().getBytes(StandardCharsets.UTF_8));

        boolean isWin = isWindows();
        // POSIX-safe output name: must not collide with the `dumper/` package directory.
        Path outBin = tmp.resolve(isWin ? "dumper-bin.exe" : "dumper-bin");
        long t0 = System.nanoTime();
        HostSuite.runProcess(180, new ProcessBuilder(bloodExe.toString(), "--db", dbDir.toString(),
            "build", "dumper.main", "--dev", "-o", outBin.toString()).directory(tmp.toFile()));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        System.out.println("[CrossLangWireTest] built Blood dumper in " + elapsedMs + " ms: " + outBin.getFileName());
        if (!Files.isRegularFile(outBin)) {
            throw new IOException("Blood build succeeded without producing " + outBin);
        }
        return outBin;
    }

    private static String bloodDumperSource() {
        StringBuilder s = new StringBuilder(16384);
        s.append("namespace dumper\n\n");

        s.append("priv fn err_code(e: chunk.IngestError) -> u8 {\n");
        s.append("    match e {\n");
        s.append("        .Truncated => 1u8,\n");
        s.append("        .Unaligned => 2u8,\n");
        s.append("        .WrapMarker => 3u8,\n");
        s.append("        .UnknownOpMode => 4u8,\n");
        s.append("        .InvalidBpe => 5u8,\n");
        s.append("        .InvalidPaletteLen => 6u8,\n");
        s.append("        .InvalidLongCount => 7u8,\n");
        s.append("        .InvalidFlags => 8u8,\n");
        s.append("        .LengthMismatch => 9u8,\n");
        s.append("        .InvalidDestination => 10u8,\n");
        s.append("        .BiomesBufferTooSmall => 11u8,\n");
        s.append("        .InvalidRing => 12u8,\n");
        s.append("        .CorruptWrap => 13u8,\n");
        s.append("        .StateIdOverflow => 14u8,\n");
        s.append("    }\n");
        s.append("}\n\n");

        s.append("priv fn seed_padded() -> chunk.PaddedSection {\n");
        s.append("    let pad: chunk.PaddedSection = chunk.padded_section_new()\n");
        s.append("    chunk.padded_section_fill(mut pad, 0x5A5Au16, 5u8, 11u8)\n");
        s.append("    let y: u32 = 0u32\n");
        s.append("    while y < 16u32 {\n");
        s.append("        let z: u32 = 0u32\n");
        s.append("        while z < 16u32 {\n");
        s.append("            let x: u32 = 0u32\n");
        s.append("            while x < 16u32 {\n");
        s.append("                chunk.padded_section_set(mut pad, x, y, z, 0x3333u16)\n");
        s.append("                chunk.padded_section_set_light(mut pad, x + 1u32, y + 1u32, z + 1u32, 2u8, 1u8)\n");
        s.append("                x += 1u32\n");
        s.append("            }\n");
        s.append("            z += 1u32\n");
        s.append("        }\n");
        s.append("        y += 1u32\n");
        s.append("    }\n");
        s.append("    pad\n");
        s.append("}\n\n");

        s.append("priv fn pack_decoded(status: u8, ec: u8, has_hdr: bool, hdr: chunk.ChunkIngestRecord, ");
        s.append("pad: chunk.PaddedSection, biomes: [u32]) -> Vec<u8> {\n");
        s.append("    let out: Vec<u8> = Vec.with_capacity<u8>(23620u64)\n");
        s.append("    out.push(status)\n");
        s.append("    out.push(ec)\n");
        s.append("    let hbuf: [u8; 32] = [0u8; 32]\n");
        s.append("    if has_hdr {\n");
        s.append("        let _: bool = chunk.ingest_write_header(hdr, mut hbuf, 0u64)\n");
        s.append("    }\n");
        s.append("    let i: u64 = 0u64\n");
        s.append("    while i < 32u64 { out.push(hbuf[i]); i += 1u64 }\n");
        s.append("    prim.push_u16_le(mut out, pad.non_air_count)\n");
        s.append("    i = 0u64\n");
        s.append("    while i < 5832u64 { prim.push_u16_le(mut out, pad.states[i]); i += 1u64 }\n");
        s.append("    i = 0u64\n");
        s.append("    while i < 5832u64 { out.push(pad.sky_light[i]); i += 1u64 }\n");
        s.append("    i = 0u64\n");
        s.append("    while i < 5832u64 { out.push(pad.block_light[i]); i += 1u64 }\n");
        s.append("    i = 0u64\n");
        s.append("    while i < 64u64 { prim.push_u32_le(mut out, biomes[i]); i += 1u64 }\n");
        s.append("    out\n");
        s.append("}\n\n");

        s.append("priv fn zero_hdr() -> chunk.ChunkIngestRecord {\n");
        s.append("    chunk.ChunkIngestRecord {\n");
        s.append("        total_bytes: 0u32, op_mode: 0u8, bpe: 0u8, flags: 0u16,\n");
        s.append("        dim: 0i32, sx: 0i32, sy: 0i32, sz: 0i32,\n");
        s.append("        palette_len: 0u16, long_count: 0u16, generation: 0u32,\n");
        s.append("    }\n");
        s.append("}\n\n");

        s.append("priv fn make_uniform_rec(dim: i32, sx: i32, sy: i32, sz: i32, gen: u32, ");
        s.append("edit: bool, st: u16, sf: u16, bf: u16) -> Vec<u8> {\n");
        s.append("    let r: Vec<u8> = Vec.filled<u8>(40u64, 0u8)\n");
        s.append("    let fl: u16 = (sf << 4u16) | (bf << 8u16)\n");
        s.append("    if edit { fl = fl | chunk.INGEST_FLAG_PLAYER_EDIT }\n");
        s.append("    let h: chunk.ChunkIngestRecord = chunk.ChunkIngestRecord {\n");
        s.append("        total_bytes: 40u32, op_mode: chunk.INGEST_OP_UNIFORM, bpe: 0u8, flags: fl,\n");
        s.append("        dim: dim, sx: sx, sy: sy, sz: sz, palette_len: 1u16, long_count: 0u16, generation: gen,\n");
        s.append("    }\n");
        s.append("    let _: bool = chunk.ingest_write_header(h, mut r.view_of_mut(), 0u64)\n");
        s.append("    r[32u64] = (st & 0xFFu16).to_u8()\n");
        s.append("    r[33u64] = ((st >> 8u16) & 0xFFu16).to_u8()\n");
        s.append("    r\n");
        s.append("}\n\n");

        s.append("priv fn make_unload_sec(dim: i32, sx: i32, sy: i32, sz: i32, gen: u32) -> Vec<u8> {\n");
        s.append("    let r: Vec<u8> = Vec.filled<u8>(32u64, 0u8)\n");
        s.append("    let h: chunk.ChunkIngestRecord = chunk.ChunkIngestRecord {\n");
        s.append("        total_bytes: 32u32, op_mode: chunk.INGEST_OP_UNLOAD_SECTION, bpe: 0u8, flags: 0u16,\n");
        s.append("        dim: dim, sx: sx, sy: sy, sz: sz, palette_len: 0u16, long_count: 0u16, generation: gen,\n");
        s.append("    }\n");
        s.append("    let _: bool = chunk.ingest_write_header(h, mut r.view_of_mut(), 0u64)\n");
        s.append("    r\n");
        s.append("}\n\n");

        s.append("priv fn append_slice(mut out: Vec<u8>, src: [u8]) {\n");
        s.append("    let i: u64 = 0u64\n");
        s.append("    while i < src.len() { out.push(src[i]); i += 1u64 }\n");
        s.append("}\n\n");

        s.append("priv fn connector_north() -> [content.QuarterBox; 15] {\n");
        s.append("    [\n");
        for (int i = 0; i < CONNECTOR_NORTH.length; i++) {
            int[] b = CONNECTOR_NORTH[i];
            s.append("        content.QuarterBox.new(")
                .append(b[0]).append("i16, ").append(b[1]).append("i16, ").append(b[2]).append("i16, ")
                .append(b[3]).append("i16, ").append(b[4]).append("i16, ").append(b[5]).append("i16),\n");
        }
        s.append("    ]\n");
        s.append("}\n\n");

        s.append("priv fn dump_c9_net_consts() -> bool needs { std.sys.Fs } {\n");
        s.append("    try {\n");
        s.append("        let ch: str = \"${wire.NET_CHANNEL_PACK_SYNC}\\n${wire.NET_CHANNEL_CFG_SYNC}\\n${wire.NET_CHANNEL_XRAY}\\n\"\n");
        s.append("        let chb: [u8] = ch\n");
        s.append("        std.sys.Fs.write_atomic(\"io/c9_channels.txt\", chb)?\n");
        s.append("        let c9: Vec<u8> = Vec.new<u8>()\n");
        String[] c9Exprs = {
            "wire.NET_PAYLOAD_MAX_S2C_BYTES",
            "wire.NET_PAYLOAD_MAX_C2S_BYTES",
            "wire.MPS1_MAGIC.to_u64()",
            "wire.MPS1_PROTO_VER.to_u64()",
            "wire.MPS1_HEADER_BYTES",
            "wire.MPS1_MSG_OFFER.to_u64()",
            "wire.MPS1_MSG_HELLO.to_u64()",
            "wire.MPS1_MSG_PROGRESS.to_u64()",
            "wire.MPS1_MSG_READY.to_u64()",
            "wire.MPS1_MSG_DECLINE.to_u64()",
            "wire.MPS1_MSG_DATA_REQ.to_u64()",
            "wire.MPS1_MSG_DATA_CHUNK.to_u64()",
            "wire.MPS1_CLIENT_FLAG_DATA_ONLY.to_u64()",
            "wire.MPS1_CLIENT_FLAG_ALLOW_SOURCE_MODS.to_u64()",
            "wire.MPS1_PHASE_PROMPT.to_u64()",
            "wire.MPS1_PHASE_PLANNING.to_u64()",
            "wire.MPS1_PHASE_DOWNLOADING.to_u64()",
            "wire.MPS1_PHASE_VERIFYING.to_u64()",
            "wire.MPS1_PHASE_SWAPPING.to_u64()",
            "wire.MPS1_PHASE_RELOADING.to_u64()",
            "wire.MPS1_PHASE_COMPILING.to_u64()",
            "wire.MPS1_DECLINE_USER_CANCEL.to_u64()",
            "wire.MPS1_DECLINE_POLICY_REJECT.to_u64()",
            "wire.MPS1_DECLINE_FETCH_FAIL.to_u64()",
            "wire.MPS1_DECLINE_VERIFY_FAIL.to_u64()",
            "wire.MPS1_DECLINE_ID_MISMATCH.to_u64()",
            "wire.MPS1_DECLINE_CDYLIB_BUDGET.to_u64()",
            "wire.MPS1_DECLINE_NO_CLI.to_u64()",
            "wire.MPS1_DECLINE_INCOMPATIBLE.to_u64()",
            "wire.MPS1_MANIFEST_SCHEMA.to_u64()",
            "wire.MPS1_MAX_MANIFEST_JSON_BYTES",
            "wire.MPS1_MAX_DECLINE_MSG_BYTES",
            "wire.MPS1_MAX_ENTRIES",
            "wire.MPS1_MAX_DATA_CHUNK_BYTES",
            "wire.MPS1_MAX_DATA_ENTRY_BYTES",
            "wire.MPS1_MAX_DATA_TOTAL_BYTES",
            "wire.MPS1_MAX_LAYER_BYTES",
            "wire.MPS1_MAX_DOWNLOAD_TOTAL_BYTES",
            "wire.MCS1_CFG_MAGIC.to_u64()",
            "wire.MCS1_CFG_PROTO_VER.to_u64()",
            "wire.MCS1_CFG_HEADER_BYTES",
            "wire.MCS1_CFG_MSG_SNAPSHOT.to_u64()",
            "wire.MCS1_CFG_MSG_DELTA.to_u64()",
            "wire.MCS1_CFG_FLAG_FIRE_RELOAD.to_u64()",
            "wire.MCS1_CFG_MAX_SNAPSHOT_BYTES",
            "wire.MCS1_CFG_MAX_DELTA_BYTES",
            "wire.MXR1_MAGIC.to_u64()",
            "wire.MXR1_PROTO_VER.to_u64()",
            "wire.MXR1_MSG_SUBSCRIBE.to_u64()",
            "wire.MXR1_MSG_SNAPSHOT.to_u64()",
            "wire.MXR1_MSG_DENIED.to_u64()",
            "wire.MXR1_SUBSCRIBE_BYTES",
            "wire.MXR1_SNAPSHOT_HEADER_BYTES",
            "wire.MXR1_PORT_RECORD_BYTES",
            "wire.MXR1_EDGE_RECORD_BYTES",
            "wire.MXR1_DENIED_BYTES",
            "wire.MXR1_MAX_PORTS",
            "wire.MXR1_MAX_EDGES",
            "wire.MXR1_MAX_SNAPSHOT_BYTES",
            "wire.MXR1_MIN_RADIUS.to_u64()",
            "wire.MXR1_MAX_SERVER_RADIUS.to_u64()",
            "wire.MXR1_DOMAIN_MASK_ALL.to_u64()",
            "wire.MXR1_STATE_IDLE.to_u64()",
            "wire.MXR1_STATE_FLOWING.to_u64()",
            "wire.MXR1_STATE_STARVED.to_u64()",
            "wire.MXR1_STATE_BACKSTUFFED.to_u64()",
            "wire.MXR1_STATE_QUARANTINED.to_u64()",
            "wire.MXR1_PORT_FLAG_VANILLA.to_u64()",
            "wire.MXR1_PORT_FLAG_ACCESS_SHIFT.to_u64()",
            "wire.MXR1_PORT_FLAG_ACCESS_MASK.to_u64()",
            "wire.MXR1_FILL_PERMILLE_MAX.to_u64()",
            "wire.MXR1_DENIED_REQUIRES_OP.to_u64()"
        };
        for (String expr : c9Exprs) {
            s.append("        prim.push_u64_le(mut c9, ").append(expr).append(")\n");
        }
        s.append("        std.sys.Fs.write_atomic(\"io/c9_net_consts.bin\", c9.view_of())?\n");
        s.append("        true\n");
        s.append("    } catch {\n");
        s.append("        std.sys.IoError { .. } => false,\n");
        s.append("    }\n");
        s.append("}\n\n");

        s.append("priv fn dump_c7_chunk_force() -> bool needs { std.sys.Fs } {\n");
        s.append("    try {\n");

        s.append("        let cf_all: [u8; 48] = [0xAAu8; 48]\n");
        s.append("        let _ = wire.encode_cmd_chunk_force(wire.ChunkForceCmd { dim: 0i32, cx: 0i32, cz: 0i32, force: 0u8 }, mut cf_all[0u64..16u64])\n");
        s.append("        let _ = wire.encode_cmd_chunk_force(wire.ChunkForceCmd { dim: -1i32, cx: -42i32, cz: 1024i32, force: 1u8 }, mut cf_all[16u64..32u64])\n");
        s.append("        let _ = wire.encode_cmd_chunk_force(wire.ChunkForceCmd { dim: -2147483647i32 - 1i32, cx: 2147483647i32, cz: -2147483647i32, force: 0xFFu8 }, mut cf_all[32u64..48u64])\n");
        s.append("        std.sys.Fs.write_atomic(\"io/c7_chunk_force_blood.bin\", cf_all)?\n");
        s.append("        let cfj: Vec<u8> = std.sys.Fs.read(\"io/c7_chunk_force_java.bin\")?\n");
        s.append("        let cfrt: [u8; 48] = [0x55u8; 48]\n");
        s.append("        let cfi7: u64 = 0u64\n");
        s.append("        while cfi7 < 3u64 {\n");
        s.append("            let cfo: u64 = cfi7 * 16u64\n");
        s.append("            if wire.decode_cmd_chunk_force(cfj.view_of()[cfo..cfo + 16u64]) is .Some(dcf) {\n");
        s.append("                let _ = wire.encode_cmd_chunk_force(dcf, mut cfrt[cfo..cfo + 16u64])\n");
        s.append("            }\n");
        s.append("            cfi7 += 1u64\n");
        s.append("        }\n");
        s.append("        std.sys.Fs.write_atomic(\"io/c7_chunk_force_rt.bin\", cfrt)?\n");
        s.append("        true\n");
        s.append("    } catch {\n");
        s.append("        std.sys.IoError { .. } => false,\n");
        s.append("    }\n");
        s.append("}\n\n");

        s.append("priv fn run_all() -> u8 needs { std.sys.Fs } {\n");
        s.append("    try {\n");
        // ---- C1 metadata ----
        s.append("    let c1m: Vec<u8> = Vec.new<u8>()\n");
        s.append("    prim.push_u64_le(mut c1m, std.mem.size_of<chunk.ChunkIngestRecord>())\n");
        s.append("    prim.push_u64_le(mut c1m, chunk.INGEST_HEADER_BYTES)\n");
        s.append("    prim.push_u64_le(mut c1m, chunk.INGEST_ALIGN_BYTES)\n");
        s.append("    prim.push_u32_le(mut c1m, chunk.INGEST_WRAP_MARKER)\n");
        s.append("    prim.push_u64_le(mut c1m, chunk.INGEST_RING_OFF_HEAD)\n");
        s.append("    prim.push_u64_le(mut c1m, chunk.INGEST_RING_OFF_TAIL)\n");
        s.append("    prim.push_u64_le(mut c1m, chunk.INGEST_RING_OFF_CAP)\n");
        s.append("    prim.push_u64_le(mut c1m, chunk.INGEST_RING_OFF_DROPPED)\n");
        s.append("    prim.push_u64_le(mut c1m, chunk.INGEST_RING_HEADER_BYTES)\n");
        s.append("    prim.push_u16_le(mut c1m, chunk.INGEST_FLAG_PLAYER_EDIT)\n");
        s.append("    prim.push_u16_le(mut c1m, chunk.INGEST_FLAG_HAS_SKY_ARRAY)\n");
        s.append("    prim.push_u16_le(mut c1m, chunk.INGEST_FLAG_HAS_BLOCK_ARRAY)\n");
        s.append("    prim.push_u16_le(mut c1m, chunk.INGEST_FLAG_LEGACY_HAS_MSB)\n");
        s.append("    prim.push_u16_le(mut c1m, chunk.INGEST_FLAG_SKY_FILL_SHIFT)\n");
        s.append("    prim.push_u16_le(mut c1m, chunk.INGEST_FLAG_BLOCK_FILL_SHIFT)\n");
        s.append("    prim.push_u16_le(mut c1m, chunk.INGEST_FLAG_HAS_BIOMES_64)\n");
        s.append("    let bpe: u8 = 0u8\n");
        s.append("    while bpe <= 32u8 {\n");
        s.append("        prim.push_u16_le(mut c1m, chunk.ingest_simple_bit_storage_longs(bpe))\n");
        s.append("        bpe += 1u8\n");
        s.append("    }\n");
        s.append("    let e_l0: u64 = match chunk.ingest_expected_bytes(3u8, 0u8, 0u16, 0u16, 0u16) { .Ok(v) => v, .Err(_) => 0u64 }\n");
        s.append("    let e_l1: u64 = match chunk.ingest_expected_bytes(3u8, 0u8, chunk.INGEST_FLAG_LEGACY_HAS_MSB, 0u16, 0u16) { .Ok(v) => v, .Err(_) => 0u64 }\n");
        s.append("    let e_d12: u64 = match chunk.ingest_expected_bytes(2u8, 12u8, 0u16, 0u16, 820u16) { .Ok(v) => v, .Err(_) => 0u64 }\n");
        s.append("    let e_d15: u64 = match chunk.ingest_expected_bytes(2u8, 15u8, 0u16, 0u16, 1024u16) { .Ok(v) => v, .Err(_) => 0u64 }\n");
        s.append("    let all_ex: u16 = chunk.INGEST_FLAG_HAS_SKY_ARRAY | chunk.INGEST_FLAG_HAS_BLOCK_ARRAY | chunk.INGEST_FLAG_HAS_BIOMES_64\n");
        s.append("    let e_u32: u64 = match chunk.ingest_expected_bytes(chunk.INGEST_OP_UNIFORM_U32, 0u8, 0u16, 1u16, 0u16) { .Ok(v) => v, .Err(_) => 0u64 }\n");
        s.append("    let e_i32: u64 = match chunk.ingest_expected_bytes(chunk.INGEST_OP_INDIRECT_PALETTED_U32, 4u8, 0u16, 5u16, 256u16) { .Ok(v) => v, .Err(_) => 0u64 }\n");
        s.append("    let e_d17: u64 = match chunk.ingest_expected_bytes(chunk.INGEST_OP_DIRECT_GLOBAL, 17u8, 0u16, 0u16, 1366u16) { .Ok(v) => v, .Err(_) => 0u64 }\n");
        s.append("    let e_d32: u64 = match chunk.ingest_expected_bytes(chunk.INGEST_OP_DIRECT_GLOBAL, 32u8, all_ex, 0u16, 2048u16) { .Ok(v) => v, .Err(_) => 0u64 }\n");
        s.append("    prim.push_u64_le(mut c1m, e_l0)\n");
        s.append("    prim.push_u64_le(mut c1m, e_l1)\n");
        s.append("    prim.push_u64_le(mut c1m, e_d12)\n");
        s.append("    prim.push_u64_le(mut c1m, e_d15)\n");
        s.append("    c1m.push(chunk.INGEST_OP_UNIFORM_U32)\n");
        s.append("    c1m.push(chunk.INGEST_OP_INDIRECT_PALETTED_U32)\n");
        s.append("    c1m.push(chunk.INGEST_MAX_DIRECT_BPE)\n");
        s.append("    prim.push_u16_le(mut c1m, chunk.INGEST_MAX_LONG_COUNT)\n");
        s.append("    prim.push_u64_le(mut c1m, chunk.INGEST_MAX_RECORD_BYTES)\n");
        s.append("    prim.push_u64_le(mut c1m, e_u32)\n");
        s.append("    prim.push_u64_le(mut c1m, e_i32)\n");
        s.append("    prim.push_u64_le(mut c1m, e_d17)\n");
        s.append("    prim.push_u64_le(mut c1m, e_d32)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c1_meta.bin\", c1m.view_of())?\n\n");

        // ---- C1 main ring pop x 7 ----
        s.append("    let ring: Vec<u8> = std.sys.Fs.read(\"io/c1_ring_in.bin\")?\n");
        s.append("    let dec_paths: [str; 7] = [\n");
        for (int i = 0; i < 7; i++) {
            s.append("        \"io/c1_dec_").append(i).append(".bin\",\n");
        }
        s.append("    ]\n");
        s.append("    let ri: u64 = 0u64\n");
        s.append("    while ri < 7u64 {\n");
        s.append("        let pad: chunk.PaddedSection = seed_padded()\n");
        s.append("        let bio: [u32; 64] = [0xCAFE1234u32; 64]\n");
        s.append("        let blob: Vec<u8> = match chunk.ingest_ring_pop_into(mut ring.view_of_mut(), mut pad, mut bio) {\n");
        s.append("            .Record(h) => pack_decoded(0u8, 0u8, true, h, pad, bio),\n");
        s.append("            .Empty => pack_decoded(1u8, 0u8, false, zero_hdr(), pad, bio),\n");
        s.append("            .Error(e) => pack_decoded(2u8, err_code(e), false, zero_hdr(), pad, bio),\n");
        s.append("        }\n");
        s.append("        std.sys.Fs.write_atomic(dec_paths[ri], blob.view_of())?\n");
        s.append("        ri += 1u64\n");
        s.append("    }\n");
        s.append("    let pad8: chunk.PaddedSection = seed_padded()\n");
        s.append("    let bio8: [u32; 64] = [0u32; 64]\n");
        s.append("    let pop8_st: u8 = match chunk.ingest_ring_pop_into(mut ring.view_of_mut(), mut pad8, mut bio8) {\n");
        s.append("        .Record(_) => 0u8, .Empty => 1u8, .Error(_) => 2u8,\n");
        s.append("    }\n");
        s.append("    let rfin: Vec<u8> = Vec.new<u8>()\n");
        s.append("    prim.push_u64_le(mut rfin, std.bytes.load_u64_le(ring.view_of(), 0u64))\n");
        s.append("    prim.push_u64_le(mut rfin, std.bytes.load_u64_le(ring.view_of(), 64u64))\n");
        s.append("    prim.push_u64_le(mut rfin, std.bytes.load_u64_le(ring.view_of(), 128u64))\n");
        s.append("    prim.push_u64_le(mut rfin, std.bytes.load_u64_le(ring.view_of(), 136u64))\n");
        s.append("    rfin.push(pop8_st)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c1_ring_final.bin\", rfin.view_of())?\n\n");

        // ---- C1 wrap marker ring check + independent Blood build ----
        s.append("    let wr: Vec<u8> = std.sys.Fs.read(\"io/c1_wrap_java.bin\")?\n");
        s.append("    let wc: Vec<u8> = Vec.new<u8>()\n");
        s.append("    wc.push(if chunk.ingest_ring_is_valid(wr.view_of()) { 1u8 } else { 0u8 })\n");
        s.append("    prim.push_u64_le(mut wc, chunk.ingest_ring_available(wr.view_of()))\n");
        s.append("    prim.push_u64_le(mut wc, chunk.ingest_ring_dropped(wr.view_of()))\n");
        s.append("    let wi: u64 = 0u64\n");
        s.append("    while wi < 4u64 {\n");
        s.append("        let pkind: u8 = 0u8\n");
        s.append("        let wrapped: u8 = 0u8\n");
        s.append("        let roff: u64 = 0u64\n");
        s.append("        let rlen: u64 = 0u64\n");
        s.append("        let ntail: u64 = 0u64\n");
        s.append("        let hbuf: [u8; 32] = [0u8; 32]\n");
        s.append("        match chunk.ingest_ring_peek(wr.view_of()) {\n");
        s.append("            .Empty => { pkind = 0u8 },\n");
        s.append("            .WrapOnly(nt) => { pkind = 1u8; ntail = nt },\n");
        s.append("            .Record(sp) => {\n");
        s.append("                pkind = 2u8\n");
        s.append("                wrapped = if sp.wrapped { 1u8 } else { 0u8 }\n");
        s.append("                roff = sp.record_offset\n");
        s.append("                rlen = sp.record_len\n");
        s.append("                ntail = sp.next_tail\n");
        s.append("                let _: bool = chunk.ingest_write_header(sp.header, mut hbuf, 0u64)\n");
        s.append("            },\n");
        s.append("            .Error(e) => { pkind = 3u8; wrapped = err_code(e) },\n");
        s.append("        }\n");
        s.append("        let wpad: chunk.PaddedSection = seed_padded()\n");
        s.append("        let wbio: [u32; 64] = [0u32; 64]\n");
        s.append("        let na: u16 = 0u16\n");
        s.append("        let ss: u16 = 0u16\n");
        s.append("        if pkind == 2u8 {\n");
        s.append("            match chunk.ingest_ring_pop_into(mut wr.view_of_mut(), mut wpad, mut wbio) {\n");
        s.append("                .Record(_) => { na = wpad.non_air_count; ss = chunk.padded_section_get(wpad, 3u32, 4u32, 5u32) },\n");
        s.append("                .Empty => {}, .Error(_) => {},\n");
        s.append("            }\n");
        s.append("        }\n");
        s.append("        wc.push(pkind)\n");
        s.append("        wc.push(wrapped)\n");
        s.append("        prim.push_u64_le(mut wc, roff)\n");
        s.append("        prim.push_u64_le(mut wc, rlen)\n");
        s.append("        prim.push_u64_le(mut wc, ntail)\n");
        s.append("        let hi: u64 = 0u64\n");
        s.append("        while hi < 32u64 { wc.push(hbuf[hi]); hi += 1u64 }\n");
        s.append("        prim.push_u16_le(mut wc, na)\n");
        s.append("        prim.push_u16_le(mut wc, ss)\n");
        s.append("        wi += 1u64\n");
        s.append("    }\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c1_wrap_check.bin\", wc.view_of())?\n");

        s.append("    let wb: Vec<u8> = Vec.filled<u8>(320u64, 0u8)\n");
        s.append("    let _: bool = chunk.ingest_ring_init(mut wb.view_of_mut(), 128u64)\n");
        s.append("    let _: bool = chunk.ingest_ring_push_raw(mut wb.view_of_mut(), make_uniform_rec(0i32, 1i32, 0i32, 0i32, 1u32, false, 0x0011u16, 1u16, 2u16).view_of())\n");
        s.append("    let _: bool = chunk.ingest_ring_push_raw(mut wb.view_of_mut(), make_uniform_rec(0i32, 2i32, 0i32, 0i32, 2u32, false, 0x0022u16, 3u16, 4u16).view_of())\n");
        s.append("    let _: bool = chunk.ingest_ring_commit_tail(mut wb.view_of_mut(), 40u64)\n");
        s.append("    let _: bool = chunk.ingest_ring_push_raw(mut wb.view_of_mut(), make_unload_sec(0i32, 3i32, 4i32, 5i32, 3u32).view_of())\n");
        s.append("    let _: bool = chunk.ingest_ring_commit_tail(mut wb.view_of_mut(), 80u64)\n");
        s.append("    let _: bool = chunk.ingest_ring_push_raw(mut wb.view_of_mut(), make_uniform_rec(-1i32, 7i32, 8i32, 9i32, 4u32, true, 0xCAFEu16, 14u16, 7u16).view_of())\n");
        s.append("    let _: bool = chunk.ingest_ring_push_raw(mut wb.view_of_mut(), make_uniform_rec(1i32, -7i32, -8i32, -9i32, 5u32, false, 0xFACEu16, 5u16, 10u16).view_of())\n");
        s.append("    let _: bool = chunk.ingest_ring_push_raw(mut wb.view_of_mut(), make_unload_sec(0i32, 9i32, 9i32, 9i32, 6u32).view_of())\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c1_wrap_blood.bin\", wb.view_of())?\n\n");

        // ---- C1 DIRECT_GLOBAL bpe=12 ----
        s.append("    let sky: Vec<u8> = std.sys.Fs.read(\"io/c1_light_sky.bin\")?\n");
        s.append("    let blk: Vec<u8> = std.sys.Fs.read(\"io/c1_light_blk.bin\")?\n");
        s.append("    let bio_raw: Vec<u8> = std.sys.Fs.read(\"io/c1_biomes.bin\")?\n");
        s.append("    let d12_longs: Vec<u8> = std.sys.Fs.read(\"io/c1_direct12_longs.bin\")?\n");
        s.append("    let d12_fl: u16 = chunk.INGEST_FLAG_HAS_SKY_ARRAY | chunk.INGEST_FLAG_HAS_BLOCK_ARRAY | chunk.INGEST_FLAG_HAS_BIOMES_64\n");
        s.append("    let d12_tot: u32 = 10944u32\n");
        s.append("    let d12_rec: Vec<u8> = Vec.filled<u8>(32u64, 0u8)\n");
        s.append("    let d12_hdr: chunk.ChunkIngestRecord = chunk.ChunkIngestRecord {\n");
        s.append("        total_bytes: d12_tot, op_mode: chunk.INGEST_OP_DIRECT_GLOBAL, bpe: 12u8, flags: d12_fl,\n");
        s.append("        dim: 0i32, sx: 4i32, sy: 5i32, sz: 6i32, palette_len: 0u16, long_count: 820u16, generation: 200u32,\n");
        s.append("    }\n");
        s.append("    let _: bool = chunk.ingest_write_header(d12_hdr, mut d12_rec.view_of_mut(), 0u64)\n");
        s.append("    append_slice(mut d12_rec, d12_longs.view_of())\n");
        s.append("    append_slice(mut d12_rec, sky.view_of())\n");
        s.append("    append_slice(mut d12_rec, blk.view_of())\n");
        s.append("    append_slice(mut d12_rec, bio_raw.view_of())\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c1_direct12_blood.bin\", d12_rec.view_of())?\n");
        s.append("    let d12_pad: chunk.PaddedSection = seed_padded()\n");
        s.append("    let d12_bio: [u32; 64] = [0xCAFE1234u32; 64]\n");
        s.append("    let d12_dec: Vec<u8> = match chunk.ingest_decode_into_padded(d12_rec.view_of(), mut d12_pad, mut d12_bio) {\n");
        s.append("        .Ok(h) => pack_decoded(0u8, 0u8, true, h, d12_pad, d12_bio),\n");
        s.append("        .Err(e) => pack_decoded(2u8, err_code(e), false, zero_hdr(), d12_pad, d12_bio),\n");
        s.append("    }\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c1_direct12_blood_dec.bin\", d12_dec.view_of())?\n");
        s.append("    let d12_jin: Vec<u8> = std.sys.Fs.read(\"io/c1_direct12_java.bin\")?\n");
        s.append("    if d12_jin.len() > 0u64 {\n");
        s.append("        let jp: chunk.PaddedSection = seed_padded()\n");
        s.append("        let jb: [u32; 64] = [0xCAFE1234u32; 64]\n");
        s.append("        let jd: Vec<u8> = match chunk.ingest_decode_into_padded(d12_jin.view_of(), mut jp, mut jb) {\n");
        s.append("            .Ok(h) => pack_decoded(0u8, 0u8, true, h, jp, jb),\n");
        s.append("            .Err(e) => pack_decoded(2u8, err_code(e), false, zero_hdr(), jp, jb),\n");
        s.append("        }\n");
        s.append("        std.sys.Fs.write_atomic(\"io/c1_direct12_java_dec.bin\", jd.view_of())?\n");
        s.append("    }\n\n");

        // ---- C1 LEGACY_1710_SPLIT with HAS_MSB + probes ----
        s.append("    let lsb: Vec<u8> = std.sys.Fs.read(\"io/c1_legacy_lsb.bin\")?\n");
        s.append("    let msb: Vec<u8> = std.sys.Fs.read(\"io/c1_legacy_msb.bin\")?\n");
        s.append("    let lmeta: Vec<u8> = std.sys.Fs.read(\"io/c1_legacy_meta.bin\")?\n");
        s.append("    let leg_fl: u16 = chunk.INGEST_FLAG_LEGACY_HAS_MSB | d12_fl\n");
        s.append("    let leg_rec: Vec<u8> = Vec.filled<u8>(32u64, 0u8)\n");
        s.append("    let leg_hdr: chunk.ChunkIngestRecord = chunk.ChunkIngestRecord {\n");
        s.append("        total_bytes: 12576u32, op_mode: chunk.INGEST_OP_LEGACY_1710_SPLIT, bpe: 0u8, flags: leg_fl,\n");
        s.append("        dim: -1i32, sx: 2i32, sy: 3i32, sz: -4i32, palette_len: 0u16, long_count: 0u16, generation: 300u32,\n");
        s.append("    }\n");
        s.append("    let _: bool = chunk.ingest_write_header(leg_hdr, mut leg_rec.view_of_mut(), 0u64)\n");
        s.append("    append_slice(mut leg_rec, lsb.view_of())\n");
        s.append("    append_slice(mut leg_rec, msb.view_of())\n");
        s.append("    append_slice(mut leg_rec, lmeta.view_of())\n");
        s.append("    append_slice(mut leg_rec, sky.view_of())\n");
        s.append("    append_slice(mut leg_rec, blk.view_of())\n");
        s.append("    append_slice(mut leg_rec, bio_raw.view_of())\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c1_legacy_msb_blood.bin\", leg_rec.view_of())?\n");
        s.append("    let lpad: chunk.PaddedSection = seed_padded()\n");
        s.append("    let lbio: [u32; 64] = [0xCAFE1234u32; 64]\n");
        s.append("    let ldec: Vec<u8> = match chunk.ingest_decode_into_padded(leg_rec.view_of(), mut lpad, mut lbio) {\n");
        s.append("        .Ok(h) => pack_decoded(0u8, 0u8, true, h, lpad, lbio),\n");
        s.append("        .Err(e) => pack_decoded(2u8, err_code(e), false, zero_hdr(), lpad, lbio),\n");
        s.append("    }\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c1_legacy_msb_blood_dec.bin\", ldec.view_of())?\n");

        s.append("    let pfiles: [str; 3] = [\"io/c1_legacy_probe_b.bin\", \"io/c1_legacy_probe_c.bin\", \"io/c1_legacy_probe_d.bin\"]\n");
        s.append("    let pout: Vec<u8> = Vec.new<u8>()\n");
        s.append("    let pi: u64 = 0u64\n");
        s.append("    while pi < 3u64 {\n");
        s.append("        let pb: Vec<u8> = std.sys.Fs.read(pfiles[pi])?\n");
        s.append("        if pb.len() == 0u64 {\n");
        s.append("            pout.push(0u8); pout.push(0u8); prim.push_u64_le(mut pout, 0u64)\n");
        s.append("        } else {\n");
        s.append("            match chunk.ingest_parse_header(pb.view_of()) {\n");
        s.append("                .Ok(h) => { pout.push(1u8); pout.push(0u8); prim.push_u64_le(mut pout, h.total_bytes.to_u64()) },\n");
        s.append("                .Err(e) => { pout.push(0u8); pout.push(err_code(e)); prim.push_u64_le(mut pout, e_l0) },\n");
        s.append("            }\n");
        s.append("        }\n");
        s.append("        pi += 1u64\n");
        s.append("    }\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c1_legacy_probes.bin\", pout.view_of())?\n\n");

        // ---- C1 wide u32 ring (Java -> Blood & Blood -> Java) ----
        s.append("    let u32r: Vec<u8> = std.sys.Fs.read(\"io/c1_u32_ring_in.bin\")?\n");
        s.append("    let u32_paths: [str; 5] = [\n");
        for (int i = 0; i < 5; i++) {
            s.append("        \"io/c1_u32_dec_").append(i).append(".bin\",\n");
        }
        s.append("    ]\n");
        s.append("    let ui: u64 = 0u64\n");
        s.append("    while ui < 5u64 {\n");
        s.append("        let ust: Vec<u32> = Vec.filled<u32>(4096u64, 0u32)\n");
        s.append("        let usky: Vec<u8> = Vec.filled<u8>(2048u64, 0u8)\n");
        s.append("        let ublk: Vec<u8> = Vec.filled<u8>(2048u64, 0u8)\n");
        s.append("        let ubio: [u32; 64] = [0xCAFE1234u32; 64]\n");
        s.append("        let uout: Vec<u8> = Vec.with_capacity<u8>(20772u64)\n");
        s.append("        let st_code: u8 = 1u8\n");
        s.append("        let ec_code: u8 = 0u8\n");
        s.append("        let pad_ec: u8 = 0u8\n");
        s.append("        let pad_ok: u8 = 0u8\n");
        s.append("        let uhbuf: [u8; 32] = [0u8; 32]\n");
        s.append("        match chunk.ingest_ring_peek(u32r.view_of()) {\n");
        s.append("            .Record(sp) => {\n");
        s.append("                let rsl: [u8] = u32r.view_of()[sp.record_offset .. sp.record_offset + sp.record_len]\n");
        s.append("                match chunk.ingest_decode_into_u32(rsl, mut ust.view_of_mut(), mut usky.view_of_mut(), mut ublk.view_of_mut(), mut ubio) {\n");
        s.append("                    .Ok(h) => { st_code = 0u8; let _: bool = chunk.ingest_write_header(h, mut uhbuf, 0u64) },\n");
        s.append("                    .Err(e) => { st_code = 2u8; ec_code = err_code(e) },\n");
        s.append("                }\n");
        s.append("                let upad: chunk.PaddedSection = seed_padded()\n");
        s.append("                let pbio: [u32; 64] = [0xCAFE1234u32; 64]\n");
        s.append("                match chunk.ingest_decode_into_padded(rsl, mut upad, mut pbio) {\n");
        s.append("                    .Ok(_) => { pad_ec = 0u8 },\n");
        s.append("                    .Err(e) => { pad_ec = err_code(e) },\n");
        s.append("                }\n");
        s.append("                if chunk.padded_section_get(upad, 0u32, 0u32, 0u32) == 0x3333u16 && pbio[0u64] == 0xCAFE1234u32 { pad_ok = 1u8 }\n");
        s.append("                let _: bool = chunk.ingest_ring_commit_tail(mut u32r.view_of_mut(), sp.next_tail)\n");
        s.append("            },\n");
        s.append("            .Error(e) => { st_code = 2u8; ec_code = err_code(e) },\n");
        s.append("            _ => {},\n");
        s.append("        }\n");
        s.append("        uout.push(st_code); uout.push(ec_code); uout.push(pad_ec); uout.push(pad_ok)\n");
        s.append("        let k: u64 = 0u64\n");
        s.append("        while k < 32u64 { uout.push(uhbuf[k]); k += 1u64 }\n");
        s.append("        k = 0u64\n");
        s.append("        while k < 4096u64 { prim.push_u32_le(mut uout, ust[k]); k += 1u64 }\n");
        s.append("        append_slice(mut uout, usky.view_of())\n");
        s.append("        append_slice(mut uout, ublk.view_of())\n");
        s.append("        k = 0u64\n");
        s.append("        while k < 64u64 { prim.push_u32_le(mut uout, ubio[k]); k += 1u64 }\n");
        s.append("        std.sys.Fs.write_atomic(u32_paths[ui], uout.view_of())?\n");
        s.append("        ui += 1u64\n");
        s.append("    }\n");
        s.append("    let u32b: Vec<u8> = Vec.filled<u8>(192u64 + 4096u64, 0u8)\n");
        s.append("    let _: bool = chunk.ingest_ring_init(mut u32b.view_of_mut(), 4096u64)\n");
        s.append("    let bu_rec: Vec<u8> = Vec.filled<u8>(40u64, 0u8)\n");
        s.append("    let _: bool = chunk.ingest_write_header(chunk.ChunkIngestRecord {\n");
        s.append("        total_bytes: 40u32, op_mode: chunk.INGEST_OP_UNIFORM_U32, bpe: 0u8, flags: 0u16,\n");
        s.append("        dim: 0i32, sx: 1i32, sy: 0i32, sz: 2i32, palette_len: 1u16, long_count: 0u16, generation: 1u32,\n");
        s.append("    }, mut bu_rec.view_of_mut(), 0u64)\n");
        s.append("    let _: bool = prim.write_u32_le(mut bu_rec.view_of_mut(), 32u64, 131072u32)\n");
        s.append("    let _: bool = chunk.ingest_ring_push_raw(mut u32b.view_of_mut(), bu_rec.view_of())\n");
        s.append("    let bi_rec: Vec<u8> = Vec.filled<u8>(1072u64, 0u8)\n");
        s.append("    let _: bool = chunk.ingest_write_header(chunk.ChunkIngestRecord {\n");
        s.append("        total_bytes: 1072u32, op_mode: chunk.INGEST_OP_INDIRECT_PALETTED_U32, bpe: 2u8, flags: 0u16,\n");
        s.append("        dim: 0i32, sx: 1i32, sy: 1i32, sz: 2i32, palette_len: 3u16, long_count: 128u16, generation: 2u32,\n");
        s.append("    }, mut bi_rec.view_of_mut(), 0u64)\n");
        s.append("    let _: bool = prim.write_u32_le(mut bi_rec.view_of_mut(), 32u64, 0u32)\n");
        s.append("    let _: bool = prim.write_u32_le(mut bi_rec.view_of_mut(), 36u64, 65536u32)\n");
        s.append("    let _: bool = prim.write_u32_le(mut bi_rec.view_of_mut(), 40u64, 70000u32)\n");
        s.append("    let _: bool = prim.write_u64_le(mut bi_rec.view_of_mut(), 48u64, (1u64 << 2u64) | (2u64 << 4u64))\n");
        s.append("    let _: bool = chunk.ingest_ring_push_raw(mut u32b.view_of_mut(), bi_rec.view_of())\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c1_u32_blood_ring.bin\", u32b.view_of())?\n\n");

        // ---- C2 PortSlotDesc ----
        s.append("    let c2m: Vec<u8> = Vec.new<u8>()\n");
        s.append("    prim.push_u64_le(mut c2m, world_mirror.PORT_SLOT_LE_BYTES)\n");
        s.append("    c2m.push(world_mirror.PORT_KIND_ITEM)\n");
        s.append("    c2m.push(world_mirror.PORT_KIND_FLUID)\n");
        s.append("    c2m.push(world_mirror.PORT_KIND_ENERGY)\n");
        s.append("    c2m.push(world_mirror.PORT_DIR_NONE)\n");
        s.append("    c2m.push(world_mirror.PORT_DIR_INSERT)\n");
        s.append("    c2m.push(world_mirror.PORT_DIR_EXTRACT)\n");
        s.append("    c2m.push(world_mirror.PORT_DIR_BOTH)\n");
        s.append("    prim.push_u32_le(mut c2m, world_mirror.PORT_SLOT_FILTERED)\n");
        s.append("    prim.push_u32_le(mut c2m, world_mirror.PORT_SLOT_LOCKED)\n");
        s.append("    prim.push_u64_le(mut c2m, world_mirror.MAX_PLAYERS)\n");
        s.append("    prim.push_u64_le(mut c2m, world_mirror.DEFAULT_PLAYER_CAP)\n");
        s.append("    prim.push_u32_le(mut c2m, world_mirror.PORT_SLOT_HOST_FILTERED)\n");
        s.append("    prim.push_u32_le(mut c2m, world_mirror.PORT_SLOT_RECHECK_INSERT)\n");
        s.append("    prim.push_u32_le(mut c2m, world_mirror.PORT_SLOT_FILTER_KEY_SHIFT)\n");
        s.append("    prim.push_u32_le(mut c2m, world_mirror.PORT_SLOT_FILTER_KEY_MASK)\n");
        s.append("    prim.push_u32_le(mut c2m, world_mirror.PORT_FILTER_RECORD_MAGIC)\n");
        s.append("    prim.push_u64_le(mut c2m, world_mirror.PORT_FILTER_RECORD_BYTES)\n");
        s.append("    c2m.push(world_mirror.PORT_FILTER_OP_SET)\n");
        s.append("    c2m.push(world_mirror.PORT_FILTER_OP_CLEAR_ALL)\n");
        s.append("    c2m.push(world_mirror.PORT_FILTER_OP_INVALIDATE)\n");
        s.append("    c2m.push(world_mirror.PORT_FILTER_ALLOW_INSERT)\n");
        s.append("    c2m.push(world_mirror.PORT_FILTER_ALLOW_MERGE)\n");
        s.append("    c2m.push(world_mirror.PORT_FILTER_ALLOW_EXTRACT)\n");
        s.append("    prim.push_u64_le(mut c2m, world_mirror.MAX_SECTIONS)\n");
        s.append("    prim.push_u64_le(mut c2m, world_mirror.DEFAULT_SERVER_MAX_SECTIONS)\n");
        s.append("    prim.push_u64_le(mut c2m, world_mirror.MIN_CONFIGURABLE_SECTIONS)\n");
        s.append("    prim.push_u64_le(mut c2m, world_mirror.MAX_CONFIGURABLE_SECTIONS)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c2_meta.bin\", c2m.view_of())?\n");
        s.append("    let mpf: Vec<u8> = Vec.filled<u8>(96u64, 0u8)\n");
        s.append("    let mpf_v = mpf.view_of_mut()\n");
        s.append("    let _: bool = world_mirror.encode_port_filter_record(world_mirror.PortFilterRecord {\n");
        s.append("        op: world_mirror.PORT_FILTER_OP_SET, face: world_mirror.FACE_NORTH, filter_key: 4u16, slot: 3u16,\n");
        s.append("        verdict_flags: world_mirror.PORT_FILTER_ALLOW_INSERT | world_mirror.PORT_FILTER_ALLOW_MERGE | world_mirror.PORT_FILTER_ALLOW_EXTRACT,\n");
        s.append("        max_stack: 64u16, item_hash: 0x0123_4567_89AB_CDEFu64, meta_id: 0x8000_0042u32, epoch: 7u32,\n");
        s.append("    }, mut mpf_v[0u64..32u64])\n");
        s.append("    let _: bool = world_mirror.encode_port_filter_record(world_mirror.PortFilterRecord {\n");
        s.append("        op: world_mirror.PORT_FILTER_OP_INVALIDATE, face: world_mirror.FACE_NONE, filter_key: 6u16, slot: world_mirror.PORT_FILTER_SLOT_ALL,\n");
        s.append("        verdict_flags: 0u8, max_stack: 0u16, item_hash: 0xFEDC_BA98_7654_3210u64, meta_id: 5u32, epoch: 9u32,\n");
        s.append("    }, mut mpf_v[32u64..64u64])\n");
        s.append("    let _: bool = world_mirror.encode_port_filter_record(world_mirror.PortFilterRecord {\n");
        s.append("        op: world_mirror.PORT_FILTER_OP_CLEAR_ALL, face: world_mirror.FACE_NONE, filter_key: 0u16, slot: world_mirror.PORT_FILTER_SLOT_ALL,\n");
        s.append("        verdict_flags: 0u8, max_stack: 0u16, item_hash: 0u64, meta_id: 0u32, epoch: 11u32,\n");
        s.append("    }, mut mpf_v[64u64..96u64])\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c2_mpf1_blood.bin\", mpf.view_of())?\n");

        s.append("    let sb: Vec<u8> = Vec.filled<u8>(160u64, 0u8)\n");
        s.append("    let s0: world_mirror.PortSlotDesc = world_mirror.port_slot_empty()\n");
        s.append("    let s1: world_mirror.PortSlotDesc = world_mirror.PortSlotDesc {\n");
        s.append("        slot_index: 0x1234u16, kind: world_mirror.PORT_KIND_ITEM, access: world_mirror.PORT_DIR_BOTH,\n");
        s.append("        flags: world_mirror.PORT_SLOT_FILTERED | world_mirror.PORT_SLOT_LOCKED | 0xA55A0000u32,\n");
        s.append("        resource_hash: 0x0123_4567_89AB_CDEFu64, amount: 0x0000_0012_3456_789Ai64,\n");
        s.append("        capacity: 0x7FFF_1122_3344_5566i64, meta_id: 0x8000_0042u32, generation: 0xFEDC_BA98u32,\n");
        s.append("    }\n");
        s.append("    let s2: world_mirror.PortSlotDesc = world_mirror.PortSlotDesc {\n");
        s.append("        slot_index: 0x00ABu16, kind: world_mirror.PORT_KIND_FLUID, access: world_mirror.PORT_DIR_INSERT,\n");
        s.append("        flags: world_mirror.PORT_SLOT_FILTERED, resource_hash: 0xFEDC_BA98_7654_3210u64,\n");
        s.append("        amount: 0i64, capacity: 16000i64, meta_id: 0x7FFF_FFFEu32, generation: 9u32,\n");
        s.append("    }\n");
        s.append("    let s3: world_mirror.PortSlotDesc = world_mirror.PortSlotDesc {\n");
        s.append("        slot_index: 0xFFFFu16, kind: world_mirror.PORT_KIND_ENERGY, access: world_mirror.PORT_DIR_EXTRACT,\n");
        s.append("        flags: 0u32, resource_hash: 0xDEAD_BEEF_CAFE_BABEu64,\n");
        s.append("        amount: 9223372036854775807i64, capacity: 9223372036854775807i64, meta_id: 0u32, generation: 1u32,\n");
        s.append("    }\n");
        s.append("    let _: bool = world_mirror.encode_port_slot_le(mut sb.view_of_mut(), 0u64, s0)\n");
        s.append("    let _: bool = world_mirror.encode_port_slot_le(mut sb.view_of_mut(), 40u64, s1)\n");
        s.append("    let _: bool = world_mirror.encode_port_slot_le(mut sb.view_of_mut(), 80u64, s2)\n");
        s.append("    let _: bool = world_mirror.encode_port_slot_le(mut sb.view_of_mut(), 120u64, s3)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c2_slots_blood.bin\", sb.view_of())?\n");

        s.append("    let sj: Vec<u8> = std.sys.Fs.read(\"io/c2_slots_java.bin\")?\n");
        s.append("    let srt: Vec<u8> = Vec.filled<u8>(160u64, 0u8)\n");
        s.append("    let si: u64 = 0u64\n");
        s.append("    while si < 4u64 {\n");
        s.append("        let dec: world_mirror.PortSlotDesc = world_mirror.decode_port_slot_le(sj.view_of(), si * 40u64)\n");
        s.append("        let _: bool = world_mirror.encode_port_slot_le(mut srt.view_of_mut(), si * 40u64, dec)\n");
        s.append("        si += 1u64\n");
        s.append("    }\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c2_slots_rt.bin\", srt.view_of())?\n");

        s.append("    let nji: Vec<u8> = std.sys.Fs.read(\"io/c2_neg_in.bin\")?\n");
        s.append("    let nrt: Vec<u8> = Vec.filled<u8>(40u64, 0u8)\n");
        s.append("    let ndec: world_mirror.PortSlotDesc = world_mirror.decode_port_slot_le(nji.view_of(), 0u64)\n");
        s.append("    let _: bool = world_mirror.encode_port_slot_le(mut nrt.view_of_mut(), 0u64, ndec)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c2_neg_rt.bin\", nrt.view_of())?\n\n");

        // ---- C3 MSH2 standalone + 6x6 matrix ----
        s.append("    let mb: content.Msh2Builder = content.Msh2Builder.new()\n");
        s.append("    let _: bool = content.Msh2Builder.add_shape_channel(mut mb, 0xFFFF_FFFFu32, 63u16, content.MSH2_CH_RAYCAST, ");
        s.append("[content.QuarterBox.new(10i16, 20i16, 30i16, 40i16, 50i16, 60i16)])\n");
        s.append("    let empty_q: Vec<content.QuarterBox> = Vec.new<content.QuarterBox>()\n");
        s.append("    let _: bool = content.Msh2Builder.add_shape_channel(mut mb, 1u32, 2u16, content.MSH2_CH_COLLISION, empty_q.view_of())\n");
        s.append("    let _: bool = content.Msh2Builder.add_shape_channel(mut mb, 1u32, content.MSH2_STATE_DEFAULT, content.MSH2_CH_COLLISION, ");
        s.append("[content.QuarterBox.from_pixels(0i16, 0i16, 0i16, 16i16, 8i16, 16i16)])\n");
        s.append("    let _: bool = content.Msh2Builder.add_shape_channel(mut mb, 1u32, content.MSH2_STATE_DEFAULT, content.MSH2_CH_OUTLINE, ");
        s.append("[content.QuarterBox.full_cube()])\n");
        s.append("    let _: bool = content.Msh2Builder.add_shape_channel(mut mb, 1u32, 0u16, content.MSH2_CH_RAYCAST, ");
        s.append("[content.QuarterBox.new(-4i16, -4i16, -4i16, 68i16, 68i16, 68i16)])\n");
        s.append("    let _: bool = content.Msh2Builder.add_shape_channel(mut mb, 1u32, 0u16, content.MSH2_CH_COLLISION, ");
        s.append("[content.QuarterBox.new(4i16, 0i16, 4i16, 60i16, 32i16, 60i16)])\n");
        s.append("    let _: bool = content.Msh2Builder.add_shape_channel(mut mb, 1u32, 0u16, content.MSH2_CH_OUTLINE, ");
        s.append("[content.QuarterBox.new(0i16, 0i16, 0i16, 32i16, 64i16, 64i16), content.QuarterBox.new(32i16, 0i16, 0i16, 64i16, 32i16, 64i16)])\n");

        s.append("    let conn: [content.QuarterBox; 15] = connector_north()\n");
        s.append("    let col_e: [content.QuarterBox; 2] = [\n");
        s.append("        content.QuarterBox.new(4i16, 0i16, 12i16, 60i16, 48i16, 52i16),\n");
        s.append("        content.QuarterBox.new(16i16, 48i16, 20i16, 48i16, 64i16, 44i16),\n");
        s.append("    ]\n");
        s.append("    let ray_n: [content.QuarterBox; 3] = [\n");
        s.append("        content.QuarterBox.new(-32i16, 0i16, 0i16, 96i16, 16i16, 32i16),\n");
        s.append("        content.QuarterBox.new(8i16, 16i16, 8i16, 56i16, 40i16, 56i16),\n");
        s.append("        content.QuarterBox.new(24i16, 40i16, 24i16, 40i16, 64i16, 40i16),\n");
        s.append("    ]\n");
        s.append("    let rd: u8 = 0u8\n");
        s.append("    while rd < 6u8 {\n");
        s.append("        let dir: u8 = 5u8 - rd\n");
        s.append("        let ro: [content.QuarterBox; 15] = conn\n");
        s.append("        let k: u64 = 0u64\n");
        s.append("        while k < 15u64 { ro[k] = content.quarter_box_rotate_facing(conn[k], content.FACE_NORTH, dir); k += 1u64 }\n");
        s.append("        let rc: [content.QuarterBox; 2] = [\n");
        s.append("            content.quarter_box_rotate_facing(col_e[0u64], content.FACE_EAST, dir),\n");
        s.append("            content.quarter_box_rotate_facing(col_e[1u64], content.FACE_EAST, dir),\n");
        s.append("        ]\n");
        s.append("        let rr: [content.QuarterBox; 3] = [\n");
        s.append("            content.quarter_box_rotate_facing(ray_n[0u64], content.FACE_NORTH, dir),\n");
        s.append("            content.quarter_box_rotate_facing(ray_n[1u64], content.FACE_NORTH, dir),\n");
        s.append("            content.quarter_box_rotate_facing(ray_n[2u64], content.FACE_NORTH, dir),\n");
        s.append("        ]\n");
        s.append("        let _: bool = content.Msh2Builder.add_shape_channel(mut mb, 7u32, dir.to_u16(), content.MSH2_CH_RAYCAST, rr)\n");
        s.append("        let _: bool = content.Msh2Builder.add_shape_channel(mut mb, 7u32, dir.to_u16(), content.MSH2_CH_COLLISION, rc)\n");
        s.append("        let _: bool = content.Msh2Builder.add_shape_channel(mut mb, 7u32, dir.to_u16(), content.MSH2_CH_OUTLINE, ro)\n");
        s.append("        rd += 1u8\n");
        s.append("    }\n");
        s.append("    let msh2_raw: Vec<u8> = content.Msh2Builder.finish(move mb)\n");
        s.append("    let msh2_ok: u8 = if content.msh2_verify(msh2_raw.view_of()) { 1u8 } else { 0u8 }\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c3_msh2.bin\", msh2_raw.view_of())?\n");

        s.append("    let asym: content.QuarterBox = content.QuarterBox.new(-7i16, 3i16, 11i16, 29i16, 51i16, 75i16)\n");
        s.append("    let rmat: Vec<u8> = Vec.new<u8>()\n");
        s.append("    let ff: u8 = 0u8\n");
        s.append("    while ff < 6u8 {\n");
        s.append("        let tf: u8 = 0u8\n");
        s.append("        while tf < 6u8 {\n");
        s.append("            let q: content.QuarterBox = content.quarter_box_rotate_facing(asym, ff, tf)\n");
        s.append("            prim.push_i16_le(mut rmat, q.min_x)\n");
        s.append("            prim.push_i16_le(mut rmat, q.min_y)\n");
        s.append("            prim.push_i16_le(mut rmat, q.min_z)\n");
        s.append("            prim.push_i16_le(mut rmat, q.max_x)\n");
        s.append("            prim.push_i16_le(mut rmat, q.max_y)\n");
        s.append("            prim.push_i16_le(mut rmat, q.max_z)\n");
        s.append("            tf += 1u8\n");
        s.append("        }\n");
        s.append("        ff += 1u8\n");
        s.append("    }\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c3_rot_matrix.bin\", rmat.view_of())?\n\n");

        // ---- C3/C4 MCNT with embedded MSH2 + 2 full ItemDefs ----
        s.append("    let cb: content.ContentPackBuilder = content.ContentPackBuilder.new()\n");
        s.append("    content.ContentPackBuilder.add_block(mut cb, \"marrow_test\", \"connector\", content.BlockDef {\n");
        s.append("        id_hash: 0u64, name_off: 0u32, name_len: 0u32,\n");
        s.append("        hardness: 2.0f32, blast_res: 6.0f32, light_level: 0u8, min_tool_tier: 1u8,\n");
        s.append("        tool_kind_mask: content.TOOL_PICKAXE, render_layer: 0u8,\n");
        s.append("        flags: content.BLK_OPAQUE, state_bits: content.STATE_FACING,\n");
        s.append("        model_id: 1u32, loot_table_id: 2u32, map_color: 0xFF112233u32,\n");
        s.append("    })\n");
        s.append("    let ed: u8 = 0u8\n");
        s.append("    while ed < 6u8 {\n");
        s.append("        let ero: [content.QuarterBox; 15] = conn\n");
        s.append("        let ek: u64 = 0u64\n");
        s.append("        while ek < 15u64 { ero[ek] = content.quarter_box_rotate_facing(conn[ek], content.FACE_NORTH, ed); ek += 1u64 }\n");
        s.append("        let _: bool = content.ContentPackBuilder.set_block_shape_msh2(mut cb, \"marrow_test\", \"connector\", ed.to_u16(), ero)\n");
        s.append("        ed += 1u8\n");
        s.append("    }\n");
        s.append("    content.ContentPackBuilder.add_item(mut cb, \"marrow_test\", \"plasma_blade\", content.ItemDef {\n");
        s.append("        id_hash: 0u64, name_off: 0u32, name_len: 0u32,\n");
        s.append("        max_stack: 1u16, durability: 0x9ABC_DEF0u32,\n");
        s.append("        rarity: content.RARITY_EPIC, category: content.ITEM_WEAPON,\n");
        s.append("        attack_dmg: 12.75f32, attack_speed: -2.375f32, mining_speed: 9.125f32,\n");
        s.append("        harvest_tier: 7u8, enchantability: 0x002Au16, armor_slot: content.ARMOR_CHEST,\n");
        s.append("        armor_pts: 6.5f32, toughness: 3.25f32, knockback_res: 0.875f32,\n");
        s.append("        energy_cap: 0x0123_4567_89AB_CDEFu64, nutrition: 0x0407u16, saturation: 1.625f32,\n");
        s.append("        flags: content.ITEM_FIREPROOF | content.ITEM_GLINT | content.ITEM_STACKABLE_META,\n");
        s.append("        block_id: 0x1122_3344u32, model_id: 0x5566_7788u32, tab_id: 0x99AA_BBCCu32,\n");
        s.append("    })\n");
        s.append("    content.ContentPackBuilder.add_item(mut cb, \"marrow_test\", \"quantum_apple\", content.ItemDef {\n");
        s.append("        id_hash: 0u64, name_off: 0u32, name_len: 0u32,\n");
        s.append("        max_stack: 0xCAFEu16, durability: 0u32,\n");
        s.append("        rarity: content.RARITY_RARE, category: content.ITEM_FOOD,\n");
        s.append("        attack_dmg: std.f32.from_bits(0x3F9E_0419u32),\n");
        s.append("        attack_speed: std.f32.from_bits(0xC049_0FDBu32),\n");
        s.append("        mining_speed: std.f32.from_bits(0x41C8_0000u32),\n");
        s.append("        harvest_tier: 0xFFu8, enchantability: 0xBABEu16, armor_slot: content.ARMOR_FEET,\n");
        s.append("        armor_pts: std.f32.from_bits(0x0080_0000u32),\n");
        s.append("        toughness: std.f32.from_bits(0x3EAA_AAABu32),\n");
        s.append("        knockback_res: std.f32.from_bits(0x3DCC_CCCDu32),\n");
        s.append("        energy_cap: 0xFEDC_BA98_7654_3210u64, nutrition: 0xFFFFu16,\n");
        s.append("        saturation: std.f32.from_bits(0x402D_F854u32),\n");
        s.append("        flags: 0xA55A_0005u32,\n");
        s.append("        block_id: 0xDEAD_0001u32, model_id: 0xBEEF_0002u32, tab_id: 0xCAFE_0003u32,\n");
        s.append("    })\n");
        s.append("    let mcnt: Vec<u8> = content.ContentPackBuilder.finish(move cb)\n");
        s.append("    let dig_ok: u8 = if content.verify_digest(mcnt.view_of()) is .Ok(()) { 1u8 } else { 0u8 }\n");
        s.append("    let hb: u64 = content.id_hash(\"marrow_test\", \"plasma_blade\")\n");
        s.append("    let ha: u64 = content.id_hash(\"marrow_test\", \"quantum_apple\")\n");
        s.append("    let find_ok: u8 = if content.find_item(mcnt.view_of(), hb) is .Some(_) && content.find_item(mcnt.view_of(), ha) is .Some(_) { 1u8 } else { 0u8 }\n");
        s.append("    let emb_len: u32 = content.mcnt_msh2_slice(mcnt.view_of()).len().to_u32()\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c3_mcnt.bin\", mcnt.view_of())?\n");
        s.append("    let bx_def: content.BlockDef = content.BlockDef {\n");
        s.append("        id_hash: 0u64, name_off: 0u32, name_len: 0u32,\n");
        s.append("        hardness: 1.5f32, blast_res: 6.0f32, light_level: 0u8, min_tool_tier: 0u8,\n");
        s.append("        tool_kind_mask: content.TOOL_PICKAXE, render_layer: 0u8,\n");
        s.append("        flags: content.BLK_OPAQUE, state_bits: 0u16,\n");
        s.append("        model_id: 0u32, loot_table_id: 0u32, map_color: 0u32,\n");
        s.append("    }\n");
        s.append("    let cb_x1: content.ContentPackBuilder = content.ContentPackBuilder.new()\n");
        s.append("    content.ContentPackBuilder.add_block(mut cb_x1, \"marrow_test\", \"legacy_blk\", bx_def)\n");
        s.append("    let ex1: content.BlockExtras = content.block_extras_default()\n");
        s.append("    ex1.flags = content.MBLX_RANDOM_TICKS | content.MBLX_DYNAMIC_SHAPE\n");
        s.append("    ex1.flags_hi = 0u32\n");
        s.append("    ex1.bounce_other = 0.75f32\n");
        s.append("    ex1.clone_item_hash = 0x0102_0304_0506_0708u64\n");
        s.append("    let _: bool = content.ContentPackBuilder.set_block_extras(mut cb_x1, \"marrow_test\", \"legacy_blk\", ex1)\n");
        s.append("    let mcnt_x1: Vec<u8> = content.ContentPackBuilder.finish(move cb_x1)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c4_mblx_v1.bin\", mcnt_x1.view_of())?\n");
        s.append("    let cb_x2: content.ContentPackBuilder = content.ContentPackBuilder.new()\n");
        s.append("    content.ContentPackBuilder.add_block(mut cb_x2, \"enderio\", \"clear_glass_a\", bx_def)\n");
        s.append("    content.ContentPackBuilder.add_block(mut cb_x2, \"enderio\", \"wild_crop\", bx_def)\n");
        s.append("    let ex2a: content.BlockExtras = content.block_extras_default()\n");
        s.append("    ex2a.desc_key = \"block.enderio.clear_glass\"\n");
        s.append("    let _: bool = content.ContentPackBuilder.set_block_extras(mut cb_x2, \"enderio\", \"clear_glass_a\", ex2a)\n");
        s.append("    let ex2b: content.BlockExtras = content.block_extras_default()\n");
        s.append("    ex2b.flags = content.MBLX_RANDOM_TICKS\n");
        s.append("    ex2b.support_rule = content.SUPPORT_TAG_BELOW\n");
        s.append("    ex2b.support_tag = \"minecraft:dirt\"\n");
        s.append("    let _: bool = content.ContentPackBuilder.set_block_extras(mut cb_x2, \"enderio\", \"wild_crop\", ex2b)\n");
        s.append("    let mcnt_x2: Vec<u8> = content.ContentPackBuilder.finish(move cb_x2)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c4_mblx_v2.bin\", mcnt_x2.view_of())?\n");
        s.append("    let cb_v1: content.ContentPackBuilder = content.ContentPackBuilder.new()\n");
        s.append("    content.ContentPackBuilder.add_villager_profession(mut cb_v1, \"aa\", \"engineer\", \"aa:engineer\", \"\", \"\", \"1=aa:engineer/level_1\")\n");
        s.append("    let mcnt_v1: Vec<u8> = content.ContentPackBuilder.finish(move cb_v1)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c4_mvpr_v1.bin\", mcnt_v1.view_of())?\n");
        s.append("    let cb_v2: content.ContentPackBuilder = content.ContentPackBuilder.new()\n");
        s.append("    content.ContentPackBuilder.add_villager_profession(mut cb_v2, \"aa\", \"engineer\", \"aa:engineer\", \"\", \"\", \"\")\n");
        s.append("    content.ContentPackBuilder.add_villager_profession(mut cb_v2, \"modern_industrialization\", \"industrialist\", \"modern_industrialization:forge_hammer\", \"minecraft:entity.villager.work_toolsmith\", \"entity.minecraft.villager.industrialist\", \"1=modern_industrialization:industrialist/level_1\")\n");
        s.append("    let _: bool = content.ContentPackBuilder.set_villager_hero_gift(mut cb_v2, \"modern_industrialization\", \"industrialist\", \"modern_industrialization:gameplay/hero_of_the_village/industrialist_gift\")\n");
        s.append("    let mcnt_v2: Vec<u8> = content.ContentPackBuilder.finish(move cb_v2)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c4_mvpr_v2.bin\", mcnt_v2.view_of())?\n");
        s.append("    let cb_ap1: content.ContentPackBuilder = content.ContentPackBuilder.new()\n");
        s.append("    content.ContentPackBuilder.set_block_anim_particle(mut cb_ap1, \"dt\", \"cherry_leaves\", \"minecraft:cherry_leaves\", 0.1f32, content.BLOCK_ANIM_PARTICLE_BELOW)\n");
        s.append("    let mcnt_ap1: Vec<u8> = content.ContentPackBuilder.finish(move cb_ap1)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c4_mbap_v1.bin\", mcnt_ap1.view_of())?\n");
        s.append("    let cb_ap2: content.ContentPackBuilder = content.ContentPackBuilder.new()\n");
        s.append("    content.ContentPackBuilder.set_block_anim_particle_if(mut cb_ap2, \"quartzelv\", \"elevator\", \"minecraft:reverse_portal\", 1.0f32, 0u32, \"displayParticles\")\n");
        s.append("    content.ContentPackBuilder.set_block_anim_particle_if(mut cb_ap2, \"quartzelv\", \"prefixed\", \"minecraft:reverse_portal\", 0.5f32, 0u32, \"quartzelv.already\")\n");
        s.append("    content.ContentPackBuilder.set_block_anim_particle_if(mut cb_ap2, \"quartzelv\", \"sectioned\", \"minecraft:reverse_portal\", 0.25f32, 0u32, \"client.sparkles\")\n");
        s.append("    content.ContentPackBuilder.set_block_anim_particle(mut cb_ap2, \"quartzelv\", \"always_on\", \"minecraft:smoke\", 0.5f32, 0u32)\n");
        s.append("    let mcnt_ap2: Vec<u8> = content.ContentPackBuilder.finish(move cb_ap2)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c4_mbap_v2.bin\", mcnt_ap2.view_of())?\n");
        s.append("    let cb_fb: content.ContentPackBuilder = content.ContentPackBuilder.new()\n");
        s.append("    content.ContentPackBuilder.add_block_with_base(mut cb_fb, \"marrow_test\", \"dust\", bx_def, content.BlockBase.falling())\n");
        s.append("    content.ContentPackBuilder.add_block_with_base(mut cb_fb, \"marrow_test\", \"silt\", bx_def, content.BlockBase.falling_colored(0x00DBD3A0u32))\n");
        s.append("    content.ContentPackBuilder.add_block_with_base(mut cb_fb, \"marrow_test\", \"ash\", bx_def, content.BlockBase.falling_colored(0x000000u32))\n");
        s.append("    content.ContentPackBuilder.add_block_with_base(mut cb_fb, \"marrow_test\", \"sign\", bx_def, content.BlockBase.standing_sign_colored(\"minecraft:oak\", 1u8))\n");
        s.append("    let mcnt_fb: Vec<u8> = content.ContentPackBuilder.finish(move cb_fb)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c4_mblb_falling.bin\", mcnt_fb.view_of())?\n");
        s.append("    let c4m: Vec<u8> = Vec.new<u8>()\n");
        s.append("    prim.push_u32_le(mut c4m, content.STRIDE_ITEM)\n");
        s.append("    prim.push_u64_le(mut c4m, hb)\n");
        s.append("    prim.push_u64_le(mut c4m, ha)\n");
        s.append("    c4m.push(dig_ok)\n");
        s.append("    c4m.push(find_ok)\n");
        s.append("    c4m.push(msh2_ok)\n");
        s.append("    prim.push_u32_le(mut c4m, emb_len)\n");
        s.append("    prim.push_u32_le(mut c4m, content.MBLX_FLAGS_MASK)\n");
        s.append("    prim.push_u32_le(mut c4m, content.MBLX_FLAGS_HI_MASK)\n");
        s.append("    c4m.push(content.BLOCK_BASE_FALLING)\n");
        s.append("    c4m.push(content.BLOCK_BASE_MAX)\n");
        s.append("    c4m.push(content.BLOCK_BASE_FALLING_DUST_COLOR_SET)\n");
        s.append("    prim.push_u32_le(mut c4m, content.BLOCK_BASE_DUST_COLOR_MAX)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c4_meta.bin\", c4m.view_of())?\n\n");

        // ---- C5 pack.mcmeta ----
        s.append("    let c5f: Vec<u8> = Vec.new<u8>()\n");
        s.append("    prim.push_u32_le(mut c5f, prim.McRuleset.Mc1_7_10.pack_format())\n");
        s.append("    prim.push_u32_le(mut c5f, prim.McRuleset.Mc1_21_1.pack_format())\n");
        s.append("    prim.push_u32_le(mut c5f, prim.McRuleset.Mc26_1_2.pack_format())\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c5_formats.bin\", c5f.view_of())?\n");
        s.append("    let din: Vec<u8> = std.sys.Fs.read(\"io/c5_descs.bin\")?\n");
        s.append("    let dcnt: u64 = std.bytes.load_u32_le(din.view_of(), 0u64).to_u64()\n");
        s.append("    let rules: [prim.McRuleset; 3] = [prim.McRuleset.Mc1_7_10, prim.McRuleset.Mc1_21_1, prim.McRuleset.Mc26_1_2]\n");
        s.append("    let c5o: Vec<u8> = Vec.new<u8>()\n");
        s.append("    prim.push_u32_le(mut c5o, (dcnt * 3u64).to_u32())\n");
        s.append("    let rv: u64 = 0u64\n");
        s.append("    while rv < 3u64 {\n");
        s.append("        let dp: u64 = 4u64\n");
        s.append("        let di: u64 = 0u64\n");
        s.append("        while di < dcnt {\n");
        s.append("            let dlen: u64 = std.bytes.load_u32_le(din.view_of(), dp).to_u64()\n");
        s.append("            dp += 4u64\n");
        s.append("            let dstr: str = std.text.from_utf8_lossy(din.view_of()[dp..dp + dlen])\n");
        s.append("            dp += dlen\n");
        s.append("            let js: str = pack.pack_mcmeta_json(dstr, rules[rv])\n");
        s.append("            let jb: [u8] = js\n");
        s.append("            prim.push_u32_le(mut c5o, jb.len().to_u32())\n");
        s.append("            append_slice(mut c5o, jb)\n");
        s.append("            di += 1u64\n");
        s.append("        }\n");
        s.append("        rv += 1u64\n");
        s.append("    }\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c5_mcmeta_blood.bin\", c5o.view_of())?\n\n");

        // ---- C6 DualRingHeader + ABI schema hash ----
        s.append("    let dh: wire.DualRingHeader = wire.DualRingHeader {\n");
        s.append("        head: 14u64, pad_head: [0u8; 56],\n");
        s.append("        tail: 14u64, pad_tail: [0u8; 56],\n");
        s.append("        cap: 256u64, dropped: 1u64, pad_meta: [0u8; 48],\n");
        s.append("    }\n");
        s.append("    let hb6: Vec<u8> = Vec.filled<u8>(wire.RING_HEADER_BYTES, 0u8)\n");
        s.append("    wire.put_u64_le(mut hb6.view_of_mut(), wire.RING_OFF_HEAD, dh.head)\n");
        s.append("    wire.put_u64_le(mut hb6.view_of_mut(), wire.RING_OFF_TAIL, dh.tail)\n");
        s.append("    wire.put_u64_le(mut hb6.view_of_mut(), wire.RING_OFF_CAP, dh.cap)\n");
        s.append("    wire.put_u64_le(mut hb6.view_of_mut(), wire.RING_OFF_DROPPED, dh.dropped)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c6_hdr_blood.bin\", hb6.view_of())?\n");

        s.append("    let hi6: Vec<u8> = Vec.filled<u8>(192u64 + 256u64, 0u8)\n");
        s.append("    let _: bool = chunk.ingest_ring_init(mut hi6.view_of_mut(), 256u64)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c6_hdr_init_blood.bin\", hi6.view_of()[0u64..192u64])?\n");

        s.append("    let jh6: Vec<u8> = std.sys.Fs.read(\"io/c6_hdr_java.bin\")?\n");
        s.append("    let jh_ok: bool = jh6.len() == 192u64\n");
        s.append("        && wire.get_u64_le(jh6.view_of(), wire.RING_OFF_HEAD) == 14u64\n");
        s.append("        && wire.get_u64_le(jh6.view_of(), wire.RING_OFF_TAIL) == 14u64\n");
        s.append("        && wire.get_u64_le(jh6.view_of(), wire.RING_OFF_CAP) == 256u64\n");
        s.append("        && wire.get_u64_le(jh6.view_of(), wire.RING_OFF_DROPPED) == 1u64\n");
        s.append("    if jh_ok {\n");
        s.append("        let zi: u64 = 0u64\n");
        s.append("        while zi < 192u64 {\n");
        s.append("            let in_field: bool = (zi < 8u64) || (zi >= 64u64 && zi < 72u64) || (zi >= 128u64 && zi < 144u64)\n");
        s.append("            if !in_field && jh6[zi] != 0u8 { jh_ok = false }\n");
        s.append("            zi += 1u64\n");
        s.append("        }\n");
        s.append("    }\n");
        s.append("    let schema: wire.AbiSchema = wire.canonical_abi_schema()\n");
        s.append("    let shash: u64 = wire.compute_abi_schema_hash(schema)\n");
        s.append("    let c6: Vec<u8> = Vec.new<u8>()\n");
        s.append("    prim.push_u64_le(mut c6, wire.RING_CACHE_LINE_BYTES)\n");
        s.append("    prim.push_u64_le(mut c6, wire.RING_OFF_HEAD)\n");
        s.append("    prim.push_u64_le(mut c6, wire.RING_OFF_TAIL)\n");
        s.append("    prim.push_u64_le(mut c6, wire.RING_OFF_CAP)\n");
        s.append("    prim.push_u64_le(mut c6, wire.RING_OFF_DROPPED)\n");
        s.append("    prim.push_u64_le(mut c6, wire.RING_HEADER_BYTES)\n");
        s.append("    prim.push_u64_le(mut c6, std.mem.size_of<wire.DualRingHeader>())\n");
        s.append("    prim.push_u64_le(mut c6, std.mem.align_of<wire.DualRingHeader>())\n");
        s.append("    prim.push_u64_le(mut c6, shash)\n");
        s.append("    prim.push_u16_le(mut c6, wire.ABI_SCHEMA_VERSION)\n");
        s.append("    c6.push(if jh_ok { 1u8 } else { 0u8 })\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c6_wire.bin\", c6.view_of())?\n");
        s.append("    // Contract 7: CMD_SYNTH_MOUSE + QUERY_SHADER_STATE + HF_DEPTHTEX1_FBO\n");
        s.append("    let c7: Vec<u8> = Vec.new<u8>()\n");
        s.append("    prim.push_u16_le(mut c7, wire.CMD_SYNTH_MOUSE)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_SYNTH_MOUSE_BYTES)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_SYNTH_MOUSE_OFF_X)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_SYNTH_MOUSE_OFF_Y)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_SYNTH_MOUSE_OFF_BUTTON)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_SYNTH_MOUSE_OFF_ACTION)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_SYNTH_MOUSE_OFF_PAD)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_SYNTH_MOUSE_OFF_FLAGS)\n");
        s.append("    c7.push(wire.SYNTH_MOUSE_BUTTON_LEFT)\n");
        s.append("    c7.push(wire.SYNTH_MOUSE_BUTTON_RIGHT)\n");
        s.append("    c7.push(wire.SYNTH_MOUSE_BUTTON_MIDDLE)\n");
        s.append("    c7.push(wire.SYNTH_MOUSE_ACTION_UP)\n");
        s.append("    c7.push(wire.SYNTH_MOUSE_ACTION_DOWN)\n");
        s.append("    c7.push(wire.SYNTH_MOUSE_ACTION_MOVE)\n");
        s.append("    prim.push_u32_le(mut c7, wire.SYNTH_MOUSE_FLAG_FRAMEBUFFER)\n");
        s.append("    prim.push_u64_le(mut c7, wire.QUERY_SHADER_STATE)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STATE_STAGE_COUNT)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STATE_WIRE_BYTES)\n");
        s.append("    c7.push(wire.SHADER_STATE_FLAG_SHADOW)\n");
        s.append("    c7.push(wire.SHADER_STATE_FLAG_GBUFFERS)\n");
        s.append("    c7.push(wire.SHADER_STATE_FLAG_DEPTH_SNAPSHOT)\n");
        s.append("    c7.push(wire.SHADER_STATE_FLAG_SUPPRESS_CLOUDS)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STATE_OFF_ENABLED)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STATE_OFF_FLAGS)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STATE_OFF_SHADOW_RES)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STATE_OFF_GBUFFER_FBO)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STATE_OFF_SHADOW_FBO)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STATE_OFF_DEPTHTEX1)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STATE_OFF_STAGE_PROGRAMS)\n");
        s.append("    prim.push_u64_le(mut c7, wire.HF_DEPTHTEX1_FBO)\n");
        s.append("    prim.push_u64_le(mut c7, wire.HF_OUT_RIGHT_EXCL_X)\n");
        s.append("    prim.push_u64_le(mut c7, wire.HF_TERRAIN_REQ_PASS_MASK)\n");
        s.append("    prim.push_u64_le(mut c7, wire.HF_TERRAIN_DRAW_PASS_MASK)\n");
        s.append("    prim.push_u32_le(mut c7, wire.TERRAIN_PASS_BIT_SOLID)\n");
        s.append("    prim.push_u32_le(mut c7, wire.TERRAIN_PASS_BIT_CUTOUT)\n");
        s.append("    prim.push_u32_le(mut c7, wire.TERRAIN_PASS_BIT_CUTOUT_MIPPED)\n");
        s.append("    prim.push_u32_le(mut c7, wire.TERRAIN_PASS_BIT_TRANSLUCENT)\n");
        s.append("    prim.push_u32_le(mut c7, wire.TERRAIN_PASS_BIT_TRIPWIRE)\n");
        s.append("    prim.push_u64_le(mut c7, wire.QUERY_SHADER_STAGE_FBOS)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STAGE_FBOS_COUNT)\n");
        s.append("    prim.push_u64_le(mut c7, wire.SHADER_STAGE_FBOS_BYTES)\n");
        s.append("    prim.push_u32_le(mut c7, wire.OUT_CANCEL_INTERACT)\n");
        s.append("    prim.push_u32_le(mut c7, wire.OUT_SUPPRESS_VANILLA_DROPS)\n");
        s.append("    prim.push_u32_le(mut c7, wire.OUT_TEXT_INPUT)\n");
        s.append("    prim.push_u16_le(mut c7, wire.CMD_COMPONENT_INTERN)\n");
        s.append("    prim.push_u16_le(mut c7, wire.CMD_CHUNK_FORCE)\n");
        s.append("    prim.push_u16_le(mut c7, wire.CMD_ACT)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_CHUNK_FORCE_BYTES)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_CHUNK_FORCE_OFF_DIM)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_CHUNK_FORCE_OFF_CX)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_CHUNK_FORCE_OFF_CZ)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_CHUNK_FORCE_OFF_FORCE)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_CHUNK_FORCE_OFF_PAD)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_ACT_BYTES)\n");
        s.append("    prim.push_u64_le(mut c7, wire.CMD_ACT_TAGGED_BYTES)\n");
        s.append("    prim.push_u64_le(mut c7, wire.ABI_SCHEMA_HASH)\n");
        s.append("    prim.push_u64_le(mut c7, prim.id_hash_full(\"minecraft:base_stone_overworld\"))\n");
        s.append("    prim.push_u64_le(mut c7, prim.id_hash_full(\"minecraft:planks\"))\n");
        s.append("    prim.push_u64_le(mut c7, prim.id_hash_full(\"minecraft:doors\"))\n");
        s.append("    prim.push_u64_le(mut c7, prim.id_hash_full(\"arcana:natural_ground\"))\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c7_consts.bin\", c7.view_of())?\n");

        s.append("    let aj_canon_s: str = wire.emit_java_host_abi(schema)\n");
        s.append("    let aj_canon_b: [u8] = aj_canon_s\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c7_abi_java.txt\", aj_canon_b)?\n");

        s.append("\n");
        s.append("    let mb_all: [u8; 48] = [0xAAu8; 48]\n");
        s.append("    let _ = wire.encode_cmd_synth_mouse(wire.SynthMouseCmd { x: 128.0f32, y: 256.5f32, button: 0u8, action: 1u8, flags: 0u32 }, mut mb_all[0u64..16u64])\n");
        s.append("    let _ = wire.encode_cmd_synth_mouse(wire.SynthMouseCmd { x: std.f32.from_bits(0x8000_0000u32), y: -12.5f32, button: 1u8, action: 0u8, flags: 0xA55A0001u32 }, mut mb_all[16u64..32u64])\n");
        s.append("    let _ = wire.encode_cmd_synth_mouse(wire.SynthMouseCmd { x: 640.25f32, y: 360.75f32, button: 2u8, action: 2u8, flags: 0xFFFF_FFFFu32 }, mut mb_all[32u64..48u64])\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c7_mouse_blood.bin\", mb_all)?\n");
        s.append("    let mj: Vec<u8> = std.sys.Fs.read(\"io/c7_mouse_java.bin\")?\n");
        s.append("    let mrt: [u8; 48] = [0x55u8; 48]\n");
        s.append("    let mi7: u64 = 0u64\n");
        s.append("    while mi7 < 3u64 {\n");
        s.append("        let mo: u64 = mi7 * 16u64\n");
        s.append("        if wire.decode_cmd_synth_mouse(mj.view_of()[mo..mo + 16u64]) is .Some(dm) {\n");
        s.append("            let _ = wire.encode_cmd_synth_mouse(dm, mut mrt[mo..mo + 16u64])\n");
        s.append("        }\n");
        s.append("        mi7 += 1u64\n");
        s.append("    }\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c7_mouse_rt.bin\", mrt)?\n");

        s.append("    let sb_all: [u8; 372] = [0xAAu8; 372]\n");
        s.append("    let ss0: [i32; 27] = [0i32; 27]\n");
        s.append("    let _ = wire.encode_shader_state_wire(wire.ShaderStateWire { enabled: 0u8, flags: 0u8, shadow_res: 0u16, gbuffer_fbo: 0i32, shadow_fbo: 0i32, depthtex1: 0i32, stage_programs: ss0 }, mut sb_all[0u64..124u64])\n");
        s.append("    let ss1: [i32; 27] = [0i32; 27]\n");
        s.append("    let si7: u64 = 0u64\n");
        s.append("    while si7 < 27u64 {\n");
        s.append("        ss1[si7] = 100i32 + si7.to_i32() * 3i32\n");
        s.append("        si7 += 1u64\n");
        s.append("    }\n");
        s.append("    let _ = wire.encode_shader_state_wire(wire.ShaderStateWire { enabled: 1u8, flags: 7u8, shadow_res: 2048u16, gbuffer_fbo: 7i32, shadow_fbo: 11i32, depthtex1: 19i32, stage_programs: ss1 }, mut sb_all[124u64..248u64])\n");
        s.append("    let ss2: [i32; 27] = [0i32; 27]\n");
        s.append("    let imin7: i32 = -2147483647i32 - 1i32\n");
        s.append("    let imax7: i32 = 2147483647i32\n");
        s.append("    si7 = 0u64\n");
        s.append("    while si7 < 27u64 {\n");
        s.append("        ss2[si7] = if (si7 & 1u64) == 0u64 { imin7 + si7.to_i32() } else { imax7 - si7.to_i32() }\n");
        s.append("        si7 += 1u64\n");
        s.append("    }\n");
        s.append("    let st2_b: wire.ShaderStateWire = wire.ShaderStateWire { enabled: 0xFFu8, flags: 0xA5u8, shadow_res: 0xFFFFu16, gbuffer_fbo: -1i32, shadow_fbo: imin7, depthtex1: imax7, stage_programs: ss2 }\n");
        s.append("    let _ = wire.encode_shader_state_wire(st2_b, mut sb_all[248u64..372u64])\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c7_shader_blood.bin\", sb_all)?\n");
        s.append("    let sj: Vec<u8> = std.sys.Fs.read(\"io/c7_shader_java.bin\")?\n");
        s.append("    let srt: [u8; 372] = [0x55u8; 372]\n");
        s.append("    si7 = 0u64\n");
        s.append("    while si7 < 3u64 {\n");
        s.append("        let so: u64 = si7 * 124u64\n");
        s.append("        if wire.decode_shader_state_wire(sj.view_of()[so..so + 124u64]) is .Some(ds) {\n");
        s.append("            let _ = wire.encode_shader_state_wire(ds, mut srt[so..so + 124u64])\n");
        s.append("        }\n");
        s.append("        si7 += 1u64\n");
        s.append("    }\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c7_shader_rt.bin\", srt)?\n");
        s.append("    let rej: Vec<u8> = Vec.new<u8>()\n");
        s.append("    let z0: [u8; 0] = []\n");
        s.append("    let z15: [u8; 15] = [0u8; 15]\n");
        s.append("    let z17: [u8; 17] = [0u8; 17]\n");
        s.append("    let z123: [u8; 123] = [0u8; 123]\n");
        s.append("    let z125: [u8; 125] = [0u8; 125]\n");
        s.append("    let dm0: wire.SynthMouseCmd = wire.SynthMouseCmd { x: 0.0f32, y: 0.0f32, button: 0u8, action: 0u8, flags: 0u32 }\n");
        s.append("    rej.push(if wire.encode_cmd_synth_mouse(dm0, mut z0) == 0u64 { 1u8 } else { 0u8 })\n");
        s.append("    rej.push(if wire.encode_cmd_synth_mouse(dm0, mut z15) == 0u64 { 1u8 } else { 0u8 })\n");
        s.append("    rej.push(if wire.decode_cmd_synth_mouse(z0) is .None { 1u8 } else { 0u8 })\n");
        s.append("    rej.push(if wire.decode_cmd_synth_mouse(z15) is .None { 1u8 } else { 0u8 })\n");
        s.append("    rej.push(if wire.decode_cmd_synth_mouse(z17) is .None { 1u8 } else { 0u8 })\n");
        s.append("    rej.push(if wire.encode_shader_state_wire(st2_b, mut z0) == 0u64 { 1u8 } else { 0u8 })\n");
        s.append("    rej.push(if wire.encode_shader_state_wire(st2_b, mut z123) == 0u64 { 1u8 } else { 0u8 })\n");
        s.append("    rej.push(if wire.decode_shader_state_wire(z0) is .None { 1u8 } else { 0u8 })\n");
        s.append("    rej.push(if wire.decode_shader_state_wire(z123) is .None { 1u8 } else { 0u8 })\n");
        s.append("    rej.push(if wire.decode_shader_state_wire(z125) is .None { 1u8 } else { 0u8 })\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c7_reject.bin\", rej.view_of())?\n");
        s.append("    // Contract 8: MMD2 baked-model wire constants\n");
        s.append("    let c8: Vec<u8> = Vec.new<u8>()\n");
        s.append("    prim.push_u32_le(mut c8, chunk.MMDL2_MAGIC)\n");
        s.append("    prim.push_u32_le(mut c8, chunk.MMDL2_VERSION)\n");
        s.append("    prim.push_u64_le(mut c8, chunk.MMDL2_HEADER_BYTES)\n");
        s.append("    prim.push_u64_le(mut c8, chunk.MMDL2_STATE_BYTES)\n");
        s.append("    prim.push_u64_le(mut c8, chunk.MMDL2_VARIANT_BYTES)\n");
        s.append("    prim.push_u64_le(mut c8, chunk.MMDL2_QUAD_BYTES)\n");
        s.append("    prim.push_u16_le(mut c8, chunk.MMDL2_POS_BIAS)\n");
        s.append("    prim.push_u16_le(mut c8, chunk.MMDL2_POS_SCALE)\n");
        s.append("    c8.push(chunk.MMDL2_STATE_FLAGS_MASK)\n");
        s.append("    prim.push_u32_le(mut c8, chunk.MMDL2_PACK_FLAG_NETHER_SHADE)\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c8_mmdl2_consts.bin\", c8.view_of())?\n");
        s.append("    // Contract 10: MAX_MOD_SLOTS and per-slot dispatch encoding\n");
        s.append("    let c10: Vec<u8> = Vec.new<u8>()\n");
        s.append("    prim.push_u64_le(mut c10, abi_vtable.BMOD_MAX_MOD_SLOTS.to_u64())\n");
        s.append("    prim.push_u64_le(mut c10, abi_vtable.BMOD_DISPATCH_SLOT_SHIFT)\n");
        s.append("    prim.push_u64_le(mut c10, abi_vtable.BMOD_DISPATCH_SLOT_MASK)\n");
        s.append("    prim.push_u64_le(mut c10, abi_vtable.encode_per_slot_dispatch_arg(300u32, 1u64 << 2u64))\n");
        s.append("    prim.push_u64_le(mut c10, abi_vtable.encode_per_slot_dispatch_arg(300u32, 1u64 << 48u64))\n");
        s.append("    prim.push_u64_le(mut c10, abi_vtable.encode_per_slot_dispatch_arg(1023u32, 1u64 << 2u64))\n");
        s.append("    prim.push_u64_le(mut c10, abi_vtable.encode_per_slot_dispatch_arg(1023u32, 1u64 << 48u64))\n");
        s.append("    std.sys.Fs.write_atomic(\"io/c10_slot_cap.bin\", c10.view_of())?\n");
        s.append("        if dump_c7_chunk_force() && dump_c9_net_consts() { 0u8 } else { 2u8 }\n");
        s.append("    } catch {\n");
        s.append("        std.sys.IoError { .. } => 2u8,\n");
        s.append("    }\n");
        s.append("}\n\n");

        s.append("pub fn main() -> u8 {\n");
        s.append("    provide {\n");
        s.append("        std.sys.SystemFs,\n");
        s.append("        std.sys.SystemStdio,\n");
        s.append("    } {\n");
        s.append("        run_all()\n");
        s.append("    }\n");
        s.append("}\n");
        return s.toString();
    }

    // -------------------------------------------------------------------------
    // Packing & binary helpers
    // -------------------------------------------------------------------------

    private static long[] packSimpleBitStorage(int[] values, int bpe) {
        int epl = 64 / bpe;
        int nLongs = (values.length + epl - 1) / epl;
        long[] out = new long[nLongs];
        long mask = (1L << bpe) - 1L;
        for (int i = 0; i < values.length; i++) {
            int wi = i / epl;
            int lane = i - wi * epl;
            out[wi] |= (((long) values[i]) & mask) << (lane * bpe);
        }
        return out;
    }

    private static int countNonZero(int[] arr) {
        int c = 0;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] != 0) {
                c++;
            }
        }
        return c;
    }

    private static byte[] dumpRegion(OffHeapRegion region) {
        byte[] out = new byte[(int) region.byteSize()];
        region.getBytes(0L, out, 0, out.length);
        return out;
    }

    private static void writeBytes(Path path, byte[] data) throws IOException {
        Files.write(path, data);
    }

    private static void writeIntsLe(Path path, int[] arr) throws IOException {
        byte[] out = new byte[arr.length * 4];
        for (int i = 0; i < arr.length; i++) {
            putU32Le(out, i * 4, arr[i]);
        }
        Files.write(path, out);
    }

    private static void writeLongsLe(Path path, long[] arr) throws IOException {
        byte[] out = new byte[arr.length * 8];
        for (int i = 0; i < arr.length; i++) {
            putI64Le(out, i * 8, arr[i]);
        }
        Files.write(path, out);
    }

    private static void writeU32Le(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    private static void putU16Le(byte[] dst, int off, int v) {
        dst[off] = (byte) (v & 0xFF);
        dst[off + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void putU32Le(byte[] dst, int off, int v) {
        dst[off] = (byte) (v & 0xFF);
        dst[off + 1] = (byte) ((v >>> 8) & 0xFF);
        dst[off + 2] = (byte) ((v >>> 16) & 0xFF);
        dst[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void putI64Le(byte[] dst, int off, long v) {
        for (int i = 0; i < 8; i++) {
            dst[off + i] = (byte) ((v >>> (i * 8)) & 0xFFL);
        }
    }

    private static int le16u(byte[] src, int off) {
        return (src[off] & 0xFF) | ((src[off + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] src, int off) {
        return (src[off] & 0xFF)
            | ((src[off + 1] & 0xFF) << 8)
            | ((src[off + 2] & 0xFF) << 16)
            | ((src[off + 3] & 0xFF) << 24);
    }

    private static long le64(byte[] src, int off) {
        long v = 0L;
        for (int i = 0; i < 8; i++) {
            v |= (src[off + i] & 0xFFL) << (i * 8);
        }
        return v;
    }

    // -------------------------------------------------------------------------
    // Assertion & mismatch reporting helpers
    // -------------------------------------------------------------------------

    private static void check(boolean cond, String label) {
        if (cond) {
            passed++;
        } else {
            fail(label + ": assertion failed");
        }
    }

    private static void checkEq(long expected, long actual, String label) {
        if (expected == actual) {
            passed++;
        } else {
            fail(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkEqHex32(int bloodVal, int javaVal, String label) {
        if (bloodVal == javaVal) {
            passed++;
        } else {
            fail(label + ": Blood=" + String.format(Locale.ROOT, "0x%08X", Integer.valueOf(bloodVal))
                + " Java=" + String.format(Locale.ROOT, "0x%08X", Integer.valueOf(javaVal)));
        }
    }

    private static void checkEqHex64(long bloodVal, long javaVal, String label) {
        if (bloodVal == javaVal) {
            passed++;
        } else {
            fail(label + ": Blood=" + String.format(Locale.ROOT, "0x%016X", Long.valueOf(bloodVal))
                + " Java=" + String.format(Locale.ROOT, "0x%016X", Long.valueOf(javaVal)));
        }
    }

    private static void checkBytesEq(String label, byte[] bloodBytes, byte[] javaBytes) {
        if (Arrays.equals(bloodBytes, javaBytes)) {
            passed++;
            return;
        }
        int min = Math.min(bloodBytes.length, javaBytes.length);
        int firstDiff = -1;
        int diffCount = 0;
        for (int i = 0; i < min; i++) {
            if (bloodBytes[i] != javaBytes[i]) {
                if (firstDiff < 0) {
                    firstDiff = i;
                }
                diffCount++;
            }
        }
        diffCount += Math.abs(bloodBytes.length - javaBytes.length);
        if (firstDiff >= 0) {
            fail(label + ": " + diffCount + " byte(s) differ (len Blood=" + bloodBytes.length
                + ", Java=" + javaBytes.length + "); first diff at offset 0x"
                + Integer.toHexString(firstDiff) + " (" + firstDiff + "): Blood="
                + String.format(Locale.ROOT, "0x%02X", Integer.valueOf(bloodBytes[firstDiff] & 0xFF))
                + " Java="
                + String.format(Locale.ROOT, "0x%02X", Integer.valueOf(javaBytes[firstDiff] & 0xFF)));
        } else {
            fail(label + ": length mismatch at offset 0x" + Integer.toHexString(min)
                + " (" + min + "): Blood=" + bloodBytes.length + " B, Java=" + javaBytes.length + " B");
        }
    }

    private static void fail(String msg) {
        failed++;
        failures.add(msg);
        System.err.println("  FAIL: " + msg);
    }

    // -------------------------------------------------------------------------
    // Process & filesystem discovery helpers (zero hardcoded user paths)
    // -------------------------------------------------------------------------

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static Path findRepoRoot() {
        Path cur = Paths.get("").toAbsolutePath();
        while (cur != null) {
            if (Files.isRegularFile(cur.resolve("workspace.blood"))
                && Files.isRegularFile(cur.resolve("packages").resolve("core").resolve("wire").resolve("abi_schema.blood"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return null;
    }

    private static Path findBloodExecutable(Path repoRoot) throws IOException {
        String env = System.getenv("MARROW_BLOOD");
        if (env != null && !env.trim().isEmpty()) {
            Path p = Paths.get(env.trim());
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        List<Path> roots = new ArrayList<Path>();
        if (repoRoot != null) {
            roots.add(repoRoot);
            Path dotGit = repoRoot.resolve(".git");
            if (Files.isRegularFile(dotGit)) {
                String line = new String(Files.readAllBytes(dotGit), StandardCharsets.UTF_8).trim();
                if (line.startsWith("gitdir:")) {
                    Path gitDir = repoRoot.resolve(line.substring("gitdir:".length()).trim()).normalize();
                    Path commonFile = gitDir.resolve("commondir");
                    if (Files.isRegularFile(commonFile)) {
                        String rel = new String(Files.readAllBytes(commonFile), StandardCharsets.UTF_8).trim();
                        Path commonDir = gitDir.resolve(rel).normalize();
                        if (commonDir.getParent() != null) {
                            roots.add(commonDir.getParent());
                        }
                    }
                }
            }
        }
        boolean win = isWindows();
        for (int i = 0; i < roots.size(); i++) {
            Path r = roots.get(i);
            Path[] candidates = win
                ? new Path[] {
                    r.resolve(".toolchain").resolve("blood-win").resolve("bin").resolve("blood.exe"),
                    r.resolve(".toolchain").resolve("blood").resolve("blood"),
                    r.resolve(".toolchain").resolve("blood").resolve("bin").resolve("blood")
                }
                : new Path[] {
                    r.resolve(".toolchain").resolve("blood").resolve("blood"),
                    r.resolve(".toolchain").resolve("blood").resolve("bin").resolve("blood"),
                    r.resolve(".toolchain").resolve("blood-win").resolve("bin").resolve("blood.exe")
                };
            for (int c = 0; c < candidates.length; c++) {
                if (Files.isRegularFile(candidates[c])) {
                    return candidates[c];
                }
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            String name = win ? "blood.exe" : "blood";
            String[] dirs = pathEnv.split(File.pathSeparator);
            for (int i = 0; i < dirs.length; i++) {
                if (dirs[i].isEmpty()) {
                    continue;
                }
                Path cand = Paths.get(dirs[i]).resolve(name);
                if (Files.isRegularFile(cand)) {
                    return cand;
                }
            }
        }
        return null;
    }

    private static void copyTree(final Path src, final Path dst) throws IOException {
        Files.walkFileTree(src, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(dst.resolve(src.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, dst.resolve(src.relativize(file)), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteRecursive(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            System.err.println("[CrossLangWireTest] cleanup failed for " + root + ": " + e);
        }
    }
}