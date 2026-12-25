package com.marrow.hostcore;

import com.marrow.hostcore.Msh2ShapeReader.QuarterBox;
import com.marrow.hostcore.PortMirrorContainer.ChangeListener;
import com.marrow.hostcore.PortMirrorContainer.Slot;
import com.marrow.hostcore.PortMirrorContainer.Store;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.CRC32;

/**
 * Self-contained pure Java 8 test suite verifying {@link Msh2ShapeReader},
 * {@link PortMirrorContainer}, {@link WorldIdMap17}, and {@link ItemDef88} against real
 * golden binary blobs emitted by {@code packages/game/content}, {@code packages/core/save},
 * and {@code packages/engine/world_mirror}.
 */
public final class ProxyHelpersTest {
    private static int passed;

    // Golden MSH2 v1 blob emitted by content.Msh2Builder (10 entries, 21 QuarterBoxes).
    private static final String GOLDEN_MSH2_HEX =
            "4d534832010000000a0000001500000000000000ffff000000000000010000000700000000000000"
            + "01000000030000000700000001000000040000000300000007000000020000000700000003000000"
            + "07000000030000000a00000003000000070000000300010000000000000000000700000004000000"
            + "0d000000030000000700000005000000100000000300000007000000ffff02001300000001000000"
            + "010000803f0001001400000001000000e0ff0000fcff6000410044001400f8ff14002c00faff2c00"
            + "1500faff15002b0000002b001a0004001a002600050026001400460014002c0048002c0015004000"
            + "15002b0046002b001a003b001a0026003c00260014001400f8ff2c002c00faff15001500faff2b00"
            + "2b0000001a001a0004002600260005001400140046002c002c0048001500150040002b002b004600"
            + "1a001a003b00260026003c00f8ff14001400faff2c002c00faff1500150000002b002b0004001a00"
            + "1a0005002600260046001400140048002c002c0040001500150046002b002b003b001a001a003c00"
            + "26002600100010001000300030003000080000000800380020003800c7dad9e2";

    // Golden 36 (fromFace, toFace) QuarterBox rotations emitted by content.quarter_box_rotate_facing
    // for QuarterBox(-12, 7, 19, 29, 51, 83).
    private static final String GOLDEN_ROT36_HEX =
            "f4ff070013001d0033005300f4ff0d00edff1d0039002d00f4ffedff07001d002d0033002300edff"
            + "0d004c002d0039000700edff230033002d004c000d00edfff4ff39002d001d00f4ff0d00edff1d00"
            + "39002d00f4ff070013001d0033005300f4ff13000d001d00530039002300130007004c0053003300"
            + "0d0013002300390053004c0007001300f4ff330053001d00f4ff13000d001d0053003900f4ffedff"
            + "07001d002d003300f4ff070013001d003300530023000700edff4c0033002d001300070023005300"
            + "33004c00edff0700f4ff2d0033001d002300edff0d004c002d0039002300130007004c0053003300"
            + "23000700edff4c0033002d00f4ff070013001d0033005300edff0700f4ff2d0033001d0013000700"
            + "2300530033004c00edfff4ff0d002d001d003900edff230007002d004c003300edff0700f4ff2d00"
            + "33001d00130007002300530033004c00f4ff070013001d003300530023000700edff4c0033002d00"
            + "130023000d0053004c0039001300f4ff070053001d003300130007002300530033004c00edff0700"
            + "f4ff2d0033001d0023000700edff4c0033002d00f4ff070013001d0033005300";

    // Golden MCNT v1 blob emitted by content.ContentPackBuilder with an ItemDef and embedded MSH2.
    private static final String GOLDEN_MCNT_HEX =
            "544e434d0100000005000000100000002802000000000000c80100002f000000fd82a0614ef5c107"
            + "36b0f4af11731132877a35594769a5c6d0aef07d156a444340010000010000003000000000000000"
            + "700100000100000058000000f8010000000000000000000038000000000000000000000000000000"
            + "30000000000000000000000000000000380000000000000000000000000000002800000000000000"
            + "00000000000000002000000000000000000000000000000020000000000000000000000000000000"
            + "28000000000000000000000000000000280000000000000000000000000000004000000000000000"
            + "00000000000000003000000000000000000000000000000020000000000000000000000000000000"
            + "20000000000000000000000000000000380000000000000000000000000000002000000000000000"
            + "14a03bb36a0c2102180000001700000000006040000040410702010001000001210000002a000000"
            + "09000000996633ffc7a00f5d95d06835000000001800000010001900001000000303040200004841"
            + "9a9919c000001c4100000041000060400000803e0e0000000000e03f07000000f0debc9a78563412"
            + "4d000000eeffc0000500000000000000656e646572696f3a6461726b5f737465656c5f706c617465"
            + "6c61736572696f3a6c617365725f636f6e6e6563746f72004d534832010000000100000001000000"
            + "0000000002000000000000000100000014001400f8ff2c002c00faffe4a76d7c";

    // Golden MTLV registry_remap.msav blob emitted by save.WorldIdMap17.encode.
    private static final String GOLDEN_REMAP17_HEX =
            "4d544c560100010001000bc8000000010003b0000000020003ff0f0000030003b400000004000b23"
            + "00000001000a15000000656e646572696f3a616c6c6f795f736d656c746572020003b00000000400"
            + "0b2400000001000a120000006c61736572696f3a6c617365725f6e6f6465020003b1000000030008"
            + "0104000b2900000001000a1b0000006d656b616e69736d3a656e726963686d656e745f6368616d62"
            + "6572020003b200000004000b2700000001000a19000000726566696e656473746f726167653a636f"
            + "6e74726f6c6c6572020003b300000002000b5e00000001000300100000020003ff7c000003000302"
            + "10000004000b1c00000001000a0e000000656e646572696f3a7772656e6368020003001000000400"
            + "0b1f00000001000a110000006c61736572696f3a636172645f6974656d0200030110000003000b47"
            + "00000001000302000000020003ffff00000300030300000004000b2b00000001000a1d000000656e"
            + "646572696f3a6e75747269656e745f64697374696c6c6174696f6e0200030200000004000b3f0000"
            + "00010003c8000000020003ffff0000030003c900000004000b2300000001000a15000000656e6465"
            + "72696f3a656e6465726d616e5f68656164020003c800000005000b3c000000010003280000000200"
            + "037f0000000300032900000004000b2000000001000a120000006d6172726f773a636166c3a95f67"
            + "726f7665020003280000006becdbf4";

    // Golden 40-byte PortSlotDesc emitted by world_mirror.encode_port_slot_le.
    private static final String GOLDEN_PORTSLOT_HEX =
            "1b00010303000000efbeaddebebafeca40e201000000000040420f0000000000efcdab0063000000";

    private ProxyHelpersTest() {
    }

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors();
        testMsh2GoldenAndLookup();
        testMsh2Rotations36();
        testMsh2TamperAndValidation();
        testMsh2FromMcnt();
        testPortMirrorContainer();
        testPortMirrorSyncSlotPreservesDirty();
        testPortMirrorConservesItemsUnderRandomTransfers();
        testPortMirrorBoundsAndSlotEquality();
        testItemDef88GoldenAndAll88Bytes();
        testPortFallbackAndOversizedIdFile();
        System.out.println("[ProxyHelpersTest] PASS (" + passed + " checks)");
    }

    private static void testMsh2GoldenAndLookup() {
        Msh2ShapeReader empty = Msh2ShapeReader.empty();
        check(empty.entryCount() == 0, "empty entryCount == 0");
        check(empty.boxCount() == 0, "empty boxCount == 0");
        check(empty.lookup(0, 0, Msh2ShapeReader.OUTLINE) == null, "empty lookup == null");

        byte[] raw = hex(GOLDEN_MSH2_HEX);
        check(Msh2ShapeReader.verify(raw), "golden MSH2 verifies");
        Msh2ShapeReader reader = Msh2ShapeReader.parse(raw);
        check(reader.entryCount() == 10, "golden MSH2 entryCount == 10");
        check(reader.boxCount() == 21, "golden MSH2 boxCount == 21");

        // Defensive copy: mutating caller buffer after parse must not affect reader.
        raw[0] ^= 0x55;
        raw[raw.length - 1] = (byte) (raw[raw.length - 1] ^ 0xAA);

        QuarterBox baseA = QuarterBox.of(20, 20, -8, 44, 44, -6);
        QuarterBox baseB = QuarterBox.of(21, 21, -6, 43, 43, 0);
        QuarterBox baseC = QuarterBox.of(26, 26, 4, 38, 38, 5);
        for (int dir = 0; dir < Msh2ShapeReader.FACE_COUNT; dir++) {
            QuarterBox[] qbs = reader.lookupQuarterBoxes(7, dir, Msh2ShapeReader.OUTLINE);
            check(qbs != null && qbs.length == 3, "block 7 facing " + dir + " has 3 boxes");
            check(qbs[0].equals(Msh2ShapeReader.rotateFacing(baseA, Msh2ShapeReader.FACE_NORTH, dir)),
                    "block 7 box 0 facing " + dir);
            check(qbs[1].equals(Msh2ShapeReader.rotateFacing(baseB, Msh2ShapeReader.FACE_NORTH, dir)),
                    "block 7 box 1 facing " + dir);
            check(qbs[2].equals(Msh2ShapeReader.rotateFacing(baseC, Msh2ShapeReader.FACE_NORTH, dir)),
                    "block 7 box 2 facing " + dir);

            double[][] dbl = reader.lookupOutline(7, dir);
            check(dbl != null && dbl.length == 3, "block 7 double lookup facing " + dir);
            check(Arrays.equals(dbl[0], qbs[0].toBlockBox()), "block 7 double box 0 exact");
            check(Arrays.equals(dbl[1], qbs[1].toBlockBox()), "block 7 double box 1 exact");
            check(Arrays.equals(dbl[2], qbs[2].toBlockBox()), "block 7 double box 2 exact");
        }

        // Extended [-32, 96] -> [-0.5, 1.5] conversion and STATE_DEFAULT fallback.
        double[][] blk0St0 = reader.lookup(0, 0, Msh2ShapeReader.OUTLINE);
        double[][] blk0St42 = reader.lookup(0, 42, Msh2ShapeReader.OUTLINE);
        double[][] blk0Def = reader.lookup(0, Msh2ShapeReader.STATE_DEFAULT, Msh2ShapeReader.OUTLINE);
        double[] expectedBlk0 = { -0.5, 0.0, -4.0 / 64.0, 1.5, 65.0 / 64.0, 68.0 / 64.0 };
        check(blk0St0 != null && blk0St0.length == 1, "block 0 default fallback hits");
        check(Arrays.equals(blk0St0[0], expectedBlk0), "block 0 block-space [-0.5, 1.5] exact");
        check(blk0St0 == blk0St42 && blk0St0 == blk0Def, "fallback states share cached double[][]");

        // Zero cross-channel fallback.
        check(reader.lookup(0, 0, Msh2ShapeReader.COLLISION) == null, "no OUTLINE->COLLISION fallback");
        check(reader.lookup(0, 0, Msh2ShapeReader.RAYCAST) == null, "no OUTLINE->RAYCAST fallback");
        check(reader.lookup(7, 0, Msh2ShapeReader.COLLISION) == null, "block 7 state 0 COLLISION absent");
        check(!reader.hasShape(7, 0, Msh2ShapeReader.COLLISION), "hasShape false when absent");
        double[][] blk7Ray = reader.lookup(7, 0, Msh2ShapeReader.RAYCAST);
        check(blk7Ray != null && blk7Ray.length == 1, "block 7 RAYCAST hits STATE_DEFAULT");
        check(Arrays.equals(blk7Ray[0], new double[] { 0.25, 0.25, 0.25, 0.75, 0.75, 0.75 }),
                "block 7 RAYCAST box exact");

        // Explicit empty 0-box shape vs absent.
        double[][] blk7Col3 = reader.lookup(7, 3, Msh2ShapeReader.COLLISION);
        check(blk7Col3 != null && blk7Col3.length == 0, "explicit empty shape is non-null len 0");
        check(reader.hasShape(7, 3, Msh2ShapeReader.COLLISION), "hasShape true for explicit empty");
        check(reader.lookup(7, 4, Msh2ShapeReader.COLLISION) == null, "absent sibling state is null");

        // High unsigned block index 0x80000001.
        int hiBlk = 0x80000001;
        double[][] hiShape = reader.lookup(hiBlk, 63, Msh2ShapeReader.COLLISION);
        check(hiShape != null && hiShape.length == 1, "unsigned high block_idx lookup hits");
        check(Arrays.equals(hiShape[0], new double[] { 0.125, 0.0, 0.125, 0.875, 0.5, 0.875 }),
                "fromPixels high block_idx exact");
        check(reader.lookup(hiBlk, 62, Msh2ShapeReader.COLLISION) == null, "high block_idx no default");

        // Out-of-range channel / stateKey.
        check(reader.lookup(0, 0, -1) == null, "negative channel null");
        check(reader.lookup(0, 0, 3) == null, "channel 3 null");
        check(reader.lookup(0, -1, 0) == null, "negative stateKey null");
        check(reader.lookup(0, 0x10000, 0) == null, "stateKey > 0xFFFF null");

        // Cache identity, copy isolation, and clearCache.
        double[][] first = reader.lookup(7, 2, Msh2ShapeReader.OUTLINE);
        double[][] second = reader.lookup(7, 2, Msh2ShapeReader.OUTLINE);
        check(first == second, "repeated lookup returns cached reference");
        check(reader.cacheSize() > 0, "cacheSize populated");
        double[][] copy = reader.lookupCopy(7, 2, Msh2ShapeReader.OUTLINE);
        check(copy != first && copy[0] != first[0], "lookupCopy returns fresh deep copy");
        copy[0][0] = 999.0;
        check(first[0][0] != 999.0, "mutating copy does not mutate cache");
        reader.clearCache();
        check(reader.cacheSize() == 0, "clearCache resets size");
        double[][] third = reader.lookup(7, 2, Msh2ShapeReader.OUTLINE);
        check(third != first && Arrays.equals(third[0], first[0]), "re-decoded after clearCache");
    }

    private static void testMsh2Rotations36() {
        byte[] rotBytes = hex(GOLDEN_ROT36_HEX);
        check(rotBytes.length == 36 * 12, "ROT36 length is 432 bytes");
        QuarterBox asym = QuarterBox.of(-12, 7, 19, 29, 51, 83);
        double[] asymDbl = asym.toBlockBox();
        int off = 0;
        for (int ff = 0; ff < 6; ff++) {
            for (int tf = 0; tf < 6; tf++) {
                QuarterBox want = new QuarterBox(
                        le16s(rotBytes, off), le16s(rotBytes, off + 2), le16s(rotBytes, off + 4),
                        le16s(rotBytes, off + 6), le16s(rotBytes, off + 8), le16s(rotBytes, off + 10));
                off += 12;
                QuarterBox got = Msh2ShapeReader.rotateFacing(asym, ff, tf);
                check(got.equals(want), "QuarterBox rotate " + ff + " -> " + tf);
                double[] gotDbl = Msh2ShapeReader.rotateFacing(asymDbl, ff, tf);
                check(Arrays.equals(gotDbl, want.toBlockBox()), "double[] rotate " + ff + " -> " + tf);
            }
        }
        // Invalid faces and inverted input normalize cleanly.
        QuarterBox inverted = QuarterBox.of(40, 50, 60, 10, 20, 30);
        QuarterBox norm = QuarterBox.of(10, 20, 30, 40, 50, 60);
        check(Msh2ShapeReader.rotateFacing(inverted, 2, 2).equals(norm), "same-face normalizes");
        check(Msh2ShapeReader.rotateFacing(inverted, 6, 2).equals(norm), "invalid fromFace normalizes");
        check(Msh2ShapeReader.rotateFacing(inverted, 2, -1).equals(norm), "invalid toFace normalizes");

        // Short.MIN_VALUE saturation matches mm2_flip_q (64 - (-32768) clamps to 32767).
        QuarterBox extreme = QuarterBox.of(Short.MIN_VALUE, 0, 0, 0, 64, 64);
        QuarterBox rotSouth = Msh2ShapeReader.rotateFacing(extreme, Msh2ShapeReader.FACE_NORTH,
                Msh2ShapeReader.FACE_SOUTH);
        check(rotSouth.minX == 64 && rotSouth.maxX == Short.MAX_VALUE, "flipQ saturates Short.MIN_VALUE");
    }

    private static void testMsh2TamperAndValidation() {
        byte[] golden = hex(GOLDEN_MSH2_HEX);
        // Flip every single byte and verify rejection.
        for (int i = 0; i < golden.length; i++) {
            byte[] bad = golden.clone();
            bad[i] ^= 0x01;
            check(!Msh2ShapeReader.verify(bad), "MSH2 tamper byte " + i + " rejected by verify");
            check(Msh2ShapeReader.tryParse(bad) == null, "MSH2 tamper byte " + i + " rejected by tryParse");
        }
        expectIllegalArg(new Runnable() {
            @Override public void run() {
                byte[] bad = hex(GOLDEN_MSH2_HEX);
                bad[bad.length - 1] = (byte) (bad[bad.length - 1] ^ 0x80);
                Msh2ShapeReader.parse(bad);
            }
        }, "parse throws on CRC mismatch");

        // Truncated and trailing byte.
        check(!Msh2ShapeReader.verify(Arrays.copyOf(golden, golden.length - 1)), "truncated rejected");
        check(!Msh2ShapeReader.verify(Arrays.copyOf(golden, golden.length + 1)), "trailing byte rejected");

        // Re-signed structural violations.
        byte[] badMagic = golden.clone();
        badMagic[0] = 'X';
        resignCrc(badMagic);
        check(!Msh2ShapeReader.verify(badMagic), "bad magic rejected");

        byte[] badVer = golden.clone();
        badVer[4] = 2;
        resignCrc(badVer);
        check(!Msh2ShapeReader.verify(badVer), "bad version rejected");

        byte[] badFlags = golden.clone();
        badFlags[6] = 1;
        resignCrc(badFlags);
        check(!Msh2ShapeReader.verify(badFlags), "non-zero flags rejected");

        byte[] badCh = golden.clone();
        badCh[16 + 6] = 3;
        resignCrc(badCh);
        check(!Msh2ShapeReader.verify(badCh), "invalid channel rejected");

        byte[] badRes = golden.clone();
        badRes[16 + 7] = 1;
        resignCrc(badRes);
        check(!Msh2ShapeReader.verify(badRes), "non-zero index reserved byte rejected");

        // Unsorted index: swap entry 0 and entry 1.
        byte[] unsorted = golden.clone();
        for (int k = 0; k < 16; k++) {
            byte tmp = unsorted[16 + k];
            unsorted[16 + k] = unsorted[32 + k];
            unsorted[32 + k] = tmp;
        }
        resignCrc(unsorted);
        check(!Msh2ShapeReader.verify(unsorted), "unsorted index rejected");

        // Out-of-bounds box span.
        byte[] badSpan = golden.clone();
        putU32Le(badSpan, 16 + 8, 21);
        putU32Le(badSpan, 16 + 12, 1);
        resignCrc(badSpan);
        check(!Msh2ShapeReader.verify(badSpan), "OOB box span rejected");

        // Inverted QuarterBox (minX > maxX).
        byte[] invBox = golden.clone();
        int poolOff = 16 + 10 * 16;
        putU16Le(invBox, poolOff, 96);
        putU16Le(invBox, poolOff + 6, -32);
        resignCrc(invBox);
        check(!Msh2ShapeReader.verify(invBox), "inverted QuarterBox rejected");

        // Empty span past end of box pool (first_box > box_count, count == 0) rejected.
        byte[] badEmptySpan = golden.clone();
        putU32Le(badEmptySpan, 16 + 8, 22);
        putU32Le(badEmptySpan, 16 + 12, 0);
        resignCrc(badEmptySpan);
        check(!Msh2ShapeReader.verify(badEmptySpan), "empty span past box_count rejected");

        // Concurrent lookup + clearCache must never throw NPE or return null for an existing entry.
        final Msh2ShapeReader shared = Msh2ShapeReader.parse(golden);
        final java.util.concurrent.atomic.AtomicReference<Throwable> boom =
                new java.util.concurrent.atomic.AtomicReference<Throwable>();
        final java.util.concurrent.atomic.AtomicBoolean running =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread[] workers = new Thread[4];
        for (int t = 0; t < workers.length; t++) {
            final boolean isClearer = (t == 0);
            workers[t] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        for (int i = 0; i < 4000 && running.get(); i++) {
                            if (isClearer) {
                                shared.clearCache();
                            } else {
                                double[][] boxes = shared.lookup(7, i % 6, Msh2ShapeReader.OUTLINE);
                                if (boxes == null || boxes.length != 3) {
                                    throw new AssertionError("unexpected null/short lookup during clearCache race");
                                }
                            }
                        }
                    } catch (Throwable ex) {
                        boom.compareAndSet(null, ex);
                        running.set(false);
                    }
                }
            });
        }
        HostSuite.runThreads(workers);
        check(boom.get() == null, "concurrent Msh2ShapeReader lookup/clearCache threw: " + boom.get());
    }

    private static void testMsh2FromMcnt() {
        byte[] mcnt = hex(GOLDEN_MCNT_HEX);
        Msh2ShapeReader embedded = Msh2ShapeReader.parseFromMcnt(mcnt);
        check(embedded != null, "parseFromMcnt extracts embedded MSH2");
        double[][] boxes = embedded.lookupOutline(0, 2);
        check(boxes != null && boxes.length == 1, "embedded MSH2 block 0 state 2 found");
        check(Arrays.equals(boxes[0],
                new double[] { 20.0 / 64.0, 20.0 / 64.0, -8.0 / 64.0, 44.0 / 64.0, 44.0 / 64.0, -6.0 / 64.0 }),
                "embedded MSH2 coordinates exact");

        final byte[] noFlag = mcnt.clone();
        putU32Le(noFlag, 8, le32(noFlag, 8) & ~Msh2ShapeReader.MCNT_FLAG_BLOCK_SHAPES_V2);
        check(Msh2ShapeReader.parseFromMcnt(noFlag) == null, "parseFromMcnt returns null when flag clear");

        // Unaligned MSH2 offset rejected.
        final byte[] unaligned = mcnt.clone();
        putU32Le(unaligned, 64 + 16 + 12, le32(unaligned, 64 + 16 + 12) + 1);
        expectIllegalArg(new Runnable() {
            @Override public void run() { Msh2ShapeReader.parseFromMcnt(unaligned); }
        }, "unaligned embedded MSH2 offset rejected");

        // Table cnt * stride signed-long overflow rejected.
        final byte[] overflow = mcnt.clone();
        int tbl2 = 64 + 2 * 16;
        putU32Le(overflow, tbl2, 320);
        putU32Le(overflow, tbl2 + 4, 0xFFFFFFFF);
        putU32Le(overflow, tbl2 + 8, 0xFFFFFFFF);
        expectIllegalArg(new Runnable() {
            @Override public void run() { Msh2ShapeReader.parseFromMcnt(overflow); }
        }, "cnt * stride overflow rejected");
    }

    private static void testPortMirrorContainer() {
        // Exact 40-byte LE parity with world_mirror.encode_port_slot_le.
        byte[] goldenSlotBytes = hex(GOLDEN_PORTSLOT_HEX);
        Slot decoded = Slot.decodeLe(goldenSlotBytes, 0);
        check(decoded.slotIndex == 27, "slotIndex == 27");
        check(decoded.kind == PortMirrorContainer.PORT_KIND_FLUID, "kind == FLUID");
        check(decoded.access == PortMirrorContainer.PORT_DIR_BOTH, "access == BOTH");
        check(decoded.flags == (PortMirrorContainer.PORT_SLOT_FILTERED | PortMirrorContainer.PORT_SLOT_LOCKED),
                "flags == FILTERED|LOCKED");
        check(decoded.resourceHash == 0xCAFEBABEDEADBEEFL, "resourceHash exact");
        check(decoded.amount == 123456L, "amount == 123456");
        check(decoded.capacity == 1000000L, "capacity == 1000000");
        check(decoded.metaId == 0x00ABCDEF, "metaId exact");
        check(decoded.generation == 99, "generation == 99");
        byte[] reencoded = new byte[40];
        check(decoded.encodeLe(reencoded, 0), "encodeLe succeeds");
        check(Arrays.equals(reencoded, goldenSlotBytes), "encodeLe matches Blood byte-for-byte");
        check(!decoded.encodeLe(new byte[39], 0), "encodeLe rejects short buffer");
        check(Slot.decodeLeOrEmpty(new byte[10], 0).equals(Slot.EMPTY), "decodeLeOrEmpty short buffer");

        // Negative amount/capacity clamped to 0.
        Slot clamped = new Slot(0, 0, 0, 0, 1L, -5L, -10L, 0, 0);
        check(clamped.amount == 0L && clamped.capacity == 0L, "negative amount/capacity clamped");

        Store store = new Store();
        final int[] listenerEvents = { 0 };
        store.setChangeListener(new ChangeListener() {
            @Override public void onSlotChanged(PortMirrorContainer c, int idx, Slot s) {
                listenerEvents[0]++;
            }
            @Override public void onPortReplaced(PortMirrorContainer c) {
                listenerEvents[0] += 100;
            }
        });

        Slot[] upSlots = {
            Slot.item(0, PortMirrorContainer.PORT_DIR_INSERT, 0L, 0L, 64L, 0),
            Slot.item(1, PortMirrorContainer.PORT_DIR_INSERT, 0xABCDL, 64L, 64L, 10)
        };
        Slot[] downSlots = {
            Slot.item(2, PortMirrorContainer.PORT_DIR_EXTRACT, 0xBEEFL, 12L, 64L, 55)
        };
        PortMirrorContainer up = store.setPort(0, 10, 64, -5, PortMirrorContainer.FACE_UP, 1, upSlots);
        PortMirrorContainer down = store.setPort(0, 10, 64, -5, PortMirrorContainer.FACE_DOWN, 1, downSlots);
        check(up != null && down != null, "store created UP and DOWN ports");
        check(store.portCount() == 2, "store portCount == 2");
        check(store.getPort(0, 10, 64, -5, PortMirrorContainer.FACE_NORTH) == null, "NORTH absent");
        check(store.setPort(0, 0, 0, 0, 6, 1, upSlots) == null, "invalid side 6 rejected");
        check(up.getContainerSize() == 2, "UP size == 2");
        check(Arrays.equals(up.getSlotsForFace(PortMirrorContainer.FACE_UP), new int[] { 0, 1 }),
                "getSlotsForFace UP");
        check(up.getSlotsForFace(PortMirrorContainer.FACE_DOWN).length == 0, "getSlotsForFace wrong face");

        // Insert / extract checks matching world_mirror/tests.blood.
        check(up.canPlaceItemThroughFace(0, 0x1234L, 0, PortMirrorContainer.FACE_UP), "insert item empty");
        check(!up.canPlaceItemThroughFace(0, PortMirrorContainer.PORT_KIND_FLUID, 0x1234L, 0,
                PortMirrorContainer.FACE_UP), "reject fluid in item slot");
        check(!up.canPlaceItemThroughFace(0, 0x1234L, 0, PortMirrorContainer.FACE_DOWN), "reject wrong face");
        check(!up.canPlaceItemThroughFace(1, 0xABCDL, 10, PortMirrorContainer.FACE_UP), "reject full slot");
        check(!up.canPlaceItemThroughFace(0, 0L, 0, PortMirrorContainer.FACE_UP), "reject hash 0");
        check(!up.canTakeItemThroughFace(1, PortMirrorContainer.FACE_UP), "reject extract insert-only");
        check(down.canTakeItemThroughFace(0, PortMirrorContainer.FACE_DOWN), "allow extract DOWN");
        check(down.canTakeItemThroughFace(0, 0xBEEFL, 55, PortMirrorContainer.FACE_DOWN), "allow matching extract");
        check(!down.canTakeItemThroughFace(0, 0xBEEFL, 54, PortMirrorContainer.FACE_DOWN), "reject wrong meta extract");
        check(!down.canPlaceItemThroughFace(0, 0xBEEFL, 55, PortMirrorContainer.FACE_DOWN), "reject insert extract-only");

        // Comparator levels on UP.
        check(up.getComparatorLevel() == 8, "1 full + 1 empty -> comparator 8");
        check(up.setSlot(0, Slot.item(0, PortMirrorContainer.PORT_DIR_INSERT, 0xABCDL, 64L, 64L, 10)), "fill slot 0");
        check(up.getComparatorLevel() == 15, "2 full -> comparator 15");
        check(up.setSlot(0, Slot.item(0, PortMirrorContainer.PORT_DIR_INSERT, 0L, 0L, 64L, 0)), "clear slot 0");
        check(up.setSlot(1, Slot.item(1, PortMirrorContainer.PORT_DIR_INSERT, 0L, 0L, 64L, 0)), "clear slot 1");
        check(up.getComparatorLevel() == 0, "2 empty -> comparator 0");
        check(up.insertItemThroughFace(0, 0xABCDL, 10, 1L, PortMirrorContainer.FACE_UP) == 1L, "insert 1 item");
        check(up.getComparatorLevel() == 1, "1 item -> comparator 1");
        check(!up.canPlaceItemThroughFace(0, 0xABCDL, 11, PortMirrorContainer.FACE_UP), "reject mismatched meta");
        check(up.insertItemThroughFace(0, 0xABCDL, 10, 100L, PortMirrorContainer.FACE_UP) == 63L, "caps at capacity");
        check(listenerEvents[0] == 5, "5 host mutations notified listener");

        // Filtered and locked slots + un-sided FACE_NONE.
        Slot filtered = new Slot(0, PortMirrorContainer.PORT_KIND_ITEM, PortMirrorContainer.PORT_DIR_BOTH,
                PortMirrorContainer.PORT_SLOT_FILTERED, 0xF101L, 0L, 16L, 4, 0);
        Slot locked = new Slot(1, PortMirrorContainer.PORT_KIND_ENERGY, PortMirrorContainer.PORT_DIR_BOTH,
                PortMirrorContainer.PORT_SLOT_LOCKED, 0xE001L, 50L, 1000L, 0, 0);
        PortMirrorContainer unsided = store.setPort(0, 1, 2, 3, PortMirrorContainer.FACE_NONE, 2,
                new Slot[] { filtered, locked });
        check(store.getOrFallbackPort(0, 1, 2, 3, PortMirrorContainer.FACE_EAST) == unsided,
                "getOrFallbackPort hits FACE_NONE");
        check(!unsided.canPlaceItemThroughFace(0, 0xF102L, 4, PortMirrorContainer.FACE_EAST), "filter blocks mismatch");
        check(unsided.insertItemThroughFace(0, 0xF101L, 4, 5L, PortMirrorContainer.FACE_EAST) == 5L,
                "filter allows match");
        check(unsided.extractThroughFace(0, 10L, PortMirrorContainer.FACE_WEST) == 5L, "extract filtered to 0");
        Slot afterEmpty = unsided.getSlot(0);
        check(afterEmpty.amount == 0L && afterEmpty.resourceHash == 0xF101L && afterEmpty.metaId == 4,
                "filtered slot preserves filter on empty");
        check(!unsided.canPlaceItemThroughFace(1, PortMirrorContainer.PORT_KIND_ENERGY, 0xE001L, 0,
                PortMirrorContainer.FACE_NORTH), "locked rejects insert");
        check(!unsided.canTakeItemThroughFace(1, PortMirrorContainer.FACE_NORTH), "locked rejects extract");

        // Unfiltered extract to 0 clears resourceHash and metaId.
        check(down.extractThroughFace(0, 20L, PortMirrorContainer.FACE_DOWN) == 12L, "extract down");
        check(down.getSlot(0).resourceHash == 0L && down.getSlot(0).metaId == 0,
                "unfiltered slot clears hash/meta on empty");

        // syncFromLe does not trigger ChangeListener; writeToLe round-trips.
        int beforeSync = listenerEvents[0];
        byte[] bulk = new byte[80];
        check(unsided.writeToLe(bulk, 0) == 2, "writeToLe writes 2 slots");
        PortMirrorContainer mirror = new PortMirrorContainer(0, 9, 9, 9, PortMirrorContainer.FACE_UP, 0, 0);
        mirror.setChangeListener(new ChangeListener() {
            @Override public void onSlotChanged(PortMirrorContainer c, int idx, Slot s) {
                listenerEvents[0]++;
            }
            @Override public void onPortReplaced(PortMirrorContainer c) {
                listenerEvents[0]++;
            }
        });
        check(mirror.syncFromLe(bulk, 0, 2, 77, false), "syncFromLe succeeds");
        check(listenerEvents[0] == beforeSync, "syncFromLe does not fire listener");
        check(!mirror.isDirty() && mirror.getOwnerId() == 77, "syncFromLe clears dirty & sets owner");
        check(mirror.getSlot(0).equals(unsided.getSlot(0)), "syncFromLe slot 0 exact");
        check(mirror.getKindMask() == (PortMirrorContainer.PORT_MASK_ITEM | PortMirrorContainer.PORT_MASK_ENERGY),
                "kindMask tracks ITEM|ENERGY");

        // Exhaustive 0..=15 comparator sweep on a single 14-capacity slot.
        PortMirrorContainer sweep = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_UP, 1, 1);
        for (int amt = 0; amt <= 14; amt++) {
            sweep.setSlot(0, Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 1L, amt, 14L, 0));
            int expected = amt == 0 ? 0 : amt + 1;
            check(sweep.getComparatorLevel() == expected, "comparator sweep amt=" + amt + " -> " + expected);
        }

        // Cleanup operations.
        check(store.removePortsAtBlock(0, 10, 64, -5) == 2, "removePortsAtBlock removes 2");
        store.setPort(-1, 0, 0, 0, PortMirrorContainer.FACE_UP, 1, null);
        check(store.clearDimension(0) == 1, "clearDimension removes overworld only");
        check(store.portCount() == 1, "nether port remains");
        store.clearAll();
        check(store.portCount() == 0, "clearAll empties store");
    }

    private static void testPortMirrorSyncSlotPreservesDirty() {
        PortMirrorContainer port = new PortMirrorContainer(
                0, 1, 2, 3, PortMirrorContainer.FACE_UP, 10, 2);
        final int[] listenerCalls = new int[1];
        port.setChangeListener(new ChangeListener() {
            @Override public void onSlotChanged(PortMirrorContainer c, int idx, Slot s) {
                listenerCalls[0]++;
            }
            @Override public void onPortReplaced(PortMirrorContainer c) {
                listenerCalls[0]++;
            }
        });
        port.clearDirty();
        check(!port.isDirty(), "two-slot port starts clean after clearDirty");

        // Edit slot 0 locally; single-slot import of slot 1 must preserve the dirty bit.
        Slot local0 = Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 0x1111L, 5L, 64L, 0);
        check(port.setSlot(0, local0), "local edit on slot 0 succeeds");
        check(port.isDirty(), "local edit marks port dirty");
        int callsAfterLocal = listenerCalls[0];

        Slot remote1 = Slot.item(1, PortMirrorContainer.PORT_DIR_BOTH, 0x2222L, 12L, 64L, 0);
        byte[] slot1Buf = new byte[PortMirrorContainer.PORT_SLOT_LE_BYTES];
        check(remote1.encodeLe(slot1Buf, 0), "encode remote slot 1");
        check(port.syncSlotFromLe(1, slot1Buf, 0), "syncSlotFromLe slot 1 succeeds");
        check(port.isDirty(), "syncSlotFromLe on slot 1 preserves dirty bit for pending slot 0 edit");
        check(listenerCalls[0] == callsAfterLocal, "syncSlotFromLe does not fire ChangeListener");
        check(port.getSlot(0).resourceHash == 0x1111L && port.getSlot(0).amount == 5L,
                "slot 0 local edit remains intact");
        check(port.getSlot(1).resourceHash == 0x2222L && port.getSlot(1).amount == 12L,
                "slot 1 updated from LE bytes");

        // Single-slot import of slot 0 itself also preserves dirty until explicit clear or full sync.
        Slot remote0 = Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 0x3333L, 8L, 64L, 0);
        byte[] slot0Buf = new byte[PortMirrorContainer.PORT_SLOT_LE_BYTES];
        check(remote0.encodeLe(slot0Buf, 0), "encode remote slot 0");
        check(port.syncSlotFromLe(0, slot0Buf, 0), "syncSlotFromLe slot 0 succeeds");
        check(port.isDirty(), "syncSlotFromLe on slot 0 preserves dirty bit");

        // Invalid syncSlotFromLe calls reject without altering dirty state.
        check(!port.syncSlotFromLe(2, slot0Buf, 0), "out-of-range syncSlotFromLe rejected");
        check(!port.syncSlotFromLe(-1, slot0Buf, 0), "negative-index syncSlotFromLe rejected");
        check(!port.syncSlotFromLe(0, null, 0), "null-buffer syncSlotFromLe rejected");
        check(!port.syncSlotFromLe(0, new byte[8], 0), "short-buffer syncSlotFromLe rejected");
        check(port.isDirty(), "rejected syncSlotFromLe preserves dirty bit");

        // Explicit clearDirty clears it; subsequent syncSlotFromLe on a clean port stays clean.
        port.clearDirty();
        check(!port.isDirty(), "clearDirty clears dirty bit");
        check(port.syncSlotFromLe(1, slot1Buf, 0), "syncSlotFromLe on clean port succeeds");
        check(!port.isDirty(), "syncSlotFromLe does not spuriously mark clean port dirty");

        // Full syncFromLe clears dirty when markDirty == false and sets it when markDirty == true.
        check(port.setSlot(0, local0), "re-dirty port via slot 0");
        check(port.isDirty(), "port dirty before full syncFromLe");
        byte[] fullBuf = new byte[PortMirrorContainer.PORT_SLOT_LE_BYTES * 2];
        check(remote0.encodeLe(fullBuf, 0) && remote1.encodeLe(fullBuf, PortMirrorContainer.PORT_SLOT_LE_BYTES),
                "encode full two-slot buffer");
        check(port.syncFromLe(fullBuf, 0, 2, 42, false), "full syncFromLe markDirty=false succeeds");
        check(!port.isDirty() && port.getOwnerId() == 42, "full syncFromLe clears dirty bit");
        check(port.syncFromLe(fullBuf, 0, 2, 42, true), "full syncFromLe markDirty=true succeeds");
        check(port.isDirty(), "full syncFromLe sets dirty bit when requested");
    }

    // Items must never appear or vanish: what a transfer reports is exactly what the slot gained or lost.
    private static void testPortMirrorConservesItemsUnderRandomTransfers() {
        final int insert = PortMirrorContainer.PORT_DIR_INSERT;
        final int extract = PortMirrorContainer.PORT_DIR_EXTRACT;
        final int both = PortMirrorContainer.PORT_DIR_BOTH;
        final int insertOnlySlot = 2;
        final int extractOnlySlot = 3;
        final int filteredSlot = 4;
        final int lockedSlot = 5;
        Slot[] slots = {
            Slot.item(0, both, 0L, 0L, 64L, 0),
            Slot.item(1, both, 0xA1L, 3L, 16L, 1),
            Slot.item(insertOnlySlot, insert, 0xA1L, 5L, 64L, 1),
            Slot.item(extractOnlySlot, extract, 0xA2L, 40L, 64L, 2),
            new Slot(filteredSlot, PortMirrorContainer.PORT_KIND_ITEM, both,
                    PortMirrorContainer.PORT_SLOT_FILTERED, 0xA1L, 0L, 32L, 1, 0),
            new Slot(lockedSlot, PortMirrorContainer.PORT_KIND_ITEM, both,
                    PortMirrorContainer.PORT_SLOT_LOCKED, 0xA2L, 9L, 64L, 2, 0),
        };
        PortMirrorContainer port = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_UP, 1, slots);
        Random random = new Random(7L);
        int[] inserts = new int[slots.length];
        int[] extracts = new int[slots.length];
        for (int step = 0; step < 20_000; step++) {
            int idx = random.nextInt(slots.length);
            int face = random.nextInt(8) == 0 ? PortMirrorContainer.FACE_DOWN : PortMirrorContainer.FACE_UP;
            long amount = random.nextInt(40) - 2L;
            boolean inserting = random.nextBoolean();
            int metaId = 1 + random.nextInt(2);
            long resource = 0xA1L + random.nextInt(2);
            Slot[] before = port.copySlots();
            long moved = inserting
                    ? port.insertItemThroughFace(idx, resource, metaId, amount, face)
                    : port.extractThroughFace(idx, amount, face);
            Slot was = before[idx];
            Slot now = port.getSlot(idx);
            String at = "transfer " + step + " in slot " + idx + ", " + was + " to " + now;
            if (now.amount - was.amount != (inserting ? moved : -moved)
                    || moved < 0L || moved > Math.max(0L, amount) || now.amount < 0L || now.amount > now.capacity) {
                check(false, at + ": reported " + moved);
            }
            if (moved > 0L) {
                boolean open = face == PortMirrorContainer.FACE_UP && idx != lockedSlot
                        && idx != (inserting ? extractOnlySlot : insertOnlySlot);
                check(open, at + ": moved through a closed face or slot");
                boolean sameItem = was.resourceHash == resource && was.metaId == metaId;
                check(!inserting || sameItem || was.amount == 0L && idx != filteredSlot, at + ": two items merged");
                check(!inserting || now.resourceHash == resource && now.metaId == metaId, at + ": item changed");
                (inserting ? inserts : extracts)[idx]++;
            }
            for (int i = 0; i < before.length; i++) {
                if (i != idx && !before[i].equals(port.getSlot(i))) {
                    check(false, at + ": slot " + i + " changed too");
                }
            }
        }
        for (int idx : new int[] { 0, 1, filteredSlot }) {
            check(inserts[idx] > 100 && extracts[idx] > 100, "the random run uses slot " + idx + " both ways");
        }
    }

    private static void testPortMirrorBoundsAndSlotEquality() {
        Slot[] slots = {
            new Slot(1, 0, 3, 0, 0xAL, 5L, 64L, 7, 9),
            new Slot(2, 0, 3, 0, 0xAL, 5L, 64L, 7, 9), new Slot(1, 1, 3, 0, 0xAL, 5L, 64L, 7, 9),
            new Slot(1, 0, 1, 0, 0xAL, 5L, 64L, 7, 9), new Slot(1, 0, 3, 1, 0xAL, 5L, 64L, 7, 9),
            new Slot(1, 0, 3, 0, 0xBL, 5L, 64L, 7, 9), new Slot(1, 0, 3, 0, 0xAL, 6L, 64L, 7, 9),
            new Slot(1, 0, 3, 0, 0xAL, 5L, 65L, 7, 9), new Slot(1, 0, 3, 0, 0xAL, 5L, 64L, 8, 9),
            new Slot(1, 0, 3, 0, 0xAL, 5L, 64L, 7, 8),
        };
        for (int i = 0; i < slots.length; i++) {
            for (int j = 0; j < slots.length; j++) {
                check(slots[i].equals(slots[j]) == (i == j), "slot " + i + " equals slot " + j);
            }
        }

        PortMirrorContainer port = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_UP, 1,
                new Slot[] { slots[0], slots[1] });
        check(port.getSlot(-1) == null && port.getSlot(2) == null, "getSlot outside the port is null");
        for (int idx : new int[] { -1, 2 }) {
            check(!port.canTakeItemThroughFace(idx, PortMirrorContainer.FACE_UP), "no take from slot " + idx);
            check(!port.canPlaceItemThroughFace(idx, 0xAL, 7, PortMirrorContainer.FACE_UP), "no place in " + idx);
            check(port.insertItemThroughFace(idx, 0xAL, 7, 1L, PortMirrorContainer.FACE_UP) == 0L, "insert " + idx);
            check(port.extractThroughFace(idx, 1L, PortMirrorContainer.FACE_UP) == 0L, "extract " + idx);
        }

        int twoSlots = 2 * PortMirrorContainer.PORT_SLOT_LE_BYTES;
        check(port.writeToLe(new byte[twoSlots + 3], 3) == 2, "writeToLe fits exactly behind an offset");
        check(port.writeToLe(new byte[twoSlots + 2], 3) == -1, "writeToLe one byte short");
        check(port.syncFromLe(new byte[twoSlots + 3], 3, 2, 1, false), "syncFromLe fits exactly behind an offset");
        check(!port.syncFromLe(new byte[twoSlots + 2], 3, 2, 1, false), "syncFromLe one byte short");
        check(!port.syncSlotFromLe(0, new byte[twoSlots], -1), "syncSlotFromLe negative offset");
        check(!port.syncSlotFromLe(0, new byte[twoSlots], twoSlots - 39), "syncSlotFromLe one byte short");

        // Vanilla redstone: floor(fill * 14) + 1, so 63 of 64 items read 14 and only a full slot reads 15.
        port = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_UP, 1,
                new Slot[] { Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 0xAL, 63L, 64L, 0) });
        check(port.getComparatorLevel() == 14, "63 of 64 items read 14, got " + port.getComparatorLevel());

        Slot locksVariant = new Slot(0, PortMirrorContainer.PORT_KIND_ITEM, PortMirrorContainer.PORT_DIR_BOTH,
                PortMirrorContainer.PORT_SLOT_FILTERED, 0xAL, 0L, 64L, 7, 0);
        port = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_UP, 1, new Slot[] { locksVariant });
        check(!port.canPlaceItemThroughFace(0, 0xAL, 8, PortMirrorContainer.FACE_UP), "filter compares the metaId");
        check(port.canPlaceItemThroughFace(0, 0xAL, 7, PortMirrorContainer.FACE_UP), "filter accepts its own item");

        // #549: PORT_SLOT_HOST_FILTERED fails closed when empty and packs the 16-bit filter key.
        int hfFlags = PortMirrorContainer.withHostFilter(PortMirrorContainer.PORT_SLOT_RECHECK_INSERT, 0x0123);
        Slot hfEmpty = Slot.itemWithFlags(0, PortMirrorContainer.PORT_DIR_BOTH, hfFlags, 0L, 0L, 64L, 0);
        Slot hfFilled = Slot.itemWithFlags(1, PortMirrorContainer.PORT_DIR_BOTH, hfFlags, 0xC0A1L, 4L, 64L, 0);
        check(hfEmpty.isHostFiltered() && hfEmpty.filterKey() == 0x0123, "host-filtered slot preserves key");
        check(!PortMirrorContainer.isCacheableFilterKey(PortMirrorContainer.PORT_FILTER_KEY_NONE), "key 0 uncacheable");
        check(!PortMirrorContainer.isCacheableFilterKey(PortMirrorContainer.PORT_FILTER_KEY_UNCACHEABLE), "key 0xFFFF uncacheable");
        check(PortMirrorContainer.isCacheableFilterKey(1), "key 1 cacheable");
        port = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_NORTH, 1, new Slot[] { hfEmpty, hfFilled });
        check(!port.canPlaceItemThroughFace(0, 0xC0A1L, 0, PortMirrorContainer.FACE_NORTH),
                "empty host-filtered slot fails closed without cache");
        check(port.canPlaceItemThroughFace(1, 0xC0A1L, 0, PortMirrorContainer.FACE_NORTH),
                "non-empty host-filtered slot allows matching merge");

        // MPF1 FilterRecord encode/decode round-trip and malformed rejection.
        PortMirrorContainer.FilterRecord setRec = new PortMirrorContainer.FilterRecord(
                PortMirrorContainer.PORT_FILTER_OP_SET, PortMirrorContainer.FACE_NORTH, 4, 3,
                PortMirrorContainer.PORT_FILTER_ALLOW_INSERT | PortMirrorContainer.PORT_FILTER_ALLOW_EXTRACT,
                1, 0x0123_4567_89AB_CDEFL, 0x8000_0042, 7);
        byte[] enc = setRec.encodeLe();
        check(enc != null && enc.length == PortMirrorContainer.PORT_FILTER_RECORD_BYTES, "MPF1 len 32");
        check(setRec.equals(PortMirrorContainer.decodeFilterRecord(enc, 0, enc.length)), "MPF1 SET round-trip");
        check(PortMirrorContainer.decodeFilterRecord(enc, 0, 31) == null, "MPF1 rejects short");
        byte[] bad = enc.clone();
        bad[11] = 1;
        check(PortMirrorContainer.decodeFilterRecord(bad, 0, bad.length) == null, "MPF1 rejects reserved byte");
    }


    // Losing registry_remap.msav swaps blocks in the world, so a failed load must never be saved over it.
    private static void testItemDef88GoldenAndAll88Bytes() {
        byte[] mcnt = hex(GOLDEN_MCNT_HEX);
        ItemDef88[] items = ItemDef88.decodeTableFromMcnt(mcnt);
        check(items.length == 1, "MCNT has 1 ItemDef");
        ItemDef88 it = items[0];
        check(it.defId == 0, "defId == 0");
        check("enderio:dark_steel_plate".equals(it.id), "id resolved from string pool");
        check(it.maxStack == 16, "maxStack == 16");
        check(it.enchantability == 25, "enchantability == 25");
        check(it.durability == 4096 && it.durabilityUnsigned() == 4096L, "durability == 4096");
        check(it.rarity == ItemDef88.RARITY_EPIC, "rarity == EPIC");
        check(it.category == ItemDef88.ITEM_ARMOR, "category == ARMOR");
        check(it.harvestTier == 4, "harvestTier == 4");
        check(it.armorSlot == ItemDef88.ARMOR_CHEST, "armorSlot == CHEST");
        check(Float.floatToRawIntBits(it.attackDamage) == Float.floatToRawIntBits(12.5f), "attackDamage");
        check(Float.floatToRawIntBits(it.attackSpeed) == Float.floatToRawIntBits(-2.4f), "attackSpeed");
        check(Float.floatToRawIntBits(it.miningSpeed) == Float.floatToRawIntBits(9.75f), "miningSpeed");
        check(Float.floatToRawIntBits(it.armorDefense) == Float.floatToRawIntBits(8.0f), "armorDefense");
        check(Float.floatToRawIntBits(it.armorToughness) == Float.floatToRawIntBits(3.5f), "armorToughness");
        check(Float.floatToRawIntBits(it.knockbackRes) == Float.floatToRawIntBits(0.25f), "knockbackRes");
        check(it.nutrition == 14, "nutrition == 14");
        check(it.reserved54 == 0, "reserved54 == 0");
        check(Float.floatToRawIntBits(it.saturation) == Float.floatToRawIntBits(1.75f), "saturation");
        check(it.flags == (ItemDef88.ITEM_FIREPROOF | ItemDef88.ITEM_GLINT | ItemDef88.ITEM_STACKABLE_META),
                "flags exact");
        check(it.isFireproof() && it.hasGlint() && it.isStackableMeta(), "flag predicates");
        check(it.energyCap == 0x123456789ABCDEF0L, "energyCap 64-bit exact");
        check(it.blockId == 77, "blockId == 77");
        check(it.modelId == 0x00C0FFEE, "modelId == 0x00C0FFEE");
        check(it.tabId == 5, "tabId == 5");
        check(it.reserved84 == 0, "reserved84 == 0");

        // Exact 88-byte round-trip + sensitivity check on EVERY SINGLE BYTE 0..87.
        byte[] raw = new byte[ItemDef88.STRIDE];
        for (int i = 0; i < ItemDef88.STRIDE; i++) {
            raw[i] = (byte) (0x11 + i);
        }
        ItemDef88 base = ItemDef88.decodeRecord(raw, 0);
        check(base.defId == -1 && base.id.isEmpty(), "standalone defaults");
        check(Arrays.equals(base.toBytes(), raw), "all 88 bytes round-trip");
        for (int i = 0; i < ItemDef88.STRIDE; i++) {
            byte[] flipped = raw.clone();
            flipped[i] ^= 0x01;
            ItemDef88 mod = ItemDef88.decodeRecord(flipped, 0);
            check(!mod.equals(base), "byte " + i + " is observed and changes equality");
            check(Arrays.equals(mod.toBytes(), flipped), "byte " + i + " round-trips cleanly");
        }

        // Non-canonical NaN bits preserved; unsigned durability works at 0xFFFFFFFF.
        byte[] special = new byte[ItemDef88.STRIDE];
        putU32Le(special, ItemDef88.OFF_DURABILITY, 0xFFFFFFFF);
        int nanBits = 0x7FC01234;
        putU32Le(special, ItemDef88.OFF_ATTACK_DAMAGE, nanBits);
        ItemDef88 sp = ItemDef88.decodeRecord(special, 0);
        check(sp.durabilityUnsigned() == 4294967295L, "unsigned u32 durability");
        check(Float.floatToRawIntBits(sp.attackDamage) == nanBits, "raw NaN bits preserved");

        // Pool string validation: invalid UTF-8 and OOB return "".
        byte[] badPool = { (byte) 0xFF, (byte) 0xFE, 'a' };
        byte[] rec = new byte[ItemDef88.STRIDE];
        putU32Le(rec, ItemDef88.OFF_NAME_OFF, 0);
        putU32Le(rec, ItemDef88.OFF_NAME_LEN, 2);
        check(ItemDef88.decodeRecord(rec, 0, 0, badPool, 0, badPool.length).id.isEmpty(),
                "invalid UTF-8 pool string -> empty");
        putU32Le(rec, ItemDef88.OFF_NAME_LEN, 99);
        check(ItemDef88.decodeRecord(rec, 0, 0, badPool, 0, badPool.length).id.isEmpty(),
                "OOB pool string -> empty");

        // Bad MCNT stride rejected.
        final byte[] badStride = mcnt.clone();
        putU32Le(badStride, 64 + 16 + 8, 84);
        expectIllegalArg(new Runnable() {
            @Override public void run() { ItemDef88.decodeTableFromMcnt(badStride); }
        }, "bad TBL_ITEM stride rejected");
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
        passed++;
    }

    private static void expectIllegalArg(Runnable fn, String msg) {
        try {
            fn.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError("FAILED (expected IllegalArgumentException): " + msg);
    }

    private static byte[] hex(String s) {
        if ((s.length() & 1) != 0) {
            throw new IllegalArgumentException("odd hex length");
        }
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("bad hex at " + (i * 2));
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static void resignCrc(byte[] buf) {
        int crcOff = buf.length - 4;
        CRC32 crc = new CRC32();
        crc.update(buf, 0, crcOff);
        putU32Le(buf, crcOff, (int) crc.getValue());
    }

    private static byte[] makeMtlv(int version, int schemaVer, byte[] body) {
        byte[] out = new byte[8 + body.length + 4];
        out[0] = 'M';
        out[1] = 'T';
        out[2] = 'L';
        out[3] = 'V';
        putU16Le(out, 4, version);
        putU16Le(out, 6, schemaVer);
        System.arraycopy(body, 0, out, 8, body.length);
        resignCrc(out);
        return out;
    }

    private static byte[] tlvU32(int tag, int val) {
        byte[] out = new byte[7];
        putU16Le(out, 0, tag);
        out[2] = 3;
        putU32Le(out, 3, val);
        return out;
    }

    private static byte[] tlvStr(int tag, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[7 + b.length];
        putU16Le(out, 0, tag);
        out[2] = 10;
        putU32Le(out, 3, b.length);
        System.arraycopy(b, 0, out, 7, b.length);
        return out;
    }

    private static byte[] tlvNested(int tag, byte[] inner) {
        byte[] out = new byte[7 + inner.length];
        putU16Le(out, 0, tag);
        out[2] = 11;
        putU32Le(out, 3, inner.length);
        System.arraycopy(inner, 0, out, 7, inner.length);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            baos.write(p, 0, p.length);
        }
        return baos.toByteArray();
    }

    private static short le16s(byte[] d, int i) {
        return (short) ((d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8));
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
                | ((d[i + 1] & 0xFF) << 8)
                | ((d[i + 2] & 0xFF) << 16)
                | ((d[i + 3] & 0xFF) << 24);
    }

    private static void putU16Le(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void putU32Le(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
        d[i + 2] = (byte) ((v >>> 16) & 0xFF);
        d[i + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void testPortFallbackAndOversizedIdFile() throws IOException {
        Store store = new Store();
        Slot[] unsidedSlots = new Slot[] { Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 0x11L, 1, 64, 0) };
        PortMirrorContainer unsided = store.setPort(0, 5, 6, 7, PortMirrorContainer.FACE_NONE, 1, unsidedSlots);
        check(unsided != null, "unsided port registered");
        check(store.getOrFallbackPort(0, 5, 6, 7, PortMirrorContainer.FACE_NORTH) == unsided,
                "valid side falls back to FACE_NONE");
        check(store.getOrFallbackPort(0, 5, 6, 7, PortMirrorContainer.FACE_NONE) == unsided,
                "FACE_NONE resolves unsided port");
        int[] badSides = new int[] { -1, PortMirrorContainer.FACE_COUNT, 99, 254, 256 };
        for (int i = 0; i < badSides.length; i++) {
            check(store.getOrFallbackPort(0, 5, 6, 7, badSides[i]) == null,
                    "getOrFallbackPort rejects invalid side " + badSides[i]);
        }

    }

}
