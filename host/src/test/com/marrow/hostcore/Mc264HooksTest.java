package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.io.File;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Verifies {@link Mc264Hooks} target-set invariants and, when a Minecraft {@code 26.4.1}
 * {@code client.jar} is supplied via {@code MARROW_MC264_JAR} or {@code host/build/mc-cache/26.4.1/client.jar},
 * patches and runs JDK 25 {@code ClassFile.verify} on every targeted class.
 */
public final class Mc264HooksTest {
    private static int checks;

    private Mc264HooksTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void testVersionPolicy() throws Exception {
        byte[] ver = "0.3.1".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(VersionPolicy.MMET_HEADER_BYTES + ver.length)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, VersionPolicy.FOURCC_MMET);
        bb.putInt(4, VersionPolicy.MMET_FORMAT_VERSION);
        bb.putInt(8, HostAbi.MC_26_4_1);
        bb.putInt(12, VersionPolicy.BMOD_ABI_VERSION);
        bb.putInt(16, 3);
        bb.putInt(20, VersionPolicy.NET_ABI_VERSION);
        bb.putLong(24, VersionPolicy.SDK_SCHEMA_HASH);
        bb.putLong(32, 0xCAFEBABE12345678L);
        bb.putInt(40, 5141);
        bb.putInt(44, ver.length);
        bb.position(VersionPolicy.MMET_HEADER_BYTES);
        bb.put(ver);
        VersionPolicy.ClotMeta meta = VersionPolicy.decodeMmet(bb.array());
        check(meta != null && meta.mcCode() == 260401 && "0.3.1".equals(meta.marrowVersion()), "MMET decode");
        check(meta.requiredPackHash() == 0xCAFEBABE12345678L && meta.worldDataVersion() == 5141, "MMET hashes/dv");
        check(VersionPolicy.checkClotCompat("pack.clot", meta, HostAbi.MC_26_4_1, true).ok(), "MMET matching ok");
        VersionPolicy.Verdict mcBad = VersionPolicy.checkClotCompat("pack.clot", meta, HostAbi.MC_26_1_2, true);
        check("CLOT_MC_MISMATCH".equals(mcBad.code()) && mcBad.message().contains("26.4.1"), "CLOT_MC_MISMATCH");
        VersionPolicy.ClotMeta oldAbi = new VersionPolicy.ClotMeta(260401, 1, 2, 1, 0L, 0L, 5141, "0.2.0");
        check("CLOT_ABI_MISMATCH".equals(VersionPolicy.checkClotCompat("old.clot", oldAbi, 260401, true).code()), "CLOT_ABI_MISMATCH");
        check(VersionPolicy.checkClotCompat("assets.clot", oldAbi, 260401, false).ok(), "asset-only clot ignores bmod abi");

        // World lock downgrade refusal & upgrade/pack-change warnings
        Path wd = java.nio.file.Files.createTempDirectory("marrow-wlock-");
        try {
            HostDiagRing diag = new HostDiagRing();
            VersionPolicy.writeWorldLock(wd, HostAbi.MC_26_4_1, 0x1111L, java.util.List.of(Path.of("pack.clot")));
            check(VersionPolicy.checkWorldLock(wd, HostAbi.MC_26_4_1, 0x1111L, diag).ok(), "same world lock ok");
            VersionPolicy.Verdict down = VersionPolicy.checkWorldLock(wd, HostAbi.MC_26_1_2, 0x1111L, diag);
            check("WORLD_DOWNGRADE_REFUSED".equals(down.code()) && down.message().contains("5141"), "WORLD_DOWNGRADE_REFUSED");
            check(VersionPolicy.checkWorldLock(wd, HostAbi.MC_26_4_1, 0x2222L, diag).ok(), "pack change warns only");
            check(diag.snapshot().stream().anyMatch(e -> "WORLD_PACK_CHANGED".equals(e.code())), "WORLD_PACK_CHANGED logged");
        } finally {
            java.nio.file.Files.deleteIfExists(wd.resolve(".marrow").resolve("pack.lock.json"));
            java.nio.file.Files.deleteIfExists(wd.resolve(".marrow"));
            java.nio.file.Files.deleteIfExists(wd);
        }

        // MHS1 handshake
        byte[] frame = VersionPolicy.encodeHandshake(HostAbi.MC_26_4_1, 0xABCDL);
        VersionPolicy.Handshake hs = VersionPolicy.decodeHandshake(frame);
        check(VersionPolicy.verifyHandshake(HostAbi.MC_26_4_1, 0xABCDL, hs).ok(), "MHS1 exact ok");
        check(VersionPolicy.verifyHandshake(HostAbi.MC_26_4_1, 0L, hs).ok(), "MHS1 server-only allows client mods");
        check("NET_HANDSHAKE_MC".equals(VersionPolicy.verifyHandshake(HostAbi.MC_26_1_2, 0xABCDL, hs).code()), "NET_HANDSHAKE_MC");
        check("NET_HANDSHAKE_PACK".equals(VersionPolicy.verifyHandshake(HostAbi.MC_26_4_1, 0x9999L, hs).code()), "NET_HANDSHAKE_PACK");
        check("NET_HANDSHAKE_ABI".equals(VersionPolicy.verifyHandshake(HostAbi.MC_26_4_1, 0xABCDL,
            new VersionPolicy.Handshake(99, HostAbi.MC_26_4_1, 3, 0xABCDL)).code()), "NET_HANDSHAKE_ABI");
        check("NET_HANDSHAKE_ABI".equals(VersionPolicy.verifyHandshake(2, HostAbi.MC_26_4_1, 0xABCDL, hs).code()),
            "NET_HANDSHAKE_ABI server newer");
        check(VersionPolicy.handshakeTimeoutTicks() == VersionPolicy.HANDSHAKE_TIMEOUT_TICKS, "default handshake timeout");
        System.setProperty(VersionPolicy.PROP_HANDSHAKE_TIMEOUT_TICKS, "0");
        try {
            check(VersionPolicy.handshakeTimeoutTicks() == VersionPolicy.MIN_HANDSHAKE_TIMEOUT_TICKS, "handshake timeout clamped");
        } finally {
            System.clearProperty(VersionPolicy.PROP_HANDSHAKE_TIMEOUT_TICKS);
        }
        check(!VersionPolicy.isHandshakeExpired(199L, 200L) && VersionPolicy.isHandshakeExpired(200L, 200L), "handshake expiry");
        VersionPolicy.Verdict to = VersionPolicy.handshakeTimeoutVerdict(HostAbi.MC_26_4_1, 0xABCDL);
        check("NET_HANDSHAKE_TIMEOUT".equals(to.code()) && to.message().contains("26.4.1") && to.message().contains("0x000000000000abcd"),
            "NET_HANDSHAKE_TIMEOUT verdict");
    }

    private static void testDecodeEntitySeatsFromMcnt() {
        byte[] n0 = "ride:skiff".getBytes(StandardCharsets.UTF_8);
        byte[] n1 = "ride:plain".getBytes(StandardCharsets.UTF_8);
        int entOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = entOff + 2 * McntDefs.STRIDE_ENTITY;
        int poolLen = n0.length + n1.length;
        int msetOff = (poolOff + poolLen + 7) & ~7;
        int msetLen = McntDefs.MSET_HEADER_BYTES + McntDefs.STRIDE_MSET_ENTRY + 2 * McntDefs.STRIDE_MSET_SEAT;
        int total = msetOff + msetLen;
        ByteBuffer buf = ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, ItemDef88.MCNT_MAGIC);
        buf.putInt(4, ItemDef88.MCNT_VERSION);
        buf.putInt(8, McntDefs.MCNT_FLAG_ENTITY_SEATS);
        buf.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        buf.putLong(16, total);
        buf.putInt(24, poolOff);
        buf.putInt(28, poolLen);
        int dEnt = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_ENTITY * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        buf.putInt(dEnt, entOff);
        buf.putInt(dEnt + 4, 2);
        buf.putInt(dEnt + 8, McntDefs.STRIDE_ENTITY);
        buf.putInt(dEnt + 12, msetOff);
        // Entity 0: ride:skiff
        buf.putLong(entOff, Xxh64.hash("ride:skiff"));
        buf.putInt(entOff + 8, 0);
        buf.putInt(entOff + 12, n0.length);
        buf.putFloat(entOff + 16, 1.4f);
        buf.putFloat(entOff + 20, 0.8f);
        buf.putFloat(entOff + 28, 20.0f);
        buf.putInt(entOff + 48, McntDefs.ENT_RIDEABLE | McntDefs.ENT_SAVEABLE);
        // Entity 1: ride:plain
        int e1 = entOff + McntDefs.STRIDE_ENTITY;
        buf.putLong(e1, Xxh64.hash("ride:plain"));
        buf.putInt(e1 + 8, n0.length);
        buf.putInt(e1 + 12, n1.length);
        buf.putFloat(e1 + 16, 0.6f);
        buf.putFloat(e1 + 20, 1.8f);
        buf.putFloat(e1 + 28, 10.0f);
        buf.putInt(e1 + 48, McntDefs.ENT_PUSHABLE | McntDefs.ENT_NO_GRAVITY);
        buf.position(poolOff);
        buf.put(n0);
        buf.put(n1);
        // MSET header + 1 entry (entity 0, 2 seats, no_sneak_dismount) + 2 seats
        buf.putInt(msetOff, McntDefs.MSET_MAGIC);
        buf.putInt(msetOff + 4, 1);
        buf.putInt(msetOff + 8, McntDefs.STRIDE_MSET_ENTRY);
        buf.putInt(msetOff + 12, 2);
        int rec = msetOff + McntDefs.MSET_HEADER_BYTES;
        buf.putInt(rec, 0);
        buf.putShort(rec + 4, (short) 0);
        buf.put(rec + 6, (byte) 2);
        buf.put(rec + 7, (byte) McntDefs.MSET_FLAG_NO_SNEAK_DISMOUNT);
        int s0 = rec + McntDefs.STRIDE_MSET_ENTRY;
        buf.putFloat(s0, 0.0f);
        buf.putFloat(s0 + 4, 0.5f);
        buf.putFloat(s0 + 8, 0.4f);
        buf.putFloat(s0 + 12, 0.0f);
        buf.putFloat(s0 + 16, 0.5f);
        buf.putFloat(s0 + 20, -0.6f);

        McntDefs.EntityDef[] defs = McntDefs.parseEntities(buf.array(), 5);
        check(defs.length == 2, "MSET entity count");
        check(defs[0].defId == 5 && defs[0].seats.size() == 2 && defs[0].noSneakDismount, "MSET skiff seats + noSneak");
        check(defs[0].seats.get(0).equals(new McntDefs.EntitySeat(0.0f, 0.5f, 0.4f)), "MSET seat 0");
        check(defs[0].seats.get(1).equals(new McntDefs.EntitySeat(0.0f, 0.5f, -0.6f)), "MSET seat 1");
        check(defs[1].defId == 6 && defs[1].seats.isEmpty() && !defs[1].noSneakDismount, "MSET plain empty");
        check(defs[1].flags == (McntDefs.ENT_PUSHABLE | McntDefs.ENT_NO_GRAVITY)
            && McntDefs.ENT_NO_GRAVITY == (1 << 6), "EntityDef keeps PUSHABLE and NO_GRAVITY flags");

        // Reject non-finite seat coordinate and reserved flag bit.
        byte[] badNan = buf.array().clone();
        Xxh64.putLe32(badNan, s0, Float.floatToRawIntBits(Float.NaN));
        boolean threwNan = false;
        try {
            McntDefs.parseEntities(badNan, 0);
        } catch (IllegalArgumentException expected) {
            threwNan = true;
        }
        check(threwNan, "MSET rejects NaN seat coordinate");

        byte[] badFlag = buf.array().clone();
        badFlag[rec + 7] = (byte) 0x02;
        boolean threwFlag = false;
        try {
            McntDefs.parseEntities(badFlag, 0);
        } catch (IllegalArgumentException expected) {
            threwFlag = true;
        }
        check(threwFlag, "MSET rejects reserved flag bit");

        // Non-ENT_SAVEABLE seated entity (ENT_SUMMONABLE only) retains its declared MSET seats.
        byte[] nonSaveable = buf.array().clone();
        Xxh64.putLe32(nonSaveable, entOff + 48, McntDefs.ENT_SUMMONABLE);
        McntDefs.EntityDef[] nsDefs = McntDefs.parseEntities(nonSaveable, 0);
        check((nsDefs[0].flags & McntDefs.ENT_SAVEABLE) == 0 && nsDefs[0].seats.size() == 2,
            "non-ENT_SAVEABLE entity retains declared MSET seats");

        // Backward compatibility: clearing MCNT_FLAG_ENTITY_SEATS ignores trailing bytes.
        byte[] legacy = buf.array().clone();
        Xxh64.putLe32(legacy, 8, 0);
        McntDefs.EntityDef[] legDefs = McntDefs.parseEntities(legacy, 0);
        check(legDefs[0].seats.isEmpty() && !legDefs[0].noSneakDismount, "legacy MCNT without MSET flag");
    }

    private static void testDecodeBlocksFromMcnt() {
        byte[] name = "ember:forge".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = blkOff + McntDefs.STRIDE_BLOCK;
        int total = poolOff + name.length;
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, ItemDef88.MCNT_MAGIC);
        buf.putInt(4, ItemDef88.MCNT_VERSION);
        buf.putLong(16, total);
        buf.putInt(24, poolOff);
        buf.putInt(28, name.length);
        int dir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        buf.putInt(dir, blkOff);
        buf.putInt(dir + 4, 1);
        buf.putInt(dir + 8, McntDefs.STRIDE_BLOCK);
        buf.putLong(blkOff, 0x1122334455667788L);
        buf.putInt(blkOff + 8, 0);
        buf.putInt(blkOff + 12, name.length);
        buf.putFloat(blkOff + 16, 3.5f);
        buf.putFloat(blkOff + 20, 6.0f);
        buf.put(blkOff + 24, (byte) 13);
        buf.put(blkOff + 25, (byte) 2);
        buf.put(blkOff + 26, (byte) McntDefs.RENDER_CUTOUT);
        buf.putShort(blkOff + 28, (short) 1);
        buf.putShort(blkOff + 30, (short) 4);
        check(McntDefs.BLK_FACE_CLICKED == (1 << 7), "BLK_FACE_CLICKED is bit 7");
        check(McntDefs.BLK_NO_COLLISION == (1 << 8), "BLK_NO_COLLISION is bit 8");
        int expectedFlags = McntDefs.BLK_REQUIRES_TOOL | McntDefs.BLK_EMITS_REDSTONE
            | McntDefs.BLK_FACE_CLICKED | McntDefs.BLK_NO_COLLISION;
        buf.putInt(blkOff + 32, expectedFlags);
        buf.putInt(blkOff + 36, 7);
        buf.putInt(blkOff + 40, 8);
        buf.putInt(blkOff + 44, 0xFF884422);
        buf.position(poolOff);
        buf.put(name);
        McntDefs.BlockDef[] defs = McntDefs.decodeBlocksFromMcnt(buf.array(), 5);
        check(defs.length == 1, "decoded 1 block");
        McntDefs.BlockDef d = defs[0];
        check(d.defId() == 5 && "ember:forge".equals(d.id()) && d.idHash() == 0x1122334455667788L, "block identity");
        check(d.hardness() == 3.5f && d.blastRes() == 6.0f && d.lightLevel() == 13, "block strength/light");
        check(d.minToolTier() == 2 && d.renderLayer() == McntDefs.RENDER_CUTOUT && d.toolKindMask() == 1, "block tool/layer");
        check(d.stateBits() == 4 && d.flags() == expectedFlags, "block flags");
        check(d.modelId() == 7 && d.lootTableId() == 8 && d.mapColor() == 0xFF884422, "block ids/color");
        check(d.base().isNone(), "legacy MCNT without MBLB defaults to BlockBase.NONE");
        check(d.sound() == McntDefs.BLOCK_SOUND_STONE, "legacy MCNT byte 27 = 0 defaults to BLOCK_SOUND_STONE");

        // BlockSound byte 27 decoding across valid boundaries and rejection of unknown IDs.
        check(McntDefs.BLOCK_SOUND_OFFSET == 27, "BLOCK_SOUND_OFFSET == 27");
        check(McntDefs.BLOCK_SOUND_STONE == 0 && McntDefs.BLOCK_SOUND_WOOD == 1, "STONE=0, WOOD=1");
        check(McntDefs.BLOCK_SOUND_MAX == 137, "BLOCK_SOUND_MAX == 137");
        for (int sid : new int[] {
            McntDefs.BLOCK_SOUND_STONE,
            McntDefs.BLOCK_SOUND_WOOD,
            McntDefs.BLOCK_SOUND_METAL,
            McntDefs.BLOCK_SOUND_GLASS,
            McntDefs.BLOCK_SOUND_WOOL,
            McntDefs.BLOCK_SOUND_CHERRY_WOOD,
            McntDefs.BLOCK_SOUND_MAX
        }) {
            byte[] withSound = buf.array().clone();
            withSound[blkOff + McntDefs.BLOCK_SOUND_OFFSET] = (byte) sid;
            McntDefs.BlockDef[] sd = McntDefs.decodeBlocksFromMcnt(withSound, 0);
            check(sd[0].sound() == sid, "decoded block sound " + sid);
            check(sd[0].withBase(new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, "")).sound() == sid,
                "withBase preserves sound " + sid);
            check(sd[0].withStateProps(java.util.List.of()).sound() == sid,
                "withStateProps preserves sound " + sid);
        }
        for (int bad : new int[] { McntDefs.BLOCK_SOUND_MAX + 1, 200, 255 }) {
            byte[] badSound = buf.array().clone();
            badSound[blkOff + McntDefs.BLOCK_SOUND_OFFSET] = (byte) bad;
            boolean threw = false;
            try {
                McntDefs.decodeBlocksFromMcnt(badSound, 0);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            check(threw, "decodeBlocksFromMcnt rejects unknown sound ID " + bad);
        }
        boolean negThrew = false;
        try {
            new McntDefs.BlockDef(
                0, "ember:bad", 1L, 1.0f, 1.0f, 0, 0, McntDefs.RENDER_SOLID, 0, 0, 0, 0, 0, 0,
                McntDefs.BlockBase.NONE, java.util.List.of(), -1);
        } catch (IllegalArgumentException expected) {
            negThrew = true;
        }
        check(negThrew, "BlockDef constructor rejects negative sound ID");
        testDecodeBlockBasesFromMcnt();
    }

    private static byte[] buildMcntWithBases(
        String[] ids,
        int[] stateBits,
        int[][] bases, // { blockIdx, kind, flags, reserved, ofIdxOrNeg1 }
        String[] extraStrings,
        int mblbVersion
    ) {
        java.io.ByteArrayOutputStream pool = new java.io.ByteArrayOutputStream();
        int[] nameOff = new int[ids.length];
        int[] nameLen = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            nameOff[i] = pool.size();
            nameLen[i] = b.length;
            pool.write(b, 0, b.length);
        }
        int[] extOff = new int[extraStrings.length];
        int[] extLen = new int[extraStrings.length];
        for (int i = 0; i < extraStrings.length; i++) {
            byte[] b = extraStrings[i].getBytes(StandardCharsets.UTF_8);
            extOff[i] = pool.size();
            extLen[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolStart = blkOff + ids.length * McntDefs.STRIDE_BLOCK;
        int mblbStart = (poolStart + poolBytes.length + 7) & ~7;
        int total = mblbStart + McntDefs.MBLB_HEADER_BYTES + bases.length * McntDefs.STRIDE_BLOCK_BASE;
        ByteBuffer buf = ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, ItemDef88.MCNT_MAGIC);
        buf.putInt(4, ItemDef88.MCNT_VERSION);
        buf.putInt(8, McntDefs.MCNT_FLAG_BLOCK_BASES);
        buf.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        buf.putLong(16, total);
        buf.putInt(24, poolStart);
        buf.putInt(28, poolBytes.length);
        int dir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        buf.putInt(dir, blkOff);
        buf.putInt(dir + 4, ids.length);
        buf.putInt(dir + 8, McntDefs.STRIDE_BLOCK);
        buf.putInt(McntDefs.MCNT_MBLB_DIR_EXT_OFF, mblbStart);
        for (int i = 0; i < ids.length; i++) {
            int at = blkOff + i * McntDefs.STRIDE_BLOCK;
            buf.putLong(at, i + 1L);
            buf.putInt(at + 8, nameOff[i]);
            buf.putInt(at + 12, nameLen[i]);
            buf.putFloat(at + 16, 1.5f);
            buf.putFloat(at + 20, 6.0f);
            buf.putShort(at + 28, (short) McntDefs.TOOL_PICKAXE);
            buf.putShort(at + 30, (short) stateBits[i]);
        }
        buf.position(poolStart);
        buf.put(poolBytes);
        buf.putInt(mblbStart, McntDefs.MBLB_MAGIC);
        buf.putInt(mblbStart + 4, bases.length);
        buf.putInt(mblbStart + 8, McntDefs.STRIDE_BLOCK_BASE);
        buf.putInt(mblbStart + 12, mblbVersion);
        for (int i = 0; i < bases.length; i++) {
            int rec = mblbStart + McntDefs.MBLB_HEADER_BYTES + i * McntDefs.STRIDE_BLOCK_BASE;
            buf.putInt(rec, bases[i][0]);
            buf.put(rec + 4, (byte) bases[i][1]);
            buf.put(rec + 5, (byte) bases[i][2]);
            buf.putShort(rec + 6, (short) bases[i][3]);
            int oi = bases[i][4];
            if (oi >= 0) {
                buf.putInt(rec + 8, extOff[oi]);
                buf.putInt(rec + 12, extLen[oi]);
            }
        }
        return buf.array();
    }

    private static void expectBadMblb(byte[] mcnt, String label) {
        try {
            McntDefs.decodeBlocksFromMcnt(mcnt, 0);
            check(false, "expected IllegalArgumentException for " + label);
        } catch (IllegalArgumentException expected) {
            check(true, "rejected " + label);
        }
    }

    private static void testDecodeBlockBasesFromMcnt() {
        String[] ids = { "m:marble", "m:marble_stairs", "m:stone_stairs", "m:marble_slab" };
        int[] sb = { 0, 0, 0, 0 };
        int[][] bases = {
            { 1, McntDefs.BLOCK_BASE_STAIRS, 0, 0, 0 },
            { 2, McntDefs.BLOCK_BASE_STAIRS, 0, 0, 1 },
            { 3, McntDefs.BLOCK_BASE_SLAB, McntDefs.BLOCK_BASE_FLAG_NO_DEFAULT_TAGS, 0, -1 },
        };
        byte[] ok = buildMcntWithBases(ids, sb, bases, new String[] { "m:marble", "minecraft:stone" }, 1);
        McntDefs.BlockDef[] decoded = McntDefs.decodeBlocksFromMcnt(ok, 10);
        check(decoded.length == 4, "MBLB decoded 4 blocks");
        check(decoded[0].base().isNone(), "marble has no base");
        check(decoded[1].base().kind() == McntDefs.BLOCK_BASE_STAIRS && "m:marble".equals(decoded[1].base().of()), "marble_stairs of");
        check(decoded[2].base().kind() == McntDefs.BLOCK_BASE_STAIRS && "minecraft:stone".equals(decoded[2].base().of()), "stone_stairs of");
        check(decoded[3].base().kind() == McntDefs.BLOCK_BASE_SLAB && decoded[3].base().noDefaultTags(), "marble_slab opt-out");

        // Reject unknown kind, kind 0, unknown flag, non-zero reserved, bad version, unsorted, stateBits, bad stairs `of`.
        expectBadMblb(buildMcntWithBases(new String[] { "m:a" }, new int[] { 0 }, new int[][] { { 0, 99, 0, 0, -1 } }, new String[0], 1), "unknown kind");
        expectBadMblb(buildMcntWithBases(new String[] { "m:a" }, new int[] { 0 }, new int[][] { { 0, McntDefs.BLOCK_BASE_MAX + 1, 0, 0, -1 } }, new String[0], 1), "kind MAX+1");
        expectBadMblb(buildMcntWithBases(new String[] { "m:a" }, new int[] { 0 }, new int[][] { { 0, 0, 0, 0, -1 } }, new String[0], 1), "kind NONE in MBLB");
        expectBadMblb(buildMcntWithBases(new String[] { "m:a" }, new int[] { 0 }, new int[][] { { 0, 2, 0x40, 0, -1 } }, new String[0], 1), "unknown flag");
        expectBadMblb(buildMcntWithBases(new String[] { "m:a" }, new int[] { 0 }, new int[][] { { 0, 2, 0, 1, -1 } }, new String[0], 1), "non-zero reserved");
        expectBadMblb(buildMcntWithBases(new String[] { "m:a" }, new int[] { 0 }, new int[][] { { 0, 2, 0, 0, -1 } }, new String[0], 2), "bad version");
        expectBadMblb(buildMcntWithBases(new String[] { "m:a", "m:b" }, new int[] { 0, 0 }, new int[][] { { 1, 2, 0, 0, -1 }, { 0, 3, 0, 0, -1 } }, new String[0], 1), "unsorted block_idx");
        expectBadMblb(buildMcntWithBases(new String[] { "m:a" }, new int[] { McntDefs.STATE_FACING }, new int[][] { { 0, 2, 0, 0, -1 } }, new String[0], 1), "conflicting stateBits");
        expectBadMblb(buildMcntWithBases(new String[] { "m:s" }, new int[] { 0 }, new int[][] { { 0, 1, 0, 0, -1 } }, new String[0], 1), "stairs empty of");
        expectBadMblb(buildMcntWithBases(new String[] { "m:s" }, new int[] { 0 }, new int[][] { { 0, 1, 0, 0, 0 } }, new String[] { "Bad:Id" }, 1), "stairs invalid of");
        expectBadMblb(buildMcntWithBases(new String[] { "m:s" }, new int[] { 0 }, new int[][] { { 0, 1, 0, 0, 0 } }, new String[] { "m:s" }, 1), "stairs self of");
        expectBadMblb(buildMcntWithBases(new String[] { "m:s" }, new int[] { 0 }, new int[][] { { 0, 1, 0, 0, 0 } }, new String[] { "m:nope" }, 1), "stairs missing of");
        expectBadMblb(buildMcntWithBases(new String[] { "m:b", "m:s1", "m:s2" }, new int[] { 0, 0, 0 },
            new int[][] { { 1, 1, 0, 0, 0 }, { 2, 1, 0, 0, 1 } }, new String[] { "m:b", "m:s1" }, 1), "stairs of stairs");
        expectBadMblb(buildMcntWithBases(new String[] { "m:a" }, new int[] { 0 }, new int[][] { { 0, 2, 0, 0, 0 } }, new String[] { "minecraft:stone" }, 1), "non-stairs with of");
    }

    private static final class IsolatedSdlLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        IsolatedSdlLoader(ClassLoader parent, Map<String, byte[]> classes) {
            super(parent);
            this.classes = classes;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> existing = findLoadedClass(name);
                if (existing == null) {
                    byte[] bytes = classes.get(name);
                    if (bytes != null) {
                        existing = defineClass(name, bytes, 0, bytes.length);
                    } else {
                        return super.loadClass(name, resolve);
                    }
                }
                if (resolve) {
                    resolveClass(existing);
                }
                return existing;
            }
        }
    }

    private static void emitIncCalls(ClassBuilder cb, ClassDesc owner, String name, String desc, char retKind) {
        int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        cb.withMethodBody(name, MethodTypeDesc.ofDescriptor(desc), pubStatic, code -> {
            code.getstatic(owner, "calls", ConstantDescs.CD_int);
            code.iconst_1();
            code.iadd();
            code.putstatic(owner, "calls", ConstantDescs.CD_int);
            switch (retKind) {
                case 'V' -> code.return_();
                case 'Z' -> {
                    code.iconst_0();
                    code.ireturn();
                }
                case 'J' -> {
                    code.loadConstant(0xDEADL);
                    code.lreturn();
                }
                case 'S' -> {
                    code.loadConstant("OS_CLIPBOARD_LEAK");
                    code.areturn();
                }
                default -> throw new IllegalArgumentException("Unexpected retKind: " + retKind);
            }
        });
    }

    private static byte[] buildEmptyStub(String internalName) {
        return ClassFile.of().build(ClassDesc.ofInternalName(internalName), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withVersion(ClassFile.JAVA_8_VERSION, 0);
        });
    }

    private static byte[] buildSyntheticSdlProperties() {
        ClassDesc owner = ClassDesc.ofInternalName("org/lwjgl/sdl/SDLProperties");
        ClassDesc cdMap = ClassDesc.ofInternalName("java/util/Map");
        ClassDesc cdHashMap = ClassDesc.ofInternalName("java/util/HashMap");
        int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        return ClassFile.of().build(owner, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withVersion(ClassFile.JAVA_8_VERSION, 0);
            cb.withField("calls", ConstantDescs.CD_int, pubStatic);
            cb.withField("lastPropsId", ConstantDescs.CD_int, pubStatic);
            cb.withField("recorded", cdMap, pubStatic);
            cb.withMethodBody("<clinit>", MethodTypeDesc.ofDescriptor("()V"), ClassFile.ACC_STATIC, code -> {
                code.new_(cdHashMap);
                code.dup();
                code.invokespecial(cdHashMap, "<init>", MethodTypeDesc.ofDescriptor("()V"));
                code.putstatic(owner, "recorded", cdMap);
                code.return_();
            });
            cb.withMethodBody(
                "SDL_SetBooleanProperty",
                MethodTypeDesc.ofDescriptor("(ILjava/lang/CharSequence;Z)Z"),
                pubStatic,
                code -> {
                    code.getstatic(owner, "calls", ConstantDescs.CD_int);
                    code.iconst_1();
                    code.iadd();
                    code.putstatic(owner, "calls", ConstantDescs.CD_int);
                    code.iload(0);
                    code.putstatic(owner, "lastPropsId", ConstantDescs.CD_int);
                    code.getstatic(owner, "recorded", cdMap);
                    code.aload(1);
                    code.invokevirtual(ConstantDescs.CD_Object, "toString", MethodTypeDesc.ofDescriptor("()Ljava/lang/String;"));
                    code.iload(2);
                    code.invokestatic(ConstantDescs.CD_Boolean, "valueOf", MethodTypeDesc.ofDescriptor("(Z)Ljava/lang/Boolean;"));
                    code.invokeinterface(cdMap, "put", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"));
                    code.pop();
                    code.iconst_1();
                    code.ireturn();
                });
        });
    }

    private static byte[] buildSyntheticSdlVideo(boolean includeShow) {
        ClassDesc owner = ClassDesc.ofInternalName(HostCoreAgent.SDL_VIDEO_INTERNAL_NAME);
        int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        return ClassFile.of().build(owner, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withVersion(ClassFile.JAVA_8_VERSION, 0);
            cb.withField("calls", ConstantDescs.CD_int, pubStatic);
            cb.withField("lastFlags", ConstantDescs.CD_long, pubStatic);
            cb.withField("lastProps", ConstantDescs.CD_int, pubStatic);
            for (String desc : new String[] { "(Ljava/lang/CharSequence;IIJ)J", "(Ljava/nio/ByteBuffer;IIJ)J" }) {
                cb.withMethodBody("SDL_CreateWindow", MethodTypeDesc.ofDescriptor(desc), pubStatic, code -> {
                    code.lload(3);
                    code.putstatic(owner, "lastFlags", ConstantDescs.CD_long);
                    code.loadConstant(101L);
                    code.lreturn();
                });
            }
            cb.withMethodBody("nSDL_CreateWindow", MethodTypeDesc.ofDescriptor("(JIIJ)J"), pubStatic, code -> {
                code.lload(4);
                code.putstatic(owner, "lastFlags", ConstantDescs.CD_long);
                code.loadConstant(102L);
                code.lreturn();
            });
            cb.withMethodBody("SDL_CreateWindowWithProperties", MethodTypeDesc.ofDescriptor("(I)J"), pubStatic, code -> {
                code.iload(0);
                code.putstatic(owner, "lastProps", ConstantDescs.CD_int);
                code.loadConstant(103L);
                code.lreturn();
            });
            if (includeShow) {
                emitIncCalls(cb, owner, "SDL_ShowWindow", "(J)Z", 'Z');
            }
            emitIncCalls(cb, owner, "SDL_RaiseWindow", "(J)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_RestoreWindow", "(J)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_MaximizeWindow", "(J)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_FlashWindow", "(JI)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_SetWindowMouseGrab", "(JZ)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_SetWindowKeyboardGrab", "(JZ)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_SetWindowFullscreen", "(JZ)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_SetWindowFullscreenMode", "(JLorg/lwjgl/sdl/SDL_DisplayMode;)Z", 'Z');
            emitIncCalls(cb, owner, "nSDL_SetWindowFullscreenMode", "(JJ)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_SetWindowFocusable", "(JZ)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_SetWindowAlwaysOnTop", "(JZ)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_ShowWindowSystemMenu", "(JII)Z", 'Z');
        });
    }

    private static byte[] buildSyntheticSdlMouse(boolean includeWarp) {
        ClassDesc owner = ClassDesc.ofInternalName(HostCoreAgent.SDL_MOUSE_INTERNAL_NAME);
        int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        return ClassFile.of().build(owner, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withVersion(ClassFile.JAVA_8_VERSION, 0);
            cb.withField("calls", ConstantDescs.CD_int, pubStatic);
            if (includeWarp) {
                emitIncCalls(cb, owner, "SDL_WarpMouseInWindow", "(JFF)V", 'V');
            }
            emitIncCalls(cb, owner, "SDL_WarpMouseGlobal", "(FF)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_SetWindowRelativeMouseMode", "(JZ)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_CaptureMouse", "(Z)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_HideCursor", "()Z", 'Z');
            emitIncCalls(cb, owner, "SDL_ShowCursor", "()Z", 'Z');
            emitIncCalls(cb, owner, "SDL_SetCursor", "(J)Z", 'Z');
            cb.withMethodBody("SDL_GetWindowRelativeMouseMode", MethodTypeDesc.ofDescriptor("(J)Z"), pubStatic, code -> {
                code.iconst_0();
                code.ireturn();
            });
        });
    }

    private static byte[] buildSyntheticSdlClipboard() {
        ClassDesc owner = ClassDesc.ofInternalName(HostCoreAgent.SDL_CLIPBOARD_INTERNAL_NAME);
        int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        return ClassFile.of().build(owner, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withVersion(ClassFile.JAVA_8_VERSION, 0);
            cb.withField("calls", ConstantDescs.CD_int, pubStatic);
            emitIncCalls(cb, owner, "SDL_SetClipboardText", "(Ljava/nio/ByteBuffer;)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_SetClipboardText", "(Ljava/lang/CharSequence;)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_GetClipboardText", "()Ljava/lang/String;", 'S');
            emitIncCalls(cb, owner, "SDL_HasClipboardText", "()Z", 'Z');
            emitIncCalls(cb, owner, "SDL_ClearClipboardData", "()Z", 'Z');
            emitIncCalls(cb, owner, "nSDL_SetClipboardText", "(J)Z", 'Z');
            emitIncCalls(cb, owner, "nSDL_GetClipboardText", "()J", 'J');
        });
    }

    private static byte[] buildSyntheticSdlMisc() {
        ClassDesc owner = ClassDesc.ofInternalName(HostCoreAgent.SDL_MISC_INTERNAL_NAME);
        int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        return ClassFile.of().build(owner, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withVersion(ClassFile.JAVA_8_VERSION, 0);
            cb.withField("calls", ConstantDescs.CD_int, pubStatic);
            emitIncCalls(cb, owner, "SDL_OpenURL", "(Ljava/lang/CharSequence;)Z", 'Z');
            emitIncCalls(cb, owner, "SDL_OpenURL", "(Ljava/nio/ByteBuffer;)Z", 'Z');
            emitIncCalls(cb, owner, "nSDL_OpenURL", "(J)Z", 'Z');
        });
    }

    private static void checkThrowsIse(Runnable action, String msg) {
        boolean threw = false;
        try {
            action.run();
        } catch (IllegalStateException e) {
            threw = e.getMessage() != null && e.getMessage().contains("[Marrow]");
        }
        check(threw, msg);
    }

    private static void testHeadlessSdl3Synthetic() throws Exception {
        HostDiagRing diag = new HostDiagRing(64, 0L);
        HostCoreAgent.CoreClassTransformer tx = new HostCoreAgent.CoreClassTransformer(true, false, diag);
        HostCoreAgent.CoreClassTransformer nonHeadless = new HostCoreAgent.CoreClassTransformer(false, false, diag);
        HostCoreAgent.CoreClassTransformer dedServer = new HostCoreAgent.CoreClassTransformer(true, true, diag);

        for (String name : new String[] {
            HostCoreAgent.SDL_VIDEO_INTERNAL_NAME,
            HostCoreAgent.SDL_MOUSE_INTERNAL_NAME,
            HostCoreAgent.SDL_CLIPBOARD_INTERNAL_NAME,
            HostCoreAgent.SDL_MISC_INTERNAL_NAME,
            HostCoreAgent.GLFW_INTERNAL_NAME
        }) {
            check(tx.mayTransformClass(name), "headless mayTransformClass(" + name + ")");
            check(!nonHeadless.mayTransformClass(name), "non-headless skips " + name);
        }

        // Fail-closed before any windowing class is patched.
        check(!tx.isWindowingPatched(), "windowing initially unpatched");
        check(!tx.isMousePatched(), "mouse initially unpatched");
        checkThrowsIse(tx::requireHeadlessWindowingPatched, "unpatched headless client fails closed");
        checkThrowsIse(tx::requireHeadlessMousePatched, "unpatched headless mouse fails closed");
        dedServer.requireHeadlessWindowingPatched();
        dedServer.requireHeadlessMousePatched();
        nonHeadless.requireHeadlessWindowingPatched();
        nonHeadless.requireHeadlessMousePatched();
        HostCoreAgent.Boot.shutdown();
        checkThrowsIse(
            () -> HostCoreAgent.Boot.requireHeadlessWindowingPatched(true, false),
            "Boot.requireHeadlessWindowingPatched fails closed without active transformer");
        checkThrowsIse(
            () -> HostCoreAgent.Boot.requireHeadlessMousePatched(true, false),
            "Boot.requireHeadlessMousePatched fails closed without active transformer");
        HostCoreAgent.Boot.requireHeadlessWindowingPatched(true, true);
        HostCoreAgent.Boot.requireHeadlessWindowingPatched(false, false);
        HostCoreAgent.Boot.requireHeadlessMousePatched(true, true);
        HostCoreAgent.Boot.requireHeadlessMousePatched(false, false);

        byte[] rawVideo = buildSyntheticSdlVideo(true);
        byte[] rawMouse = buildSyntheticSdlMouse(true);
        byte[] rawClip = buildSyntheticSdlClipboard();
        byte[] rawMisc = buildSyntheticSdlMisc();
        check(nonHeadless.transform(null, HostCoreAgent.SDL_VIDEO_INTERNAL_NAME, null, null, rawVideo) == null,
            "non-headless transform returns null");

        byte[] patVideo = tx.transform(null, HostCoreAgent.SDL_VIDEO_INTERNAL_NAME, null, null, rawVideo);
        byte[] patMouse = tx.transform(null, HostCoreAgent.SDL_MOUSE_INTERNAL_NAME, null, null, rawMouse);
        byte[] patClip = tx.transform(null, HostCoreAgent.SDL_CLIPBOARD_INTERNAL_NAME, null, null, rawClip);
        byte[] patMisc = tx.transform(null, HostCoreAgent.SDL_MISC_INTERNAL_NAME, null, null, rawMisc);
        check(patVideo != null && patMouse != null && patClip != null && patMisc != null, "all 4 SDL3 stubs patched");
        check(tx.isWindowingPatched(), "windowingPatched set after SDLVideo transform");
        check(tx.isMousePatched(), "mousePatched set after SDLMouse transform");
        check(tx.headlessPatchFailure() == null, "no headlessPatchFailure after valid SDL3 transforms");
        tx.requireHeadlessWindowingPatched();
        tx.requireHeadlessMousePatched();

        ClassHierarchyResolver resolver = ClassFileHooker.offlineResolver(null);
        check(ClassFileHooker.verify(patVideo, resolver).isEmpty(), "synthetic SDLVideo verifies with 0 errors");
        check(ClassFileHooker.verify(patMouse, resolver).isEmpty(), "synthetic SDLMouse verifies with 0 errors");
        check(ClassFileHooker.verify(patClip, resolver).isEmpty(), "synthetic SDLClipboard verifies with 0 errors");
        check(ClassFileHooker.verify(patMisc, resolver).isEmpty(), "synthetic SDLMisc verifies with 0 errors");

        Map<String, byte[]> defs = new HashMap<>();
        defs.put("org.lwjgl.sdl.SDL_DisplayMode", buildEmptyStub("org/lwjgl/sdl/SDL_DisplayMode"));
        defs.put("org.lwjgl.sdl.SDLProperties", buildSyntheticSdlProperties());
        defs.put("org.lwjgl.sdl.SDLVideo", patVideo);
        defs.put("org.lwjgl.sdl.SDLMouse", patMouse);
        defs.put("org.lwjgl.sdl.SDLClipboard", patClip);
        defs.put("org.lwjgl.sdl.SDLMisc", patMisc);
        IsolatedSdlLoader loader = new IsolatedSdlLoader(Mc264HooksTest.class.getClassLoader(), defs);

        Class<?> clsMode = loader.loadClass("org.lwjgl.sdl.SDL_DisplayMode");
        Class<?> clsProps = loader.loadClass("org.lwjgl.sdl.SDLProperties");
        Class<?> clsVideo = loader.loadClass("org.lwjgl.sdl.SDLVideo");
        Class<?> clsMouse = loader.loadClass("org.lwjgl.sdl.SDLMouse");
        Class<?> clsClip = loader.loadClass("org.lwjgl.sdl.SDLClipboard");
        Class<?> clsMisc = loader.loadClass("org.lwjgl.sdl.SDLMisc");

        // SDLVideo creation flags: preserve Vulkan bit, set HIDDEN | BORDERLESS | NOT_FOCUSABLE, clear fullscreen/resizable/grab/etc.
        long vulkanBit = 0x10000000L;
        long inputFlags = vulkanBit | HostCoreAgent.SDL_WINDOW_HEADLESS_CLEAR_MASK;
        long expectedFlags = vulkanBit | HostCoreAgent.SDL_WINDOW_HEADLESS_SET_MASK;
        check(Long.valueOf(101L).equals(clsVideo.getMethod("SDL_CreateWindow", CharSequence.class, int.class, int.class, long.class)
            .invoke(null, "MC", 854, 480, inputFlags)), "SDL_CreateWindow(CharSequence) returns handle");
        check(clsVideo.getField("lastFlags").getLong(null) == expectedFlags,
            "SDL_CreateWindow(CharSequence) forces hidden+not-focusable and clears intrusive flags");
        clsVideo.getField("lastFlags").setLong(null, 0L);
        check(Long.valueOf(101L).equals(clsVideo.getMethod("SDL_CreateWindow", ByteBuffer.class, int.class, int.class, long.class)
            .invoke(null, ByteBuffer.allocate(1), 854, 480, inputFlags)), "SDL_CreateWindow(ByteBuffer) returns handle");
        check(clsVideo.getField("lastFlags").getLong(null) == expectedFlags,
            "SDL_CreateWindow(ByteBuffer) forces hidden+not-focusable");
        clsVideo.getField("lastFlags").setLong(null, 0L);
        check(Long.valueOf(102L).equals(clsVideo.getMethod("nSDL_CreateWindow", long.class, int.class, int.class, long.class)
            .invoke(null, 0L, 854, 480, inputFlags)), "nSDL_CreateWindow returns handle");
        check(clsVideo.getField("lastFlags").getLong(null) == expectedFlags,
            "nSDL_CreateWindow forces hidden+not-focusable");

        // SDL_CreateWindowWithProperties: skips props == 0, sets headless properties when non-zero.
        clsVideo.getMethod("SDL_CreateWindowWithProperties", int.class).invoke(null, 0);
        check(clsProps.getField("calls").getInt(null) == 0, "SDL_CreateWindowWithProperties(0) skips SDLProperties");
        check(Long.valueOf(103L).equals(clsVideo.getMethod("SDL_CreateWindowWithProperties", int.class).invoke(null, 42)),
            "SDL_CreateWindowWithProperties(42) returns handle");
        check(clsProps.getField("lastPropsId").getInt(null) == 42, "SDLProperties received props id 42");
        @SuppressWarnings("unchecked")
        Map<String, Boolean> rec = (Map<String, Boolean>) clsProps.getField("recorded").get(null);
        check(Boolean.TRUE.equals(rec.get("SDL.window.create.hidden")), "prop hidden=true");
        check(Boolean.FALSE.equals(rec.get("SDL.window.create.focusable")), "prop focusable=false");
        check(Boolean.FALSE.equals(rec.get("SDL.window.create.fullscreen")), "prop fullscreen=false");
        check(Boolean.FALSE.equals(rec.get("SDL.window.create.maximized")), "prop maximized=false");
        check(Boolean.FALSE.equals(rec.get("SDL.window.create.mouse_grabbed")), "prop mouse_grabbed=false");

        // SDLVideo suppressed methods return true and never execute underlying body.
        for (String m : new String[] { "SDL_ShowWindow", "SDL_RaiseWindow", "SDL_RestoreWindow", "SDL_MaximizeWindow" }) {
            check(Boolean.TRUE.equals(clsVideo.getMethod(m, long.class).invoke(null, 1L)), m + " returns true");
        }
        check(Boolean.TRUE.equals(clsVideo.getMethod("SDL_FlashWindow", long.class, int.class).invoke(null, 1L, 1)),
            "SDL_FlashWindow returns true");
        for (String m : new String[] {
            "SDL_SetWindowMouseGrab", "SDL_SetWindowKeyboardGrab", "SDL_SetWindowFullscreen",
            "SDL_SetWindowFocusable", "SDL_SetWindowAlwaysOnTop"
        }) {
            check(Boolean.TRUE.equals(clsVideo.getMethod(m, long.class, boolean.class).invoke(null, 1L, true)),
                m + " returns true");
        }
        check(Boolean.TRUE.equals(clsVideo.getMethod("SDL_SetWindowFullscreenMode", long.class, clsMode).invoke(null, 1L, null)),
            "SDL_SetWindowFullscreenMode returns true");
        check(Boolean.TRUE.equals(clsVideo.getMethod("nSDL_SetWindowFullscreenMode", long.class, long.class).invoke(null, 1L, 0L)),
            "nSDL_SetWindowFullscreenMode returns true");
        check(Boolean.TRUE.equals(clsVideo.getMethod("SDL_ShowWindowSystemMenu", long.class, int.class, int.class).invoke(null, 1L, 0, 0)),
            "SDL_ShowWindowSystemMenu returns true");
        check(clsVideo.getField("calls").getInt(null) == 0, "no suppressed SDLVideo body executed");

        // SDLMouse suppressed methods.
        clsMouse.getMethod("SDL_WarpMouseInWindow", long.class, float.class, float.class).invoke(null, 1L, 100f, 200f);
        check(Boolean.TRUE.equals(clsMouse.getMethod("SDL_WarpMouseGlobal", float.class, float.class).invoke(null, 10f, 20f)),
            "SDL_WarpMouseGlobal returns true");
        check(Boolean.TRUE.equals(clsMouse.getMethod("SDL_SetWindowRelativeMouseMode", long.class, boolean.class).invoke(null, 1L, true)),
            "SDL_SetWindowRelativeMouseMode returns true");
        check(Boolean.TRUE.equals(clsMouse.getMethod("SDL_CaptureMouse", boolean.class).invoke(null, true)),
            "SDL_CaptureMouse returns true");
        check(Boolean.TRUE.equals(clsMouse.getMethod("SDL_HideCursor").invoke(null)), "SDL_HideCursor returns true");
        check(Boolean.TRUE.equals(clsMouse.getMethod("SDL_ShowCursor").invoke(null)), "SDL_ShowCursor returns true");
        check(Boolean.TRUE.equals(clsMouse.getMethod("SDL_SetCursor", long.class).invoke(null, 7L)), "SDL_SetCursor returns true");
        check(Boolean.FALSE.equals(clsMouse.getMethod("SDL_GetWindowRelativeMouseMode", long.class).invoke(null, 1L)),
            "SDL_GetWindowRelativeMouseMode untouched");
        check(clsMouse.getField("calls").getInt(null) == 0, "no suppressed SDLMouse body executed");

        // SDLClipboard stays strictly in-memory via MarrowBridge.
        MarrowBridge.clearHeadlessClipboardData();
        try {
            Method getClip = clsClip.getMethod("SDL_GetClipboardText");
            Method hasClip = clsClip.getMethod("SDL_HasClipboardText");
            Method setCs = clsClip.getMethod("SDL_SetClipboardText", CharSequence.class);
            Method setBb = clsClip.getMethod("SDL_SetClipboardText", ByteBuffer.class);
            Method clearClip = clsClip.getMethod("SDL_ClearClipboardData");

            check("".equals(getClip.invoke(null)), "initial headless clipboard is empty string");
            check(Boolean.FALSE.equals(hasClip.invoke(null)), "initial headless clipboard has=false");
            check(Boolean.TRUE.equals(setCs.invoke(null, "hello marrow")), "setClipboard(CharSequence) ok");
            check("hello marrow".equals(getClip.invoke(null)), "getClipboard matches CharSequence");
            check(Boolean.TRUE.equals(hasClip.invoke(null)), "hasClipboard true after set");

            byte[] utf8 = "caf\u00e9\0TRAILING".getBytes(StandardCharsets.UTF_8);
            ByteBuffer direct = ByteBuffer.allocateDirect(utf8.length + 2);
            direct.put((byte) 'X');
            direct.put((byte) 'Y');
            direct.put(utf8);
            direct.position(2);
            check(Boolean.TRUE.equals(setBb.invoke(null, direct)), "setClipboard(ByteBuffer) ok");
            check(direct.position() == 2, "setClipboard(ByteBuffer) preserves caller position");
            check("caf\u00e9".equals(getClip.invoke(null)), "getClipboard stops at NUL and decodes UTF-8");

            check(Boolean.TRUE.equals(clearClip.invoke(null)), "clearClipboard ok");
            check("".equals(getClip.invoke(null)) && Boolean.FALSE.equals(hasClip.invoke(null)), "clipboard cleared");
            check(Boolean.TRUE.equals(clsClip.getMethod("nSDL_SetClipboardText", long.class).invoke(null, 0L)),
                "nSDL_SetClipboardText suppressed");
            check(Long.valueOf(0L).equals(clsClip.getMethod("nSDL_GetClipboardText").invoke(null)),
                "nSDL_GetClipboardText returns 0L");
            check(clsClip.getField("calls").getInt(null) == 0, "no native SDLClipboard body executed");
        } finally {
            MarrowBridge.clearHeadlessClipboardData();
        }

        // SDLMisc.SDL_OpenURL suppressed.
        check(Boolean.TRUE.equals(clsMisc.getMethod("SDL_OpenURL", CharSequence.class).invoke(null, "https://example.invalid")),
            "SDL_OpenURL(CharSequence) returns true");
        ByteBuffer urlBuf = ByteBuffer.wrap("https://example.invalid/bb\0".getBytes(StandardCharsets.UTF_8));
        check(Boolean.TRUE.equals(clsMisc.getMethod("SDL_OpenURL", ByteBuffer.class).invoke(null, urlBuf)),
            "SDL_OpenURL(ByteBuffer) returns true");
        check(urlBuf.position() == 0, "SDL_OpenURL(ByteBuffer) preserves caller position");
        check(Boolean.TRUE.equals(clsMisc.getMethod("nSDL_OpenURL", long.class).invoke(null, 0L)),
            "nSDL_OpenURL returns true");
        check(clsMisc.getField("calls").getInt(null) == 0, "no native SDLMisc body executed");

        // Fail-closed on missing required SDLVideo method and corrupt bytecode.
        HostCoreAgent.CoreClassTransformer badVideoTx = new HostCoreAgent.CoreClassTransformer(true, false, new HostDiagRing(16, 0L));
        byte[] incompleteVideo = buildSyntheticSdlVideo(false);
        checkThrowsIse(
            () -> badVideoTx.transform(null, HostCoreAgent.SDL_VIDEO_INTERNAL_NAME, null, null, incompleteVideo),
            "incomplete SDLVideo throws IllegalStateException");
        check(!badVideoTx.isWindowingPatched(), "incomplete SDLVideo does not mark windowingPatched");
        check(badVideoTx.headlessPatchFailure() != null, "incomplete SDLVideo records headlessPatchFailure");
        checkThrowsIse(badVideoTx::requireHeadlessWindowingPatched, "requireHeadlessWindowingPatched fails after bad SDLVideo");

        HostCoreAgent.CoreClassTransformer corruptTx = new HostCoreAgent.CoreClassTransformer(true, false, new HostDiagRing(16, 0L));
        checkThrowsIse(
            () -> corruptTx.transform(null, HostCoreAgent.SDL_VIDEO_INTERNAL_NAME, null, null, new byte[] { 1, 2, 3 }),
            "corrupt SDLVideo throws IllegalStateException");
        checkThrowsIse(corruptTx::requireHeadlessWindowingPatched, "requireHeadlessWindowingPatched fails after corrupt SDLVideo");

        // Fail-closed if SDLMouse fails to patch even after SDLVideo succeeded.
        byte[] incompleteMouse = buildSyntheticSdlMouse(false);
        checkThrowsIse(
            () -> tx.transform(null, HostCoreAgent.SDL_MOUSE_INTERNAL_NAME, null, null, incompleteMouse),
            "incomplete SDLMouse throws IllegalStateException");
        checkThrowsIse(tx::requireHeadlessWindowingPatched, "requireHeadlessWindowingPatched fails after bad SDLMouse");
        checkThrowsIse(tx::requireHeadlessMousePatched, "requireHeadlessMousePatched fails after bad SDLMouse");

        // Already-loaded SDLVideo: fails closed if retransform unsupported, retransforms if supported.
        HostCoreAgent.CoreClassTransformer rtTx = new HostCoreAgent.CoreClassTransformer(true, false, new HostDiagRing(16, 0L));
        List<Class<?>> retransformed = new ArrayList<>();
        Instrumentation mockInst = (Instrumentation) Proxy.newProxyInstance(
            Mc264HooksTest.class.getClassLoader(),
            new Class<?>[] { Instrumentation.class },
            (proxy, method, mArgs) -> switch (method.getName()) {
                case "getAllLoadedClasses" -> new Class<?>[] { String.class, clsVideo };
                case "isModifiableClass" -> Boolean.TRUE;
                case "retransformClasses" -> {
                    for (Class<?> c : (Class<?>[]) mArgs[0]) {
                        retransformed.add(c);
                    }
                    yield null;
                }
                default -> method.getReturnType() == boolean.class ? Boolean.FALSE : null;
            });
        checkThrowsIse(
            () -> HostCoreAgent.Boot.retransformLoadedHeadlessClasses(mockInst, rtTx, false, null),
            "already-loaded SDLVideo fails closed when retransform unsupported");
        HostCoreAgent.Boot.retransformLoadedHeadlessClasses(mockInst, rtTx, true, null);
        check(retransformed.size() == 1 && retransformed.get(0) == clsVideo,
            "already-loaded SDLVideo passed to retransformClasses when supported");
    }

    private static Path findJarByName(String envKey, String filePrefix, Path mcJar) {
        String env = System.getenv(envKey);
        if (env != null && !env.isBlank()) {
            Path p = Path.of(env.trim());
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp != null && !cp.isBlank()) {
            for (String entry : cp.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
                if (entry.isBlank()) {
                    continue;
                }
                Path p = Path.of(entry.trim());
                String fn = p.getFileName() != null ? p.getFileName().toString() : "";
                if (fn.startsWith(filePrefix) && fn.endsWith(".jar") && !fn.contains("natives") && Files.isRegularFile(p)) {
                    if ("lwjgl".equals(filePrefix) && !fn.equals("lwjgl.jar") && !fn.matches("lwjgl-[0-9].*")) {
                        continue;
                    }
                    return p;
                }
            }
        }
        if (mcJar != null && mcJar.getParent() != null) {
            Path sibling = mcJar.getParent().resolve("libs").resolve(filePrefix + ".jar");
            if (Files.isRegularFile(sibling)) {
                return sibling;
            }
        }
        Path cached = Path.of("host", "build", "mc-cache", "26.4.1", "libs", filePrefix + ".jar");
        return Files.isRegularFile(cached) ? cached : null;
    }

    private static int countSubstrings(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static byte[] appendMarkerByte(byte[] src, byte marker) {
        byte[] out = java.util.Arrays.copyOf(src, src.length + 1);
        out[src.length] = marker;
        return out;
    }

    private static Instrumentation fakeLoadedClassesInstrumentation(Class<?>... loaded) {
        return (Instrumentation) Proxy.newProxyInstance(
            Mc264HooksTest.class.getClassLoader(),
            new Class<?>[] { Instrumentation.class },
            (proxy, method, args) -> {
                if ("getAllLoadedClasses".equals(method.getName())) {
                    return loaded.clone();
                }
                return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
            }
        );
    }

    private static byte[] buildEmptyClass(String internalName) {
        return ClassFile.of().build(ClassDesc.ofInternalName(internalName), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void);
                code.return_();
            });
        });
    }

    private static byte[] stripMethod(byte[] classBytes, String methodName, String methodDesc,
                                      ClassHierarchyResolver resolver) {
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel model = cf.parse(classBytes);
        boolean[] removed = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm
                && methodName.equals(mm.methodName().stringValue())
                && (methodDesc == null || methodDesc.equals(mm.methodType().stringValue()))) {
                removed[0] = true;
                return;
            }
            cb.with(ce);
        });
        check(removed[0], "stripMethod removed " + methodName + (methodDesc != null ? methodDesc : ""));
        return out;
    }

    private static boolean classInvokes(byte[] classBytes, String ownerInternal, String methodName) {
        ClassModel model = ClassFile.of().parse(classBytes);
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            for (java.lang.classfile.CodeElement el : mm.code().get()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                    && ownerInternal.equals(inv.owner().asInternalName())
                    && methodName.equals(inv.name().stringValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class ResourceOnlyLoader extends ClassLoader {
        private final Set<String> resources;
        private final java.net.URL dummyUrl;
        int loadAttempts;

        ResourceOnlyLoader(Set<String> resources) throws Exception {
            super(null);
            this.resources = Set.copyOf(resources);
            this.dummyUrl = java.net.URI.create("file:///marrow-synthetic.class").toURL();
        }

        Class<?> defineSynthetic(String binaryName, byte[] bytes) {
            return defineClass(binaryName, bytes, 0, bytes.length);
        }

        @Override
        protected java.net.URL findResource(String name) {
            return resources.contains(name) ? dummyUrl : null;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("java.")) {
                loadAttempts++;
            }
            return super.loadClass(name, resolve);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            loadAttempts++;
            throw new ClassNotFoundException(name);
        }
    }

    private static void testMc264ClassTransformerSynthetic() throws Exception {
        // 0. Strict option parsing defaults to true; only "false" (any case) and "0" disable it.
        check(HostCoreAgent.boolOptionDefaultTrue(null), "boolOptionDefaultTrue(null)");
        check(HostCoreAgent.boolOptionDefaultTrue("true"), "boolOptionDefaultTrue(true)");
        check(HostCoreAgent.boolOptionDefaultTrue("1"), "boolOptionDefaultTrue(1)");
        check(!HostCoreAgent.boolOptionDefaultTrue("false"), "boolOptionDefaultTrue(false)");
        check(!HostCoreAgent.boolOptionDefaultTrue("FALSE"), "boolOptionDefaultTrue(FALSE)");
        check(!HostCoreAgent.boolOptionDefaultTrue("0"), "boolOptionDefaultTrue(0)");

        // Standalone callers without Boot.install must not crash when calling requireMc264HooksHealthy.
        HostCoreAgent.Boot.shutdown();
        check(HostCoreAgent.Boot.activeMc264Transformer() == null, "no active Mc264ClassTransformer after shutdown");
        HostCoreAgent.Boot.requireMc264HooksHealthy(Mc264HooksTest.class.getClassLoader());

        java.io.PrintStream origErr = System.err;

        // 1. Isolation across 4 patch sets: optional Terrain failure keeps Core + Accel and still runs Scene.
        {
            String cls = "fake/mc/LevelRenderer";
            HostDiagRing diag = new HostDiagRing(64, 5_000L);
            List<HostCoreAgent.Mc264ClassTransformer.PatchSet> sets = List.of(
                new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    HostCoreAgent.Mc264ClassTransformer.PATCH_SET_CORE, true, Set.of(cls),
                    (n, b, r) -> appendMarkerByte(b, (byte) 1)),
                new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    HostCoreAgent.Mc264ClassTransformer.PATCH_SET_RENDER_ACCEL, false, Set.of(cls),
                    (n, b, r) -> appendMarkerByte(b, (byte) 2)),
                new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    HostCoreAgent.Mc264ClassTransformer.PATCH_SET_TERRAIN, false, Set.of(cls),
                    (n, b, r) -> { throw new IllegalStateException("missing terrain anchor"); }),
                new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    HostCoreAgent.Mc264ClassTransformer.PATCH_SET_SCENE, false, Set.of(cls),
                    (n, b, r) -> appendMarkerByte(b, (byte) 4))
            );
            HostCoreAgent.Mc264ClassTransformer tx =
                new HostCoreAgent.Mc264ClassTransformer(false, true, diag, sets, 16);
            java.io.ByteArrayOutputStream errBuf = new java.io.ByteArrayOutputStream();
            byte[] out;
            System.setErr(new java.io.PrintStream(errBuf, true, StandardCharsets.UTF_8));
            try {
                out = tx.transform(null, cls, null, null, new byte[] { 0 });
                // Excluded prefixes, nulls, and untargeted classes are untouched.
                check(tx.transform(null, null, null, null, new byte[] { 0 }) == null, "null className -> null");
                check(tx.transform(null, cls, null, null, null) == null, "null buffer -> null");
                check(tx.transform(null, "fake/mc/Other", null, null, new byte[] { 0 }) == null, "untargeted -> null");
                for (String excl : List.of("java/lang/String", "javax/net/Foo", "sun/misc/Foo",
                    "jdk/internal/Foo", "com/sun/Foo", "com/marrow/Foo")) {
                    check(tx.transform(null, excl, null, null, new byte[] { 0 }) == null, "excluded " + excl);
                }
            } finally {
                System.setErr(origErr);
            }
            check(java.util.Arrays.equals(new byte[] { 0, 1, 2, 4 }, out),
                "optional Terrain failure preserved Core + Accel and still ran Scene");
            check(tx.transformedCount() == 1L, "transformedCount == 1");
            check(tx.failureCount() == 1L && tx.requiredFailureCount() == 0L, "only 1 optional failure counted");
            check(tx.firstRequiredFailure() == null, "no required failure when only Terrain threw");
            check(tx.firstFailure() != null
                && HostCoreAgent.Mc264ClassTransformer.PATCH_SET_TERRAIN.equals(tx.firstFailure().patchSet())
                && cls.equals(tx.firstFailure().className())
                && !tx.firstFailure().required(),
                "firstFailure names Mc264TerrainHooks and class");
            check(tx.hasPatchSetFailure(HostCoreAgent.Mc264ClassTransformer.PATCH_SET_TERRAIN),
                "hasPatchSetFailure(Terrain)");
            check(!tx.hasPatchSetFailure(HostCoreAgent.Mc264ClassTransformer.PATCH_SET_CORE),
                "!hasPatchSetFailure(Core)");
            check(tx.failedPatchSets().equals(Set.of(HostCoreAgent.Mc264ClassTransformer.PATCH_SET_TERRAIN)),
                "failedPatchSets contains only Terrain");
            check(tx.patchedRequiredClasses().contains(cls), "Core still marked patched for " + cls);
            String err = errBuf.toString(StandardCharsets.UTF_8);
            check(err.contains("[Marrow ERROR] MC264_TRANSFORM_ERROR: [Mc264TerrainHooks] Failed transforming " + cls),
                "stderr names patch set and class: " + err);
            ResourceOnlyLoader loader = new ResourceOnlyLoader(Set.of(cls + ".class"));
            tx.verifyHooksHealthy(loader, null);
            check(loader.loadAttempts == 0, "verifyHooksHealthy did not load classes");
        }

        // 2. Required Core failure still lets later patch sets run on original bytes, and fails closed in strict mode.
        {
            String cls = "fake/mc/Minecraft";
            HostDiagRing diag = new HostDiagRing(64, 5_000L);
            List<HostCoreAgent.Mc264ClassTransformer.PatchSet> sets = List.of(
                new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    HostCoreAgent.Mc264ClassTransformer.PATCH_SET_CORE, true, Set.of(cls),
                    (n, b, r) -> { throw new IllegalArgumentException("Required hook did not match " + n + ".tick()V"); }),
                new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    HostCoreAgent.Mc264ClassTransformer.PATCH_SET_RENDER_ACCEL, false, Set.of(cls),
                    (n, b, r) -> appendMarkerByte(b, (byte) 9))
            );
            HostCoreAgent.Mc264ClassTransformer tx =
                new HostCoreAgent.Mc264ClassTransformer(false, true, diag, sets, 16);
            java.io.ByteArrayOutputStream errBuf = new java.io.ByteArrayOutputStream();
            byte[] out;
            System.setErr(new java.io.PrintStream(errBuf, true, StandardCharsets.UTF_8));
            try {
                out = tx.transform(null, cls, null, null, new byte[] { 7 });
            } finally {
                System.setErr(origErr);
            }
            check(java.util.Arrays.equals(new byte[] { 7, 9 }, out),
                "later patch set ran against original bytes after Core threw");
            check(!tx.patchedRequiredClasses().contains(cls), "failed Core class not marked patched");
            check(tx.requiredFailureCount() == 1L && tx.firstRequiredFailure() != null, "required failure recorded");
            ResourceOnlyLoader loader = new ResourceOnlyLoader(Set.of(cls + ".class"));
            String thrownMsg = null;
            try {
                tx.verifyHooksHealthy(loader, null);
            } catch (IllegalStateException expected) {
                thrownMsg = expected.getMessage();
            }
            check(thrownMsg != null
                && thrownMsg.contains("[Mc264Hooks]")
                && thrownMsg.contains(cls)
                && thrownMsg.contains("Required hook did not match")
                && thrownMsg.contains("-Dmarrow.hooks.strict=false"),
                "strict verifyHooksHealthy aborts with patch set, class, hook, and flag: " + thrownMsg);
        }

        // 3. Stderr echoes every distinct (patchSet, className) failure, deduplicates repeats, and enforces cap.
        {
            Set<String> targets = Set.of("fake/mc/A", "fake/mc/B", "fake/mc/C", "fake/mc/D");
            HostDiagRing diag = new HostDiagRing(64, 0L);
            List<HostCoreAgent.Mc264ClassTransformer.PatchSet> sets = List.of(
                new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    "Core", true, targets,
                    (n, b, r) -> { throw new IllegalArgumentException("bad core " + n); }),
                new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    "Terrain", false, Set.of("fake/mc/A"),
                    (n, b, r) -> { throw new IllegalStateException("bad terrain " + n); })
            );
            HostCoreAgent.Mc264ClassTransformer tx =
                new HostCoreAgent.Mc264ClassTransformer(false, true, diag, sets, 3);
            java.io.ByteArrayOutputStream errBuf = new java.io.ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(errBuf, true, StandardCharsets.UTF_8));
            try {
                // Distinct 1: (Core, A), Distinct 2: (Terrain, A)
                tx.transform(null, "fake/mc/A", null, null, new byte[] { 1 });
                // Repeat (Core, A) and (Terrain, A) even with dedupeWindowMs=0 -> must NOT re-echo.
                tx.transform(null, "fake/mc/A", null, null, new byte[] { 1 });
                // Distinct 3: (Core, B) -> echoed (hits cap 3).
                tx.transform(null, "fake/mc/B", null, null, new byte[] { 1 });
                // Distinct 4: (Core, C) -> suppressed + 1 cap notice.
                tx.transform(null, "fake/mc/C", null, null, new byte[] { 1 });
                // Distinct 5: (Core, D) -> suppressed, no second cap notice.
                tx.transform(null, "fake/mc/D", null, null, new byte[] { 1 });
            } finally {
                System.setErr(origErr);
            }
            String err = errBuf.toString(StandardCharsets.UTF_8);
            check(countSubstrings(err, "[Core] Failed transforming fake/mc/A:") == 1,
                "(Core, A) echoed exactly once: " + err);
            check(countSubstrings(err, "[Terrain] Failed transforming fake/mc/A:") == 1,
                "(Terrain, A) echoed despite sharing class and code: " + err);
            check(countSubstrings(err, "[Core] Failed transforming fake/mc/B:") == 1,
                "(Core, B) echoed despite sharing code: " + err);
            check(countSubstrings(err, "[Core] Failed transforming fake/mc/C:") == 0,
                "(Core, C) suppressed past stderr cap: " + err);
            check(countSubstrings(err, "[Core] Failed transforming fake/mc/D:") == 0,
                "(Core, D) suppressed past stderr cap: " + err);
            check(countSubstrings(err, "Suppressing further MC264_TRANSFORM_ERROR stderr lines after 3") == 1,
                "cap notice echoed exactly once: " + err);
            check(countSubstrings(err, "[Marrow ERROR] MC264_TRANSFORM_ERROR:") == 4,
                "total stderr lines bounded to 3 + 1 notice: " + err);
            check(tx.failureCount() == 7L, "all 7 failure attempts counted, got " + tx.failureCount());
            check(tx.failures().size() == 5, "all 5 distinct failures retained");
            check(diag.snapshot().stream().anyMatch(e -> e.message().contains("fake/mc/D")),
                "suppressed stderr failure is still recorded in HostDiagRing");
        }

        // 4. Optional failures beyond MAX_RECORDED_FAILURES cannot crowd out requiredFailures().
        {
            int cap = HostCoreAgent.Mc264ClassTransformer.MAX_RECORDED_FAILURES;
            Set<String> optTargets = new java.util.LinkedHashSet<>();
            for (int i = 0; i < cap + 5; i++) {
                optTargets.add("fake/opt/C" + i);
            }
            String reqCls = "fake/req/Critical";
            HostDiagRing diag = new HostDiagRing(32, 5_000L);
            List<HostCoreAgent.Mc264ClassTransformer.PatchSet> sets = List.of(
                new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    "Opt", false, optTargets, (n, b, r) -> { throw new IllegalStateException("opt fail"); }),
                new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    "Core", true, Set.of(reqCls), (n, b, r) -> { throw new IllegalArgumentException("req fail"); })
            );
            HostCoreAgent.Mc264ClassTransformer tx =
                new HostCoreAgent.Mc264ClassTransformer(false, true, diag, sets, 0);
            java.io.ByteArrayOutputStream errBuf = new java.io.ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(errBuf, true, StandardCharsets.UTF_8));
            try {
                for (String c : optTargets) {
                    tx.transform(null, c, null, null, new byte[] { 1 });
                }
                tx.transform(null, reqCls, null, null, new byte[] { 1 });
            } finally {
                System.setErr(origErr);
            }
            check(tx.failures().size() == cap, "failures() bounded at MAX_RECORDED_FAILURES");
            check(tx.requiredFailures().size() == 1 && reqCls.equals(tx.requiredFailures().get(0).className()),
                "requiredFailures() not crowded out by optional failures");
        }

        // 5. Missing target classes, lazy-loaded classes, optional missing warnings, and unpatched loaded classes.
        {
            String lazyCls = "fake/mc/LazyScreen";
            String missingReq = "fake/mc/RenamedCore";
            String missingOpt = "fake/mc/RenamedOpt";
            String loadedUnpatched = "fake/mc/LoadedEarly";
            String loadedPatched = "fake/mc/LoadedPatched";
            String loadedFailed = "fake/mc/LoadedFailed";

            // 5a. Lazy-loaded required class + missing optional class -> passes strict with 0 class loads, warns once.
            HostDiagRing diagOpt = new HostDiagRing(64, 5_000L);
            HostCoreAgent.Mc264ClassTransformer txOpt = new HostCoreAgent.Mc264ClassTransformer(
                false, true, diagOpt,
                List.of(
                    new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                        "Core", true, Set.of(lazyCls), (n, b, r) -> b),
                    new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                        "Scene", false, Set.of(missingOpt), (n, b, r) -> b)
                ),
                16
            );
            ResourceOnlyLoader lazyLoader = new ResourceOnlyLoader(Set.of(lazyCls + ".class"));
            java.io.ByteArrayOutputStream optErr = new java.io.ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(optErr, true, StandardCharsets.UTF_8));
            try {
                txOpt.verifyHooksHealthy(lazyLoader, fakeLoadedClassesInstrumentation());
                txOpt.verifyHooksHealthy(lazyLoader, fakeLoadedClassesInstrumentation());
            } finally {
                System.setErr(origErr);
            }
            check(lazyLoader.loadAttempts == 0, "lazy-loaded target check did not load any class");
            long optWarns = diagOpt.snapshot().stream()
                .filter(e -> HostCoreAgent.Mc264ClassTransformer.DIAG_MISSING_OPTIONAL_TARGET.equals(e.code()))
                .count();
            check(optWarns == 1L, "missing optional target warned once, got " + optWarns);

            // 5b. Missing required class fails closed in strict mode and names the class.
            HostDiagRing diagMiss = new HostDiagRing(64, 5_000L);
            HostCoreAgent.Mc264ClassTransformer txMiss = new HostCoreAgent.Mc264ClassTransformer(
                false, true, diagMiss,
                List.of(new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    "Core", true, Set.of(lazyCls, missingReq), (n, b, r) -> b)),
                16
            );
            java.io.ByteArrayOutputStream missErr = new java.io.ByteArrayOutputStream();
            String missMsg = null;
            System.setErr(new java.io.PrintStream(missErr, true, StandardCharsets.UTF_8));
            try {
                txMiss.verifyHooksHealthy(lazyLoader, null);
            } catch (IllegalStateException expected) {
                missMsg = expected.getMessage();
            } finally {
                System.setErr(origErr);
            }
            check(missMsg != null && missMsg.contains(missingReq) && !missMsg.contains(lazyCls),
                "missing required target error names only missing class: " + missMsg);
            check(missErr.toString(StandardCharsets.UTF_8).contains("[Marrow ERROR] MC264_MISSING_TARGET:"),
                "MC264_MISSING_TARGET printed to stderr");
            check(lazyLoader.loadAttempts == 0, "missing check did not load any class");

            // 5c. Already-loaded unpatched class (same loader vs other loader vs patched vs failed).
            ResourceOnlyLoader gameLoader = new ResourceOnlyLoader(Set.of(
                loadedUnpatched + ".class", loadedPatched + ".class", loadedFailed + ".class", lazyCls + ".class"));
            ResourceOnlyLoader otherLoader = new ResourceOnlyLoader(Set.of(loadedUnpatched + ".class"));
            Class<?> cEarly = gameLoader.defineSynthetic(loadedUnpatched.replace('/', '.'), buildEmptyClass(loadedUnpatched));
            Class<?> cPatched = gameLoader.defineSynthetic(loadedPatched.replace('/', '.'), buildEmptyClass(loadedPatched));
            Class<?> cFailed = gameLoader.defineSynthetic(loadedFailed.replace('/', '.'), buildEmptyClass(loadedFailed));
            Class<?> cOther = otherLoader.defineSynthetic(loadedUnpatched.replace('/', '.'), buildEmptyClass(loadedUnpatched));

            HostDiagRing diagUnp = new HostDiagRing(64, 5_000L);
            HostCoreAgent.Mc264ClassTransformer txUnp = new HostCoreAgent.Mc264ClassTransformer(
                false, true, diagUnp,
                List.of(new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    "Core", true, Set.of(loadedUnpatched, loadedPatched, loadedFailed, lazyCls),
                    (n, b, r) -> {
                        if (loadedFailed.equals(n)) {
                            throw new IllegalArgumentException("hook mismatch");
                        }
                        return appendMarkerByte(b, (byte) 1);
                    })),
                16
            );
            // Other loader's copy must NOT flag gameLoader.
            check(txUnp.findUnpatchedLoadedRequiredTargets(gameLoader, fakeLoadedClassesInstrumentation(cOther)).isEmpty(),
                "class loaded in unrelated ClassLoader is ignored");
            java.io.ByteArrayOutputStream unpErr = new java.io.ByteArrayOutputStream();
            String unpMsg = null;
            System.setErr(new java.io.PrintStream(unpErr, true, StandardCharsets.UTF_8));
            try {
                txUnp.transform(gameLoader, loadedPatched, null, null, new byte[] { 0 });
                txUnp.transform(gameLoader, loadedFailed, null, null, new byte[] { 0 });
                List<String> unp = txUnp.findUnpatchedLoadedRequiredTargets(
                    gameLoader, fakeLoadedClassesInstrumentation(cEarly, cPatched, cFailed, cOther));
                check(unp.equals(List.of(loadedUnpatched)),
                    "only unpatched non-failed class from gameLoader reported, got " + unp);
                txUnp.verifyHooksHealthy(gameLoader, fakeLoadedClassesInstrumentation(cEarly, cPatched, cFailed, cOther));
            } catch (IllegalStateException expected) {
                unpMsg = expected.getMessage();
            } finally {
                System.setErr(origErr);
            }
            check(unpMsg != null && unpMsg.contains(loadedUnpatched) && unpMsg.contains(loadedFailed)
                && !unpMsg.contains(loadedPatched) && !unpMsg.contains(lazyCls),
                "strict message reports failed and unpatched classes only: " + unpMsg);
            String unpErrText = unpErr.toString(StandardCharsets.UTF_8);
            check(unpErrText.contains("[Marrow ERROR] MC264_UNPATCHED_TARGET:")
                && !unpErrText.contains("loaded without being patched: " + loadedFailed),
                "MC264_UNPATCHED_TARGET does not double-report failed class: " + unpErrText);

            // 5d. strict=false still logs each problem once across repeated checkpoints without throwing.
            HostDiagRing diagLoose = new HostDiagRing(64, 0L);
            HostCoreAgent.Mc264ClassTransformer txLoose = new HostCoreAgent.Mc264ClassTransformer(
                false, false, diagLoose,
                List.of(new HostCoreAgent.Mc264ClassTransformer.PatchSet(
                    "Core", true, Set.of(loadedUnpatched, loadedFailed, missingReq),
                    (n, b, r) -> { throw new IllegalArgumentException("loose mismatch"); })),
                16
            );
            java.io.ByteArrayOutputStream looseErr = new java.io.ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(looseErr, true, StandardCharsets.UTF_8));
            try {
                txLoose.transform(gameLoader, loadedFailed, null, null, new byte[] { 0 });
                txLoose.verifyHooksHealthy(gameLoader, fakeLoadedClassesInstrumentation(cEarly));
                txLoose.verifyHooksHealthy(gameLoader, fakeLoadedClassesInstrumentation(cEarly));
            } finally {
                System.setErr(origErr);
            }
            String lt = looseErr.toString(StandardCharsets.UTF_8);
            check(countSubstrings(lt, "[Marrow ERROR] MC264_TRANSFORM_ERROR:") == 1,
                "strict=false still echoes transform error once: " + lt);
            check(countSubstrings(lt, "[Marrow ERROR] MC264_MISSING_TARGET:") == 1,
                "strict=false still echoes missing target once: " + lt);
            check(countSubstrings(lt, "[Marrow ERROR] MC264_UNPATCHED_TARGET:") == 1,
                "strict=false still echoes unpatched target once: " + lt);
        }

        // 6. Mc264Hooks.patchPackRepositoryInit fails loudly on truncated/mismatched bytes and stays idempotent.
        {
            ClassHierarchyResolver offline = ClassFileHooker.offlineResolver(null);
            boolean truncThrew = false;
            try {
                Mc264Hooks.patchPackRepositoryInit(new byte[8], Mc264Hooks.DESC_PACK_REPO_INIT, HostAbi.MC_26_4_1, offline);
            } catch (IllegalArgumentException expected) {
                truncThrew = true;
            }
            check(truncThrew, "patchPackRepositoryInit rejects truncated classfile");

            byte[] wrongCtor = buildEmptyClass(Mc264Hooks.CLS_PACK_REPOSITORY);
            boolean mismatchThrew = false;
            try {
                Mc264Hooks.patchPackRepositoryInit(wrongCtor, Mc264Hooks.DESC_PACK_REPO_INIT, HostAbi.MC_26_4_1, offline);
            } catch (IllegalArgumentException expected) {
                mismatchThrew = expected.getMessage().contains("Required hook did not match");
            }
            check(mismatchThrew, "patchPackRepositoryInit throws when required <init> is missing");

            byte[] goodCtor = ClassFile.of().build(ClassDesc.ofInternalName(Mc264Hooks.CLS_PACK_REPOSITORY), cb -> {
                cb.withFlags(ClassFile.ACC_PUBLIC);
                cb.withMethodBody(
                    ConstantDescs.INIT_NAME,
                    MethodTypeDesc.ofDescriptor(Mc264Hooks.DESC_PACK_REPO_INIT),
                    ClassFile.ACC_PUBLIC,
                    code -> {
                        code.aload(0);
                        code.invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void);
                        code.return_();
                    }
                );
            });
            byte[] patched = Mc264Hooks.patchPackRepositoryInit(
                goodCtor, Mc264Hooks.DESC_PACK_REPO_INIT, HostAbi.MC_26_4_1, offline);
            check(patched != null && classInvokes(patched, Mc264Hooks.BRIDGE, "wrapPackSources"),
                "patchPackRepositoryInit patches matching <init>");
            check(Mc264Hooks.patchPackRepositoryInit(
                patched, Mc264Hooks.DESC_PACK_REPO_INIT, HostAbi.MC_26_4_1, offline) == null,
                "patchPackRepositoryInit remains idempotent on already-patched class");
        }
    }

    private static void testMc264ClassTransformerRealJar(Path jarPath) throws Exception {
        if (jarPath == null) {
            return;
        }
        java.io.PrintStream origErr = System.err;
        int[] findClassCalls = { 0 };
        try (java.net.URLClassLoader jarLoader = new java.net.URLClassLoader(
                 new java.net.URL[] { jarPath.toUri().toURL() }, null) {
                 @Override
                 protected Class<?> findClass(String name) throws ClassNotFoundException {
                     findClassCalls[0]++;
                     return super.findClass(name);
                 }
             };
             JarFile jar = new JarFile(jarPath.toFile())) {
            ClassHierarchyResolver resolver = ClassFileHooker.offlineResolver(ClassFileHooker.resolverForJar(jar));

            // 1. All client required + optional target classes exist in real 26.4.1 client.jar without loading any class.
            HostDiagRing cliDiag = new HostDiagRing(128, 5_000L);
            HostCoreAgent.Mc264ClassTransformer cliTx =
                new HostCoreAgent.Mc264ClassTransformer(false, true, true, true, cliDiag);
            cliTx.verifyHooksHealthy(jarLoader, null);
            check(findClassCalls[0] == 0, "real 26.4.1 client verifyHooksHealthy loaded 0 classes");
            check(cliDiag.snapshot().stream().noneMatch(e ->
                    HostCoreAgent.Mc264ClassTransformer.DIAG_MISSING_TARGET.equals(e.code())
                        || HostCoreAgent.Mc264ClassTransformer.DIAG_MISSING_OPTIONAL_TARGET.equals(e.code())),
                "real 26.4.1 client has 0 missing required or optional target classes");

            // 2. Dedicated-server transformer passes when all client-only resources are absent.
            ClassLoader serverOnlyLoader = new ClassLoader(null) {
                @Override
                protected java.net.URL findResource(String name) {
                    if (name.startsWith("net/minecraft/client/")
                        || name.startsWith("com/mojang/blaze3d/")
                        || name.startsWith("com/mojang/renderpearl/")) {
                        return null;
                    }
                    return jarLoader.getResource(name);
                }
            };
            HostDiagRing srvDiag = new HostDiagRing(128, 5_000L);
            HostCoreAgent.Mc264ClassTransformer srvTx =
                new HostCoreAgent.Mc264ClassTransformer(true, false, false, true, srvDiag);
            srvTx.verifyHooksHealthy(serverOnlyLoader, null);
            check(srvTx.findMissingRequiredTargets(serverOnlyLoader).isEmpty(),
                "dedicated-server transformer ignores client-only classes");
            check(findClassCalls[0] == 0, "real 26.4.1 server verifyHooksHealthy loaded 0 classes");

            // 3. Hiding LevelRenderer.class simulates a renamed/removed class and fails closed on client.
            ClassLoader missingLrLoader = new ClassLoader(null) {
                @Override
                protected java.net.URL findResource(String name) {
                    if ((Mc264Hooks.CLS_LEVEL_RENDERER + ".class").equals(name)) {
                        return null;
                    }
                    return jarLoader.getResource(name);
                }
            };
            HostDiagRing missDiag = new HostDiagRing(128, 5_000L);
            HostCoreAgent.Mc264ClassTransformer missTx =
                new HostCoreAgent.Mc264ClassTransformer(false, true, true, true, missDiag);
            java.io.ByteArrayOutputStream missErr = new java.io.ByteArrayOutputStream();
            String missMsg = null;
            System.setErr(new java.io.PrintStream(missErr, true, StandardCharsets.UTF_8));
            try {
                missTx.verifyHooksHealthy(missingLrLoader, null);
            } catch (IllegalStateException expected) {
                missMsg = expected.getMessage();
            } finally {
                System.setErr(origErr);
            }
            check(missMsg != null && missMsg.contains(Mc264Hooks.CLS_LEVEL_RENDERER),
                "renamed/removed LevelRenderer aborts client startup: " + missMsg);
            check(missErr.toString(StandardCharsets.UTF_8).contains(Mc264Hooks.CLS_LEVEL_RENDERER),
                "renamed/removed LevelRenderer printed to stderr");

            // 4. Real 26.4.1 LevelRenderer: unmodified passes all patch sets cleanly.
            byte[] rawLr;
            try (InputStream in = jar.getInputStream(jar.getJarEntry(Mc264Hooks.CLS_LEVEL_RENDERER + ".class"))) {
                rawLr = in.readAllBytes();
            }
            byte[] fullLr = cliTx.transform(jarLoader, Mc264Hooks.CLS_LEVEL_RENDERER, null, null, rawLr);
            check(fullLr != null && cliTx.failureCount() == 0L,
                "real 26.4.1 LevelRenderer passes full Mc264ClassTransformer with 0 failures");
            Set<String> lrBaseline = new java.util.HashSet<>();
            for (VerifyError e : ClassFileHooker.verify(rawLr, resolver)) {
                lrBaseline.add(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*"));
            }
            List<VerifyError> lrErrs = ClassFileHooker.verify(fullLr, resolver).stream()
                .filter(e -> !lrBaseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
                .toList();
            check(lrErrs.isEmpty(), "real 26.4.1 LevelRenderer full transform verifies cleanly: " + lrErrs);

            // 5. Real 26.4.1 LevelRenderer missing Mc264TerrainHooks anchor keeps Mc264Hooks intact.
            byte[] strippedLr = stripMethod(rawLr, "prepareChunkRendersIndirect", null, resolver);
            HostDiagRing isoDiag = new HostDiagRing(128, 5_000L);
            HostCoreAgent.Mc264ClassTransformer isoTx =
                new HostCoreAgent.Mc264ClassTransformer(false, true, true, true, isoDiag);
            java.io.ByteArrayOutputStream isoErr = new java.io.ByteArrayOutputStream();
            byte[] isoLr;
            System.setErr(new java.io.PrintStream(isoErr, true, StandardCharsets.UTF_8));
            try {
                isoLr = isoTx.transform(jarLoader, Mc264Hooks.CLS_LEVEL_RENDERER, null, null, strippedLr);
            } finally {
                System.setErr(origErr);
            }
            check(isoLr != null, "LevelRenderer still returns patched bytecode when Mc264TerrainHooks throws");
            check(classInvokes(isoLr, Mc264Hooks.ADAPTER, "shouldSuppressBlockOutline"),
                "LevelRenderer keeps Mc264Hooks.shouldSuppressBlockOutline after Mc264TerrainHooks failure");
            check(classInvokes(isoLr, Mc264Hooks.ADAPTER, "onBloodstreamMainPass"),
                "LevelRenderer keeps Mc264Hooks.onBloodstreamMainPass after Mc264TerrainHooks failure");
            check(isoTx.hasPatchSetFailure(HostCoreAgent.Mc264ClassTransformer.PATCH_SET_TERRAIN),
                "Mc264TerrainHooks failure recorded for stripped LevelRenderer");
            check(!isoTx.hasPatchSetFailure(HostCoreAgent.Mc264ClassTransformer.PATCH_SET_CORE),
                "Mc264Hooks succeeded on stripped LevelRenderer");
            check(!isoTx.hasPatchSetFailure(HostCoreAgent.Mc264ClassTransformer.PATCH_SET_RENDER_ACCEL),
                "Mc264RenderAccelHooks succeeded on stripped LevelRenderer");
            check(isoTx.firstRequiredFailure() == null, "no required failure on stripped LevelRenderer");
            check(isoErr.toString(StandardCharsets.UTF_8).contains(
                    "[Marrow ERROR] MC264_TRANSFORM_ERROR: [Mc264TerrainHooks] Failed transforming "
                        + Mc264Hooks.CLS_LEVEL_RENDERER + ":"),
                "stderr prints Mc264TerrainHooks LevelRenderer failure");
            isoTx.verifyHooksHealthy(jarLoader, null);

            // 6. Real 26.4.1 PackRepository missing required <init> records required failure and aborts startup.
            byte[] rawPr;
            try (InputStream in = jar.getInputStream(jar.getJarEntry(Mc264Hooks.CLS_PACK_REPOSITORY + ".class"))) {
                rawPr = in.readAllBytes();
            }
            byte[] strippedPr = stripMethod(rawPr, "<init>", Mc264Hooks.DESC_PACK_REPO_INIT, resolver);
            HostDiagRing prDiag = new HostDiagRing(128, 5_000L);
            HostCoreAgent.Mc264ClassTransformer prTx =
                new HostCoreAgent.Mc264ClassTransformer(true, false, false, true, prDiag);
            java.io.ByteArrayOutputStream prErr = new java.io.ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(prErr, true, StandardCharsets.UTF_8));
            try {
                check(prTx.transform(jarLoader, Mc264Hooks.CLS_PACK_REPOSITORY, null, null, strippedPr) == null,
                    "stripped PackRepository returns null");
            } finally {
                System.setErr(origErr);
            }
            check(prTx.firstRequiredFailure() != null
                && Mc264Hooks.CLS_PACK_REPOSITORY.equals(prTx.firstRequiredFailure().className()),
                "stripped PackRepository records required failure");
            checkThrowsIse(() -> prTx.verifyHooksHealthy(serverOnlyLoader, null),
                "stripped PackRepository fails closed in strict mode");
        }
    }

    private static int testHeadlessSdl3RealJar(Path mcJar) throws Exception {
        Path sdlJarPath = findJarByName("MARROW_LWJGL_SDL_JAR", "lwjgl-sdl", mcJar);
        if (sdlJarPath == null) {
            return 0;
        }
        Path lwjglJarPath = findJarByName("MARROW_LWJGL_JAR", "lwjgl", mcJar);
        HostCoreAgent.CoreClassTransformer tx = new HostCoreAgent.CoreClassTransformer(true, false, new HostDiagRing(64, 0L));
        String[] targets = {
            HostCoreAgent.SDL_VIDEO_INTERNAL_NAME,
            HostCoreAgent.SDL_MOUSE_INTERNAL_NAME,
            HostCoreAgent.SDL_CLIPBOARD_INTERNAL_NAME,
            HostCoreAgent.SDL_MISC_INTERNAL_NAME
        };
        int verified = 0;
        try (JarFile sdlJar = new JarFile(sdlJarPath.toFile());
             JarFile lwjglJar = lwjglJarPath != null ? new JarFile(lwjglJarPath.toFile()) : null) {
            ClassHierarchyResolver resolver = ClassFileHooker.resolverForJar(sdlJar);
            if (lwjglJar != null) {
                resolver = resolver.orElse(ClassFileHooker.resolverForJar(lwjglJar));
            }
            resolver = ClassFileHooker.offlineResolver(resolver);

            // Verify SDL_WINDOW_* constants match the real lwjgl-sdl.jar.
            JarEntry vidEntry = sdlJar.getJarEntry(HostCoreAgent.SDL_VIDEO_INTERNAL_NAME + ".class");
            check(vidEntry != null, "lwjgl-sdl.jar contains SDLVideo");
            byte[] vidRaw;
            try (InputStream in = sdlJar.getInputStream(vidEntry)) {
                vidRaw = in.readAllBytes();
            }
            ClassModel vidModel = ClassFile.of().parse(vidRaw);
            Map<String, Long> realConsts = new HashMap<>();
            for (FieldModel fm : vidModel.fields()) {
                ConstantValueAttribute cv = fm.findAttribute(Attributes.constantValue()).orElse(null);
                if (cv != null && cv.constant().constantValue() instanceof Long lv) {
                    realConsts.put(fm.fieldName().stringValue(), lv);
                }
            }
            check(Long.valueOf(HostCoreAgent.SDL_WINDOW_HIDDEN).equals(realConsts.get("SDL_WINDOW_HIDDEN")),
                "SDL_WINDOW_HIDDEN matches lwjgl-sdl.jar");
            check(Long.valueOf(HostCoreAgent.SDL_WINDOW_BORDERLESS).equals(realConsts.get("SDL_WINDOW_BORDERLESS")),
                "SDL_WINDOW_BORDERLESS matches lwjgl-sdl.jar");
            check(Long.valueOf(HostCoreAgent.SDL_WINDOW_RESIZABLE).equals(realConsts.get("SDL_WINDOW_RESIZABLE")),
                "SDL_WINDOW_RESIZABLE matches lwjgl-sdl.jar");
            check(Long.valueOf(HostCoreAgent.SDL_WINDOW_NOT_FOCUSABLE).equals(realConsts.get("SDL_WINDOW_NOT_FOCUSABLE")),
                "SDL_WINDOW_NOT_FOCUSABLE matches lwjgl-sdl.jar");
            check(Long.valueOf(HostCoreAgent.SDL_WINDOW_FULLSCREEN).equals(realConsts.get("SDL_WINDOW_FULLSCREEN")),
                "SDL_WINDOW_FULLSCREEN matches lwjgl-sdl.jar");
            check(Long.valueOf(HostCoreAgent.SDL_WINDOW_MAXIMIZED).equals(realConsts.get("SDL_WINDOW_MAXIMIZED")),
                "SDL_WINDOW_MAXIMIZED matches lwjgl-sdl.jar");
            check(Long.valueOf(HostCoreAgent.SDL_WINDOW_MOUSE_GRABBED).equals(realConsts.get("SDL_WINDOW_MOUSE_GRABBED")),
                "SDL_WINDOW_MOUSE_GRABBED matches lwjgl-sdl.jar");
            check(Long.valueOf(HostCoreAgent.SDL_WINDOW_KEYBOARD_GRABBED).equals(realConsts.get("SDL_WINDOW_KEYBOARD_GRABBED")),
                "SDL_WINDOW_KEYBOARD_GRABBED matches lwjgl-sdl.jar");
            check(Long.valueOf(HostCoreAgent.SDL_WINDOW_ALWAYS_ON_TOP).equals(realConsts.get("SDL_WINDOW_ALWAYS_ON_TOP")),
                "SDL_WINDOW_ALWAYS_ON_TOP matches lwjgl-sdl.jar");

            for (String internal : targets) {
                JarEntry entry = sdlJar.getJarEntry(internal + ".class");
                check(entry != null, "lwjgl-sdl.jar contains " + internal);
                byte[] raw;
                try (InputStream in = sdlJar.getInputStream(entry)) {
                    raw = in.readAllBytes();
                }
                byte[] patched = tx.transform(null, internal, null, null, raw);
                check(patched != null && patched.length > 0, "patched real " + internal);
                List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
                check(errs.isEmpty(), "ClassFile.verify returned errors for real " + internal + ": " + errs);
                verified++;
            }
        }
        check(tx.isWindowingPatched() && tx.isMousePatched() && tx.headlessPatchFailure() == null, "real SDL3 patch state healthy");
        tx.requireHeadlessWindowingPatched();
        tx.requireHeadlessMousePatched();
        return verified;
    }

    private static int align8(int n) {
        return (n + 7) & ~7;
    }

    private static byte[] buildSingleEntryMsh2(int blockIdx, int stateKey, int channel, short[] boxOrNull) {
        int boxCount = boxOrNull == null ? 0 : 1;
        int poolOff = Msh2ShapeReader.HEADER_BYTES + Msh2ShapeReader.INDEX_ENTRY_BYTES;
        int crcOff = poolOff + boxCount * Msh2ShapeReader.BOX_BYTES;
        ByteBuffer b = ByteBuffer.allocate(crcOff + Msh2ShapeReader.CRC_BYTES).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.putInt(0, Msh2ShapeReader.MAGIC);
        b.putShort(4, (short) Msh2ShapeReader.VERSION);
        b.putShort(6, (short) 0);
        b.putInt(8, 1);
        b.putInt(12, boxCount);
        b.putInt(16, blockIdx);
        b.putShort(20, (short) stateKey);
        b.put(22, (byte) channel);
        b.put(23, (byte) 0);
        b.putInt(24, 0);
        b.putInt(28, boxCount);
        if (boxOrNull != null) {
            for (int i = 0; i < 6; i++) {
                b.putShort(poolOff + i * 2, boxOrNull[i]);
            }
        }
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(b.array(), 0, crcOff);
        b.putInt(crcOff, (int) crc.getValue());
        return b.array();
    }

    private static byte[] buildMcntWithBlocksSoundsTabs(
        String[] blockIds,
        int[] mshpBlockIdxs,
        long[] mshpPacked,
        byte[] msh2Raw,
        String soundId,
        String soundSub,
        float soundRange,
        int soundFlags,
        String tabId,
        String tabTitle,
        int tabIcon,
        int tabSort
    ) {
        java.io.ByteArrayOutputStream pool = new java.io.ByteArrayOutputStream();
        int[] bOff = new int[blockIds.length];
        int[] bLen = new int[blockIds.length];
        for (int i = 0; i < blockIds.length; i++) {
            byte[] raw = blockIds[i].getBytes(StandardCharsets.UTF_8);
            bOff[i] = pool.size();
            bLen[i] = raw.length;
            pool.writeBytes(raw);
        }
        int sIdOff = 0, sIdLen = 0, sSubOff = 0, sSubLen = 0;
        if (soundId != null) {
            byte[] raw = soundId.getBytes(StandardCharsets.UTF_8);
            sIdOff = pool.size();
            sIdLen = raw.length;
            pool.writeBytes(raw);
            if (soundSub != null && !soundSub.isEmpty()) {
                byte[] sr = soundSub.getBytes(StandardCharsets.UTF_8);
                sSubOff = pool.size();
                sSubLen = sr.length;
                pool.writeBytes(sr);
            }
        }
        int tIdOff = 0, tIdLen = 0, tTitleOff = 0, tTitleLen = 0;
        if (tabId != null) {
            byte[] raw = tabId.getBytes(StandardCharsets.UTF_8);
            tIdOff = pool.size();
            tIdLen = raw.length;
            pool.writeBytes(raw);
            if (tabTitle != null && !tabTitle.isEmpty()) {
                byte[] tr = tabTitle.getBytes(StandardCharsets.UTF_8);
                tTitleOff = pool.size();
                tTitleLen = tr.length;
                pool.writeBytes(tr);
            }
        }
        byte[] poolBytes = pool.toByteArray();
        int cur = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int blkOff = cur;
        cur = align8(cur + blockIds.length * McntDefs.STRIDE_BLOCK);
        int sndCnt = soundId != null ? 1 : 0;
        int sndOff = cur;
        cur = align8(cur + sndCnt * McntDefs.STRIDE_SOUND);
        int tabCnt = tabId != null ? 1 : 0;
        int tabOff = cur;
        cur = align8(cur + tabCnt * McntDefs.STRIDE_CREATIVE_TAB);
        int poolOff = cur;
        cur = align8(cur + poolBytes.length);
        int flags = 0;
        int mshpOff = 0;
        if (mshpBlockIdxs != null) {
            flags |= Msh2ShapeReader.MCNT_FLAG_BLOCK_SHAPES;
            mshpOff = cur;
            cur = align8(cur + Msh2ShapeReader.MSHP_HEADER_BYTES + mshpBlockIdxs.length * Msh2ShapeReader.MSHP_ENTRY_BYTES);
        }
        int msh2Off = 0;
        if (msh2Raw != null) {
            flags |= Msh2ShapeReader.MCNT_FLAG_BLOCK_SHAPES_V2;
            msh2Off = cur;
            cur = align8(cur + msh2Raw.length);
        }
        int total = cur;
        ByteBuffer mb = ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        mb.putInt(0, ItemDef88.MCNT_MAGIC);
        mb.putInt(4, ItemDef88.MCNT_VERSION);
        mb.putInt(8, flags);
        mb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        mb.putLong(16, total);
        mb.putInt(24, poolOff);
        mb.putInt(28, poolBytes.length);

        int dBlk = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_BLOCK * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        mb.putInt(dBlk, blockIds.length > 0 ? blkOff : 0);
        mb.putInt(dBlk + 4, blockIds.length);
        mb.putInt(dBlk + 8, McntDefs.STRIDE_BLOCK);
        mb.putInt(dBlk + 12, mshpOff);

        int dItm = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        mb.putInt(dItm + 8, ItemDef88.STRIDE);
        mb.putInt(dItm + 12, msh2Off);

        int dEnt = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_ENTITY * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        mb.putInt(dEnt + 8, McntDefs.STRIDE_ENTITY);
        int dEff = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_EFFECT * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        mb.putInt(dEff + 8, McntDefs.STRIDE_EFFECT);

        int dSnd = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_SOUND * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        mb.putInt(dSnd, sndCnt > 0 ? sndOff : 0);
        mb.putInt(dSnd + 4, sndCnt);
        mb.putInt(dSnd + 8, McntDefs.STRIDE_SOUND);

        int dTab = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_CREATIVE_TAB * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        mb.putInt(dTab, tabCnt > 0 ? tabOff : 0);
        mb.putInt(dTab + 4, tabCnt);
        mb.putInt(dTab + 8, McntDefs.STRIDE_CREATIVE_TAB);

        for (int i = 0; i < blockIds.length; i++) {
            int at = blkOff + i * McntDefs.STRIDE_BLOCK;
            mb.putLong(at, Xxh64.hash(blockIds[i]));
            mb.putInt(at + 8, bOff[i]);
            mb.putInt(at + 12, bLen[i]);
            mb.putFloat(at + 16, 2.0f);
            mb.putFloat(at + 20, 6.0f);
        }
        if (soundId != null) {
            mb.putLong(sndOff, Xxh64.hash(soundId));
            mb.putInt(sndOff + 8, sIdOff);
            mb.putInt(sndOff + 12, sIdLen);
            mb.putInt(sndOff + 16, sSubOff);
            mb.putInt(sndOff + 20, sSubLen);
            mb.putFloat(sndOff + 24, 0.8f);
            mb.putFloat(sndOff + 28, 1.25f);
            mb.putFloat(sndOff + 32, soundRange);
            mb.putInt(sndOff + 36, soundFlags);
        }
        if (tabId != null) {
            mb.putLong(tabOff, Xxh64.hash(tabId));
            mb.putInt(tabOff + 8, tIdOff);
            mb.putInt(tabOff + 12, tIdLen);
            mb.putInt(tabOff + 16, tTitleOff);
            mb.putInt(tabOff + 20, tTitleLen);
            mb.putInt(tabOff + 24, tabIcon);
            mb.putShort(tabOff + 28, (short) tabSort);
            mb.putShort(tabOff + 30, (short) 3);
        }
        mb.position(poolOff);
        mb.put(poolBytes);
        if (mshpBlockIdxs != null) {
            mb.putInt(mshpOff, Msh2ShapeReader.MSHP_MAGIC);
            mb.putInt(mshpOff + 4, mshpBlockIdxs.length);
            mb.putInt(mshpOff + 8, Msh2ShapeReader.MSHP_ENTRY_BYTES);
            mb.putInt(mshpOff + 12, 0);
            for (int i = 0; i < mshpBlockIdxs.length; i++) {
                int rec = mshpOff + Msh2ShapeReader.MSHP_HEADER_BYTES + i * Msh2ShapeReader.MSHP_ENTRY_BYTES;
                mb.putInt(rec, mshpBlockIdxs[i]);
                mb.putInt(rec + 4, 0);
                mb.putLong(rec + 8, mshpPacked[i]);
            }
        }
        if (msh2Raw != null) {
            mb.position(msh2Off);
            mb.put(msh2Raw);
        }
        return mb.array();
    }

    private static void expectIae(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            checks++;
            return;
        }
        throw new AssertionError("FAIL (expected IllegalArgumentException): " + msg);
    }

    private static void testShapesSoundsTabsAndMultiClot() throws Exception {
        // 1. MSHP single-box (3..13) and empty box (0..0 -> insets 16,16,16) + MSH2 collision override.
        long nodePacked = 0x0000_0303_0303_0303L;
        long emptyPacked = 0x0000_1010_1000_0000L;
        byte[] msh2Override = buildSingleEntryMsh2(
            0, Msh2ShapeReader.STATE_DEFAULT, Msh2ShapeReader.OUTLINE,
            new short[] { 8, 0, 8, 56, 32, 56 });
        byte[] sec0 = buildMcntWithBlocksSoundsTabs(
            new String[] { "moda:node", "moda:ghost" },
            new int[] { 0, 1 },
            new long[] { nodePacked, emptyPacked },
            null,
            "moda:hum", "subtitles.moda.hum", 24.0f, McntDefs.SOUND_FLAG_FIXED_RANGE,
            "moda:main", "itemGroup.moda.main", 0, 40000);
        check(Msh2ShapeReader.parseFromMcnt(sec0) == null, "MSHP-only MCNT returns null from parseFromMcnt");
        Msh2ShapeReader mshpOnly = Msh2ShapeReader.parseMshpFromMcnt(sec0);
        check(mshpOnly != null && mshpOnly.entryCount() == 2 && mshpOnly.boxCount() == 1, "MSHP parsed 2 entries, 1 box");
        double[][] nodeBox = mshpOnly.lookupOutline(0, Msh2ShapeReader.STATE_DEFAULT);
        check(nodeBox != null && nodeBox.length == 1
            && nodeBox[0][0] == 3.0 / 16.0 && nodeBox[0][3] == 13.0 / 16.0, "MSHP node box 3..13 px");
        double[][] ghostBox = mshpOnly.lookupOutline(1, Msh2ShapeReader.STATE_DEFAULT);
        check(ghostBox != null && ghostBox.length == 0, "MSHP empty box decoded as explicit 0-box");
        check(!mshpOnly.hasPerStateShape(0) && mshpOnly.hasAnyShape(1) && !mshpOnly.hasAnyShape(2),
            "MSHP hasAnyShape / hasPerStateShape");

        // MSH2 takes precedence over MSHP on identical (block, STATE_DEFAULT, OUTLINE).
        byte[] both = buildMcntWithBlocksSoundsTabs(
            new String[] { "moda:node", "moda:ghost" },
            new int[] { 0, 1 },
            new long[] { nodePacked, emptyPacked },
            msh2Override,
            null, null, 0.0f, 0,
            null, null, 0, 0);
        Msh2ShapeReader combined = Msh2ShapeReader.parseAllFromMcnt(both);
        double[][] overBox = combined.lookupOutline(0, Msh2ShapeReader.STATE_DEFAULT);
        check(overBox != null && overBox.length == 1 && overBox[0][0] == 8.0 / 64.0 && overBox[0][4] == 0.5,
            "MSH2 overrides MSHP on matching key");
        check(combined.lookupOutline(1, Msh2ShapeReader.STATE_DEFAULT).length == 0,
            "MSHP retained for sibling block without MSH2");

        // Malformed MSHP rejected.
        byte[] badMshpMagic = sec0.clone();
        int mshpOff = Xxh64.le32(badMshpMagic, ItemDef88.MCNT_HEADER_BYTES + 12);
        Xxh64.putLe32(badMshpMagic, mshpOff, 0xDEADBEEF);
        expectIae(() -> Msh2ShapeReader.parseMshpFromMcnt(badMshpMagic), "bad MSHP magic");
        byte[] badMshpStride = sec0.clone();
        Xxh64.putLe32(badMshpStride, mshpOff + 8, 8);
        expectIae(() -> Msh2ShapeReader.parseMshpFromMcnt(badMshpStride), "bad MSHP stride");
        byte[] badMshpUnaligned = sec0.clone();
        Xxh64.putLe32(badMshpUnaligned, ItemDef88.MCNT_HEADER_BYTES + 12, mshpOff + 4);
        expectIae(() -> Msh2ShapeReader.parseMshpFromMcnt(badMshpUnaligned), "unaligned MSHP offset");
        byte[] badMshpUnsorted = sec0.clone();
        Xxh64.putLe32(badMshpUnsorted, mshpOff + Msh2ShapeReader.MSHP_HEADER_BYTES, 1);
        expectIae(() -> Msh2ShapeReader.parseMshpFromMcnt(badMshpUnsorted), "unsorted MSHP block_idx");

        // 2. TBL_SOUND and TBL_CREATIVE_TAB parsing + validation.
        McntDefs.SoundDef[] snds = McntDefs.parseSounds(sec0, 3);
        check(snds.length == 1 && snds[0].defId() == 3 && "moda:hum".equals(snds[0].id())
            && "subtitles.moda.hum".equals(snds[0].subtitle())
            && snds[0].volume() == 0.8f && snds[0].pitch() == 1.25f && snds[0].range() == 24.0f
            && snds[0].isFixedRange(), "parseSounds fixed-range record");
        expectIae(() -> new McntDefs.SoundDef(0, "a:b", 1L, "", Float.NaN, 1.0f, 16.0f, 0), "NaN sound volume");
        expectIae(() -> new McntDefs.SoundDef(0, "a:b", 1L, "", 1.0f, 1.0f, -1.0f, 0), "negative sound range");
        check(!new McntDefs.SoundDef(0, "a:b", 1L, "", 1.0f, 1.0f, 0.0f, McntDefs.SOUND_FLAG_FIXED_RANGE).isFixedRange(),
            "zero range is not fixed-range");
        check(!new McntDefs.SoundDef(0, "a:b", 1L, "", 1.0f, 1.0f, 16.0f, 0).isFixedRange(),
            "variable-range flag clear");

        // TBL_PARTICLE (table 9, stride 40) parsing + validation.
        {
            byte[] pidBytes = "farmersdelight:steam".getBytes(StandardCharsets.UTF_8);
            int recOff = McntDefs.MCNT_HEADER_AND_DIR_BYTES;
            int poolOff = recOff + McntDefs.STRIDE_PARTICLE;
            byte[] pmcnt = new byte[poolOff + pidBytes.length];
            Xxh64.putLe32(pmcnt, 0, McntDefs.MCNT_MAGIC);
            pmcnt[4] = 1; // version 1
            Xxh64.putLe32(pmcnt, 12, 16); // table_count
            Xxh64.putLe32(pmcnt, 16, pmcnt.length); // total (u64 LE, high 32 bits 0)
            Xxh64.putLe32(pmcnt, 24, poolOff);
            Xxh64.putLe32(pmcnt, 28, pidBytes.length);
            int dir = McntDefs.MCNT_HEADER_BYTES + McntDefs.TBL_PARTICLE * McntDefs.MCNT_DIR_ENTRY_BYTES;
            Xxh64.putLe32(pmcnt, dir, recOff);
            Xxh64.putLe32(pmcnt, dir + 4, 1);
            Xxh64.putLe32(pmcnt, dir + 8, McntDefs.STRIDE_PARTICLE);
            long ph = Xxh64.hash("farmersdelight:steam");
            java.nio.ByteBuffer pbb = java.nio.ByteBuffer.wrap(pmcnt).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            pbb.putLong(recOff, ph);
            pbb.putInt(recOff + 8, 0);
            pbb.putInt(recOff + 12, pidBytes.length);
            pbb.putInt(recOff + 16, 0xFFFFFF99);
            pbb.putFloat(recOff + 20, 0.25f);
            pbb.putFloat(recOff + 24, -0.02f);
            pbb.putShort(recOff + 28, (short) 50);
            pbb.putInt(recOff + 32, 0);
            pbb.putInt(recOff + 36, McntDefs.PART_FLAG_OVERRIDE_LIMITER | McntDefs.PART_FLAG_FULLBRIGHT);
            System.arraycopy(pidBytes, 0, pmcnt, poolOff, pidBytes.length);
            McntDefs.ParticleDef[] parts = McntDefs.parseParticles(pmcnt, 4);
            check(parts.length == 1 && parts[0].defId() == 4 && "farmersdelight:steam".equals(parts[0].id())
                && parts[0].idHash() == ph && parts[0].colorRgba() == 0xFFFFFF99
                && parts[0].size() == 0.25f && parts[0].gravity() == -0.02f
                && parts[0].lifetimeTicks() == 50 && parts[0].overrideLimiter(),
                "parseParticles decodes 40-byte TBL_PARTICLE record");
            expectIae(() -> new McntDefs.ParticleDef(0, "a:b", 1L, 0, -0.1f, 0.0f, 10, 0, 0), "negative particle size");
            expectIae(() -> new McntDefs.ParticleDef(0, "a:b", 1L, 0, 0.1f, Float.NaN, 10, 0, 0), "NaN particle gravity");
            expectIae(() -> new McntDefs.ParticleDef(0, "a:b", 1L, 0, 0.1f, 0.0f, 70000, 0, 0), "particle lifetime > u16");
        }

        McntDefs.CreativeTabDef[] tabs = McntDefs.parseCreativeTabs(sec0, 2);
        check(tabs.length == 1 && tabs[0].defId() == 2 && "moda:main".equals(tabs[0].id())
            && "itemGroup.moda.main".equals(tabs[0].title())
            && tabs[0].iconItemId() == 0 && tabs[0].sortOrder() == 40000 && tabs[0].flags() == 3,
            "parseCreativeTabs unsigned sortOrder and fields");

        // 3. Creative tab assignment, sentinels, (namespace, sortOrder, id) sorting & slot allocation.
        McntDefs.CreativeTabDef t0 = new McntDefs.CreativeTabDef(0, "moda:main", 1L, "t0", 0, 0, 0);
        McntDefs.CreativeTabDef t1 = new McntDefs.CreativeTabDef(1, "modb:tools", 2L, "t1", 0, 1, 0);
        Map<Integer, McntDefs.CreativeTabDef> byDef = Map.of(0, t0, 1, t1);
        check(McntDefs.resolveCreativeTab("moda:wrench", 0, byDef) == t0, "tabId 0 matches same-namespace tab 0");
        check(McntDefs.resolveCreativeTab("modc:gear", 0, byDef) == t0, "tabId 0 matches cross-namespace tab 0");
        check(McntDefs.resolveCreativeTab("modc:gear", McntDefs.CREATIVE_TAB_UNASSIGNED, byDef) == null,
            "CREATIVE_TAB_UNASSIGNED goes to default tab");
        check(McntDefs.resolveCreativeTab("modc:icon", McntDefs.CREATIVE_TAB_HIDDEN, byDef) == null,
            "CREATIVE_TAB_HIDDEN resolves to null");
        check(McntDefs.resolveCreativeTab("modc:hammer", 1, byDef) == t1, "explicit tabId 1 matches tab 1");
        check(McntDefs.resolveCreativeTab("moda:misc", 99, byDef) == null, "unknown tabId goes to default tab");
        check(McntDefs.resolveCreativeTab("moda:misc", 0, Map.of()) == null, "empty tab map goes to default tab");

        McntDefs.CreativeTabDef[] unsortedTabs = new McntDefs.CreativeTabDef[] {
            new McntDefs.CreativeTabDef(0, "mekanism:tools", 1L, "", 0, 0, 0),
            new McntDefs.CreativeTabDef(1, "enderio:gear", 2L, "", 0, 2, 0),
            new McntDefs.CreativeTabDef(2, "refinedstorage:general", 3L, "", 0, 0, 0),
            new McntDefs.CreativeTabDef(3, "enderio:main", 4L, "", 0, 0, 0),
            new McntDefs.CreativeTabDef(4, "enderio:blocks", 5L, "", 0, 0, 0),
            new McntDefs.CreativeTabDef(5, "mekanism:mekanism", 6L, "", 0, 0, 0),
            new McntDefs.CreativeTabDef(6, "laserio:laserio", 7L, "", 0, 5, 0),
            new McntDefs.CreativeTabDef(7, "mekanismgenerators:mekanismgenerators", 8L, "", 0, 0, 0),
        };
        java.util.Arrays.sort(unsortedTabs, McntDefs.CREATIVE_TAB_ORDER);
        List<String> sortedIds = java.util.Arrays.stream(unsortedTabs).map(McntDefs.CreativeTabDef::id).toList();
        check(sortedIds.equals(List.of(
            "enderio:blocks",
            "enderio:main",
            "enderio:gear",
            "laserio:laserio",
            "mekanism:mekanism",
            "mekanism:tools",
            "mekanismgenerators:mekanismgenerators",
            "refinedstorage:general"
        )), "CREATIVE_TAB_ORDER groups by (namespace, sortOrder, id): " + sortedIds);

        check(McntDefs.rebaseCreativeTabId(0, 0, 3) == McntDefs.CREATIVE_TAB_UNASSIGNED,
            "rebaseCreativeTabId maps 0-tab pack tabId 0 to unassigned");
        check(McntDefs.rebaseCreativeTabId(1, 2, 3) == 4, "rebaseCreativeTabId shifts valid index");
        check(McntDefs.rebaseCreativeTabId(2, 2, 3) == McntDefs.CREATIVE_TAB_UNASSIGNED,
            "rebaseCreativeTabId maps out-of-range tabId to unassigned");
        check(McntDefs.rebaseCreativeTabId(McntDefs.CREATIVE_TAB_HIDDEN, 2, 3) == McntDefs.CREATIVE_TAB_HIDDEN,
            "rebaseCreativeTabId preserves CREATIVE_TAB_HIDDEN");
        check(McntDefs.rebaseCreativeTabId(McntDefs.CREATIVE_TAB_HIDDEN, 0, 0) == McntDefs.CREATIVE_TAB_HIDDEN,
            "rebaseCreativeTabId preserves CREATIVE_TAB_HIDDEN in 0-tab pack");
        check(McntDefs.rebaseCreativeTabIconId(2, 5, 10) == 12, "rebaseCreativeTabIconId shifts valid index");
        check(McntDefs.rebaseCreativeTabIconId(5, 5, 10) == McntDefs.CREATIVE_TAB_ICON_NONE,
            "rebaseCreativeTabIconId maps out-of-range icon to ICON_NONE");
        check(McntDefs.rebaseCreativeTabIconId(McntDefs.CREATIVE_TAB_ICON_NONE, 5, 10) == McntDefs.CREATIVE_TAB_ICON_NONE,
            "rebaseCreativeTabIconId preserves ICON_NONE");

        Set<Long> occupied = new java.util.HashSet<>();
        for (int c = 0; c <= 6; c++) {
            occupied.add(McntDefs.packCreativeTabSlot(0, c));
            occupied.add(McntDefs.packCreativeTabSlot(1, c));
        }
        occupied.add(McntDefs.packCreativeTabSlot(0, 7)); // simulate pre-occupied TOP:7
        long s1 = McntDefs.allocateCreativeTabSlot(occupied);
        long s2 = McntDefs.allocateCreativeTabSlot(occupied);
        long s3 = McntDefs.allocateCreativeTabSlot(occupied);
        check(s1 == McntDefs.packCreativeTabSlot(1, 7), "first free slot is BOTTOM:7");
        check(s2 == McntDefs.packCreativeTabSlot(0, 8), "second free slot is TOP:8");
        check(s3 == McntDefs.packCreativeTabSlot(1, 8), "third free slot is BOTTOM:8");

        // 4. Multi-.clot HostCoreRuntime loading with 0 items in slot 0 and rebased MSH2 in slot 1.
        byte[] msh2Slot1 = buildSingleEntryMsh2(
            0, Msh2ShapeReader.FACE_EAST, Msh2ShapeReader.OUTLINE,
            new short[] { 32, 16, 16, 64, 48, 48 });
        byte[] sec1 = buildMcntWithBlocksSoundsTabs(
            new String[] { "modb:connector" },
            null, null,
            msh2Slot1,
            "modb:click", "", 16.0f, 0,
            "modb:tab", "itemGroup.modb.tab", 0, 10);
        Path tmp = Files.createTempDirectory("marrow-mc264-multi-");
        HostCoreRuntime rt = new HostCoreRuntime(new FfmNativeBackend(), tmp, HostAbi.MC_26_4_1, true, false, false);
        try {
            int nextBase = rt.loadContentDefs(sec0, 0, true);
            check(nextBase == 0, "0-item clot keeps item nextBase == 0");
            nextBase = rt.loadContentDefs(sec1, nextBase, false);
            check(nextBase == 0, "second 0-item clot keeps item nextBase == 0");
            check(rt.blockDefs().length == 3
                && "moda:node".equals(rt.blockDefs()[0].id())
                && "moda:ghost".equals(rt.blockDefs()[1].id())
                && "modb:connector".equals(rt.blockDefs()[2].id())
                && rt.blockDefs()[2].defId() == 2, "multi-clot preserves slot 0 blocks and appends slot 1");
            check(rt.soundDefs().length == 2
                && "moda:hum".equals(rt.soundDefs()[0].id())
                && "modb:click".equals(rt.soundDefs()[1].id())
                && rt.soundDefs()[1].defId() == 1
                && !rt.soundDefs()[1].isFixedRange(), "multi-clot preserves and appends sounds");
            check(rt.creativeTabDefs().length == 2
                && "moda:main".equals(rt.creativeTabDefs()[0].id())
                && "modb:tab".equals(rt.creativeTabDefs()[1].id())
                && rt.creativeTabDefs()[1].defId() == 1, "multi-clot preserves and appends creative tabs");
            Msh2ShapeReader sr = rt.shapeReader();
            check(sr.lookupOutline(0, Msh2ShapeReader.STATE_DEFAULT) != null
                && sr.lookupOutline(0, Msh2ShapeReader.STATE_DEFAULT)[0][0] == 3.0 / 16.0,
                "multi-clot keeps slot 0 block 0 MSHP shape");
            check(sr.lookupOutline(1, Msh2ShapeReader.STATE_DEFAULT) != null
                && sr.lookupOutline(1, Msh2ShapeReader.STATE_DEFAULT).length == 0,
                "multi-clot keeps slot 0 block 1 empty MSHP shape");
            check(sr.hasPerStateShape(2), "multi-clot rebases slot 1 per-state MSH2 to defId 2");
            check(sr.lookupExact(2, Msh2ShapeReader.FACE_EAST, Msh2ShapeReader.OUTLINE) != null
                && sr.lookupExact(2, Msh2ShapeReader.FACE_EAST, Msh2ShapeReader.OUTLINE)[0][0] == 0.5,
                "multi-clot rebased FACE_EAST shape matches");
            check(sr.lookupExact(2, Msh2ShapeReader.FACE_WEST, Msh2ShapeReader.OUTLINE) == null,
                "lookupExact does not fall back");
            int[] keys = sr.stateKeysForBlock(2);
            check(keys.length == 1 && keys[0] == Msh2ShapeReader.FACE_EAST, "stateKeysForBlock returns [FACE_EAST]");

            // Replace resets prior tables and shapes cleanly.
            byte[] emptySec = buildMcntWithBlocksSoundsTabs(
                new String[0], null, null, null, null, null, 0.0f, 0, null, null, 0, 0);
            rt.loadContentDefs(emptySec, 0);
            check(rt.blockDefs().length == 0 && rt.soundDefs().length == 0
                && rt.creativeTabDefs().length == 0 && rt.shapeReader().entryCount() == 0,
                "loadContentDefs(..., 0) resets blocks, sounds, tabs, and shapes");
        } finally {
            rt.shutdown();
            Files.walk(tmp).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
            });
        }
        expectIae(() -> Msh2ShapeReader.merge(mshpOnly, mshpOnly, -1), "negative merge offset");
        Msh2ShapeReader hi = Msh2ShapeReader.parse(buildSingleEntryMsh2(0xFFFFFFFF, 0, 0, null));
        expectIae(() -> Msh2ShapeReader.merge(Msh2ShapeReader.empty(), hi, 1), "merge block_idx overflow");
    }
    private static byte[] buildMcntWithItemsAndTabs(
        String[] itemIds,
        int[] itemTabIds,
        String[] tabIds,
        int[] tabIconIds
    ) {
        java.io.ByteArrayOutputStream pool = new java.io.ByteArrayOutputStream();
        int[] iOff = new int[itemIds.length];
        int[] iLen = new int[itemIds.length];
        for (int i = 0; i < itemIds.length; i++) {
            byte[] raw = itemIds[i].getBytes(StandardCharsets.UTF_8);
            iOff[i] = pool.size();
            iLen[i] = raw.length;
            pool.writeBytes(raw);
        }
        int[] tOff = new int[tabIds.length];
        int[] tLen = new int[tabIds.length];
        for (int i = 0; i < tabIds.length; i++) {
            byte[] raw = tabIds[i].getBytes(StandardCharsets.UTF_8);
            tOff[i] = pool.size();
            tLen[i] = raw.length;
            pool.writeBytes(raw);
        }
        byte[] poolBytes = pool.toByteArray();
        int cur = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itemOff = cur;
        cur = align8(cur + itemIds.length * ItemDef88.STRIDE);
        int tabOff = cur;
        cur = align8(cur + tabIds.length * McntDefs.STRIDE_CREATIVE_TAB);
        int poolOff = cur;
        cur = align8(cur + poolBytes.length);
        ByteBuffer mb = ByteBuffer.allocate(cur).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        mb.putInt(0, ItemDef88.MCNT_MAGIC);
        mb.putInt(4, ItemDef88.MCNT_VERSION);
        mb.putInt(8, 0);
        mb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        mb.putLong(16, cur);
        mb.putInt(24, poolOff);
        mb.putInt(28, poolBytes.length);
        int dItem = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        mb.putInt(dItem, itemIds.length > 0 ? itemOff : 0);
        mb.putInt(dItem + 4, itemIds.length);
        mb.putInt(dItem + 8, ItemDef88.STRIDE);
        int dTab = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_CREATIVE_TAB * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        mb.putInt(dTab, tabIds.length > 0 ? tabOff : 0);
        mb.putInt(dTab + 4, tabIds.length);
        mb.putInt(dTab + 8, McntDefs.STRIDE_CREATIVE_TAB);
        for (int i = 0; i < itemIds.length; i++) {
            int at = itemOff + i * ItemDef88.STRIDE;
            mb.putLong(at + ItemDef88.OFF_ID_HASH, Xxh64.hash(itemIds[i]));
            mb.putInt(at + ItemDef88.OFF_NAME_OFF, iOff[i]);
            mb.putInt(at + ItemDef88.OFF_NAME_LEN, iLen[i]);
            mb.putShort(at + ItemDef88.OFF_MAX_STACK, (short) 64);
            mb.putInt(at + ItemDef88.OFF_TAB_ID, itemTabIds[i]);
        }
        for (int i = 0; i < tabIds.length; i++) {
            int at = tabOff + i * McntDefs.STRIDE_CREATIVE_TAB;
            mb.putLong(at, Xxh64.hash(tabIds[i]));
            mb.putInt(at + 8, tOff[i]);
            mb.putInt(at + 12, tLen[i]);
            mb.putInt(at + 24, tabIconIds[i]);
            mb.putShort(at + 28, (short) i);
        }
        System.arraycopy(poolBytes, 0, mb.array(), poolOff, poolBytes.length);
        return mb.array();
    }

    private static void testCreativeTabPageLayoutAndMultiClotRebase() throws Exception {
        // 1. Page counts and clamping.
        check(CreativeTabPageLayout.pageCount(0) == 1, "0 mod tabs -> 1 page");
        check(CreativeTabPageLayout.pageCount(-3) == 1, "negative mod tabs -> 1 page");
        check(CreativeTabPageLayout.pageCount(1) == 2, "1 mod tab -> 2 pages");
        check(CreativeTabPageLayout.pageCount(9) == 2, "9 mod tabs -> 2 pages");
        check(CreativeTabPageLayout.pageCount(10) == 2, "10 mod tabs -> 2 pages");
        check(CreativeTabPageLayout.pageCount(11) == 3, "11 mod tabs -> 3 pages");
        check(CreativeTabPageLayout.pageCount(20) == 3, "20 mod tabs -> 3 pages");
        check(CreativeTabPageLayout.pageCount(21) == 4, "21 mod tabs -> 4 pages");
        check(CreativeTabPageLayout.clampPage(-1, 2) == 0, "clampPage lower bound");
        check(CreativeTabPageLayout.clampPage(5, 2) == 1, "clampPage upper bound");
        check(CreativeTabPageLayout.clampPage(0, 1) == 0, "clampPage single page");
        check("1 / 2".equals(CreativeTabPageLayout.pageLabel(0, 2)), "pageLabel 1 / 2");
        check("2 / 2".equals(CreativeTabPageLayout.pageLabel(1, 2)), "pageLabel 2 / 2");
        expectIae(() -> CreativeTabPageLayout.modTabPage(-1), "negative modTabPage");
        expectIae(() -> CreativeTabPageLayout.modTabRow(-1), "negative modTabRow");
        expectIae(() -> CreativeTabPageLayout.modTabColumn(-1), "negative modTabColumn");

        // 2. Button geometry strictly inside [leftPos, leftPos + imageWidth], 2 px above tabBarTop.
        int top240 = (240 - 136) / 2; // 52
        int top360 = (360 - 136) / 2; // 112
        int top180 = (180 - 136) / 2; // 22
        check(CreativeTabPageLayout.buttonY(top240) == 2, "buttonY at height=240 is 2");
        check(CreativeTabPageLayout.buttonY(top240) + CreativeTabPageLayout.BUTTON_SIZE + 2 == top240 - 28,
            "2 px gap above tabBarTop at height=240");
        check(CreativeTabPageLayout.buttonY(top360) == 62, "buttonY at height=360 is 62");
        check(CreativeTabPageLayout.buttonY(top180) == 2, "buttonY clamps to 2 on short viewport");
        int leftPos = 100;
        int imageWidth = 195;
        check(CreativeTabPageLayout.prevButtonX(leftPos) == 100, "prevButtonX flush left");
        check(CreativeTabPageLayout.nextButtonX(leftPos, imageWidth) == 275, "nextButtonX flush right");
        check(CreativeTabPageLayout.nextButtonX(leftPos, imageWidth) + CreativeTabPageLayout.BUTTON_SIZE == leftPos + imageWidth,
            "nextButton stays inside imageWidth");
        check(CreativeTabPageLayout.labelCenterX(leftPos, imageWidth) == 197, "labelCenterX centered");
        check(CreativeTabPageLayout.containsPoint(100, 62, 20, 20, 100.0, 62.0), "containsPoint top-left inclusive");
        check(!CreativeTabPageLayout.containsPoint(100, 62, 20, 20, 120.0, 62.0), "containsPoint right exclusive");
        check(!CreativeTabPageLayout.containsPoint(100, 62, 20, 20, 100.0, 82.0), "containsPoint bottom exclusive");

        // 3. Partitioning: 10 vanilla + 4 pinned + {0, 9, 10, 11} mod tabs.
        record FakeTab(String id, boolean pinned, boolean vanilla, int regId) {}
        List<FakeTab> base = new ArrayList<>();
        List<FakeTab> pinned = List.of(
            new FakeTab("minecraft:hotbar", true, true, 5),
            new FakeTab("minecraft:search", true, true, 6),
            new FakeTab("minecraft:op_blocks", true, true, 12),
            new FakeTab("minecraft:inventory", true, true, 13)
        );
        for (int i = 0; i < 5; i++) {
            base.add(new FakeTab("minecraft:top_" + i, false, true, i));
        }
        base.add(pinned.get(0));
        base.add(pinned.get(1));
        for (int i = 0; i < 5; i++) {
            base.add(new FakeTab("minecraft:bot_" + i, false, true, 7 + i));
        }
        base.add(pinned.get(2));
        base.add(pinned.get(3));

        for (int modCount : new int[] { 0, 9, 10, 11 }) {
            List<FakeTab> all = new ArrayList<>(base);
            List<FakeTab> mods = new ArrayList<>();
            for (int i = 0; i < modCount; i++) {
                mods.add(new FakeTab("mod:tab_" + i, false, false, 100 + i));
            }
            // Insert reversed to verify modOrder restores deterministic registration order.
            for (int i = modCount - 1; i >= 0; i--) {
                all.add(mods.get(i));
            }
            CreativeTabPageLayout.Plan<FakeTab> plan = CreativeTabPageLayout.partition(
                all, FakeTab::pinned, FakeTab::vanilla, java.util.Comparator.comparingInt(FakeTab::regId));
            int wantPages = modCount == 0 ? 1 : (modCount <= 10 ? 2 : 3);
            check(plan.pageCount() == wantPages, "plan pageCount for " + modCount + " mod tabs");
            check(plan.visibleForPage(0).equals(base), "page 0 keeps exact vanilla + pinned order for " + modCount);
            for (FakeTab p : pinned) {
                check(plan.pageOf(p) == -1 && plan.modSlot(p) == null, "pinned tab unpaged: " + p.id());
            }
            for (FakeTab v : base) {
                if (!v.pinned()) {
                    check(plan.pageOf(v) == 0 && plan.modSlot(v) == null, "vanilla tab on page 0: " + v.id());
                }
            }
            for (int pg = 1; pg < wantPages; pg++) {
                List<FakeTab> vis = plan.visibleForPage(pg);
                int start = (pg - 1) * 10;
                int end = Math.min(modCount, start + 10);
                check(vis.size() == (end - start) + pinned.size(),
                    "page " + pg + " visible count for " + modCount);
                check(vis.subList(0, end - start).equals(mods.subList(start, end)),
                    "page " + pg + " mod tab order for " + modCount);
                check(vis.subList(end - start, vis.size()).equals(pinned),
                    "page " + pg + " contains all pinned tabs for " + modCount);
            }
            for (int i = 0; i < modCount; i++) {
                CreativeTabPageLayout.Slot s = plan.modSlot(mods.get(i));
                int wantRow = (i % 10) < 5 ? CreativeTabPageLayout.ROW_TOP : CreativeTabPageLayout.ROW_BOTTOM;
                int wantCol = (i % 10) % 5;
                int wantPage = 1 + (i / 10);
                check(s != null && s.page() == wantPage && s.row() == wantRow && s.column() == wantCol,
                    "mod slot " + i + " of " + modCount + " -> " + s);
                check(plan.pageOf(mods.get(i)) == wantPage, "pageOf mod " + i);
            }
            if (modCount == 9) {
                long topCnt = mods.stream().filter(m -> plan.modSlot(m).row() == CreativeTabPageLayout.ROW_TOP).count();
                long botCnt = mods.stream().filter(m -> plan.modSlot(m).row() == CreativeTabPageLayout.ROW_BOTTOM).count();
                check(topCnt == 5 && botCnt == 4, "9 mod tabs split 5 top + 4 bottom");

                // 3b. Initial page sync against vanilla's static selectedTab (no init re-entry).
                FakeTab defaultTab = base.get(0);
                FakeTab opBlocks = pinned.get(2);
                FakeTab searchTab = pinned.get(1);
                FakeTab page2ModTab = mods.get(3);
                // Repro A: after reset() sets currentPage=0, stale static selectedTab on page 2 (index 1)
                // resolves directly to page 1 on the first init() pass.
                check(plan.resolvePage(0, false, page2ModTab, true, defaultTab, FakeTab::pinned) == 1,
                    "resolvePage syncs to stale static selectedTab on page 2 after reset");
                // Repro B: pinned OP_BLOCKS selected on page 2, then disabled (shouldDisplay=false),
                // falls back to defaultTab on page 0 on the first init() pass.
                check(plan.resolvePage(1, false, opBlocks, false, defaultTab, FakeTab::pinned) == 0,
                    "resolvePage falls back to page 0 when pinned OP_BLOCKS is hidden");
                // Displayable pinned tab preserves currentPage; hidden mod tab or null falls back to page 0.
                check(plan.resolvePage(1, false, searchTab, true, defaultTab, FakeTab::pinned) == 1,
                    "resolvePage keeps currentPage for displayable pinned tab");
                check(plan.resolvePage(1, false, page2ModTab, false, defaultTab, FakeTab::pinned) == 0,
                    "resolvePage falls back to page 0 when mod selectedTab is hidden");
                check(plan.resolvePage(1, false, null, false, defaultTab, FakeTab::pinned) == 0,
                    "resolvePage falls back to page 0 when selectedTab is null");
                // Explicit page flip ignores old selectedTab and clamps to valid bounds.
                check(plan.resolvePage(1, true, defaultTab, true, defaultTab, FakeTab::pinned) == 1,
                    "resolvePage preserves pending page flip");
                check(plan.resolvePage(9, true, defaultTab, true, defaultTab, FakeTab::pinned) == 1,
                    "resolvePage clamps pending page flip");
            }
        }

        // 4. Multi-.clot HostCoreRuntime.loadContentDefs rebases tabId and iconItemId.
        byte[] pack0 = buildMcntWithItemsAndTabs(
            new String[] { "moda:icon", "moda:wrench" },
            new int[] { McntDefs.CREATIVE_TAB_HIDDEN, 0 },
            new String[] { "moda:main" },
            new int[] { 0 });
        byte[] pack1 = buildMcntWithItemsAndTabs(
            new String[] { "modb:a", "modb:b", "modb:c", "modb:d" },
            new int[] { 1, 0, 99, McntDefs.CREATIVE_TAB_HIDDEN },
            new String[] { "modb:t0", "modb:t1" },
            new int[] { 1, 42 });
        byte[] pack2 = buildMcntWithItemsAndTabs(
            new String[] { "modc:plain", "modc:hidden" },
            new int[] { 0, McntDefs.CREATIVE_TAB_HIDDEN },
            new String[0],
            new int[0]);
        Path tmp = Files.createTempDirectory("marrow-mc264-tab-rebase-");
        HostCoreRuntime rt = new HostCoreRuntime(new FfmNativeBackend(), tmp, HostAbi.MC_26_4_1, true, false, false);
        try {
            int baseIdx = rt.loadContentDefs(pack0, 0, true);
            baseIdx = rt.loadContentDefs(pack1, baseIdx, false);
            baseIdx = rt.loadContentDefs(pack2, baseIdx, false);
            check(baseIdx == 8, "multi-clot total item count == 8");
            ItemDef88[] items = rt.itemDefs();
            McntDefs.CreativeTabDef[] tabs = rt.creativeTabDefs();
            check(tabs.length == 3, "multi-clot total tab count == 3");
            check(tabs[0].iconItemId() == 0, "pack0 tab0 iconItemId == 0");
            check(tabs[1].iconItemId() == 3, "pack1 tab0 iconItemId rebased 1 + 2 == 3");
            check(tabs[2].iconItemId() == McntDefs.CREATIVE_TAB_ICON_NONE, "pack1 tab1 out-of-range icon -> ICON_NONE");
            check(items[0].tabId == McntDefs.CREATIVE_TAB_HIDDEN, "pack0 hidden item preserved");
            check(items[1].tabId == 0, "pack0 item tabId == 0");
            check(items[2].tabId == 2, "pack1 item0 tabId rebased 1 + 1 == 2");
            check(items[3].tabId == 1, "pack1 item1 tabId rebased 0 + 1 == 1");
            check(items[4].tabId == McntDefs.CREATIVE_TAB_UNASSIGNED, "pack1 out-of-range tabId -> UNASSIGNED");
            check(items[5].tabId == McntDefs.CREATIVE_TAB_HIDDEN, "pack1 hidden item preserved");
            check(items[6].tabId == McntDefs.CREATIVE_TAB_UNASSIGNED, "pack2 0-tab default tabId 0 -> UNASSIGNED");
            check(items[7].tabId == McntDefs.CREATIVE_TAB_HIDDEN, "pack2 0-tab hidden item preserved");
        } finally {
            rt.shutdown();
            try (java.util.stream.Stream<Path> walk = Files.walk(tmp)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
                });
            }
        }
    }

    private static void testMetalPrimitiveTopology(Path metalDeviceClass) throws Exception {
        check(Files.isRegularFile(metalDeviceClass),
            "MetalBackend$MetalDeviceBackend.class compiled alongside Mc264Adapter");
        ClassModel dm = ClassFile.of().parse(Files.readAllBytes(metalDeviceClass));
        boolean callsMapTopology = false;
        for (java.lang.classfile.MethodModel mm : dm.methods()) {
            if (!"compilePipeline".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) {
                continue;
            }
            for (java.lang.classfile.CodeElement el : mm.code().get()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                    && "com/marrow/mc264/metal/MetalBackend".equals(inv.owner().asInternalName())
                    && "mapTopology".equals(inv.name().stringValue())
                    && "(Lcom/mojang/renderpearl/api/pipeline/PrimitiveTopology;)I"
                        .equals(inv.typeSymbol().descriptorString())) {
                    callsMapTopology = true;
                }
            }
        }
        check(callsMapTopology,
            "MetalBackend$MetalDeviceBackend.compilePipeline delegates topology mapping to MetalBackend.mapTopology");

        String cp = System.getenv("MARROW_MC264_CP");
        if (cp == null || cp.isBlank()) {
            return;
        }
        List<java.net.URL> urls = new ArrayList<>();
        Path agentJar = Path.of("host", "build", "marrow-agent-core.jar");
        check(Files.isRegularFile(agentJar), "marrow-agent-core.jar exists for Metal topology test");
        urls.add(agentJar.toUri().toURL());
        for (String part : cp.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (!part.isBlank()) {
                Path p = Path.of(part.trim());
                if (Files.exists(p)) {
                    urls.add(p.toUri().toURL());
                }
            }
        }
        try (java.net.URLClassLoader cl = new java.net.URLClassLoader(
            urls.toArray(java.net.URL[]::new), ClassLoader.getPlatformClassLoader())) {
            Class<?> topoCls = Class.forName(
                "com.mojang.renderpearl.api.pipeline.PrimitiveTopology", true, cl);
            Class<?> vkConstCls = Class.forName(
                "com.mojang.renderpearl.backend.vulkan.VulkanConst", true, cl);
            Class<?> metalCls = Class.forName(
                "com.marrow.mc264.metal.MetalBackend", true, cl);
            java.lang.reflect.Method toVk = vkConstCls.getMethod("toVk", topoCls);
            java.lang.reflect.Method mapTopology = metalCls.getMethod("mapTopology", topoCls);
            java.lang.reflect.Method indexCount = topoCls.getMethod("indexCount", int.class);

            Object[] values = topoCls.getEnumConstants();
            check(values != null && values.length == 8,
                "expected 8 PrimitiveTopology variants in 26.4.1, got " + (values == null ? 0 : values.length));
            Map<String, Integer> expectedByName = Map.of(
                "LINES", 0,
                "DEBUG_LINES", 2,
                "DEBUG_LINE_STRIP", 3,
                "POINTS", 4,
                "TRIANGLES", 0,
                "TRIANGLE_STRIP", 1,
                "TRIANGLE_FAN", 5,
                "QUADS", 0
            );
            for (Object v : values) {
                String name = ((Enum<?>) v).name();
                int vk = (Integer) toVk.invoke(null, v);
                // VkPrimitiveTopology -> MsysMtlPipelineDesc.topology (metal_dispatch.h).
                int expectedFromVk = switch (vk) {
                    case 0 -> 4; // VK_PRIMITIVE_TOPOLOGY_POINT_LIST -> Points
                    case 1 -> 2; // VK_PRIMITIVE_TOPOLOGY_LINE_LIST -> Lines
                    case 2 -> 3; // VK_PRIMITIVE_TOPOLOGY_LINE_STRIP -> LineStrip
                    case 3 -> 0; // VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST -> Triangles
                    case 4 -> 1; // VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP -> TriangleStrip
                    case 5 -> 5; // VK_PRIMITIVE_TOPOLOGY_TRIANGLE_FAN -> TriangleFan
                    default -> throw new AssertionError("Unexpected VkPrimitiveTopology " + vk + " for " + name);
                };
                int actual = (Integer) mapTopology.invoke(null, v);
                check(actual == expectedFromVk,
                    "MetalBackend.mapTopology(" + name + ")=" + actual
                        + " must match VulkanConst.toVk=" + vk + " (expected Metal " + expectedFromVk + ")");
                Integer expectedNamed = expectedByName.get(name);
                check(expectedNamed != null && actual == expectedNamed,
                    "MetalBackend.mapTopology(" + name + ")=" + actual + " expected " + expectedNamed);
                if ("LINES".equals(name) || "QUADS".equals(name)) {
                    int idx4 = (Integer) indexCount.invoke(v, 4);
                    check(idx4 == 6 && actual == 0,
                        name + " expands 4 vertices to 6 triangle indices (got " + idx4 + ", topo=" + actual + ")");
                }
            }
            boolean threwNpe = false;
            try {
                mapTopology.invoke(null, new Object[] { null });
            } catch (java.lang.reflect.InvocationTargetException ite) {
                threwNpe = ite.getCause() instanceof NullPointerException;
            }
            check(threwNpe, "MetalBackend.mapTopology(null) throws NullPointerException");
        }
    }

    private static void testRenderpearlWorldBridgeSamplers(Path bridgeClass) throws Exception {
        check(Files.isRegularFile(bridgeClass), "RenderpearlWorldBridge.class compiled alongside Mc264Adapter");
        ClassModel bm = ClassFile.of().parse(Files.readAllBytes(bridgeClass));
        String owner = "com/marrow/mc264/RenderpearlWorldBridge";
        String addrOwner = "com/mojang/renderpearl/api/textures/AddressMode";
        String filtOwner = "com/mojang/renderpearl/api/textures/FilterMode";

        Map<String, Long> handles = new HashMap<>();
        Map<Long, String> seenValues = new HashMap<>();
        for (FieldModel fm : bm.fields()) {
            String name = fm.fieldName().stringValue();
            if (!name.startsWith("HANDLE_")) {
                continue;
            }
            ConstantValueAttribute cv = fm.findAttribute(Attributes.constantValue()).orElse(null);
            if (cv != null && cv.constant().constantValue() instanceof Long lv) {
                handles.put(name, lv);
                String prev = seenValues.put(lv, name);
                check(prev == null, "RenderpearlWorldBridge handle collision between " + prev + " and " + name + ": " + lv);
            }
        }
        check(Long.valueOf(4L).equals(handles.get("HANDLE_SAMPLER_NEAREST")), "HANDLE_SAMPLER_NEAREST == 4");
        check(Long.valueOf(5L).equals(handles.get("HANDLE_SAMPLER_LINEAR")), "HANDLE_SAMPLER_LINEAR == 5");
        check(Long.valueOf(0x4000_0007L).equals(handles.get("HANDLE_SAMPLER_NEAREST_REPEAT")),
            "HANDLE_SAMPLER_NEAREST_REPEAT == 0x4000_0007");
        check(Long.valueOf(0x4000_0008L).equals(handles.get("HANDLE_SAMPLER_LINEAR_REPEAT")),
            "HANDLE_SAMPLER_LINEAR_REPEAT == 0x4000_0008");

        Set<String> samplerFields = Set.of(
            "nearestSampler", "linearSampler", "nearestRepeatSampler", "linearRepeatSampler");
        Map<String, String> created = new HashMap<>();
        Map<Long, String> dispatched = new HashMap<>();
        Set<String> closedFields = new java.util.HashSet<>();
        Set<String> clearedFields = new java.util.HashSet<>();
        boolean regGuarded = false;
        boolean destroyGuarded = false;

        for (java.lang.classfile.MethodModel mm : bm.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            String mname = mm.methodName().stringValue();
            if ("ensureBuiltins".equals(mname) || "ensureBuiltinSamplers".equals(mname)) {
                List<String> enums = new ArrayList<>();
                String pendingSpec = null;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                        String fo = fi.owner().asInternalName();
                        String fn = fi.name().stringValue();
                        if (fi.opcode() == java.lang.classfile.Opcode.GETSTATIC
                            && (addrOwner.equals(fo) || filtOwner.equals(fo))) {
                            enums.add(fn);
                        } else if (fi.opcode() == java.lang.classfile.Opcode.PUTFIELD
                            && owner.equals(fo) && pendingSpec != null) {
                            created.put(fn, pendingSpec);
                            pendingSpec = null;
                        }
                    } else if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && "createSampler".equals(ii.name().stringValue())) {
                        check(enums.size() >= 4, "createSampler preceded by 4 AddressMode/FilterMode constants");
                        int sz = enums.size();
                        pendingSpec = String.join(",", enums.subList(sz - 4, sz));
                        enums.clear();
                    }
                }
            } else if ("sampler".equals(mname)) {
                Long lastConst = null;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.ConstantInstruction ci
                        && ci.constantValue() instanceof Long lv) {
                        lastConst = lv;
                    } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                        && owner.equals(fi.owner().asInternalName())
                        && samplerFields.contains(fi.name().stringValue())
                        && lastConst != null) {
                        dispatched.put(lastConst, fi.name().stringValue());
                        lastConst = null;
                    }
                }
            } else if ("close".equals(mname)) {
                String lastField = null;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && owner.equals(fi.owner().asInternalName())
                        && samplerFields.contains(fi.name().stringValue())) {
                        if (fi.opcode() == java.lang.classfile.Opcode.GETFIELD) {
                            lastField = fi.name().stringValue();
                        } else if (fi.opcode() == java.lang.classfile.Opcode.PUTFIELD) {
                            clearedFields.add(fi.name().stringValue());
                            lastField = null;
                        }
                    } else if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && "close".equals(ii.name().stringValue())
                        && "com/mojang/renderpearl/api/textures/GpuSampler".equals(ii.owner().asInternalName())
                        && lastField != null) {
                        closedFields.add(lastField);
                        lastField = null;
                    }
                }
            } else if ("registerSampler".equals(mname) || "destroySampler".equals(mname)) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && owner.equals(ii.owner().asInternalName())
                        && "isBuiltinRepeatSampler".equals(ii.name().stringValue())) {
                        if ("registerSampler".equals(mname)) {
                            regGuarded = true;
                        } else {
                            destroyGuarded = true;
                        }
                    }
                }
            }
        }

        check("CLAMP_TO_EDGE,CLAMP_TO_EDGE,NEAREST,NEAREST".equals(created.get("nearestSampler")),
            "nearestSampler is clamp + nearest: " + created);
        check("CLAMP_TO_EDGE,CLAMP_TO_EDGE,LINEAR,LINEAR".equals(created.get("linearSampler")),
            "linearSampler is clamp + linear: " + created);
        check("REPEAT,REPEAT,NEAREST,NEAREST".equals(created.get("nearestRepeatSampler")),
            "nearestRepeatSampler is repeat + nearest: " + created);
        check("REPEAT,REPEAT,LINEAR,LINEAR".equals(created.get("linearRepeatSampler")),
            "linearRepeatSampler is repeat + linear: " + created);

        check("nearestSampler".equals(dispatched.get(4L)), "sampler(4) -> nearestSampler");
        check("linearSampler".equals(dispatched.get(5L)), "sampler(5) -> linearSampler");
        check("nearestRepeatSampler".equals(dispatched.get(0x4000_0007L)),
            "sampler(0x4000_0007) -> nearestRepeatSampler");
        check("linearRepeatSampler".equals(dispatched.get(0x4000_0008L)),
            "sampler(0x4000_0008) -> linearRepeatSampler");

        check(closedFields.equals(samplerFields), "close() closes all 4 built-in samplers: " + closedFields);
        check(clearedFields.equals(samplerFields), "close() clears all 4 built-in sampler fields: " + clearedFields);
        check(regGuarded && destroyGuarded, "registerSampler and destroySampler guard built-in repeat samplers");

        check(Long.valueOf(0x4000_0009L).equals(handles.get("HANDLE_PIPE_V32_CUTOUT")),
            "HANDLE_PIPE_V32_CUTOUT == 0x4000_0009");
        check(Long.valueOf(0x4000_000AL).equals(handles.get("HANDLE_PIPE_V32_TRANSLUCENT")),
            "HANDLE_PIPE_V32_TRANSLUCENT == 0x4000_000A");

        check(Long.valueOf(0x4000_000CL).equals(handles.get("HANDLE_PIPE_VFX_DASH_ALPHA")),
            "HANDLE_PIPE_VFX_DASH_ALPHA == 0x4000_000C");
        check(Long.valueOf(0x4000_000DL).equals(handles.get("HANDLE_PIPE_VFX_DASH_ADDITIVE")),
            "HANDLE_PIPE_VFX_DASH_ADDITIVE == 0x4000_000D");
        check(Long.valueOf(0x4000_000EL).equals(handles.get("HANDLE_DYN_INST_VBO")),
            "HANDLE_DYN_INST_VBO == 0x4000_000E");
        check(Long.valueOf(0x4000_000FL).equals(handles.get("HANDLE_OPAQUE_DEPTH_COPY")),
            "HANDLE_OPAQUE_DEPTH_COPY == 0x4000_000F");
        check(Long.valueOf(0x4000_0010L).equals(handles.get("HANDLE_FOG_UBO")),
            "HANDLE_FOG_UBO == 0x4000_0010");

        Path builtinClass = bridgeClass.resolveSibling("RenderpearlBuiltinPipelines.class");
        check(Files.isRegularFile(builtinClass), "RenderpearlBuiltinPipelines.class compiled alongside bridge");
        ClassModel pm = ClassFile.of().parse(Files.readAllBytes(builtinClass));
        Integer v32PushBytes = null;
        Integer v32InstStride = null;
        for (FieldModel fm : pm.fields()) {
            String fn = fm.fieldName().stringValue();
            if ("V32_PUSH_BYTES".equals(fn) || "V32_INSTANCE_STRIDE".equals(fn)) {
                ConstantValueAttribute cv = fm.findAttribute(Attributes.constantValue()).orElse(null);
                if (cv != null && cv.constant().constantValue() instanceof Integer iv) {
                    if ("V32_PUSH_BYTES".equals(fn)) v32PushBytes = iv;
                    else v32InstStride = iv;
                }
            }
        }
        check(Integer.valueOf(0).equals(v32PushBytes), "V32_PUSH_BYTES == 0 (got " + v32PushBytes + ")");
        check(Integer.valueOf(112).equals(v32InstStride), "V32_INSTANCE_STRIDE == 112 (got " + v32InstStride + ")");

        Set<String> v32PipeFields = Set.of("pipeV32Opaque", "pipeV32Cutout", "pipeV32Translucent",
            "pipeVfxDashAlpha", "pipeVfxDashAdditive");
        Map<Long, String> v32Dispatched = new HashMap<>();
        Set<String> v32Closed = new java.util.HashSet<>();
        Set<String> v32Cleared = new java.util.HashSet<>();
        boolean pipeRegGuarded = false;
        boolean pipeDestroyGuarded = false;
        boolean reservedCallsV32 = false;
        Set<Long> reservedConsts = new java.util.HashSet<>();
        boolean vfxGuardedBeforeCompile = false;
        boolean postGuardedBeforeCompile = false;
        for (java.lang.classfile.MethodModel mm : bm.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            String mname = mm.methodName().stringValue();
            if ("pipeline".equals(mname)) {
                Long lastConst = null;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.ConstantInstruction ci
                        && ci.constantValue() instanceof Long lv) {
                        lastConst = lv;
                    } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                        && owner.equals(fi.owner().asInternalName())
                        && v32PipeFields.contains(fi.name().stringValue())
                        && lastConst != null) {
                        v32Dispatched.putIfAbsent(lastConst, fi.name().stringValue());
                        lastConst = null;
                    }
                }
            } else if ("closeBuiltinPipelines".equals(mname)) {
                String lastField = null;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && owner.equals(fi.owner().asInternalName())
                        && v32PipeFields.contains(fi.name().stringValue())) {
                        if (fi.opcode() == java.lang.classfile.Opcode.GETFIELD) {
                            lastField = fi.name().stringValue();
                        } else if (fi.opcode() == java.lang.classfile.Opcode.PUTFIELD) {
                            v32Cleared.add(fi.name().stringValue());
                            lastField = null;
                        }
                    } else if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && "close".equals(ii.name().stringValue())
                        && "com/mojang/renderpearl/api/pipeline/CompiledRenderPipeline".equals(ii.owner().asInternalName())
                        && lastField != null) {
                        v32Closed.add(lastField);
                        lastField = null;
                    }
                }
            } else if ("isReservedBuiltinPipeline".equals(mname)) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.ConstantInstruction ci
                        && ci.constantValue() instanceof Long lv) {
                        reservedConsts.add(lv);
                    } else if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && owner.equals(ii.owner().asInternalName())
                        && "isBuiltinV32Pipeline".equals(ii.name().stringValue())) {
                        reservedCallsV32 = true;
                    }
                }
            } else if ("registerPipeline".equals(mname) || "destroyPipeline".equals(mname)) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && owner.equals(ii.owner().asInternalName())
                        && "isReservedBuiltinPipeline".equals(ii.name().stringValue())) {
                        if ("registerPipeline".equals(mname)) {
                            pipeRegGuarded = true;
                        } else {
                            pipeDestroyGuarded = true;
                        }
                    }
                }
            } else if ("drainResourceCommands".equals(mname)) {
                int guardsSinceCompile = 0;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String iname = ii.name().stringValue();
                        String iowner = ii.owner().asInternalName();
                        if (owner.equals(iowner) && "isReservedBuiltinPipeline".equals(iname)) {
                            guardsSinceCompile++;
                        } else if ("com/marrow/mc264/RenderpearlBuiltinPipelines".equals(iowner)) {
                            if ("compileCustomVfx".equals(iname)) {
                                vfxGuardedBeforeCompile = guardsSinceCompile > 0;
                                guardsSinceCompile = 0;
                            } else if ("compilePostPass".equals(iname)) {
                                postGuardedBeforeCompile = guardsSinceCompile > 0;
                                guardsSinceCompile = 0;
                            }
                        }
                    }
                }
            }
        }
        check("pipeV32Opaque".equals(v32Dispatched.get(8L)), "pipeline(8) -> pipeV32Opaque");
        check("pipeV32Cutout".equals(v32Dispatched.get(0x4000_0009L)),
            "pipeline(0x4000_0009) -> pipeV32Cutout");
        check("pipeV32Translucent".equals(v32Dispatched.get(0x4000_000AL)),
            "pipeline(0x4000_000A) -> pipeV32Translucent");
        check("pipeVfxDashAlpha".equals(v32Dispatched.get(0x4000_000CL)),
            "pipeline(0x4000_000C) -> pipeVfxDashAlpha");
        check("pipeVfxDashAdditive".equals(v32Dispatched.get(0x4000_000DL)),
            "pipeline(0x4000_000D) -> pipeVfxDashAdditive");
        check(v32Closed.equals(v32PipeFields), "closeBuiltinPipelines() closes all V32 and dash pipelines: " + v32Closed);
        check(v32Cleared.equals(v32PipeFields), "closeBuiltinPipelines() clears all V32 and dash pipelines: " + v32Cleared);
        check(reservedCallsV32 && reservedConsts.containsAll(Set.of(16L, 0x4000_0001L, 0x4000_0005L, 0x4000_000CL, 0x4000_000DL)),
            "isReservedBuiltinPipeline checks FIRST_USER_HANDLE, V32, dash, UI48, and LOOK_GRADE: " + reservedConsts);
        check(pipeRegGuarded && pipeDestroyGuarded, "registerPipeline and destroyPipeline guard reserved built-in pipelines");
        check(vfxGuardedBeforeCompile && postGuardedBeforeCompile,
            "drainResourceCommands checks isReservedBuiltinPipeline before compileCustomVfx and compilePostPass");

        Path bakerClass = bridgeClass.resolveSibling("RenderpearlItemIconBaker.class");
        check(Files.isRegularFile(bakerClass), "RenderpearlItemIconBaker.class compiled alongside bridge");
        ClassModel icm = ClassFile.of().parse(Files.readAllBytes(bakerClass));
        Integer maxSlots = null;
        Integer maxBakes = null;
        boolean usesPendingBakeQueue = false;
        boolean usesUnboundedClq = false;
        for (FieldModel fm : icm.fields()) {
            String fn = fm.fieldName().stringValue();
            String desc = fm.fieldTypeSymbol().descriptorString();
            if ("pending".equals(fn) && "Lcom/marrow/hostcore/PendingBakeQueue;".equals(desc)) {
                usesPendingBakeQueue = true;
            }
            if (desc.contains("ConcurrentLinkedQueue")) {
                usesUnboundedClq = true;
            }
            ConstantValueAttribute cv = fm.findAttribute(Attributes.constantValue()).orElse(null);
            if (cv != null && cv.constant().constantValue() instanceof Integer iv) {
                if ("MAX_SLOTS".equals(fn)) maxSlots = iv;
                if ("MAX_BAKES_PER_FRAME".equals(fn)) maxBakes = iv;
            }
        }
        check(Integer.valueOf(4096).equals(maxSlots), "RenderpearlItemIconBaker.MAX_SLOTS == 4096 (got " + maxSlots + ")");
        check(Integer.valueOf(64).equals(maxBakes), "RenderpearlItemIconBaker.MAX_BAKES_PER_FRAME == 64 (got " + maxBakes + ")");
        check(usesPendingBakeQueue && !usesUnboundedClq, "RenderpearlItemIconBaker uses bounded PendingBakeQueue");
    }

    private static void testPendingBakeQueue() throws Exception {
        expectIae(() -> new PendingBakeQueue(0), "PendingBakeQueue(0)");
        expectIae(() -> new PendingBakeQueue(-4), "PendingBakeQueue(-4)");

        PendingBakeQueue q = new PendingBakeQueue(4096);
        check(q.maxSlots() == 4096 && q.isEmpty() && q.size() == 0 && q.poll() == null,
            "fresh PendingBakeQueue is empty");

        // Reject out-of-range slots and zero item keys.
        check(!q.enqueue(-1, 10L), "reject negative slot");
        check(!q.enqueue(4096, 10L), "reject slot == maxSlots");
        check(!q.enqueue(Integer.MAX_VALUE, 10L), "reject slot == MAX_VALUE");
        check(!q.enqueue(0, 0L), "reject zero itemKey");
        check(q.isEmpty() && q.size() == 0, "rejected enqueues leave queue empty");

        // Coalescing replaces stale itemKey in place while preserving FIFO order.
        check(q.enqueue(5, 0xA1L), "enqueue slot 5");
        check(q.enqueue(2, 0xB1L), "enqueue slot 2");
        check(q.enqueue(9, 0xC1L), "enqueue slot 9");
        check(q.enqueue(5, 0xA2L), "coalesce slot 5");
        check(q.enqueue(2, 0xB2L), "coalesce slot 2");
        check(q.size() == 3 && !q.isEmpty(), "coalesced queue keeps 3 distinct slots");

        check(new PendingBakeQueue.BakeReq(5, 0xA2L).equals(q.poll()), "slot 5 stays first with latest key");
        // Re-enqueueing a polled slot appends it to the tail.
        check(q.enqueue(5, 0xA3L), "re-enqueue polled slot 5");
        check(new PendingBakeQueue.BakeReq(2, 0xB2L).equals(q.poll()), "slot 2 second with latest key");
        check(new PendingBakeQueue.BakeReq(9, 0xC1L).equals(q.poll()), "slot 9 third");
        check(new PendingBakeQueue.BakeReq(5, 0xA3L).equals(q.poll()), "re-enqueued slot 5 at tail");
        check(q.isEmpty() && q.poll() == null, "queue drained");

        // Rapid scrolling across 20,000 requests stays strictly bounded at 4,096 and retains latest key per slot.
        long[] expected = new long[4096];
        for (int i = 0; i < 20_000; i++) {
            int slot = i & 4095;
            long key = 0x1_0000L + i;
            expected[slot] = key;
            if (!q.enqueue(slot, key)) {
                throw new AssertionError("scroll enqueue rejected at " + i);
            }
            if (q.size() > 4096) {
                throw new AssertionError("PendingBakeQueue exceeded cap: " + q.size());
            }
        }
        check(q.size() == 4096, "20,000 wrapping enqueues coalesce to exactly 4,096");
        for (int s = 0; s < 4096; s++) {
            PendingBakeQueue.BakeReq req = q.poll();
            if (req == null || req.slot() != s || req.itemKey() != expected[s]) {
                throw new AssertionError("unexpected poll at " + s + ": " + req + " want key=" + expected[s]);
            }
        }
        check(q.isEmpty() && q.size() == 0, "all 4,096 coalesced entries drained in FIFO order");

        // remove() drops a single queued slot without disturbing remaining FIFO entries.
        check(!q.remove(-1) && !q.remove(4096) && !q.remove(3), "remove ignores invalid or absent slot");
        check(q.enqueue(3, 30L) && q.enqueue(4, 40L) && q.enqueue(5, 50L), "enqueue before remove");
        check(q.remove(4) && !q.remove(4) && q.size() == 2, "remove cancels queued slot once");
        check(new PendingBakeQueue.BakeReq(3, 30L).equals(q.poll()), "slot 3 remains first after remove");
        check(new PendingBakeQueue.BakeReq(5, 50L).equals(q.poll()), "slot 5 remains second after remove");
        check(q.isEmpty(), "queue empty after draining remaining slots");

        // clear() resets entries and volatile size.
        check(q.enqueue(1, 7L) && q.enqueue(4095, 8L), "enqueue before clear");
        q.clear();
        check(q.isEmpty() && q.size() == 0 && q.poll() == null, "clear empties queue");

        // Concurrent producer/consumer preserves cap and terminates cleanly with no corrupt entries.
        PendingBakeQueue cq = new PendingBakeQueue(64);
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicInteger maxSeen = new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicInteger bad = new java.util.concurrent.atomic.AtomicInteger(0);
        Thread producer = new Thread(() -> {
            for (int i = 1; i <= 10_000; i++) {
                cq.enqueue(i & 63, i);
                maxSeen.accumulateAndGet(cq.size(), Math::max);
            }
            done.set(true);
        });
        Thread consumer = new Thread(() -> {
            while (!done.get() || !cq.isEmpty()) {
                PendingBakeQueue.BakeReq r = cq.poll();
                if (r != null && (r.slot() < 0 || r.slot() >= 64 || r.itemKey() == 0L)) {
                    bad.incrementAndGet();
                }
            }
        });
        producer.start();
        consumer.start();
        producer.join(10_000L);
        consumer.join(10_000L);
        check(!producer.isAlive() && !consumer.isAlive(), "concurrent PendingBakeQueue threads finished");
        check(maxSeen.get() <= 64 && bad.get() == 0 && cq.isEmpty(),
            "concurrent PendingBakeQueue stayed bounded (maxSeen=" + maxSeen.get() + ", bad=" + bad.get() + ")");
    }

    private static void testMc264AdapterRegistrationContract(Path adapterClass, ClassModel am) throws Exception {
        // #170: onRegisterEntityRenderers must not use a deduplicated invokedynamic method reference.
        boolean foundOnReg = false;
        boolean sawIndy = false;
        boolean sawFactoryCall = false;
        Set<String> allRefs = new java.util.HashSet<>();
        for (java.lang.classfile.MethodModel mm : am.methods()) {
            boolean isOnReg = "onRegisterEntityRenderers".equals(mm.methodName().stringValue());
            if (isOnReg) {
                foundOnReg = true;
            }
            if (mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (isOnReg && ce instanceof java.lang.classfile.instruction.InvokeDynamicInstruction) {
                        sawIndy = true;
                    }
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String ref = ii.owner().asInternalName() + "." + ii.name().stringValue();
                        allRefs.add(ref);
                        if (isOnReg && "registerEntityRenderer".equals(ii.name().stringValue())) {
                            sawFactoryCall = true;
                        }
                    } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                        allRefs.add(fi.owner().asInternalName() + "." + fi.name().stringValue());
                    }
                }
            }
        }
        check(foundOnReg && !sawIndy && sawFactoryCall,
            "onRegisterEntityRenderers delegates to registerEntityRenderer with zero invokedynamic");
        // Verify Mc264FluidsClient.registerPlainEntityRenderers and Mc264MobRenderer.registerProvider emit zero invokedynamic.
        for (String[] pair : new String[][] {
            { "Mc264FluidsClient.class", "registerPlainEntityRenderers" },
            { "Mc264MobRenderer.class", "registerProvider" },
            { "Mc264ProjectilesClient.class", "registerAll" },
            { "Mc264EntityBasesClient.class", "registerAll" }
        }) {
            Path p = adapterClass.resolveSibling(pair[0]);
            if (Files.isRegularFile(p)) {
                ClassModel cm = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(p));
                boolean found = false;
                boolean indy = false;
                for (java.lang.classfile.MethodModel mm : cm.methods()) {
                    if (pair[1].equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                        found = true;
                        for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                            if (ce instanceof java.lang.classfile.instruction.InvokeDynamicInstruction) {
                                indy = true;
                            }
                        }
                    }
                }
                check(found && !indy, pair[0] + "." + pair[1] + " uses zero invokedynamic (distinct provider per type)");
            }
        }
        // #161 and #162 wiring checks on compiled Mc264Adapter bytecode.
        check(allRefs.contains("com/marrow/mc264/MarrowBlock.toVoxelShape"), "Mc264Adapter calls MarrowBlock.toVoxelShape");
        check(allRefs.contains("net/minecraft/core/registries/BuiltInRegistries.SOUND_EVENT"),
            "Mc264Adapter accesses BuiltInRegistries.SOUND_EVENT");
        check(allRefs.contains("net/minecraft/sounds/SoundEvent.createVariableRangeEvent"),
            "Mc264Adapter calls SoundEvent.createVariableRangeEvent");
        check(allRefs.contains("net/minecraft/sounds/SoundEvent.createFixedRangeEvent"),
            "Mc264Adapter calls SoundEvent.createFixedRangeEvent");
        check(allRefs.contains("net/minecraft/core/registries/BuiltInRegistries.CREATIVE_MODE_TAB"),
            "Mc264Adapter accesses BuiltInRegistries.CREATIVE_MODE_TAB");
        check(allRefs.contains("net/minecraft/world/item/CreativeModeTab.builder"),
            "Mc264Adapter calls CreativeModeTab.builder");
        check(allRefs.contains("com/marrow/hostcore/McntDefs.CREATIVE_TAB_ORDER"),
            "Mc264Adapter sorts creative tabs with McntDefs.CREATIVE_TAB_ORDER");
        byte[] adapterBytes = Files.readAllBytes(adapterClass);
        Set<String> buildTabInv = methodInvokes(adapterBytes, "onBuildCreativeTabContents",
            "(Lnet/minecraft/world/item/CreativeModeTab;Lnet/minecraft/world/item/CreativeModeTab$ItemDisplayParameters;)V");
        check(buildTabInv.contains("net/minecraft/world/item/ItemStack.copy"),
            "Mc264Adapter.onBuildCreativeTabContents copies ItemStack for search tab");
        check(allRefs.contains("com/marrow/mc264/Mc264Adapter.sortItemsByRegistryId"),
            "Mc264Adapter sorts mod creative-tab items via sortItemsByRegistryId");
        Set<String> sortTabInv = methodInvokes(adapterBytes, "sortItemsByRegistryId",
            "(Ljava/util/Collection;)Ljava/util/List;");
        check(sortTabInv.contains("java/util/ArrayList.sort")
                && sortTabInv.contains("java/util/Comparator.comparing"),
            "Mc264Adapter.sortItemsByRegistryId sorts deterministically with Comparator.comparing");
        Set<String> blockChgInv = methodInvokes(adapterBytes, "onLevelChunkBlockChanged",
            "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;)V");
        check(blockChgInv.contains("com/marrow/mc264/Mc264Adapter.isVanillaWorldlyContainerHolder"),
            "Mc264Adapter.onLevelChunkBlockChanged gates WorldlyContainerHolder via isVanillaWorldlyContainerHolder");
        Set<String> resolvePortInv = methodInvokes(adapterBytes, "resolveBlockContainerForSync",
            "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/Container;");
        check(resolvePortInv.contains("com/marrow/mc264/Mc264Adapter.isVanillaWorldlyContainerHolder"),
            "Mc264Adapter.resolveBlockContainerForSync gates WorldlyContainerHolder via isVanillaWorldlyContainerHolder");
        Set<String> contChgInv = methodInvokes(adapterBytes, "onContainerBlockEntityChanged",
            Mc264Hooks.DESC_CONTAINER_CHANGED);
        check(contChgInv.contains("com/marrow/mc264/Mc264Adapter.shouldTrackContainerPorts")
                && contChgInv.contains("net/minecraft/world/level/block/entity/BlockEntity.isRemoved")
                && contChgInv.contains("net/minecraft/world/level/block/entity/BlockEntity.getLevel")
                && contChgInv.contains("net/minecraft/world/level/Level.isClientSide")
                && contChgInv.contains("net/minecraft/world/level/block/entity/BlockEntity.getBlockPos")
                && contChgInv.contains("com/marrow/mc264/Mc264Adapter.markContainerPortDirty"),
            "Mc264Adapter.onContainerBlockEntityChanged guards active/removed/level/side/pos and marks port dirty");
        check(contChgInv.stream().noneMatch(inv ->
                inv.endsWith(".setChanged")
                    || inv.endsWith(".blockEntityChanged")
                    || inv.endsWith(".updateNeighbourForOutputSignal")),
            "Mc264Adapter.onContainerBlockEntityChanged never invokes vanilla setChanged/comparator updates");
        Set<String> beLoadedInv = methodInvokes(adapterBytes, "onBlockEntityLoaded",
            "(Lnet/minecraft/world/level/block/entity/BlockEntity;)V");
        check(beLoadedInv.contains("com/marrow/mc264/Mc264Adapter.onContainerBlockEntityChanged"),
            "Mc264Adapter.onBlockEntityLoaded forwards Container block entities to onContainerBlockEntityChanged");
        boolean checksWch = false;
        boolean excludesMarrowBlockRef = false;
        for (java.lang.classfile.MethodModel mm : am.methods()) {
            if (!"isVanillaWorldlyContainerHolder".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) {
                continue;
            }
            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                if (ce instanceof java.lang.classfile.instruction.TypeCheckInstruction tc
                    && tc.opcode() == java.lang.classfile.Opcode.INSTANCEOF) {
                    String tn = tc.type().asInternalName();
                    if ("net/minecraft/world/WorldlyContainerHolder".equals(tn)) checksWch = true;
                    if ("com/marrow/mc264/MarrowBlockBases$MarrowBlockRef".equals(tn)) excludesMarrowBlockRef = true;
                }
            }
        }
        check(checksWch && excludesMarrowBlockRef,
            "Mc264Adapter.isVanillaWorldlyContainerHolder checks WorldlyContainerHolder and excludes MarrowBlockRef");
        Set<String> srvCmdInv = methodInvokes(adapterBytes, "onServerCommand", "(II[BII)Z");
        check(srvCmdInv.contains("net/minecraft/server/MinecraftServer.isDedicatedServer")
                && srvCmdInv.contains("net/minecraft/server/MinecraftServer.saveEverything"),
            "Mc264Adapter.onServerCommand runs saveEverything directly for save-all on IntegratedServer");

        // #265: non-ENT_SAVEABLE seated entities stay noSave() and fail loudly on mount rejection.
        check(allRefs.contains("net/minecraft/world/entity/EntityType$Builder.noSave"),
            "Mc264Adapter keeps EntityType.Builder.noSave() for non-ENT_SAVEABLE entities");
        check(allRefs.contains("com/marrow/mc264/MarrowSeatedEntity.isSaveable"),
            "Mc264Adapter checks MarrowSeatedEntity.isSaveable");
        check(allRefs.contains("com/marrow/mc264/MarrowSeatedEntity.describeMountFailure"),
            "Mc264Adapter logs MarrowSeatedEntity.describeMountFailure on rejected mount");
        check(allRefs.contains("net/minecraft/world/entity/Entity.saveAsPassenger"),
            "Mc264Adapter preserves saveable passengers via Entity.saveAsPassenger");
        boolean sawMountFailDiag = false;
        boolean onPlayerLeaveStopsRiding = false;
        boolean onServerCmdSetsNeedsSync = false;
        boolean onServerCmdSetsSyncVelocity = false;
        for (java.lang.classfile.MethodModel mm : am.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            String mn = mm.methodName().stringValue();
            boolean isLeave = "onPlayerLeave".equals(mn);
            boolean isSrvCmd = "onServerCommand".equals(mn);
            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                if (ce instanceof java.lang.classfile.instruction.ConstantInstruction ci
                    && "ENTITY_MOUNT_FAIL".equals(ci.constantValue())) {
                    sawMountFailDiag = true;
                }
                if (isLeave && ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                    && "stopRiding".equals(ii.name().stringValue())) {
                    onPlayerLeaveStopsRiding = true;
                }
                if (isSrvCmd && ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                    && fi.opcode() == java.lang.classfile.Opcode.PUTFIELD
                    && "net/minecraft/world/entity/Entity".equals(fi.owner().asInternalName())) {
                    if ("needsSync".equals(fi.name().stringValue())) {
                        onServerCmdSetsNeedsSync = true;
                    } else if ("syncVelocity".equals(fi.name().stringValue())) {
                        onServerCmdSetsSyncVelocity = true;
                    }
                }
            }
        }
        check(sawMountFailDiag, "Mc264Adapter emits ENTITY_MOUNT_FAIL diagnostic");
        check(onPlayerLeaveStopsRiding, "Mc264Adapter.onPlayerLeave dismounts non-saveable MarrowEntity riders");
        check(onServerCmdSetsNeedsSync && onServerCmdSetsSyncVelocity,
            "Mc264Adapter.onServerCommand marks Entity.needsSync and Entity.syncVelocity for SYNC_ENTITY_VELOCITY");

        Path entityClass = adapterClass.resolveSibling("MarrowEntity.class");
        if (Files.isRegularFile(entityClass)) {
            byte[] meBytes = Files.readAllBytes(entityClass);
            ClassModel em = ClassFile.of().parse(meBytes);
            Set<String> names = new java.util.HashSet<>();
            for (java.lang.classfile.MethodModel mm : em.methods()) {
                names.add(mm.methodName().stringValue());
            }
            check(names.contains("isSaveable") && names.contains("save")
                    && names.contains("saveAsPassenger") && names.contains("hasExactlyOnePlayerPassenger")
                    && names.contains("describeMountFailure"),
                "MarrowEntity defines isSaveable, save, saveAsPassenger, hasExactlyOnePlayerPassenger, describeMountFailure");
            check(!names.contains("shouldBeSaved"),
                "MarrowEntity inherits Entity.shouldBeSaved so chunk unload still evicts non-saveable entities");
            check(names.contains("hurtServer") && names.contains("die")
                    && names.contains("onRemoval") && names.contains("markLoadedFromSave")
                    && names.contains("consumePendingLoadEvent"),
                "MarrowEntity defines hurtServer, die, onRemoval, markLoadedFromSave, consumePendingLoadEvent");
            testNonSaveableMarrowEntityBehavior(meBytes, am);
            testMarrowEntityLifecycleBehavior(meBytes, am);
        }

        // Survival block-break, interaction, placement, DFU, and section-dirty wiring checks.
        check(allRefs.contains("com/marrow/hostcore/HostCoreRuntime.setHeldItemHashResolver"),
            "Mc264Adapter installs heldItemHashResolver");
        check(allRefs.contains("com/marrow/hostcore/HostCoreRuntime.enterPlayerDestroyScope")
                && allRefs.contains("com/marrow/hostcore/HostCoreRuntime.exitPlayerDestroyScope")
                && allRefs.contains("com/marrow/hostcore/HostCoreRuntime.consumeLastBlockBreakSuppressVanillaDrops"),
            "Mc264Adapter brackets destroyBlock with player destroy drop-suppression scope");
        check(allRefs.contains("net/minecraft/network/protocol/game/ClientboundBlockUpdatePacket.<init>"),
            "Mc264Adapter resends ClientboundBlockUpdatePacket on cancelled block break");
        check(allRefs.contains("net/minecraft/world/level/material/PushReaction.IMMOVEABLE"),
            "Mc264Adapter sets PushReaction.IMMOVEABLE on non-BLK_TICKLESS MarrowBlocks");
        check(allRefs.contains("net/minecraft/world/level/block/state/BlockBehaviour$Properties.replaceable"),
            "Mc264Adapter honors BLK_REPLACEABLE");
        check(allRefs.contains("net/minecraft/world/level/block/state/BlockBehaviour$Properties.noCollision"),
            "Mc264Adapter honors BLK_NO_COLLISION");
        check(allRefs.contains("com/marrow/mc264/MarrowBlock.ACTIVE"),
            "Mc264Adapter honors STATE_ACTIVE in lightLevel");
        check(allRefs.contains("net/minecraft/SharedConstants.CHECK_DATA_FIXER_SCHEMA"),
            "Mc264Adapter suppresses CHECK_DATA_FIXER_SCHEMA around EntityType.Builder.build");
        check(allRefs.contains("net/minecraft/client/multiplayer/ClientLevel.setSectionRangeDirty"),
            "Mc264Adapter wires CMD_MARK_SECTION_DIRTY and CMD_DIRTY_CHUNK to ClientLevel.setSectionRangeDirty");
        check(allRefs.contains("net/minecraft/world/entity/player/Inventory.placeItemBackInInventory"),
            "Mc264Adapter returns carried inventoryMenu stack on leave/death");

        // A new world can be drawn before its first client tick, so the frame must publish the local player first.
        int idxFramePlayer = -1;
        int idxFrameHooks = -1;
        for (java.lang.classfile.MethodModel mm : am.methods()) {
            if (!"onFrameBegin".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) {
                continue;
            }
            int pos = 0;
            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                    String n = ii.name().stringValue();
                    if ("syncLocalPlayerId".equals(n) && idxFramePlayer < 0) idxFramePlayer = pos;
                    if ("onFrameBegin".equals(n) && idxFrameHooks < 0) idxFrameHooks = pos;
                    pos++;
                }
            }
        }
        check(idxFramePlayer >= 0 && idxFrameHooks > idxFramePlayer,
            "Mc264Adapter.onFrameBegin publishes the local player before frame hooks run");

        // Verify onPlayerLeave dispatches HOOK_PLAYER_LEAVE and drains server commands BEFORE removePlayer.
        int idxDispatchLeave = -1;
        int idxDrainLeave = -1;
        int idxReturnCarried = -1;
        int idxRemovePlayer = -1;
        for (java.lang.classfile.MethodModel mm : am.methods()) {
            if (!"onPlayerLeave".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) {
                continue;
            }
            int pos = 0;
            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                    String n = ii.name().stringValue();
                    if ("dispatchIfActive".equals(n) && idxDispatchLeave < 0) idxDispatchLeave = pos;
                    if ("drainServerCommandsForActor".equals(n) && idxDrainLeave < 0) idxDrainLeave = pos;
                    if ("returnCarriedInventoryMenuItem".equals(n) && idxReturnCarried < 0) idxReturnCarried = pos;
                    if ("removePlayer".equals(n) && "com/marrow/hostcore/PlayerInvSync".equals(ii.owner().asInternalName())) {
                        idxRemovePlayer = pos;
                    }
                    pos++;
                }
            }
        }
        check(idxDispatchLeave >= 0 && idxDrainLeave > idxDispatchLeave
                && idxReturnCarried > idxDrainLeave && idxRemovePlayer > idxReturnCarried,
            "Mc264Adapter.onPlayerLeave runs dispatchIfActive -> drainServerCommandsForActor -> returnCarried -> removePlayer");

        List<String> joinCalls = new ArrayList<>();
        for (java.lang.classfile.MethodModel mm : am.methods()) {
            if (!"onPlayerJoin".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) {
                continue;
            }
            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                    joinCalls.add(ii.name().stringValue());
                }
            }
        }
        int idxMirrorGate = joinCalls.indexOf("isEntityMirrorActive");
        int idxStreamJoined = joinCalls.indexOf("streamJoinedPlayer");
        check(idxMirrorGate >= 0 && idxStreamJoined > idxMirrorGate
                && joinCalls.indexOf("dispatchIfActive") > idxStreamJoined,
            "Mc264Adapter.onPlayerJoin mirrors the joining player before HOOK_PLAYER_JOIN when a mod reads the world");
        List<String> chunkGenCalls = new ArrayList<>();
        List<String> flushCalls = new ArrayList<>();
        List<String> finishCalls = new ArrayList<>();
        List<String> saveCalls = new ArrayList<>();
        for (java.lang.classfile.MethodModel mm : am.methods()) {
            List<String> calls = switch (mm.methodName().stringValue()) {
                case "runChunkGen" -> chunkGenCalls;
                case "flushPendingChunkGen" -> flushCalls;
                case "finishServerCommands" -> finishCalls;
                case "onServerSave" -> saveCalls;
                default -> null;
            };
            if (calls != null && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        calls.add(ii.name().stringValue());
                    }
                }
            }
        }
        int idxAskDraining = chunkGenCalls.indexOf("isDrainingServerCommands");
        check(idxAskDraining >= 0 && chunkGenCalls.indexOf("dispatchChunkGen") > idxAskDraining,
            "Mc264Adapter.runChunkGen waits while server commands are applied, so its writes go straight into the new chunk");
        int idxFlushDrain = flushCalls.indexOf("drainServerCommands");
        int idxFlushWaiting = flushCalls.indexOf("hasPendingServerCommands");
        int idxFlushApplied = flushCalls.indexOf("appliedServerCommands");
        int idxFlushRun = flushCalls.indexOf("runChunkGen");
        check(idxFlushDrain >= 0 && idxFlushWaiting > idxFlushDrain
                && idxFlushApplied > idxFlushWaiting && idxFlushRun > idxFlushApplied,
            "Mc264Adapter.flushPendingChunkGen applies older commands and checks the stop budget before each chunk-gen hook");
        int idxFinishDrain = finishCalls.indexOf("drainServerCommands");
        check(finishCalls.contains("hasPendingServerCommands") && idxFinishDrain >= 0
                && finishCalls.lastIndexOf("flushPendingChunkGen") > idxFinishDrain,
            "Mc264Adapter.finishServerCommands applies waiting commands and then runs the chunk-gen hooks they caused");
        int idxSaveHook = saveCalls.indexOf("onWorldSave");
        int idxSaveNested = saveCalls.indexOf("isDrainingServerCommands");
        int idxSaveFinish = saveCalls.indexOf("finishServerCommands");
        int idxSaveChunkWrites = saveCalls.indexOf("drainDeferredChunkGenWrites");
        check(idxSaveNested >= 0 && idxSaveHook > idxSaveNested && idxSaveFinish > idxSaveHook
                && idxSaveChunkWrites > idxSaveFinish
                && saveCalls.lastIndexOf("drainAllNativeDiag") > idxSaveChunkWrites,
            "Mc264Adapter.onServerSave finishes the commands and deferred chunk-gen writes of the last save hook, drains native diagnostics afterward, and a waiting /save-all does not count as that save");

        // Verify #283 chunk-gen flush runs in onBeforeServerStop (pre-save) while drop warnings/reset run in onServerStop,
        // onBeforeDestroyBlock discards the shared suppress latch (no nested-break poisoning), and onServerPlayerDie syncs.
        Set<String> beforeStopInv = new java.util.HashSet<>();
        Set<String> stopInv = new java.util.HashSet<>();
        Set<String> stopConsts = new java.util.HashSet<>();
        Set<String> dieInv = new java.util.HashSet<>();
        int consumeLatchCalls = 0;
        int consumeLatchPopped = 0;
        for (java.lang.classfile.MethodModel mm : am.methods()) {
            if (mm.code().isEmpty()) continue;
            String mn = mm.methodName().stringValue();
            boolean prevWasConsume = false;
            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                if ("onBeforeDestroyBlock".equals(mn)) {
                    if (prevWasConsume && ce instanceof java.lang.classfile.Instruction ins) {
                        if (ins.opcode() == java.lang.classfile.Opcode.POP) {
                            consumeLatchPopped++;
                        }
                        prevWasConsume = false;
                    }
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && "consumeLastBlockBreakSuppressVanillaDrops".equals(ii.name().stringValue())) {
                        consumeLatchCalls++;
                        prevWasConsume = true;
                    }
                }
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                    if ("onBeforeServerStop".equals(mn)) beforeStopInv.add(ii.name().stringValue());
                    if ("onServerStop".equals(mn)) stopInv.add(ii.name().stringValue());
                    if ("onServerPlayerDie".equals(mn)) dieInv.add(ii.name().stringValue());
                } else if ("onServerStop".equals(mn)
                    && ce instanceof java.lang.classfile.instruction.ConstantInstruction ci
                    && ci.constantValue() instanceof String s) {
                    stopConsts.add(s);
                }
            }
        }
        check(beforeStopInv.contains("finishServerCommands") && beforeStopInv.contains("drainDeferredChunkGenWrites")
                && beforeStopInv.contains("drainAllNativeDiag"),
            "Mc264Adapter.onBeforeServerStop flushes deferred chunk-gen and drains native diagnostics before saveAllChunks");
        check(!stopInv.contains("finishServerCommands") && !stopInv.contains("drainDeferredChunkGenWrites")
                && stopInv.contains("resetChunkGenState")
                && stopInv.contains("drainAllNativeDiag")
                && stopConsts.contains("CHUNK_GEN_DROPPED") && stopConsts.contains("CHUNK_GEN_WRITES_DROPPED"),
            "Mc264Adapter.onServerStop warns, resets chunk-gen state, and drains native diagnostics at exit");
        check(consumeLatchCalls == 2 && consumeLatchPopped == 2,
            "Mc264Adapter.onBeforeDestroyBlock only clears shared suppress latch without ORing it into suppress");
        check(dieInv.contains("broadcastChanges") && dieInv.contains("forceRepublishServerPlayerInventory"),
            "Mc264Adapter.onServerPlayerDie broadcasts and republishes inventory when returning carried item");

        Path blockClass = adapterClass.resolveSibling("MarrowBlock.class");
        if (Files.isRegularFile(blockClass)) {
            ClassModel bm = ClassFile.of().parse(Files.readAllBytes(blockClass));
            Set<String> names = new java.util.HashSet<>();
            Set<String> blockRefs = new java.util.HashSet<>();
            boolean stateKeyReadsWaterlogged = false;
            for (java.lang.classfile.MethodModel mm : bm.methods()) {
                String mn = mm.methodName().stringValue();
                names.add(mn);
                if (mm.code().isPresent()) {
                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                            blockRefs.add(ii.owner().asInternalName() + "." + ii.name().stringValue());
                        } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                            String ref = fi.owner().asInternalName() + "." + fi.name().stringValue();
                            blockRefs.add(ref);
                            if ("stateKeyFor".equals(mn) && ref.endsWith(".WATERLOGGED")) {
                                stateKeyReadsWaterlogged = true;
                            }
                        }
                    }
                }
            }
            check(names.contains("getShape") && names.contains("getCollisionShape") && names.contains("getOcclusionShape"),
                "MarrowBlock overrides getShape, getCollisionShape, and getOcclusionShape");
            check(names.contains("playerDestroy") && names.contains("rotate") && names.contains("mirror"),
                "MarrowBlock overrides playerDestroy, rotate, and mirror");
            check(blockRefs.contains("com/marrow/hostcore/HostCoreRuntime.shouldSuppressPlayerDestroyDrops")
                    && blockRefs.contains("net/minecraft/stats/Stats.BLOCK_MINED")
                    && blockRefs.contains("net/minecraft/server/level/ServerPlayer.causeFoodExhaustion"),
                "MarrowBlock.playerDestroy suppresses drops while keeping stats and exhaustion");
            // #948: pre-markUnsaved callbacks inside LevelChunk.setBlockState mark the section dirty
            // strictly before calling HostCoreRuntime.onBlockEvent.
            byte[] blockBytes = Files.readAllBytes(blockClass);
            check(invokesBefore(blockBytes, "onPlace",
                    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)V",
                    "com/marrow/mc264/Mc264Adapter.markServerSectionDirty",
                    "com/marrow/hostcore/HostCoreRuntime.onBlockEvent"),
                "MarrowBlock.onPlace marks server section dirty before onBlockEvent (#948)");
            check(invokesBefore(blockBytes, "affectNeighborsAfterRemoval",
                    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Z)V",
                    "com/marrow/mc264/Mc264Adapter.markServerSectionDirty",
                    "com/marrow/hostcore/HostCoreRuntime.onBlockEvent"),
                "MarrowBlock.affectNeighborsAfterRemoval marks server section dirty before onBlockEvent (#948)");
            // #960: MarrowBlock gates redstone mirror publishes on isWorldReadActive and uses
            // publishRedstoneSignalIfChanged so unpowered/unchanged blocks do not fill the ring.
            String onPlaceDesc = "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)V";
            String removeDesc = "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Z)V";
            String neighborDesc = "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;Z)V";
            check(invokesBefore(blockBytes, "onPlace", onPlaceDesc,
                    "com/marrow/hostcore/HostCoreRuntime.isWorldReadActive",
                    "com/marrow/hostcore/HostCoreRuntime.publishRedstoneSignalIfChanged"),
                "MarrowBlock.onPlace gates publishRedstoneSignalIfChanged on isWorldReadActive (#960)");
            check(!methodInvokes(blockBytes, "onPlace", onPlaceDesc)
                    .contains("com/marrow/hostcore/HostCoreRuntime.publishRedstoneSignal"),
                "MarrowBlock.onPlace does not unconditionally call publishRedstoneSignal (#960)");
            check(invokesBefore(blockBytes, "neighborChanged", neighborDesc,
                    "com/marrow/hostcore/HostCoreRuntime.isWorldReadActive",
                    "com/marrow/hostcore/HostCoreRuntime.publishRedstoneSignalIfChanged"),
                "MarrowBlock.neighborChanged gates publishRedstoneSignalIfChanged on isWorldReadActive (#960)");
            check(!methodInvokes(blockBytes, "neighborChanged", neighborDesc)
                    .contains("com/marrow/hostcore/HostCoreRuntime.publishRedstoneSignal"),
                "MarrowBlock.neighborChanged does not unconditionally call publishRedstoneSignal (#960)");
            check(invokesBefore(blockBytes, "affectNeighborsAfterRemoval", removeDesc,
                    "com/marrow/hostcore/HostCoreRuntime.isWorldReadActive",
                    "com/marrow/hostcore/HostCoreRuntime.publishRedstoneSignalIfChanged"),
                "MarrowBlock.affectNeighborsAfterRemoval gates publishRedstoneSignalIfChanged on isWorldReadActive (#960)");
            check(!stateKeyReadsWaterlogged,
                "MarrowBlock.stateKeyFor excludes STATE_WATERLOGGED to avoid MSH2 connection-arm collisions");
        }
        {
            // #948: Mc264Adapter wires/unwires BlockEventMirrorFlusher and flushes on the server thread.
            Set<String> instInv = methodInvokes(adapterBytes, "install", "()V");
            Set<String> uninstInv = methodInvokes(adapterBytes, "uninstall", "()V");
            Set<String> syncRsInv = methodInvokes(adapterBytes, "syncWatchedRedstone", "()V");
            check(syncRsInv.contains("com/marrow/hostcore/HostCoreRuntime.isWorldReadActive")
                    && syncRsInv.contains("com/marrow/hostcore/HostCoreRuntime.publishRedstoneSignal")
                    && syncRsInv.contains("com/marrow/hostcore/HostCoreRuntime.publishRedstoneSignalIfChanged"),
                "Mc264Adapter.syncWatchedRedstone gates on isWorldReadActive and splits fresh vs steady sync (#960)");
            check(uninstInv.contains("com/marrow/hostcore/HostCoreRuntime.clearRedstoneMirror"),
                "Mc264Adapter.uninstall clears redstone mirror state (#960)");
            check(instInv.contains("com/marrow/hostcore/HostCoreRuntime.setBlockEventMirrorFlusher"),
                "Mc264Adapter.install registers BlockEventMirrorFlusher (#948)");
            check(uninstInv.contains("com/marrow/hostcore/HostCoreRuntime.setBlockEventMirrorFlusher"),
                "Mc264Adapter.uninstall clears BlockEventMirrorFlusher (#948)");
            Set<String> flushInv = methodInvokes(adapterBytes, "flushMirrorBeforeBlockEvent", "(IIJ)V");
            check(flushInv.contains("com/marrow/mc264/Mc264Adapter.isOnServerThread")
                    && flushInv.contains("com/marrow/hostcore/WorldEventGate.unpackX")
                    && flushInv.contains("com/marrow/hostcore/WorldEventGate.unpackY")
                    && flushInv.contains("com/marrow/hostcore/WorldEventGate.unpackZ")
                    && flushInv.contains("com/marrow/hostcore/ChunkIngestQueue.isColumnLoaded")
                    && flushInv.contains("com/marrow/hostcore/ChunkIngestQueue.hasPendingSectionOrPriority")
                    && flushInv.contains("com/marrow/hostcore/ChunkIngestQueue.flushSectionAndPriorityNow"),
                "Mc264Adapter.flushMirrorBeforeBlockEvent checks server thread and flushes target+priority (#948)");
            Path basesClass = adapterClass.resolveSibling("MarrowBlockBases.class");
            if (Files.isRegularFile(basesClass)) {
                byte[] basesBytes = Files.readAllBytes(basesClass);
                check(invokesBefore(basesBytes, "fireRemoved",
                        "(Lcom/marrow/hostcore/HostCoreRuntime;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                        "com/marrow/mc264/Mc264Adapter.markServerSectionDirty",
                        "com/marrow/hostcore/HostCoreRuntime.onBlockEvent"),
                    "MarrowBlockBases.fireRemoved marks server section dirty before onBlockEvent (#948)");
            }
            Path blockOpsClass = adapterClass.resolveSibling("Mc264BlockOps.class");
            if (Files.isRegularFile(blockOpsClass)) {
                byte[] blockOpsBytes = Files.readAllBytes(blockOpsClass);
                check(invokesBefore(blockOpsBytes, "onBeforeRemoveBlockEntity",
                        "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;)V",
                        "com/marrow/mc264/Mc264Adapter.markServerSectionDirty",
                        "com/marrow/hostcore/HostCoreRuntime.onBlockEvent"),
                    "Mc264BlockOps.onBeforeRemoveBlockEntity marks server section dirty before onBlockEvent (#948)");
                check(methodInvokes(blockOpsBytes, "onBeforeRemoveBlockEntity",
                        "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;)V")
                        .contains("com/marrow/hostcore/HostCoreRuntime.isInBlockPlaceRollback"),
                    "Mc264BlockOps.onBeforeRemoveBlockEntity skips rollback removals (#954)");
            }
            Path lifecycleClass = adapterClass.resolveSibling("Mc264BlockLifecycle.class");
            if (Files.isRegularFile(lifecycleClass)) {
                byte[] lcBytes = Files.readAllBytes(lifecycleClass);
                check(invokesBefore(lcBytes, "emitOpenChangedIfFlipped",
                        "(Lcom/marrow/hostcore/HostCoreRuntime;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;ILnet/minecraft/world/entity/Entity;)V",
                        "com/marrow/mc264/Mc264Adapter.markServerSectionDirty",
                        "com/marrow/mc264/Mc264BlockLifecycle.dispatchOpenChanged"),
                    "Mc264BlockLifecycle.emitOpenChangedIfFlipped marks server section dirty before dispatchOpenChanged (#1089)");
            }
            // #954: Mc264Adapter, MarrowBlock, and MarrowBlockBases wire block-place cancel rollback.
            ClassModel adm = ClassFile.of().parse(adapterBytes);
            boolean hasIsCancelled = adm.methods().stream().anyMatch(mm ->
                "isCurrentBlockItemPlaceCancelled".equals(mm.methodName().stringValue())
                    && "()Z".equals(mm.methodType().stringValue())
                    && mm.flags().has(java.lang.reflect.AccessFlag.PUBLIC)
                    && mm.flags().has(java.lang.reflect.AccessFlag.STATIC));
            check(hasIsCancelled, "Mc264Adapter exposes public static isCurrentBlockItemPlaceCancelled()Z (#954)");
            Set<String> rbInv = methodInvokes(adapterBytes, "rollbackIfCurrentBlockItemPlaceCancelled",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/context/BlockPlaceContext;)V");
            check(rbInv.contains("com/marrow/hostcore/HostCoreRuntime.enterBlockPlaceRollback")
                    && rbInv.contains("com/marrow/hostcore/HostCoreRuntime.exitBlockPlaceRollback")
                    && rbInv.contains("com/marrow/mc264/Mc264Adapter.markServerSectionDirty")
                    && rbInv.contains("com/marrow/hostcore/HostCoreRuntime.releaseCancelledBlockPlace")
                    && rbInv.contains("com/marrow/mc264/Mc264Adapter.flushMirrorBeforeBlockEvent")
                    && rbInv.contains("net/minecraft/network/protocol/game/ClientboundBlockUpdatePacket.<init>")
                    && rbInv.contains("net/minecraft/world/inventory/InventoryMenu.sendAllDataToRemote"),
                "Mc264Adapter.rollbackIfCurrentBlockItemPlaceCancelled restores, syncs mirror, releases dedup, and resyncs client (#954)");
            if (Files.isRegularFile(blockClass)) {
                byte[] blockBytes = Files.readAllBytes(blockClass);
                String spbDesc = "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;)V";
                check(invokesBefore(blockBytes, "setPlacedBy", spbDesc,
                        "com/marrow/mc264/Mc264Adapter.freezeBlockItemPlaceCapture",
                        "com/marrow/hostcore/HostCoreRuntime.onBlockEvent")
                        && invokesBefore(blockBytes, "setPlacedBy", spbDesc,
                            "com/marrow/hostcore/HostCoreRuntime.onBlockEvent",
                            "com/marrow/mc264/Mc264Adapter.markBlockItemPlaceCancelled"),
                    "MarrowBlock.setPlacedBy freezes capture before onBlockEvent and records cancel after (#954)");
                check(methodInvokes(blockBytes, "affectNeighborsAfterRemoval",
                        "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Z)V")
                        .contains("com/marrow/hostcore/HostCoreRuntime.isInBlockPlaceRollback"),
                    "MarrowBlock.affectNeighborsAfterRemoval guards EV_BLOCK_BREAK on rollback (#954)");
            }
            if (Files.isRegularFile(basesClass)) {
                byte[] basesBytes = Files.readAllBytes(basesClass);
                String fpDesc = "(Lcom/marrow/hostcore/HostCoreRuntime;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;)Z";
                check(invokesBefore(basesBytes, "firePlaced", fpDesc,
                        "com/marrow/mc264/Mc264Adapter.freezeBlockItemPlaceCapture",
                        "com/marrow/hostcore/HostCoreRuntime.onBlockEvent")
                        && invokesBefore(basesBytes, "firePlaced", fpDesc,
                            "com/marrow/hostcore/HostCoreRuntime.onBlockEvent",
                            "com/marrow/mc264/Mc264Adapter.markBlockItemPlaceCancelled"),
                    "MarrowBlockBases.firePlaced freezes capture before onBlockEvent and records cancel after (#954)");
                check(methodInvokes(basesBytes, "fireRemoved",
                        "(Lcom/marrow/hostcore/HostCoreRuntime;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V")
                        .contains("com/marrow/hostcore/HostCoreRuntime.isInBlockPlaceRollback"),
                    "MarrowBlockBases.fireRemoved guards EV_BLOCK_BREAK on rollback (#954)");
            }
        }

        Path blockItemClass = adapterClass.resolveSibling("MarrowBlockItem.class");
        if (Files.isRegularFile(blockItemClass)) {
            ClassModel bim = ClassFile.of().parse(Files.readAllBytes(blockItemClass));
            Set<String> names = new java.util.HashSet<>();
            for (java.lang.classfile.MethodModel mm : bim.methods()) {
                names.add(mm.methodName().stringValue());
            }
            check(names.contains("place") && names.contains("useOn") && names.contains("consumePendingClickedFace"),
                "MarrowBlockItem captures clicked face in place()");
        }

        Path itemClass = adapterClass.resolveSibling("MarrowItem.class");
        if (Files.isRegularFile(itemClass)) {
            ClassModel im = ClassFile.of().parse(Files.readAllBytes(itemClass));
            Set<String> itemRefs = new java.util.HashSet<>();
            for (java.lang.classfile.MethodModel mm : im.methods()) {
                mm.code().ifPresent(code -> {
                    for (java.lang.classfile.CodeElement ce : code) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                            itemRefs.add(ii.name().stringValue());
                        }
                    }
                });
            }
            check(itemRefs.contains("recordHandledItemUseOn") && itemRefs.contains("consumeHandledItemUseOn"),
                "MarrowItem latches handled useOn and suppresses duplicate use()");
            check(itemRefs.contains("sendAllDataToRemote"),
                "MarrowItem resyncs inventoryMenu when HOOK_ITEM_ACTION handles use/useOn");
        }

        // Verify Mc264MobRenderer.newProvider and Mc264FluidsClient.newPlainNoopRendererProvider
        // allocate fresh provider instances (no cached singleton field and no invokedynamic).
        for (String[] spec : new String[][] {
            { "Mc264MobRenderer.class", "newProvider", "com/marrow/mc264/Mc264MobRenderer$Provider" },
            { "Mc264FluidsClient.class", "newPlainNoopRendererProvider", "com/marrow/mc264/Mc264FluidsClient$PlainNoopRendererProvider" }
        }) {
            Path clsPath = adapterClass.resolveSibling(spec[0]);
            ClassModel cm = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(clsPath));
            boolean factoryAllocatesFresh = false;
            boolean factoryReadsStaticOrIndy = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (spec[1].equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.NewObjectInstruction noi
                            && spec[2].equals(noi.className().asInternalName())) {
                            factoryAllocatesFresh = true;
                        } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction
                            || ce instanceof java.lang.classfile.instruction.InvokeDynamicInstruction) {
                            factoryReadsStaticOrIndy = true;
                        }
                    }
                }
            }
            check(factoryAllocatesFresh && !factoryReadsStaticOrIndy,
                spec[0] + "." + spec[1] + " allocates a fresh " + spec[2] + " with no static cache");
        }

        // #170 runtime identity check: instantiate the real provider class twice against 26.4.1's
        // EntityRendererProvider interface without triggering unrelated Mc264Adapter.<clinit> deps.
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp != null && !cp.isBlank()) {
            List<java.net.URL> urls = new ArrayList<>();
            Path agentJar = Path.of("host", "build", "marrow-agent-core.jar");
            if (Files.isRegularFile(agentJar)) {
                urls.add(agentJar.toUri().toURL());
            }
            for (String part : cp.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
                if (!part.isBlank()) {
                    Path p = Path.of(part.trim());
                    if (Files.exists(p)) {
                        urls.add(p.toUri().toURL());
                    }
                }
            }
            try (java.net.URLClassLoader cl = new java.net.URLClassLoader(
                urls.toArray(java.net.URL[]::new), ClassLoader.getPlatformClassLoader())) {
                Class<?> iface = Class.forName(
                    "net.minecraft.client.renderer.entity.EntityRendererProvider", true, cl);
                Class<?> provCls = Class.forName(
                    "com.marrow.mc264.Mc264Adapter$MarrowNoopRendererProvider", true, cl);
                java.lang.reflect.Constructor<?> ctor = provCls.getDeclaredConstructor();
                ctor.setAccessible(true);
                Object p1 = ctor.newInstance();
                Object p2 = ctor.newInstance();
                check(iface.isInstance(p1) && iface.isInstance(p2) && p1 != p2,
                    "MarrowNoopRendererProvider produces distinct EntityRendererProvider instances (p1 != p2)");
            }
        }
    }

    private static final class ByteMapClassLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        ByteMapClassLoader(Map<String, byte[]> classes, ClassLoader parent) {
            super(parent);
            this.classes = classes;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    byte[] raw = classes.get(name);
                    if (raw == null && "com.marrow.mc264.MarrowSeatedEntity".equals(name)
                        && classes.containsKey("com.marrow.mc264.MarrowEntity")) {
                        try (var in = getParent().getResourceAsStream("com/marrow/mc264/MarrowSeatedEntity.class")) {
                            if (in != null) raw = in.readAllBytes();
                        } catch (java.io.IOException ignored) {}
                    }
                    if (raw != null) {
                        loaded = defineClass(name, raw, 0, raw.length);
                    } else {
                        loaded = super.loadClass(name, false);
                    }
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        }
    }

    private static void putSynchedDataStubs(Map<String, byte[]> map) {
        String pkg = "net/minecraft/network/syncher/";
        ClassDesc cdData = ClassDesc.ofInternalName(pkg + "SynchedEntityData");
        ClassDesc cdSerializers = ClassDesc.ofInternalName(pkg + "EntityDataSerializers");
        ClassDesc cdSerializer = ClassDesc.ofInternalName(pkg + "EntityDataSerializer");
        ClassDesc cdAccessor = ClassDesc.ofInternalName(pkg + "EntityDataAccessor");
        ClassFile cf = ClassFile.of();
        for (String name : List.of("SynchedEntityData$Builder", "EntityDataAccessor", "EntityDataSerializer")) {
            map.put((pkg + name).replace('/', '.'), cf.build(ClassDesc.ofInternalName(pkg + name), cb -> cb.withFlags(ClassFile.ACC_PUBLIC)));
        }
        map.put((pkg + "EntityDataSerializers").replace('/', '.'), cf.build(cdSerializers, cb ->
            cb.withField("LONG", cdSerializer, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC)));
        map.put((pkg + "SynchedEntityData").replace('/', '.'), cf.build(cdData, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("defineId", MethodTypeDesc.of(cdAccessor, ConstantDescs.CD_Class, cdSerializer),
                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, c -> c.aconst_null().areturn());
            cb.withMethodBody("get", MethodTypeDesc.of(ConstantDescs.CD_Object, cdAccessor),
                ClassFile.ACC_PUBLIC, c -> c.aconst_null().areturn());
            cb.withMethodBody("set", MethodTypeDesc.of(ConstantDescs.CD_void, cdAccessor, ConstantDescs.CD_Object),
                ClassFile.ACC_PUBLIC, c -> c.return_());
        }));
    }

    private static Map<String, byte[]> buildNonSaveableMountStubs() {
        int pub = ClassFile.ACC_PUBLIC;
        int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        int iface = ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT;
        ClassDesc cdEntityType = ClassDesc.ofInternalName(Mc264Hooks.CLS_ENTITY_TYPE);
        ClassDesc cdEntity = ClassDesc.ofInternalName(Mc264Hooks.CLS_ENTITY);
        ClassDesc cdPathfinder = ClassDesc.ofInternalName("net/minecraft/world/entity/PathfinderMob");
        ClassDesc cdPlayer = ClassDesc.ofInternalName(Mc264Hooks.CLS_PLAYER);
        ClassDesc cdServerPlayer = ClassDesc.ofInternalName(Mc264Hooks.CLS_SERVER_PLAYER);
        ClassDesc cdLevel = ClassDesc.ofInternalName("net/minecraft/world/level/Level");
        ClassDesc cdValueOut = ClassDesc.ofInternalName("net/minecraft/world/level/storage/ValueOutput");
        ClassDesc cdTagValueOut = ClassDesc.ofInternalName("net/minecraft/world/level/storage/TagValueOutput");
        ClassDesc cdProblem = ClassDesc.ofInternalName("net/minecraft/util/ProblemReporter");
        ClassDesc cdHolderProv = ClassDesc.ofInternalName("net/minecraft/core/HolderGetter$Provider");
        ClassDesc cdRegAccess = ClassDesc.ofInternalName("net/minecraft/core/RegistryAccess");
        ClassDesc cdTag = ClassDesc.ofInternalName("net/minecraft/nbt/Tag");
        ClassDesc cdCompound = ClassDesc.ofInternalName("net/minecraft/nbt/CompoundTag");
        ClassDesc cdListTag = ClassDesc.ofInternalName("net/minecraft/nbt/ListTag");
        ClassDesc cdChunkEntities = ClassDesc.ofInternalName("net/minecraft/world/level/entity/ChunkEntities");
        ClassDesc cdEntityStorage = ClassDesc.ofInternalName(Mc264Hooks.CLS_ENTITY_STORAGE);
        ClassDesc cdIntResult = ClassDesc.ofInternalName("net/minecraft/world/InteractionResult");
        ClassDesc cdIntSuccess = ClassDesc.ofInternalName("net/minecraft/world/InteractionResult$Success");
        ClassDesc cdList = ClassDesc.of("java.util.List");
        ClassDesc cdArrayList = ClassDesc.of("java.util.ArrayList");
        ClassDesc cdHashMap = ClassDesc.of("java.util.HashMap");
        ClassDesc cdStream = ClassDesc.of("java.util.stream.Stream");
        ClassDesc cdUuid = ClassDesc.of("java.util.UUID");

        ClassFile cf = ClassFile.of();
        Map<String, byte[]> map = new HashMap<>();
        putSynchedDataStubs(map);

        map.put("net.minecraft.world.level.Level", cf.build(cdLevel, cb -> {
            cb.withFlags(pub);
            cb.withField("clientSide", ConstantDescs.CD_boolean, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("(Z)V"), pub, c -> {
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V"));
                c.aload(0).iload(1).putfield(cdLevel, "clientSide", ConstantDescs.CD_boolean);
                c.return_();
            });
            cb.withMethodBody("isClientSide", MethodTypeDesc.ofDescriptor("()Z"), pub, c ->
                c.aload(0).getfield(cdLevel, "clientSide", ConstantDescs.CD_boolean).ireturn());
        }));

        map.put("net.minecraft.world.entity.EntityType", cf.build(cdEntityType, cb -> {
            cb.withFlags(pub);
            cb.withField("serialize", ConstantDescs.CD_boolean, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("(Z)V"), pub, c -> {
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V"));
                c.aload(0).iload(1).putfield(cdEntityType, "serialize", ConstantDescs.CD_boolean);
                c.return_();
            });
            cb.withMethodBody("canSerialize", MethodTypeDesc.ofDescriptor("()Z"), pub, c ->
                c.aload(0).getfield(cdEntityType, "serialize", ConstantDescs.CD_boolean).ireturn());
        }));

        map.put("net.minecraft.core.HolderGetter$Provider", cf.build(cdHolderProv, cb -> cb.withFlags(iface)));
        map.put("net.minecraft.core.RegistryAccess", cf.build(cdRegAccess, cb -> {
            cb.withFlags(iface);
            cb.withInterfaceSymbols(cdHolderProv);
        }));
        map.put("net.minecraft.util.ProblemReporter", cf.build(cdProblem, cb -> {
            cb.withFlags(iface);
            cb.withField("DISCARDING", cdProblem, pubStatic | ClassFile.ACC_FINAL);
        }));
        map.put("net.minecraft.world.InteractionResult", cf.build(cdIntResult, cb -> {
            cb.withFlags(iface);
            cb.withField("SUCCESS", cdIntSuccess, pubStatic | ClassFile.ACC_FINAL);
        }));
        map.put("net.minecraft.world.InteractionResult$Success", cf.build(cdIntSuccess, cb -> {
            cb.withFlags(pub);
            cb.withInterfaceSymbols(cdIntResult);
        }));
        for (String emptyCls : List.of(
            "net/minecraft/world/entity/EntityDimensions",
            "net/minecraft/world/phys/Vec3",
            "net/minecraft/world/InteractionHand"
        )) {
            map.put(emptyCls.replace('/', '.'), cf.build(ClassDesc.ofInternalName(emptyCls), cb -> cb.withFlags(pub)));
        }
        map.put("net.minecraft.world.level.storage.ValueInput", cf.build(
            ClassDesc.ofInternalName("net/minecraft/world/level/storage/ValueInput"), cb -> cb.withFlags(iface)));
        map.put("net.minecraft.nbt.Tag", cf.build(cdTag, cb -> cb.withFlags(iface)));
        map.put("net.minecraft.nbt.CompoundTag", cf.build(cdCompound, cb -> {
            cb.withFlags(pub);
            cb.withInterfaceSymbols(cdTag);
            cb.withField("id", ConstantDescs.CD_String, pub);
            cb.withField("entries", cdHashMap, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), pub, c -> {
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V"));
                c.aload(0).new_(cdHashMap).dup()
                    .invokespecial(cdHashMap, "<init>", MethodTypeDesc.ofDescriptor("()V"))
                    .putfield(cdCompound, "entries", cdHashMap);
                c.return_();
            });
            cb.withMethodBody("put", MethodTypeDesc.of(cdTag, ConstantDescs.CD_String, cdTag), pub, c ->
                c.aload(0).getfield(cdCompound, "entries", cdHashMap)
                    .aload(1).aload(2)
                    .invokevirtual(cdHashMap, "put",
                        MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object, ConstantDescs.CD_Object))
                    .checkcast(cdTag).areturn());
        }));
        map.put("net.minecraft.nbt.ListTag", cf.build(cdListTag, cb -> {
            cb.withFlags(pub);
            cb.withSuperclass(cdArrayList);
            cb.withInterfaceSymbols(cdTag);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), pub, c ->
                c.aload(0).invokespecial(cdArrayList, "<init>", MethodTypeDesc.ofDescriptor("()V")).return_());
        }));
        map.put("net.minecraft.world.level.storage.ValueOutput", cf.build(cdValueOut, cb -> cb.withFlags(iface)));
        map.put("net.minecraft.world.level.storage.TagValueOutput", cf.build(cdTagValueOut, cb -> {
            cb.withFlags(pub);
            cb.withInterfaceSymbols(cdValueOut);
            cb.withField("tag", cdCompound, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), pub, c -> {
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V"));
                c.aload(0).new_(cdCompound).dup()
                    .invokespecial(cdCompound, "<init>", MethodTypeDesc.ofDescriptor("()V"))
                    .putfield(cdTagValueOut, "tag", cdCompound);
                c.return_();
            });
            cb.withMethodBody("createWithContext",
                MethodTypeDesc.of(cdTagValueOut, cdProblem, cdHolderProv), pubStatic, c ->
                    c.new_(cdTagValueOut).dup()
                        .invokespecial(cdTagValueOut, "<init>", MethodTypeDesc.ofDescriptor("()V"))
                        .areturn());
            cb.withMethodBody("buildResult", MethodTypeDesc.of(cdCompound), pub, c ->
                c.aload(0).getfield(cdTagValueOut, "tag", cdCompound).areturn());
        }));
        map.put("net.minecraft.world.level.entity.ChunkEntities", cf.build(cdChunkEntities, cb -> {
            cb.withFlags(pub);
            cb.withField("entities", cdList, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdList), pub, c -> {
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V"));
                c.aload(0).aload(1).putfield(cdChunkEntities, "entities", cdList);
                c.return_();
            });
            cb.withMethodBody("getEntities", MethodTypeDesc.of(cdStream), pub, c ->
                c.aload(0).getfield(cdChunkEntities, "entities", cdList)
                    .invokeinterface(cdList, "stream", MethodTypeDesc.of(cdStream)).areturn());
        }));

        // Synthetic Entity matching the 26.4.1 startRiding / save / shouldBeSaved / passenger contract.
        ClassDesc cdSynchedData = ClassDesc.ofInternalName("net/minecraft/network/syncher/SynchedEntityData");
        map.put("net.minecraft.world.entity.Entity", cf.build(cdEntity, cb -> {
            cb.withFlags(pub);
            cb.withField("nextId", ConstantDescs.CD_int, pubStatic);
            cb.withField("id", ConstantDescs.CD_int, pub);
            cb.withField("label", ConstantDescs.CD_String, pub);
            cb.withField("type", cdEntityType, pub);
            cb.withField("level", cdLevel, pub);
            cb.withField("vehicle", cdEntity, pub);
            cb.withField("passengers", cdArrayList, pub);
            cb.withField("entityData", cdSynchedData, ClassFile.ACC_PROTECTED);
            cb.withField("needsSync", ConstantDescs.CD_boolean, pub);
            cb.withField("removed", ConstantDescs.CD_boolean, pub);
            cb.withField("sneaking", ConstantDescs.CD_boolean, pub);
            cb.withField("saveCalls", ConstantDescs.CD_int, pub);
            cb.withField("stopRidingCalls", ConstantDescs.CD_int, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntityType, cdLevel), pub, c -> {
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V"));
                c.getstatic(cdEntity, "nextId", ConstantDescs.CD_int).iconst_1().iadd().dup()
                    .putstatic(cdEntity, "nextId", ConstantDescs.CD_int).istore(3);
                c.aload(0).iload(3).putfield(cdEntity, "id", ConstantDescs.CD_int);
                c.aload(0).aload(1).putfield(cdEntity, "type", cdEntityType);
                c.aload(0).aload(2).putfield(cdEntity, "level", cdLevel);
                c.aload(0).new_(cdArrayList).dup()
                    .invokespecial(cdArrayList, "<init>", MethodTypeDesc.ofDescriptor("()V"))
                    .putfield(cdEntity, "passengers", cdArrayList);
                c.return_();
            });
            cb.withMethodBody("getId", MethodTypeDesc.ofDescriptor("()I"), pub, c ->
                c.aload(0).getfield(cdEntity, "id", ConstantDescs.CD_int).ireturn());
            cb.withMethodBody("getUUID", MethodTypeDesc.of(cdUuid), pub, c -> c.aconst_null().areturn());
            cb.withMethodBody("getVehicle", MethodTypeDesc.of(cdEntity), pub, c ->
                c.aload(0).getfield(cdEntity, "vehicle", cdEntity).areturn());
            cb.withMethodBody("getPassengers", MethodTypeDesc.of(cdList), pub, c ->
                c.aload(0).getfield(cdEntity, "passengers", cdArrayList).areturn());
            cb.withMethodBody("isVehicle", MethodTypeDesc.ofDescriptor("()Z"), pub, c -> {
                var nonEmpty = c.newLabel();
                c.aload(0).getfield(cdEntity, "passengers", cdArrayList)
                    .invokevirtual(cdArrayList, "isEmpty", MethodTypeDesc.ofDescriptor("()Z"))
                    .ifeq(nonEmpty).iconst_0().ireturn().labelBinding(nonEmpty).iconst_1().ireturn();
            });
            cb.withMethodBody("isPassenger", MethodTypeDesc.ofDescriptor("()Z"), pub, c -> {
                var yes = c.newLabel();
                c.aload(0).getfield(cdEntity, "vehicle", cdEntity)
                    .ifnonnull(yes).iconst_0().ireturn().labelBinding(yes).iconst_1().ireturn();
            });
            cb.withMethodBody("isRemoved", MethodTypeDesc.ofDescriptor("()Z"), pub, c ->
                c.aload(0).getfield(cdEntity, "removed", ConstantDescs.CD_boolean).ireturn());
            cb.withMethodBody("isShiftKeyDown", MethodTypeDesc.ofDescriptor("()Z"), pub, c ->
                c.aload(0).getfield(cdEntity, "sneaking", ConstantDescs.CD_boolean).ireturn());
            cb.withMethodBody("isInRain", MethodTypeDesc.ofDescriptor("()Z"), pub, c -> c.iconst_0().ireturn());
            cb.withMethodBody("isInWall", MethodTypeDesc.ofDescriptor("()Z"), pub, c -> c.iconst_0().ireturn());
            cb.withMethodBody("getGravity", MethodTypeDesc.ofDescriptor("()D"), pub | ClassFile.ACC_FINAL,
                c -> c.dconst_0().dreturn());
            cb.withMethodBody("resetFallDistance", MethodTypeDesc.ofDescriptor("()V"), pub, c -> c.return_());
            cb.withMethodBody("checkFallDamage",
                MethodTypeDesc.ofDescriptor("(ZLnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)V"),
                ClassFile.ACC_PROTECTED,
                c -> c.aload(0).invokevirtual(cdEntity, "resetFallDistance", MethodTypeDesc.ofDescriptor("()V")).return_());
            cb.withMethodBody("level", MethodTypeDesc.of(cdLevel), pub, c ->
                c.aload(0).getfield(cdEntity, "level", cdLevel).areturn());
            cb.withMethodBody("registryAccess", MethodTypeDesc.of(cdRegAccess), pub, c -> c.aconst_null().areturn());
            cb.withMethodBody("positionRider", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntity), pub, c -> c.return_());
            cb.withMethodBody("canAddPassenger", MethodTypeDesc.of(ConstantDescs.CD_boolean, cdEntity),
                ClassFile.ACC_PROTECTED, c -> c.iconst_1().ireturn());
            cb.withMethodBody("addPassenger", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntity),
                ClassFile.ACC_PROTECTED, c ->
                    c.aload(0).getfield(cdEntity, "passengers", cdArrayList).aload(1)
                        .invokevirtual(cdArrayList, "add", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Z"))
                        .pop().return_());
            cb.withMethodBody("removePassenger", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntity),
                ClassFile.ACC_PROTECTED, c ->
                    c.aload(0).getfield(cdEntity, "passengers", cdArrayList).aload(1)
                        .invokevirtual(cdArrayList, "remove", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Z"))
                        .pop().return_());
            cb.withMethodBody("stopRiding", MethodTypeDesc.ofDescriptor("()V"), pub, c -> {
                var done = c.newLabel();
                c.aload(0).dup().getfield(cdEntity, "stopRidingCalls", ConstantDescs.CD_int)
                    .iconst_1().iadd().putfield(cdEntity, "stopRidingCalls", ConstantDescs.CD_int);
                c.aload(0).getfield(cdEntity, "vehicle", cdEntity).astore(1);
                c.aload(1).ifnull(done);
                c.aload(0).aconst_null().putfield(cdEntity, "vehicle", cdEntity);
                c.aload(1).aload(0).invokevirtual(cdEntity, "removePassenger",
                    MethodTypeDesc.of(ConstantDescs.CD_void, cdEntity));
                c.labelBinding(done).return_();
            });
            cb.withMethodBody("startRiding",
                MethodTypeDesc.of(ConstantDescs.CD_boolean, cdEntity, ConstantDescs.CD_boolean, ConstantDescs.CD_boolean),
                pub, c -> {
                    var okSer = c.newLabel();
                    var okGate = c.newLabel();
                    var fail = c.newLabel();
                    var notRiding = c.newLabel();
                    // Mirrors 26.4.1: if (!this.level().isClientSide() && !vehicle.type.canSerialize()) return false;
                    c.aload(0).invokevirtual(cdEntity, "level", MethodTypeDesc.of(cdLevel))
                        .invokevirtual(cdLevel, "isClientSide", MethodTypeDesc.ofDescriptor("()Z"))
                        .ifne(okSer);
                    c.aload(1).getfield(cdEntity, "type", cdEntityType)
                        .invokevirtual(cdEntityType, "canSerialize", MethodTypeDesc.ofDescriptor("()Z"))
                        .ifne(okSer);
                    c.iconst_0().ireturn();
                    c.labelBinding(okSer);
                    c.iload(2).ifne(okGate);
                    c.aload(0).invokevirtual(cdEntity, "isShiftKeyDown", MethodTypeDesc.ofDescriptor("()Z"))
                        .ifne(fail);
                    c.aload(1).aload(0).invokevirtual(cdEntity, "canAddPassenger",
                        MethodTypeDesc.of(ConstantDescs.CD_boolean, cdEntity)).ifne(okGate);
                    c.labelBinding(fail).iconst_0().ireturn();
                    c.labelBinding(okGate);
                    c.aload(0).invokevirtual(cdEntity, "isPassenger", MethodTypeDesc.ofDescriptor("()Z"))
                        .ifeq(notRiding);
                    c.aload(0).invokevirtual(cdEntity, "stopRiding", MethodTypeDesc.ofDescriptor("()V"));
                    c.labelBinding(notRiding);
                    c.aload(0).aload(1).putfield(cdEntity, "vehicle", cdEntity);
                    c.aload(1).aload(0).invokevirtual(cdEntity, "addPassenger",
                        MethodTypeDesc.of(ConstantDescs.CD_void, cdEntity));
                    c.iconst_1().ireturn();
                });
            cb.withMethodBody("saveAsPassenger", MethodTypeDesc.of(ConstantDescs.CD_boolean, cdValueOut), pub, c -> {
                var no = c.newLabel();
                var skipTag = c.newLabel();
                c.aload(0).dup().getfield(cdEntity, "saveCalls", ConstantDescs.CD_int)
                    .iconst_1().iadd().putfield(cdEntity, "saveCalls", ConstantDescs.CD_int);
                c.aload(0).getfield(cdEntity, "removed", ConstantDescs.CD_boolean).ifne(no);
                c.aload(0).getfield(cdEntity, "type", cdEntityType)
                    .invokevirtual(cdEntityType, "canSerialize", MethodTypeDesc.ofDescriptor("()Z")).ifeq(no);
                c.aload(1).instanceOf(cdTagValueOut).ifeq(skipTag);
                c.aload(1).checkcast(cdTagValueOut).getfield(cdTagValueOut, "tag", cdCompound)
                    .aload(0).getfield(cdEntity, "label", ConstantDescs.CD_String)
                    .putfield(cdCompound, "id", ConstantDescs.CD_String);
                c.labelBinding(skipTag).iconst_1().ireturn();
                c.labelBinding(no).iconst_0().ireturn();
            });
            cb.withMethodBody("save", MethodTypeDesc.of(ConstantDescs.CD_boolean, cdValueOut), pub, c -> {
                var notPass = c.newLabel();
                c.aload(0).invokevirtual(cdEntity, "isPassenger", MethodTypeDesc.ofDescriptor("()Z")).ifeq(notPass);
                c.iconst_0().ireturn();
                c.labelBinding(notPass).aload(0).aload(1)
                    .invokevirtual(cdEntity, "saveAsPassenger", MethodTypeDesc.of(ConstantDescs.CD_boolean, cdValueOut))
                    .ireturn();
            });
            cb.withMethodBody("hasExactlyOnePlayerPassenger", MethodTypeDesc.ofDescriptor("()Z"), pub, c -> {
                var loop = c.newLabel();
                var next = c.newLabel();
                var done = c.newLabel();
                var yes = c.newLabel();
                c.iconst_0().istore(1); // count
                c.iconst_0().istore(2); // i
                c.labelBinding(loop);
                c.iload(2).aload(0).getfield(cdEntity, "passengers", cdArrayList)
                    .invokevirtual(cdArrayList, "size", MethodTypeDesc.ofDescriptor("()I")).if_icmpge(done);
                c.aload(0).getfield(cdEntity, "passengers", cdArrayList).iload(2)
                    .invokevirtual(cdArrayList, "get", MethodTypeDesc.ofDescriptor("(I)Ljava/lang/Object;"))
                    .instanceOf(cdPlayer).ifeq(next);
                c.iinc(1, 1);
                c.labelBinding(next).iinc(2, 1).goto_(loop);
                c.labelBinding(done).iload(1).iconst_1().if_icmpeq(yes).iconst_0().ireturn();
                c.labelBinding(yes).iconst_1().ireturn();
            });
            cb.withMethodBody("shouldBeSaved", MethodTypeDesc.ofDescriptor("()Z"), pub, c -> {
                var no = c.newLabel();
                var yes = c.newLabel();
                c.aload(0).getfield(cdEntity, "removed", ConstantDescs.CD_boolean).ifne(no);
                c.aload(0).invokevirtual(cdEntity, "isPassenger", MethodTypeDesc.ofDescriptor("()Z")).ifne(no);
                c.aload(0).invokevirtual(cdEntity, "isVehicle", MethodTypeDesc.ofDescriptor("()Z")).ifeq(yes);
                c.aload(0).invokevirtual(cdEntity, "hasExactlyOnePlayerPassenger", MethodTypeDesc.ofDescriptor("()Z"))
                    .ifne(no);
                c.labelBinding(yes).iconst_1().ireturn();
                c.labelBinding(no).iconst_0().ireturn();
            });
            ClassDesc cdVec3 = ClassDesc.of("net.minecraft.world.phys.Vec3");
            cb.withMethodBody("hurtClient",
                MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/damagesource/DamageSource;)Z"), pub, c ->
                    c.iconst_0().ireturn());
            cb.withMethodBody("collide", MethodTypeDesc.of(cdVec3, cdVec3), ClassFile.ACC_PRIVATE, c ->
                c.aload(1).areturn());
        }));

        map.put("net.minecraft.world.entity.PathfinderMob", cf.build(cdPathfinder, cb -> {
            cb.withFlags(pub);
            cb.withSuperclass(cdEntity);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntityType, cdLevel), pub, c ->
                c.aload(0).aload(1).aload(2)
                    .invokespecial(cdEntity, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntityType, cdLevel))
                    .return_());
        }));
        map.put("net.minecraft.world.entity.player.Player", cf.build(cdPlayer, cb -> {
            cb.withFlags(pub);
            cb.withSuperclass(cdEntity);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntityType, cdLevel), pub, c ->
                c.aload(0).aload(1).aload(2)
                    .invokespecial(cdEntity, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntityType, cdLevel))
                    .return_());
        }));
        map.put("net.minecraft.server.level.ServerPlayer", cf.build(cdServerPlayer, cb -> {
            cb.withFlags(pub);
            cb.withSuperclass(cdPlayer);
            cb.withField("rootVehicleWrites", ConstantDescs.CD_int, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntityType, cdLevel), pub, c ->
                c.aload(0).aload(1).aload(2)
                    .invokespecial(cdPlayer, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntityType, cdLevel))
                    .return_());
            cb.withMethodBody("saveParentVehicle", MethodTypeDesc.of(ConstantDescs.CD_void, cdValueOut),
                ClassFile.ACC_PRIVATE, c ->
                    c.aload(0).dup().getfield(cdServerPlayer, "rootVehicleWrites", ConstantDescs.CD_int)
                        .iconst_1().iadd().putfield(cdServerPlayer, "rootVehicleWrites", ConstantDescs.CD_int)
                        .return_());
            cb.withMethodBody("die",
                MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/damagesource/DamageSource;)V"),
                pub, c -> c.return_());
            cb.withMethodBody("initMenu",
                MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/inventory/AbstractContainerMenu;)V"),
                ClassFile.ACC_PRIVATE, c -> c.return_());
            cb.withMethodBody("doCloseContainer",
                MethodTypeDesc.of(ConstantDescs.CD_void),
                pub, c -> c.return_());
            cb.withMethodBody("startSleepInBed",
                MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/level/block/AbstractBedBlock;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/attribute/BedRule;Lnet/minecraft/core/BlockPos;)Lcom/mojang/datafixers/util/Either;"),
                pub, c -> { c.aconst_null(); c.areturn(); });
        }));
        for (String stubInternal : new String[] {
            "net/minecraft/world/level/block/AbstractBedBlock",
            "net/minecraft/world/level/block/state/BlockState",
            "net/minecraft/world/attribute/BedRule",
            "net/minecraft/core/BlockPos",
            "com/mojang/datafixers/util/Either"
        }) {
            map.putIfAbsent(stubInternal.replace('/', '.'), cf.build(
                ClassDesc.ofInternalName(stubInternal), cb -> {
                    cb.withFlags(ClassFile.ACC_PUBLIC);
                    cb.withVersion(ClassFile.JAVA_25_VERSION, 0);
                }));
        }
        map.putIfAbsent("net.minecraft.world.inventory.AbstractContainerMenu", cf.build(
            ClassDesc.ofInternalName("net/minecraft/world/inventory/AbstractContainerMenu"), cb -> {
                cb.withFlags(pub);
                cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void), pub, c ->
                    c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void)).return_());
            }));
        ClassDesc cdDamageSource = ClassDesc.ofInternalName("net/minecraft/world/damagesource/DamageSource");
        map.put("net.minecraft.world.damagesource.DamageSource", cf.build(cdDamageSource, cb -> {
            cb.withFlags(pub);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), pub, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V")).return_());
        }));
        ClassDesc cdSrvLevel = ClassDesc.ofInternalName("net/minecraft/server/level/ServerLevel");
        map.put("net.minecraft.server.level.ServerLevel", cf.build(cdSrvLevel, cb -> {
            cb.withFlags(pub);
            cb.withSuperclass(cdLevel);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), pub, c ->
                c.aload(0).iconst_0().invokespecial(cdLevel, "<init>", MethodTypeDesc.ofDescriptor("(Z)V")).return_());
        }));
        ClassDesc cdRemovalReason = ClassDesc.ofInternalName("net/minecraft/world/entity/Entity$RemovalReason");
        map.put("net.minecraft.world.entity.Entity$RemovalReason", cf.build(cdRemovalReason, cb -> {
            cb.withFlags(pub | ClassFile.ACC_FINAL);
            cb.withField("destroy", ConstantDescs.CD_boolean, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("(Z)V"), pub, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V"))
                    .aload(0).iload(1).putfield(cdRemovalReason, "destroy", ConstantDescs.CD_boolean).return_());
            cb.withMethodBody("shouldDestroy", MethodTypeDesc.ofDescriptor("()Z"), pub, c ->
                c.aload(0).getfield(cdRemovalReason, "destroy", ConstantDescs.CD_boolean).ireturn());
        }));
        map.put("net.minecraft.world.level.chunk.storage.EntityStorage", cf.build(cdEntityStorage, cb -> {
            cb.withFlags(pub);
            cb.withField("lastRoot", cdCompound, pub);
            cb.withField("seedList", cdListTag, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), pub, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V")).return_());
            cb.withMethodBody("storeEntities", MethodTypeDesc.of(ConstantDescs.CD_void, cdChunkEntities), pub, c -> {
                c.new_(cdCompound).dup().invokespecial(cdCompound, "<init>", MethodTypeDesc.ofDescriptor("()V")).astore(2);
                c.aload(2).loadConstant("Entities").aload(0).getfield(cdEntityStorage, "seedList", cdListTag)
                    .invokevirtual(cdCompound, "put", MethodTypeDesc.of(cdTag, ConstantDescs.CD_String, cdTag)).pop();
                c.aload(0).aload(2).putfield(cdEntityStorage, "lastRoot", cdCompound);
                c.return_();
            });
        }));
        return map;
    }

    private static ClassHierarchyResolver resolverForByteMap(Map<String, byte[]> map) {
        ClassHierarchyResolver fromMap = ClassHierarchyResolver.ofResourceParsing(cd -> {
            String d = cd.descriptorString();
            if (!d.startsWith("L") || !d.endsWith(";")) {
                return null;
            }
            byte[] raw = map.get(d.substring(1, d.length() - 1).replace('/', '.'));
            return raw != null ? new java.io.ByteArrayInputStream(raw) : null;
        });
        return ClassFileHooker.offlineResolver(fromMap.orElse(ClassHierarchyResolver.defaultResolver()));
    }

    private static void patchNonSaveableMountStubs(Map<String, byte[]> map, boolean dedicatedServer) {
        ClassHierarchyResolver resolver = resolverForByteMap(map);
        for (String internal : List.of(Mc264Hooks.CLS_ENTITY, Mc264Hooks.CLS_SERVER_PLAYER, Mc264Hooks.CLS_ENTITY_STORAGE)) {
            String name = internal.replace('/', '.');
            byte[] patched = Mc264Hooks.patchClass(internal, map.get(name), dedicatedServer, resolver);
            check(patched != null && patched.length > 0, "patched synthetic " + internal + " ded=" + dedicatedServer);
            List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
            check(errs.isEmpty(), "verified synthetic " + internal + " ded=" + dedicatedServer + ": " + errs);
            map.put(name, patched);
        }
    }

    private static void testNonSaveableMountHooksSynthetic() throws Exception {
        for (boolean ded : new boolean[] { true, false }) {
            Map<String, byte[]> map = buildNonSaveableMountStubs();
            patchNonSaveableMountStubs(map, ded);
            if (!ded) {
                continue;
            }
            // Minimal recording Mc264Adapter stub so hook wiring runs even without MARROW_MC264_CP.
            int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
            ClassDesc cdAd = ClassDesc.ofInternalName(Mc264Hooks.ADAPTER);
            ClassDesc cdEt = ClassDesc.ofInternalName(Mc264Hooks.CLS_ENTITY_TYPE);
            ClassDesc cdEnt = ClassDesc.ofInternalName(Mc264Hooks.CLS_ENTITY);
            ClassDesc cdSp = ClassDesc.ofInternalName(Mc264Hooks.CLS_SERVER_PLAYER);
            ClassDesc cdDs = ClassDesc.ofInternalName("net/minecraft/world/damagesource/DamageSource");
            ClassDesc cdTag = ClassDesc.ofInternalName("net/minecraft/nbt/Tag");
            ClassDesc cdCmp = ClassDesc.ofInternalName("net/minecraft/nbt/CompoundTag");
            ClassDesc cdCe = ClassDesc.ofInternalName("net/minecraft/world/level/entity/ChunkEntities");
            map.put("com.marrow.mc264.Mc264Adapter", ClassFile.of().build(cdAd, cb -> {
                cb.withFlags(ClassFile.ACC_PUBLIC);
                cb.withField("allowRide", ConstantDescs.CD_boolean, pubStatic);
                cb.withField("skipSave", ConstantDescs.CD_boolean, pubStatic);
                cb.withField("lastType", cdEt, pubStatic);
                cb.withField("lastVehicle", cdEnt, pubStatic);
                cb.withField("lastChunkEntities", cdCe, pubStatic);
                cb.withMethodBody("canEntityAcceptServerRider",
                    MethodTypeDesc.of(ConstantDescs.CD_boolean, cdEt, cdEnt), pubStatic, c -> {
                        c.aload(0).putstatic(cdAd, "lastType", cdEt);
                        c.aload(1).putstatic(cdAd, "lastVehicle", cdEnt);
                        c.getstatic(cdAd, "allowRide", ConstantDescs.CD_boolean).ireturn();
                    });
                cb.withField("lastDiedPlayer", cdSp, pubStatic);
                cb.withField("lastDeathPlayer", cdSp, pubStatic);
                cb.withField("lastDeathSource", cdDs, pubStatic);
                cb.withField("deathSawPriorDie", ConstantDescs.CD_boolean, pubStatic);
                cb.withField("lastAfterDeathPlayer", cdSp, pubStatic);
                cb.withField("lastRespawnNew", cdSp, pubStatic);
                cb.withField("lastRespawnOld", cdSp, pubStatic);
                cb.withField("lastRespawnKeep", ConstantDescs.CD_boolean, pubStatic);
                cb.withMethodBody("shouldSkipSaveParentVehicle",
                    MethodTypeDesc.of(ConstantDescs.CD_boolean, cdSp), pubStatic, c ->
                        c.getstatic(cdAd, "skipSave", ConstantDescs.CD_boolean).ireturn());
                cb.withMethodBody("onServerPlayerDie",
                    MethodTypeDesc.of(ConstantDescs.CD_void, cdSp), pubStatic, c ->
                        c.aload(0).putstatic(cdAd, "lastDiedPlayer", cdSp).return_());
                cb.withMethodBody("onPlayerDeath",
                    MethodTypeDesc.of(ConstantDescs.CD_void, cdSp, cdDs), pubStatic, c -> {
                        var noPrior = c.newLabel();
                        var done = c.newLabel();
                        c.getstatic(cdAd, "lastDiedPlayer", cdSp).ifnull(noPrior);
                        c.iconst_1().goto_(done);
                        c.labelBinding(noPrior).iconst_0();
                        c.labelBinding(done).putstatic(cdAd, "deathSawPriorDie", ConstantDescs.CD_boolean);
                        c.aload(0).putstatic(cdAd, "lastDeathPlayer", cdSp);
                        c.aload(1).putstatic(cdAd, "lastDeathSource", cdDs);
                        c.return_();
                    });
                cb.withMethodBody("onAfterPlayerDeath",
                    MethodTypeDesc.of(ConstantDescs.CD_void, cdSp), pubStatic, c ->
                        c.aload(0).putstatic(cdAd, "lastAfterDeathPlayer", cdSp).return_());
                cb.withMethodBody("onPlayerRespawn",
                    MethodTypeDesc.of(cdSp, cdSp, cdSp, ConstantDescs.CD_boolean), pubStatic, c -> {
                        c.aload(0).putstatic(cdAd, "lastRespawnNew", cdSp);
                        c.aload(1).putstatic(cdAd, "lastRespawnOld", cdSp);
                        c.iload(2).putstatic(cdAd, "lastRespawnKeep", ConstantDescs.CD_boolean);
                        c.aload(0).areturn();
                    });
                cb.withMethodBody("onStoreChunkEntities",
                    MethodTypeDesc.of(cdTag, cdCmp, ConstantDescs.CD_String, cdTag, cdCe), pubStatic, c -> {
                        c.aload(3).putstatic(cdAd, "lastChunkEntities", cdCe);
                        c.aload(0).aload(1).aload(2)
                            .invokevirtual(cdCmp, "put", MethodTypeDesc.of(cdTag, ConstantDescs.CD_String, cdTag))
                            .areturn();
                    });
            }));

            ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
            Class<?> lvlCls = cl.loadClass("net.minecraft.world.level.Level");
            Class<?> etCls = cl.loadClass("net.minecraft.world.entity.EntityType");
            Class<?> entCls = cl.loadClass("net.minecraft.world.entity.Entity");
            Class<?> spCls = cl.loadClass("net.minecraft.server.level.ServerPlayer");
            Class<?> esCls = cl.loadClass("net.minecraft.world.level.chunk.storage.EntityStorage");
            Class<?> ceCls = cl.loadClass("net.minecraft.world.level.entity.ChunkEntities");
            Class<?> ltCls = cl.loadClass("net.minecraft.nbt.ListTag");
            Class<?> voCls = cl.loadClass("net.minecraft.world.level.storage.ValueOutput");
            Class<?> adCls = cl.loadClass("com.marrow.mc264.Mc264Adapter");

            Object srvLevel = lvlCls.getConstructor(boolean.class).newInstance(false);
            Object noSaveType = etCls.getConstructor(boolean.class).newInstance(false);
            Object rider = spCls.getConstructor(etCls, lvlCls).newInstance(noSaveType, srvLevel);
            Object vehicle = entCls.getConstructor(etCls, lvlCls).newInstance(noSaveType, srvLevel);
            Method startRiding = entCls.getMethod("startRiding", entCls, boolean.class, boolean.class);

            adCls.getField("allowRide").setBoolean(null, false);
            check(Boolean.FALSE.equals(startRiding.invoke(rider, vehicle, false, true)),
                "synthetic startRiding rejects when adapter denies");
            check(adCls.getField("lastType").get(null) == noSaveType
                    && adCls.getField("lastVehicle").get(null) == vehicle,
                "synthetic startRiding passes (vehicle.type, vehicle) to canEntityAcceptServerRider");

            adCls.getField("allowRide").setBoolean(null, true);
            check(Boolean.TRUE.equals(startRiding.invoke(rider, vehicle, false, true)),
                "synthetic startRiding allows non-serializable vehicle when adapter approves");

            Method saveParent = spCls.getDeclaredMethod("saveParentVehicle", voCls);
            saveParent.setAccessible(true);
            adCls.getField("skipSave").setBoolean(null, true);
            saveParent.invoke(rider, new Object[] { null });
            check(spCls.getField("rootVehicleWrites").getInt(rider) == 0,
                "synthetic saveParentVehicle vetoed when shouldSkipSaveParentVehicle returns true");
            adCls.getField("skipSave").setBoolean(null, false);
            saveParent.invoke(rider, new Object[] { null });
            check(spCls.getField("rootVehicleWrites").getInt(rider) == 1,
                "synthetic saveParentVehicle runs when shouldSkipSaveParentVehicle returns false");

            Class<?> dsCls = cl.loadClass("net.minecraft.world.damagesource.DamageSource");
            Object dsInst = dsCls.getConstructor().newInstance();
            spCls.getMethod("die", dsCls).invoke(rider, dsInst);
            check(adCls.getField("lastDiedPlayer").get(null) == rider,
                "synthetic ServerPlayer.die invokes onServerPlayerDie");
            check(adCls.getField("deathSawPriorDie").getBoolean(null)
                    && adCls.getField("lastDeathPlayer").get(null) == rider
                    && adCls.getField("lastDeathSource").get(null) == dsInst,
                "synthetic ServerPlayer.die invokes onPlayerDeath(player, source) after onServerPlayerDie");
            check(adCls.getField("lastAfterDeathPlayer").get(null) == rider,
                "synthetic ServerPlayer.die invokes onAfterPlayerDeath(player) on exit");

            // Synthetic PlayerList.respawn verifies tailFilterReturn passes (newPlayer, oldPlayer, keepEverything).
            ClassDesc cdRr = ClassDesc.ofInternalName("net/minecraft/world/entity/Entity$RemovalReason");
            ClassDesc cdConn = ClassDesc.ofInternalName("net/minecraft/network/Connection");
            ClassDesc cdCookie = ClassDesc.ofInternalName("net/minecraft/server/network/CommonListenerCookie");
            ClassDesc cdPl = ClassDesc.ofInternalName(Mc264Hooks.CLS_PLAYER_LIST);
            map.put("net.minecraft.world.entity.Entity$RemovalReason",
                ClassFile.of().build(cdRr, cb -> cb.withFlags(ClassFile.ACC_PUBLIC)));
            map.put("net.minecraft.network.Connection",
                ClassFile.of().build(cdConn, cb -> cb.withFlags(ClassFile.ACC_PUBLIC)));
            map.put("net.minecraft.server.network.CommonListenerCookie",
                ClassFile.of().build(cdCookie, cb -> cb.withFlags(ClassFile.ACC_PUBLIC)));
            byte[] plRaw = ClassFile.of().build(cdPl, cb -> {
                cb.withFlags(ClassFile.ACC_PUBLIC);
                cb.withField("nextPlayer", cdSp, ClassFile.ACC_PUBLIC);
                cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), ClassFile.ACC_PUBLIC, c ->
                    c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V")).return_());
                cb.withMethodBody("placeNewPlayer",
                    MethodTypeDesc.of(ConstantDescs.CD_void, cdConn, cdSp, cdCookie), ClassFile.ACC_PUBLIC, c -> c.return_());
                cb.withMethodBody("remove",
                    MethodTypeDesc.of(ConstantDescs.CD_void, cdSp), ClassFile.ACC_PUBLIC, c -> c.return_());
                cb.withMethodBody("respawn",
                    MethodTypeDesc.of(cdSp, cdSp, ConstantDescs.CD_boolean, cdRr), ClassFile.ACC_PUBLIC, c ->
                        c.aload(0).getfield(cdPl, "nextPlayer", cdSp).areturn());
            });
            ClassHierarchyResolver plResolver = resolverForByteMap(map);
            byte[] plPatched = Mc264Hooks.patchClass(Mc264Hooks.CLS_PLAYER_LIST, plRaw, true, plResolver);
            check(plPatched != null && plPatched.length > 0, "patched synthetic PlayerList");
            List<VerifyError> plErrs = ClassFileHooker.verify(plPatched, plResolver);
            check(plErrs.isEmpty(), "verified synthetic PlayerList: " + plErrs);
            map.put("net.minecraft.server.players.PlayerList", plPatched);
            Class<?> rrCls = cl.loadClass("net.minecraft.world.entity.Entity$RemovalReason");
            Class<?> plCls = cl.loadClass("net.minecraft.server.players.PlayerList");
            Object plInst = plCls.getConstructor().newInstance();
            Object newSp = spCls.getConstructor(etCls, lvlCls).newInstance(noSaveType, srvLevel);
            plCls.getField("nextPlayer").set(plInst, newSp);
            Object retSp = plCls.getMethod("respawn", spCls, boolean.class, rrCls).invoke(plInst, rider, true, null);
            check(retSp == newSp
                    && adCls.getField("lastRespawnNew").get(null) == newSp
                    && adCls.getField("lastRespawnOld").get(null) == rider
                    && adCls.getField("lastRespawnKeep").getBoolean(null),
                "synthetic PlayerList.respawn invokes onPlayerRespawn(new, old, keep) and returns newPlayer");

            Object storage = esCls.getConstructor().newInstance();
            Object listTag = ltCls.getConstructor().newInstance();
            esCls.getField("seedList").set(storage, listTag);
            Object ce = ceCls.getConstructor(List.class).newInstance(List.of(vehicle));
            esCls.getMethod("storeEntities", ceCls).invoke(storage, ce);
            check(adCls.getField("lastChunkEntities").get(null) == ce,
                "synthetic EntityStorage.storeEntities passes ChunkEntities to onStoreChunkEntities");

            // Synthetic GiveGiftToHero.getLootTableToThrow (private static, two areturns) verifies
            // tailFilterReturn passes (orig, villager) and returns the filtered ResourceKey.
            Map<String, byte[]> giftMap = new HashMap<>();
            ClassDesc cdVillager = ClassDesc.ofInternalName("net/minecraft/world/entity/npc/villager/Villager");
            ClassDesc cdResKey = ClassDesc.ofInternalName("net/minecraft/resources/ResourceKey");
            ClassDesc cdGift = ClassDesc.ofInternalName(Mc264Hooks.CLS_GIVE_GIFT_TO_HERO);
            ClassDesc cdVp = ClassDesc.ofInternalName(Mc264Hooks.VILLAGER_POI);
            giftMap.put("net.minecraft.world.entity.npc.villager.Villager",
                ClassFile.of().build(cdVillager, cb -> {
                    cb.withFlags(ClassFile.ACC_PUBLIC);
                    cb.withField("baby", ConstantDescs.CD_boolean, ClassFile.ACC_PUBLIC);
                    cb.withMethodBody("<init>", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, c ->
                        c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void).return_());
                }));
            giftMap.put("net.minecraft.resources.ResourceKey",
                ClassFile.of().build(cdResKey, cb -> {
                    cb.withFlags(ClassFile.ACC_PUBLIC);
                    cb.withMethodBody("<init>", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, c ->
                        c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void).return_());
                }));
            giftMap.put("com.marrow.mc264.Mc264VillagerPoi",
                ClassFile.of().build(cdVp, cb -> {
                    cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
                    cb.withField("lastOrig", cdResKey, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
                    cb.withField("lastVillager", cdVillager, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
                    cb.withField("overrideKey", cdResKey, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
                    cb.withMethodBody("filterHeroGiftLootTable",
                        MethodTypeDesc.of(cdResKey, cdResKey, cdVillager),
                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, c -> {
                            var keepOrig = c.newLabel();
                            c.aload(0).putstatic(cdVp, "lastOrig", cdResKey)
                                .aload(1).putstatic(cdVp, "lastVillager", cdVillager)
                                .getstatic(cdVp, "overrideKey", cdResKey)
                                .ifnull(keepOrig)
                                .getstatic(cdVp, "overrideKey", cdResKey).areturn()
                                .labelBinding(keepOrig)
                                .aload(0).areturn();
                        });
                }));
            byte[] giftRaw = ClassFile.of().build(cdGift, cb -> {
                cb.withFlags(ClassFile.ACC_PUBLIC);
                cb.withField("babyKey", cdResKey, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
                cb.withField("adultKey", cdResKey, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
                cb.withMethodBody("getLootTableToThrow",
                    MethodTypeDesc.of(cdResKey, cdVillager),
                    ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, c -> {
                        var adult = c.newLabel();
                        c.aload(0).getfield(cdVillager, "baby", ConstantDescs.CD_boolean)
                            .ifeq(adult)
                            .getstatic(cdGift, "babyKey", cdResKey).areturn()
                            .labelBinding(adult)
                            .getstatic(cdGift, "adultKey", cdResKey).areturn();
                    });
                cb.withMethodBody("call",
                    MethodTypeDesc.of(cdResKey, cdVillager),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, c ->
                        c.aload(0).invokestatic(cdGift, "getLootTableToThrow", MethodTypeDesc.of(cdResKey, cdVillager)).areturn());
            });
            ClassHierarchyResolver giftResolver = resolverForByteMap(giftMap);
            byte[] giftPatched = Mc264Hooks.patchClass(Mc264Hooks.CLS_GIVE_GIFT_TO_HERO, giftRaw, true, giftResolver);
            check(giftPatched != null && giftPatched.length > 0, "patched synthetic GiveGiftToHero");
            List<VerifyError> giftErrs = ClassFileHooker.verify(giftPatched, giftResolver);
            check(giftErrs.isEmpty(), "verified synthetic GiveGiftToHero: " + giftErrs);
            giftMap.put("net.minecraft.world.entity.ai.behavior.GiveGiftToHero", giftPatched);
            ClassLoader giftCl = new ByteMapClassLoader(giftMap, Mc264HooksTest.class.getClassLoader());
            Class<?> vilCls = giftCl.loadClass("net.minecraft.world.entity.npc.villager.Villager");
            Class<?> rkCls = giftCl.loadClass("net.minecraft.resources.ResourceKey");
            Class<?> vpCls = giftCl.loadClass("com.marrow.mc264.Mc264VillagerPoi");
            Class<?> gCls = giftCl.loadClass("net.minecraft.world.entity.ai.behavior.GiveGiftToHero");
            Object babyKey = rkCls.getConstructor().newInstance();
            Object adultKey = rkCls.getConstructor().newInstance();
            Object customKey = rkCls.getConstructor().newInstance();
            gCls.getField("babyKey").set(null, babyKey);
            gCls.getField("adultKey").set(null, adultKey);
            Object vil = vilCls.getConstructor().newInstance();
            vpCls.getField("overrideKey").set(null, customKey);
            Object gotAdult = gCls.getMethod("call", vilCls).invoke(null, vil);
            check(gotAdult == customKey
                    && vpCls.getField("lastOrig").get(null) == adultKey
                    && vpCls.getField("lastVillager").get(null) == vil,
                "synthetic GiveGiftToHero adult return filtered with (adultKey, villager)");
            vilCls.getField("baby").setBoolean(vil, true);
            vpCls.getField("overrideKey").set(null, null);
            Object gotBaby = gCls.getMethod("call", vilCls).invoke(null, vil);
            check(gotBaby == babyKey
                    && vpCls.getField("lastOrig").get(null) == babyKey
                    && vpCls.getField("lastVillager").get(null) == vil,
                "synthetic GiveGiftToHero baby return filtered with (babyKey, villager)");
        }
    }

    private static List<String> storedTagIds(Object listTag) throws Exception {
        List<?> items = (List<?>) listTag;
        List<String> ids = new ArrayList<>(items.size());
        for (Object item : items) {
            ids.add((String) item.getClass().getField("id").get(item));
        }
        return ids;
    }

    /**
     * Executes the real compiled {@code MarrowEntity.class} lifecycle overrides ({@code hurtServer},
     * {@code die}, {@code onRemoval}, {@code markLoadedFromSave}, {@code consumePendingLoadEvent})
     * and the real {@code Mc264Adapter.onEntityTypeCreate} method against synthetic {@code 26.4.1}
     * stubs, verifying cancel, zero-damage pass-through, rewrite, deferred-hit ordering, once-only
     * death/removal/load, and {@code RemovalReason.shouldDestroy()} / {@code EntitySpawnReason.LOAD}
     * filtering.
     */
    private static void testMarrowEntityLifecycleBehavior(byte[] meBytes, ClassModel am) throws Exception {
        int pub = ClassFile.ACC_PUBLIC;
        int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        ClassDesc cdLevel = ClassDesc.ofInternalName("net/minecraft/world/level/Level");
        ClassDesc cdSrvLevel = ClassDesc.ofInternalName("net/minecraft/server/level/ServerLevel");
        ClassDesc cdEntity = ClassDesc.ofInternalName(Mc264Hooks.CLS_ENTITY);
        ClassDesc cdEntityType = ClassDesc.ofInternalName(Mc264Hooks.CLS_ENTITY_TYPE);
        ClassDesc cdPathfinder = ClassDesc.ofInternalName("net/minecraft/world/entity/PathfinderMob");
        ClassDesc cdDmg = ClassDesc.ofInternalName("net/minecraft/world/damagesource/DamageSource");
        ClassDesc cdRemoval = ClassDesc.ofInternalName("net/minecraft/world/entity/Entity$RemovalReason");
        ClassDesc cdSpawnReason = ClassDesc.ofInternalName("net/minecraft/world/entity/EntitySpawnReason");
        ClassDesc cdSpawnReq = ClassDesc.ofInternalName("net/minecraft/world/entity/EntitySpawnRequest");
        ClassDesc cdMe = ClassDesc.ofInternalName("com/marrow/mc264/MarrowEntity");
        ClassDesc cdAd = ClassDesc.ofInternalName(Mc264Hooks.ADAPTER);
        ClassDesc cdRt = ClassDesc.ofInternalName("com/marrow/hostcore/HostCoreRuntime");
        ClassDesc cdList = ClassDesc.of("java.util.List");
        ClassDesc cdArrayList = ClassDesc.of("java.util.ArrayList");

        Map<String, byte[]> map = buildNonSaveableMountStubs();
        ClassFile cf = ClassFile.of();

        // Synthetic HostCoreRuntime token (never instantiated via real FFM).
        map.put("com.marrow.hostcore.HostCoreRuntime", cf.build(cdRt, cb -> {
            cb.withFlags(pub);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), pub, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V")).return_());
        }));
        map.put("net.minecraft.world.entity.EntitySpawnReason", cf.build(cdSpawnReason, cb -> {
            cb.withFlags(pub | ClassFile.ACC_FINAL);
            cb.withField("LOAD", cdSpawnReason, pubStatic | ClassFile.ACC_FINAL);
            cb.withField("COMMAND", cdSpawnReason, pubStatic | ClassFile.ACC_FINAL);
            cb.withField("DIMENSION_TRAVEL", cdSpawnReason, pubStatic | ClassFile.ACC_FINAL);
            cb.withField("NATURAL", cdSpawnReason, pubStatic | ClassFile.ACC_FINAL);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), pub, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V")).return_());
            cb.withMethodBody("<clinit>", MethodTypeDesc.ofDescriptor("()V"), ClassFile.ACC_STATIC, c -> {
                for (String f : List.of("LOAD", "COMMAND", "DIMENSION_TRAVEL", "NATURAL")) {
                    c.new_(cdSpawnReason).dup()
                        .invokespecial(cdSpawnReason, "<init>", MethodTypeDesc.ofDescriptor("()V"))
                        .putstatic(cdSpawnReason, f, cdSpawnReason);
                }
                c.return_();
            });
        }));
        map.put("net.minecraft.world.entity.EntitySpawnRequest", cf.build(cdSpawnReq, cb -> {
            cb.withFlags(pub | ClassFile.ACC_FINAL);
            cb.withField("reason", cdSpawnReason, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdSpawnReason), pub, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V"))
                    .aload(0).aload(1).putfield(cdSpawnReq, "reason", cdSpawnReason).return_());
            cb.withMethodBody("reason", MethodTypeDesc.of(cdSpawnReason), pub, c ->
                c.aload(0).getfield(cdSpawnReq, "reason", cdSpawnReason).areturn());
        }));
        // Recording PathfinderMob stub tracking super.hurtServer / super.die / super.onRemoval.
        map.put("net.minecraft.world.entity.PathfinderMob", cf.build(cdPathfinder, cb -> {
            cb.withFlags(pub);
            cb.withSuperclass(cdEntity);
            cb.withField("dead", ConstantDescs.CD_boolean, ClassFile.ACC_PROTECTED);
            cb.withField("removalReason", cdRemoval, pub);
            cb.withField("superHurtCalls", ConstantDescs.CD_int, pub);
            cb.withField("lastSuperHurtAmount", ConstantDescs.CD_float, pub);
            cb.withField("superDieCalls", ConstantDescs.CD_int, pub);
            cb.withField("superRemovalCalls", ConstantDescs.CD_int, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntityType, cdLevel), pub, c ->
                c.aload(0).aload(1).aload(2)
                    .invokespecial(cdEntity, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntityType, cdLevel))
                    .return_());
            cb.withMethodBody("getRemovalReason", MethodTypeDesc.of(cdRemoval), pub, c ->
                c.aload(0).getfield(cdPathfinder, "removalReason", cdRemoval).areturn());
            cb.withMethodBody("hurtServer",
                MethodTypeDesc.of(ConstantDescs.CD_boolean, cdSrvLevel, cdDmg, ConstantDescs.CD_float), pub, c ->
                    c.aload(0).dup().getfield(cdPathfinder, "superHurtCalls", ConstantDescs.CD_int)
                        .iconst_1().iadd().putfield(cdPathfinder, "superHurtCalls", ConstantDescs.CD_int)
                        .aload(0).fload(3).putfield(cdPathfinder, "lastSuperHurtAmount", ConstantDescs.CD_float)
                        .getstatic(cdAd, "events", cdList).ldc("superHurt")
                        .invokeinterface(cdList, "add", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object)).pop()
                        .iconst_1().ireturn());
            cb.withMethodBody("die", MethodTypeDesc.of(ConstantDescs.CD_void, cdDmg), pub, c ->
                c.aload(0).dup().getfield(cdPathfinder, "superDieCalls", ConstantDescs.CD_int)
                    .iconst_1().iadd().putfield(cdPathfinder, "superDieCalls", ConstantDescs.CD_int)
                    .aload(0).iconst_1().putfield(cdPathfinder, "dead", ConstantDescs.CD_boolean)
                    .return_());
            cb.withMethodBody("onRemoval", MethodTypeDesc.of(ConstantDescs.CD_void, cdRemoval), pub, c ->
                c.aload(0).dup().getfield(cdPathfinder, "superRemovalCalls", ConstantDescs.CD_int)
                    .iconst_1().iadd().putfield(cdPathfinder, "superRemovalCalls", ConstantDescs.CD_int)
                    .return_());
        }));

        // Recording Mc264Adapter stub + real onEntityTypeCreate copied from compiled Mc264Adapter.class.
        java.lang.classfile.MethodModel realOnCreate = null;
        for (java.lang.classfile.MethodModel mm : am.methods()) {
            if ("onEntityTypeCreate".equals(mm.methodName().stringValue())) {
                realOnCreate = mm;
                break;
            }
        }
        check(realOnCreate != null, "Mc264Adapter defines onEntityTypeCreate");
        final java.lang.classfile.MethodModel onCreateMm = realOnCreate;
        map.put("com.marrow.mc264.Mc264Adapter", cf.build(cdAd, cb -> {
            cb.withFlags(pub | ClassFile.ACC_FINAL);
            cb.withField("activeRt", cdRt, pubStatic);
            cb.withField("nextHurtOut", ConstantDescs.CD_float, pubStatic);
            cb.withField("events", cdList, pubStatic);
            cb.withMethodBody("<clinit>", MethodTypeDesc.ofDescriptor("()V"), ClassFile.ACC_STATIC, c ->
                c.new_(cdArrayList).dup()
                    .invokespecial(cdArrayList, "<init>", MethodTypeDesc.ofDescriptor("()V"))
                    .putstatic(cdAd, "events", cdList).return_());
            cb.withMethodBody("beginMarrowEntityHurt", MethodTypeDesc.of(cdRt), pubStatic, c ->
                c.getstatic(cdAd, "events", cdList).ldc("begin")
                    .invokeinterface(cdList, "add", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object)).pop()
                    .getstatic(cdAd, "activeRt", cdRt).areturn());
            cb.withMethodBody("onMarrowEntityHurt",
                MethodTypeDesc.of(ConstantDescs.CD_float, cdMe, cdSrvLevel, cdDmg, ConstantDescs.CD_float), pubStatic, c ->
                    c.getstatic(cdAd, "events", cdList).ldc("hurt")
                        .invokeinterface(cdList, "add", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object)).pop()
                        .getstatic(cdAd, "nextHurtOut", ConstantDescs.CD_float).freturn());
            cb.withMethodBody("endMarrowEntityHurt",
                MethodTypeDesc.of(ConstantDescs.CD_void, cdRt, cdDmg), pubStatic, c ->
                    c.getstatic(cdAd, "events", cdList).ldc("end")
                        .invokeinterface(cdList, "add", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object)).pop()
                        .return_());
            cb.withMethodBody("onMarrowEntityDeath",
                MethodTypeDesc.of(ConstantDescs.CD_void, cdMe, cdSrvLevel, cdDmg), pubStatic, c ->
                    c.getstatic(cdAd, "events", cdList).ldc("death")
                        .invokeinterface(cdList, "add", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object)).pop()
                        .return_());
            cb.withMethodBody("onMarrowEntityRemoved",
                MethodTypeDesc.of(ConstantDescs.CD_void, cdMe, cdSrvLevel), pubStatic, c ->
                    c.getstatic(cdAd, "events", cdList).ldc("removed")
                        .invokeinterface(cdList, "add", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object)).pop()
                        .return_());
            if (onCreateMm != null) {
                cb.with(onCreateMm);
            }
        }));
        map.put("com.marrow.mc264.MarrowEntity", meBytes);
        map.put("net.minecraft.world.entity.monster.Enemy", ClassFile.of().build(
            ClassDesc.of("net.minecraft.world.entity.monster.Enemy"),
            cb -> cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT)));
        map.put("net.minecraft.sounds.SoundEvent", ClassFile.of().build(
            ClassDesc.of("net.minecraft.sounds.SoundEvent"),
            cb -> cb.withFlags(ClassFile.ACC_PUBLIC)));
        map.put("net.minecraft.sounds.SoundSource", ClassFile.of().build(
            ClassDesc.of("net.minecraft.sounds.SoundSource"),
            cb -> cb.withFlags(ClassFile.ACC_PUBLIC)));
        try (var in = Mc264HooksTest.class.getResourceAsStream("/com/marrow/mc264/MarrowEntity$Hostile.class")) {
            if (in != null) {
                map.put("com.marrow.mc264.MarrowEntity$Hostile", in.readAllBytes());
            }
        }

        // Child-first loader (ByteMapClassLoader resolves map entries before parent).
        ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
        Class<?> lvlCls = cl.loadClass("net.minecraft.world.level.Level");
        Class<?> srvLvlCls = cl.loadClass("net.minecraft.server.level.ServerLevel");
        Class<?> etCls = cl.loadClass("net.minecraft.world.entity.EntityType");
        Class<?> entCls = cl.loadClass("net.minecraft.world.entity.Entity");
        Class<?> pfCls = cl.loadClass("net.minecraft.world.entity.PathfinderMob");
        Class<?> dmgCls = cl.loadClass("net.minecraft.world.damagesource.DamageSource");
        Class<?> remCls = cl.loadClass("net.minecraft.world.entity.Entity$RemovalReason");
        Class<?> srCls = cl.loadClass("net.minecraft.world.entity.EntitySpawnReason");
        Class<?> reqCls = cl.loadClass("net.minecraft.world.entity.EntitySpawnRequest");
        Class<?> meCls = cl.loadClass("com.marrow.mc264.MarrowEntity");
        Class<?> adCls = cl.loadClass("com.marrow.mc264.Mc264Adapter");
        Class<?> rtCls = cl.loadClass("com.marrow.hostcore.HostCoreRuntime");

        @SuppressWarnings("unchecked")
        List<String> events = (List<String>) adCls.getField("events").get(null);
        Object srvLvl = srvLvlCls.getConstructor().newInstance();
        Object cliLvl = lvlCls.getConstructor(boolean.class).newInstance(true);
        Object saveType = etCls.getConstructor(boolean.class).newInstance(true);
        Object dmg = dmgCls.getConstructor().newInstance();
        Object rtTok = rtCls.getConstructor().newInstance();
        java.lang.reflect.Constructor<?> meCtor = meCls.getConstructor(etCls, lvlCls, int.class, long.class);
        java.lang.reflect.Method hurtM = meCls.getMethod("hurtServer", srvLvlCls, dmgCls, float.class);
        java.lang.reflect.Method dieM = meCls.getMethod("die", dmgCls);
        java.lang.reflect.Method onRemM = meCls.getMethod("onRemoval", remCls);
        java.lang.reflect.Method consumeLoadM = meCls.getDeclaredMethod("consumePendingLoadEvent");
        consumeLoadM.setAccessible(true);
        java.lang.reflect.Method onCreateM = adCls.getMethod("onEntityTypeCreate", entCls, reqCls);

        // 1. hurtServer: inactive fast path, rewrite, 0.0f pass-through, -1.0f cancel, end strictly after superHurt.
        Object me = meCtor.newInstance(saveType, srvLvl, 2, 0L);
        adCls.getField("activeRt").set(null, null);
        events.clear();
        check(Boolean.TRUE.equals(hurtM.invoke(me, srvLvl, dmg, 7.0f)), "i476: inactive hurtServer calls super");
        check(events.equals(List.of("begin", "superHurt")), "i476: inactive hurtServer skips hook/end: " + events);
        check(pfCls.getField("lastSuperHurtAmount").getFloat(me) == 7.0f, "i476: inactive amount preserved");

        adCls.getField("activeRt").set(null, rtTok);
        adCls.getField("nextHurtOut").setFloat(null, 3.25f);
        events.clear();
        check(Boolean.TRUE.equals(hurtM.invoke(me, srvLvl, dmg, 7.0f)), "i476: rewritten hurtServer calls super");
        check(events.equals(List.of("begin", "hurt", "superHurt", "end")), "i476: end runs after superHurt: " + events);
        check(pfCls.getField("lastSuperHurtAmount").getFloat(me) == 3.25f, "i476: rewritten amount passed to super");

        adCls.getField("nextHurtOut").setFloat(null, 0.0f);
        events.clear();
        check(Boolean.TRUE.equals(hurtM.invoke(me, srvLvl, dmg, 7.0f)), "i476: zero-damage hurtServer passes through");
        check(events.equals(List.of("begin", "hurt", "superHurt", "end")), "i476: zero-damage calls superHurt");
        check(pfCls.getField("lastSuperHurtAmount").getFloat(me) == 0.0f, "i476: 0.0f passed to super");

        adCls.getField("nextHurtOut").setFloat(null, -1.0f);
        events.clear();
        check(Boolean.FALSE.equals(hurtM.invoke(me, srvLvl, dmg, 7.0f)), "i476: cancelled hurtServer returns false");
        check(events.equals(List.of("begin", "hurt", "end")), "i476: cancelled hurtServer skips superHurt and calls end");

        // 2. die: fires once on ServerLevel; skipped when already dead or on client Level.
        events.clear();
        dieM.invoke(me, dmg);
        dieM.invoke(me, dmg);
        check(events.equals(List.of("death")), "i476: die fires once: " + events);

        Object cliMe = meCtor.newInstance(saveType, cliLvl, 2, 0L);
        events.clear();
        dieM.invoke(cliMe, dmg);
        check(events.isEmpty(), "i476: client die does not fire");

        // 3. onRemoval: only shouldDestroy() reasons (KILLED, DISCARDED) fire, at most once.
        Object rKilled = remCls.getConstructor(boolean.class).newInstance(true);
        Object rDiscarded = remCls.getConstructor(boolean.class).newInstance(true);
        Object rUnloadChunk = remCls.getConstructor(boolean.class).newInstance(false);
        Object rUnloadPlayer = remCls.getConstructor(boolean.class).newInstance(false);
        Object rChangedDim = remCls.getConstructor(boolean.class).newInstance(false);

        events.clear();
        onRemM.invoke(me, rUnloadChunk);
        onRemM.invoke(me, rUnloadPlayer);
        onRemM.invoke(me, rChangedDim);
        check(events.isEmpty(), "i476: non-destroy removals do not fire");
        onRemM.invoke(me, rKilled);
        onRemM.invoke(me, rDiscarded);
        check(events.equals(List.of("removed")), "i476: KILLED fires once, repeat ignored");

        // Entity whose first recorded removalReason is UNLOADED_TO_CHUNK ignores later DISCARDED.
        Object meUnloaded = meCtor.newInstance(saveType, srvLvl, 0, 0L);
        pfCls.getField("removalReason").set(meUnloaded, rUnloadChunk);
        events.clear();
        onRemM.invoke(meUnloaded, rDiscarded);
        check(events.isEmpty(), "i476: prior UNLOADED_TO_CHUNK suppresses later DISCARDED");

        // 4. onEntityTypeCreate + consumePendingLoadEvent: LOAD only, server only, once only.
        Object reqLoad = reqCls.getConstructor(srCls).newInstance(srCls.getField("LOAD").get(null));
        Object reqCmd = reqCls.getConstructor(srCls).newInstance(srCls.getField("COMMAND").get(null));
        Object reqDim = reqCls.getConstructor(srCls).newInstance(srCls.getField("DIMENSION_TRAVEL").get(null));
        Object reqNat = reqCls.getConstructor(srCls).newInstance(srCls.getField("NATURAL").get(null));

        check(onCreateM.invoke(null, null, reqLoad) == null, "i476: onEntityTypeCreate preserves null");
        Object meLoad = meCtor.newInstance(saveType, srvLvl, 1, 0L);
        check(onCreateM.invoke(null, meLoad, reqLoad) == meLoad, "i476: onEntityTypeCreate returns entity");
        check(Boolean.TRUE.equals(consumeLoadM.invoke(meLoad)), "i476: LOAD consumes once");
        check(Boolean.FALSE.equals(consumeLoadM.invoke(meLoad)), "i476: second tracking start does not re-fire");
        onCreateM.invoke(null, meLoad, reqLoad);
        check(Boolean.FALSE.equals(consumeLoadM.invoke(meLoad)), "i476: already-fired entity cannot re-arm");

        for (Object req : List.of(reqCmd, reqDim, reqNat)) {
            Object meOther = meCtor.newInstance(saveType, srvLvl, 1, 0L);
            onCreateM.invoke(null, meOther, req);
            check(Boolean.FALSE.equals(consumeLoadM.invoke(meOther)), "i476: non-LOAD spawn reason does not arm");
        }
        Object meCliLoad = meCtor.newInstance(saveType, cliLvl, 1, 0L);
        onCreateM.invoke(null, meCliLoad, reqLoad);
        check(Boolean.FALSE.equals(consumeLoadM.invoke(meCliLoad)), "i476: client-side LOAD does not arm");

        Object meRemBeforeTrack = meCtor.newInstance(saveType, srvLvl, 1, 0L);
        onCreateM.invoke(null, meRemBeforeTrack, reqLoad);
        onRemM.invoke(meRemBeforeTrack, rUnloadChunk);
        check(Boolean.FALSE.equals(consumeLoadM.invoke(meRemBeforeTrack)), "i476: removal clears pending LOAD");
    }

    /**
     * Executes the real compiled {@code MarrowEntity.class} and the real riding/persistence hook
     * methods sliced from {@code Mc264Adapter.class} against {@link Mc264Hooks}-patched synthetic
     * {@code 26.4.1} entity/storage classes (no live Minecraft window or registry bootstrap).
     */
    private static void testNonSaveableMarrowEntityBehavior(byte[] meBytes, ClassModel am) throws Exception {
        Map<String, byte[]> map = buildNonSaveableMountStubs();
        patchNonSaveableMountStubs(map, true);
        map.put("com.marrow.mc264.MarrowEntity", meBytes);
        map.put("net.minecraft.world.entity.monster.Enemy", ClassFile.of().build(
            ClassDesc.of("net.minecraft.world.entity.monster.Enemy"),
            cb -> cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT)));
        map.put("net.minecraft.sounds.SoundEvent", ClassFile.of().build(
            ClassDesc.of("net.minecraft.sounds.SoundEvent"),
            cb -> cb.withFlags(ClassFile.ACC_PUBLIC)));
        map.put("net.minecraft.sounds.SoundSource", ClassFile.of().build(
            ClassDesc.of("net.minecraft.sounds.SoundSource"),
            cb -> cb.withFlags(ClassFile.ACC_PUBLIC)));
        try (var in = Mc264HooksTest.class.getResourceAsStream("/com/marrow/mc264/MarrowEntity$Hostile.class")) {
            if (in != null) {
                map.put("com.marrow.mc264.MarrowEntity$Hostile", in.readAllBytes());
            }
        }

        Set<String> keepMethods = Set.of(
            "canEntityAcceptServerRider",
            "shouldSkipSaveParentVehicle",
            "onStoreChunkEntities",
            "isNonSaveableMarrowEntity",
            "hasNonSaveableMarrowVehicle",
            "appendOrphanedSaveablePassengers",
            "onPlayerLeave"
        );
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolverForByteMap(map)));
        byte[] slicedAdapter = cf.transformClass(am, (builder, el) -> {
            if (el instanceof java.lang.classfile.MethodModel mm) {
                if (keepMethods.contains(mm.methodName().stringValue())) {
                    builder.with(mm);
                }
                return;
            }
            if (el instanceof java.lang.classfile.Interfaces) {
                return;
            }
            builder.with(el);
        });
        map.put("com.marrow.mc264.Mc264Adapter", slicedAdapter);

        ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
        Class<?> lvlCls = cl.loadClass("net.minecraft.world.level.Level");
        Class<?> etCls = cl.loadClass("net.minecraft.world.entity.EntityType");
        Class<?> entCls = cl.loadClass("net.minecraft.world.entity.Entity");
        Class<?> spCls = cl.loadClass("net.minecraft.server.level.ServerPlayer");
        Class<?> meCls = cl.loadClass("com.marrow.mc264.MarrowEntity");
        Class<?> adCls = cl.loadClass("com.marrow.mc264.Mc264Adapter");
        Class<?> voCls = cl.loadClass("net.minecraft.world.level.storage.ValueOutput");
        Class<?> tvoCls = cl.loadClass("net.minecraft.world.level.storage.TagValueOutput");
        Class<?> esCls = cl.loadClass("net.minecraft.world.level.chunk.storage.EntityStorage");
        Class<?> ceCls = cl.loadClass("net.minecraft.world.level.entity.ChunkEntities");
        Class<?> ltCls = cl.loadClass("net.minecraft.nbt.ListTag");
        Class<?> cmpCls = cl.loadClass("net.minecraft.nbt.CompoundTag");

        Object srvLevel = lvlCls.getConstructor(boolean.class).newInstance(false);
        Object noSaveType = etCls.getConstructor(boolean.class).newInstance(false);
        Object saveType = etCls.getConstructor(boolean.class).newInstance(true);
        java.lang.reflect.Constructor<?> meCtor = meCls.getConstructor(
            etCls, lvlCls, int.class, long.class, List.class, boolean.class, int.class);
        List<McntDefs.EntitySeat> twoSeats = List.of(
            new McntDefs.EntitySeat(0.0f, 0.5f, 0.4f),
            new McntDefs.EntitySeat(0.0f, 0.5f, -0.4f));
        List<McntDefs.EntitySeat> threeSeats = List.of(
            new McntDefs.EntitySeat(0.0f, 0.5f, 0.6f),
            new McntDefs.EntitySeat(0.0f, 0.5f, 0.0f),
            new McntDefs.EntitySeat(0.0f, 0.5f, -0.6f));

        Method isSaveable = meCls.getMethod("isSaveable");
        Method mountInSeat = meCls.getMethod("mountInSeat", entCls, int.class);
        Method describeFail = meCls.getDeclaredMethod("describeMountFailure", entCls, int.class);
        describeFail.setAccessible(true);
        Method save = entCls.getMethod("save", voCls);
        Method saveAsPass = entCls.getMethod("saveAsPassenger", voCls);
        Method hasOnePlayer = entCls.getMethod("hasExactlyOnePlayerPassenger");
        Method shouldBeSaved = entCls.getMethod("shouldBeSaved");
        Method startRiding = entCls.getMethod("startRiding", entCls, boolean.class, boolean.class);
        Method stopRiding = entCls.getMethod("stopRiding");
        Method getVehicle = entCls.getMethod("getVehicle");
        Method saveParent = spCls.getDeclaredMethod("saveParentVehicle", voCls);
        saveParent.setAccessible(true);
        Method canAccept = adCls.getMethod("canEntityAcceptServerRider", etCls, entCls);
        Method onPlayerLeave = adCls.getMethod("onPlayerLeave", spCls);
        Method storeEntities = esCls.getMethod("storeEntities", ceCls);

        // 1. Non-saveable seated MarrowEntity: rideable, never saved, evicted on chunk unload.
        Object tempSkiff = meCtor.newInstance(noSaveType, srvLevel, 0, 11L, twoSeats, false, 0);
        entCls.getField("label").set(tempSkiff, "ride:temp_skiff");
        Object player = spCls.getConstructor(etCls, lvlCls).newInstance(noSaveType, srvLevel);
        entCls.getField("label").set(player, "minecraft:player");
        Object wolf = entCls.getConstructor(etCls, lvlCls).newInstance(saveType, srvLevel);
        entCls.getField("label").set(wolf, "minecraft:wolf");

        check(Boolean.FALSE.equals(isSaveable.invoke(tempSkiff)), "tempSkiff.isSaveable() == false");
        check(Boolean.TRUE.equals(canAccept.invoke(null, noSaveType, tempSkiff)),
            "canEntityAcceptServerRider allows seated non-saveable MarrowEntity");
        check(Boolean.TRUE.equals(mountInSeat.invoke(tempSkiff, player, 0)),
            "player mounts seat 0 of non-saveable MarrowEntity");
        check(getVehicle.invoke(player) == tempSkiff, "player.getVehicle() is tempSkiff");
        check(Boolean.FALSE.equals(mountInSeat.invoke(tempSkiff, wolf, 0)), "occupied seat 0 rejected");
        check(String.valueOf(describeFail.invoke(tempSkiff, wolf, 0)).contains("occupied"),
            "describeMountFailure reports occupied seat");
        check(Boolean.TRUE.equals(mountInSeat.invoke(tempSkiff, wolf, 1)),
            "wolf mounts seat 1 of non-saveable MarrowEntity");
        check(Boolean.FALSE.equals(mountInSeat.invoke(tempSkiff, wolf, 2)), "out-of-range seat 2 rejected");
        check(String.valueOf(describeFail.invoke(tempSkiff, wolf, 2)).contains("out of range"),
            "describeMountFailure reports out-of-range seat");
        check(Boolean.FALSE.equals(mountInSeat.invoke(tempSkiff, tempSkiff, 0)), "self-mount rejected");
        check(String.valueOf(describeFail.invoke(tempSkiff, tempSkiff, 0)).contains("self-mount"),
            "describeMountFailure reports self-mount");

        Object out = tvoCls.getConstructor().newInstance();
        check(Boolean.FALSE.equals(save.invoke(tempSkiff, out)), "tempSkiff.save returns false");
        check(Boolean.FALSE.equals(saveAsPass.invoke(tempSkiff, out)), "tempSkiff.saveAsPassenger returns false");
        check(entCls.getField("saveCalls").getInt(tempSkiff) == 0, "tempSkiff never invokes super.saveAsPassenger");
        check(Boolean.FALSE.equals(hasOnePlayer.invoke(tempSkiff)),
            "tempSkiff.hasExactlyOnePlayerPassenger returns false so RootVehicle and UNLOADED_WITH_PLAYER are skipped");
        check(Boolean.TRUE.equals(shouldBeSaved.invoke(tempSkiff)),
            "tempSkiff.shouldBeSaved stays true so chunk unload evicts it and chunk save rescues mob passengers");

        // 2. Non-saveable seatless MarrowEntity and vanilla non-saveable Entity stay non-rideable.
        Object seatless = meCtor.newInstance(noSaveType, srvLevel, 1, 12L, List.of(), false, 0);
        check(Boolean.FALSE.equals(canAccept.invoke(null, noSaveType, seatless)),
            "canEntityAcceptServerRider rejects seatless non-saveable MarrowEntity");
        check(Boolean.FALSE.equals(mountInSeat.invoke(seatless, wolf, 0)), "seatless mountInSeat returns false");
        check(String.valueOf(describeFail.invoke(seatless, wolf, 0)).contains("no seats"),
            "describeMountFailure reports no seats");
        Object vanillaNoSave = entCls.getConstructor(etCls, lvlCls).newInstance(noSaveType, srvLevel);
        check(Boolean.FALSE.equals(canAccept.invoke(null, noSaveType, vanillaNoSave)),
            "canEntityAcceptServerRider rejects vanilla non-saveable entity");
        check(Boolean.FALSE.equals(startRiding.invoke(wolf, vanillaNoSave, false, true)),
            "vanilla non-saveable entity cannot be ridden");

        // 3. Mismatched ENT_SAVEABLE with noSave() EntityType fails closed; ENT_SAVEABLE + canSerialize=true works.
        Object mismatch = meCtor.newInstance(noSaveType, srvLevel, 2, 13L, twoSeats, false, McntDefs.ENT_SAVEABLE);
        check(Boolean.FALSE.equals(isSaveable.invoke(mismatch)), "ENT_SAVEABLE with noSave type fails closed");
        Object savedSkiff = meCtor.newInstance(saveType, srvLevel, 3, 14L, twoSeats, false, McntDefs.ENT_SAVEABLE);
        entCls.getField("label").set(savedSkiff, "ride:saved_skiff");
        check(Boolean.TRUE.equals(isSaveable.invoke(savedSkiff)), "savedSkiff.isSaveable() == true");
        check(Boolean.TRUE.equals(save.invoke(savedSkiff, tvoCls.getConstructor().newInstance())),
            "savedSkiff.save returns true");

        Method isPushable = meCls.getMethod("isPushable");
        Method isNoGravity = meCls.getMethod("isNoGravity");
        check(Boolean.FALSE.equals(isPushable.invoke(savedSkiff)), "without ENT_PUSHABLE isPushable() == false");
        Object drone = meCtor.newInstance(saveType, srvLevel, 7, 18L, List.of(), false, McntDefs.ENT_NO_GRAVITY);
        check(Boolean.TRUE.equals(isNoGravity.invoke(drone)), "with ENT_NO_GRAVITY isNoGravity() == true");

        // 4. ServerPlayer.saveParentVehicle skips RootVehicle for M<-P, B<-M<-P, and M<-B<-P, keeps it for S<-P.
        saveParent.invoke(player, out);
        check(spCls.getField("rootVehicleWrites").getInt(player) == 0, "RootVehicle skipped for M<-P");

        Object boat = entCls.getConstructor(etCls, lvlCls).newInstance(saveType, srvLevel);
        entCls.getField("label").set(boat, "minecraft:boat");
        check(Boolean.TRUE.equals(startRiding.invoke(tempSkiff, boat, false, true)), "tempSkiff rides boat");
        saveParent.invoke(player, out);
        check(spCls.getField("rootVehicleWrites").getInt(player) == 0, "RootVehicle skipped for B<-M<-P");

        // 5. onPlayerLeave dismounts player riding B<-M<-P (leaving wolf intact), does not dismount S<-P.
        onPlayerLeave.invoke(null, player);
        check(getVehicle.invoke(player) == null, "onPlayerLeave dismounts player from B<-M<-P");
        check(getVehicle.invoke(wolf) == tempSkiff, "onPlayerLeave keeps wolf seated on tempSkiff");
        stopRiding.invoke(tempSkiff);

        Object player2 = spCls.getConstructor(etCls, lvlCls).newInstance(noSaveType, srvLevel);
        check(Boolean.TRUE.equals(mountInSeat.invoke(savedSkiff, player2, 0)), "player2 mounts savedSkiff");
        check(Boolean.TRUE.equals(hasOnePlayer.invoke(savedSkiff)), "savedSkiff.hasExactlyOnePlayerPassenger == true");
        saveParent.invoke(player2, out);
        check(spCls.getField("rootVehicleWrites").getInt(player2) == 1, "RootVehicle kept for saveable MarrowEntity");
        onPlayerLeave.invoke(null, player2);
        check(getVehicle.invoke(player2) == savedSkiff, "onPlayerLeave leaves player on saveable MarrowEntity");

        // M<-B<-P also skips RootVehicle.
        Object boat2 = entCls.getConstructor(etCls, lvlCls).newInstance(saveType, srvLevel);
        entCls.getField("label").set(boat2, "minecraft:boat2");
        check(Boolean.TRUE.equals(mountInSeat.invoke(tempSkiff, boat2, 0)), "boat2 mounts tempSkiff");
        check(Boolean.TRUE.equals(startRiding.invoke(player, boat2, false, true)), "player mounts boat2");
        saveParent.invoke(player, out);
        check(spCls.getField("rootVehicleWrites").getInt(player) == 0, "RootVehicle skipped for M<-B<-P");
        stopRiding.invoke(player);
        stopRiding.invoke(boat2);

        // 6. EntityStorage.storeEntities rescues saveable non-player passengers without saving M or duplicating.
        Object bus = meCtor.newInstance(noSaveType, srvLevel, 4, 15L, threeSeats, false, 0);
        Object cat = entCls.getConstructor(etCls, lvlCls).newInstance(saveType, srvLevel);
        entCls.getField("label").set(cat, "minecraft:cat");
        Object deadPig = entCls.getConstructor(etCls, lvlCls).newInstance(saveType, srvLevel);
        entCls.getField("label").set(deadPig, "minecraft:pig");
        check(Boolean.TRUE.equals(mountInSeat.invoke(bus, player, 0)), "player on bus");
        check(Boolean.TRUE.equals(mountInSeat.invoke(bus, cat, 1)), "cat on bus");
        check(Boolean.TRUE.equals(mountInSeat.invoke(bus, deadPig, 2)), "pig on bus");
        entCls.getField("removed").setBoolean(deadPig, true);

        Object storage = esCls.getConstructor().newInstance();
        Object list1 = ltCls.getConstructor().newInstance();
        esCls.getField("seedList").set(storage, list1);
        storeEntities.invoke(storage, ceCls.getConstructor(List.class).newInstance(List.of(bus)));
        check(storedTagIds(list1).equals(List.of("minecraft:cat")),
            "storeEntities rescues only live saveable mob passengers (got " + storedTagIds(list1) + ")");

        // Nested M1 <- M2 <- wolf and M1 <- boat <- sheep (sheep must not be duplicated).
        Object m1 = meCtor.newInstance(noSaveType, srvLevel, 5, 16L, twoSeats, false, 0);
        Object m2 = meCtor.newInstance(noSaveType, srvLevel, 6, 17L, twoSeats, false, 0);
        Object sheep = entCls.getConstructor(etCls, lvlCls).newInstance(saveType, srvLevel);
        entCls.getField("label").set(sheep, "minecraft:sheep");
        check(Boolean.TRUE.equals(mountInSeat.invoke(m2, wolf, 0)), "wolf on m2");
        check(Boolean.TRUE.equals(mountInSeat.invoke(m1, m2, 0)), "m2 on m1");
        check(Boolean.TRUE.equals(startRiding.invoke(sheep, boat2, false, true)), "sheep on boat2");
        check(Boolean.TRUE.equals(mountInSeat.invoke(m1, boat2, 1)), "boat2 on m1");
        Object list2 = ltCls.getConstructor().newInstance();
        esCls.getField("seedList").set(storage, list2);
        storeEntities.invoke(storage, ceCls.getConstructor(List.class).newInstance(List.of(m1)));
        check(storedTagIds(list2).equals(List.of("minecraft:wolf", "minecraft:boat2")),
            "storeEntities unwraps nested non-saveable M2 and does not duplicate boat2's sheep (got "
                + storedTagIds(list2) + ")");

        // Saveable root boat <- non-saveable m2 <- wolf, plus saveable MarrowEntity <- cat (no duplicate).
        stopRiding.invoke(m2);
        check(Boolean.TRUE.equals(startRiding.invoke(m2, boat, false, true)), "m2 on boat");
        check(Boolean.TRUE.equals(mountInSeat.invoke(savedSkiff, cat, 1)), "cat on savedSkiff");
        Object list3 = ltCls.getConstructor().newInstance();
        Object boatTag = cmpCls.getConstructor().newInstance();
        cmpCls.getField("id").set(boatTag, "minecraft:boat");
        Object savedTag = cmpCls.getConstructor().newInstance();
        cmpCls.getField("id").set(savedTag, "ride:saved_skiff");
        ltCls.getMethod("add", Object.class).invoke(list3, boatTag);
        ltCls.getMethod("add", Object.class).invoke(list3, savedTag);
        esCls.getField("seedList").set(storage, list3);
        storeEntities.invoke(storage, ceCls.getConstructor(List.class).newInstance(List.of(boat, savedSkiff)));
        check(storedTagIds(list3).equals(List.of("minecraft:boat", "ride:saved_skiff", "minecraft:wolf")),
            "storeEntities rescues wolf under B<-M2<-wolf and skips savedSkiff's cat (got "
                + storedTagIds(list3) + ")");
    }

    private static Set<String> methodInvokes(byte[] classBytes, String methodName, String methodDesc) {
        Set<String> out = new java.util.HashSet<>();
        ClassModel cm = ClassFile.of().parse(classBytes);
        for (java.lang.classfile.MethodModel mm : cm.methods()) {
            if (methodName.equals(mm.methodName().stringValue())
                && methodDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        out.add(ii.owner().asInternalName() + "." + ii.name().stringValue());
                    }
                }
            }
        }
        return out;
    }

    private static boolean invokesBefore(
        byte[] classBytes, String methodName, String methodDesc, String firstInvoke, String secondInvoke
    ) {
        ClassModel cm = ClassFile.of().parse(classBytes);
        for (java.lang.classfile.MethodModel mm : cm.methods()) {
            if (methodName.equals(mm.methodName().stringValue())
                && methodDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                int firstIdx = -1;
                int secondIdx = -1;
                int idx = 0;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String ref = ii.owner().asInternalName() + "." + ii.name().stringValue();
                        if (firstIdx < 0 && firstInvoke.equals(ref)) {
                            firstIdx = idx;
                        }
                        if (secondIdx < 0 && secondInvoke.equals(ref)) {
                            secondIdx = idx;
                        }
                        idx++;
                    }
                }
                return firstIdx >= 0 && secondIdx > firstIdx;
            }
        }
        return false;
    }

    private static Path findMc264Jar() {
        String env = System.getenv("MARROW_MC264_JAR");
        if (env != null && !env.isBlank()) {
            Path p = Path.of(env.trim());
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        Path cached = Path.of("host", "build", "mc-cache", "26.4.1", "client.jar");
        if (Files.isRegularFile(cached)) {
            return cached;
        }
        return null;
    }

    private static String stripCommentsAndStrings(String src, boolean allowBlockComments) {
        StringBuilder out = new StringBuilder(src.length());
        int n = src.length();
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && src.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (allowBlockComments && c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(src.charAt(i) == '*' && src.charAt(i + 1) == '/')) {
                    if (src.charAt(i) == '\n') {
                        out.append('\n');
                    }
                    i++;
                }
                i = Math.min(n, i + 2);
                out.append(' ');
                continue;
            }
            if (c == '"') {
                out.append("\"\"");
                i++;
                while (i < n) {
                    char sc = src.charAt(i);
                    if (sc == '\\' && i + 1 < n) {
                        i += 2;
                        continue;
                    }
                    i++;
                    if (sc == '"') {
                        break;
                    }
                }
                continue;
            }
            if (c == '\'') {
                out.append("''");
                i++;
                while (i < n) {
                    char cc = src.charAt(i);
                    if (cc == '\\' && i + 1 < n) {
                        i += 2;
                        continue;
                    }
                    i++;
                    if (cc == '\'') {
                        break;
                    }
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static int findMatchingBrace(String src, int openBraceIdx) {
        int depth = 0;
        for (int i = openBraceIdx; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String extractBraceBody(String stripped, String marker) {
        int idx = stripped.indexOf(marker);
        check(idx >= 0, "expected marker in source: " + marker);
        int open = stripped.indexOf('{', idx + marker.length());
        check(open >= 0, "expected opening brace after: " + marker);
        int close = findMatchingBrace(stripped, open);
        check(close > open, "expected matching closing brace after: " + marker);
        return stripped.substring(open + 1, close);
    }

    private static String removeBraceBlock(String stripped, String marker) {
        int idx = stripped.indexOf(marker);
        if (idx < 0) {
            return stripped;
        }
        int open = stripped.indexOf('{', idx + marker.length());
        check(open >= 0, "expected opening brace after: " + marker);
        int close = findMatchingBrace(stripped, open);
        check(close > open, "expected matching closing brace after: " + marker);
        return stripped.substring(0, idx) + stripped.substring(close + 1);
    }

    private static void collectDirectCmdMatches(
        String body,
        Map<String, Integer> cmdByName,
        Set<Integer> out
    ) {
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
            "(?:\\bcase\\s+|\\bopcode\\s*==\\s*)HostAbi\\.(CMD_[A-Z0-9_]+)\\b"
        );
        java.util.regex.Matcher m = p.matcher(body);
        while (m.find()) {
            Integer op = cmdByName.get(m.group(1));
            if (op != null) {
                out.add(op);
            }
        }
    }

    private static void collectDelegatedCmdMatches(
        String body,
        Path mainDir,
        Path mc264Dir,
        Map<String, Integer> cmdByName,
        Set<Integer> out
    ) throws Exception {
        java.util.regex.Pattern call = java.util.regex.Pattern.compile(
            "\\b([A-Z][A-Za-z0-9_]*)\\.([a-z][A-Za-z0-9_]*)\\s*\\(\\s*opcode\\b"
        );
        java.util.regex.Matcher m = call.matcher(body);
        while (m.find()) {
            String cls = m.group(1);
            String method = m.group(2);
            if ("HostAbi".equals(cls)) {
                continue;
            }
            Path candidate = mainDir.resolve("com/marrow/hostcore/" + cls + ".java");
            if (!Files.isRegularFile(candidate)) {
                candidate = mc264Dir.resolve("com/marrow/mc264/" + cls + ".java");
            }
            if (!Files.isRegularFile(candidate)) {
                continue;
            }
            String helperSrc = stripCommentsAndStrings(Files.readString(candidate, StandardCharsets.UTF_8), true);
            String marker = " " + method + "(";
            if (helperSrc.contains(marker)) {
                collectDirectCmdMatches(extractBraceBody(helperSrc, marker), cmdByName, out);
            }
        }
    }

    private static void collectInternalRuntimeCmdHandlers(
        String dispatchBody,
        Map<String, Integer> cmdByName,
        Set<Integer> out
    ) {
        if (dispatchBody.contains("opcode == HostAbi.CMD_WRAP")) {
            out.add(HostAbi.CMD_WRAP);
        }
        // Collect switch arms that invoke an internal handle*Command helper directly.
        // Excludes handlePlayerInventoryCommand (delegates to ServerCommandListener.onApplyInventoryCommand),
        // listener forwarding (forwardToServerCommandListener / onServerCommand / onClientCommand), and
        // CMD_WRONG_DOMAIN warnings.
        java.util.regex.Pattern caseLine = java.util.regex.Pattern.compile(
            "\\bcase\\s+HostAbi\\.(CMD_[A-Z0-9_]+)\\s*:"
        );
        java.util.regex.Pattern handlerCall = java.util.regex.Pattern.compile(
            "\\b(handle[A-Za-z0-9_]+Command)\\s*\\("
        );
        List<Integer> pending = new ArrayList<>();
        String[] lines = dispatchBody.split("\\R");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            java.util.regex.Matcher cm = caseLine.matcher(line);
            if (cm.find()) {
                Integer op = cmdByName.get(cm.group(1));
                if (op != null) {
                    pending.add(op);
                }
                continue;
            }
            if (line.startsWith("default:")) {
                pending.clear();
                continue;
            }
            if (!pending.isEmpty()) {
                java.util.regex.Matcher hm = handlerCall.matcher(line);
                if (hm.find()) {
                    String fn = hm.group(1);
                    if (!"handlePlayerInventoryCommand".equals(fn)) {
                        out.addAll(pending);
                    }
                }
                if (line.equals("break;") || line.startsWith("return")) {
                    pending.clear();
                }
            }
        }
    }

    /**
     * Verifies bidirectionally that every {@code HOOK_*} and {@code CMD_*} {@code HostStatus}
     * emitted from {@code packages/core/wire/abi_schema.blood} into {@link HostAbi} matches
     * the actual Minecraft {@code 26.4.1} host and native runtime dispatch/handler sites.
     * Runs without {@code client.jar} so CI always enforces it, and additionally cross-checks
     * compiled {@code Mc264Adapter.onServerCommand} switch bytecode when present.
     */
    private static void testHostWiringMatchesSchema(Path adapterClass) throws Exception {
        check(HostAbi.ABI_SCHEMA_HASH == 0x85489C13272F9C82L, "ABI_SCHEMA_HASH preserved");
        check(HostAbi.MC_LATEST == HostAbi.MC_26_4_1, "MC_LATEST is MC_26_4_1");
        check(HostAbi.HOST_STATUS_MC_VERSION == HostAbi.MC_LATEST,
            "HOST_STATUS_MC_VERSION matches MC_LATEST (" + HostAbi.MC_LATEST + ")");
        check(HostAbi.hasHostHookTable(HostAbi.MC_LATEST), "MC_LATEST has explicit hook-status table");
        check(HostAbi.hasHostHookTable(HostAbi.MC_26_4_1), "MC_26_4_1 has explicit hook-status table");
        check(!HostAbi.hasHostHookTable(0), "mcCode 0 has no hook-status table");
        check(!HostAbi.hasHostHookTable(260500), "future mcCode 260500 has no hook-status table");
        check((HostAbi.HOOK_WIRED_MASK & ~HostAbi.HOOK_VALID_MASK) == 0L,
            "HOOK_WIRED_MASK is a subset of HOOK_VALID_MASK");

        Path repo = Path.of("").toAbsolutePath().normalize();
        Path mainDir = repo.resolve("host/src/main/java");
        Path mc264Dir = repo.resolve("host/src/mc264/java");
        Path rtDir = repo.resolve("packages/runtime");
        Path capsPath = repo.resolve("packages/core/manifest/caps.blood");
        check(Files.isDirectory(mainDir) && Files.isDirectory(mc264Dir) && Files.isDirectory(rtDir),
            "repo source directories present under " + repo);
        String capsSrc = stripCommentsAndStrings(Files.readString(capsPath, StandardCharsets.UTF_8), false);
        check(capsSrc.contains("mc_code == wire.MC_26_4_1"),
            "manifest/caps.blood has explicit wire.MC_26_4_1 hook-table entry");
        check(capsSrc.contains("wire.canonical_hook_wired_mask()"),
            "manifest/caps.blood drives 26.4.1 hook mask from wire.canonical_hook_wired_mask()");

        // Map canonical HOOK_* names <-> bit indices and CMD_* names <-> opcodes from HostAbi.
        Map<String, Integer> hookByName = new HashMap<>();
        Map<Integer, String> hookNameByBit = new java.util.TreeMap<>();
        Map<String, Integer> cmdByName = new HashMap<>();
        Map<Integer, String> cmdNameByOp = new java.util.TreeMap<>();
        Map<String, Integer> evByName = new HashMap<>();
        for (java.lang.reflect.Field f : HostAbi.class.getFields()) {
            int mods = f.getModifiers();
            if (!java.lang.reflect.Modifier.isStatic(mods) || !java.lang.reflect.Modifier.isFinal(mods)) {
                continue;
            }
            String name = f.getName();
            if (name.startsWith("HOOK_") && f.getType() == long.class
                && !name.endsWith("_MASK") && !name.startsWith("HOOK_VESSEL_")) {
                long val = f.getLong(null);
                if (Long.bitCount(val) == 1) {
                    int bit = Long.numberOfTrailingZeros(val);
                    hookByName.put(name, bit);
                    hookNameByBit.put(bit, name);
                }
            } else if (name.startsWith("CMD_") && f.getType() == int.class
                && !name.endsWith("_BYTES") && !name.contains("_OFF_")) {
                int op = f.getInt(null);
                if (op > 0) {
                    cmdByName.put(name, op);
                    cmdNameByOp.put(op, name);
                }
            } else if (name.startsWith("EV_") && f.getType() == int.class) {
                evByName.put(name, f.getInt(null));
            }
        }
        check(hookNameByBit.size() == HostAbi.HOOK_ACTIVE_COUNT,
            "discovered all " + HostAbi.HOOK_ACTIVE_COUNT + " canonical HOOK_* constants, got " + hookNameByBit.size());
        check(cmdNameByOp.size() >= 41,
            "discovered canonical + additive CMD_* opcodes, got " + cmdNameByOp.size());

        // Ensure Mc264Hooks does not route into legacy MarrowBridge hook callbacks
        // (only wrapPackSources, clampTooltipScreenWidth, and clampToastRightX).
        String mc264HooksRaw = Files.readString(
            mainDir.resolve("com/marrow/hostcore/Mc264Hooks.java"), StandardCharsets.UTF_8);
        check(!mc264HooksRaw.contains("\"onWorldPre\"")
                && !mc264HooksRaw.contains("\"onRegisterContent\"")
                && !mc264HooksRaw.contains("\"onRegisterBlocks\"")
                && !mc264HooksRaw.contains("\"onRegisterItems\"")
                && !mc264HooksRaw.contains("\"onChunkLoad\"")
                && !mc264HooksRaw.contains("\"onChunkUnload\""),
            "Mc264Hooks does not invoke legacy BridgeAdapter hook callbacks");

        // 1. Scan real 26.4.1 HOOK_* dispatch sites (Java + native runtime).
        Set<Integer> dispatchedHooks = new java.util.TreeSet<>();
        java.util.regex.Pattern javaDispatch = java.util.regex.Pattern.compile(
            "\\b(?:dispatchIfActive|dispatchClientHookWithDimension|dispatchServerEvent)\\s*\\(\\s*HostAbi\\.(HOOK_[A-Z0-9_]+)\\s*[,)]"
        );
        java.util.regex.Pattern mc264EvRef = java.util.regex.Pattern.compile(
            "\\bHostAbi\\.(EV_[A-Z0-9_]+)\\b"
        );
        boolean mc264CallsInit = false;
        boolean mc264CallsResize = false;

        for (Path dir : List.of(mainDir, mc264Dir)) {
            boolean isMc264 = dir.equals(mc264Dir);
            List<Path> files;
            try (java.util.stream.Stream<Path> st = Files.walk(dir)) {
                files = st.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                    .sorted()
                    .toList();
            }
            for (Path p : files) {
                String fileName = p.getFileName().toString();
                if ("HostAbi.java".equals(fileName)) {
                    continue;
                }
                String stripped = stripCommentsAndStrings(Files.readString(p, StandardCharsets.UTF_8), true);
                if ("HostCoreRuntime.java".equals(fileName)) {
                    // Exclude legacy MarrowBridge.Hooks17/Dispatcher sink; 26.4.1 uses Mc264Adapter directly.
                    stripped = removeBraceBlock(stripped, "private static final class BridgeAdapter");
                }
                java.util.regex.Matcher dm = javaDispatch.matcher(stripped);
                while (dm.find()) {
                    Integer bit = hookByName.get(dm.group(1));
                    if (bit != null) {
                        dispatchedHooks.add(bit);
                    }
                }
                if (isMc264) {
                    if (stripped.contains("runtime.init(")) {
                        mc264CallsInit = true;
                    }
                    if (stripped.contains("runtime.onResize(")) {
                        mc264CallsResize = true;
                    }
                    if (stripped.contains("onBlockEvent(")) {
                        java.util.regex.Matcher em = mc264EvRef.matcher(stripped);
                        while (em.find()) {
                            Integer evKind = evByName.get(em.group(1));
                            if (evKind != null) {
                                long hb = WorldEventGate.hookBitForEvent(evKind);
                                if (hb != 0L && Long.bitCount(hb) == 1) {
                                    dispatchedHooks.add(Long.numberOfTrailingZeros(hb));
                                }
                            }
                        }
                    }
                }
            }
        }

        // Native runtime self-dispatched hooks (excluding tests).
        java.util.regex.Pattern rtDirectDispatch = java.util.regex.Pattern.compile(
            "\\b(?:dispatch_dynamic_mods(?:_with)?|rt_dispatch_dyn_boxed)\\s*\\([^)]*\\bwire\\.(HOOK_[A-Z0-9_]+)\\b"
        );
        boolean rtCallsBmodInit = false;
        boolean rtDispatchesConfigReload = false;
        List<Path> rtFiles;
        try (java.util.stream.Stream<Path> st = Files.walk(rtDir)) {
            rtFiles = st.filter(p -> Files.isRegularFile(p)
                    && p.toString().endsWith(".blood")
                    && !p.getFileName().toString().contains("test"))
                .sorted()
                .toList();
        }
        for (Path p : rtFiles) {
            String stripped = stripCommentsAndStrings(Files.readString(p, StandardCharsets.UTF_8), false);
            java.util.regex.Matcher rm = rtDirectDispatch.matcher(stripped);
            while (rm.find()) {
                String hname = rm.group(1);
                if ("HOOK_RESIZE".equals(hname) && !mc264CallsResize) {
                    continue;
                }
                Integer bit = hookByName.get(hname);
                if (bit != null) {
                    dispatchedHooks.add(bit);
                }
            }
            if (stripped.contains("wire.BMOD_OP_INIT") && stripped.contains("LoaderDyn.call(")) {
                rtCallsBmodInit = true;
            }
            if (stripped.contains("let hook_bit: u64 = wire.HOOK_CONFIG_RELOAD")
                && stripped.contains("rt_dispatch_config_reload_with")
                && stripped.contains("loader_dispatch_target(")) {
                rtDispatchesConfigReload = true;
            }
        }
        if (mc264CallsInit && rtCallsBmodInit) {
            dispatchedHooks.add(hookByName.get("HOOK_INIT"));
        }
        if (rtDispatchesConfigReload) {
            dispatchedHooks.add(hookByName.get("HOOK_CONFIG_RELOAD"));
        }

        for (Map.Entry<Integer, String> e : hookNameByBit.entrySet()) {
            int bit = e.getKey();
            String name = e.getValue();
            boolean wired = HostAbi.isHookWired(bit);
            boolean dispatched = dispatchedHooks.contains(bit);
            check(wired == dispatched,
                "hook wiring drift for " + name + " (bit " + bit + "): schema="
                    + (wired ? "Wired" : "SimOnly") + " actual="
                    + (dispatched ? "dispatched" : "no 26.4.1 dispatch site"));
        }

        // 2. Scan real 26.4.1 CMD_* handlers in Mc264Adapter and HostCoreRuntime.
        String adapterSrc = stripCommentsAndStrings(
            Files.readString(mc264Dir.resolve("com/marrow/mc264/Mc264Adapter.java"), StandardCharsets.UTF_8), true);
        String hcrSrc = stripCommentsAndStrings(
            Files.readString(mainDir.resolve("com/marrow/hostcore/HostCoreRuntime.java"), StandardCharsets.UTF_8), true);

        Set<Integer> serverHandled = new java.util.TreeSet<>();
        Set<Integer> clientHandled = new java.util.TreeSet<>();
        Set<Integer> adapterServerCases = new java.util.TreeSet<>();

        String onServerBody = extractBraceBody(adapterSrc, "public boolean onServerCommand(");
        String onClientBody = extractBraceBody(adapterSrc, "public boolean onClientCommand(");
        collectDirectCmdMatches(onServerBody, cmdByName, adapterServerCases);
        serverHandled.addAll(adapterServerCases);
        collectDelegatedCmdMatches(onServerBody, mainDir, mc264Dir, cmdByName, serverHandled);
        collectDirectCmdMatches(onClientBody, cmdByName, clientHandled);
        collectDelegatedCmdMatches(onClientBody, mainDir, mc264Dir, cmdByName, clientHandled);

        for (String invSig : new String[] {
            "public boolean onApplyInventoryCommand(",
            "public void onValidatedInventoryCommand("
        }) {
            if (!adapterSrc.contains(invSig)) {
                continue;
            }
            String invBody = extractBraceBody(adapterSrc, invSig);
            if (invBody.contains("CMD_SET_PLAYER_SLOT")) {
                serverHandled.add(HostAbi.CMD_SET_PLAYER_SLOT);
            }
            if (invBody.contains("CMD_SET_CARRIED")) {
                serverHandled.add(HostAbi.CMD_SET_CARRIED);
            }
            if (invBody.contains("CMD_DROP_ITEM")) {
                serverHandled.add(HostAbi.CMD_DROP_ITEM);
            }
        }

        String hcrServerBody = extractBraceBody(hcrSrc, "private void dispatchServerCommandRecord(");
        String hcrClientBody = extractBraceBody(hcrSrc, "private void dispatchClientCommandRecord(");
        collectInternalRuntimeCmdHandlers(hcrServerBody, cmdByName, serverHandled);
        collectInternalRuntimeCmdHandlers(hcrClientBody, cmdByName, clientHandled);

        // Cross-check compiled Mc264Adapter.onServerCommand switch cases when built with MARROW_MC264_CP.
        if (adapterClass != null && Files.isRegularFile(adapterClass)) {
            ClassModel am = ClassFile.of().parse(Files.readAllBytes(adapterClass));
            Set<Integer> bytecodeCases = new java.util.TreeSet<>();
            for (java.lang.classfile.MethodModel mm : am.methods()) {
                if (!"onServerCommand".equals(mm.methodName().stringValue())) {
                    continue;
                }
                mm.code().ifPresent(code -> {
                    for (java.lang.classfile.CodeElement el : code) {
                        if (el instanceof java.lang.classfile.instruction.LookupSwitchInstruction ls) {
                            for (java.lang.classfile.instruction.SwitchCase sc : ls.cases()) {
                                bytecodeCases.add(sc.caseValue());
                            }
                        } else if (el instanceof java.lang.classfile.instruction.TableSwitchInstruction ts) {
                            for (java.lang.classfile.instruction.SwitchCase sc : ts.cases()) {
                                bytecodeCases.add(sc.caseValue());
                            }
                        }
                    }
                });
            }
            check(bytecodeCases.equals(adapterServerCases),
                "Mc264Adapter.onServerCommand bytecode switch cases " + bytecodeCases
                    + " match source scan " + adapterServerCases);
        }

        for (Map.Entry<Integer, String> e : cmdNameByOp.entrySet()) {
            int op = e.getKey();
            String name = e.getValue();
            boolean handled;
            String domainLabel;
            if (op == HostAbi.CMD_WRAP) {
                domainLabel = "Shared";
                handled = serverHandled.contains(op) && clientHandled.contains(op);
            } else {
                long bit = 1L << op;
                if ((HostAbi.CMD_DOMAIN_SHARED_MASK & bit) != 0L) {
                    domainLabel = "Shared";
                    handled = serverHandled.contains(op) && clientHandled.contains(op);
                } else if ((HostAbi.CMD_DOMAIN_CLIENT_MASK & bit) != 0L) {
                    domainLabel = "Client";
                    handled = clientHandled.contains(op);
                } else if ((HostAbi.CMD_DOMAIN_SERVER_MASK & bit) != 0L) {
                    domainLabel = "Server";
                    handled = serverHandled.contains(op);
                } else {
                    throw new AssertionError("FAIL: command " + name + " (opcode " + op + ") missing from CMD_DOMAIN_*_MASK");
                }
            }
            boolean wired = HostAbi.isCmdWired(op);
            check(wired == handled,
                "command wiring drift for " + name + " (opcode " + op + ", domain " + domainLabel + "): schema="
                    + (wired ? "Wired" : "SimOnly") + " actual="
                    + (handled ? "handled" : "unhandled"));
        }
    }
    private static void testChunkIngestEncoderAndQueue() throws Exception {
        FfmNativeBackend backend = new FfmNativeBackend();
        ChunkIngestBridge.SectionEncoder enc = new ChunkIngestBridge.SectionEncoder();
        ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.SectionRecord.preallocated();
        short[] states = new short[ChunkIngestBridge.SECTION_VOLUME];
        short[] unpacked = new short[ChunkIngestBridge.SECTION_VOLUME];

        // uniformNibble checks.
        byte[] nib = new byte[ChunkIngestBridge.LIGHT_ARRAY_BYTES];
        check(ChunkIngestBridge.uniformNibble(nib, nib.length) == 0, "uniformNibble all-zero");
        java.util.Arrays.fill(nib, (byte) 0xFF);
        check(ChunkIngestBridge.uniformNibble(nib, nib.length) == 15, "uniformNibble all-15");
        java.util.Arrays.fill(nib, (byte) 0x77);
        check(ChunkIngestBridge.uniformNibble(nib, 128) == 7, "uniformNibble slice all-7");
        nib[0] = (byte) 0x78;
        check(ChunkIngestBridge.uniformNibble(nib, nib.length) == -1, "uniformNibble split nibble");
        nib[0] = (byte) 0x77;
        nib[2047] = (byte) 0x66;
        check(ChunkIngestBridge.uniformNibble(nib, nib.length) == -1, "uniformNibble tail mismatch");
        check(ChunkIngestBridge.uniformNibble(null, 0) == -1, "uniformNibble null");

        // SectionEncoder round-trips across UNIFORM, INDIRECT (bpe 1..8), and DIRECT (bpe 16).
        OffHeapRegion ring = ChunkIngestBridge.allocateRing(backend, 65536L);
        byte[] sky = new byte[ChunkIngestBridge.LIGHT_ARRAY_BYTES];
        byte[] blk = new byte[ChunkIngestBridge.LIGHT_ARRAY_BYTES];
        int[] biomes = new int[ChunkIngestBridge.BIOME_COUNT];
        for (int i = 0; i < sky.length; i++) {
            sky[i] = (byte) ((i * 3) & 0xFF);
            blk[i] = (byte) ((i * 5 + 1) & 0xFF);
        }
        for (int by = 0; by < 4; by++) {
            for (int bz = 0; bz < 4; bz++) {
                for (int bx = 0; bx < 4; bx++) {
                    biomes[(by << 4) | (bz << 2) | bx] = 100 + by * 16 + bz * 4 + bx;
                }
            }
        }

        // Uniform high u16 state (0xFEDC) + uniform light fills + biomes.
        java.util.Arrays.fill(states, (short) 0xFEDC);
        check(enc.encodeAndWriteIfFits(ring, -1, 2, -4, -3, 1, false, states, 15, 3, null, null, biomes),
            "encode uniform high u16");
        check(ChunkIngestBridge.readSection(ring, rec), "read uniform high u16");
        check(rec.opMode == ChunkIngestBridge.OP_UNIFORM && rec.bpe == 0, "uniform opMode/bpe");
        check(rec.dim == -1 && rec.sx == 2 && rec.sy == -4 && rec.sz == -3, "uniform coords");
        check(!rec.hasSkyArray() && rec.skyFill() == 15 && !rec.hasBlockArray() && rec.blockFill() == 3,
            "uniform light fills");
        check(rec.hasBiomes64() && java.util.Arrays.equals(rec.biomes, biomes), "uniform biomes round-trip");
        check(ChunkIngestBridge.unpackStates(rec, unpacked) == ChunkIngestBridge.SECTION_VOLUME, "uniform non-air count");
        check(java.util.Arrays.equals(states, unpacked), "uniform states round-trip");

        // Indirect paletted across bpe boundaries (2->1, 3->2, 5->3, 16->4, 17->5, 256->8).
        int[] palCounts = { 2, 3, 5, 16, 17, 256 };
        int[] expectedBpe = { 1, 2, 3, 4, 5, 8 };
        for (int c = 0; c < palCounts.length; c++) {
            int n = palCounts[c];
            for (int i = 0; i < states.length; i++) {
                int p = i % n;
                states[i] = (short) (p == 0 ? 0 : (0x8000 + p * 7));
            }
            check(enc.encodeAndWriteIfFits(ring, 0, c, 1, -c, 10 + c, c == 0, states, 0, 0, sky, blk, biomes),
                "encode indirect n=" + n);
            check(ChunkIngestBridge.readSection(ring, rec), "read indirect n=" + n);
            check(rec.opMode == ChunkIngestBridge.OP_INDIRECT_PALETTED && rec.bpe == expectedBpe[c],
                "indirect opMode/bpe n=" + n + " got bpe=" + rec.bpe);
            check(rec.paletteLen == n && rec.isPlayerEdit() == (c == 0), "indirect paletteLen/playerEdit n=" + n);
            check(rec.hasSkyArray() && java.util.Arrays.equals(rec.skyLight, sky), "indirect sky n=" + n);
            check(rec.hasBlockArray() && java.util.Arrays.equals(rec.blockLight, blk), "indirect blk n=" + n);
            ChunkIngestBridge.unpackStates(rec, unpacked);
            check(java.util.Arrays.equals(states, unpacked), "indirect states round-trip n=" + n);
        }

        // Direct global (257 and 300 distinct states, including 0xFFFF).
        for (int n : new int[] { 257, 300 }) {
            for (int i = 0; i < states.length; i++) {
                int p = i % n;
                states[i] = (short) (p == n - 1 ? 0xFFFF : p * 13);
            }
            check(enc.encodeAndWriteIfFits(ring, 1, 0, 5, 0, 50 + n, true, states, 12, 0, null, blk, biomes),
                "encode direct n=" + n);
            check(ChunkIngestBridge.readSection(ring, rec), "read direct n=" + n);
            check(rec.opMode == ChunkIngestBridge.OP_DIRECT_GLOBAL && rec.bpe == 16 && rec.longCount == 1024,
                "direct opMode/bpe/longCount n=" + n);
            ChunkIngestBridge.unpackStates(rec, unpacked);
            check(java.util.Arrays.equals(states, unpacked), "direct states round-trip n=" + n);
        }
        // SectionEncoder int[] (u32) round-trips: stays compact for <= 65535, widens losslessly for > 65535 (#674).
        int[] states32 = new int[ChunkIngestBridge.SECTION_VOLUME];
        int[] unpacked32 = new int[ChunkIngestBridge.SECTION_VOLUME];
        java.util.Arrays.fill(states32, 0xFFFF);
        check(enc.encodeAndWriteIfFits(ring, 0, 0, 0, 0, 600, false, states32, 15, 0, null, null, null),
            "encode int[] compact uniform");
        check(ChunkIngestBridge.readSection(ring, rec) && rec.opMode == ChunkIngestBridge.OP_UNIFORM,
            "int[] <=65535 uniform stays OP_UNIFORM");
        for (int i = 0; i < states32.length; i++) {
            states32[i] = (i % 5) * 1000;
        }
        check(enc.encodeAndWriteIfFits(ring, 0, 0, 0, 0, 601, false, states32, 15, 0, null, null, null),
            "encode int[] compact indirect");
        check(ChunkIngestBridge.readSection(ring, rec) && rec.opMode == ChunkIngestBridge.OP_INDIRECT_PALETTED,
            "int[] <=65535 indirect stays OP_INDIRECT_PALETTED");
        for (int i = 0; i < states32.length; i++) {
            states32[i] = i % 260;
        }
        check(enc.encodeAndWriteIfFits(ring, 0, 0, 0, 0, 602, false, states32, 15, 0, null, null, null),
            "encode int[] compact direct");
        check(ChunkIngestBridge.readSection(ring, rec)
                && rec.opMode == ChunkIngestBridge.OP_DIRECT_GLOBAL && rec.bpe == 16 && rec.longCount == 1024,
            "int[] <=65535 direct stays bpe=16");

        for (int st : new int[] { 65536, 67088, 70000, 131072, Integer.MAX_VALUE }) {
            java.util.Arrays.fill(states32, st);
            check(enc.encodeAndWriteIfFits(ring, 0, 1, 2, 3, 610, false, states32, 14, 2, null, null, null),
                "encode u32 uniform st=" + st);
            check(ChunkIngestBridge.readSection(ring, rec), "read u32 uniform st=" + st);
            check(rec.opMode == ChunkIngestBridge.OP_UNIFORM_U32 && rec.totalBytes == 40,
                "u32 uniform op/size st=" + st);
            check(ChunkIngestBridge.unpackStatesU32(rec, unpacked32) == ChunkIngestBridge.SECTION_VOLUME,
                "u32 uniform nonAir st=" + st);
            check(java.util.Arrays.equals(states32, unpacked32), "u32 uniform round-trip st=" + st);
        }

        for (int n : new int[] { 2, 3, 5, 16, 17, 256 }) {
            for (int i = 0; i < states32.length; i++) {
                int p = i % n;
                states32[i] = p == 0 ? 0 : (p == 1 ? 65536 : (p == 2 ? 70000 : (p == n - 1 ? 131072 : 67088 + p)));
            }
            check(enc.encodeAndWriteIfFits(ring, 0, 2, 3, 4, 620 + n, true, states32, 0, 0, sky, blk, biomes),
                "encode u32 indirect n=" + n);
            check(ChunkIngestBridge.readSection(ring, rec), "read u32 indirect n=" + n);
            check(rec.opMode == ChunkIngestBridge.OP_INDIRECT_PALETTED_U32 && rec.paletteLen == n,
                "u32 indirect op/palLen n=" + n);
            ChunkIngestBridge.unpackStatesU32(rec, unpacked32);
            check(java.util.Arrays.equals(states32, unpacked32), "u32 indirect round-trip n=" + n);
        }

        // Direct global >256 distinct states, with the widest state at index 4095 (after palette overflow break).
        int[][] directWideCases = {
            { 65536, 17, 1366 },
            { 70000, 17, 1366 },
            { 131072, 18, 1366 },
            { Integer.MAX_VALUE, 31, 2048 },
            { 0x8000_0001, 32, 2048 },
        };
        for (int[] dc : directWideCases) {
            for (int i = 0; i < states32.length; i++) {
                states32[i] = i % 300;
            }
            states32[4095] = dc[0];
            check(enc.encodeAndWriteIfFits(ring, 0, 3, 4, 5, 700 + dc[1], false, states32, 0, 0, sky, blk, biomes),
                "encode u32 direct max=" + Integer.toUnsignedString(dc[0]));
            check(ChunkIngestBridge.readSection(ring, rec), "read u32 direct bpe=" + dc[1]);
            check(rec.opMode == ChunkIngestBridge.OP_DIRECT_GLOBAL && rec.bpe == dc[1] && rec.longCount == dc[2],
                "u32 direct op/bpe/longs want bpe=" + dc[1] + " got " + rec.bpe + "/" + rec.longCount);
            ChunkIngestBridge.unpackStatesU32(rec, unpacked32);
            check(java.util.Arrays.equals(states32, unpacked32), "u32 direct round-trip bpe=" + dc[1]);
        }
        // SectionEncoder.encodePalettedAndWriteIfFits byte-identity against encodeAndWriteIfFits(int[]) (#992).
        testEncodePalettedByteIdentity(backend, sky, blk, biomes);
        check(ChunkIngestBridge.dropped(ring) == 0L, "zero drops on encoder round-trips");

        // hasSpace wrap-around and full-ring backpressure without incrementing dropped.
        // A uniform record without optional arrays is 32 + 8 = 40 bytes.
        OffHeapRegion tiny = ChunkIngestBridge.allocateRing(backend, 128L);
        check(!ChunkIngestBridge.hasSpace(tiny, 136), "hasSpace rejects record larger than cap");
        check(ChunkIngestBridge.hasSpace(tiny, 40), "hasSpace empty ring");
        ChunkIngestQueue q = new ChunkIngestQueue(64, 16);
        check(q.enqueueColumnLoad(0, 3, 4, -2, 2), "enqueue 5-section column");
        check(q.pendingSectionCount() == 5 && q.loadedColumnCount() == 1, "5 pending sections, 1 loaded column");
        // Ignore out-of-range padding section and unknown column; deduplicate in-range section.
        check(!q.enqueueSection(0, 3, -3, 4, false), "ignore below minSy");
        check(!q.enqueueSection(0, 3, 3, 4, false), "ignore above maxSy");
        check(!q.enqueueSection(0, 99, 0, 99, true), "ignore unloaded column");
        check(q.enqueueSection(0, 3, 0, 4, false), "dedup bulk section");
        check(q.pendingSectionCount() == 5, "dedup keeps count 5");
        // Promote sy=2 to priority via playerEdit=true.
        check(q.enqueueSection(0, 3, 2, 4, true), "promote priority section");
        check(q.pendingSectionCount() == 5, "promotion keeps count 5");

        ChunkIngestQueue.SectionWriter uniformWriter = (r, dim, sx, sy, sz, gen, edit) ->
            enc.writeUniformIfFits(r, dim, sx, sy, sz, gen, edit, sy + 100, 15, 0, null, null, null)
                ? ChunkIngestQueue.WriteOutcome.WRITTEN
                : ChunkIngestQueue.WriteOutcome.RING_FULL;

        // 128 B ring fits 3 x 40 B = 120 B; 4th section must stay queued with dropped == 0.
        int w1 = q.drain(tiny, 16, 16, uniformWriter);
        check(w1 == 3, "first drain wrote 3 of 5 sections, got " + w1);
        check(q.pendingSectionCount() == 2, "2 sections remain queued after ring-full");
        check(q.emittedColumnCount() == 1, "column marked emitted");
        check(ChunkIngestBridge.dropped(tiny) == 0L, "ring-full backpressure does not increment dropped");

        // Verify priority section sy=2 came out first with FLAG_PLAYER_EDIT, followed by -2, -1.
        check(ChunkIngestBridge.readSection(tiny, rec) && rec.sy == 2 && rec.isPlayerEdit(), "priority sy=2 first");
        check(ChunkIngestBridge.readSection(tiny, rec) && rec.sy == -2 && !rec.isPlayerEdit(), "bulk sy=-2 second");
        check(ChunkIngestBridge.readSection(tiny, rec) && rec.sy == -1 && !rec.isPlayerEdit(), "bulk sy=-1 third");
        check(!ChunkIngestBridge.readSection(tiny, rec), "tiny ring empty after 3 reads");

        // Now head=120 (8 B tail left), so next 40 B record wraps to offset 0 and drains remaining 2 (sy=0, 1).
        int w2 = q.drain(tiny, 16, 16, uniformWriter);
        check(w2 == 2 && q.isIdle(), "second drain writes remaining 2 sections across wrap");
        check(ChunkIngestBridge.readSection(tiny, rec) && rec.sy == 0, "wrapped sy=0");
        check(ChunkIngestBridge.readSection(tiny, rec) && rec.sy == 1, "wrapped sy=1");
        check(ChunkIngestBridge.dropped(tiny) == 0L, "zero drops across wrap");

        // Unload before emit cancels pending sections without queueing OP_UNLOAD_COLUMN.
        check(q.enqueueColumnLoad(0, 7, 8, 0, 1), "enqueue unemitted column");
        q.enqueueColumnUnload(0, 7, 8);
        check(q.pendingSectionCount() == 0 && q.pendingUnloadCount() == 0, "unemitted unload emits nothing");

        // Unload then reload an emitted column: OP_UNLOAD_COLUMN must drain strictly before new loads.
        q.enqueueColumnUnload(0, 3, 4);
        check(q.pendingUnloadCount() == 1 && q.emittedColumnCount() == 0, "emitted unload queued");
        check(q.enqueueColumnLoad(0, 3, 4, 0, 0), "reload column before drain");
        // Fill ring so unload cannot fit; verify load does not jump ahead of unload.
        ChunkIngestBridge.resetRing(tiny);
        check(enc.writeUniformIfFits(tiny, 0, 0, 0, 0, 1, false, 1, 0, 0, null, null, null), "fill 1");
        check(enc.writeUniformIfFits(tiny, 0, 0, 0, 0, 2, false, 1, 0, 0, null, null, null), "fill 2");
        check(enc.writeUniformIfFits(tiny, 0, 0, 0, 0, 3, false, 1, 0, 0, null, null, null), "fill 3");
        check(q.drain(tiny, 16, 16, uniformWriter) == 0, "blocked unload prevents load from jumping ahead");
        check(q.pendingUnloadCount() == 1 && q.pendingSectionCount() == 1, "both unload and load retained");
        ChunkIngestBridge.resetRing(tiny);
        check(q.drain(tiny, 16, 16, uniformWriter) == 2, "unload + reload both drained");
        check(ChunkIngestBridge.readSection(tiny, rec)
            && rec.opMode == ChunkIngestBridge.OP_UNLOAD_COLUMN && rec.sx == 3 && rec.sy == 0 && rec.sz == 4,
            "OP_UNLOAD_COLUMN emitted before reload");
        check(ChunkIngestBridge.readSection(tiny, rec)
            && rec.opMode == ChunkIngestBridge.OP_UNIFORM && rec.sx == 3 && rec.sy == 0 && rec.sz == 4,
            "reloaded section emitted after OP_UNLOAD_COLUMN");

        // pruneColumns affects only the requested dimension.
        ChunkIngestBridge.resetRing(tiny);
        check(q.enqueueColumnLoad(-1, 1, 1, 0, 0), "enqueue nether column");
        check(q.drain(tiny, 16, 16, uniformWriter) == 1, "drain nether column");
        check(ChunkIngestBridge.readSection(tiny, rec) && rec.dim == -1, "read nether column");
        check(q.pruneColumns(0, (cx, cz) -> false) == 1, "prune overworld column only");
        check(q.loadedColumnCount() == 1 && q.pendingUnloadCount() == 1, "nether column kept, overworld unload queued");

        // unloadAllTracked preserves existing pending unloads and adds remaining emitted columns.
        check(q.enqueueColumnLoad(-1, 2, 2, 0, 1), "enqueue unemitted nether column");
        q.unloadAllTracked();
        check(q.loadedColumnCount() == 0 && q.emittedColumnCount() == 0
            && q.pendingSectionCount() == 0 && q.pendingUnloadCount() == 2,
            "unloadAllTracked clears pending loads and queues all emitted unloads");
        ChunkIngestBridge.resetRing(tiny);
        check(q.drainUnloadsOnly(tiny, 16) == 2 && q.isIdle(), "drainUnloadsOnly drains both unloads");

        // Bounded overflow tracking and reset.
        ChunkIngestQueue bounded = new ChunkIngestQueue(2, 1);
        check(!bounded.enqueueColumnLoad(0, 0, 0, 0, 3), "bounded queue reports overflow");
        check(bounded.pendingSectionCount() == 2 && bounded.overflowedSections() == 2L, "bounded queue cap enforced");
        bounded.reset();
        check(bounded.isIdle() && bounded.loadedColumnCount() == 0 && bounded.emittedColumnCount() == 0, "reset clears all");

        // Default caps cover full vanilla RD 32 (65 * 65 * 24 = 101,400 sections) and match world_mirror.MAX_SECTIONS.
        check(ChunkIngestQueue.DEFAULT_MAX_PENDING_SECTIONS == 131_072, "default max pending sections == 131,072");
        check(ChunkIngestQueue.DEFAULT_MAX_MIRROR_SECTIONS == 131_072, "default max mirror sections == 131,072");
        check(ChunkIngestQueue.DEFAULT_SERVER_MAX_MIRROR_SECTIONS == 524_288, "default server max mirror sections == 524,288");
        check(ChunkIngestQueue.MIN_CONFIGURABLE_MIRROR_SECTIONS == 1_024, "min configurable mirror sections == 1,024");
        check(ChunkIngestQueue.MAX_CONFIGURABLE_MIRROR_SECTIONS == 2_097_152, "max configurable mirror sections == 2,097,152");
        check(ChunkIngestQueue.defaultMaxMirrorSections(false) == 131_072, "client default == 131,072");
        check(ChunkIngestQueue.defaultMaxMirrorSections(true) == 524_288, "server default == 524,288");

        // Dedicated-server budget admits 13 spread-out Overworld players at VD 10 (137,592 sections)
        // without overflowing pendingLoads, deferring columns, or needing eviction anchors.
        ChunkIngestQueue srvQ = ChunkIngestQueue.forMirrorBudget(ChunkIngestQueue.DEFAULT_SERVER_MAX_MIRROR_SECTIONS);
        check(srvQ.maxMirrorSections() == 524_288, "forMirrorBudget preserves server cap");
        for (int p = 0; p < 13; p++) {
            int ox = (p - 6) * 200;
            for (int dx = -10; dx <= 10; dx++) {
                for (int dz = -10; dz <= 10; dz++) {
                    check(srvQ.enqueueColumnLoad(0, ox + dx, dz, -4, 19), "enqueue 13-player column");
                }
            }
        }
        check(srvQ.loadedColumnCount() == 13 * 441, "13-player loaded columns == 5,733");
        check(srvQ.pendingSectionCount() == 137_592, "13-player pending sections == 137,592");
        check(srvQ.overflowedSections() == 0L, "13-player zero overflowed sections");
        check(srvQ.deferredColumnCount() == 0, "13-player zero deferred columns");
        check(!srvQ.needsAnchors(), "13-player does not trigger eviction anchors on server default");
        srvQ.reset();

        // Raising setMaxMirrorSections allows deferred columns to re-admit on the next drain.
        ChunkIngestQueue growQ = new ChunkIngestQueue(64, 16, 2);
        OffHeapRegion growRing = ChunkIngestBridge.allocateRing(backend, 16_384L);
        ChunkIngestQueue.SectionWriter growWriter = (r, dim, sx, sy, sz, gen, edit) ->
            enc.writeUniformIfFits(r, dim, sx, sy, sz, gen, edit, 1, 15, 0, null, null, null)
                ? ChunkIngestQueue.WriteOutcome.WRITTEN
                : ChunkIngestQueue.WriteOutcome.RING_FULL;
        growQ.enqueueColumnLoad(0, 0, 0, 0, 1);
        growQ.enqueueColumnLoad(0, 5, 0, 0, 1);
        growQ.drain(growRing, 16, 16, List.of(), growWriter);
        check(growQ.emittedSectionCount() == 2 && growQ.deferredColumnCount() == 1, "second column deferred at cap 2");
        growQ.setMaxMirrorSections(4);
        check(growQ.maxMirrorSections() == 4, "setMaxMirrorSections updates cap");
        growQ.drain(growRing, 16, 16, List.of(), growWriter);
        check(growQ.emittedSectionCount() == 4 && growQ.deferredColumnCount() == 0, "deferred column re-admitted after raising cap");

        // Mirror budget: fill to cap, move away until start area is evicted, move back with NO block edits,
        // and verify every start-area section is re-sent and readable again without ever exceeding the cap.
        OffHeapRegion budgetRing = ChunkIngestBridge.allocateRing(backend, 65_536L);
        ChunkIngestQueue bq = new ChunkIngestQueue(128, 32, 4); // 2 columns of 2 sections each
        ChunkIngestQueue.SectionWriter stateByCoordWriter = (r, dim, sx, sy, sz, gen, edit) -> {
            int stateId = 1000 + (dim == -1 ? 5000 : 0) + sx * 10 + sy;
            return enc.writeUniformIfFits(r, dim, sx, sy, sz, gen, edit, stateId, 15, 0, null, null, null)
                ? ChunkIngestQueue.WriteOutcome.WRITTEN
                : ChunkIngestQueue.WriteOutcome.RING_FULL;
        };
        java.util.HashMap<ChunkIngestQueue.SectionKey, Integer> mirrorView = new java.util.HashMap<>();
        Runnable applyBudgetRing = () -> {
            while (ChunkIngestBridge.readSection(budgetRing, rec)) {
                if (rec.opMode == ChunkIngestBridge.OP_UNLOAD_COLUMN) {
                    int ud = rec.dim;
                    int ux = rec.sx;
                    int uz = rec.sz;
                    mirrorView.keySet().removeIf(k -> k.dim() == ud && k.sx() == ux && k.sz() == uz);
                } else {
                    check(rec.opMode == ChunkIngestBridge.OP_UNIFORM, "budget record is uniform");
                    mirrorView.put(
                        new ChunkIngestQueue.SectionKey(rec.dim, rec.sx, rec.sy, rec.sz),
                        rec.palette[0] & 0xFFFF
                    );
                    check(mirrorView.size() <= 4, "mirror never exceeds 4-section cap (got " + mirrorView.size() + ")");
                }
            }
        };

        check(bq.enqueueColumnLoad(0, 0, 0, 0, 1), "budget enqueue A(0,0)");
        check(bq.enqueueColumnLoad(0, 1, 0, 0, 1), "budget enqueue B(1,0)");
        check(!bq.needsAnchors(), "below/at budget needs no anchors");
        check(bq.drain(budgetRing, 32, 32, java.util.List.of(new ChunkIngestQueue.Anchor(0, 0, 0)), stateByCoordWriter) == 4,
            "budget drains A and B");
        applyBudgetRing.run();
        check(bq.emittedColumnCount() == 2 && bq.emittedSectionCount() == 4 && bq.deferredColumnCount() == 0,
            "budget holds A and B (4 sections)");
        check(Integer.valueOf(1000).equals(mirrorView.get(new ChunkIngestQueue.SectionKey(0, 0, 0, 0)))
            && Integer.valueOf(1011).equals(mirrorView.get(new ChunkIngestQueue.SectionKey(0, 1, 1, 0))),
            "start area A and B readable");

        // Farther incoming column E(500,0) is deferred without evicting A or B.
        check(bq.enqueueColumnLoad(0, 500, 0, 0, 1), "budget enqueue far E(500,0)");
        check(bq.needsAnchors(), "over budget requests anchors");
        check(bq.drain(budgetRing, 32, 32, java.util.List.of(new ChunkIngestQueue.Anchor(0, 0, 0)), stateByCoordWriter) == 0,
            "far column E deferred without writes");
        check(bq.deferredColumnCount() == 1 && bq.evictedColumns() == 0L && bq.deferredEvents() == 1L,
            "far column E tracked as deferred");
        check(bq.enqueueSection(0, 500, 0, 0, true) && bq.pendingSectionCount() == 0,
            "edit on deferred column stays coalesced until re-admission");

        // Player moves to (100,0) and loads C(100,0) and D(101,0): A and B are unloaded ahead of C and D.
        check(bq.enqueueColumnLoad(0, 100, 0, 0, 1), "budget enqueue C(100,0)");
        check(bq.enqueueColumnLoad(0, 101, 0, 0, 1), "budget enqueue D(101,0)");
        check(bq.drain(budgetRing, 32, 32, java.util.List.of(new ChunkIngestQueue.Anchor(0, 100, 0)), stateByCoordWriter) == 6,
            "budget writes 2 unloads + 4 sections for C and D");
        applyBudgetRing.run();
        check(bq.evictedColumns() == 2L && bq.deferredColumnCount() == 3 && bq.emittedSectionCount() == 4,
            "A and B evicted to deferred alongside E");
        check(!mirrorView.containsKey(new ChunkIngestQueue.SectionKey(0, 0, 0, 0))
            && !mirrorView.containsKey(new ChunkIngestQueue.SectionKey(0, 1, 0, 0)),
            "start area A and B evicted after moving away");
        check(Integer.valueOf(2000).equals(mirrorView.get(new ChunkIngestQueue.SectionKey(0, 100, 0, 0)))
            && Integer.valueOf(2011).equals(mirrorView.get(new ChunkIngestQueue.SectionKey(0, 101, 1, 0))),
            "destination C and D readable");

        // Player moves back to (0,0) with NO block changes and NO new enqueueColumnLoad: A and B are re-sent.
        check(bq.drain(budgetRing, 32, 32, java.util.List.of(new ChunkIngestQueue.Anchor(0, 0, 0)), stateByCoordWriter) == 6,
            "returning player re-sends A and B after unloading C and D");
        applyBudgetRing.run();
        check(Integer.valueOf(1000).equals(mirrorView.get(new ChunkIngestQueue.SectionKey(0, 0, 0, 0)))
            && Integer.valueOf(1001).equals(mirrorView.get(new ChunkIngestQueue.SectionKey(0, 0, 1, 0)))
            && Integer.valueOf(1010).equals(mirrorView.get(new ChunkIngestQueue.SectionKey(0, 1, 0, 0)))
            && Integer.valueOf(1011).equals(mirrorView.get(new ChunkIngestQueue.SectionKey(0, 1, 1, 0))),
            "start area A and B readable again on return with zero block changes");
        check(!mirrorView.containsKey(new ChunkIngestQueue.SectionKey(0, 100, 0, 0))
            && !mirrorView.containsKey(new ChunkIngestQueue.SectionKey(0, 101, 0, 0)),
            "far C and D evicted on return");

        // Cross-dimension teleport to Nether (-1, 0, 0) evicts Overworld column first.
        check(bq.enqueueColumnLoad(-1, 0, 0, 0, 1), "budget enqueue Nether N(0,0)");
        check(bq.drain(budgetRing, 32, 32, java.util.List.of(new ChunkIngestQueue.Anchor(-1, 0, 0)), stateByCoordWriter) == 3,
            "Nether load evicts 1 Overworld column and writes 2 sections");
        applyBudgetRing.run();
        check(Integer.valueOf(6000).equals(mirrorView.get(new ChunkIngestQueue.SectionKey(-1, 0, 0, 0)))
            && Integer.valueOf(6001).equals(mirrorView.get(new ChunkIngestQueue.SectionKey(-1, 0, 1, 0))),
            "Nether section readable after cross-dim eviction");

        // Unloading Nether frees room so the evicted start-area column is re-admitted without evicting.
        long evBefore = bq.evictedColumns();
        bq.enqueueColumnUnload(-1, 0, 0);
        check(bq.drain(budgetRing, 32, 32, java.util.List.of(new ChunkIngestQueue.Anchor(0, 0, 0)), stateByCoordWriter) == 3,
            "unloading Nether frees room and re-admits closest deferred Overworld column");
        applyBudgetRing.run();
        check(bq.evictedColumns() == evBefore && bq.emittedSectionCount() == 4, "no extra eviction when room freed");
        check(mirrorView.containsKey(new ChunkIngestQueue.SectionKey(0, 0, 0, 0))
            && mirrorView.containsKey(new ChunkIngestQueue.SectionKey(0, 1, 0, 0)),
            "both A and B restored once Nether unloads");

        // Pending-queue burst overflow of a new column still reports overflow and re-queues once drained.
        ChunkIngestQueue burst = new ChunkIngestQueue(2, 8, 8);
        check(burst.enqueueColumnLoad(0, 0, 0, 0, 1), "burst enqueue col 0");
        check(!burst.enqueueColumnLoad(0, 1, 0, 0, 1), "burst col 1 reports pending overflow");
        check(burst.overflowedSections() == 2L && burst.deferredColumnCount() == 1, "overflowed col 1 held in deferred");
        check(burst.drain(budgetRing, 8, 8, uniformWriter) == 2, "burst drains col 0");
        check(burst.drain(budgetRing, 8, 8, uniformWriter) == 2, "burst re-admits and drains overflowed col 1");
        check(burst.deferredColumnCount() == 0 && burst.emittedColumnCount() == 2, "burst both columns emitted");

        // writeColumnNow writes directly under drainLock, flushes a pending unload for the same
        // column first, drops written sections from pending queues, and returns false on RING_FULL.
        ChunkIngestQueue syncQ = new ChunkIngestQueue(64, 16, 64);
        OffHeapRegion syncRing = ChunkIngestBridge.allocateRing(backend, 4096L);
        check(syncQ.enqueueColumnLoad(0, -3, 7, 0, 1), "syncQ enqueue (-3, 7)");
        check(syncQ.writeColumnNow(syncRing, 0, -3, 7, 0, 1, uniformWriter), "writeColumnNow succeeds");
        check(syncQ.pendingSectionCount() == 0 && syncQ.emittedColumnCount() == 1,
            "writeColumnNow clears pending sections and marks column emitted");
        syncQ.enqueueColumnUnload(0, -3, 7);
        check(syncQ.pendingUnloadCount() == 1, "syncQ queues unload for (-3, 7)");
        check(syncQ.enqueueColumnLoad(0, -3, 7, 0, 1), "syncQ re-enqueues (-3, 7)");
        check(syncQ.writeColumnNow(syncRing, 0, -3, 7, 0, 1, uniformWriter),
            "writeColumnNow drains prior unload before writing sections");
        check(syncQ.pendingUnloadCount() == 0 && syncQ.pendingSectionCount() == 0,
            "syncQ unload and pending sections both cleared");
        // Return false immediately when the ring refuses a section, leaving unwritten section queued.
        check(syncQ.enqueueColumnLoad(0, 0, 0, 0, 2), "syncQ enqueue (0, 0)");
        ChunkIngestQueue.SectionWriter failAtSy1 = (r, d, sx, sy, sz, gen, pe) ->
            sy == 1 ? ChunkIngestQueue.WriteOutcome.RING_FULL : uniformWriter.write(r, d, sx, sy, sz, gen, pe);
        check(!syncQ.writeColumnNow(syncRing, 0, 0, 0, 0, 2, failAtSy1),
            "writeColumnNow returns false on RING_FULL");
        check(syncQ.pendingSectionCount() == 2, "writeColumnNow keeps unwritten sections queued on RING_FULL");

        // #361: reason flags (bits 13..15), COLUMN_END, transient load+unload preservation, and flushAndUnloadColumn.
        OffHeapRegion fRing = ChunkIngestBridge.allocateRing(backend, 16384L);
        ChunkIngestQueue fq = new ChunkIngestQueue(256, 128, 256);
        ChunkIngestQueue.FlaggedSectionWriter flaggedWriter = (r, d, sx, sy, sz, gen, pe, extra) ->
            enc.writeUniformIfFits(r, d, sx, sy, sz, gen, pe, sy + 200, 15, 0, null, null, null, extra)
                ? ChunkIngestQueue.WriteOutcome.WRITTEN
                : ChunkIngestQueue.WriteOutcome.RING_FULL;
        check(!fq.enqueueColumnBiomes(0, 50, 50, 0, 1), "enqueueColumnBiomes ignores unloaded column");
        check(fq.enqueueColumnLoad(0, 1, 1, 0, 2), "fq load (1,1)");
        check(fq.drainFlagged(fRing, 16, 16, List.of(), flaggedWriter) == 3, "fq drains 3 sections");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.sy == 0 && !rec.isColumnEnd(), "sy=0 not COLUMN_END");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.sy == 1 && !rec.isColumnEnd(), "sy=1 not COLUMN_END");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.sy == 2 && rec.isColumnEnd()
            && !rec.isReasonLightOnly() && !rec.isReasonBiomeOnly(), "sy=2 has COLUMN_END only");

        // Light-only, biome-only, light+biome coalesced, and block-edit dominance.
        check(fq.enqueueSection(0, 1, 0, 1, false, ChunkIngestQueue.REASON_LIGHT), "enqueue light sy=0");
        check(fq.enqueueSection(0, 1, 0, 1, false, ChunkIngestQueue.REASON_BIOME), "merge biome sy=0");
        check(fq.enqueueSection(0, 1, 1, 1, false, ChunkIngestQueue.REASON_LIGHT), "enqueue light sy=1");
        check(fq.enqueueSection(0, 1, 1, 1, true), "block edit dominates light sy=1");
        check(fq.enqueueColumnBiomes(0, 1, 1, 2, 2), "enqueueColumnBiomes sy=2");
        check(fq.drainFlagged(fRing, 16, 16, List.of(), flaggedWriter) == 3, "fq drains 3 tagged updates");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.sy == 1 && rec.isPlayerEdit()
            && !rec.isReasonLightOnly() && !rec.isReasonBiomeOnly(), "block edit clears light-only");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.sy == 0
            && rec.isReasonLightOnly() && rec.isReasonBiomeOnly() && !rec.isColumnEnd(), "sy=0 light+biome");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.sy == 2
            && !rec.isReasonLightOnly() && rec.isReasonBiomeOnly() && rec.isColumnEnd(), "sy=2 biome+COLUMN_END");

        // Same-tick load+unload with preserveTransient=true drains sections then OP_UNLOAD_COLUMN.
        check(fq.enqueueColumnLoad(0, 2, 2, 0, 1), "fq load transient (2,2)");
        fq.enqueueColumnUnload(0, 2, 2, true);
        check(fq.transientColumnCount() == 1 && fq.pendingSectionCount() == 2, "transient column preserved");
        check(fq.drainFlagged(fRing, 16, 16, List.of(), flaggedWriter) == 3, "transient drains 2 secs + unload");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.opMode == ChunkIngestBridge.OP_UNIFORM && rec.sy == 0, "tr sy=0");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.opMode == ChunkIngestBridge.OP_UNIFORM && rec.sy == 1 && rec.isColumnEnd(), "tr sy=1 end");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.opMode == ChunkIngestBridge.OP_UNLOAD_COLUMN && rec.sx == 2 && rec.sz == 2, "tr unload");
        check(fq.transientColumnCount() == 0 && fq.emittedColumnCount() == 1, "transient cleaned up");

        // flushAndUnloadColumn writes live pending sections + OP_UNLOAD_COLUMN synchronously.
        check(fq.enqueueColumnLoad(0, 3, 3, 0, 1), "fq load (3,3)");
        check(fq.flushAndUnloadColumn(fRing, 0, 3, 3, 0, 1, flaggedWriter), "flushAndUnloadColumn succeeds");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.sx == 3 && rec.sy == 0 && !rec.isColumnEnd(), "flush sy=0");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.sx == 3 && rec.sy == 1 && rec.isColumnEnd(), "flush sy=1 end");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.opMode == ChunkIngestBridge.OP_UNLOAD_COLUMN && rec.sx == 3, "flush unload");
        check(!fq.hasPendingColumnSections(0, 3, 3) && fq.pendingUnloadCount() == 0, "flush leaves no ghost");

        // flushAndUnloadColumn partial RING_FULL still queues OP_UNLOAD_COLUMN for written sections.
        check(fq.enqueueColumnLoad(0, 4, 4, 0, 1), "fq load (4,4)");
        ChunkIngestQueue.FlaggedSectionWriter failSecond = (r, d, sx, sy, sz, gen, pe, extra) ->
            sy == 1 ? ChunkIngestQueue.WriteOutcome.RING_FULL : flaggedWriter.write(r, d, sx, sy, sz, gen, pe, extra);
        check(!fq.flushAndUnloadColumn(fRing, 0, 4, 4, 0, 1, failSecond), "partial flush returns false");
        check(fq.pendingUnloadCount() == 1 && !fq.hasPendingColumnSections(0, 4, 4), "partial flush queues unload");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.sx == 4 && rec.sy == 0, "partial flush wrote sy=0");
        check(fq.drainUnloadsOnly(fRing, 8) == 1, "partial flush unload drains");
        check(ChunkIngestBridge.readSection(fRing, rec) && rec.opMode == ChunkIngestBridge.OP_UNLOAD_COLUMN && rec.sx == 4, "partial unload rec");

        // 64-column transient preservation bound.
        ChunkIngestQueue capQ = new ChunkIngestQueue(512, 256, 512);
        for (int i = 0; i < 70; i++) {
            capQ.enqueueColumnLoad(0, i, 0, 0, 0);
            capQ.enqueueColumnUnload(0, i, 0, true);
        }
        check(capQ.transientColumnCount() == ChunkIngestQueue.DEFAULT_MAX_TRANSIENT_COLUMNS,
            "transientColumnCount capped at 64");

        // #948: flushSectionAndPriorityNow writes target + face-adjacent + bounded FIFO priority,
        // drains stale unloads first, preserves COLUMN_END and u32 state IDs > 65535, requeues on
        // RING_FULL, and leaves over-budget un-emitted or deferred columns queued without deferring.
        {
            OffHeapRegion pRing = ChunkIngestBridge.allocateRing(backend, 65536L);
            ChunkIngestQueue pq = new ChunkIngestQueue(256, 128, 256);
            check(!pq.isColumnLoaded(0, 0, 0), "i948: unloaded column reports false");
            check(!pq.hasPendingSectionOrPriority(0, 0, 3, 0), "i948: empty queue has nothing pending");

            // Load target column (0, 0) [sy 0..4] plus 10 unrelated columns (10..19, 0) [sy 0].
            check(pq.enqueueColumnLoad(0, 0, 0, 0, 4), "i948: enqueue target col");
            check(pq.isColumnLoaded(0, 0, 0), "i948: loaded column reports true");
            check(pq.hasPendingSectionOrPriority(0, 0, 3, 0), "i948: bulk-loaded target reports pending");

            // Flushing target from pendingLoads writes playerEdit=false and omits premature COLUMN_END.
            check(pq.flushSectionAndPriorityNow(pRing, 0, 0, 3, 0, 4, flaggedWriter) == 1,
                "i948: flushes target from pendingLoads");
            check(ChunkIngestBridge.readSection(pRing, rec) && rec.sx == 0 && rec.sy == 3
                    && !rec.isPlayerEdit() && !rec.isColumnEnd(),
                "i948: pendingLoads target keeps playerEdit=false and no premature COLUMN_END");
            check(!pq.hasPendingSectionOrPriority(0, 0, 3, 0), "i948: flushed target no longer pending");
            check(pq.flushSectionAndPriorityNow(pRing, 0, 0, 3, 0, 4, flaggedWriter) == 0,
                "i948: repeat flush is zero-write no-op");

            // Drain remaining 4 bulk sections of (0, 0) and 10 unrelated columns.
            for (int cx = 10; cx < 20; cx++) {
                check(pq.enqueueColumnLoad(0, cx, 0, 0, 0), "i948: enqueue unrelated col " + cx);
            }
            check(pq.drainFlagged(pRing, 32, 64, List.of(), flaggedWriter) == 14, "i948: drain initial cols");
            while (ChunkIngestBridge.readSection(pRing, rec)) {
                // clear ring
            }

            // Queue 10 unrelated priority edits BEFORE target (0,3,0) and companion upper half (0,4,0).
            for (int cx = 10; cx < 20; cx++) {
                check(pq.enqueueSection(0, cx, 0, 0, true), "i948: pri unrelated " + cx);
            }
            check(pq.enqueueSection(0, 0, 3, 0, true), "i948: pri target sy=3");
            check(pq.enqueueSection(0, 0, 4, 0, true), "i948: pri companion sy=4");
            // maxExtraPriority = 2 -> target (0,3,0), adjacent (0,4,0), and first FIFO unrelated (10,0,0).
            int[] u32States = new int[ChunkIngestBridge.SECTION_VOLUME];
            u32States[(15 << 8) | (2 << 4) | 3] = 70_001; // (3, 63, 2) > 65535 (#707)
            ChunkIngestQueue.FlaggedSectionWriter u32Writer = (r, d, sx, sy, sz, gen, pe, extra) -> {
                if (sx == 0 && sy == 3 && sz == 0) {
                    return enc.encodeAndWriteIfFits(r, d, sx, sy, sz, gen, pe, u32States, 15, 0, null, null, null, extra)
                        ? ChunkIngestQueue.WriteOutcome.WRITTEN
                        : ChunkIngestQueue.WriteOutcome.RING_FULL;
                }
                return flaggedWriter.write(r, d, sx, sy, sz, gen, pe, extra);
            };
            check(pq.flushSectionAndPriorityNow(pRing, 0, 0, 3, 0, 2, u32Writer) == 3,
                "i948: flushes target + adjacent + 1 FIFO extra");
            check(ChunkIngestBridge.readSection(pRing, rec) && rec.sx == 0 && rec.sy == 3
                    && rec.isPlayerEdit() && !rec.isColumnEnd()
                    && rec.opMode == ChunkIngestBridge.OP_INDIRECT_PALETTED_U32
                    && rec.paletteLen == 2
                    && (rec.paletteU32[0] == 70_001 || rec.paletteU32[1] == 70_001),
                "i948: target flushed first with u32 state ID 70001 and no COLUMN_END while sy=4 queued");
            check(ChunkIngestBridge.readSection(pRing, rec) && rec.sx == 0 && rec.sy == 4
                    && rec.isPlayerEdit() && rec.isColumnEnd(),
                "i948: face-adjacent companion sy=4 flushed second with COLUMN_END");
            check(ChunkIngestBridge.readSection(pRing, rec) && rec.sx == 10 && rec.sy == 0
                    && rec.isPlayerEdit(),
                "i948: FIFO unrelated (10,0,0) flushed third");
            check(!ChunkIngestBridge.readSection(pRing, rec), "i948: no 4th record written");
            check(pq.pendingSectionCount() == 9, "i948: remaining 9 unrelated priority sections stay queued");

            // RING_FULL requeues target without dropping it.
            check(pq.enqueueSection(0, 0, 2, 0, true), "i948: pri sy=2");
            check(pq.flushSectionAndPriorityNow(pRing, 0, 0, 2, 0, 4,
                    (r, d, sx, sy, sz, gen, pe, extra) -> ChunkIngestQueue.WriteOutcome.RING_FULL) == 0,
                "i948: RING_FULL returns 0");
            check(pq.pendingSectionCount() == 10, "i948: RING_FULL keeps target queued");

            // Pending OP_UNLOAD_COLUMN drains ahead of reloaded target section.
            pq.enqueueColumnUnload(0, 0, 0);
            check(pq.enqueueColumnLoad(0, 0, 0, 0, 0), "i948: reload (0,0)");
            check(pq.enqueueSection(0, 0, 0, 0, true), "i948: edit reloaded (0,0)");
            check(pq.flushSectionAndPriorityNow(pRing, 0, 0, 0, 0, 0, flaggedWriter) == 1,
                "i948: reloaded target written after draining unload");
            check(ChunkIngestBridge.readSection(pRing, rec)
                    && rec.opMode == ChunkIngestBridge.OP_UNLOAD_COLUMN && rec.sx == 0,
                "i948: OP_UNLOAD_COLUMN precedes reloaded section");
            check(ChunkIngestBridge.readSection(pRing, rec)
                    && rec.opMode == ChunkIngestBridge.OP_UNIFORM && rec.sx == 0 && rec.sy == 0
                    && rec.isPlayerEdit() && rec.isColumnEnd(),
                "i948: reloaded section follows OP_UNLOAD_COLUMN");

            // Budget boundary: already-emitted column flushes at full budget; un-emitted over-budget
            // column stays queued (not prematurely deferred without anchors).
            ChunkIngestQueue i948Bq = new ChunkIngestQueue(32, 16, 2);
            check(i948Bq.enqueueColumnLoad(0, 1, 0, 0, 1), "i948: bq load col 1 (2 secs)");
            check(i948Bq.drainFlagged(pRing, 8, 8, List.of(), flaggedWriter) == 2, "i948: bq emit col 1");
            while (ChunkIngestBridge.readSection(pRing, rec)) {
                // clear ring
            }
            check(i948Bq.enqueueColumnLoad(0, 2, 0, 0, 1), "i948: bq load col 2 (over budget)");
            check(i948Bq.enqueueSection(0, 2, 0, 0, true), "i948: bq pri col 2");
            check(i948Bq.enqueueSection(0, 1, 1, 0, true), "i948: bq pri emitted col 1");
            check(i948Bq.flushSectionAndPriorityNow(pRing, 0, 2, 0, 0, 4, flaggedWriter) == 1,
                "i948: skips over-budget col 2 and still flushes emitted col 1");
            check(ChunkIngestBridge.readSection(pRing, rec) && rec.sx == 1 && rec.sy == 1,
                "i948: emitted col 1 flushed at full budget");
            check(i948Bq.deferredColumnCount() == 0 && i948Bq.pendingSectionCount() == 2,
                "i948: over-budget col 2 stays queued without premature deferral");
        }

        testForceLoadedColumnsLast(backend);

        // HostCoreRuntime publishes HF_MAIN_CHUNK_BUF_ADDR and reads queued records back.
        Path tmp = Files.createTempDirectory("marrow-chunk-ingest-test-");
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp, HostAbi.MC_26_4_1, true, false, false);
        try {
            OffHeapRegion rtRing = rt.chunkIngestRing();
            check(rt.hostFrame().loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR) == rtRing.address(),
                "HF_MAIN_CHUNK_BUF_ADDR published");
            q.enqueueColumnLoad(0, -1, 2, 4, 4);
            check(q.drain(rtRing, 8, 8, uniformWriter) == 1, "drain into HostCoreRuntime ring");
            check(rt.readChunkSection(rec) && rec.sx == -1 && rec.sy == 4 && rec.sz == 2,
                "HostCoreRuntime.readChunkSection matches drained record");
        } finally {
            rt.shutdown();
            Files.walk(tmp).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
            });
        }
    }

    private static void testForceLoadedColumnsLast(FfmNativeBackend backend) {
        ChunkIngestBridge.SectionEncoder enc = new ChunkIngestBridge.SectionEncoder();
        ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.SectionRecord.preallocated();
        OffHeapRegion ring = ChunkIngestBridge.allocateRing(backend, 65_536L);
        ChunkIngestQueue.SectionWriter writer = (r, dim, sx, sy, sz, gen, edit) ->
            enc.writeUniformIfFits(r, dim, sx, sy, sz, gen, edit, 1, 15, 0, null, null, null)
                ? ChunkIngestQueue.WriteOutcome.WRITTEN
                : ChunkIngestQueue.WriteOutcome.RING_FULL;
        java.util.HashSet<ChunkIngestQueue.ColumnKey> mirrorCols = new java.util.HashSet<>();
        Runnable applyRing = () -> {
            while (ChunkIngestBridge.readSection(ring, rec)) {
                ChunkIngestQueue.ColumnKey ck = new ChunkIngestQueue.ColumnKey(rec.dim, rec.sx, rec.sz);
                if (rec.opMode == ChunkIngestBridge.OP_UNLOAD_COLUMN) {
                    mirrorCols.remove(ck);
                } else {
                    mirrorCols.add(ck);
                }
            }
        };

        ChunkIngestQueue q = new ChunkIngestQueue(128, 32, 4);
        java.util.HashSet<ChunkIngestQueue.ColumnKey> forced = new java.util.HashSet<>();
        ChunkIngestQueue.ForcedColumnPredicate forcedPred = (d, cx, cz) ->
            forced.contains(new ChunkIngestQueue.ColumnKey(d, cx, cz));
        ChunkIngestQueue.ColumnKey nearA = new ChunkIngestQueue.ColumnKey(0, 0, 0);
        ChunkIngestQueue.ColumnKey nearB = new ChunkIngestQueue.ColumnKey(0, 1, 0);
        ChunkIngestQueue.ColumnKey nearC = new ChunkIngestQueue.ColumnKey(0, 2, 0);
        ChunkIngestQueue.ColumnKey farBase = new ChunkIngestQueue.ColumnKey(0, 500, 500);
        List<ChunkIngestQueue.Anchor> p0 = List.of(new ChunkIngestQueue.Anchor(0, 0, 0));

        forced.add(farBase);
        check(q.enqueueColumnLoad(0, 0, 0, 0, 1), "enqueue nearA");
        check(q.enqueueColumnLoad(0, 1, 0, 0, 1), "enqueue nearB");
        check(q.enqueueColumnLoad(0, 500, 500, 0, 1), "enqueue farBase");
        q.drain(ring, 32, 32, p0, forcedPred, writer);
        applyRing.run();
        check(mirrorCols.contains(farBase), "far force-loaded base stays resident when mirror is full");
        check(mirrorCols.contains(nearA) && !mirrorCols.contains(nearB), "closest non-forced column kept, farthest non-forced evicted");
        check(q.evictedColumns() == 1L && q.deferredColumnCount() == 1 && q.emittedSectionCount() == 4, "budget counters reflect eviction");

        check(q.enqueueColumnLoad(0, 2, 0, 0, 1), "enqueue nearC");
        check(q.drain(ring, 32, 32, p0, forcedPred, writer) == 0, "near non-forced column cannot evict force-loaded base");
        check(mirrorCols.contains(farBase) && mirrorCols.contains(nearA) && !mirrorCols.contains(nearC), "nearC deferred, farBase kept");
        check(q.deferredEvents() >= 1L, "deferredEvents incremented for CHUNK_MIRROR_FULL");

        forced.remove(farBase);
        q.drain(ring, 32, 32, p0, forcedPred, writer);
        applyRing.run();
        check(!mirrorCols.contains(farBase) && mirrorCols.contains(nearA) && mirrorCols.contains(nearB),
            "unforced far column is evicted in favor of closer deferred column");

        forced.add(farBase);
        q.drain(ring, 32, 32, p0, forcedPred, writer);
        applyRing.run();
        check(mirrorCols.contains(farBase) && mirrorCols.contains(nearA) && !mirrorCols.contains(nearB),
            "re-forced deferred column re-enters ahead of non-forced column");

        ChunkIngestQueue.ColumnKey netherSame = new ChunkIngestQueue.ColumnKey(-1, 500, 500);
        ChunkIngestQueue.ColumnKey netherForced = new ChunkIngestQueue.ColumnKey(-1, 10, 10);
        ChunkIngestQueue.ColumnKey owSameAsNether = new ChunkIngestQueue.ColumnKey(0, 10, 10);
        check(q.enqueueColumnLoad(-1, 500, 500, 0, 1), "enqueue nether column with same cx,cz as forced overworld base");
        check(q.drain(ring, 32, 32, p0, forcedPred, writer) == 0, "same cx,cz in another dimension is not treated as forced");
        check(!mirrorCols.contains(netherSame) && mirrorCols.contains(farBase), "overworld forced base kept over unforced nether twin");

        forced.clear();
        forced.add(netherForced);
        check(q.enqueueColumnLoad(-1, 10, 10, 0, 1), "enqueue forced nether column with no nether player");
        check(q.enqueueColumnLoad(0, 10, 10, 0, 1), "enqueue unforced overworld twin");
        q.drain(ring, 32, 32, p0, forcedPred, writer);
        applyRing.run();
        check(mirrorCols.contains(netherForced), "force-loaded column in dimension with no player stays resident");
        check(!mirrorCols.contains(owSameAsNether), "unforced overworld twin is not falsely forced");

        ChunkIngestQueue noAnchorQ = new ChunkIngestQueue(128, 32, 4);
        mirrorCols.clear();
        ChunkIngestBridge.resetRing(ring);
        java.util.HashSet<ChunkIngestQueue.ColumnKey> forcedEmpty = new java.util.HashSet<>();
        ChunkIngestQueue.ForcedColumnPredicate forcedEmptyPred = (d, cx, cz) ->
            forcedEmpty.contains(new ChunkIngestQueue.ColumnKey(d, cx, cz));
        ChunkIngestQueue.ColumnKey nf1 = new ChunkIngestQueue.ColumnKey(0, 0, 0);
        ChunkIngestQueue.ColumnKey nf2 = new ChunkIngestQueue.ColumnKey(0, 1, 0);
        ChunkIngestQueue.ColumnKey fEmpty = new ChunkIngestQueue.ColumnKey(0, 99, 99);
        noAnchorQ.enqueueColumnLoad(0, 0, 0, 0, 1);
        noAnchorQ.enqueueColumnLoad(0, 1, 0, 0, 1);
        noAnchorQ.drain(ring, 32, 32, List.of(), forcedEmptyPred, writer);
        applyRing.run();
        check(mirrorCols.contains(nf1) && mirrorCols.contains(nf2), "no-anchor fills with non-forced columns");
        forcedEmpty.add(fEmpty);
        noAnchorQ.enqueueColumnLoad(0, 99, 99, 0, 1);
        noAnchorQ.drain(ring, 32, 32, List.of(), forcedEmptyPred, writer);
        applyRing.run();
        check(mirrorCols.contains(fEmpty) && mirrorCols.size() == 2, "force-loaded column evicts non-forced even with zero anchors");

        ChunkIngestQueue overForcedQ = new ChunkIngestQueue(128, 32, 4);
        mirrorCols.clear();
        ChunkIngestBridge.resetRing(ring);
        java.util.HashSet<ChunkIngestQueue.ColumnKey> manyForced = new java.util.HashSet<>();
        ChunkIngestQueue.ForcedColumnPredicate manyForcedPred = (d, cx, cz) ->
            manyForced.contains(new ChunkIngestQueue.ColumnKey(d, cx, cz));
        ChunkIngestQueue.ColumnKey f1 = new ChunkIngestQueue.ColumnKey(0, 10, 0);
        ChunkIngestQueue.ColumnKey f2 = new ChunkIngestQueue.ColumnKey(0, -10, 0);
        ChunkIngestQueue.ColumnKey f3 = new ChunkIngestQueue.ColumnKey(0, 0, 10);
        ChunkIngestQueue.ColumnKey f4 = new ChunkIngestQueue.ColumnKey(0, 0, -10);
        manyForced.add(f1);
        manyForced.add(f2);
        manyForced.add(f3);
        manyForced.add(f4);
        overForcedQ.enqueueColumnLoad(0, 10, 0, 0, 1);
        overForcedQ.enqueueColumnLoad(0, -10, 0, 0, 1);
        overForcedQ.enqueueColumnLoad(0, 0, 10, 0, 1);
        overForcedQ.enqueueColumnLoad(0, 0, -10, 0, 1);
        overForcedQ.enqueueColumnLoad(0, 0, 0, 0, 1);
        overForcedQ.drain(ring, 32, 32, p0, manyForcedPred, writer);
        applyRing.run();
        check(mirrorCols.size() == 2 && !mirrorCols.contains(nearA), "excess forced columns still beat non-forced column at player");
        java.util.HashSet<ChunkIngestQueue.ColumnKey> snapshot = new java.util.HashSet<>(mirrorCols);
        long evAfterSettle = overForcedQ.evictedColumns();
        for (int tick = 0; tick < 20; tick++) {
            int w = overForcedQ.drain(ring, 32, 32, p0, manyForcedPred, writer);
            check(w == 0, "equal-distance excess forced columns do not swap on tick " + tick);
            int wNoAnchor = overForcedQ.drain(ring, 32, 32, List.of(), manyForcedPred, writer);
            check(wNoAnchor == 0, "excess forced columns do not swap with empty anchors on tick " + tick);
        }
        check(overForcedQ.evictedColumns() == evAfterSettle && mirrorCols.equals(snapshot),
            "excess forced column set stays stable across ticks");

        ChunkIngestQueue.ColumnKey closerForced = new ChunkIngestQueue.ColumnKey(0, 1, 0);
        manyForced.add(closerForced);
        overForcedQ.enqueueColumnLoad(0, 1, 0, 0, 1);
        overForcedQ.drain(ring, 32, 32, p0, manyForcedPred, writer);
        applyRing.run();
        check(mirrorCols.contains(closerForced) && mirrorCols.size() == 2,
            "strictly closer forced column evicts farther forced column once");
        long evAfterCloser = overForcedQ.evictedColumns();
        for (int tick = 0; tick < 10; tick++) {
            check(overForcedQ.drain(ring, 32, 32, p0, manyForcedPred, writer) == 0,
                "closer forced column set stays stable on tick " + tick);
        }
        check(overForcedQ.evictedColumns() == evAfterCloser, "no extra evictions after closer forced column settles");
    }

    private static boolean hasHudHook(
        List<ClassFileHooker.Hook> hooks,
        String methodName,
        ClassFileHooker.Point point,
        String targetName
    ) {
        return hooks.stream().anyMatch(h ->
            h.methodName().equals(methodName)
                && h.point() == point
                && h.targetOwner().equals(Mc264Hooks.HUD_PHASES)
                && h.targetName().equals(targetName));
    }

    private static void testHudPerBarSuppressHooks() throws Exception {
        List<ClassFileHooker.Hook> hudHooks = Mc264Hooks.hooksFor(Mc264Hooks.CLS_HUD, false, false, false);
        check(hasHudHook(hudHooks, "extractArmor", ClassFileHooker.Point.HEAD_VETO, "onArmorHead"),
            "Hud.extractArmor HEAD_VETO onArmorHead");
        check(hasHudHook(hudHooks, "extractArmor", ClassFileHooker.Point.TAIL, "onArmorTail"),
            "Hud.extractArmor TAIL onArmorTail");
        check(hasHudHook(hudHooks, "extractHearts", ClassFileHooker.Point.HEAD_VETO, "onHeartsHead"),
            "Hud.extractHearts HEAD_VETO onHeartsHead");
        check(hasHudHook(hudHooks, "extractHearts", ClassFileHooker.Point.TAIL, "onHeartsTail"),
            "Hud.extractHearts TAIL onHeartsTail");
        check(hasHudHook(hudHooks, "extractFood", ClassFileHooker.Point.HEAD_VETO, "onFoodHead"),
            "Hud.extractFood HEAD_VETO onFoodHead");
        check(hasHudHook(hudHooks, "extractFood", ClassFileHooker.Point.TAIL, "onFoodTail"),
            "Hud.extractFood TAIL onFoodTail");
        check(hasHudHook(hudHooks, "extractAirBubbles", ClassFileHooker.Point.HEAD_VETO, "onAirHead"),
            "Hud.extractAirBubbles HEAD_VETO onAirHead");
        check(hasHudHook(hudHooks, "extractAirBubbles", ClassFileHooker.Point.TAIL, "onAirTail"),
            "Hud.extractAirBubbles TAIL onAirTail");
        check(hasHudHook(hudHooks, "extractVehicleHealth", ClassFileHooker.Point.HEAD_VETO, "shouldSuppressVehicleHealth"),
            "Hud.extractVehicleHealth HEAD_VETO shouldSuppressVehicleHealth");
        check(hasHudHook(hudHooks, "extractHotbarAndDecorations", ClassFileHooker.Point.HEAD_VETO, "shouldSuppressHotbar"),
            "Hud.extractHotbarAndDecorations keeps shouldSuppressHotbar");
        check(hasHudHook(hudHooks, "extractHotbarAndDecorations", ClassFileHooker.Point.TAIL, "onHotbarDecorationsTail"),
            "Hud.extractHotbarAndDecorations keeps onHotbarDecorationsTail");
        check(hasHudHook(hudHooks, "extractHotbarAndDecorations", ClassFileHooker.Point.REDIRECT_INVOKE,
                "extractContextualBarBackground"),
            "Hud.extractHotbarAndDecorations redirects ContextualBar.extractBackground");
        check(hasHudHook(hudHooks, "extractHotbarAndDecorations", ClassFileHooker.Point.REDIRECT_INVOKE,
                "extractExperienceLevel"),
            "Hud.extractHotbarAndDecorations redirects ContextualBar.extractExperienceLevel");
        check(hasHudHook(hudHooks, "extractHotbarAndDecorations", ClassFileHooker.Point.REDIRECT_INVOKE,
                "extractContextualBarRenderState"),
            "Hud.extractHotbarAndDecorations redirects ContextualBar.extractRenderState");
        check(hasHudHook(hudHooks, "extractCrosshair", ClassFileHooker.Point.HEAD_VETO, "shouldSuppressCrosshair"),
            "Hud.extractCrosshair keeps shouldSuppressCrosshair");
        check(hasHudHook(hudHooks, "extractCrosshair", ClassFileHooker.Point.REDIRECT_INVOKE, "getHudAttackIndicator"),
            "Hud.extractCrosshair redirects attackIndicator OptionInstance.get");
        check(hasHudHook(hudHooks, "extractItemHotbar", ClassFileHooker.Point.HEAD, "onHotbarHead"),
            "Hud.extractItemHotbar keeps onHotbarHead");
        check(hasHudHook(hudHooks, "extractItemHotbar", ClassFileHooker.Point.TAIL, "onHotbarTail"),
            "Hud.extractItemHotbar keeps onHotbarTail");
        check(hasHudHook(hudHooks, "extractItemHotbar", ClassFileHooker.Point.REDIRECT_INVOKE, "getHudAttackIndicator"),
            "Hud.extractItemHotbar redirects attackIndicator OptionInstance.get");
        check(!Mc264Hooks.isTargetClass("net/minecraft/client/gui/contextualbar/JumpableVehicleBar", false),
            "JumpableVehicleBar is not hooked");
        check(!Mc264Hooks.isTargetClass("net/minecraft/client/gui/contextualbar/LocatorBar", false),
            "LocatorBar is not hooked");

        // Runtime execution check: apply the real per-bar hooks to a synthetic Hud and confirm
        // suppressed bars skip the vanilla body while firing PRE and POST exactly once (no double TAIL).
        ClassFile cf = ClassFile.of();
        ClassDesc cdHud = ClassDesc.ofInternalName(Mc264Hooks.CLS_HUD);
        ClassDesc cdGfx = ClassDesc.ofInternalName("net/minecraft/client/gui/GuiGraphicsExtractor");
        ClassDesc cdPlayer = ClassDesc.ofInternalName("net/minecraft/world/entity/player/Player");
        ClassDesc cdPhases = ClassDesc.ofInternalName(Mc264Hooks.HUD_PHASES);
        ClassDesc cdList = ClassDesc.of("java.util.List");
        ClassDesc cdArrayList = ClassDesc.of("java.util.ArrayList");
        MethodTypeDesc mtdVoid = MethodTypeDesc.ofDescriptor("()V");
        MethodTypeDesc mtdAdd = MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Z");
        MethodTypeDesc mtdRec = MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)V");

        String dArmor = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIII)V";
        String dHearts = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)V";
        String dFood = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)V";
        String dAir = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;III)V";
        String dVeh = Mc264Hooks.DESC_TOAST_EXTRACT;

        String dArmorHead = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIII)Z";
        String dHeartsHead = "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)Z";
        String dHeartsTail = "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)V";
        String dFoodHead = "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)Z";
        String dFoodTail = "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)V";
        String dAirHead = "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;III)Z";
        String dAirTail = "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;III)V";

        int pub = ClassFile.ACC_PUBLIC;
        int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        Map<String, byte[]> map = new HashMap<>();
        map.put("net.minecraft.client.gui.GuiGraphicsExtractor",
            cf.build(cdGfx, cb -> cb.withFlags(pub)));
        map.put("net.minecraft.world.entity.player.Player",
            cf.build(cdPlayer, cb -> cb.withFlags(pub)));

        byte[] phasesBytes = cf.build(cdPhases, cb -> {
            cb.withFlags(pub | ClassFile.ACC_FINAL);
            cb.withField("suppress", ConstantDescs.CD_boolean, pubStatic);
            cb.withField("log", cdList, pubStatic);
            cb.withMethodBody("<clinit>", mtdVoid, ClassFile.ACC_STATIC, code -> code
                .new_(cdArrayList).dup().invokespecial(cdArrayList, "<init>", mtdVoid)
                .putstatic(cdPhases, "log", cdList)
                .return_());
            cb.withMethodBody("rec", mtdRec, pubStatic, code -> code
                .getstatic(cdPhases, "log", cdList)
                .aload(0)
                .invokeinterface(cdList, "add", mtdAdd)
                .pop()
                .return_());
            String[][] heads = {
                { "onArmorHead", dArmorHead },
                { "onHeartsHead", dHeartsHead },
                { "onFoodHead", dFoodHead },
                { "onAirHead", dAirHead },
            };
            for (String[] h : heads) {
                cb.withMethodBody(h[0], MethodTypeDesc.ofDescriptor(h[1]), pubStatic, code -> {
                    var cont = code.newLabel();
                    code.loadConstant("pre").invokestatic(cdPhases, "rec", mtdRec)
                        .getstatic(cdPhases, "suppress", ConstantDescs.CD_boolean)
                        .ifeq(cont)
                        .loadConstant("post").invokestatic(cdPhases, "rec", mtdRec)
                        .iconst_1().ireturn()
                        .labelBinding(cont)
                        .iconst_0().ireturn();
                });
            }
            String[][] tails = {
                { "onArmorTail", dArmor },
                { "onHeartsTail", dHeartsTail },
                { "onFoodTail", dFoodTail },
                { "onAirTail", dAirTail },
            };
            for (String[] t : tails) {
                cb.withMethodBody(t[0], MethodTypeDesc.ofDescriptor(t[1]), pubStatic, code -> code
                    .loadConstant("post").invokestatic(cdPhases, "rec", mtdRec).return_());
            }
            cb.withMethodBody("shouldSuppressVehicleHealth", MethodTypeDesc.ofDescriptor("()Z"), pubStatic,
                code -> code.getstatic(cdPhases, "suppress", ConstantDescs.CD_boolean).ireturn());
        });
        map.put("com.marrow.mc264.Mc264HudPhases", phasesBytes);

        byte[] rawHud = cf.build(cdHud, cb -> {
            cb.withFlags(pub);
            cb.withMethodBody("<init>", mtdVoid, pub, code -> code
                .aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", mtdVoid).return_());
            cb.withMethodBody("extractArmor", MethodTypeDesc.ofDescriptor(dArmor), pubStatic, code -> code
                .loadConstant("body").invokestatic(cdPhases, "rec", mtdRec).return_());
            cb.withMethodBody("extractHearts", MethodTypeDesc.ofDescriptor(dHearts), pub, code -> code
                .loadConstant("body").invokestatic(cdPhases, "rec", mtdRec).return_());
            cb.withMethodBody("extractFood", MethodTypeDesc.ofDescriptor(dFood), pub, code -> code
                .loadConstant("body").invokestatic(cdPhases, "rec", mtdRec).return_());
            cb.withMethodBody("extractAirBubbles", MethodTypeDesc.ofDescriptor(dAir), pub, code -> code
                .loadConstant("body").invokestatic(cdPhases, "rec", mtdRec).return_());
            cb.withMethodBody("extractVehicleHealth", MethodTypeDesc.ofDescriptor(dVeh), pub, code -> code
                .loadConstant("body").invokestatic(cdPhases, "rec", mtdRec).return_());
        });
        map.put("net.minecraft.client.gui.Hud", rawHud);

        Set<String> barMethods = Set.of(
            "extractArmor", "extractHearts", "extractFood", "extractAirBubbles", "extractVehicleHealth");
        List<ClassFileHooker.Hook> barHooks = hudHooks.stream()
            .filter(h -> barMethods.contains(h.methodName()))
            .toList();
        ClassHierarchyResolver resolver = resolverForByteMap(map);
        byte[] patchedHud = ClassFileHooker.apply(rawHud, barHooks, List.of(), resolver);
        check(patchedHud != null && patchedHud.length > 0, "synthetic Hud patched with per-bar hooks");
        List<VerifyError> errs = ClassFileHooker.verify(patchedHud, resolver);
        check(errs.isEmpty(), "synthetic patched Hud verifies: " + errs);
        map.put("net.minecraft.client.gui.Hud", patchedHud);

        ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
        Class<?> hudCls = cl.loadClass("net.minecraft.client.gui.Hud");
        Class<?> gfxCls = cl.loadClass("net.minecraft.client.gui.GuiGraphicsExtractor");
        Class<?> playerCls = cl.loadClass("net.minecraft.world.entity.player.Player");
        Class<?> phasesCls = cl.loadClass("com.marrow.mc264.Mc264HudPhases");
        java.lang.reflect.Field supField = phasesCls.getField("suppress");
        List<?> log = (List<?>) phasesCls.getField("log").get(null);
        Object hud = hudCls.getDeclaredConstructor().newInstance();

        Method mArmor = hudCls.getMethod("extractArmor", gfxCls, playerCls, int.class, int.class, int.class, int.class);
        Method mHearts = hudCls.getMethod("extractHearts", gfxCls, playerCls, int.class, int.class, int.class,
            int.class, float.class, int.class, int.class, int.class, boolean.class);
        Method mFood = hudCls.getMethod("extractFood", gfxCls, playerCls, int.class, int.class);
        Method mAir = hudCls.getMethod("extractAirBubbles", gfxCls, playerCls, int.class, int.class, int.class);
        Method mVeh = hudCls.getMethod("extractVehicleHealth", gfxCls);

        for (boolean sup : new boolean[] { false, true }) {
            supField.setBoolean(null, sup);
            List<String> wantPhased = sup ? List.of("pre", "post") : List.of("pre", "body", "post");
            log.clear();
            mArmor.invoke(null, null, null, 100, 1, 10, 50);
            check(wantPhased.equals(log), "extractArmor suppress=" + sup + " got " + log);
            log.clear();
            mHearts.invoke(hud, null, null, 50, 100, 10, -1, 20.0f, 20, 20, 0, false);
            check(wantPhased.equals(log), "extractHearts suppress=" + sup + " got " + log);
            log.clear();
            mFood.invoke(hud, null, null, 100, 200);
            check(wantPhased.equals(log), "extractFood suppress=" + sup + " got " + log);
            log.clear();
            mAir.invoke(hud, null, null, 0, 90, 200);
            check(wantPhased.equals(log), "extractAirBubbles suppress=" + sup + " got " + log);
            log.clear();
            mVeh.invoke(hud, (Object) null);
            List<String> wantVeh = sup ? List.of() : List.of("body");
            check(wantVeh.equals(log), "extractVehicleHealth suppress=" + sup + " got " + log);
        }
    }

    private static void verifySingleAttackIndicatorOptionGet(byte[] rawHud, String methodName) {
        ClassModel cm = ClassFile.of().parse(rawHud);
        int optGets = 0;
        boolean followsAttackIndicator = false;
        for (java.lang.classfile.MethodModel mm : cm.methods()) {
            if (!methodName.equals(mm.methodName().stringValue())
                || !Mc264Hooks.DESC_TOAST_EXTRACT.equals(mm.methodType().stringValue())
                || mm.code().isEmpty()) {
                continue;
            }
            String prevInvoke = "";
            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                    String ref = ii.owner().asInternalName() + "." + ii.name().stringValue()
                        + ii.type().stringValue();
                    if ((Mc264Hooks.CLS_OPTION_INSTANCE + ".get()Ljava/lang/Object;").equals(ref)) {
                        optGets++;
                        followsAttackIndicator =
                            "net/minecraft/client/Options.attackIndicator()Lnet/minecraft/client/OptionInstance;"
                                .equals(prevInvoke);
                    }
                    prevInvoke = ref;
                }
            }
        }
        check(optGets == 1 && followsAttackIndicator,
            "raw 26.4.1 Hud." + methodName + " has exactly 1 OptionInstance.get immediately after Options.attackIndicator"
                + " (count=" + optGets + ", follows=" + followsAttackIndicator + ")");
    }

    private static void verifyPatchedRealHud(byte[] raw, byte[] patched) {
        String dExt = Mc264Hooks.DESC_TOAST_EXTRACT;
        String hp = Mc264Hooks.HUD_PHASES;
        String cb = Mc264Hooks.CLS_CONTEXTUAL_BAR;
        String optGet = Mc264Hooks.CLS_OPTION_INSTANCE + ".get";

        // Guard that OptionInstance.get redirect targets only Options.attackIndicator().get().
        verifySingleAttackIndicatorOptionGet(raw, "extractCrosshair");
        verifySingleAttackIndicatorOptionGet(raw, "extractItemHotbar");

        Set<String> crossInv = methodInvokes(patched, "extractCrosshair", dExt);
        check(crossInv.contains(hp + ".shouldSuppressCrosshair"),
            "patched 26.4.1 Hud.extractCrosshair keeps shouldSuppressCrosshair");
        check(crossInv.contains(hp + ".getHudAttackIndicator") && !crossInv.contains(optGet),
            "patched 26.4.1 Hud.extractCrosshair redirects OptionInstance.get to getHudAttackIndicator");
        check(invokesBefore(patched, "extractCrosshair", dExt,
                "net/minecraft/client/gui/GuiGraphicsExtractor.blitSprite", hp + ".getHudAttackIndicator"),
            "patched 26.4.1 Hud.extractCrosshair draws crosshair sprite before attack indicator check");

        Set<String> hotbarInv = methodInvokes(patched, "extractItemHotbar", dExt);
        check(hotbarInv.contains(hp + ".onHotbarHead") && hotbarInv.contains(hp + ".onHotbarTail"),
            "patched 26.4.1 Hud.extractItemHotbar keeps onHotbarHead and onHotbarTail");
        check(hotbarInv.contains(hp + ".getHudAttackIndicator") && !hotbarInv.contains(optGet),
            "patched 26.4.1 Hud.extractItemHotbar redirects OptionInstance.get to getHudAttackIndicator");

        Set<String> decInv = methodInvokes(patched, "extractHotbarAndDecorations", dExt);
        check(decInv.contains(hp + ".shouldSuppressHotbar") && decInv.contains(hp + ".onHotbarDecorationsTail"),
            "patched 26.4.1 Hud.extractHotbarAndDecorations keeps shouldSuppressHotbar and tail");
        check(decInv.contains(hp + ".extractContextualBarBackground") && !decInv.contains(cb + ".extractBackground"),
            "patched 26.4.1 Hud.extractHotbarAndDecorations redirects ContextualBar.extractBackground");
        check(decInv.contains(hp + ".extractExperienceLevel") && !decInv.contains(cb + ".extractExperienceLevel"),
            "patched 26.4.1 Hud.extractHotbarAndDecorations redirects ContextualBar.extractExperienceLevel");
        check(decInv.contains(hp + ".extractContextualBarRenderState") && !decInv.contains(cb + ".extractRenderState"),
            "patched 26.4.1 Hud.extractHotbarAndDecorations redirects ContextualBar.extractRenderState");

        check(invokesBefore(patched, "extractVehicleHealth", dExt,
                hp + ".shouldSuppressVehicleHealth", Mc264Hooks.CLS_HUD + ".getPlayerVehicleWithHealth"),
            "patched 26.4.1 Hud.extractVehicleHealth checks shouldSuppressVehicleHealth at HEAD");

        String dArmor = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIII)V";
        String dHearts = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)V";
        String dFood = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)V";
        String dAir = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;III)V";
        check(invokesBefore(patched, "extractArmor", dArmor, hp + ".onArmorHead",
                "net/minecraft/world/entity/player/Player.getArmorValue")
                && methodInvokes(patched, "extractArmor", dArmor).contains(hp + ".onArmorTail"),
            "patched 26.4.1 Hud.extractArmor runs onArmorHead before body and keeps onArmorTail");
        check(invokesBefore(patched, "extractHearts", dHearts, hp + ".onHeartsHead",
                "net/minecraft/client/gui/Hud$HeartType.forPlayer")
                && methodInvokes(patched, "extractHearts", dHearts).contains(hp + ".onHeartsTail"),
            "patched 26.4.1 Hud.extractHearts runs onHeartsHead before body and keeps onHeartsTail");
        check(invokesBefore(patched, "extractFood", dFood, hp + ".onFoodHead",
                "net/minecraft/world/entity/player/Player.getFoodData")
                && methodInvokes(patched, "extractFood", dFood).contains(hp + ".onFoodTail"),
            "patched 26.4.1 Hud.extractFood runs onFoodHead before body and keeps onFoodTail");
        check(invokesBefore(patched, "extractAirBubbles", dAir, hp + ".onAirHead",
                "net/minecraft/world/entity/player/Player.getMaxAirSupply")
                && methodInvokes(patched, "extractAirBubbles", dAir).contains(hp + ".onAirTail"),
            "patched 26.4.1 Hud.extractAirBubbles runs onAirHead before body and keeps onAirTail");

        // extractPlayerHealth must keep calling all 4 bars and decrementing yLine by 10 after extractFood
        // so suppressing health or food never shifts armor or air-bubble Y offsets.
        boolean sawFood = false;
        boolean sawYDec = false;
        boolean sawAirAfterDec = false;
        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(patched).methods()) {
            if ("extractPlayerHealth".equals(mm.methodName().stringValue())
                && dExt.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && Mc264Hooks.CLS_HUD.equals(ii.owner().asInternalName())) {
                        String mn = ii.name().stringValue();
                        if ("extractFood".equals(mn)) {
                            sawFood = true;
                        } else if ("extractAirBubbles".equals(mn) && sawYDec) {
                            sawAirAfterDec = true;
                        }
                    } else if (sawFood && !sawYDec
                        && ce instanceof java.lang.classfile.instruction.IncrementInstruction inc
                        && inc.constant() == -10) {
                        sawYDec = true;
                    }
                }
            }
        }
        check(sawFood && sawYDec && sawAirAfterDec,
            "patched 26.4.1 Hud.extractPlayerHealth preserves yLine -= 10 between extractFood and extractAirBubbles");
    }

    private static void verifyMc264HudPhasesClass(Path hudPhasesClass) throws Exception {
        check(Files.isRegularFile(hudPhasesClass), "compiled Mc264HudPhases.class exists");
        byte[] bytes = Files.readAllBytes(hudPhasesClass);
        String hp = Mc264Hooks.HUD_PHASES;
        String[][] barHeads = {
            { "onArmorHead",
              "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIII)Z",
              "onArmor", "shouldSuppressArmor", "onArmorTail" },
            { "onHeartsHead",
              "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)Z",
              "onHearts", "shouldSuppressHealth", "onHeartsTail" },
            { "onFoodHead",
              "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)Z",
              "onFood", "shouldSuppressFood", "onFoodTail" },
            { "onAirHead",
              "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;III)Z",
              "onAirPre", "shouldSuppressAir", "onAirTail" },
        };
        for (String[] spec : barHeads) {
            check(invokesBefore(bytes, spec[0], spec[1], hp + "." + spec[2], hp + "." + spec[3]),
                "Mc264HudPhases." + spec[0] + " runs " + spec[2] + " before " + spec[3]);
            check(invokesBefore(bytes, spec[0], spec[1], hp + "." + spec[3], hp + "." + spec[4]),
                "Mc264HudPhases." + spec[0] + " runs " + spec[4] + " after " + spec[3]);
        }
        String dCb = "(Lnet/minecraft/client/gui/contextualbar/ContextualBar;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V";
        check(invokesBefore(bytes, "extractContextualBarBackground", dCb,
                hp + ".shouldSuppressContextualBar", Mc264Hooks.CLS_CONTEXTUAL_BAR + ".extractBackground"),
            "extractContextualBarBackground checks shouldSuppressContextualBar before delegating");
        check(invokesBefore(bytes, "extractContextualBarRenderState", dCb,
                hp + ".shouldSuppressContextualBar", Mc264Hooks.CLS_CONTEXTUAL_BAR + ".extractRenderState"),
            "extractContextualBarRenderState checks shouldSuppressContextualBar before delegating");
        check(invokesBefore(bytes, "extractExperienceLevel",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;I)V",
                hp + ".shouldSuppressXp", Mc264Hooks.CLS_CONTEXTUAL_BAR + ".extractExperienceLevel"),
            "extractExperienceLevel checks shouldSuppressXp before delegating");
        // publishBars must still read the real configured attackIndicator option (not the HUD redirect).
        boolean sawPublishBars = false;
        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(bytes).methods()) {
            if ("publishBars".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                sawPublishBars = true;
                Set<String> inv = methodInvokes(bytes, "publishBars", mm.methodType().stringValue());
                check(inv.contains(Mc264Hooks.CLS_OPTION_INSTANCE + ".get")
                        && !inv.contains(hp + ".getHudAttackIndicator"),
                    "Mc264HudPhases.publishBars reads real OptionInstance.get for Ui.hud_bars");
            }
        }
        check(sawPublishBars, "Mc264HudPhases.publishBars found");
    }

    private static void testHudAndBlockChangeMirrors() throws Exception {
        check("marrow.hud_mirror_ring".equals(HostCoreRuntime.CFG_HUD_MIRROR_RING), "hud mirror config key");
        check(HostCoreRuntime.HUD_MIRROR_RING_CAPACITY == 128L * 1024L, "hud mirror ring capacity is 128 KiB");
        check("marrow.block_change_ring".equals(HostCoreRuntime.CFG_BLOCK_CHANGE_RING), "block change config key");
        check(HostCoreRuntime.BLOCK_CHANGE_RING_CAPACITY == 256L * 1024L, "block change ring capacity is 256 KiB");
        check(HudBridgeCodec.MHD1_MAX_RECORD_BYTES == 42892, "MHD1_MAX_RECORD_BYTES == 42892");
        check(HudBridgeCodec.MBC1_CHANGE_BYTES == 36, "MBC1_CHANGE_BYTES == 36");

        // UTF-8 boundary truncation never splits a 3-byte sequence ("a" + U+2603 + "b").
        byte[] sample = "a\u2603b".getBytes(StandardCharsets.UTF_8);
        check(sample.length == 5, "sample UTF-8 len 5");
        check(HudBridgeCodec.utf8TruncateLen(sample, 4) == 4, "utf8TruncateLen keeps full U+2603");
        check(HudBridgeCodec.utf8TruncateLen(sample, 3) == 1, "utf8TruncateLen drops split U+2603 at 3");
        check(HudBridgeCodec.utf8TruncateLen(sample, 2) == 1, "utf8TruncateLen drops split U+2603 at 2");
        check(HudBridgeCodec.utf8TruncateLen(sample, 0) == 0, "utf8TruncateLen 0");

        // Message encoding zeroes sender UUID for non-chat kinds and clamps oversized UTF-8.
        byte[] buf = new byte[HudBridgeCodec.MHD1_MAX_RECORD_BYTES];
        int mn = HudBridgeCodec.encodeMessage(buf, 0, 7L, HudBridgeCodec.MSG_KIND_SYSTEM, 0x11L, 0x22L, "hi");
        check(mn == 42, "encodeMessage system len");
        ByteBuffer bb = ByteBuffer.wrap(buf, 0, mn).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        check(bb.getInt(0) == HudBridgeCodec.MHD1_MAGIC && bb.getInt(4) == HudBridgeCodec.MHD1_OP_MESSAGE, "MHD1 msg header");
        check(bb.getLong(8) == 7L && bb.getLong(16) == 0L && bb.getLong(24) == 0L, "system zeroes sender UUID");
        check(bb.getInt(32) == 2 && bb.get(36) == HudBridgeCodec.MSG_KIND_SYSTEM, "MHD1 msg len/kind");
        String manySnowmen = "\u2603".repeat(2000); // 6000 UTF-8 bytes -> 4095 (1365 * 3)
        int bigN = HudBridgeCodec.encodeMessage(buf, 0, 8L, HudBridgeCodec.MSG_KIND_CHAT, 1L, 2L, manySnowmen);
        check(bigN == 40 + 4095, "encodeMessage clamps on UTF-8 boundary to 4095, got " + (bigN - 40));
        check(HudBridgeCodec.encodeMessage(buf, 0, 0L, HudBridgeCodec.MSG_KIND_CHAT, 0L, 0L, "x") == 0, "seq 0 rejected");
        check(HudBridgeCodec.encodeMessage(buf, 0, 1L, HudBridgeCodec.MSG_KIND_COUNT, 0L, 0L, "x") == 0, "bad kind rejected");

        // Boss bar & sidebar snapshot encoding (clamping progress, capping counts).
        int bn = HudBridgeCodec.encodeBossBars(buf, 0, List.of(
            new HudBridgeCodec.BossBarEntry("Dragon", 1.5f, 5),
            new HudBridgeCodec.BossBarEntry("Wither", Float.NaN, 99)
        ));
        ByteBuffer bbb = ByteBuffer.wrap(buf, 0, bn).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        check(bbb.getInt(0) == HudBridgeCodec.MHD1_MAGIC && bbb.getInt(4) == HudBridgeCodec.MHD1_OP_BOSS_BARS, "MHD1 boss header");
        check(bbb.getInt(8) == 2 && bbb.getFloat(12) == 1.0f && bbb.get(16) == 5 && bbb.getShort(18) == 6, "boss bar 0 clamped");
        check(bbb.getFloat(26) == 0.0f && bbb.get(30) == 0 && bbb.getShort(32) == 6, "boss bar 1 NaN/color clamped");

        ArrayList<HudBridgeCodec.SidebarEntry> lines = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            lines.add(new HudBridgeCodec.SidebarEntry("L" + i, i == 0 ? 0 : 20 - i));
        }
        int sn = HudBridgeCodec.encodeSidebar(buf, 0, lines);
        ByteBuffer sbb = ByteBuffer.wrap(buf, 0, sn).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        check(sbb.getInt(4) == HudBridgeCodec.MHD1_OP_SIDEBAR && sbb.getInt(8) == 16, "sidebar capped at 16 lines");

        // Player tab: null-safe, short buffer rejected, capped at 80 entries, UTF-8/surrogate boundary truncation, max size fits.
        check(HudBridgeCodec.encodePlayerTab(new byte[11], 0, null) == 0, "player tab short dst rejected");
        check(HudBridgeCodec.encodePlayerTab(buf, 0, null) == HudBridgeCodec.MHD1_LIST_HEADER_BYTES, "player tab null list encodes empty");
        check(HudBridgeCodec.encodePlayerTabText(new byte[15], 0, null, null) == 0, "player tab text short dst rejected");
        check(HudBridgeCodec.encodePlayerTabText(buf, 0, null, null) == HudBridgeCodec.MHD1_PLAYER_TAB_TEXT_HEADER_BYTES,
            "player tab null text encodes empty");
        ArrayList<HudBridgeCodec.PlayerTabEntry> tab = new ArrayList<>();
        tab.add(new HudBridgeCodec.PlayerTabEntry(0x11L, 0x22L, -1, "[Red] Alex"));
        tab.add(new HudBridgeCodec.PlayerTabEntry(0x33L, 0x44L, 12, "a" + "\uD83D\uDE00".repeat(128)));
        for (int i = 0; i < 90; i++) {
            tab.add(new HudBridgeCodec.PlayerTabEntry(i, i, 40, "\u2603".repeat(200)));
        }
        int tn = HudBridgeCodec.encodePlayerTab(buf, 0, tab);
        ByteBuffer tbb = ByteBuffer.wrap(buf, 0, tn).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        check(tbb.getInt(0) == HudBridgeCodec.MHD1_MAGIC && tbb.getInt(4) == HudBridgeCodec.MHD1_OP_PLAYER_TAB
            && tbb.getInt(8) == 80, "player tab header, capped at 80 entries");
        check(tbb.getLong(12) == 0x11L && tbb.getLong(20) == 0x22L && tbb.getInt(28) == -1 && tbb.getInt(32) == 10
            && "[Red] Alex".equals(new String(buf, 36, 10, StandardCharsets.UTF_8)), "player tab entry 0");
        check(tbb.getInt(46 + 20) == 509, "player tab entry text is cut before a split 4-byte surrogate pair");
        check(tbb.getInt(46 + 24 + 509 + 20) == 510, "player tab entry text is cut before a split U+2603");
        tab.clear();
        for (int i = 0; i < 80; i++) {
            tab.add(new HudBridgeCodec.PlayerTabEntry(i, i, 0, "x".repeat(600)));
        }
        int tabMax = HudBridgeCodec.encodePlayerTab(buf, 0, tab);
        check(tabMax == HudBridgeCodec.MHD1_MAX_RECORD_BYTES, "largest player tab record fits, got " + tabMax);
        int xn = HudBridgeCodec.encodePlayerTabText(buf, 0, "a\nb", "\u2603".repeat(1400));
        ByteBuffer xbb = ByteBuffer.wrap(buf, 0, xn).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        check(xbb.getInt(4) == HudBridgeCodec.MHD1_OP_PLAYER_TAB_TEXT && xbb.getInt(8) == 3 && xbb.getInt(12) == 4095
            && xn == 16 + 3 + 4095 && "a\nb".equals(new String(buf, 16, 3, StandardCharsets.UTF_8)),
            "player tab header and footer");

        // HostCoreRuntime capability gating, dedicated-server gating, seq gap on full, and OP_CLEAR on disconnect.
        Path tmp = Files.createTempDirectory("marrow-hud-244-");
        try {
            HostCoreRuntime cli = new HostCoreRuntime(new FfmNativeBackend(), tmp.resolve("cli"), HostAbi.MC_26_4_1, true, false, false);
            try {
                check(!cli.isHudMirrorActive() && !cli.isWorldReadActive(), "caps inactive by default");
                check(cli.recordClientMessage(HudBridgeCodec.MSG_KIND_CHAT, 1L, 2L, "ignored") == 0L, "msg skipped without CAP_HUD");
                check(cli.recordBlockChange(0, 1, 2, 3, 4) == 0L, "block change skipped without CAP_WORLD_READ");
                check(cli.hudMirrorRingAddress() == 0L && cli.blockChangeRingAddress() == 0L, "rings stay unallocated when inactive");

                cli.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) (HostAbi.CAP_HUD | HostAbi.CAP_WORLD_READ));
                cli.syncHooksMask();
                check(cli.isHudMirrorActive() && cli.isWorldReadActive(), "caps active after syncHooksMask");
                check(cli.recordClientMessage(HudBridgeCodec.MSG_KIND_CHAT, 0xAAL, 0xBBL, "hello") == 1L, "msg seq 1");
                check(cli.recordBlockChange(-1, 10, 64, -5, 42) == 1L, "block change seq 1");

                DualSpscRing hr = DualSpscRing.attach(cli.hudMirrorRing());
                DualSpscRing br = DualSpscRing.attach(cli.blockChangeRing());
                byte[] pop = new byte[HudBridgeCodec.MHD1_MSG_MAX_BYTES];
                int p1 = hr.tryPop(pop);
                check(p1 == 45, "popped MHD1 message len 45, got " + p1);
                ByteBuffer pbb = ByteBuffer.wrap(pop, 0, p1).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                check(pbb.getLong(8) == 1L && pbb.getLong(16) == 0xAAL && pbb.getLong(24) == 0xBBL, "popped chat seq/sender");
                int bp1 = br.tryPop(pop);
                check(bp1 == 36, "popped MBC1 change len 36, got " + bp1);
                ByteBuffer bcbb = ByteBuffer.wrap(pop, 0, bp1).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                check(bcbb.getLong(8) == 1L && bcbb.getInt(16) == -1 && bcbb.getInt(20) == 10
                    && bcbb.getInt(24) == 64 && bcbb.getInt(28) == -5 && bcbb.getInt(32) == 42, "popped MBC1 fields");

                // Overflowing the 128 KiB HUD ring consumes seq numbers so the next record shows a gap.
                String filler = "x".repeat(4000);
                long lastSeq = 1L;
                for (int i = 0; i < 40; i++) {
                    lastSeq = cli.recordClientMessage(HudBridgeCodec.MSG_KIND_SYSTEM, 0L, 0L, filler);
                }
                check(lastSeq == 41L, "40 pushes advance seq to 41");
                long maxPopped = 0L;
                while (hr.tryPop(pop) > 0) {
                    maxPopped = ByteBuffer.wrap(pop, 8, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong();
                }
                check(maxPopped < 41L, "some records dropped when 128 KiB ring filled (maxPopped=" + maxPopped + ")");
                check(cli.recordClientMessage(HudBridgeCodec.MSG_KIND_SYSTEM, 0L, 0L, "after") == 42L, "post-overflow seq 42");
                check(hr.tryPop(pop) == 45, "post-overflow popped");
                long afterSeq = ByteBuffer.wrap(pop, 8, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong();
                check(afterSeq == 42L && afterSeq > maxPopped + 1L, "seq gap signals overflow");

                // onDisconnect drops unread records and writes OP_CLEAR while keeping seq monotonic.
                check(cli.recordClientMessage(HudBridgeCodec.MSG_KIND_TITLE, 0L, 0L, "stale") == 43L, "stale msg seq 43");
                check(cli.recordBlockChange(0, 0, 0, 0, 1) == 2L, "stale bc seq 2");
                cli.onDisconnect();
                check(hr.tryPop(pop) == 8 && ByteBuffer.wrap(pop, 0, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(4) == HudBridgeCodec.MHD1_OP_CLEAR,
                    "onDisconnect emits MHD1_OP_CLEAR");
                check(hr.tryPop(pop) < 0, "no stale MHD1 record after clear");
                check(br.tryPop(pop) == 8 && ByteBuffer.wrap(pop, 0, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(4) == HudBridgeCodec.MBC1_OP_CLEAR,
                    "onDisconnect emits MBC1_OP_CLEAR");
                check(br.tryPop(pop) < 0, "no stale MBC1 record after clear");
                check(cli.recordClientMessage(HudBridgeCodec.MSG_KIND_SYSTEM, 0L, 0L, "fresh") == 44L, "seq monotonic after disconnect");
                check(cli.recordBlockChange(0, 0, 0, 0, 2) == 3L, "bc seq monotonic after disconnect");
                while (hr.tryPop(pop) > 0) { }

                // A player tab snapshot leaves 64 KiB free so unread updates never push out chat messages.
                byte[] tabRec = new byte[HudBridgeCodec.MHD1_MAX_RECORD_BYTES];
                int tabLen = HudBridgeCodec.encodePlayerTab(tabRec, 0, tab);
                check(cli.publishPlayerTabRecord(tabRec, 0, tabLen), "largest player tab list is sent on an empty ring");
                check(!cli.publishPlayerTabRecord(tabRec, 0, tabLen), "second unread player tab list waits");
                long fullSeq = 0L;
                for (int i = 0; i < 16; i++) {
                    fullSeq = cli.recordClientMessage(HudBridgeCodec.MSG_KIND_SYSTEM, 0L, 0L, filler);
                }
                byte[] popTab = new byte[HudBridgeCodec.MHD1_MAX_RECORD_BYTES];
                check(hr.tryPop(popTab) == tabLen, "player tab list popped");
                long lastPopped = 0L;
                while (hr.tryPop(pop) > 0) {
                    lastPopped = ByteBuffer.wrap(pop, 8, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong();
                }
                check(lastPopped == fullSeq, "no chat message was lost behind a player tab list");
                check(cli.publishPlayerTabRecord(tabRec, 0, tabLen), "player tab list is sent again once the ring is read");
                while (hr.tryPop(popTab) > 0) { }
                // CAP_INPUT_WRITE alone activates screen-editor mirror without enabling HUD chat mirror.
                cli.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_INPUT_WRITE);
                cli.syncHooksMask();
                check(!cli.isHudMirrorActive() && cli.isScreenEditorMirrorActive(), "CAP_INPUT_WRITE enables screen editor mirror only");
                check(!cli.publishPlayerTabRecord(tabRec, 0, tabLen), "player tab still gated on CAP_HUD");
                check(cli.recordClientMessage(HudBridgeCodec.MSG_KIND_CHAT, 0L, 0L, "no") == 0L, "chat still gated on CAP_HUD");
                byte[] edRec = new byte[HudBridgeCodec.MHD1_SCREEN_EDITOR_BYTES];
                check(HudBridgeCodec.encodeScreenEditor(edRec, 0, HudBridgeCodec.SCREEN_EDITOR_SIGN, 5L, 1, 2, 3, false) == 32, "encode edRec");
                check(cli.publishScreenEditorRecord(edRec, 0, 32), "publishScreenEditorRecord with CAP_INPUT_WRITE");
                check(!cli.publishScreenEditorRecord(edRec, 0, 8), "publishScreenEditorRecord rejects wrong len");
                check(hr.tryPop(pop) == 32 && ByteBuffer.wrap(pop, 0, 32).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(4) == HudBridgeCodec.MHD1_OP_SCREEN_EDITOR,
                    "popped MHD1_OP_SCREEN_EDITOR");
                byte[] fakeMsg = edRec.clone();
                fakeMsg[4] = (byte) HudBridgeCodec.MHD1_OP_MESSAGE;
                check(!cli.publishScreenEditorRecord(fakeMsg, 0, 32), "publishScreenEditorRecord rejects non-editor op");
            } finally {
                cli.shutdown();
            }

            // Dedicated server never records HUD messages even if CAP_HUD bit is set, but records block changes.
            HostCoreRuntime srv = new HostCoreRuntime(new FfmNativeBackend(), tmp.resolve("srv"), HostAbi.MC_26_4_1, true, false, true);
            try {
                srv.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) (HostAbi.CAP_HUD | HostAbi.CAP_WORLD_READ));
                srv.syncHooksMask();
                check(!srv.isHudMirrorActive() && !srv.isScreenEditorMirrorActive(), "dedicated server HUD/editor mirror is false");
                byte[] srvEd = new byte[HudBridgeCodec.MHD1_SCREEN_EDITOR_BYTES];
                HudBridgeCodec.encodeScreenEditor(srvEd, 0, HudBridgeCodec.SCREEN_EDITOR_BOOK, 1L, 0, 0, 0, false);
                check(!srv.publishScreenEditorRecord(srvEd, 0, 32), "dedicated server skips screen editor record");
                check(srv.recordClientMessage(HudBridgeCodec.MSG_KIND_CHAT, 0L, 0L, "nope") == 0L, "dedicated server skips HUD msg");
                check(!srv.publishPlayerTabRecord(srvEd, 0, 32), "dedicated server skips player tab record");
                check(srv.isWorldReadActive() && srv.recordBlockChange(0, 2, 3, 4, 5) == 1L, "dedicated server records block change");
            } finally {
                srv.shutdown();
            }
        } finally {
            Files.deleteIfExists(tmp.resolve("cli"));
            Files.deleteIfExists(tmp.resolve("srv"));
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Verifies {@link ClassFileHooker.Hook#exit} ({@link ClassFileHooker.Point#FINALLY}) runs on
     * every normal return and uncaught exception (preserving {@code this} and rethrowing the exact
     * exception), preserves inner typed {@code catch} handlers, is skipped when {@code HEAD_VETO}
     * returns early, and does not re-enter itself when the exit hook throws.
     */
    private static void testFinallyHookRunsOnReturnAndThrowNotVeto() throws Exception {
        boolean rejectedNonVoid = false;
        try {
            ClassFileHooker.Hook.exit("run", "(I)Z", "com/marrow/test/FinallySink", "bad", "()Z");
        } catch (IllegalArgumentException expected) {
            rejectedNonVoid = true;
        }
        check(rejectedNonVoid, "Hook.exit rejects non-void target descriptor");

        int pub = ClassFile.ACC_PUBLIC;
        int pubStatic = pub | ClassFile.ACC_STATIC;
        ClassDesc cdTarget = ClassDesc.ofInternalName("com/marrow/test/FinallyTarget");
        ClassDesc cdSink = ClassDesc.ofInternalName("com/marrow/test/FinallySink");
        ClassDesc cdIae = ClassDesc.ofInternalName("java/lang/IllegalArgumentException");
        ClassDesc cdIse = ClassDesc.ofInternalName("java/lang/IllegalStateException");
        ClassDesc cdUoe = ClassDesc.ofInternalName("java/lang/UnsupportedOperationException");
        ClassFile cf = ClassFile.of();

        byte[] sinkBytes = cf.build(cdSink, cb -> {
            cb.withFlags(pub);
            cb.withField("veto", ConstantDescs.CD_boolean, pubStatic);
            cb.withField("throwInExit", ConstantDescs.CD_boolean, pubStatic);
            cb.withField("beforeCount", ConstantDescs.CD_int, pubStatic);
            cb.withField("exitCount", ConstantDescs.CD_int, pubStatic);
            cb.withField("lastSelf", ConstantDescs.CD_Object, pubStatic);
            cb.withMethodBody("before", MethodTypeDesc.of(ConstantDescs.CD_boolean, cdTarget), pubStatic, c -> {
                c.getstatic(cdSink, "beforeCount", ConstantDescs.CD_int).iconst_1().iadd()
                    .putstatic(cdSink, "beforeCount", ConstantDescs.CD_int);
                c.getstatic(cdSink, "veto", ConstantDescs.CD_boolean).ireturn();
            });
            cb.withMethodBody("after", MethodTypeDesc.of(ConstantDescs.CD_void, cdTarget), pubStatic, c -> {
                c.getstatic(cdSink, "exitCount", ConstantDescs.CD_int).iconst_1().iadd()
                    .putstatic(cdSink, "exitCount", ConstantDescs.CD_int);
                c.aload(0).putstatic(cdSink, "lastSelf", ConstantDescs.CD_Object);
                java.lang.classfile.Label ok = c.newLabel();
                c.getstatic(cdSink, "throwInExit", ConstantDescs.CD_boolean).ifeq(ok);
                c.new_(cdUoe).dup().loadConstant("exit-boom")
                    .invokespecial(cdUoe, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String))
                    .athrow();
                c.labelBinding(ok).return_();
            });
        });

        // mode 0 -> return true; mode 1 -> early return false; mode 2 -> throw & catch IAE -> return true;
        // mode 3 -> throw uncaught ISE("body-boom").
        byte[] targetRaw = cf.build(cdTarget, cb -> {
            cb.withFlags(pub);
            cb.withField("bodyRuns", ConstantDescs.CD_int, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("()V"), pub, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.ofDescriptor("()V")).return_());
            cb.withMethodBody("run", MethodTypeDesc.ofDescriptor("(I)Z"), pub, c -> {
                c.aload(0).dup().getfield(cdTarget, "bodyRuns", ConstantDescs.CD_int).iconst_1().iadd()
                    .putfield(cdTarget, "bodyRuns", ConstantDescs.CD_int);
                java.lang.classfile.Label not1 = c.newLabel();
                java.lang.classfile.Label not2 = c.newLabel();
                java.lang.classfile.Label not3 = c.newLabel();
                c.iload(1).iconst_1().if_icmpne(not1);
                c.iconst_0().ireturn();
                c.labelBinding(not1);
                c.iload(1).iconst_2().if_icmpne(not2);
                java.lang.classfile.Label ts = c.newLabel();
                java.lang.classfile.Label te = c.newLabel();
                java.lang.classfile.Label th = c.newLabel();
                c.labelBinding(ts);
                c.new_(cdIae).dup().loadConstant("caught")
                    .invokespecial(cdIae, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String))
                    .athrow();
                c.labelBinding(te);
                c.labelBinding(th);
                c.pop().iconst_1().ireturn();
                c.exceptionCatch(ts, te, th, cdIae);
                c.labelBinding(not2);
                c.iload(1).iconst_3().if_icmpne(not3);
                c.new_(cdIse).dup().loadConstant("body-boom")
                    .invokespecial(cdIse, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String))
                    .athrow();
                c.labelBinding(not3);
                c.iconst_1().ireturn();
            });
        });

        Map<String, byte[]> map = new HashMap<>();
        map.put("com.marrow.test.FinallySink", sinkBytes);
        map.put("com.marrow.test.FinallyTarget", targetRaw);
        ClassHierarchyResolver resolver = resolverForByteMap(map);
        byte[] patched = ClassFileHooker.apply(targetRaw, List.of(
            ClassFileHooker.Hook.headVeto("run", "(I)Z",
                "com/marrow/test/FinallySink", "before", "(Lcom/marrow/test/FinallyTarget;)Z",
                ClassFileHooker.Arg.THIS),
            ClassFileHooker.Hook.exit("run", "(I)Z",
                "com/marrow/test/FinallySink", "after", "(Lcom/marrow/test/FinallyTarget;)V",
                ClassFileHooker.Arg.THIS)
        ), List.of(), resolver);
        check(patched != null && ClassFileHooker.verify(patched, resolver).isEmpty(),
            "synthetic FINALLY-patched class verifies cleanly");
        map.put("com.marrow.test.FinallyTarget", patched);

        ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
        Class<?> sinkCls = cl.loadClass("com.marrow.test.FinallySink");
        Class<?> tgtCls = cl.loadClass("com.marrow.test.FinallyTarget");
        Object tgt = tgtCls.getConstructor().newInstance();
        Method run = tgtCls.getMethod("run", int.class);

        // 1. HEAD_VETO returns early -> FINALLY does NOT run.
        sinkCls.getField("veto").setBoolean(null, true);
        check(Boolean.FALSE.equals(run.invoke(tgt, 0)), "FINALLY: veto returns false");
        check(sinkCls.getField("beforeCount").getInt(null) == 1
                && sinkCls.getField("exitCount").getInt(null) == 0
                && tgtCls.getField("bodyRuns").getInt(tgt) == 0,
            "FINALLY: skipped on HEAD_VETO early return");

        // 2. Normal return (mode 0) and early return (mode 1) -> FINALLY runs once each.
        sinkCls.getField("veto").setBoolean(null, false);
        check(Boolean.TRUE.equals(run.invoke(tgt, 0)), "FINALLY: mode 0 returns true");
        check(sinkCls.getField("exitCount").getInt(null) == 1
                && sinkCls.getField("lastSelf").get(null) == tgt,
            "FINALLY: ran once on normal return with this");
        check(Boolean.FALSE.equals(run.invoke(tgt, 1)), "FINALLY: mode 1 returns false");
        check(sinkCls.getField("exitCount").getInt(null) == 2,
            "FINALLY: ran once on early return");

        // 3. Internally caught exception (mode 2) -> inner catch wins, FINALLY runs once.
        check(Boolean.TRUE.equals(run.invoke(tgt, 2)), "FINALLY: mode 2 inner catch returns true");
        check(sinkCls.getField("exitCount").getInt(null) == 3,
            "FINALLY: ran once when inner catch handled exception");

        // 4. Uncaught exception (mode 3) -> FINALLY runs once and rethrows original exception.
        sinkCls.getField("lastSelf").set(null, null);
        Throwable caught = null;
        try {
            run.invoke(tgt, 3);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            caught = ite.getCause();
        }
        check(caught instanceof IllegalStateException && "body-boom".equals(caught.getMessage()),
            "FINALLY: rethrows original uncaught exception");
        check(sinkCls.getField("exitCount").getInt(null) == 4
                && sinkCls.getField("lastSelf").get(null) == tgt,
            "FINALLY: ran once on uncaught exception with this");

        // 5. Exit hook throwing on normal return is NOT re-entered by catch-all.
        sinkCls.getField("throwInExit").setBoolean(null, true);
        Throwable exitCaught = null;
        try {
            run.invoke(tgt, 0);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            exitCaught = ite.getCause();
        }
        check(exitCaught instanceof UnsupportedOperationException && "exit-boom".equals(exitCaught.getMessage()),
            "FINALLY: propagates exit-hook exception");
        check(sinkCls.getField("exitCount").getInt(null) == 5,
            "FINALLY: throwing exit hook is not invoked twice");
    }

    /** Typed invocation handle for patched tooltip positioner probes (zero java.lang.reflect calls). */
    public interface TooltipClampProbe {
        long position(int screenWidth, int screenHeight, int x, int y, int tooltipWidth, int tooltipHeight);
    }

    private static void putJomlVector2iStubs(Map<String, byte[]> map) {
        ClassDesc cdVec2ic = ClassDesc.of("org.joml.Vector2ic");
        ClassDesc cdVec2i = ClassDesc.of("org.joml.Vector2i");
        MethodTypeDesc mtdInt = MethodTypeDesc.of(ConstantDescs.CD_int);
        MethodTypeDesc mtdInit2 = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int, ConstantDescs.CD_int);
        MethodTypeDesc mtdAdd = MethodTypeDesc.of(cdVec2i, ConstantDescs.CD_int, ConstantDescs.CD_int);
        byte[] vec2ic = ClassFile.of().build(cdVec2ic, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT);
            cb.withMethod("x", mtdInt, ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT, mb -> {});
            cb.withMethod("y", mtdInt, ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT, mb -> {});
        });
        byte[] vec2i = ClassFile.of().build(cdVec2i, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withInterfaceSymbols(cdVec2ic);
            cb.withField("x", ConstantDescs.CD_int, ClassFile.ACC_PUBLIC);
            cb.withField("y", ConstantDescs.CD_int, ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", mtdInit2, ClassFile.ACC_PUBLIC, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void)
                    .aload(0).iload(1).putfield(cdVec2i, "x", ConstantDescs.CD_int)
                    .aload(0).iload(2).putfield(cdVec2i, "y", ConstantDescs.CD_int)
                    .return_());
            cb.withMethodBody("add", mtdAdd, ClassFile.ACC_PUBLIC, c ->
                c.aload(0).dup().getfield(cdVec2i, "x", ConstantDescs.CD_int).iload(1).iadd()
                    .putfield(cdVec2i, "x", ConstantDescs.CD_int)
                    .aload(0).dup().getfield(cdVec2i, "y", ConstantDescs.CD_int).iload(2).iadd()
                    .putfield(cdVec2i, "y", ConstantDescs.CD_int)
                    .aload(0).areturn());
            cb.withMethodBody("x", mtdInt, ClassFile.ACC_PUBLIC, c ->
                c.aload(0).getfield(cdVec2i, "x", ConstantDescs.CD_int).ireturn());
            cb.withMethodBody("y", mtdInt, ClassFile.ACC_PUBLIC, c ->
                c.aload(0).getfield(cdVec2i, "y", ConstantDescs.CD_int).ireturn());
        });
        map.put("org.joml.Vector2ic", vec2ic);
        map.put("org.joml.Vector2i", vec2i);
    }

    private static TooltipClampProbe instantiateTooltipProbe(ClassLoader cl, String binaryName) throws Exception {
        Class<?> cls = cl.loadClass(binaryName);
        try {
            java.lang.invoke.MethodHandle ctor = java.lang.invoke.MethodHandles.publicLookup()
                .findConstructor(cls, java.lang.invoke.MethodType.methodType(void.class));
            return (TooltipClampProbe) ctor.invoke();
        } catch (Exception | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new AssertionError("failed to instantiate " + binaryName, t);
        }
    }

    private static boolean startsWithTooltipWidthClamp(byte[] classBytes) {
        ClassModel cm = ClassFile.of().parse(classBytes);
        for (java.lang.classfile.MethodModel mm : cm.methods()) {
            if (!"positionTooltip".equals(mm.methodName().stringValue())
                || !Mc264Hooks.DESC_POSITION_TOOLTIP.equals(mm.methodType().stringValue())
                || mm.code().isEmpty()) {
                continue;
            }
            List<java.lang.classfile.Instruction> insns = new ArrayList<>();
            for (java.lang.classfile.CodeElement el : mm.code().get()) {
                if (el instanceof java.lang.classfile.Instruction insn) {
                    insns.add(insn);
                    if (insns.size() == 3) {
                        break;
                    }
                }
            }
            if (insns.size() < 3) {
                return false;
            }
            return insns.get(0) instanceof java.lang.classfile.instruction.LoadInstruction ld
                && ld.slot() == 1
                && insns.get(1) instanceof java.lang.classfile.instruction.InvokeInstruction inv
                && Mc264Hooks.BRIDGE.equals(inv.owner().asInternalName())
                && "clampTooltipScreenWidth".equals(inv.name().stringValue())
                && "(I)I".equals(inv.type().stringValue())
                && insns.get(2) instanceof java.lang.classfile.instruction.StoreInstruction st
                && st.slot() == 1;
        }
        return false;
    }

    private static void testTooltipScreenWidthClampHooks() throws Exception {
        ClassDesc cdVec2ic = ClassDesc.of("org.joml.Vector2ic");
        ClassDesc cdVec2i = ClassDesc.of("org.joml.Vector2i");
        ClassDesc cdProbe = ClassDesc.ofInternalName("com/marrow/hostcore/Mc264HooksTest$TooltipClampProbe");
        MethodTypeDesc mtdInt = MethodTypeDesc.of(ConstantDescs.CD_int);
        MethodTypeDesc mtdInit2 = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int, ConstantDescs.CD_int);
        MethodTypeDesc mtdPos = MethodTypeDesc.ofDescriptor(Mc264Hooks.DESC_POSITION_TOOLTIP);
        MethodTypeDesc mtdProbe = MethodTypeDesc.ofDescriptor("(IIIIII)J");

        Map<String, byte[]> map = new HashMap<>();
        putJomlVector2iStubs(map);
        List<String> targets = List.of(
            Mc264Hooks.CLS_DEFAULT_TOOLTIP_POSITIONER,
            Mc264Hooks.CLS_MENU_TOOLTIP_POSITIONER
        );
        for (String internal : targets) {
            ClassDesc cdSelf = ClassDesc.ofInternalName(internal);
            byte[] raw = ClassFile.of().build(cdSelf, cb -> {
                cb.withFlags(ClassFile.ACC_PUBLIC);
                cb.withInterfaceSymbols(cdProbe);
                cb.withMethodBody("<init>", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, c ->
                    c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void).return_());
                // Returns Vector2i(observedScreenWidth, mix(screenHeight, x, y, tooltipWidth, tooltipHeight)).
                cb.withMethodBody("positionTooltip", mtdPos, ClassFile.ACC_PUBLIC, c ->
                    c.new_(cdVec2i).dup()
                        .iload(1)
                        .iload(2).bipush(31).imul().iload(3).iadd()
                        .bipush(31).imul().iload(4).iadd()
                        .bipush(31).imul().iload(5).iadd()
                        .bipush(31).imul().iload(6).iadd()
                        .invokespecial(cdVec2i, "<init>", mtdInit2)
                        .areturn());
                cb.withMethodBody("position", mtdProbe, ClassFile.ACC_PUBLIC, c ->
                    c.aload(0).iload(1).iload(2).iload(3).iload(4).iload(5).iload(6)
                        .invokevirtual(cdSelf, "positionTooltip", mtdPos)
                        .astore(7)
                        .aload(7).invokeinterface(cdVec2ic, "x", mtdInt).i2l().bipush(32).lshl()
                        .aload(7).invokeinterface(cdVec2ic, "y", mtdInt).i2l().loadConstant(0xFFFFFFFFL).land()
                        .lor().lreturn());
            });
            map.put(internal.replace('/', '.'), raw);
        }

        ClassHierarchyResolver resolver = resolverForByteMap(map);
        for (String internal : targets) {
            String binary = internal.replace('/', '.');
            byte[] raw = map.get(binary);
            check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                "dedicated server does not patch " + internal);
            byte[] patched = Mc264Hooks.patchClass(internal, raw, false, false, false, resolver);
            check(patched != null && patched.length > 0, "base client (agent=false) patches " + internal);
            List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
            check(errs.isEmpty(), "synthetic tooltip clamp verifies for " + internal + ": " + errs);
            check(startsWithTooltipWidthClamp(patched),
                "synthetic " + internal + ".positionTooltip starts with slot-1 clampTooltipScreenWidth");
            map.put(binary, patched);
        }

        int prevExcl = MarrowBridge.rightExclusionX;
        int expectedMix = (((360 * 31 + 400) * 31 + 100) * 31 + 120) * 31 + 24;
        int[][] cases = {
            { 0, 640 },
            { -5, 640 },
            { 10, 640 },   // lim = 4 (not > 4) -> unchanged
            { 11, 5 },     // lim = 5 (> 4 and < 640) -> clamped
            { 480, 474 },  // lim = 474 -> clamped
            { 640, 634 },  // lim = 634 -> clamped
            { 700, 640 },  // lim = 694 (>= 640) -> unchanged
        };
        try {
            ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
            for (String internal : targets) {
                TooltipClampProbe probe = instantiateTooltipProbe(cl, internal.replace('/', '.'));
                for (int[] tc : cases) {
                    MarrowBridge.setRightExclusionX(tc[0]);
                    long packed = probe.position(640, 360, 400, 100, 120, 24);
                    int gotW = (int) (packed >> 32);
                    int gotMix = (int) packed;
                    check(gotW == tc[1],
                        internal + " excl=" + tc[0] + " expected width " + tc[1] + ", got " + gotW);
                    check(gotMix == expectedMix,
                        internal + " excl=" + tc[0] + " preserved remaining args");
                }
            }
        } finally {
            MarrowBridge.setRightExclusionX(prevExcl);
        }
    }

    private static void testRealDefaultTooltipPositionerClamp(JarFile jar, byte[] patchedDefault) throws Exception {
        String ifaceInternal = "net/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner";
        JarEntry ifaceEntry = jar.getJarEntry(ifaceInternal + ".class");
        check(ifaceEntry != null, "26.4.1 JAR contains " + ifaceInternal);
        byte[] ifaceBytes;
        try (InputStream in = jar.getInputStream(ifaceEntry)) {
            ifaceBytes = in.readAllBytes();
        }
        Map<String, byte[]> map = new HashMap<>();
        putJomlVector2iStubs(map);
        map.put(ifaceInternal.replace('/', '.'), ifaceBytes);
        map.put(Mc264Hooks.CLS_DEFAULT_TOOLTIP_POSITIONER.replace('/', '.'), patchedDefault);

        ClassDesc cdCaller = ClassDesc.of("com.marrow.test.RealDefaultTooltipCaller");
        ClassDesc cdProbe = ClassDesc.ofInternalName("com/marrow/hostcore/Mc264HooksTest$TooltipClampProbe");
        ClassDesc cdDef = ClassDesc.ofInternalName(Mc264Hooks.CLS_DEFAULT_TOOLTIP_POSITIONER);
        ClassDesc cdIface = ClassDesc.ofInternalName(ifaceInternal);
        ClassDesc cdVec2ic = ClassDesc.of("org.joml.Vector2ic");
        MethodTypeDesc mtdInt = MethodTypeDesc.of(ConstantDescs.CD_int);
        MethodTypeDesc mtdPos = MethodTypeDesc.ofDescriptor(Mc264Hooks.DESC_POSITION_TOOLTIP);
        byte[] caller = ClassFile.of().build(cdCaller, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withInterfaceSymbols(cdProbe);
            cb.withMethodBody("<init>", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void).return_());
            cb.withMethodBody("position", MethodTypeDesc.ofDescriptor("(IIIIII)J"), ClassFile.ACC_PUBLIC, c ->
                c.getstatic(cdDef, "INSTANCE", cdIface)
                    .iload(1).iload(2).iload(3).iload(4).iload(5).iload(6)
                    .invokeinterface(cdIface, "positionTooltip", mtdPos)
                    .astore(7)
                    .aload(7).invokeinterface(cdVec2ic, "x", mtdInt).i2l().bipush(32).lshl()
                    .aload(7).invokeinterface(cdVec2ic, "y", mtdInt).i2l().loadConstant(0xFFFFFFFFL).land()
                    .lor().lreturn());
        });
        map.put("com.marrow.test.RealDefaultTooltipCaller", caller);

        int prevExcl = MarrowBridge.rightExclusionX;
        try {
            ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
            TooltipClampProbe probe = instantiateTooltipProbe(cl, "com.marrow.test.RealDefaultTooltipCaller");
            // { excl, mouseX, mouseY, tooltipW, tooltipH, expectedX, expectedY }
            int[][] cases = {
                { 0, 400, 100, 100, 20, 412, 88 },    // disabled: stays right of cursor
                { 480, 400, 100, 100, 20, 288, 88 },  // 412 + 100 > 474: flips left of overlay
                { 480, 200, 100, 100, 20, 212, 88 },  // 212 + 100 <= 474: stays right of cursor
                { 480, 490, 100, 100, 20, 378, 88 },  // mouseX >= excl: flips left of cursor
                { 200, 100, 100, 250, 20, 4, 88 },    // tooltipWidth > lim: clamped to x >= 4
                { 10, 400, 100, 100, 20, 412, 88 },   // lim = 4 (not > 4): unclamped
                { 700, 400, 355, 100, 20, 412, 337 }, // lim >= 640: unclamped X, bottom Y clamp intact
            };
            for (int[] tc : cases) {
                MarrowBridge.setRightExclusionX(tc[0]);
                long packed = probe.position(640, 360, tc[1], tc[2], tc[3], tc[4]);
                int gotX = (int) (packed >> 32);
                int gotY = (int) packed;
                check(gotX == tc[5] && gotY == tc[6],
                    "real DefaultTooltipPositioner excl=" + tc[0] + " mouseX=" + tc[1] + " tw=" + tc[3]
                        + " expected (" + tc[5] + "," + tc[6] + "), got (" + gotX + "," + gotY + ")");
            }
        } finally {
            MarrowBridge.setRightExclusionX(prevExcl);
        }
    }

    /** Probe interface implemented by the synthetic {@code ToastManager} test class. */
    public interface ToastClampProbe {
        int observedWidth(int guiWidth);
    }

    private static boolean clampsToastGuiWidth(byte[] classBytes) {
        ClassModel cm = ClassFile.of().parse(classBytes);
        for (java.lang.classfile.MethodModel mm : cm.methods()) {
            if (!"extractRenderState".equals(mm.methodName().stringValue())
                || !Mc264Hooks.DESC_TOAST_EXTRACT.equals(mm.methodType().stringValue())
                || mm.code().isEmpty()) {
                continue;
            }
            java.lang.classfile.Instruction prev = null;
            for (java.lang.classfile.CodeElement el : mm.code().get()) {
                if (!(el instanceof java.lang.classfile.Instruction insn)) {
                    continue;
                }
                if (prev instanceof java.lang.classfile.instruction.InvokeInstruction pInv
                    && Mc264Hooks.CLS_GUI_GRAPHICS_EXTRACTOR.equals(pInv.owner().asInternalName())
                    && "guiWidth".equals(pInv.name().stringValue())
                    && "()I".equals(pInv.type().stringValue())) {
                    return insn instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && Mc264Hooks.BRIDGE.equals(inv.owner().asInternalName())
                        && "clampToastRightX".equals(inv.name().stringValue())
                        && "(I)I".equals(inv.type().stringValue());
                }
                prev = insn;
            }
        }
        return false;
    }

    private static void testToastManagerRightXClampHook() throws Exception {
        ClassDesc cdGfx = ClassDesc.ofInternalName(Mc264Hooks.CLS_GUI_GRAPHICS_EXTRACTOR);
        ClassDesc cdTm = ClassDesc.ofInternalName(Mc264Hooks.CLS_TOAST_MANAGER);
        ClassDesc cdProbe = ClassDesc.ofInternalName("com/marrow/hostcore/Mc264HooksTest$ToastClampProbe");
        MethodTypeDesc mtdInitInt = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int);
        MethodTypeDesc mtdInt = MethodTypeDesc.of(ConstantDescs.CD_int);
        MethodTypeDesc mtdExtract = MethodTypeDesc.ofDescriptor(Mc264Hooks.DESC_TOAST_EXTRACT);
        MethodTypeDesc mtdProbe = MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int);

        byte[] gfxRaw = ClassFile.of().build(cdGfx, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("w", ConstantDescs.CD_int, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL);
            cb.withMethodBody("<init>", mtdInitInt, ClassFile.ACC_PUBLIC, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void)
                    .aload(0).iload(1).putfield(cdGfx, "w", ConstantDescs.CD_int)
                    .return_());
            cb.withMethodBody("guiWidth", mtdInt, ClassFile.ACC_PUBLIC, c ->
                c.aload(0).getfield(cdGfx, "w", ConstantDescs.CD_int).ireturn());
        });
        byte[] tmRaw = ClassFile.of().build(cdTm, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withInterfaceSymbols(cdProbe);
            cb.withField("lastWidth", ConstantDescs.CD_int, ClassFile.ACC_PRIVATE);
            cb.withMethodBody("<init>", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void).return_());
            cb.withMethodBody("extractRenderState", mtdExtract, ClassFile.ACC_PUBLIC, c ->
                c.aload(1).invokevirtual(cdGfx, "guiWidth", mtdInt).istore(2)
                    .aload(0).iload(2).putfield(cdTm, "lastWidth", ConstantDescs.CD_int)
                    .return_());
            cb.withMethodBody("observedWidth", mtdProbe, ClassFile.ACC_PUBLIC, c ->
                c.aload(0).new_(cdGfx).dup().iload(1).invokespecial(cdGfx, "<init>", mtdInitInt)
                    .invokevirtual(cdTm, "extractRenderState", mtdExtract)
                    .aload(0).getfield(cdTm, "lastWidth", ConstantDescs.CD_int).ireturn());
        });

        Map<String, byte[]> map = new HashMap<>();
        map.put(Mc264Hooks.CLS_GUI_GRAPHICS_EXTRACTOR.replace('/', '.'), gfxRaw);
        String tmBin = Mc264Hooks.CLS_TOAST_MANAGER.replace('/', '.');
        map.put(tmBin, tmRaw);

        ClassHierarchyResolver resolver = resolverForByteMap(map);
        check(Mc264Hooks.patchClass(Mc264Hooks.CLS_TOAST_MANAGER, tmRaw, true, resolver) == null,
            "dedicated server does not patch ToastManager");
        byte[] patched = Mc264Hooks.patchClass(Mc264Hooks.CLS_TOAST_MANAGER, tmRaw, false, false, false, resolver);
        check(patched != null && patched.length > 0, "base client (agent=false) patches ToastManager");
        List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
        check(errs.isEmpty(), "synthetic ToastManager clamp verifies: " + errs);
        check(clampsToastGuiWidth(patched),
            "synthetic ToastManager.extractRenderState filters guiWidth() through clampToastRightX");
        map.put(tmBin, patched);

        int prevExcl = MarrowBridge.rightExclusionX;
        int[][] cases = {
            { 640, 0, 640 },
            { 640, -5, 640 },
            { 640, 169, 640 }, // lim = 163 (< 164) -> unchanged, never clips 160px toast off left edge
            { 640, 170, 164 }, // lim = 164 -> clamped (toast x = 4..164)
            { 640, 422, 416 }, // lim = 416 -> clamped (toast x = 256..416, clear of right overlay)
            { 640, 640, 634 }, // lim = 634 -> clamped
            { 640, 700, 640 }, // lim = 694 (>= 640) -> unchanged
            { 320, 160, 320 }, // narrow window, lim = 154 (< 164) -> unchanged
        };
        try {
            ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
            Class<?> cls = Class.forName(tmBin, true, cl);
            java.lang.invoke.MethodHandle ctor = java.lang.invoke.MethodHandles.publicLookup()
                .findConstructor(cls, java.lang.invoke.MethodType.methodType(void.class));
            ToastClampProbe probe;
            try {
                probe = (ToastClampProbe) ctor.invoke();
            } catch (Throwable t) {
                throw new AssertionError("failed to instantiate " + tmBin, t);
            }
            for (int[] tc : cases) {
                MarrowBridge.setRightExclusionX(tc[1]);
                int got = probe.observedWidth(tc[0]);
                check(got == tc[2],
                    "ToastManager w=" + tc[0] + " excl=" + tc[1] + " expected " + tc[2] + ", got " + got);
            }
        } finally {
            MarrowBridge.setRightExclusionX(prevExcl);
        }
    }

    private static final Map<String, List<String[]>> CONTAINER_MIRROR_HOOKS = Map.ofEntries(
        Map.entry(Mc264Hooks.CLS_BASE_CONTAINER_BLOCK_ENTITY, List.of(
            new String[] { "removeItemNoUpdate", "(I)Lnet/minecraft/world/item/ItemStack;" },
            new String[] { "clearContent", "()V" }
        )),
        Map.entry(Mc264Hooks.CLS_ABSTRACT_FURNACE_BLOCK_ENTITY, List.<String[]>of(
            new String[] { "setItem", "(ILnet/minecraft/world/item/ItemStack;)V" }
        )),
        Map.entry(Mc264Hooks.CLS_HOPPER_BLOCK_ENTITY, List.of(
            new String[] { "setItem", "(ILnet/minecraft/world/item/ItemStack;)V" },
            new String[] { "removeItem", "(II)Lnet/minecraft/world/item/ItemStack;" }
        )),
        Map.entry(Mc264Hooks.CLS_DISPENSER_BLOCK_ENTITY, List.<String[]>of(
            new String[] { "insertItem", "(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;" }
        )),
        Map.entry(Mc264Hooks.CLS_CHISELED_BOOKSHELF_BLOCK_ENTITY, List.of(
            new String[] { "setItem", "(ILnet/minecraft/world/item/ItemStack;)V" },
            new String[] { "removeItem", "(II)Lnet/minecraft/world/item/ItemStack;" }
        )),
        Map.entry(Mc264Hooks.CLS_LIST_BACKED_CONTAINER, List.of(
            new String[] { "setItemNoUpdate", "(ILnet/minecraft/world/item/ItemStack;)V" },
            new String[] { "removeItemNoUpdate", "(I)Lnet/minecraft/world/item/ItemStack;" },
            new String[] { "clearContent", "()V" }
        )),
        Map.entry(Mc264Hooks.CLS_DECORATED_POT_BLOCK_ENTITY, List.of(
            new String[] { "setTheItem", "(Lnet/minecraft/world/item/ItemStack;)V" },
            new String[] { "splitTheItem", "(I)Lnet/minecraft/world/item/ItemStack;" }
        )),
        Map.entry(Mc264Hooks.CLS_JUKEBOX_BLOCK_ENTITY, List.<String[]>of(
            new String[] { "setTheItem", "(Lnet/minecraft/world/item/ItemStack;)V" }
        ))
    );

    private static int countMethodCallsNamed(byte[] classBytes, String methodName, String methodDesc, String callee) {
        int count = 0;
        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(classBytes).methods()) {
            if (!methodName.equals(mm.methodName().stringValue())
                || !methodDesc.equals(mm.methodType().stringValue())
                || mm.code().isEmpty()) {
                continue;
            }
            for (java.lang.classfile.CodeElement el : mm.code().get()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction ii
                    && callee.equals(ii.name().stringValue())) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Verifies every return instruction in {@code methodName+methodDesc} is immediately preceded by
     * {@code aload_0; invokestatic Mc264Adapter.onContainerBlockEntityChanged(Container)} with no
     * intervening branch {@code LabelTarget}, and that vanilla {@code setChanged} call counts are unchanged.
     */
    private static void verifyContainerDirtyTail(
        String internal, byte[] raw, byte[] patched, String methodName, String methodDesc
    ) {
        int rawSetChanged = countMethodCallsNamed(raw, methodName, methodDesc, "setChanged");
        int patchedSetChanged = countMethodCallsNamed(patched, methodName, methodDesc, "setChanged");
        check(patchedSetChanged == rawSetChanged,
            "patched " + internal + "." + methodName + " preserves vanilla setChanged count ("
                + rawSetChanged + " vs " + patchedSetChanged + ")");
        boolean found = false;
        int returns = 0;
        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(patched).methods()) {
            if (!methodName.equals(mm.methodName().stringValue())
                || !methodDesc.equals(mm.methodType().stringValue())
                || mm.code().isEmpty()) {
                continue;
            }
            found = true;
            java.lang.classfile.CodeElement prev2 = null;
            java.lang.classfile.CodeElement prev1 = null;
            for (java.lang.classfile.CodeElement el : mm.code().get()) {
                if (!(el instanceof java.lang.classfile.Instruction)
                    && !(el instanceof java.lang.classfile.instruction.LabelTarget)) {
                    continue;
                }
                if (el instanceof java.lang.classfile.instruction.ReturnInstruction) {
                    returns++;
                    boolean okInvoke = prev1 instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && Mc264Hooks.ADAPTER.equals(ii.owner().asInternalName())
                        && "onContainerBlockEntityChanged".equals(ii.name().stringValue())
                        && Mc264Hooks.DESC_CONTAINER_CHANGED.equals(ii.type().stringValue());
                    boolean okLoadThis = prev2 instanceof java.lang.classfile.instruction.LoadInstruction li
                        && li.slot() == 0;
                    check(okInvoke && okLoadThis,
                        "patched " + internal + "." + methodName + methodDesc
                            + " calls onContainerBlockEntityChanged(this) directly before every return (no bypass label)");
                }
                prev2 = prev1;
                prev1 = el;
            }
        }
        check(found && returns > 0,
            "patched " + internal + "." + methodName + methodDesc + " exists and has >=1 return");
    }

    private static Map<String, byte[]> buildContainerMirrorBaseStubs() {
        int pub = ClassFile.ACC_PUBLIC;
        int pubStatic = pub | ClassFile.ACC_STATIC;
        ClassFile cf = ClassFile.of();
        ClassDesc cdCont = ClassDesc.ofInternalName("net/minecraft/world/Container");
        ClassDesc cdLvl = ClassDesc.ofInternalName("net/minecraft/world/level/Level");
        ClassDesc cdSrvLvl = ClassDesc.ofInternalName("net/minecraft/server/level/ServerLevel");
        ClassDesc cdStack = ClassDesc.ofInternalName("net/minecraft/world/item/ItemStack");
        ClassDesc cdNnl = ClassDesc.ofInternalName("net/minecraft/core/NonNullList");
        ClassDesc cdBe = ClassDesc.ofInternalName(Mc264Hooks.CLS_BLOCK_ENTITY);
        ClassDesc cdAd = ClassDesc.ofInternalName(Mc264Hooks.ADAPTER);
        ClassDesc cdArrList = ClassDesc.of("java.util.ArrayList");
        Map<String, byte[]> map = new HashMap<>();

        map.put("net.minecraft.world.Container", cf.build(cdCont, cb ->
            cb.withFlags(pub | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT)));
        map.put("net.minecraft.world.level.Level", cf.build(cdLvl, cb -> {
            cb.withFlags(pub);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void), pub, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void)).return_());
        }));
        map.put("net.minecraft.server.level.ServerLevel", cf.build(cdSrvLvl, cb -> {
            cb.withFlags(pub).withSuperclass(cdLvl);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void), pub, c ->
                c.aload(0).invokespecial(cdLvl, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void)).return_());
        }));
        map.put("net.minecraft.core.NonNullList", cf.build(cdNnl, cb -> {
            cb.withFlags(pub).withSuperclass(cdArrList);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void), pub, c ->
                c.aload(0).invokespecial(cdArrList, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void)).return_());
        }));
        map.put("net.minecraft.world.item.ItemStack", cf.build(cdStack, cb -> {
            cb.withFlags(pub);
            cb.withField("id", ConstantDescs.CD_int, pub);
            cb.withField("count", ConstantDescs.CD_int, pub);
            cb.withMethodBody("<init>",
                MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int, ConstantDescs.CD_int), pub, c -> {
                    c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void));
                    c.aload(0).iload(1).putfield(cdStack, "id", ConstantDescs.CD_int);
                    c.aload(0).iload(2).putfield(cdStack, "count", ConstantDescs.CD_int);
                    c.return_();
                });
            cb.withMethodBody("isEmpty", MethodTypeDesc.of(ConstantDescs.CD_boolean), pub, c -> {
                java.lang.classfile.Label yes = c.newLabel();
                c.aload(0).getfield(cdStack, "id", ConstantDescs.CD_int).ifeq(yes);
                c.aload(0).getfield(cdStack, "count", ConstantDescs.CD_int).ifle(yes);
                c.iconst_0().ireturn();
                c.labelBinding(yes).iconst_1().ireturn();
            });
            cb.withMethodBody("isSameItemSameComponents",
                MethodTypeDesc.of(ConstantDescs.CD_boolean, cdStack, cdStack), pubStatic, c -> {
                    java.lang.classfile.Label no = c.newLabel();
                    c.aload(0).getfield(cdStack, "id", ConstantDescs.CD_int);
                    c.aload(1).getfield(cdStack, "id", ConstantDescs.CD_int);
                    c.if_icmpne(no);
                    c.iconst_1().ireturn();
                    c.labelBinding(no).iconst_0().ireturn();
                });
            cb.withMethodBody("limitSize", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int), pub, c -> {
                java.lang.classfile.Label ok = c.newLabel();
                c.aload(0).getfield(cdStack, "count", ConstantDescs.CD_int).iload(1).if_icmple(ok);
                c.aload(0).iload(1).putfield(cdStack, "count", ConstantDescs.CD_int);
                c.labelBinding(ok).return_();
            });
        }));
        map.put(Mc264Hooks.CLS_BLOCK_ENTITY.replace('/', '.'), cf.build(cdBe, cb -> {
            cb.withFlags(pub);
            cb.withField("level", cdLvl, pub);
            cb.withField("setChangedCalls", ConstantDescs.CD_int, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void), pub, c ->
                c.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void)).return_());
            cb.withMethodBody("setChanged", MethodTypeDesc.of(ConstantDescs.CD_void), pub, c -> {
                c.aload(0).aload(0).getfield(cdBe, "setChangedCalls", ConstantDescs.CD_int)
                    .iconst_1().iadd().putfield(cdBe, "setChangedCalls", ConstantDescs.CD_int);
                c.return_();
            });
        }));
        map.put("com.marrow.mc264.Mc264Adapter", cf.build(cdAd, cb -> {
            cb.withFlags(pub);
            cb.withField("dirtyCalls", ConstantDescs.CD_int, pubStatic);
            cb.withField("lastContainer", cdCont, pubStatic);
            cb.withMethodBody("onContainerBlockEntityChanged",
                MethodTypeDesc.of(ConstantDescs.CD_void, cdCont), pubStatic, c -> {
                    c.getstatic(cdAd, "dirtyCalls", ConstantDescs.CD_int).iconst_1().iadd()
                        .putstatic(cdAd, "dirtyCalls", ConstantDescs.CD_int);
                    c.aload(0).putstatic(cdAd, "lastContainer", cdCont);
                    c.return_();
                });
        }));
        return map;
    }

    private static void exerciseFurnaceSetItem(ClassLoader cl, String label) throws Exception {
        Class<?> stackCls = cl.loadClass("net.minecraft.world.item.ItemStack");
        Class<?> srvLvlCls = cl.loadClass("net.minecraft.server.level.ServerLevel");
        Class<?> nnlCls = cl.loadClass("net.minecraft.core.NonNullList");
        Class<?> furnCls = cl.loadClass(Mc264Hooks.CLS_ABSTRACT_FURNACE_BLOCK_ENTITY.replace('/', '.'));
        Class<?> adCls = cl.loadClass("com.marrow.mc264.Mc264Adapter");
        var stackCtor = stackCls.getConstructor(int.class, int.class);
        Object empty = stackCtor.newInstance(0, 0);
        Object ironOre1 = stackCtor.newInstance(1, 1);
        Object ironOre8 = stackCtor.newInstance(1, 8);
        Object coal4 = stackCtor.newInstance(2, 4);
        Object ironIngot4 = stackCtor.newInstance(3, 4);
        Object goldOre1 = stackCtor.newInstance(4, 1);

        Object furnace = furnCls.getConstructor().newInstance();
        @SuppressWarnings("unchecked")
        List<Object> items = (List<Object>) nnlCls.getConstructor().newInstance();
        items.add(empty);
        items.add(empty);
        items.add(empty);
        furnCls.getField("items").set(furnace, items);
        furnCls.getField("level").set(furnace, srvLvlCls.getConstructor().newInstance());

        Method setItem = furnCls.getMethod("setItem", int.class, stackCls);
        var dirtyField = adCls.getField("dirtyCalls");
        var lastField = adCls.getField("lastContainer");
        var vanillaField = furnCls.getField("setChangedCalls");
        dirtyField.setInt(null, 0);
        lastField.set(null, null);

        // Slot 0 new item: vanilla calls setChanged() once, hook also fires once (deduped in SyncTracker).
        setItem.invoke(furnace, 0, ironOre1);
        check(vanillaField.getInt(furnace) == 1 && dirtyField.getInt(null) == 1 && lastField.get(null) == furnace,
            label + " furnace slot 0 new item fires hook and vanilla setChanged");
        // Slot 0 same-item count change: vanilla skips setChanged(), hook MUST still fire.
        setItem.invoke(furnace, 0, ironOre8);
        check(vanillaField.getInt(furnace) == 1 && dirtyField.getInt(null) == 2 && items.get(0) == ironOre8,
            label + " furnace slot 0 same-item count change fires hook without calling vanilla setChanged");
        // Slot 1 (fuel): vanilla skips setChanged(), hook MUST still fire.
        setItem.invoke(furnace, 1, coal4);
        check(vanillaField.getInt(furnace) == 1 && dirtyField.getInt(null) == 3 && items.get(1) == coal4,
            label + " furnace slot 1 (fuel) fires hook without calling vanilla setChanged");
        // Slot 2 (output): vanilla skips setChanged(), hook MUST still fire.
        setItem.invoke(furnace, 2, ironIngot4);
        check(vanillaField.getInt(furnace) == 1 && dirtyField.getInt(null) == 4 && items.get(2) == ironIngot4,
            label + " furnace slot 2 (output) fires hook without calling vanilla setChanged");
        // Slot 0 cleared to empty: vanilla calls setChanged(), hook fires.
        setItem.invoke(furnace, 0, empty);
        check(vanillaField.getInt(furnace) == 2 && dirtyField.getInt(null) == 5 && items.get(0) == empty,
            label + " furnace slot 0 clear fires hook and vanilla setChanged");
        // Detached furnace (level == null): vanilla skips setChanged(), hook fires without throwing.
        furnCls.getField("level").set(furnace, null);
        setItem.invoke(furnace, 0, goldOre1);
        check(vanillaField.getInt(furnace) == 2 && dirtyField.getInt(null) == 6 && items.get(0) == goldOre1,
            label + " furnace slot 0 with null level fires hook safely without calling vanilla setChanged");
    }

    private static void testRealBlockItemPlaceExecution(byte[] patchedBlockItem, String label) throws Exception {
        String placeDesc = "(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;";
        java.lang.classfile.MethodModel realPlace = null;
        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(patchedBlockItem).methods()) {
            if ("place".equals(mm.methodName().stringValue()) && placeDesc.equals(mm.methodType().stringValue())) {
                realPlace = mm;
                break;
            }
        }
        check(realPlace != null, label + " patched 26.4.1 BlockItem has place(BlockPlaceContext)");
        final java.lang.classfile.MethodModel placeModel = realPlace;

        int pub = ClassFile.ACC_PUBLIC;
        int pubStat = pub | ClassFile.ACC_STATIC;
        int pubIface = pub | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT;
        ClassFile cf = ClassFile.of();
        Map<String, byte[]> map = new java.util.HashMap<>();
        java.util.function.BiConsumer<String, byte[]> put = (in, b) -> map.put(in.replace('/', '.'), b);

        String iRes = "net/minecraft/world/InteractionResult";
        String iFail = "net/minecraft/world/InteractionResult$Fail";
        String iSucc = "net/minecraft/world/InteractionResult$Success";
        String iFlags = "net/minecraft/world/flag/FeatureFlagSet";
        String iBlock = "net/minecraft/world/level/block/Block";
        String iState = "net/minecraft/world/level/block/state/BlockState";
        String iSounds = "net/minecraft/world/level/block/sounds/BlockSoundSet";
        String iPos = "net/minecraft/core/BlockPos";
        String iHolder = "net/minecraft/core/Holder";
        String iHolderRef = "net/minecraft/core/Holder$Reference";
        String iSoundSrc = "net/minecraft/sounds/SoundSource";
        String iReader = "net/minecraft/world/level/LevelReader";
        String iLevel = "net/minecraft/world/level/Level";
        String iEntity = "net/minecraft/world/entity/Entity";
        String iLiving = "net/minecraft/world/entity/LivingEntity";
        String iPlayer = "net/minecraft/world/entity/player/Player";
        String iSrvPlayer = "net/minecraft/server/level/ServerPlayer";
        String iItemInst = "net/minecraft/world/item/ItemInstance";
        String iStack = "net/minecraft/world/item/ItemStack";
        String iCtx = "net/minecraft/world/item/context/BlockPlaceContext";
        String iTrig = "net/minecraft/advancements/triggers/ItemUsedOnLocationTrigger";
        String iCrit = "net/minecraft/advancements/triggers/CriteriaTriggers";
        String iGe = "net/minecraft/world/level/gameevent/GameEvent";
        String iGeCtx = "net/minecraft/world/level/gameevent/GameEvent$Context";
        String iBi = Mc264Hooks.CLS_BLOCK_ITEM;
        String iAd = Mc264Hooks.ADAPTER;

        ClassDesc cdObj = ConstantDescs.CD_Object;
        ClassDesc cdRes = ClassDesc.ofInternalName(iRes);
        ClassDesc cdFail = ClassDesc.ofInternalName(iFail);
        ClassDesc cdSucc = ClassDesc.ofInternalName(iSucc);
        ClassDesc cdFlags = ClassDesc.ofInternalName(iFlags);
        ClassDesc cdBlock = ClassDesc.ofInternalName(iBlock);
        ClassDesc cdState = ClassDesc.ofInternalName(iState);
        ClassDesc cdSounds = ClassDesc.ofInternalName(iSounds);
        ClassDesc cdPos = ClassDesc.ofInternalName(iPos);
        ClassDesc cdHolder = ClassDesc.ofInternalName(iHolder);
        ClassDesc cdHolderRef = ClassDesc.ofInternalName(iHolderRef);
        ClassDesc cdSoundSrc = ClassDesc.ofInternalName(iSoundSrc);
        ClassDesc cdReader = ClassDesc.ofInternalName(iReader);
        ClassDesc cdLevel = ClassDesc.ofInternalName(iLevel);
        ClassDesc cdEntity = ClassDesc.ofInternalName(iEntity);
        ClassDesc cdLiving = ClassDesc.ofInternalName(iLiving);
        ClassDesc cdPlayer = ClassDesc.ofInternalName(iPlayer);
        ClassDesc cdSrvPlayer = ClassDesc.ofInternalName(iSrvPlayer);
        ClassDesc cdItemInst = ClassDesc.ofInternalName(iItemInst);
        ClassDesc cdStack = ClassDesc.ofInternalName(iStack);
        ClassDesc cdCtx = ClassDesc.ofInternalName(iCtx);
        ClassDesc cdTrig = ClassDesc.ofInternalName(iTrig);
        ClassDesc cdCrit = ClassDesc.ofInternalName(iCrit);
        ClassDesc cdGe = ClassDesc.ofInternalName(iGe);
        ClassDesc cdGeCtx = ClassDesc.ofInternalName(iGeCtx);
        ClassDesc cdBi = ClassDesc.ofInternalName(iBi);
        ClassDesc cdAd = ClassDesc.ofInternalName(iAd);
        MethodTypeDesc mtdVoid = MethodTypeDesc.of(ConstantDescs.CD_void);

        put.accept(iRes, cf.build(cdRes, cb -> {
            cb.withFlags(pubIface);
            cb.withField("FAIL", cdFail, pubStat | ClassFile.ACC_FINAL);
            cb.withField("SUCCESS", cdSucc, pubStat | ClassFile.ACC_FINAL);
            cb.withMethodBody("<clinit>", mtdVoid, ClassFile.ACC_STATIC, c -> c
                .new_(cdFail).dup().invokespecial(cdFail, "<init>", mtdVoid).putstatic(cdRes, "FAIL", cdFail)
                .new_(cdSucc).dup().invokespecial(cdSucc, "<init>", mtdVoid).putstatic(cdRes, "SUCCESS", cdSucc)
                .return_());
        }));
        for (String[] pair : new String[][] { { iFail, iRes }, { iSucc, iRes }, { iHolderRef, iHolder } }) {
            ClassDesc cd = ClassDesc.ofInternalName(pair[0]);
            put.accept(pair[0], cf.build(cd, cb -> cb.withFlags(pub)
                .withInterfaceSymbols(ClassDesc.ofInternalName(pair[1]))
                .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_())));
        }
        for (String iface : new String[] { iHolder, iReader, iItemInst }) {
            put.accept(iface, cf.build(ClassDesc.ofInternalName(iface), cb -> cb.withFlags(pubIface)));
        }
        for (String plain : new String[] { iFlags, iPos }) {
            ClassDesc cd = ClassDesc.ofInternalName(plain);
            put.accept(plain, cf.build(cd, cb -> cb.withFlags(pub)
                .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_())));
        }
        put.accept(iSoundSrc, cf.build(cdSoundSrc, cb -> cb.withFlags(pub)
            .withField("BLOCKS", cdSoundSrc, pubStat)
            .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_())));
        put.accept(iSounds, cf.build(cdSounds, cb -> cb.withFlags(pub)
            .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_())
            .withMethodBody("volume", MethodTypeDesc.of(ConstantDescs.CD_float), pub, c -> c.fconst_1().freturn())
            .withMethodBody("pitch", MethodTypeDesc.of(ConstantDescs.CD_float), pub, c -> c.fconst_1().freturn())));
        put.accept(iBlock, cf.build(cdBlock, cb -> cb.withFlags(pub)
            .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_())
            .withMethodBody("isEnabled", MethodTypeDesc.of(ConstantDescs.CD_boolean, cdFlags), pub, c -> c.iconst_1().ireturn())));
        put.accept(iState, cf.build(cdState, cb -> cb.withFlags(pub)
            .withField("block", cdBlock, pub)
            .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_())
            .withMethodBody("getBlock", MethodTypeDesc.of(cdBlock), pub, c -> c.aload(0).getfield(cdState, "block", cdBlock).areturn())
            .withMethodBody("is", MethodTypeDesc.of(ConstantDescs.CD_boolean, cdObj), pub, c -> {
                var eq = c.newLabel();
                c.aload(0).getfield(cdState, "block", cdBlock).aload(1).if_acmpeq(eq).iconst_0().ireturn().labelBinding(eq).iconst_1().ireturn();
            })
            .withMethodBody("getSounds", MethodTypeDesc.of(cdSounds, cdReader), pub, c ->
                c.new_(cdSounds).dup().invokespecial(cdSounds, "<init>", mtdVoid).areturn())));
        String[][] chain = { { iEntity, "java/lang/Object" }, { iLiving, iEntity }, { iPlayer, iLiving }, { iSrvPlayer, iPlayer } };
        for (String[] pair : chain) {
            ClassDesc cd = ClassDesc.ofInternalName(pair[0]);
            ClassDesc sup = ClassDesc.ofInternalName(pair[1]);
            put.accept(pair[0], cf.build(cd, cb -> cb.withFlags(pub).withSuperclass(sup)
                .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(sup, "<init>", mtdVoid).return_())));
        }
        put.accept(iStack, cf.build(cdStack, cb -> cb.withFlags(pub).withInterfaceSymbols(cdItemInst)
            .withField("count", ConstantDescs.CD_int, pub)
            .withField("consumes", ConstantDescs.CD_int, pub)
            .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_())
            .withMethodBody("consume", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int, cdLiving), pub, c -> c
                .aload(0).dup().getfield(cdStack, "count", ConstantDescs.CD_int).iload(1).isub().putfield(cdStack, "count", ConstantDescs.CD_int)
                .aload(0).dup().getfield(cdStack, "consumes", ConstantDescs.CD_int).iconst_1().iadd().putfield(cdStack, "consumes", ConstantDescs.CD_int)
                .return_())));
        put.accept(iGeCtx, cf.build(cdGeCtx, cb -> cb.withFlags(pub)
            .withMethodBody("of", MethodTypeDesc.of(cdGeCtx, cdEntity, cdState), pubStat, c -> c.aconst_null().areturn())));
        put.accept(iGe, cf.build(cdGe, cb -> cb.withFlags(pub)
            .withField("BLOCK_PLACE", cdHolderRef, pubStat)));
        put.accept(iLevel, cf.build(cdLevel, cb -> cb.withFlags(pub).withInterfaceSymbols(cdReader)
            .withField("state", cdState, pub)
            .withField("sounds", ConstantDescs.CD_int, pub)
            .withField("gameEvents", ConstantDescs.CD_int, pub)
            .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_())
            .withMethodBody("enabledFeatures", MethodTypeDesc.of(cdFlags), pub, c -> c.aconst_null().areturn())
            .withMethodBody("getBlockState", MethodTypeDesc.of(cdState, cdPos), pub, c -> c.aload(0).getfield(cdLevel, "state", cdState).areturn())
            .withMethodBody("playSound", MethodTypeDesc.of(ConstantDescs.CD_void, cdEntity, cdPos, cdHolder, cdSoundSrc, ConstantDescs.CD_float, ConstantDescs.CD_float), pub, c -> c
                .aload(0).dup().getfield(cdLevel, "sounds", ConstantDescs.CD_int).iconst_1().iadd().putfield(cdLevel, "sounds", ConstantDescs.CD_int).return_())
            .withMethodBody("gameEvent", MethodTypeDesc.of(ConstantDescs.CD_void, cdHolder, cdPos, cdGeCtx), pub, c -> c
                .aload(0).dup().getfield(cdLevel, "gameEvents", ConstantDescs.CD_int).iconst_1().iadd().putfield(cdLevel, "gameEvents", ConstantDescs.CD_int).return_())));
        put.accept(iTrig, cf.build(cdTrig, cb -> cb.withFlags(pub)
            .withField("triggers", ConstantDescs.CD_int, pub)
            .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_())
            .withMethodBody("trigger", MethodTypeDesc.of(ConstantDescs.CD_void, cdSrvPlayer, cdPos, cdItemInst), pub, c -> c
                .aload(0).dup().getfield(cdTrig, "triggers", ConstantDescs.CD_int).iconst_1().iadd().putfield(cdTrig, "triggers", ConstantDescs.CD_int).return_())));
        put.accept(iCrit, cf.build(cdCrit, cb -> cb.withFlags(pub)
            .withField("PLACED_BLOCK", cdTrig, pubStat)
            .withMethodBody("<clinit>", mtdVoid, ClassFile.ACC_STATIC, c -> c
                .new_(cdTrig).dup().invokespecial(cdTrig, "<init>", mtdVoid).putstatic(cdCrit, "PLACED_BLOCK", cdTrig).return_())));
        put.accept(iCtx, cf.build(cdCtx, cb -> cb.withFlags(pub)
            .withField("canPlace", ConstantDescs.CD_boolean, pub)
            .withField("level", cdLevel, pub)
            .withField("pos", cdPos, pub)
            .withField("player", cdPlayer, pub)
            .withField("stack", cdStack, pub)
            .withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_())
            .withMethodBody("canPlace", MethodTypeDesc.of(ConstantDescs.CD_boolean), pub, c -> c.aload(0).getfield(cdCtx, "canPlace", ConstantDescs.CD_boolean).ireturn())
            .withMethodBody("getLevel", MethodTypeDesc.of(cdLevel), pub, c -> c.aload(0).getfield(cdCtx, "level", cdLevel).areturn())
            .withMethodBody("getClickedPos", MethodTypeDesc.of(cdPos), pub, c -> c.aload(0).getfield(cdCtx, "pos", cdPos).areturn())
            .withMethodBody("getPlayer", MethodTypeDesc.of(cdPlayer), pub, c -> c.aload(0).getfield(cdCtx, "player", cdPlayer).areturn())
            .withMethodBody("getItemInHand", MethodTypeDesc.of(cdStack), pub, c -> c.aload(0).getfield(cdCtx, "stack", cdStack).areturn())));
        ClassDesc cdIse = ClassDesc.ofInternalName("java/lang/IllegalStateException");
        put.accept(iAd, cf.build(cdAd, cb -> cb.withFlags(pub)
            .withField("enters", ConstantDescs.CD_int, pubStat)
            .withField("exits", ConstantDescs.CD_int, pubStat)
            .withField("befores", ConstantDescs.CD_int, pubStat)
            .withField("setPlaced", ConstantDescs.CD_int, pubStat)
            .withField("cancel", ConstantDescs.CD_boolean, pubStat)
            .withField("throwInSetPlaced", ConstantDescs.CD_boolean, pubStat)
            .withField("seenBeforeCtx", cdObj, pubStat)
            .withField("seenBeforeState", cdObj, pubStat)
            .withMethodBody("onEnterBlockItemPlace", mtdVoid, pubStat, c -> c
                .getstatic(cdAd, "enters", ConstantDescs.CD_int).iconst_1().iadd().putstatic(cdAd, "enters", ConstantDescs.CD_int).return_())
            .withMethodBody("onExitBlockItemPlace", mtdVoid, pubStat, c -> c
                .getstatic(cdAd, "exits", ConstantDescs.CD_int).iconst_1().iadd().putstatic(cdAd, "exits", ConstantDescs.CD_int).return_())
            .withMethodBody("onBeforeBlockItemPlaceBlock", MethodTypeDesc.of(ConstantDescs.CD_void, cdBi, cdCtx, cdState), pubStat, c -> c
                .getstatic(cdAd, "befores", ConstantDescs.CD_int).iconst_1().iadd().putstatic(cdAd, "befores", ConstantDescs.CD_int)
                .aload(1).putstatic(cdAd, "seenBeforeCtx", cdObj)
                .aload(2).putstatic(cdAd, "seenBeforeState", cdObj)
                .return_())
            .withMethodBody("onBlockItemSetPlacedBy", MethodTypeDesc.of(ConstantDescs.CD_void, cdBlock, cdLevel, cdPos, cdState, cdLiving, cdStack, cdCtx), pubStat, c -> {
                var ok = c.newLabel();
                c.getstatic(cdAd, "setPlaced", ConstantDescs.CD_int).iconst_1().iadd().putstatic(cdAd, "setPlaced", ConstantDescs.CD_int)
                    .getstatic(cdAd, "throwInSetPlaced", ConstantDescs.CD_boolean).ifeq(ok)
                    .new_(cdIse).dup().ldc("boom").invokespecial(cdIse, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String)).athrow()
                    .labelBinding(ok).return_();
            })
            .withMethodBody("isCurrentBlockItemPlaceCancelled", MethodTypeDesc.of(ConstantDescs.CD_boolean), pubStat, c -> c
                .getstatic(cdAd, "cancel", ConstantDescs.CD_boolean).ireturn())));

        ClassFile cfRes = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolverForByteMap(map)));
        put.accept(iBi, cfRes.build(cdBi, cb -> {
            cb.withFlags(pub);
            cb.withField("block", cdBlock, pub);
            cb.withField("updatedCtx", cdCtx, pub);
            cb.withField("placementState", cdState, pub);
            cb.withField("placeOk", ConstantDescs.CD_boolean, pub);
            cb.withMethodBody("<init>", mtdVoid, pub, c -> c.aload(0).invokespecial(cdObj, "<init>", mtdVoid).return_());
            cb.withMethodBody("getBlock", MethodTypeDesc.of(cdBlock), pub, c -> c.aload(0).getfield(cdBi, "block", cdBlock).areturn());
            cb.withMethodBody("updatePlacementContext", MethodTypeDesc.of(cdCtx, cdCtx), pub, c -> c.aload(0).getfield(cdBi, "updatedCtx", cdCtx).areturn());
            cb.withMethodBody("getPlacementState", MethodTypeDesc.of(cdState, cdCtx), pub, c -> c.aload(0).getfield(cdBi, "placementState", cdState).areturn());
            cb.withMethodBody("placeBlock", MethodTypeDesc.of(ConstantDescs.CD_boolean, cdCtx, cdState), pub, c -> c.aload(0).getfield(cdBi, "placeOk", ConstantDescs.CD_boolean).ireturn());
            cb.withMethodBody("getPlaceSound", MethodTypeDesc.of(cdHolder, cdSounds), pub, c ->
                c.new_(cdHolderRef).dup().invokespecial(cdHolderRef, "<init>", mtdVoid).areturn());
            cb.withMethodBody("updateBlockStateFromTag", MethodTypeDesc.of(cdState, cdPos, cdLevel, cdStack, cdState), pubStat, c -> c.aload(3).areturn());
            cb.withMethodBody("updateCustomBlockEntityTag", MethodTypeDesc.of(ConstantDescs.CD_boolean, cdLevel, cdPlayer, cdPos, cdStack), pubStat, c -> c.iconst_0().ireturn());
            cb.withMethodBody("updateBlockEntityComponents", MethodTypeDesc.of(ConstantDescs.CD_void, cdLevel, cdPos, cdStack), pubStat, c -> c.return_());
            cb.transformMethod(placeModel, java.lang.classfile.MethodTransform.ACCEPT_ALL);
        }));

        ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
        Class<?> cRes = cl.loadClass(iRes.replace('/', '.'));
        Object failObj = cRes.getField("FAIL").get(null);
        Object succObj = cRes.getField("SUCCESS").get(null);
        Class<?> cAd = cl.loadClass(iAd.replace('/', '.'));
        Class<?> cBi = cl.loadClass(iBi.replace('/', '.'));
        Class<?> cCtx = cl.loadClass(iCtx.replace('/', '.'));
        Class<?> cLvl = cl.loadClass(iLevel.replace('/', '.'));
        Class<?> cStk = cl.loadClass(iStack.replace('/', '.'));
        Class<?> cSt = cl.loadClass(iState.replace('/', '.'));
        Object trig = cl.loadClass(iCrit.replace('/', '.')).getField("PLACED_BLOCK").get(null);
        Object blk = cl.loadClass(iBlock.replace('/', '.')).getConstructor().newInstance();
        Object st = cSt.getConstructor().newInstance();
        cSt.getField("block").set(st, blk);
        Object pos = cl.loadClass(iPos.replace('/', '.')).getConstructor().newInstance();
        Object sp = cl.loadClass(iSrvPlayer.replace('/', '.')).getConstructor().newInstance();
        Object lvl = cLvl.getConstructor().newInstance();
        cLvl.getField("state").set(lvl, st);
        Object stk = cStk.getConstructor().newInstance();
        Object origCtx = cCtx.getConstructor().newInstance();
        Object updCtx = cCtx.getConstructor().newInstance();
        for (Object cx : new Object[] { origCtx, updCtx }) {
            cCtx.getField("canPlace").setBoolean(cx, true);
            cCtx.getField("level").set(cx, lvl);
            cCtx.getField("pos").set(cx, pos);
            cCtx.getField("player").set(cx, sp);
            cCtx.getField("stack").set(cx, stk);
        }
        Object bi = cBi.getConstructor().newInstance();
        cBi.getField("block").set(bi, blk);
        cBi.getField("updatedCtx").set(bi, updCtx);
        cBi.getField("placementState").set(bi, st);
        cBi.getField("placeOk").setBoolean(bi, true);
        java.lang.reflect.Method mPlace = cBi.getMethod("place", cCtx);

        // A. Cancelled: returns FAIL, skips criteria/sound/gameEvent/consume, balances enter/exit,
        //    and passes updatedCtx (local 2) + placementState (local 3) to onBeforeBlockItemPlaceBlock.
        cStk.getField("count").setInt(stk, 5);
        cAd.getField("cancel").setBoolean(null, true);
        check(mPlace.invoke(bi, origCtx) == failObj, label + " cancelled place returns FAIL");
        check(cAd.getField("enters").getInt(null) == 1 && cAd.getField("exits").getInt(null) == 1,
            label + " cancelled place balances enter/exit");
        check(cAd.getField("befores").getInt(null) == 1 && cAd.getField("setPlaced").getInt(null) == 1,
            label + " cancelled place calls beforePlaceBlock and setPlacedBy once");
        check(cAd.getField("seenBeforeCtx").get(null) == updCtx
                && cAd.getField("seenBeforeState").get(null) == st,
            label + " onBeforeBlockItemPlaceBlock receives updated BlockPlaceContext and placementState");
        check(trig.getClass().getField("triggers").getInt(trig) == 0, label + " cancelled skips PLACED_BLOCK trigger");
        check(cLvl.getField("sounds").getInt(lvl) == 0, label + " cancelled skips playSound");
        check(cLvl.getField("gameEvents").getInt(lvl) == 0, label + " cancelled skips GameEvent.BLOCK_PLACE");
        check(cStk.getField("consumes").getInt(stk) == 0 && cStk.getField("count").getInt(stk) == 5,
            label + " cancelled skips ItemStack.consume (5 stays 5)");

        // B. Allowed: returns SUCCESS, runs criteria/sound/gameEvent/consume, balances enter/exit.
        cAd.getField("cancel").setBoolean(null, false);
        check(mPlace.invoke(bi, origCtx) == succObj, label + " allowed place returns SUCCESS");
        check(cAd.getField("enters").getInt(null) == 2 && cAd.getField("exits").getInt(null) == 2,
            label + " allowed place balances enter/exit");
        check(trig.getClass().getField("triggers").getInt(trig) == 1
                && cLvl.getField("sounds").getInt(lvl) == 1
                && cLvl.getField("gameEvents").getInt(lvl) == 1
                && cStk.getField("consumes").getInt(stk) == 1
                && cStk.getField("count").getInt(stk) == 4,
            label + " allowed place runs criteria/sound/gameEvent/consume (5 -> 4)");

        // C. Early return before placeBlock (canPlace == false).
        cCtx.getField("canPlace").setBoolean(origCtx, false);
        check(mPlace.invoke(bi, origCtx) == failObj, label + " canPlace=false returns FAIL");
        check(cAd.getField("enters").getInt(null) == 3 && cAd.getField("exits").getInt(null) == 3
                && cAd.getField("befores").getInt(null) == 2,
            label + " early return balances enter/exit without calling beforePlaceBlock");
        cCtx.getField("canPlace").setBoolean(origCtx, true);

        // D. placeBlock returns false.
        cBi.getField("placeOk").setBoolean(bi, false);
        check(mPlace.invoke(bi, origCtx) == failObj, label + " placeBlock=false returns FAIL");
        check(cAd.getField("enters").getInt(null) == 4 && cAd.getField("exits").getInt(null) == 4
                && cAd.getField("befores").getInt(null) == 3 && cAd.getField("setPlaced").getInt(null) == 2,
            label + " placeBlock=false balances enter/exit");
        cBi.getField("placeOk").setBoolean(bi, true);

        // E. Exception thrown in onBlockItemSetPlacedBy still runs FINALLY onExitBlockItemPlace.
        cAd.getField("throwInSetPlaced").setBoolean(null, true);
        boolean threw = false;
        try {
            mPlace.invoke(bi, origCtx);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            threw = ite.getCause() instanceof IllegalStateException;
        }
        check(threw && cAd.getField("enters").getInt(null) == 5 && cAd.getField("exits").getInt(null) == 5
                && cStk.getField("count").getInt(stk) == 4,
            label + " exception in setPlacedBy balances enter/exit without consuming stack");
    }

    private static void testRealFurnaceSetItemExecution(byte[] patchedFurnace, String label) throws Exception {
        java.lang.classfile.MethodModel realSetItem = null;
        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(patchedFurnace).methods()) {
            if ("setItem".equals(mm.methodName().stringValue())
                && "(ILnet/minecraft/world/item/ItemStack;)V".equals(mm.methodType().stringValue())) {
                realSetItem = mm;
                break;
            }
        }
        check(realSetItem != null, label + " patched 26.4.1 AbstractFurnaceBlockEntity has setItem");
        final java.lang.classfile.MethodModel setItemModel = realSetItem;

        int pub = ClassFile.ACC_PUBLIC;
        Map<String, byte[]> map = buildContainerMirrorBaseStubs();
        ClassDesc cdCont = ClassDesc.ofInternalName("net/minecraft/world/Container");
        ClassDesc cdBe = ClassDesc.ofInternalName(Mc264Hooks.CLS_BLOCK_ENTITY);
        ClassDesc cdFurn = ClassDesc.ofInternalName(Mc264Hooks.CLS_ABSTRACT_FURNACE_BLOCK_ENTITY);
        ClassDesc cdNnl = ClassDesc.ofInternalName("net/minecraft/core/NonNullList");
        ClassDesc cdStack = ClassDesc.ofInternalName("net/minecraft/world/item/ItemStack");
        ClassDesc cdSrvLvl = ClassDesc.ofInternalName("net/minecraft/server/level/ServerLevel");
        ClassHierarchyResolver resolver = resolverForByteMap(map);
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        byte[] harness = cf.build(cdFurn, cb -> {
            cb.withFlags(pub).withSuperclass(cdBe).withInterfaceSymbols(cdCont);
            cb.withField("items", cdNnl, pub);
            cb.withField("cookingTotalTime", ConstantDescs.CD_int, pub);
            cb.withField("cookingTimer", ConstantDescs.CD_int, pub);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void), pub, c ->
                c.aload(0).invokespecial(cdBe, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void)).return_());
            cb.withMethodBody("getMaxStackSize", MethodTypeDesc.of(ConstantDescs.CD_int, cdStack), pub, c ->
                c.bipush(64).ireturn());
            cb.withMethodBody("getTotalCookTime",
                MethodTypeDesc.of(ConstantDescs.CD_int, cdSrvLvl, cdFurn),
                pub | ClassFile.ACC_STATIC, c -> c.sipush(200).ireturn());
            cb.transformMethod(setItemModel, java.lang.classfile.MethodTransform.ACCEPT_ALL);
        });
        map.put(Mc264Hooks.CLS_ABSTRACT_FURNACE_BLOCK_ENTITY.replace('/', '.'), harness);
        ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
        exerciseFurnaceSetItem(cl, label);
    }

    private static void testContainerMirrorHooksSynthetic() throws Exception {
        int pub = ClassFile.ACC_PUBLIC;
        ClassDesc cdCont = ClassDesc.ofInternalName("net/minecraft/world/Container");
        ClassDesc cdBe = ClassDesc.ofInternalName(Mc264Hooks.CLS_BLOCK_ENTITY);
        ClassDesc cdBase = ClassDesc.ofInternalName(Mc264Hooks.CLS_BASE_CONTAINER_BLOCK_ENTITY);
        ClassDesc cdFurn = ClassDesc.ofInternalName(Mc264Hooks.CLS_ABSTRACT_FURNACE_BLOCK_ENTITY);
        ClassDesc cdHop = ClassDesc.ofInternalName(Mc264Hooks.CLS_HOPPER_BLOCK_ENTITY);
        ClassDesc cdDisp = ClassDesc.ofInternalName(Mc264Hooks.CLS_DISPENSER_BLOCK_ENTITY);
        ClassDesc cdBook = ClassDesc.ofInternalName(Mc264Hooks.CLS_CHISELED_BOOKSHELF_BLOCK_ENTITY);
        ClassDesc cdLbc = ClassDesc.ofInternalName(Mc264Hooks.CLS_LIST_BACKED_CONTAINER);
        ClassDesc cdShelf = ClassDesc.ofInternalName("net/minecraft/world/level/block/entity/ShelfStub");
        ClassDesc cdPot = ClassDesc.ofInternalName(Mc264Hooks.CLS_DECORATED_POT_BLOCK_ENTITY);
        ClassDesc cdJuke = ClassDesc.ofInternalName(Mc264Hooks.CLS_JUKEBOX_BLOCK_ENTITY);
        ClassDesc cdStack = ClassDesc.ofInternalName("net/minecraft/world/item/ItemStack");
        ClassDesc cdNnl = ClassDesc.ofInternalName("net/minecraft/core/NonNullList");
        ClassDesc cdLvl = ClassDesc.ofInternalName("net/minecraft/world/level/Level");
        ClassDesc cdSrvLvl = ClassDesc.ofInternalName("net/minecraft/server/level/ServerLevel");
        MethodTypeDesc mVoid = MethodTypeDesc.of(ConstantDescs.CD_void);
        MethodTypeDesc mSetItem = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int, cdStack);
        MethodTypeDesc mRem1 = MethodTypeDesc.of(cdStack, ConstantDescs.CD_int);
        MethodTypeDesc mRem2 = MethodTypeDesc.of(cdStack, ConstantDescs.CD_int, ConstantDescs.CD_int);
        MethodTypeDesc mSetOne = MethodTypeDesc.of(ConstantDescs.CD_void, cdStack);
        MethodTypeDesc mInsert = MethodTypeDesc.of(cdStack, cdStack);

        for (boolean ded : new boolean[] { true, false }) {
            Map<String, byte[]> map = buildContainerMirrorBaseStubs();
            ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolverForByteMap(map)));

            map.put(Mc264Hooks.CLS_BASE_CONTAINER_BLOCK_ENTITY.replace('/', '.'), cf.build(cdBase, cb -> {
                cb.withFlags(pub).withSuperclass(cdBe).withInterfaceSymbols(cdCont);
                cb.withField("held", cdStack, pub);
                cb.withMethodBody("<init>", mVoid, pub, c -> c.aload(0).invokespecial(cdBe, "<init>", mVoid).return_());
                cb.withMethodBody("removeItemNoUpdate", mRem1, pub, c ->
                    c.aload(0).getfield(cdBase, "held", cdStack).areturn());
                cb.withMethodBody("clearContent", mVoid, pub, c ->
                    c.aload(0).aconst_null().putfield(cdBase, "held", cdStack).return_());
            }));
            // Mirrors 26.4.1 AbstractFurnaceBlockEntity.setItem: calls setChanged() only when
            // slot == 0 && !(non-empty && sameItem) && level instanceof ServerLevel.
            map.put(Mc264Hooks.CLS_ABSTRACT_FURNACE_BLOCK_ENTITY.replace('/', '.'), cf.build(cdFurn, cb -> {
                cb.withFlags(pub).withSuperclass(cdBase);
                cb.withField("items", cdNnl, pub);
                cb.withMethodBody("<init>", mVoid, pub, c -> c.aload(0).invokespecial(cdBase, "<init>", mVoid).return_());
                cb.withMethodBody("setItem", mSetItem, pub, c -> {
                    java.lang.classfile.Label notSame = c.newLabel();
                    java.lang.classfile.Label afterSame = c.newLabel();
                    java.lang.classfile.Label done = c.newLabel();
                    c.aload(0).getfield(cdFurn, "items", cdNnl).iload(1)
                        .invokevirtual(cdNnl, "get", MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_int))
                        .checkcast(cdStack).astore(3);
                    c.aload(2).invokevirtual(cdStack, "isEmpty", MethodTypeDesc.of(ConstantDescs.CD_boolean)).ifne(notSame);
                    c.aload(3).aload(2).invokestatic(cdStack, "isSameItemSameComponents",
                        MethodTypeDesc.of(ConstantDescs.CD_boolean, cdStack, cdStack)).ifeq(notSame);
                    c.iconst_1().goto_(afterSame);
                    c.labelBinding(notSame).iconst_0();
                    c.labelBinding(afterSame).istore(4);
                    c.aload(0).getfield(cdFurn, "items", cdNnl).iload(1).aload(2)
                        .invokevirtual(cdNnl, "set",
                            MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_int, ConstantDescs.CD_Object))
                        .pop();
                    c.iload(1).ifne(done);
                    c.iload(4).ifne(done);
                    c.aload(0).getfield(cdBe, "level", cdLvl).instanceOf(cdSrvLvl).ifeq(done);
                    c.aload(0).invokevirtual(cdFurn, "setChanged", mVoid);
                    c.labelBinding(done).return_();
                });
                cb.withMethodBody("consumeFuel",
                    MethodTypeDesc.ofDescriptor("(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/NonNullList;Lnet/minecraft/world/item/ItemStack;)V"),
                    ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC,
                    c -> c.return_());
            }));
            map.put(Mc264Hooks.CLS_HOPPER_BLOCK_ENTITY.replace('/', '.'), cf.build(cdHop, cb -> {
                cb.withFlags(pub).withSuperclass(cdBase);
                cb.withMethodBody("<init>", mVoid, pub, c -> c.aload(0).invokespecial(cdBase, "<init>", mVoid).return_());
                cb.withMethodBody("setItem", mSetItem, pub, c ->
                    c.aload(0).aload(2).putfield(cdBase, "held", cdStack).return_());
                cb.withMethodBody("removeItem", mRem2, pub, c ->
                    c.aload(0).getfield(cdBase, "held", cdStack).areturn());
            }));
            map.put(Mc264Hooks.CLS_DISPENSER_BLOCK_ENTITY.replace('/', '.'), cf.build(cdDisp, cb -> {
                cb.withFlags(pub).withSuperclass(cdBase);
                cb.withMethodBody("<init>", mVoid, pub, c -> c.aload(0).invokespecial(cdBase, "<init>", mVoid).return_());
                cb.withMethodBody("insertItem", mInsert, pub, c -> c.aload(1).areturn());
            }));
            map.put(Mc264Hooks.CLS_LIST_BACKED_CONTAINER.replace('/', '.'), cf.build(cdLbc, cb -> {
                cb.withFlags(pub | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT).withInterfaceSymbols(cdCont);
                cb.withMethod("peek", MethodTypeDesc.of(cdStack), pub | ClassFile.ACC_ABSTRACT, mb -> {});
                cb.withMethodBody("setItemNoUpdate", mSetItem, pub, c -> c.return_());
                cb.withMethodBody("removeItemNoUpdate", mRem1, pub, c ->
                    c.aload(0).invokeinterface(cdLbc, "peek", MethodTypeDesc.of(cdStack)).areturn());
                cb.withMethodBody("clearContent", mVoid, pub, c -> c.return_());
            }));
            map.put("net.minecraft.world.level.block.entity.ShelfStub", cf.build(cdShelf, cb -> {
                cb.withFlags(pub).withSuperclass(cdBe).withInterfaceSymbols(cdLbc);
                cb.withField("held", cdStack, pub);
                cb.withMethodBody("<init>", mVoid, pub, c -> c.aload(0).invokespecial(cdBe, "<init>", mVoid).return_());
                cb.withMethodBody("peek", MethodTypeDesc.of(cdStack), pub, c ->
                    c.aload(0).getfield(cdShelf, "held", cdStack).areturn());
            }));
            map.put(Mc264Hooks.CLS_CHISELED_BOOKSHELF_BLOCK_ENTITY.replace('/', '.'), cf.build(cdBook, cb -> {
                cb.withFlags(pub).withSuperclass(cdBe).withInterfaceSymbols(cdLbc);
                cb.withField("held", cdStack, pub);
                cb.withMethodBody("<init>", mVoid, pub, c -> c.aload(0).invokespecial(cdBe, "<init>", mVoid).return_());
                cb.withMethodBody("peek", MethodTypeDesc.of(cdStack), pub, c ->
                    c.aload(0).getfield(cdBook, "held", cdStack).areturn());
                cb.withMethodBody("setItem", mSetItem, pub, c ->
                    c.aload(0).aload(2).putfield(cdBook, "held", cdStack).return_());
                cb.withMethodBody("removeItem", mRem2, pub, c ->
                    c.aload(0).getfield(cdBook, "held", cdStack).areturn());
            }));
            map.put(Mc264Hooks.CLS_DECORATED_POT_BLOCK_ENTITY.replace('/', '.'), cf.build(cdPot, cb -> {
                cb.withFlags(pub).withSuperclass(cdBe).withInterfaceSymbols(cdCont);
                cb.withField("held", cdStack, pub);
                cb.withMethodBody("<init>", mVoid, pub, c -> c.aload(0).invokespecial(cdBe, "<init>", mVoid).return_());
                cb.withMethodBody("setTheItem", mSetOne, pub, c ->
                    c.aload(0).aload(1).putfield(cdPot, "held", cdStack).return_());
                cb.withMethodBody("splitTheItem", mRem1, pub, c ->
                    c.aload(0).getfield(cdPot, "held", cdStack).areturn());
            }));
            map.put(Mc264Hooks.CLS_JUKEBOX_BLOCK_ENTITY.replace('/', '.'), cf.build(cdJuke, cb -> {
                cb.withFlags(pub).withSuperclass(cdBe).withInterfaceSymbols(cdCont);
                cb.withField("held", cdStack, pub);
                cb.withMethodBody("<init>", mVoid, pub, c -> c.aload(0).invokespecial(cdBe, "<init>", mVoid).return_());
                cb.withMethodBody("setTheItem", mSetOne, pub, c ->
                    c.aload(0).aload(1).putfield(cdJuke, "held", cdStack).return_());
            }));

            ClassHierarchyResolver resolver = resolverForByteMap(map);
            for (var entry : CONTAINER_MIRROR_HOOKS.entrySet()) {
                String internal = entry.getKey();
                String name = internal.replace('/', '.');
                byte[] raw = map.get(name);
                byte[] patched = Mc264Hooks.patchClass(internal, raw, ded, resolver);
                check(patched != null && patched.length > 0, "patched synthetic " + internal + " ded=" + ded);
                List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
                check(errs.isEmpty(), "verified synthetic " + internal + " ded=" + ded + ": " + errs);
                for (String[] sig : entry.getValue()) {
                    verifyContainerDirtyTail(internal, raw, patched, sig[0], sig[1]);
                }
                map.put(name, patched);
            }

            ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
            exerciseFurnaceSetItem(cl, "synthetic(ded=" + ded + ")");

            Class<?> stackCls = cl.loadClass("net.minecraft.world.item.ItemStack");
            Class<?> adCls = cl.loadClass("com.marrow.mc264.Mc264Adapter");
            var dirtyField = adCls.getField("dirtyCalls");
            var lastField = adCls.getField("lastContainer");
            Object sample = stackCls.getConstructor(int.class, int.class).newInstance(9, 3);
            dirtyField.setInt(null, 0);
            int expected = 0;

            Class<?> baseCls = cl.loadClass(Mc264Hooks.CLS_BASE_CONTAINER_BLOCK_ENTITY.replace('/', '.'));
            Object base = baseCls.getConstructor().newInstance();
            baseCls.getField("held").set(base, sample);
            check(baseCls.getMethod("removeItemNoUpdate", int.class).invoke(base, 0) == sample
                    && dirtyField.getInt(null) == ++expected && lastField.get(null) == base,
                "BaseContainerBlockEntity.removeItemNoUpdate fires hook and preserves return value");
            baseCls.getMethod("clearContent").invoke(base);
            check(dirtyField.getInt(null) == ++expected && lastField.get(null) == base
                    && baseCls.getField("setChangedCalls").getInt(base) == 0,
                "BaseContainerBlockEntity.clearContent fires hook without vanilla setChanged");

            Class<?> hopCls = cl.loadClass(Mc264Hooks.CLS_HOPPER_BLOCK_ENTITY.replace('/', '.'));
            Object hop = hopCls.getConstructor().newInstance();
            hopCls.getMethod("setItem", int.class, stackCls).invoke(hop, 0, sample);
            check(dirtyField.getInt(null) == ++expected && lastField.get(null) == hop,
                "HopperBlockEntity.setItem fires hook");
            check(hopCls.getMethod("removeItem", int.class, int.class).invoke(hop, 0, 1) == sample
                    && dirtyField.getInt(null) == ++expected && lastField.get(null) == hop
                    && hopCls.getField("setChangedCalls").getInt(hop) == 0,
                "HopperBlockEntity.removeItem fires hook and preserves return value");

            Class<?> dispCls = cl.loadClass(Mc264Hooks.CLS_DISPENSER_BLOCK_ENTITY.replace('/', '.'));
            Object disp = dispCls.getConstructor().newInstance();
            check(dispCls.getMethod("insertItem", stackCls).invoke(disp, sample) == sample
                    && dirtyField.getInt(null) == ++expected && lastField.get(null) == disp
                    && dispCls.getField("setChangedCalls").getInt(disp) == 0,
                "DispenserBlockEntity.insertItem fires hook and preserves return value");

            Class<?> bookCls = cl.loadClass(Mc264Hooks.CLS_CHISELED_BOOKSHELF_BLOCK_ENTITY.replace('/', '.'));
            Object book = bookCls.getConstructor().newInstance();
            bookCls.getMethod("setItem", int.class, stackCls).invoke(book, 2, sample);
            check(dirtyField.getInt(null) == ++expected && lastField.get(null) == book,
                "ChiseledBookShelfBlockEntity.setItem fires hook");
            check(bookCls.getMethod("removeItem", int.class, int.class).invoke(book, 2, 1) == sample
                    && dirtyField.getInt(null) == ++expected && lastField.get(null) == book
                    && bookCls.getField("setChangedCalls").getInt(book) == 0,
                "ChiseledBookShelfBlockEntity.removeItem fires hook and preserves return value");

            Class<?> shelfCls = cl.loadClass("net.minecraft.world.level.block.entity.ShelfStub");
            Object shelf = shelfCls.getConstructor().newInstance();
            shelfCls.getField("held").set(shelf, sample);
            shelfCls.getMethod("setItemNoUpdate", int.class, stackCls).invoke(shelf, 0, sample);
            check(dirtyField.getInt(null) == ++expected && lastField.get(null) == shelf,
                "ListBackedContainer.setItemNoUpdate fires hook");
            check(shelfCls.getMethod("removeItemNoUpdate", int.class).invoke(shelf, 0) == sample
                    && dirtyField.getInt(null) == ++expected && lastField.get(null) == shelf,
                "ListBackedContainer.removeItemNoUpdate fires hook and preserves return value");
            shelfCls.getMethod("clearContent").invoke(shelf);
            check(dirtyField.getInt(null) == ++expected && lastField.get(null) == shelf
                    && shelfCls.getField("setChangedCalls").getInt(shelf) == 0,
                "ListBackedContainer.clearContent fires hook without vanilla setChanged");

            Class<?> potCls = cl.loadClass(Mc264Hooks.CLS_DECORATED_POT_BLOCK_ENTITY.replace('/', '.'));
            Object pot = potCls.getConstructor().newInstance();
            potCls.getMethod("setTheItem", stackCls).invoke(pot, sample);
            check(dirtyField.getInt(null) == ++expected && lastField.get(null) == pot,
                "DecoratedPotBlockEntity.setTheItem fires hook");
            check(potCls.getMethod("splitTheItem", int.class).invoke(pot, 1) == sample
                    && dirtyField.getInt(null) == ++expected && lastField.get(null) == pot
                    && potCls.getField("setChangedCalls").getInt(pot) == 0,
                "DecoratedPotBlockEntity.splitTheItem fires hook and preserves return value");

            Class<?> jukeCls = cl.loadClass(Mc264Hooks.CLS_JUKEBOX_BLOCK_ENTITY.replace('/', '.'));
            Object juke = jukeCls.getConstructor().newInstance();
            jukeCls.getMethod("setTheItem", stackCls).invoke(juke, sample);
            check(dirtyField.getInt(null) == ++expected && lastField.get(null) == juke
                    && jukeCls.getField("setChangedCalls").getInt(juke) == 0,
                "JukeboxBlockEntity.setTheItem fires hook without vanilla setChanged");
        }
    }

    private static int countExceptionCatches(byte[] classBytes, String methodName, String methodDesc) {
        var cm = java.lang.classfile.ClassFile.of().parse(classBytes);
        for (var mm : cm.methods()) {
            if (methodName.equals(mm.methodName().stringValue())
                && methodDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                return mm.code().get().exceptionHandlers().size();
            }
        }
        return -1;
    }

    private static boolean lastExceptionCatchIsCatchAll(byte[] classBytes, String methodName, String methodDesc) {
        var cm = java.lang.classfile.ClassFile.of().parse(classBytes);
        for (var mm : cm.methods()) {
            if (methodName.equals(mm.methodName().stringValue())
                && methodDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                var handlers = mm.code().get().exceptionHandlers();
                return !handlers.isEmpty() && handlers.getLast().catchType().isEmpty();
            }
        }
        return false;
    }

    private static void testTerrainMaterialClassifierClass(Path clsPath) throws Exception {
        check(Files.isRegularFile(clsPath), "compiled TerrainMaterialClassifier.class exists: " + clsPath);
        var cm = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(clsPath));
        Set<String> pubStatic = new java.util.HashSet<>();
        for (var mm : cm.methods()) {
            int f = mm.flags().flagsMask();
            if ((f & java.lang.classfile.ClassFile.ACC_PUBLIC) != 0
                && (f & java.lang.classfile.ClassFile.ACC_STATIC) != 0) {
                pubStatic.add(mm.methodName().stringValue() + mm.methodType().stringValue());
            }
        }
        for (String req : List.of(
            "beginBlock(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                + "Lnet/minecraft/core/BlockPos;"
                + "Lnet/minecraft/world/level/block/state/BlockState;)I",
            "beginRigid()I",
            "endBlock(I)V",
            "stampFace(JLnet/minecraft/client/resources/model/geometry/BakedQuad;)V"
        )) {
            check(pubStatic.contains(req), "TerrainMaterialClassifier exports public static " + req);
        }
        for (var entry : cm.constantPool()) {
            if (entry instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                String name = ce.asInternalName();
                check(!name.startsWith("java/lang/reflect/"),
                    "TerrainMaterialClassifier must not use reflection: " + name);
            }
        }
    }

    private static void testTerrainStrandSubdividerClass(Path clsPath) throws Exception {
        check(Files.isRegularFile(clsPath), "compiled TerrainStrandSubdivider.class exists: " + clsPath);
        var cm = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(clsPath));
        Set<String> pubStatic = new java.util.HashSet<>();
        for (var mm : cm.methods()) {
            int f = mm.flags().flagsMask();
            if ((f & java.lang.classfile.ClassFile.ACC_PUBLIC) != 0
                && (f & java.lang.classfile.ClassFile.ACC_STATIC) != 0) {
                pubStatic.add(mm.methodName().stringValue() + mm.methodType().stringValue());
            }
        }
        for (String req : List.of(
            "tryAddSubdivided(Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;FFF"
                + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                + "Lcom/mojang/blaze3d/vertex/QuadInstance;)Z",
            "stampAux(J)V",
            "clearCache()V",
            "reset()V",
            "applyResourcePacket(Ljava/nio/ByteBuffer;Lnet/minecraft/client/Minecraft;)Z"
        )) {
            check(pubStatic.contains(req), "TerrainStrandSubdivider exports public static " + req);
        }
        for (var entry : cm.constantPool()) {
            if (entry instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                String name = ce.asInternalName();
                check(!name.startsWith("java/lang/reflect/"),
                    "TerrainStrandSubdivider must not use reflection: " + name);
            }
        }
    }

    /**
     * Executes {@link Mc264Hooks}-patched synthetic {@code ModelBlockRenderer} and
     * {@code SectionBufferBuilder} bytecode (no Minecraft jar required) to verify thread-local
     * scope cleanup on normal return, early return, exception (after inner {@code finally}),
     * re-entrant nesting, {@code stampFace} pointer/quad forwarding, and {@code addFluidQuad}
     * rigid scoping (including on exception).
     */
    private static void testTerrainMaterialHooksSynthetic() throws Exception {
        var cf = java.lang.classfile.ClassFile.of();
        int pub = java.lang.classfile.ClassFile.ACC_PUBLIC;
        int pubStatic = pub | java.lang.classfile.ClassFile.ACC_STATIC;
        var cdObj = java.lang.constant.ConstantDescs.CD_Object;
        var mtdVoid = java.lang.constant.ConstantDescs.MTD_void;
        var cdOut = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/client/renderer/block/BlockQuadOutput");
        var cdGetter = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/client/renderer/block/BlockAndTintGetter");
        var cdPos = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/core/BlockPos");
        var cdState = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/level/block/state/BlockState");
        var cdModel = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/client/renderer/block/dispatch/BlockStateModel");
        var cdQuad = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/client/resources/model/geometry/BakedQuad");
        var cdQi = java.lang.constant.ClassDesc.ofInternalName("com/mojang/blaze3d/vertex/QuadInstance");
        var cdBuf = java.lang.constant.ClassDesc.ofInternalName("com/mojang/blaze3d/vertex/ByteBufferBuilder");
        var cdMat = java.lang.constant.ClassDesc.ofInternalName(Mc264Hooks.TERRAIN_MATERIAL);
        var cdSub = java.lang.constant.ClassDesc.ofInternalName(Mc264Hooks.TERRAIN_SUBDIV);
        var cdMbr = java.lang.constant.ClassDesc.ofInternalName(Mc264Hooks.CLS_MODEL_BLOCK_RENDERER);
        var cdSbb = java.lang.constant.ClassDesc.ofInternalName(Mc264Hooks.CLS_SECTION_BUFFER_BUILDER);
        var cdIse = java.lang.constant.ClassDesc.ofInternalName("java/lang/IllegalStateException");

        Map<String, byte[]> map = new java.util.HashMap<>();
        for (var cd : List.of(cdOut, cdGetter, cdPos, cdState, cdModel, cdQuad, cdQi)) {
            String bin = cd.packageName() + "." + cd.displayName();
            map.put(bin, cf.build(cd, cb -> {
                cb.withFlags(pub);
                cb.withMethodBody("<init>", mtdVoid, pub, code -> {
                    code.aload(0);
                    code.invokespecial(cdObj, "<init>", mtdVoid);
                    code.return_();
                });
            }));
        }

        // ByteBufferBuilder stub: reserve(int) returns nextPtr and advances by size (or throws if fail).
        map.put("com.mojang.blaze3d.vertex.ByteBufferBuilder", cf.build(cdBuf, cb -> {
            cb.withFlags(pub);
            cb.withField("nextPtr", java.lang.constant.ConstantDescs.CD_long, pub);
            cb.withField("fail", java.lang.constant.ConstantDescs.CD_boolean, pub);
            cb.withMethodBody("<init>", mtdVoid, pub, code -> {
                code.aload(0);
                code.invokespecial(cdObj, "<init>", mtdVoid);
                code.return_();
            });
            cb.withMethodBody("reserve", java.lang.constant.MethodTypeDesc.ofDescriptor("(I)J"), pub, code -> {
                var ok = code.newLabel();
                code.aload(0);
                code.getfield(cdBuf, "fail", java.lang.constant.ConstantDescs.CD_boolean);
                code.ifeq(ok);
                code.new_(cdIse);
                code.dup();
                code.invokespecial(cdIse, "<init>", mtdVoid);
                code.athrow();
                code.labelBinding(ok);
                code.aload(0);
                code.getfield(cdBuf, "nextPtr", java.lang.constant.ConstantDescs.CD_long);
                code.dup2();
                code.iload(1);
                code.i2l();
                code.ladd();
                code.aload(0);
                code.dup_x2();
                code.pop();
                code.putfield(cdBuf, "nextPtr", java.lang.constant.ConstantDescs.CD_long);
                code.lreturn();
            });
        }));

        // TerrainMaterialClassifier stub tracking active tag and last stampFace arguments.
        var beginDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                + "Lnet/minecraft/core/BlockPos;"
                + "Lnet/minecraft/world/level/block/state/BlockState;)I");
        var stampDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(JLnet/minecraft/client/resources/model/geometry/BakedQuad;)V");
        map.put("com.marrow.mc264.TerrainMaterialClassifier", cf.build(cdMat, cb -> {
            cb.withFlags(pub);
            cb.withField("active", java.lang.constant.ConstantDescs.CD_int, pubStatic);
            cb.withField("nextTag", java.lang.constant.ConstantDescs.CD_int, pubStatic);
            cb.withField("beginCalls", java.lang.constant.ConstantDescs.CD_int, pubStatic);
            cb.withField("endCalls", java.lang.constant.ConstantDescs.CD_int, pubStatic);
            cb.withField("lastGetter", cdObj, pubStatic);
            cb.withField("lastPos", cdObj, pubStatic);
            cb.withField("lastState", cdObj, pubStatic);
            cb.withField("lastPtr", java.lang.constant.ConstantDescs.CD_long, pubStatic);
            cb.withField("lastQuad", cdObj, pubStatic);
            cb.withField("lastStampedTag", java.lang.constant.ConstantDescs.CD_int, pubStatic);
            cb.withMethodBody("beginBlock", beginDesc, pubStatic, code -> {
                code.aload(0);
                code.putstatic(cdMat, "lastGetter", cdObj);
                code.aload(1);
                code.putstatic(cdMat, "lastPos", cdObj);
                code.aload(2);
                code.putstatic(cdMat, "lastState", cdObj);
                code.getstatic(cdMat, "beginCalls", java.lang.constant.ConstantDescs.CD_int);
                code.iconst_1();
                code.iadd();
                code.putstatic(cdMat, "beginCalls", java.lang.constant.ConstantDescs.CD_int);
                code.getstatic(cdMat, "active", java.lang.constant.ConstantDescs.CD_int);
                code.getstatic(cdMat, "nextTag", java.lang.constant.ConstantDescs.CD_int);
                code.dup();
                code.iconst_1();
                code.iadd();
                code.putstatic(cdMat, "nextTag", java.lang.constant.ConstantDescs.CD_int);
                code.putstatic(cdMat, "active", java.lang.constant.ConstantDescs.CD_int);
                code.ireturn();
            });
            cb.withMethodBody("beginRigid", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"), pubStatic, code -> {
                code.getstatic(cdMat, "active", java.lang.constant.ConstantDescs.CD_int);
                code.ldc(Integer.MIN_VALUE);
                code.putstatic(cdMat, "active", java.lang.constant.ConstantDescs.CD_int);
                code.ireturn();
            });
            cb.withMethodBody("endBlock", java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V"), pubStatic, code -> {
                code.iload(0);
                code.putstatic(cdMat, "active", java.lang.constant.ConstantDescs.CD_int);
                code.getstatic(cdMat, "endCalls", java.lang.constant.ConstantDescs.CD_int);
                code.iconst_1();
                code.iadd();
                code.putstatic(cdMat, "endCalls", java.lang.constant.ConstantDescs.CD_int);
                code.return_();
            });
            cb.withMethodBody("stampFace", stampDesc, pubStatic, code -> {
                code.lload(0);
                code.putstatic(cdMat, "lastPtr", java.lang.constant.ConstantDescs.CD_long);
                code.aload(2);
                code.putstatic(cdMat, "lastQuad", cdObj);
                code.getstatic(cdMat, "active", java.lang.constant.ConstantDescs.CD_int);
                code.putstatic(cdMat, "lastStampedTag", java.lang.constant.ConstantDescs.CD_int);
                code.return_();
            });
        }));

        // ModelBlockRenderer stub: seed 0=normal, 1=early return, 2=throw (with inner finally), 3=re-entrant.
        String tessDesc = "(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
            + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
            + "Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V";
        var mtdTess = java.lang.constant.MethodTypeDesc.ofDescriptor(tessDesc);
        byte[] rawMbr = cf.build(cdMbr, cb -> {
            cb.withFlags(pub);
            cb.withField("seenActive", java.lang.constant.ConstantDescs.CD_int, pub);
            cb.withField("seenAfterNested", java.lang.constant.ConstantDescs.CD_int, pub);
            cb.withField("innerFinallyCalls", java.lang.constant.ConstantDescs.CD_int, pub);
            cb.withField("activeInInnerFinally", java.lang.constant.ConstantDescs.CD_int, pub);
            cb.withMethodBody("<init>", mtdVoid, pub, code -> {
                code.aload(0);
                code.invokespecial(cdObj, "<init>", mtdVoid);
                code.return_();
            });
            cb.withMethodBody("tesselateBlock", mtdTess, pub, code -> {
                var notEarly = code.newLabel();
                var notThrow = code.newLabel();
                var notNested = code.newLabel();
                code.lload(9);
                code.lconst_1();
                code.lcmp();
                code.ifne(notEarly);
                code.return_();
                code.labelBinding(notEarly);

                var tryS = code.newBoundLabel();
                code.aload(0);
                code.getstatic(cdMat, "active", java.lang.constant.ConstantDescs.CD_int);
                code.putfield(cdMbr, "seenActive", java.lang.constant.ConstantDescs.CD_int);
                code.lload(9);
                code.ldc(2L);
                code.lcmp();
                code.ifne(notThrow);
                code.new_(cdIse);
                code.dup();
                code.invokespecial(cdIse, "<init>", mtdVoid);
                code.athrow();
                code.labelBinding(notThrow);
                code.lload(9);
                code.ldc(3L);
                code.lcmp();
                code.ifne(notNested);
                code.aload(0);
                code.aload(1);
                code.fload(2);
                code.fload(3);
                code.fload(4);
                code.aload(5);
                code.aload(6);
                code.aload(7);
                code.aload(8);
                code.lconst_0();
                code.invokevirtual(cdMbr, "tesselateBlock", mtdTess);
                code.aload(0);
                code.getstatic(cdMat, "active", java.lang.constant.ConstantDescs.CD_int);
                code.putfield(cdMbr, "seenAfterNested", java.lang.constant.ConstantDescs.CD_int);
                code.labelBinding(notNested);
                var tryE = code.newBoundLabel();
                code.return_();

                var h = code.newBoundLabel();
                code.astore(11);
                code.aload(0);
                code.dup();
                code.getfield(cdMbr, "innerFinallyCalls", java.lang.constant.ConstantDescs.CD_int);
                code.iconst_1();
                code.iadd();
                code.putfield(cdMbr, "innerFinallyCalls", java.lang.constant.ConstantDescs.CD_int);
                code.aload(0);
                code.getstatic(cdMat, "active", java.lang.constant.ConstantDescs.CD_int);
                code.putfield(cdMbr, "activeInInnerFinally", java.lang.constant.ConstantDescs.CD_int);
                code.aload(11);
                code.athrow();
                code.exceptionCatchAll(tryS, tryE, h);
            });
        });

        // TerrainStrandSubdivider stub tracking tryAddSubdivided veto/args and stampAux calls.
        var trySubDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;FFF"
                + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                + "Lcom/mojang/blaze3d/vertex/QuadInstance;)Z");
        map.put("com.marrow.mc264.TerrainStrandSubdivider", cf.build(cdSub, cb -> {
            cb.withFlags(pub);
            cb.withField("veto", java.lang.constant.ConstantDescs.CD_boolean, pubStatic);
            cb.withField("tryCalls", java.lang.constant.ConstantDescs.CD_int, pubStatic);
            cb.withField("lastBuilder", cdObj, pubStatic);
            cb.withField("lastQuad", cdObj, pubStatic);
            cb.withField("lastInstance", cdObj, pubStatic);
            cb.withField("lastX", java.lang.constant.ConstantDescs.CD_float, pubStatic);
            cb.withField("lastAuxPtr", java.lang.constant.ConstantDescs.CD_long, pubStatic);
            cb.withField("auxCalls", java.lang.constant.ConstantDescs.CD_int, pubStatic);
            cb.withField("matPtrAtAux", java.lang.constant.ConstantDescs.CD_long, pubStatic);
            cb.withMethodBody("tryAddSubdivided", trySubDesc, pubStatic, code -> {
                code.getstatic(cdSub, "tryCalls", java.lang.constant.ConstantDescs.CD_int);
                code.iconst_1();
                code.iadd();
                code.putstatic(cdSub, "tryCalls", java.lang.constant.ConstantDescs.CD_int);
                code.aload(0);
                code.putstatic(cdSub, "lastBuilder", cdObj);
                code.fload(1);
                code.putstatic(cdSub, "lastX", java.lang.constant.ConstantDescs.CD_float);
                code.aload(4);
                code.putstatic(cdSub, "lastQuad", cdObj);
                code.aload(5);
                code.putstatic(cdSub, "lastInstance", cdObj);
                code.getstatic(cdSub, "veto", java.lang.constant.ConstantDescs.CD_boolean);
                code.ireturn();
            });
            cb.withMethodBody("stampAux", java.lang.constant.MethodTypeDesc.ofDescriptor("(J)V"), pubStatic, code -> {
                code.lload(0);
                code.putstatic(cdSub, "lastAuxPtr", java.lang.constant.ConstantDescs.CD_long);
                code.getstatic(cdMat, "lastPtr", java.lang.constant.ConstantDescs.CD_long);
                code.putstatic(cdSub, "matPtrAtAux", java.lang.constant.ConstantDescs.CD_long);
                code.getstatic(cdSub, "auxCalls", java.lang.constant.ConstantDescs.CD_int);
                code.iconst_1();
                code.iadd();
                code.putstatic(cdSub, "auxCalls", java.lang.constant.ConstantDescs.CD_int);
                code.return_();
            });
        }));

        // SectionBufferBuilder stub with public addQuad, private addQuad(BakedQuad,FFFIIJ)V, and public addFluidQuad.
        String pubAddQuadDesc = "(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;"
            + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V";
        var mtdPubAddQuad = java.lang.constant.MethodTypeDesc.ofDescriptor(pubAddQuadDesc);
        String addQuadDesc = "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;FFFIIJ)V";
        String addFluidDesc = "(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;III)V";
        var mtdAddQuad = java.lang.constant.MethodTypeDesc.ofDescriptor(addQuadDesc);
        var mtdAddFluid = java.lang.constant.MethodTypeDesc.ofDescriptor(addFluidDesc);
        byte[] rawSbb = cf.build(cdSbb, cb -> {
            cb.withFlags(pub);
            cb.withField("buffer", cdBuf, pub);
            cb.withField("storedPtr", java.lang.constant.ConstantDescs.CD_long, pub);
            cb.withMethodBody("<init>", mtdVoid, pub, code -> {
                code.aload(0);
                code.invokespecial(cdObj, "<init>", mtdVoid);
                code.return_();
            });
            cb.withMethodBody("addQuad", mtdAddQuad, java.lang.classfile.ClassFile.ACC_PRIVATE, code -> {
                code.aload(0);
                code.getfield(cdSbb, "buffer", cdBuf);
                code.bipush(32);
                code.invokevirtual(cdBuf, "reserve", java.lang.constant.MethodTypeDesc.ofDescriptor("(I)J"));
                code.lstore(9);
                code.aload(0);
                code.lload(9);
                code.putfield(cdSbb, "storedPtr", java.lang.constant.ConstantDescs.CD_long);
                code.return_();
            });
            cb.withMethodBody("addQuad", mtdPubAddQuad, pub, code -> {
                code.aload(0);
                code.aload(4);
                code.fload(1);
                code.fload(2);
                code.fload(3);
                code.iconst_0();
                code.iconst_0();
                code.lconst_0();
                code.invokevirtual(cdSbb, "addQuad", mtdAddQuad);
                code.return_();
            });
            cb.withMethodBody("emitBlockQuad",
                java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/client/resources/model/geometry/BakedQuad;)V"),
                pub, code -> {
                    code.aload(0);
                    code.aload(1);
                    code.fconst_0();
                    code.fconst_0();
                    code.fconst_0();
                    code.iconst_0();
                    code.iconst_0();
                    code.lconst_0();
                    code.invokevirtual(cdSbb, "addQuad", mtdAddQuad);
                    code.return_();
                });
            cb.withMethodBody("addFluidQuad", mtdAddFluid, pub, code -> {
                code.aload(0);
                code.aload(4);
                code.fload(1);
                code.fload(2);
                code.fload(3);
                code.iload(5);
                code.iload(6);
                code.iload(7);
                code.i2l();
                code.invokevirtual(cdSbb, "addQuad", mtdAddQuad);
                code.return_();
            });
        });

        var resolver = ClassFileHooker.offlineResolver(null);
        byte[] patchedMbr = Mc264Hooks.patchClass(Mc264Hooks.CLS_MODEL_BLOCK_RENDERER, rawMbr, false, resolver);
        byte[] patchedSbb = Mc264Hooks.patchClass(Mc264Hooks.CLS_SECTION_BUFFER_BUILDER, rawSbb, false, resolver);
        check(patchedMbr != null && ClassFileHooker.verify(patchedMbr, resolver).isEmpty(),
            "synthetic ModelBlockRenderer patches and verifies cleanly");
        check(patchedSbb != null && ClassFileHooker.verify(patchedSbb, resolver).isEmpty(),
            "synthetic SectionBufferBuilder patches and verifies cleanly");
        check(Mc264Hooks.patchClass(Mc264Hooks.CLS_MODEL_BLOCK_RENDERER, rawMbr, true, resolver) == null,
            "synthetic ModelBlockRenderer skipped on dedicated server");
        check(Mc264Hooks.patchClass(Mc264Hooks.CLS_SECTION_BUFFER_BUILDER, rawSbb, true, resolver) == null,
            "synthetic SectionBufferBuilder skipped on dedicated server");

        map.put(Mc264Hooks.CLS_MODEL_BLOCK_RENDERER.replace('/', '.'), patchedMbr);
        map.put(Mc264Hooks.CLS_SECTION_BUFFER_BUILDER.replace('/', '.'), patchedSbb);

        ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());
        Class<?> matCls = cl.loadClass("com.marrow.mc264.TerrainMaterialClassifier");
        Class<?> mbrCls = cl.loadClass(Mc264Hooks.CLS_MODEL_BLOCK_RENDERER.replace('/', '.'));
        Class<?> sbbCls = cl.loadClass(Mc264Hooks.CLS_SECTION_BUFFER_BUILDER.replace('/', '.'));
        Class<?> bufCls = cl.loadClass("com.mojang.blaze3d.vertex.ByteBufferBuilder");
        Class<?> outCls = cl.loadClass("net.minecraft.client.renderer.block.BlockQuadOutput");
        Class<?> getterCls = cl.loadClass("net.minecraft.client.renderer.block.BlockAndTintGetter");
        Class<?> posCls = cl.loadClass("net.minecraft.core.BlockPos");
        Class<?> stateCls = cl.loadClass("net.minecraft.world.level.block.state.BlockState");
        Class<?> modelCls = cl.loadClass("net.minecraft.client.renderer.block.dispatch.BlockStateModel");
        Class<?> quadCls = cl.loadClass("net.minecraft.client.resources.model.geometry.BakedQuad");

        Object getter = getterCls.getConstructor().newInstance();
        Object pos = posCls.getConstructor().newInstance();
        Object state = stateCls.getConstructor().newInstance();
        Object mbr = mbrCls.getConstructor().newInstance();
        var tess = mbrCls.getMethod("tesselateBlock",
            outCls, float.class, float.class, float.class, getterCls, posCls, stateCls, modelCls, long.class);

        matCls.getField("active").setInt(null, Integer.MIN_VALUE);
        matCls.getField("nextTag").setInt(null, 100);

        // Normal return.
        tess.invoke(mbr, null, 0f, 0f, 0f, getter, pos, state, null, 0L);
        check(matCls.getField("lastGetter").get(null) == getter
                && matCls.getField("lastPos").get(null) == pos
                && matCls.getField("lastState").get(null) == state,
            "tesselateBlock passes (getter, pos, state) to beginBlock");
        check(mbrCls.getField("seenActive").getInt(mbr) == 100
                && matCls.getField("active").getInt(null) == Integer.MIN_VALUE,
            "tesselateBlock normal return restores previous tag");

        // Early return.
        tess.invoke(mbr, null, 0f, 0f, 0f, getter, pos, state, null, 1L);
        check(matCls.getField("active").getInt(null) == Integer.MIN_VALUE
                && matCls.getField("beginCalls").getInt(null) == 2
                && matCls.getField("endCalls").getInt(null) == 2,
            "tesselateBlock early return calls endBlock");

        // Exception path: inner finally runs BEFORE outer endBlock, then outer restores and rethrows.
        boolean caught = false;
        try {
            tess.invoke(mbr, null, 0f, 0f, 0f, getter, pos, state, null, 2L);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            caught = ite.getCause() instanceof IllegalStateException;
        }
        check(caught, "tesselateBlock rethrows original IllegalStateException");
        check(mbrCls.getField("innerFinallyCalls").getInt(mbr) == 1
                && mbrCls.getField("activeInInnerFinally").getInt(mbr) == 102
                && matCls.getField("active").getInt(null) == Integer.MIN_VALUE
                && matCls.getField("endCalls").getInt(null) == 3,
            "tesselateBlock runs inner finally before outer endBlock and clears tag on exception");

        // Re-entrant call restores outer tag (103) after inner (104), then restores TAG_RIGID.
        tess.invoke(mbr, null, 0f, 0f, 0f, getter, pos, state, null, 3L);
        check(mbrCls.getField("seenActive").getInt(mbr) == 104
                && mbrCls.getField("seenAfterNested").getInt(mbr) == 103
                && matCls.getField("active").getInt(null) == Integer.MIN_VALUE,
            "re-entrant tesselateBlock preserves and restores outer tag");

        // SectionBufferBuilder.addQuad + addFluidQuad.
        Object buf = bufCls.getConstructor().newInstance();
        bufCls.getField("nextPtr").setLong(buf, 0x1000L);
        Object sbb = sbbCls.getConstructor().newInstance();
        sbbCls.getField("buffer").set(sbb, buf);
        Object q1 = quadCls.getConstructor().newInstance();
        Object q2 = quadCls.getConstructor().newInstance();

        matCls.getField("active").setInt(null, 0x8000_0007);
        sbbCls.getMethod("emitBlockQuad", quadCls).invoke(sbb, q1);
        check(matCls.getField("lastPtr").getLong(null) == 0x1000L
                && sbbCls.getField("storedPtr").getLong(sbb) == 0x1000L
                && matCls.getField("lastQuad").get(null) == q1
                && matCls.getField("lastStampedTag").getInt(null) == 0x8000_0007,
            "addQuad passes exact reserved facePtr and quad to stampFace without disturbing facePtr");

        var addFluid = sbbCls.getMethod("addFluidQuad",
            float.class, float.class, float.class, quadCls, int.class, int.class, int.class);
        addFluid.invoke(sbb, 0f, 0f, 0f, q2, 0, 0, 0);
        check(matCls.getField("lastPtr").getLong(null) == 0x1020L
                && matCls.getField("lastQuad").get(null) == q2
                && matCls.getField("lastStampedTag").getInt(null) == Integer.MIN_VALUE
                && matCls.getField("active").getInt(null) == 0x8000_0007,
            "addFluidQuad stamps TAG_RIGID and restores outer active tag");

        bufCls.getField("fail").setBoolean(buf, true);
        boolean fluidCaught = false;
        try {
            addFluid.invoke(sbb, 0f, 0f, 0f, q2, 0, 0, 0);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            fluidCaught = ite.getCause() instanceof IllegalStateException;
        }
        check(fluidCaught && matCls.getField("active").getInt(null) == 0x8000_0007,
            "addFluidQuad restores outer active tag when reserve throws");

        // Verify stampAux runs immediately after stampFace with exact facePtr, and public addQuad
        // forwards arguments to tryAddSubdivided and returns early when vetoed.
        Class<?> subCls = cl.loadClass("com.marrow.mc264.TerrainStrandSubdivider");
        Class<?> qiCls = cl.loadClass("com.mojang.blaze3d.vertex.QuadInstance");
        check(subCls.getField("auxCalls").getInt(null) == 2
                && subCls.getField("lastAuxPtr").getLong(null) == 0x1020L
                && subCls.getField("matPtrAtAux").getLong(null) == 0x1020L,
            "stampAux runs after stampFace on both block and fluid quads with exact facePtr");
        bufCls.getField("fail").setBoolean(buf, false);
        Object qi = qiCls.getConstructor().newInstance();
        var pubAdd = sbbCls.getMethod("addQuad", float.class, float.class, float.class, quadCls, qiCls);
        subCls.getField("veto").setBoolean(null, false);
        pubAdd.invoke(sbb, 3.5f, 1.0f, 2.0f, q1, qi);
        check(subCls.getField("tryCalls").getInt(null) == 1
                && subCls.getField("lastBuilder").get(null) == sbb
                && subCls.getField("lastX").getFloat(null) == 3.5f
                && subCls.getField("lastQuad").get(null) == q1
                && subCls.getField("lastInstance").get(null) == qi
                && subCls.getField("lastAuxPtr").getLong(null) == 0x1040L
                && subCls.getField("auxCalls").getInt(null) == 3,
            "public addQuad passes through to private addQuad when tryAddSubdivided returns false");
        subCls.getField("veto").setBoolean(null, true);
        pubAdd.invoke(sbb, 7.0f, 1.0f, 2.0f, q2, qi);
        check(subCls.getField("tryCalls").getInt(null) == 2
                && subCls.getField("lastQuad").get(null) == q2
                && subCls.getField("auxCalls").getInt(null) == 3
                && bufCls.getField("nextPtr").getLong(buf) == 0x1060L,
            "public addQuad returns early without reserving when tryAddSubdivided returns true");
    }

    private static void assertPalettedMatchesRef(
        ChunkIngestBridge.SectionEncoder enc,
        OffHeapRegion refRing,
        OffHeapRegion gotRing,
        int[] srcPalette,
        int srcPalLen,
        int[] srcIndices4096,
        int srcBits,
        boolean dirtyPadding,
        int dim,
        int sx,
        int sy,
        int sz,
        int gen,
        boolean playerEdit,
        int skyFill,
        int blockFill,
        byte[] sky,
        byte[] blk,
        int[] biomes,
        int extraFlags,
        String label
    ) {
        int epl = 64 / srcBits;
        int longCount = ChunkIngestBridge.requiredLongCount(srcBits);
        long[] raw = new long[longCount];
        int[] refStates = new int[ChunkIngestBridge.SECTION_VOLUME];
        long mask = (1L << srcBits) - 1L;
        for (int i = 0; i < ChunkIngestBridge.SECTION_VOLUME; i++) {
            int sp = srcIndices4096[i];
            refStates[i] = srcPalette[sp];
            int wi = i / epl;
            int shift = (i - wi * epl) * srcBits;
            raw[wi] |= (sp & mask) << shift;
        }
        if (dirtyPadding) {
            int validBits = epl * srcBits;
            if (validBits < 64) {
                long junk = ~((1L << validBits) - 1L);
                for (int wi = 0; wi < longCount; wi++) {
                    raw[wi] |= junk;
                }
            }
            int fullWords = ChunkIngestBridge.SECTION_VOLUME / epl;
            int tailLanes = ChunkIngestBridge.SECTION_VOLUME - fullWords * epl;
            if (tailLanes > 0) {
                raw[fullWords] |= ~((1L << (tailLanes * srcBits)) - 1L);
            }
        }
        ChunkIngestBridge.initRing(refRing, refRing.byteSize() - ChunkIngestBridge.RING_HEADER_BYTES);
        ChunkIngestBridge.initRing(gotRing, gotRing.byteSize() - ChunkIngestBridge.RING_HEADER_BYTES);
        // Poison payload region so missing zero-padding cannot sneak past comparison.
        refRing.putLong(ChunkIngestBridge.RING_HEADER_BYTES + 32L, 0xA5A5_A5A5_A5A5_A5A5L);
        gotRing.putLong(ChunkIngestBridge.RING_HEADER_BYTES + 32L, 0x5A5A_5A5A_5A5A_5A5AL);

        check(enc.encodeAndWriteIfFits(
                refRing, dim, sx, sy, sz, gen, playerEdit, refStates,
                skyFill, blockFill, sky, blk, biomes, extraFlags),
            "i992 ref encode: " + label);
        int res = enc.encodePalettedAndWriteIfFits(
            gotRing, dim, sx, sy, sz, gen, playerEdit,
            srcPalette, srcPalLen, raw, srcBits,
            skyFill, blockFill, sky, blk, biomes, extraFlags);
        check(res == ChunkIngestBridge.SectionEncoder.ENCODE_WRITTEN,
            "i992 paletted encode written (" + res + "): " + label);

        long refHead = refRing.getLong(ChunkIngestBridge.RING_OFF_HEAD);
        long gotHead = gotRing.getLong(ChunkIngestBridge.RING_OFF_HEAD);
        check(refHead == gotHead && refHead > 0L,
            "i992 record length match (" + refHead + " vs " + gotHead + "): " + label);
        byte[] refBytes = new byte[(int) refHead];
        byte[] gotBytes = new byte[(int) gotHead];
        refRing.getBytes(ChunkIngestBridge.RING_HEADER_BYTES, refBytes, 0, refBytes.length);
        gotRing.getBytes(ChunkIngestBridge.RING_HEADER_BYTES, gotBytes, 0, gotBytes.length);
        int mismatch = java.util.Arrays.mismatch(refBytes, gotBytes);
        check(mismatch == -1, "i992 byte-identical (first diff=" + mismatch + "): " + label);
    }

    private static void testEncodePalettedByteIdentity(
        FfmNativeBackend backend,
        byte[] sky,
        byte[] blk,
        int[] biomes
    ) {
        ChunkIngestBridge.SectionEncoder enc = new ChunkIngestBridge.SectionEncoder();
        OffHeapRegion refRing = ChunkIngestBridge.allocateRing(backend, 65536L);
        OffHeapRegion gotRing = ChunkIngestBridge.allocateRing(backend, 65536L);
        int[] idx = new int[ChunkIngestBridge.SECTION_VOLUME];
        java.util.SplittableRandom rng = new java.util.SplittableRandom(0x992_2641L);

        // 1. All srcBits 1..8: identity order (with dirty unused top/tail bits), reversed, and random.
        for (int srcBits = 1; srcBits <= 8; srcBits++) {
            int cap = 1 << srcBits;
            int[] pal = new int[cap];
            for (int p = 0; p < cap; p++) {
                pal[p] = p == 0 ? 0 : (0x4000 + p * 37);
            }
            // Identity order: every index 0..cap-1 first seen in ascending order.
            for (int i = 0; i < idx.length; i++) {
                idx[i] = i < cap ? i : (i * 13 + 7) % cap;
            }
            assertPalettedMatchesRef(enc, refRing, gotRing, pal, cap, idx, srcBits, true,
                0, srcBits, -2, 5, 100 + srcBits, (srcBits & 1) == 0,
                0, 0, sky, blk, biomes, ChunkIngestBridge.FLAG_COLUMN_END,
                "identity+dirty srcBits=" + srcBits);

            // Identity order where the final entry (cap - 1) first appears at voxel 4095 (last word / tail lane).
            for (int i = 0; i < idx.length; i++) {
                idx[i] = i < cap - 1 ? i : (i % (cap - 1));
            }
            idx[idx.length - 1] = cap - 1;
            assertPalettedMatchesRef(enc, refRing, gotRing, pal, cap, idx, srcBits, true,
                0, srcBits, -2, 5, 120 + srcBits, false,
                15, 0, null, null, null, 0,
                "identity-last-voxel srcBits=" + srcBits);

            // Partial identity (cap - 1 entries, never hits scanSeenSrc == srcCap).
            idx[idx.length - 1] = 0;
            assertPalettedMatchesRef(enc, refRing, gotRing, pal, cap - 1, idx, srcBits, true,
                0, srcBits, -2, 5, 140 + srcBits, false,
                15, 0, null, null, null, 0,
                "identity-partial srcBits=" + srcBits);

            // Reversed order (non-identity, same bpe) with u32 IDs > 65535.
            int[] palU32 = new int[cap];
            for (int p = 0; p < cap; p++) {
                palU32[p] = switch (p) {
                    case 0 -> 65536;
                    case 1 -> 0x8000_0001;
                    default -> (p == cap - 1) ? 0xFFFF_FFFF : (70000 + p * 97);
                };
            }
            for (int i = 0; i < idx.length; i++) {
                idx[i] = (cap - 1) - (i % cap);
            }
            assertPalettedMatchesRef(enc, refRing, gotRing, palU32, cap, idx, srcBits, true,
                -1, -3, 4, 9, 200 + srcBits, true,
                15, 3, null, null, null, 0,
                "reversed-u32 srcBits=" + srcBits);

            // Random subset (bpe < srcBits, unused entries including > 65535 that must NOT widen).
            int used = Math.max(1, cap / 2);
            int[] palUnusedWide = new int[cap];
            for (int p = 0; p < cap; p++) {
                palUnusedWide[p] = p < used ? (p * 11) : (131072 + p);
            }
            for (int i = 0; i < idx.length; i++) {
                idx[i] = rng.nextInt(used);
            }
            assertPalettedMatchesRef(enc, refRing, gotRing, palUnusedWide, cap, idx, srcBits, false,
                1, 0, 0, 0, 300 + srcBits, false,
                7, 0, null, blk, biomes, ChunkIngestBridge.FLAG_REASON_LIGHT_ONLY,
                "unused-wide srcBits=" + srcBits);
        }

        // 2. Duplicate mapped state IDs: all-zero collapse to OP_UNIFORM, all-u32 collapse to OP_UNIFORM_U32,
        // and duplicates right across the palLen 16 -> 17 linear-to-hash transition and at 256 entries.
        int[] allZero = { 0, 0, 0, 0 };
        for (int i = 0; i < idx.length; i++) {
            idx[i] = i & 3;
        }
        assertPalettedMatchesRef(enc, refRing, gotRing, allZero, 4, idx, 4, false,
            0, 1, 2, 3, 401, false, 15, 0, null, null, biomes, 0, "dup-all-zero-uniform");

        int[] allWide = { 70000, 70000, 999999 };
        for (int i = 0; i < idx.length; i++) {
            idx[i] = i & 1; // index 2 unused
        }
        assertPalettedMatchesRef(enc, refRing, gotRing, allWide, 3, idx, 4, false,
            0, 1, 2, 3, 402, false, 14, 2, null, null, null, 0, "dup-all-u32-uniform");

        // 16, 17, 18, 32, and 256 entries with repeated IDs across the linear/hash cutoff (including 0 and u32).
        for (int distinct : new int[] { 2, 15, 16, 17, 18, 31, 64, 128, 255 }) {
            int[] palDup = new int[256];
            for (int p = 0; p < 256; p++) {
                int k = p % distinct;
                palDup[p] = k == 0 ? 0 : (k == distinct - 1 ? 67088 : (k * 53));
            }
            for (int i = 0; i < idx.length; i++) {
                idx[i] = rng.nextInt(256);
            }
            assertPalettedMatchesRef(enc, refRing, gotRing, palDup, 256, idx, 8, false,
                0, 2, 3, 4, 500 + distinct, true, 0, 0, sky, blk, biomes, 0,
                "dup-cutoff distinct=" + distinct);
        }

        // 3. ENCODE_PALETTE_MISS leaves ring HEAD and DROPPED untouched (len=0, full word, tail word).
        ChunkIngestBridge.initRing(gotRing, 65536L);
        long[] raw5 = new long[ChunkIngestBridge.requiredLongCount(5)]; // 342 longs, 4 tail lanes
        int[] smallPal = { 0, 1, 2 };
        check(enc.encodePalettedAndWriteIfFits(
                gotRing, 0, 0, 0, 0, 1, false, smallPal, 0, raw5, 5, 15, 0, null, null, null, 0)
                == ChunkIngestBridge.SectionEncoder.ENCODE_PALETTE_MISS,
            "i992 palette miss on srcPaletteLen=0");
        raw5[10] = 3L << 5; // lane 1 has index 3 >= srcPaletteLen (3)
        check(enc.encodePalettedAndWriteIfFits(
                gotRing, 0, 0, 0, 0, 1, false, smallPal, 3, raw5, 5, 15, 0, null, null, null, 0)
                == ChunkIngestBridge.SectionEncoder.ENCODE_PALETTE_MISS,
            "i992 palette miss in full word");
        raw5[10] = 0L;
        raw5[341] = 31L << 15; // tail lane 3 (voxel 4095) has index 31 >= 3
        check(enc.encodePalettedAndWriteIfFits(
                gotRing, 0, 0, 0, 0, 1, false, smallPal, 3, raw5, 5, 15, 0, null, null, null, 0)
                == ChunkIngestBridge.SectionEncoder.ENCODE_PALETTE_MISS,
            "i992 palette miss in tail lane");
        check(gotRing.getLong(ChunkIngestBridge.RING_OFF_HEAD) == 0L
                && ChunkIngestBridge.dropped(gotRing) == 0L,
            "i992 palette miss does not touch ring head or dropped");

        // 4. ENCODE_RING_FULL for both uniform and indirect without incrementing dropped.
        OffHeapRegion tiny64 = ChunkIngestBridge.allocateRing(backend, 64L);
        long[] raw4 = new long[ChunkIngestBridge.requiredLongCount(4)];
        raw4[0] = 1L; // 2 distinct states -> 32 + 8 + 512 = 552 B > 64 B
        check(enc.encodePalettedAndWriteIfFits(
                tiny64, 0, 0, 0, 0, 1, false, smallPal, 3, raw4, 4, 15, 0, null, null, null, 0)
                == ChunkIngestBridge.SectionEncoder.ENCODE_RING_FULL,
            "i992 ring full indirect");
        raw4[0] = 0L; // uniform -> 40 B fits once, second 40 B does not fit in 64 B
        check(enc.encodePalettedAndWriteIfFits(
                tiny64, 0, 0, 0, 0, 1, false, smallPal, 3, raw4, 4, 15, 0, null, null, null, 0)
                == ChunkIngestBridge.SectionEncoder.ENCODE_WRITTEN,
            "i992 uniform fits in 64 B");
        check(enc.encodePalettedAndWriteIfFits(
                tiny64, 0, 0, 0, 0, 2, false, smallPal, 3, raw4, 4, 15, 0, null, null, null, 0)
                == ChunkIngestBridge.SectionEncoder.ENCODE_RING_FULL,
            "i992 ring full uniform");
        check(ChunkIngestBridge.dropped(tiny64) == 0L, "i992 ring full does not increment dropped");

        // 5. Argument validation fails loudly.
        expectIae(() -> enc.encodePalettedAndWriteIfFits(
            gotRing, 0, 0, 0, 0, 1, false, smallPal, 1, raw4, 0, 0, 0, null, null, null, 0),
            "i992 reject srcBits=0");
        expectIae(() -> enc.encodePalettedAndWriteIfFits(
            gotRing, 0, 0, 0, 0, 1, false, smallPal, 1, raw4, 9, 0, 0, null, null, null, 0),
            "i992 reject srcBits=9");
        expectIae(() -> enc.encodePalettedAndWriteIfFits(
            gotRing, 0, 0, 0, 0, 1, false, new int[4], 3, raw4, 1, 0, 0, null, null, null, 0),
            "i992 reject srcPaletteLen > 1<<srcBits");
        expectIae(() -> enc.encodePalettedAndWriteIfFits(
            gotRing, 0, 0, 0, 0, 1, false, smallPal, 2, new long[10], 4, 0, 0, null, null, null, 0),
            "i992 reject short rawLongs");
    }

    private static int countDataGetfields(byte[] classBytes) {
        ClassModel cm = ClassFile.of().parse(classBytes);
        int count = 0;
        for (java.lang.classfile.MethodModel mm : cm.methods()) {
            if ("marrow$snapshotData".equals(mm.methodName().stringValue())
                && "([Ljava/lang/Object;)V".equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement el : mm.code().get()) {
                    if (el instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                        && "data".equals(fi.name().stringValue())) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static void testPalettedContainerAccessSynthetic() throws Exception {
        ClassFile cf = ClassFile.of();
        String palInt = "net/minecraft/world/level/chunk/Palette";
        String bsInt = "net/minecraft/util/BitStorage";
        String dataInt = "net/minecraft/world/level/chunk/PalettedContainer$Data";
        String pcInt = Mc264Hooks.CLS_PALETTED_CONTAINER;
        ClassDesc cdPal = ClassDesc.ofInternalName(palInt);
        ClassDesc cdBs = ClassDesc.ofInternalName(bsInt);
        ClassDesc cdData = ClassDesc.ofInternalName(dataInt);
        ClassDesc cdPc = ClassDesc.ofInternalName(pcInt);

        byte[] palBytes = cf.build(cdPal, cb ->
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT));
        byte[] bsBytes = cf.build(cdBs, cb ->
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT));
        byte[] dataBytes = cf.build(cdData, cb -> {
            cb.withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withField("palette", cdPal, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL);
            cb.withField("storage", cdBs, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL);
            cb.withMethodBody(ConstantDescs.INIT_NAME,
                MethodTypeDesc.of(ConstantDescs.CD_void, cdPal, cdBs),
                ClassFile.ACC_PUBLIC,
                c -> c.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                    .aload(0).aload(1).putfield(cdData, "palette", cdPal)
                    .aload(0).aload(2).putfield(cdData, "storage", cdBs)
                    .return_());
            cb.withMethodBody("palette", MethodTypeDesc.of(cdPal), ClassFile.ACC_PUBLIC,
                c -> c.aload(0).getfield(cdData, "palette", cdPal).areturn());
            cb.withMethodBody("storage", MethodTypeDesc.of(cdBs), ClassFile.ACC_PUBLIC,
                c -> c.aload(0).getfield(cdData, "storage", cdBs).areturn());
        });
        byte[] pcRaw = cf.build(cdPc, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER);
            cb.withField("data", cdData, ClassFile.ACC_PRIVATE | ClassFile.ACC_VOLATILE);
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                c -> c.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                    .return_());
            cb.withMethodBody("setData",
                MethodTypeDesc.of(ConstantDescs.CD_void, cdPal, cdBs),
                ClassFile.ACC_PUBLIC,
                c -> c.aload(0).new_(cdData).dup().aload(1).aload(2)
                    .invokespecial(cdData, ConstantDescs.INIT_NAME,
                        MethodTypeDesc.of(ConstantDescs.CD_void, cdPal, cdBs))
                    .putfield(cdPc, "data", cdData)
                    .return_());
        });
        byte[] pcStaticData = cf.build(cdPc, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER);
            cb.withField("data", cdData, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC);
        });

        Map<String, byte[]> classes = new HashMap<>();
        classes.put(palInt.replace('/', '.'), palBytes);
        classes.put(bsInt.replace('/', '.'), bsBytes);
        classes.put(dataInt.replace('/', '.'), dataBytes);
        ClassHierarchyResolver resolver = ClassFileHooker.offlineResolver(
            ClassHierarchyResolver.ofResourceParsing(cd -> {
                String desc = cd.descriptorString();
                if (desc.length() > 2 && desc.charAt(0) == 'L' && desc.charAt(desc.length() - 1) == ';') {
                    byte[] b = classes.get(desc.substring(1, desc.length() - 1).replace('/', '.'));
                    return b != null ? new java.io.ByteArrayInputStream(b) : null;
                }
                return null;
            }));

        expectIae(() -> Mc264Hooks.patchClass(pcInt, buildEmptyStub(pcInt), false, resolver),
            "i992 PalettedContainer missing data field fails closed");
        expectIae(() -> Mc264Hooks.patchClass(pcInt, pcStaticData, true, resolver),
            "i992 PalettedContainer static data field fails closed");

        for (boolean dedicated : new boolean[] { false, true }) {
            byte[] patched = Mc264Hooks.patchClass(pcInt, pcRaw, dedicated, resolver);
            check(patched != null && patched.length > 0, "i992 synthetic PalettedContainer patched ded=" + dedicated);
            check(Mc264Hooks.patchClass(pcInt, patched, dedicated, resolver) == null,
                "i992 synthetic PalettedContainer patch idempotent ded=" + dedicated);
            check(countDataGetfields(patched) == 1,
                "i992 synthetic marrow$snapshotData performs exactly 1 getfield data ded=" + dedicated);
            check(ClassFileHooker.verify(patched, resolver).isEmpty(),
                "i992 synthetic PalettedContainer verifies cleanly ded=" + dedicated);

            Map<String, byte[]> runMap = new HashMap<>(classes);
            runMap.put(pcInt.replace('/', '.'), patched);
            ClassLoader cl = new ClassLoader(Mc264HooksTest.class.getClassLoader()) {
                @Override
                protected Class<?> findClass(String name) throws ClassNotFoundException {
                    byte[] b = runMap.get(name);
                    if (b != null) {
                        return defineClass(name, b, 0, b.length);
                    }
                    throw new ClassNotFoundException(name);
                }
            };
            Class<?> palCls = cl.loadClass(palInt.replace('/', '.'));
            Class<?> bsCls = cl.loadClass(bsInt.replace('/', '.'));
            Class<?> pcCls = cl.loadClass(pcInt.replace('/', '.'));
            Object p1 = Proxy.newProxyInstance(cl, new Class<?>[] { palCls }, (pr, m, a) -> null);
            Object s1 = Proxy.newProxyInstance(cl, new Class<?>[] { bsCls }, (pr, m, a) -> null);
            Object p2 = Proxy.newProxyInstance(cl, new Class<?>[] { palCls }, (pr, m, a) -> null);
            Object s2 = Proxy.newProxyInstance(cl, new Class<?>[] { bsCls }, (pr, m, a) -> null);
            Object inst = pcCls.getDeclaredConstructor().newInstance();
            check(inst instanceof com.marrow.bridge.MarrowPalettedContainerAccess,
                "i992 synthetic instance implements MarrowPalettedContainerAccess ded=" + dedicated);
            Method setData = pcCls.getMethod("setData", palCls, bsCls);
            com.marrow.bridge.MarrowPalettedContainerAccess acc =
                (com.marrow.bridge.MarrowPalettedContainerAccess) inst;
            Object[] out = new Object[2];
            setData.invoke(inst, p1, s1);
            acc.marrow$snapshotData(out);
            check(out[0] == p1 && out[1] == s1, "i992 snapshot pair 1 matches ded=" + dedicated);
            setData.invoke(inst, p2, s2);
            acc.marrow$snapshotData(out);
            check(out[0] == p2 && out[1] == s2, "i992 snapshot pair 2 matches after swap ded=" + dedicated);
        }
    }

    private static void testBlockStateLightAccessSynthetic() throws Exception {
        ClassFile cf = ClassFile.of();
        String bsbInt = Mc264Hooks.CLS_BLOCK_STATE_BASE;
        ClassDesc cdBsb = ClassDesc.ofInternalName(bsbInt);
        byte[] missingField = buildEmptyStub(bsbInt);
        byte[] staticField = cf.build(cdBsb, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER);
            cb.withField("lightEmission", ConstantDescs.CD_int,
                ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                c -> c.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                    .return_());
        });
        byte[] raw = cf.build(cdBsb, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER);
            cb.withField("lightEmission", ConstantDescs.CD_int, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL);
            cb.withMethodBody(ConstantDescs.INIT_NAME, MethodTypeDesc.ofDescriptor("(I)V"), ClassFile.ACC_PUBLIC,
                c -> c.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                    .aload(0).iload(1).putfield(cdBsb, "lightEmission", ConstantDescs.CD_int)
                    .return_());
            cb.withMethodBody("getLightEmission", MethodTypeDesc.ofDescriptor("()I"), ClassFile.ACC_PUBLIC,
                c -> c.aload(0).getfield(cdBsb, "lightEmission", ConstantDescs.CD_int).ireturn());
        });
        ClassHierarchyResolver resolver = ClassFileHooker.offlineResolver(null);
        expectIae(() -> Mc264Hooks.patchBlockStateLightAccess(missingField, resolver),
            "i1071 BlockStateBase missing lightEmission fails closed");
        expectIae(() -> Mc264Hooks.patchBlockStateLightAccess(staticField, resolver),
            "i1071 BlockStateBase static lightEmission fails closed");

        byte[] patched = Mc264Hooks.patchBlockStateLightAccess(raw, resolver);
        check(patched != null && patched.length > 0, "i1071 synthetic BlockStateBase patched");
        check(Mc264Hooks.patchBlockStateLightAccess(patched, resolver) == null,
            "i1071 synthetic BlockStateBase patch idempotent");
        ClassModel pm = cf.parse(patched);
        boolean nonFinal = pm.fields().stream().anyMatch(fm ->
            "lightEmission".equals(fm.fieldName().stringValue())
                && "I".equals(fm.fieldType().stringValue())
                && (fm.flags().flagsMask() & ClassFile.ACC_FINAL) == 0
                && (fm.flags().flagsMask() & ClassFile.ACC_STATIC) == 0);
        check(nonFinal, "i1071 synthetic lightEmission has ACC_FINAL cleared");
        check(ClassFileHooker.verify(patched, resolver).isEmpty(),
            "i1071 synthetic BlockStateBase verifies cleanly");

        String binName = bsbInt.replace('/', '.');
        ClassLoader cl = new ClassLoader(Mc264HooksTest.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (binName.equals(name)) {
                    return defineClass(name, patched, 0, patched.length);
                }
                throw new ClassNotFoundException(name);
            }
        };
        Class<?> cls = cl.loadClass(binName);
        Object inst = cls.getDeclaredConstructor(int.class).newInstance(Integer.valueOf(3));
        check(inst instanceof com.marrow.bridge.MarrowBlockStateLightAccess,
            "i1071 synthetic instance implements MarrowBlockStateLightAccess");
        Method getter = cls.getMethod("getLightEmission");
        check(Integer.valueOf(3).equals(getter.invoke(inst)), "i1071 initial lightEmission == 3");
        com.marrow.bridge.MarrowBlockStateLightAccess acc =
            (com.marrow.bridge.MarrowBlockStateLightAccess) inst;
        acc.marrow$setLightEmission(10);
        check(Integer.valueOf(10).equals(getter.invoke(inst)), "i1071 updated lightEmission == 10");
        acc.marrow$setLightEmission(3);
        check(Integer.valueOf(3).equals(getter.invoke(inst)), "i1071 restored lightEmission == 3");
    }
    private static void testWorldDimensionsBakeHookSynthetic() throws Exception {
        ClassFile cf = ClassFile.of();
        ClassDesc cdWd = ClassDesc.ofInternalName(Mc264Hooks.CLS_WORLD_DIMENSIONS);
        ClassDesc cdComplete = ClassDesc.ofInternalName(Mc264Hooks.CLS_WORLD_DIMENSIONS + "$Complete");
        ClassDesc cdReg = ClassDesc.ofInternalName("net/minecraft/core/Registry");
        ClassDesc cdAdapter = ClassDesc.ofInternalName(Mc264Hooks.ADAPTER);
        int pub = ClassFile.ACC_PUBLIC;
        int pubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;

        byte[] regBytes = cf.build(cdReg, cb -> cb.withFlags(pub | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT));
        byte[] completeBytes = cf.build(cdComplete, cb -> {
            cb.withFlags(pub | ClassFile.ACC_FINAL);
            cb.withMethodBody("<init>", ConstantDescs.MTD_void, pub, code -> {
                code.aload(0);
                code.invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void);
                code.return_();
            });
        });
        byte[] wdRaw = cf.build(cdWd, cb -> {
            cb.withFlags(pub | ClassFile.ACC_FINAL);
            cb.withField("initial", cdComplete, pub);
            cb.withMethodBody("<init>", ConstantDescs.MTD_void, pub, code -> {
                code.aload(0);
                code.invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void);
                code.return_();
            });
            cb.withMethodBody("bake", MethodTypeDesc.ofDescriptor(Mc264Hooks.DESC_WORLD_DIMENSIONS_BAKE), pub, code -> {
                code.aload(0);
                code.getfield(cdWd, "initial", cdComplete);
                code.areturn();
            });
        });
        byte[] adapterBytes = cf.build(cdAdapter, cb -> {
            cb.withFlags(pub | ClassFile.ACC_FINAL);
            cb.withField("calls", ConstantDescs.CD_int, pubStatic);
            cb.withField("lastComplete", cdComplete, pubStatic);
            cb.withField("lastReg", cdReg, pubStatic);
            cb.withField("replacement", cdComplete, pubStatic);
            cb.withMethodBody(
                "filterBakedDimensions",
                MethodTypeDesc.ofDescriptor(Mc264Hooks.DESC_FILTER_BAKED_DIMENSIONS),
                pubStatic,
                code -> {
                    code.getstatic(cdAdapter, "calls", ConstantDescs.CD_int);
                    code.iconst_1();
                    code.iadd();
                    code.putstatic(cdAdapter, "calls", ConstantDescs.CD_int);
                    code.aload(0);
                    code.putstatic(cdAdapter, "lastComplete", cdComplete);
                    code.aload(1);
                    code.putstatic(cdAdapter, "lastReg", cdReg);
                    code.getstatic(cdAdapter, "replacement", cdComplete);
                    code.areturn();
                });
        });

        ClassHierarchyResolver resolver = ClassFileHooker.offlineResolver(null);
        for (boolean dedicated : new boolean[] { false, true }) {
            byte[] patched = Mc264Hooks.patchClass(Mc264Hooks.CLS_WORLD_DIMENSIONS, wdRaw, dedicated, resolver);
            check(patched != null && patched.length > 0,
                "synthetic WorldDimensions patched (dedicated=" + dedicated + ")");
            List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
            check(errs.isEmpty(),
                "synthetic WorldDimensions verifies (dedicated=" + dedicated + "): " + errs);
            Map<String, byte[]> defs = Map.of(
                "net.minecraft.core.Registry", regBytes,
                "net.minecraft.world.level.levelgen.WorldDimensions$Complete", completeBytes,
                "net.minecraft.world.level.levelgen.WorldDimensions", patched,
                "com.marrow.mc264.Mc264Adapter", adapterBytes
            );
            ClassLoader cl = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
                @Override
                protected Class<?> findClass(String name) throws ClassNotFoundException {
                    byte[] b = defs.get(name);
                    if (b == null) {
                        throw new ClassNotFoundException(name);
                    }
                    return defineClass(name, b, 0, b.length);
                }
            };
            Class<?> regCls = cl.loadClass("net.minecraft.core.Registry");
            Class<?> compCls = cl.loadClass("net.minecraft.world.level.levelgen.WorldDimensions$Complete");
            Class<?> wdCls = cl.loadClass("net.minecraft.world.level.levelgen.WorldDimensions");
            Class<?> adCls = cl.loadClass("com.marrow.mc264.Mc264Adapter");
            Object initial = compCls.getConstructor().newInstance();
            Object replacement = compCls.getConstructor().newInstance();
            Object reg = Proxy.newProxyInstance(cl, new Class<?>[] { regCls }, (p, m, a) -> null);
            Object wd = wdCls.getConstructor().newInstance();
            wdCls.getField("initial").set(wd, initial);
            adCls.getField("replacement").set(null, replacement);
            Object out = wdCls.getMethod("bake", regCls).invoke(wd, reg);
            check(out == replacement
                    && adCls.getField("calls").getInt(null) == 1
                    && adCls.getField("lastComplete").get(null) == initial
                    && adCls.getField("lastReg").get(null) == reg,
                "patched WorldDimensions.bake passes (complete, datapackDimensions) to filterBakedDimensions (dedicated="
                    + dedicated + ")");
        }
    }

    private static boolean methodReadsStaticField(
        byte[] classBytes, String mName, String mDesc, String owner, String fieldName, String fieldDesc
    ) {
        ClassModel cm = ClassFile.of().parse(classBytes);
        for (java.lang.classfile.MethodModel mm : cm.methods()) {
            if (mName.equals(mm.methodName().stringValue())
                && mDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement el : mm.code().orElseThrow()) {
                    if (el instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && fi.opcode() == java.lang.classfile.Opcode.GETSTATIC
                        && owner.equals(fi.owner().asInternalName())
                        && fieldName.equals(fi.name().stringValue())
                        && fieldDesc.equals(fi.type().stringValue())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void testShaderManagerEndOfFrameHookSynthetic() throws Exception {
        ClassFile cf = ClassFile.of();
        ClassDesc cdLogger = ClassDesc.ofInternalName("org/slf4j/Logger");
        ClassDesc cdId = ClassDesc.ofInternalName("net/minecraft/resources/Identifier");
        ClassDesc cdGr = ClassDesc.ofInternalName(Mc264Hooks.CLS_GAME_RENDERER);
        ClassDesc cdSm = ClassDesc.ofInternalName(Mc264Hooks.CLS_SHADER_MANAGER);
        ClassDesc cdMap = ClassDesc.ofInternalName("java/util/Map");
        ClassDesc cdSet = ClassDesc.ofInternalName("java/util/Set");
        String missingMsg = "Requested post effect does not exist: {}";
        String badTargetMsg = "Requested post chain {} can not be used as a post effect "
            + "because it uses targets inaccessible to post effects: {}";
        MethodTypeDesc mtdWarn1 = MethodTypeDesc.ofDescriptor("(Ljava/lang/String;Ljava/lang/Object;)V");
        MethodTypeDesc mtdWarn2 = MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V");
        MethodTypeDesc mtdValid = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/resources/Identifier;Ljava/util/Set;)Z");
        MethodTypeDesc mtdEquals = MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Z");

        byte[] loggerBytes = cf.build(cdLogger, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT);
            cb.withMethod("warn", mtdWarn1, ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT, mb -> {});
            cb.withMethod("warn", mtdWarn2, ClassFile.ACC_PUBLIC | ClassFile.ACC_ABSTRACT, mb -> {});
        });
        byte[] idBytes = cf.build(cdId, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withField("value", ConstantDescs.CD_String, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)V"),
                ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void);
                    code.aload(0);
                    code.aload(1);
                    code.putfield(cdId, "value", ConstantDescs.CD_String);
                    code.return_();
                });
            cb.withMethodBody("equals", mtdEquals, ClassFile.ACC_PUBLIC, code -> {
                var sameType = code.newLabel();
                code.aload(1);
                code.instanceOf(cdId);
                code.ifne(sameType);
                code.iconst_0();
                code.ireturn();
                code.labelBinding(sameType);
                code.aload(0);
                code.getfield(cdId, "value", ConstantDescs.CD_String);
                code.aload(1);
                code.checkcast(cdId);
                code.getfield(cdId, "value", ConstantDescs.CD_String);
                code.invokevirtual(ConstantDescs.CD_String, "equals", mtdEquals);
                code.ireturn();
            });
            cb.withMethodBody("hashCode", MethodTypeDesc.ofDescriptor("()I"), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.getfield(cdId, "value", ConstantDescs.CD_String);
                code.invokevirtual(ConstantDescs.CD_String, "hashCode", MethodTypeDesc.ofDescriptor("()I"));
                code.ireturn();
            });
            cb.withMethodBody("toString", MethodTypeDesc.ofDescriptor("()Ljava/lang/String;"),
                ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.getfield(cdId, "value", ConstantDescs.CD_String);
                    code.areturn();
                });
        });
        byte[] grBytes = cf.build(cdGr, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("END_OF_FRAME_POST_EFFECT", cdId, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
        });
        byte[] rawSm = cf.build(cdSm, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("LOGGER", cdLogger, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
            cb.withField("configs", cdMap, ClassFile.ACC_PUBLIC);
            cb.withField("badTargets", cdSet, ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                code.invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void);
                code.return_();
            });
            cb.withMethodBody("isPostEffectValid", mtdValid, ClassFile.ACC_PUBLIC, code -> {
                var present = code.newLabel();
                var ok = code.newLabel();
                code.aload(0);
                code.getfield(cdSm, "configs", cdMap);
                code.aload(1);
                code.invokeinterface(cdMap, "get",
                    MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Ljava/lang/Object;"));
                code.astore(3);
                code.aload(3);
                code.ifnonnull(present);
                code.getstatic(cdSm, "LOGGER", cdLogger);
                code.ldc(missingMsg);
                code.aload(1);
                code.invokeinterface(cdLogger, "warn", mtdWarn1);
                code.iconst_0();
                code.ireturn();
                code.labelBinding(present);
                code.aload(0);
                code.getfield(cdSm, "badTargets", cdSet);
                code.astore(4);
                code.aload(4);
                code.invokeinterface(cdSet, "isEmpty", MethodTypeDesc.ofDescriptor("()Z"));
                code.ifne(ok);
                code.getstatic(cdSm, "LOGGER", cdLogger);
                code.ldc(badTargetMsg);
                code.aload(1);
                code.aload(4);
                code.invokeinterface(cdLogger, "warn", mtdWarn2);
                code.iconst_0();
                code.ireturn();
                code.labelBinding(ok);
                code.iconst_1();
                code.ireturn();
            });
        });

        ClassHierarchyResolver resolver = ClassFileHooker.offlineResolver(null);
        byte[] patchedSm = Mc264Hooks.patchClass(Mc264Hooks.CLS_SHADER_MANAGER, rawSm, false, resolver);
        check(patchedSm != null && patchedSm.length > 0, "synthetic ShaderManager patched");
        List<VerifyError> errs = ClassFileHooker.verify(patchedSm, resolver);
        check(errs.isEmpty(), "synthetic ShaderManager verifies cleanly: " + errs);
        check(Mc264Hooks.patchClass(Mc264Hooks.CLS_SHADER_MANAGER, patchedSm, false, resolver) == null,
            "synthetic ShaderManager patch is idempotent");
        check(Mc264Hooks.patchClass(Mc264Hooks.CLS_SHADER_MANAGER, rawSm, true, resolver) == null,
            "synthetic ShaderManager skipped on dedicated server");

        // Confirm unpatched synthetic ShaderManager reproduces the warning first, then verify patched behavior.
        for (boolean isPatched : new boolean[] { false, true }) {
            Map<String, byte[]> defs = Map.of(
                "org.slf4j.Logger", loggerBytes,
                "net.minecraft.resources.Identifier", idBytes,
                "net.minecraft.client.renderer.GameRenderer", grBytes,
                "net.minecraft.client.renderer.ShaderManager", isPatched ? patchedSm : rawSm
            );
            ClassLoader cl = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
                @Override
                protected Class<?> findClass(String name) throws ClassNotFoundException {
                    byte[] b = defs.get(name);
                    if (b == null) {
                        throw new ClassNotFoundException(name);
                    }
                    return defineClass(name, b, 0, b.length);
                }
            };
            Class<?> loggerCls = cl.loadClass("org.slf4j.Logger");
            Class<?> idCls = cl.loadClass("net.minecraft.resources.Identifier");
            Class<?> grCls = cl.loadClass("net.minecraft.client.renderer.GameRenderer");
            Class<?> smCls = cl.loadClass("net.minecraft.client.renderer.ShaderManager");
            List<String> warnings = new ArrayList<>();
            Object logger = Proxy.newProxyInstance(cl, new Class<?>[] { loggerCls }, (p, m, a) -> {
                if ("warn".equals(m.getName()) && a != null) {
                    warnings.add(a[0] + "|" + a[1] + (a.length > 2 ? "|" + a[2] : ""));
                }
                return null;
            });
            Object eof = idCls.getConstructor(String.class).newInstance("minecraft:end_of_frame");
            grCls.getField("END_OF_FRAME_POST_EFFECT").set(null, eof);
            smCls.getField("LOGGER").set(null, logger);
            Object sm = smCls.getConstructor().newInstance();
            Map<Object, Object> configs = new HashMap<>();
            Set<Object> badTargets = new java.util.HashSet<>();
            smCls.getField("configs").set(sm, configs);
            smCls.getField("badTargets").set(sm, badTargets);
            Method isValid = smCls.getMethod("isPostEffectValid", idCls, Set.class);

            if (!isPatched) {
                check(Boolean.FALSE.equals(isValid.invoke(sm, eof, Set.of())),
                    "unpatched missing end_of_frame returns false");
                check(warnings.equals(List.of(missingMsg + "|minecraft:end_of_frame")),
                    "unpatched missing end_of_frame emits warning: " + warnings);
                continue;
            }

            // 1. Missing minecraft:end_of_frame (same instance and distinct equal instance): silent false.
            check(Boolean.FALSE.equals(isValid.invoke(sm, eof, Set.of())) && warnings.isEmpty(),
                "patched missing end_of_frame (same ref) is silent and returns false: " + warnings);
            Object eofCopy = idCls.getConstructor(String.class).newInstance("minecraft:end_of_frame");
            check(Boolean.FALSE.equals(isValid.invoke(sm, eofCopy, Set.of())) && warnings.isEmpty(),
                "patched missing end_of_frame (equal ref) is silent and returns false: " + warnings);

            // 2. Other missing post effects (including another namespace's end_of_frame) still warn.
            Object other = idCls.getConstructor(String.class).newInstance("minecraft:missing_effect");
            check(Boolean.FALSE.equals(isValid.invoke(sm, other, Set.of()))
                    && warnings.equals(List.of(missingMsg + "|minecraft:missing_effect")),
                "patched missing minecraft:missing_effect still warns: " + warnings);
            warnings.clear();
            Object modEof = idCls.getConstructor(String.class).newInstance("mymod:end_of_frame");
            check(Boolean.FALSE.equals(isValid.invoke(sm, modEof, Set.of()))
                    && warnings.equals(List.of(missingMsg + "|mymod:end_of_frame")),
                "patched missing mymod:end_of_frame still warns: " + warnings);
            warnings.clear();

            // 3. Null id or null END_OF_FRAME_POST_EFFECT does not throw NPE and still warns.
            check(Boolean.FALSE.equals(isValid.invoke(sm, null, Set.of()))
                    && warnings.equals(List.of(missingMsg + "|null")),
                "patched null post effect id still warns without NPE: " + warnings);
            warnings.clear();
            grCls.getField("END_OF_FRAME_POST_EFFECT").set(null, null);
            check(Boolean.FALSE.equals(isValid.invoke(sm, eof, Set.of()))
                    && warnings.equals(List.of(missingMsg + "|minecraft:end_of_frame")),
                "patched null END_OF_FRAME_POST_EFFECT still warns without NPE: " + warnings);
            warnings.clear();
            grCls.getField("END_OF_FRAME_POST_EFFECT").set(null, eof);

            // 4. Resource-pack-defined minecraft:end_of_frame succeeds when valid, warns on bad targets.
            configs.put(eof, new Object());
            check(Boolean.TRUE.equals(isValid.invoke(sm, eof, Set.of())) && warnings.isEmpty(),
                "patched defined valid end_of_frame returns true without warning: " + warnings);
            badTargets.add("minecraft:entity_outline");
            check(Boolean.FALSE.equals(isValid.invoke(sm, eof, Set.of()))
                    && warnings.size() == 1
                    && warnings.get(0).startsWith(badTargetMsg + "|minecraft:end_of_frame|"),
                "patched defined end_of_frame with inaccessible target still warns: " + warnings);
        }

        // Fail closed on missing method, missing LOGGER.warn anchor, and duplicate anchor.
        byte[] noMethod = cf.build(cdSm, cb -> cb.withFlags(ClassFile.ACC_PUBLIC));
        byte[] noAnchor = cf.build(cdSm, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("LOGGER", cdLogger, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
            cb.withMethodBody("isPostEffectValid", mtdValid, ClassFile.ACC_PUBLIC, code -> {
                code.getstatic(cdSm, "LOGGER", cdLogger);
                code.ldc("Some other message: {}");
                code.aload(1);
                code.invokeinterface(cdLogger, "warn", mtdWarn1);
                code.iconst_0();
                code.ireturn();
            });
        });
        byte[] dupAnchor = cf.build(cdSm, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("LOGGER", cdLogger, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
            cb.withMethodBody("isPostEffectValid", mtdValid, ClassFile.ACC_PUBLIC, code -> {
                for (int i = 0; i < 2; i++) {
                    code.getstatic(cdSm, "LOGGER", cdLogger);
                    code.ldc(missingMsg);
                    code.aload(1);
                    code.invokeinterface(cdLogger, "warn", mtdWarn1);
                }
                code.iconst_0();
                code.ireturn();
            });
        });
        for (byte[] bad : new byte[][] { noMethod, noAnchor, dupAnchor }) {
            boolean threw = false;
            try {
                Mc264Hooks.patchClass(Mc264Hooks.CLS_SHADER_MANAGER, bad, false, resolver);
            } catch (IllegalStateException expected) {
                threw = true;
            }
            check(threw, "ShaderManager patch fails closed on missing or duplicate anchor");
        }
    }

    private static void testItemCraftedHooksSynthetic() throws Exception {
        ClassFile cf = ClassFile.of();
        ClassDesc cdItem = ClassDesc.ofInternalName(Mc264Hooks.CLS_ITEM);
        ClassDesc cdStack = ClassDesc.ofInternalName(Mc264Hooks.CLS_ITEM_STACK);
        ClassDesc cdPlayer = ClassDesc.ofInternalName("net/minecraft/world/entity/player/Player");
        ClassDesc cdSlot = ClassDesc.ofInternalName("net/minecraft/world/inventory/Slot");
        ClassDesc cdMenu = ClassDesc.ofInternalName(Mc264Hooks.CLS_CRAFTING_MENU);
        ClassDesc cdWorldOps = ClassDesc.ofInternalName(Mc264Hooks.WORLD_OPS);
        ClassDesc cdConsumer = ClassDesc.ofInternalName("java/util/function/Consumer");

        MethodTypeDesc mtdItemCrafted = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/player/Player;)V");
        MethodTypeDesc mtdStackCrafted = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/entity/player/Player;I)V");
        MethodTypeDesc mtdHookCrafted = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/item/Item;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/player/Player;I)V");
        MethodTypeDesc mtdQuickCraft = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)V");
        MethodTypeDesc mtdHookQuickCraft = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)V");
        MethodTypeDesc mtdQuickMove = MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/entity/player/Player;I)Lnet/minecraft/world/item/ItemStack;");

        byte[] playerBytes = cf.build(cdPlayer, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void).return_();
            });
        });
        byte[] itemBytes = cf.build(cdItem, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("directCalls", ConstantDescs.CD_int, ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void).return_();
            });
            cb.withMethodBody("onCraftedBy", mtdItemCrafted, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).dup().getfield(cdItem, "directCalls", ConstantDescs.CD_int)
                    .iconst_1().iadd().putfield(cdItem, "directCalls", ConstantDescs.CD_int).return_();
            });
        });
        byte[] stackRaw = cf.build(cdStack, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withField("item", cdItem, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withMethodBody("<init>", MethodTypeDesc.of(ConstantDescs.CD_void, cdItem), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void)
                    .aload(0).aload(1).putfield(cdStack, "item", cdItem).return_();
            });
            cb.withMethodBody("getItem", MethodTypeDesc.of(cdItem), ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).getfield(cdStack, "item", cdItem).areturn();
            });
            cb.withMethodBody("getUseDuration",
                MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/entity/LivingEntity;)I"),
                ClassFile.ACC_PUBLIC, code -> code.iconst_0().ireturn());
            cb.withMethodBody("processDurabilityChange",
                MethodTypeDesc.ofDescriptor("(ILnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/level/ServerPlayer;)I"),
                ClassFile.ACC_PUBLIC, code -> code.iload(1).ireturn());
            cb.withMethodBody("applyDamage",
                MethodTypeDesc.ofDescriptor("(ILnet/minecraft/server/level/ServerPlayer;Ljava/util/function/Consumer;)V"),
                ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0).astore(4).aload(3).aload(4)
                        .invokeinterface(cdConsumer, "accept", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)V"))
                        .return_();
                });
            cb.withMethodBody("onCraftedBy", mtdStackCrafted, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).invokevirtual(cdStack, "getItem", MethodTypeDesc.of(cdItem))
                    .aload(0).aload(1).invokevirtual(cdItem, "onCraftedBy", mtdItemCrafted).return_();
            });
        });
        byte[] slotBytes = cf.build(cdSlot, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("directCalls", ConstantDescs.CD_int, ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void).return_();
            });
            cb.withMethodBody("onQuickCraft", mtdQuickCraft, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).dup().getfield(cdSlot, "directCalls", ConstantDescs.CD_int)
                    .iconst_1().iadd().putfield(cdSlot, "directCalls", ConstantDescs.CD_int).return_();
            });
        });
        byte[] menuRaw = cf.build(cdMenu, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("slot", cdSlot, ClassFile.ACC_PUBLIC);
            cb.withField("remaining", cdStack, ClassFile.ACC_PUBLIC);
            cb.withField("original", cdStack, ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).invokespecial(ConstantDescs.CD_Object, "<init>", ConstantDescs.MTD_void).return_();
            });
            cb.withMethodBody("quickMoveStack", mtdQuickMove, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).getfield(cdMenu, "slot", cdSlot)
                    .aload(0).getfield(cdMenu, "remaining", cdStack)
                    .aload(0).getfield(cdMenu, "original", cdStack)
                    .invokevirtual(cdSlot, "onQuickCraft", mtdQuickCraft)
                    .aload(0).getfield(cdMenu, "original", cdStack)
                    .areturn();
            });
        });
        byte[] worldOpsStub = cf.build(cdWorldOps, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            int ps = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
            cb.withField("calls", ConstantDescs.CD_int, ps);
            cb.withField("lastItem", ConstantDescs.CD_Object, ps);
            cb.withField("lastStack", ConstantDescs.CD_Object, ps);
            cb.withField("lastPlayer", ConstantDescs.CD_Object, ps);
            cb.withField("lastAmount", ConstantDescs.CD_int, ps);
            cb.withField("qcCalls", ConstantDescs.CD_int, ps);
            cb.withField("lastSlot", ConstantDescs.CD_Object, ps);
            cb.withField("lastRemaining", ConstantDescs.CD_Object, ps);
            cb.withField("lastOriginal", ConstantDescs.CD_Object, ps);
            cb.withMethodBody("onItemStackCraftedBy", mtdHookCrafted, ps, code -> {
                code.getstatic(cdWorldOps, "calls", ConstantDescs.CD_int).iconst_1().iadd()
                    .putstatic(cdWorldOps, "calls", ConstantDescs.CD_int)
                    .aload(0).putstatic(cdWorldOps, "lastItem", ConstantDescs.CD_Object)
                    .aload(1).putstatic(cdWorldOps, "lastStack", ConstantDescs.CD_Object)
                    .aload(2).putstatic(cdWorldOps, "lastPlayer", ConstantDescs.CD_Object)
                    .iload(3).putstatic(cdWorldOps, "lastAmount", ConstantDescs.CD_int)
                    .return_();
            });
            cb.withMethodBody("onCraftingMenuQuickCraft", mtdHookQuickCraft, ps, code -> {
                code.getstatic(cdWorldOps, "qcCalls", ConstantDescs.CD_int).iconst_1().iadd()
                    .putstatic(cdWorldOps, "qcCalls", ConstantDescs.CD_int)
                    .aload(0).putstatic(cdWorldOps, "lastSlot", ConstantDescs.CD_Object)
                    .aload(1).putstatic(cdWorldOps, "lastRemaining", ConstantDescs.CD_Object)
                    .aload(2).putstatic(cdWorldOps, "lastOriginal", ConstantDescs.CD_Object)
                    .return_();
            });
        });

        ClassHierarchyResolver resolver = ClassHierarchyResolver.defaultResolver();
        byte[] stackPatched = Mc264Hooks.patchClass(Mc264Hooks.CLS_ITEM_STACK, stackRaw, true, resolver);
        byte[] menuPatched = Mc264Hooks.patchClass(Mc264Hooks.CLS_CRAFTING_MENU, menuRaw, true, resolver);
        check(stackPatched != null, "synthetic ItemStack patched for onCraftedBy");
        check(menuPatched != null, "synthetic CraftingMenu patched for quickMoveStack");
        check(cf.verify(stackPatched).isEmpty(), "synthetic patched ItemStack verifies cleanly");
        check(cf.verify(menuPatched).isEmpty(), "synthetic patched CraftingMenu verifies cleanly");

        Map<String, byte[]> map = new HashMap<>();
        for (String stub : new String[] {
            "net/minecraft/world/entity/LivingEntity",
            "net/minecraft/server/level/ServerLevel",
            "net/minecraft/server/level/ServerPlayer"
        }) {
            map.put(stub.replace('/', '.'), cf.build(ClassDesc.ofInternalName(stub),
                cb -> cb.withFlags(ClassFile.ACC_PUBLIC)));
        }
        map.put("net.minecraft.world.entity.player.Player", playerBytes);
        map.put("net.minecraft.world.item.Item", itemBytes);
        map.put("net.minecraft.world.item.ItemStack", stackPatched);
        map.put("net.minecraft.world.inventory.Slot", slotBytes);
        map.put("net.minecraft.world.inventory.CraftingMenu", menuPatched);
        map.put("com.marrow.mc264.Mc264WorldOps", worldOpsStub);
        ClassLoader cl = new ByteMapClassLoader(map, Mc264HooksTest.class.getClassLoader());

        Class<?> cPlayer = cl.loadClass("net.minecraft.world.entity.player.Player");
        Class<?> cItem = cl.loadClass("net.minecraft.world.item.Item");
        Class<?> cStack = cl.loadClass("net.minecraft.world.item.ItemStack");
        Class<?> cSlot = cl.loadClass("net.minecraft.world.inventory.Slot");
        Class<?> cMenu = cl.loadClass("net.minecraft.world.inventory.CraftingMenu");
        Class<?> cOps = cl.loadClass("com.marrow.mc264.Mc264WorldOps");

        Object player = cPlayer.getDeclaredConstructor().newInstance();
        Object item = cItem.getDeclaredConstructor().newInstance();
        Object stack = cStack.getDeclaredConstructor(cItem).newInstance(item);
        Object rem = cStack.getDeclaredConstructor(cItem).newInstance(item);
        var mCraft = cStack.getMethod("onCraftedBy", cPlayer, int.class);
        for (int amt : new int[] { 4, 16, 0 }) {
            mCraft.invoke(stack, player, amt);
            check(cOps.getField("lastItem").get(null) == item, "onItemStackCraftedBy receives item");
            check(cOps.getField("lastStack").get(null) == stack, "onItemStackCraftedBy receives stack");
            check(cOps.getField("lastPlayer").get(null) == player, "onItemStackCraftedBy receives player");
            check(cOps.getField("lastAmount").getInt(null) == amt, "onItemStackCraftedBy receives amount " + amt);
        }
        check(cOps.getField("calls").getInt(null) == 3, "onItemStackCraftedBy invoked 3 times");
        check(cItem.getField("directCalls").getInt(item) == 0, "Item.onCraftedBy replaced, not double-called");

        Object slot = cSlot.getDeclaredConstructor().newInstance();
        Object menu = cMenu.getDeclaredConstructor().newInstance();
        cMenu.getField("slot").set(menu, slot);
        cMenu.getField("remaining").set(menu, rem);
        cMenu.getField("original").set(menu, stack);
        Object ret = cMenu.getMethod("quickMoveStack", cPlayer, int.class).invoke(menu, player, 0);
        check(ret == stack, "CraftingMenu.quickMoveStack returns original stack");
        check(cOps.getField("qcCalls").getInt(null) == 1, "onCraftingMenuQuickCraft invoked once");
        check(cOps.getField("lastSlot").get(null) == slot, "onCraftingMenuQuickCraft receives slot");
        check(cOps.getField("lastRemaining").get(null) == rem, "onCraftingMenuQuickCraft receives remaining");
        check(cOps.getField("lastOriginal").get(null) == stack, "onCraftingMenuQuickCraft receives original");
        check(cSlot.getField("directCalls").getInt(slot) == 0, "Slot.onQuickCraft replaced, not double-called");
    }

    public static void main(String[] args) throws Exception {
        Set<String> serverTargets = Mc264Hooks.targetClasses(true);
        Set<String> clientTargets = Mc264Hooks.targetClasses(false);
        check(serverTargets.size() == 164, "expected 164 dedicated-server target classes, got " + serverTargets.size());
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_NOTE_BLOCK, true), "server targets NoteBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DOOR_BLOCK, true), "server targets DoorBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TRAP_DOOR_BLOCK, true), "server targets TrapDoorBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_FENCE_GATE_BLOCK, true), "server targets FenceGateBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DOOR_BLOCK, false, false, false), "base client targets DoorBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TRAP_DOOR_BLOCK, false, false, false), "base client targets TrapDoorBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_FENCE_GATE_BLOCK, false, false, false), "base client targets FenceGateBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BLOCK_STATE_BASE, true), "server targets BlockStateBase");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_VEGETATION_BLOCK, true), "server targets VegetationBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SPAWNER_BLOCK_ENTITY, true), "server targets SpawnerBlockEntity");
        check(!Mc264Hooks.isTargetClass("net/minecraft/world/entity/vehicle/minecart/MinecartSpawner", true),
            "server does not target MinecartSpawner");
        check(!Mc264Hooks.isTargetClass("net/minecraft/world/entity/vehicle/minecart/MinecartSpawner", false),
            "client does not target MinecartSpawner");
        check(Mc264Hooks.targetClasses(false, false, false).size() == 265,
            "expected 265 base client target classes when agent=false, got "
                + Mc264Hooks.targetClasses(false, false, false).size());
        check(Mc264Hooks.targetClasses(false, true, false).size() == 266,
            "expected 266 client target classes when agent=true, headless=false, got "
                + Mc264Hooks.targetClasses(false, true, false).size());
        check(clientTargets.size() == 267, "expected 267 client target classes, got " + clientTargets.size());
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TAG_LOADER, true), "server targets TagLoader");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TAG_LOADER, false, false, false), "base client targets TagLoader");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_TAG_LOADER, true).stream().anyMatch(hook ->
            hook.methodName().equals("loadPendingTags")
                && hook.point() == ClassFileHooker.Point.REDIRECT_INVOKE
                && hook.targetOwner().equals(Mc264Hooks.RECIPE_CONDITIONS)
                && hook.targetName().equals("prepareTagReloadAndRecord")),
            "server hooks TagLoader.loadPendingTags redirectInvoke");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_REGISTRY_PENDING_REGISTRATION, true),
            "server targets RegistryLoadTask$PendingRegistration");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_REGISTRY_PENDING_REGISTRATION, false, false, false),
            "base client targets RegistryLoadTask$PendingRegistration");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_REGISTRY_PENDING_REGISTRATION, true).stream().anyMatch(hook ->
            hook.methodName().equals("loadFromResource")
                && hook.point() == ClassFileHooker.Point.REDIRECT_INVOKE
                && hook.targetOwner().equals(Mc264Hooks.RECIPE_CONDITIONS)
                && hook.targetName().equals("parseRegistryElement")),
            "server hooks RegistryLoadTask$PendingRegistration.loadFromResource redirectInvoke");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SPECIAL_MODEL_RENDERERS, false),
            "client targets SpecialModelRenderers");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SPECIAL_MODEL_RENDERERS, true),
            "server skips SpecialModelRenderers");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_HORSE, true), "server targets AbstractHorse");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATE_BUFFET_BIOME_LIST, true), "server skips CreateBuffetWorldScreen$BiomeList");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATE_BUFFET_BIOME_LIST, false), "client targets CreateBuffetWorldScreen$BiomeList");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SERVER_EXPLOSION, true), "server targets ServerExplosion");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_POI_TYPES, true), "server targets PoiTypes");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_GIVE_GIFT_TO_HERO, true), "server targets GiveGiftToHero");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_GIVE_GIFT_TO_HERO, false, false, false),
            "base client targets GiveGiftToHero");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_GIVE_GIFT_TO_HERO, true).stream().anyMatch(hook ->
            hook.methodName().equals("getLootTableToThrow")
                && hook.point() == ClassFileHooker.Point.TAIL_FILTER_RETURN
                && hook.targetOwner().equals(Mc264Hooks.VILLAGER_POI)
                && hook.targetName().equals("filterHeroGiftLootTable")),
            "server hooks GiveGiftToHero.getLootTableToThrow tailFilterReturn");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BLOCK_COLLISIONS, true), "server targets BlockCollisions");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BLOCK_COLLISIONS, false, false, false),
            "base client targets BlockCollisions");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_BLOCK_COLLISIONS, true).size() == 2,
            "BlockCollisions has 2 common hooks");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MOB, true), "server targets Mob");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_HORSE, true), "server targets AbstractHorse");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PISTON_STRUCTURE_RESOLVER, true), "server targets PistonStructureResolver");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_FLOWER_POT_BLOCK, true), "server targets FlowerPotBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_EFFECTS_IN_INVENTORY, false), "client targets EffectsInInventory");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_EFFECTS_IN_INVENTORY, true), "server skips EffectsInInventory");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_RECIPE_BOOK_COMPONENT, false), "client targets RecipeBookComponent");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_RECIPE_BOOK_COMPONENT, true), "server skips RecipeBookComponent");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_NOTE_BLOCK, true), "server targets NoteBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BLOCK_STATE_BASE, true), "server targets BlockStateBase");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_VEGETATION_BLOCK, true), "server targets VegetationBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ITEM, true), "server targets Item");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BREWING_STAND_BLOCK_ENTITY, true),
            "server targets BrewingStandBlockEntity");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BREWING_STAND_BLOCK_ENTITY, false, false, false),
            "base client targets BrewingStandBlockEntity");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_BREWING_STAND_BLOCK_ENTITY, true).stream().anyMatch(hook ->
            hook.methodName().equals("doBrew")
                && hook.point() == ClassFileHooker.Point.HEAD_VETO
                && hook.targetOwner().equals(Mc264Hooks.CUSTOM_BREWING)
                && hook.targetName().equals("onDoBrew")),
            "server hooks BrewingStandBlockEntity.doBrew headVeto");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CRAFTING_RECIPE, true), "server targets CraftingRecipe");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CRAFTING_RECIPE, false, false, false),
            "base client targets CraftingRecipe");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CRAFTING_RECIPE, true).stream().anyMatch(hook ->
            hook.methodName().equals("defaultCraftingReminder")
                && hook.point() == ClassFileHooker.Point.TAIL_FILTER_RETURN
                && hook.targetOwner().equals(Mc264Hooks.ITEM_PROPS)
                && hook.targetName().equals("filterDefaultCraftingRemainder")),
            "server hooks CraftingRecipe.defaultCraftingReminder tailFilterReturn");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CROSSBOW_ITEM, true), "server targets CrossbowItem");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_FISHING_HOOK, true), "server targets FishingHook");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SHEEP, true), "server targets Sheep");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MATCH_TOOL, true), "server targets MatchTool");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_EXPLOSION_DAMAGE_CALC, true), "server targets ExplosionDamageCalculator");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_WITHER_SKULL, true), "server targets WitherSkull");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_WITHER_BOSS, true), "server targets WitherBoss");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ENDER_DRAGON, true), "server targets EnderDragon");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BLOCK_COLORS, true), "server skips BlockColors");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BLOCK_COLORS, false), "client targets BlockColors");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_WORLD_DIMENSIONS, true), "server targets WorldDimensions");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_WORLD_DIMENSIONS, false, false, false),
            "base client targets WorldDimensions");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_WORLD_DIMENSIONS, true).size() == 1,
            "WorldDimensions has 1 common hook");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ENCHANTMENT, true), "server targets Enchantment");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ENCHANTMENT, true).size() == 6, "Enchantment has 6 common hooks");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_REDSTONE_WIRE_BLOCK, true), "server targets RedstoneWireBlock");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_REDSTONE_WIRE_BLOCK, false), "client targets RedstoneWireBlock");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_REDSTONE_WIRE_BLOCK, true).size() == 4,
            "RedstoneWireBlock has 4 common hooks");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_EXPERIMENTAL_REDSTONE_UTILS, true),
            "server targets ExperimentalRedstoneUtils");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_EXPERIMENTAL_REDSTONE_UTILS, true).size() == 1,
            "ExperimentalRedstoneUtils has 1 common hook");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_BIOME, true).size() == 2,
            "Biome has 2 common hooks on server (getGrassColor, getAttributes)");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_BIOME, false).size() == 2,
            "Biome has 2 common hooks on client (getGrassColor, getAttributes)");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_GUI_RENDER_STATE, true),
            "dedicated server skips GuiRenderState");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_GUI_RENDERER, true),
            "dedicated server skips GuiRenderer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MODEL_BLOCK_RENDERER, false, false, false),
            "base client targets ModelBlockRenderer");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MODEL_BLOCK_RENDERER, true),
            "dedicated server skips ModelBlockRenderer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SECTION_BUFFER_BUILDER, false, false, false),
            "base client targets SectionBufferBuilder");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SECTION_BUFFER_BUILDER, true),
            "dedicated server skips SectionBufferBuilder");
        testTerrainMaterialHooksSynthetic();
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SHADER_MANAGER, false, false, false),
            "base client targets ShaderManager");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SHADER_MANAGER, true),
            "dedicated server skips ShaderManager");
        testShaderManagerEndOfFrameHookSynthetic();
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ITEM_STACK, false, false, false),
            "base client targets ItemStack");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ITEM_STACK, true),
            "dedicated server targets ItemStack for common use-duration and durability hooks");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ITEM_STACK, true).stream().noneMatch(h ->
            h.targetOwner().equals(Mc264Hooks.TOOLTIP_BRIDGE) || h.targetOwner().equals(Mc264Hooks.ITEM_TOOLTIPS)),
            "dedicated server ItemStack hooks omit client tooltip hooks");
        for (boolean dedicated : new boolean[] { false, true }) {
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ITEM_STACK, dedicated, false, false).stream().anyMatch(h ->
                h.methodName().equals("onCraftedBy")
                    && h.methodDesc().equals("(Lnet/minecraft/world/entity/player/Player;I)V")
                    && h.point() == ClassFileHooker.Point.REDIRECT_INVOKE
                    && h.targetOwner().equals(Mc264Hooks.WORLD_OPS)
                    && h.targetName().equals("onItemStackCraftedBy")),
                "ItemStack.onCraftedBy redirects to onItemStackCraftedBy (dedicated=" + dedicated + ")");
            check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CRAFTING_MENU, dedicated, false, false),
                "targets CraftingMenu (dedicated=" + dedicated + ")");
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CRAFTING_MENU, dedicated, false, false).stream().anyMatch(h ->
                h.methodName().equals("quickMoveStack")
                    && h.point() == ClassFileHooker.Point.REDIRECT_INVOKE
                    && h.targetOwner().equals(Mc264Hooks.WORLD_OPS)
                    && h.targetName().equals("onCraftingMenuQuickCraft")),
                "CraftingMenu.quickMoveStack redirects to onCraftingMenuQuickCraft (dedicated=" + dedicated + ")");
        }
        testItemCraftedHooksSynthetic();
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ITEM_STACK, false, false, false).stream().anyMatch(h ->
            h.methodName().equals("addDetailsToTooltip")
                && h.point() == ClassFileHooker.Point.AFTER_INVOKE
                && h.targetOwner().equals(Mc264Hooks.ITEM_TOOLTIPS)
                && h.targetName().equals("onAfterAppendHoverText")),
            "client hooks ItemStack.addDetailsToTooltip after appendHoverText");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ITEM_STACK, false, false, false).stream().anyMatch(h ->
            h.methodName().equals("addDetailsToTooltip")
                && h.point() == ClassFileHooker.Point.BEFORE_INVOKE
                && h.targetOwner().equals(Mc264Hooks.ITEM_TOOLTIPS)
                && h.targetName().equals("onBeforeAdvancedTooltip")),
            "client hooks ItemStack.addDetailsToTooltip before TooltipFlag.isAdvanced");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_GUI, false, false, false).stream().anyMatch(h ->
            h.methodName().equals("extractRenderState")
                && h.point() == ClassFileHooker.Point.HEAD
                && h.targetOwner().equals(Mc264Hooks.ITEM_TOOLTIPS)
                && h.targetName().equals("onGuiExtractHead")),
            "client hooks Gui.extractRenderState HEAD with onGuiExtractHead");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SERVER_CONFIG_NET, true),
            "dedicated server targets ServerConfigurationPacketListenerImpl");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SERVER_CONFIG_NET, false),
            "client targets ServerConfigurationPacketListenerImpl for LAN guests");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_CONFIG_NET, false),
            "client targets ClientConfigurationPacketListenerImpl");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_CONFIG_NET, true),
            "dedicated server skips ClientConfigurationPacketListenerImpl");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SUGGESTION_BOX, false), "client targets SuggestionBox");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SUGGESTION_BOX, true), "dedicated server skips SuggestionBox");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SUGGESTION_BOX, false).stream().anyMatch(hook ->
            hook.methodName().equals("fromPacket")
                && hook.point() == ClassFileHooker.Point.AFTER_INVOKE
                && hook.targetOwner().equals(Mc264Hooks.CLIENT_COMMANDS)
                && hook.targetName().equals("onSuggestionBoxDispatcher")),
            "client hooks SuggestionBox.fromPacket afterInvoke");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SUGGESTION_BOX, false).stream().noneMatch(hook ->
            hook.methodName().equals("fromFullTree")),
            "client does not hook SuggestionBox.fromFullTree");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DEBUG_SCREEN_OVERLAY, false)
            && !Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DEBUG_SCREEN_OVERLAY, true), "DebugScreenOverlay client-only");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DEBUG_COLUMN, false)
            && !Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DEBUG_COLUMN, true), "DebugColumn client-only");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DEBUG_SCREEN_ENTRIES, false)
            && !Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DEBUG_SCREEN_ENTRIES, true), "DebugScreenEntries client-only");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PARTICLE_RESOURCES, false),
            "client targets ParticleResources");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PARTICLE_RESOURCES, true),
            "dedicated server skips ParticleResources");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SUBTITLE_OVERLAY, false),
            "client targets SubtitleOverlay");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SUBTITLE_OVERLAY, true),
            "dedicated server skips SubtitleOverlay");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DEBUG_SCREEN_ENTRY_LIST, false),
            "client targets DebugScreenEntryList");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DEBUG_SCREEN_ENTRY_LIST, true),
            "dedicated server skips DebugScreenEntryList");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_LOOT_TABLE, true), "server targets LootTable");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_LOOT_TABLE, false), "client targets LootTable");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MULTI_PLAYER_GAME_MODE, false), "client targets MultiPlayerGameMode");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MULTI_PLAYER_GAME_MODE, true), "dedicated server skips MultiPlayerGameMode");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_MULTI_PLAYER_GAME_MODE, false).stream()
                .anyMatch(h -> h.methodName().equals("useItem") && h.targetName().equals("overrideUseItemOn")),
            "blocked interaction also covers items used in the air");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_CONTAINER_SCREEN, false),
            "client targets AbstractContainerScreen");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_CONTAINER_SCREEN, true),
            "dedicated server skips AbstractContainerScreen");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_OPTIONS, false), "client targets Options");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_OPTIONS, true), "dedicated server skips Options");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_OPTIONS, false).stream()
                .noneMatch(h -> "<init>".equals(h.methodName())),
            "Options has no duplicate <init> keybind hook");
        for (String swapCls : List.of(
            Mc264Hooks.CLS_MAPPED_REGISTRY,
            Mc264Hooks.CLS_ID_MAPPER,
            Mc264Hooks.CLS_DATA_COMPONENT_INITIALIZERS,
            Mc264Hooks.CLS_STAT_TYPE,
            Mc264Hooks.CLS_CREATIVE_MODE_TABS
        )) {
            check(Mc264Hooks.isTargetClass(swapCls, true), "server targets " + swapCls);
            check(Mc264Hooks.isTargetClass(swapCls, false, false, false), "base client targets " + swapCls);
        }
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_FOOD_DATA, true), "server targets FoodData");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TADPOLE, true), "server targets Tadpole");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TADPOLE, false, false, false), "base client targets Tadpole");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ARMADILLO, true), "server targets Armadillo");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ARMADILLO, false, false, false), "base client targets Armadillo");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ZOMBIE_VILLAGER, true), "server targets ZombieVillager");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ZOMBIE_VILLAGER, false, false, false), "base client targets ZombieVillager");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CAMPFIRE_BLOCK_ENTITY, true), "server targets CampfireBlockEntity");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CAMPFIRE_BLOCK_ENTITY, false, false, false), "base client targets CampfireBlockEntity");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TRIAL_SPAWNER_STATE_DATA, true), "server targets TrialSpawnerStateData");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TRIAL_SPAWNER_STATE_DATA, false, false, false), "base client targets TrialSpawnerStateData");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_VILLAGER, true), "server targets AbstractVillager");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_VILLAGER, false, false, false), "base client targets AbstractVillager");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_VILLAGER, true), "server targets Villager");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_VILLAGER, false, false, false), "base client targets Villager");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MOB_EFFECT_INSTANCE, true), "server targets MobEffectInstance");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MOB_EFFECT_INSTANCE, false, false, false), "base client targets MobEffectInstance");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ITEM_DISPLAY, true), "server targets Display$ItemDisplay");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ITEM_DISPLAY, false, false, false), "base client targets Display$ItemDisplay");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BLOCK_DISPLAY, true), "server targets Display$BlockDisplay");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BLOCK_DISPLAY, false, false, false), "base client targets Display$BlockDisplay");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PALETTED_CONTAINER, true), "server targets PalettedContainer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PALETTED_CONTAINER, false, false, false),
            "base client targets PalettedContainer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_EXPERIENCE_ORB, true), "server targets ExperienceOrb");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_EXPERIENCE_ORB, true).size() == 4, "ExperienceOrb has 4 hooks");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_ENTITY_CALLBACKS, true).stream().anyMatch(h ->
            h.methodName().equals("onTrackingStart") && h.targetOwner().equals(Mc264Hooks.XP_ORB_BRIDGE)),
            "EntityCallbacks hooks onTrackingStart for XP_ORB_BRIDGE");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_ENTITY_CALLBACKS, true).stream().anyMatch(h ->
            h.methodName().equals("onTrackingEnd") && h.targetOwner().equals(Mc264Hooks.XP_ORB_BRIDGE)),
            "EntityCallbacks hooks onTrackingEnd for XP_ORB_BRIDGE");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ANVIL_MENU, true), "server targets AnvilMenu");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ANVIL_MENU, false, false, false), "base client targets AnvilMenu");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SIMPLE_CONTAINER, true), "server targets SimpleContainer");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_PLAYER, true).stream().anyMatch(h ->
            h.methodName().equals("canEat") && h.targetOwner().equals(Mc264Hooks.PLAYER_OPS)),
            "server hooks Player.canEat");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_FOG_RENDERER, false), "client targets FogRenderer");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_FOG_RENDERER, true), "dedicated server skips FogRenderer");
        for (String cls : List.of(
            Mc264Hooks.CLS_BOOTSTRAP,
            Mc264Hooks.CLS_ENTITY,
            Mc264Hooks.CLS_ENTITY_TYPE,
            Mc264Hooks.CLS_SUMMON_COMMAND,
            Mc264Hooks.CLS_SERVER_PLAYER,
            Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE,
            Mc264Hooks.CLS_SERVER_ENTITY,
            Mc264Hooks.CLS_BLOCK_ITEM,
            Mc264Hooks.CLS_PIGLIN_AI,
            Mc264Hooks.CLS_POWDER_SNOW_BLOCK,
            Mc264Hooks.CLS_ITEM_ENTITY,
            Mc264Hooks.CLS_NODE_EVALUATOR,
            Mc264Hooks.CLS_ABSTRACT_THROWN_POTION,
            Mc264Hooks.CLS_APPLY_BONUS_COUNT,
            Mc264Hooks.CLS_ENCHANTED_COUNT_INCREASE,
            Mc264Hooks.CLS_DISPENSER_BLOCK,
            Mc264Hooks.CLS_SERVER_PLACE_RECIPE,
            Mc264Hooks.CLS_TAG_LOADER,
            Mc264Hooks.CLS_REGISTRY_PENDING_REGISTRATION,
            Mc264Hooks.CLS_ENTITY_STORAGE,
            Mc264Hooks.CLS_SERVER_ENTITY_CALLBACKS,
            Mc264Hooks.CLS_ORE_FEATURE,
            Mc264Hooks.CLS_STRUCTURE_TEMPLATE_POOL,
            Mc264Hooks.CLS_STRUCTURE_PROCESSOR_LIST,
            Mc264Hooks.CLS_JIGSAW_PLACER,
            Mc264Hooks.CLS_MULTI_NOISE_BIOME_SOURCE,
            Mc264Hooks.CLS_BIOME_SOURCE,
            Mc264Hooks.CLS_CHUNK_GENERATOR,
            Mc264Hooks.CLS_SEQUENCE_RULE,
            Mc264Hooks.CLS_MATERIAL_RULE_HOLDER,
            Mc264Hooks.CLS_NOISE_GENERATOR_SETTINGS,
            Mc264Hooks.CLS_BIOME_GENERATION_SETTINGS,
            Mc264Hooks.CLS_TEMPLATE_STRUCTURE_PIECE,
            Mc264Hooks.CLS_BEACON_BLOCK_ENTITY,
            Mc264Hooks.CLS_EAT_BLOCK_GOAL,
            Mc264Hooks.CLS_NETHERRACK_BLOCK,
            Mc264Hooks.CLS_BIOME
        )) {
            check(Mc264Hooks.isTargetClass(cls, true), "server targets " + cls);
            check(Mc264Hooks.isTargetClass(cls, false), "client targets " + cls);
        }
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_HUD, false), "client targets Hud");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_HUD, true), "dedicated server skips Hud");
        testHudPerBarSuppressHooks();
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CHAT_COMPONENT, false), "client targets ChatComponent");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CHAT_COMPONENT, true), "dedicated server skips ChatComponent");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CHAT_LISTENER, false), "client targets ChatListener");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CHAT_LISTENER, true), "dedicated server skips ChatListener");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BOSS_HEALTH_OVERLAY, false), "client targets BossHealthOverlay");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BOSS_HEALTH_OVERLAY, true), "dedicated server skips BossHealthOverlay");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER_TAB_OVERLAY, false), "client targets PlayerTabOverlay");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER_TAB_OVERLAY, true), "dedicated server skips PlayerTabOverlay");
        for (String poseCls : List.of(
            Mc264Hooks.CLS_LIVING_ENTITY_RENDER_STATE,
            Mc264Hooks.CLS_LIVING_ENTITY_RENDERER,
            Mc264Hooks.CLS_AVATAR_RENDERER,
            Mc264Hooks.CLS_FIRST_PERSON_HANDS_STATE,
            Mc264Hooks.CLS_LEAVES_BLOCK,
            Mc264Hooks.CLS_WEATHER_EFFECT_RENDERER,
            Mc264Hooks.CLS_SKY_RENDERER,
            Mc264Hooks.CLS_ATMOSPHERIC_FOG_ENV,
            Mc264Hooks.CLS_PARTICLE_ENGINE,
            Mc264Hooks.CLS_FLUID_STATE_MODEL_SET,
            Mc264Hooks.CLS_ABSTRACT_MOUNT_INVENTORY_SCREEN,
            Mc264Hooks.CLS_CHAT_SCREEN,
            Mc264Hooks.CLS_MODEL_FEATURE_RENDERER,
            Mc264Hooks.CLS_BANNER_RENDERER,
            Mc264Hooks.CLS_BLOCK_ENTITY_RENDER_DISPATCHER,
            Mc264Hooks.CLS_ITEM_IN_HAND_LAYER,
            Mc264Hooks.CLS_PLAYER_ITEM_IN_HAND_LAYER,
            Mc264Hooks.CLS_BLOCK_ENTITY_RENDER_STATE,
            Mc264Hooks.CLS_CHEST_RENDERER,
            Mc264Hooks.CLS_SHULKER_BOX_RENDERER
        )) {
            check(Mc264Hooks.isTargetClass(poseCls, false, false, false), "base client targets " + poseCls);
            check(!Mc264Hooks.isTargetClass(poseCls, true), "dedicated server skips " + poseCls);
        }
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_RECIPE_BOOK, false), "client targets ClientRecipeBook");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_RECIPE_BOOK, true), "dedicated server skips ClientRecipeBook");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, false), "client targets ClientPacketListener");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, true), "dedicated server skips ClientPacketListener");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_RECIPE_BOOK, false).stream().anyMatch(hook ->
            hook.methodName().equals("rebuildCollections")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetName().equals("onClientRecipeBookChanged")),
            "client hooks ClientRecipeBook.rebuildCollections tail");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, false).stream().anyMatch(hook ->
            hook.methodName().equals("sendCommand")
                && hook.methodDesc().equals("(Ljava/lang/String;)V")
                && hook.point() == ClassFileHooker.Point.HEAD_VETO
                && hook.targetName().equals("onClientSendCommand")
                && hook.targetDesc().equals("(Ljava/lang/String;)Z")),
            "client hooks ClientPacketListener.sendCommand headVeto");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, false).stream().noneMatch(hook ->
            hook.methodName().equals("sendUnattendedCommand")),
            "client does not hook sendUnattendedCommand before vanilla confirmation");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, true).isEmpty(),
            "dedicated server has no ClientPacketListener hooks");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, false).stream().anyMatch(hook ->
            hook.methodName().equals("handleUpdateTags")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetName().equals("onClientTagsUpdated")),
            "client hooks ClientPacketListener.handleUpdateTags tail");
        for (String handler : List.of("handlePlayerInfoUpdate", "handlePlayerInfoRemove", "handleSetPlayerTeamPacket", "handleTabListCustomisation")) {
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, false).stream().anyMatch(hook ->
                hook.methodName().equals(handler)
                    && hook.point() == ClassFileHooker.Point.TAIL
                    && hook.targetName().startsWith("onPlayerTab")),
                "client hooks ClientPacketListener." + handler + " tail");
        }
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, false).stream().anyMatch(hook ->
            hook.methodName().equals("handleLogin")
                && hook.methodDesc().equals("(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetOwner().equals(Mc264Hooks.WORLD_IDENTITY_CLIENT)
                && hook.targetName().equals("onClientLogin")),
            "client hooks ClientPacketListener.handleLogin tail");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, false).stream().anyMatch(hook ->
            hook.methodName().equals("handleRespawn")
                && hook.methodDesc().equals("(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetOwner().equals(Mc264Hooks.WORLD_IDENTITY_CLIENT)
                && hook.targetName().equals("onClientRespawn")),
            "client hooks ClientPacketListener.handleRespawn tail");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, false).stream().anyMatch(hook ->
            hook.methodName().equals("handleEntityEvent")
                && hook.methodDesc().equals("(Lnet/minecraft/network/protocol/game/ClientboundEntityEventPacket;)V")
                && hook.point() == ClassFileHooker.Point.AFTER_INVOKE
                && hook.targetOwner().equals(Mc264Hooks.CLIENT_PARTICLES)
                && hook.targetName().equals("onClientEntityEvent")),
            "client hooks ClientPacketListener.handleEntityEvent after ensureRunningOnSameThread");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, false).stream().anyMatch(hook ->
            hook.methodName().equals("handleSoundEvent")
                && hook.methodDesc().equals("(Lnet/minecraft/network/protocol/game/ClientboundSoundPacket;)V")
                && hook.point() == ClassFileHooker.Point.AFTER_INVOKE
                && hook.targetOwner().equals(Mc264Hooks.CLIENT_PARTICLES)
                && hook.targetName().equals("onClientSoundEvent")),
            "client hooks ClientPacketListener.handleSoundEvent after ensureRunningOnSameThread");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER, false).stream().anyMatch(hook ->
            hook.methodName().equals("handleSoundEntityEvent")
                && hook.methodDesc().equals("(Lnet/minecraft/network/protocol/game/ClientboundSoundEntityPacket;)V")
                && hook.point() == ClassFileHooker.Point.AFTER_INVOKE
                && hook.targetOwner().equals(Mc264Hooks.CLIENT_PARTICLES)
                && hook.targetName().equals("onClientSoundEntityEvent")),
            "client hooks ClientPacketListener.handleSoundEntityEvent after ensureRunningOnSameThread");
        testHudAndBlockChangeMirrors();
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_LEVEL_RENDERER, false), "client targets LevelRenderer");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_LEVEL_RENDERER, true), "dedicated server skips LevelRenderer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_LEVEL_EXTRACTOR, false), "client targets LevelExtractor");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_LEVEL_EXTRACTOR, true), "dedicated server skips LevelExtractor");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_RENDER_SYSTEM, false), "client targets RenderSystem");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_RENDER_SYSTEM, true), "dedicated server skips RenderSystem");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TEXTURE_ATLAS, false), "client targets TextureAtlas");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TEXTURE_ATLAS, true), "dedicated server skips TextureAtlas");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SPRITE_CONTENTS, false), "client targets SpriteContents");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SPRITE_CONTENTS, true), "dedicated server skips SpriteContents");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MODEL_MANAGER, false), "client targets ModelManager");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MODEL_MANAGER, true), "dedicated server skips ModelManager");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SPRITE_CONTENTS, false).stream().anyMatch(hook ->
            hook.methodName().equals("uploadFirstFrame")
                && hook.methodDesc().equals("(Lcom/mojang/renderpearl/api/textures/GpuTexture;I)V")
                && hook.point() == ClassFileHooker.Point.HEAD
                && hook.targetOwner().equals(Mc264Hooks.BLOCK_APPEARANCE)
                && hook.targetName().equals("onSpriteUploadFirstFrame")),
            "client hooks SpriteContents.uploadFirstFrame head");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SPRITE_CONTENTS, false).stream().anyMatch(hook ->
            hook.methodName().equals("createAnimationState")
                && hook.methodDesc().equals("(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;I)Lnet/minecraft/client/renderer/texture/SpriteContents$AnimationState;")
                && hook.point() == ClassFileHooker.Point.HEAD
                && hook.targetOwner().equals(Mc264Hooks.BLOCK_APPEARANCE)
                && hook.targetName().equals("onSpriteCreateAnimationState")),
            "client hooks SpriteContents.createAnimationState head");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_MODEL_MANAGER, false).stream().anyMatch(hook ->
            hook.methodName().equals("apply")
                && hook.methodDesc().equals("(Lnet/minecraft/client/resources/model/ModelManager$ReloadState;)V")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetOwner().equals(Mc264Hooks.BLOCK_APPEARANCE)
                && hook.targetName().equals("onModelManagerApply")),
            "client hooks ModelManager.apply tail");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_MINECRAFT, false).stream().anyMatch(hook ->
            hook.methodName().equals("onResourceLoadFinished")
                && hook.methodDesc().equals("(Lnet/minecraft/client/GameLoadCookie;)V")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetOwner().equals(Mc264Hooks.BLOCK_APPEARANCE)
                && hook.targetName().equals("onResourceLoadFinished")),
            "client hooks Minecraft.onResourceLoadFinished tail");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SERVER_GAME_NET, true), "server targets ServerGamePacketListenerImpl");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SERVER_GAME_NET, false), "client targets ServerGamePacketListenerImpl");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATIVE_MODE_TAB, true), "server targets CreativeModeTab");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATIVE_MODE_TAB, false), "client targets CreativeModeTab");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATIVE_SCREEN, false), "client targets CreativeModeInventoryScreen");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CREATIVE_SCREEN, true), "dedicated server skips CreativeModeInventoryScreen");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DYNAMIC_ATLAS_ALLOCATOR, false), "client targets DynamicAtlasAllocator");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DYNAMIC_ATLAS_ALLOCATOR, true), "dedicated server skips DynamicAtlasAllocator");
        for (String ttCls : List.of(
            Mc264Hooks.CLS_DEFAULT_TOOLTIP_POSITIONER,
            Mc264Hooks.CLS_MENU_TOOLTIP_POSITIONER
        )) {
            check(Mc264Hooks.isTargetClass(ttCls, false, false, false), "base client targets " + ttCls);
            check(!Mc264Hooks.isTargetClass(ttCls, true), "dedicated server skips " + ttCls);
            check(Mc264Hooks.hooksFor(ttCls, false, false, false).stream().anyMatch(h ->
                h.methodName().equals("positionTooltip")
                    && h.methodDesc().equals(Mc264Hooks.DESC_POSITION_TOOLTIP)
                    && h.point() == ClassFileHooker.Point.HEAD_FILTER_INT_ARG0
                    && h.targetOwner().equals(Mc264Hooks.BRIDGE)
                    && h.targetName().equals("clampTooltipScreenWidth")
                    && h.targetDesc().equals("(I)I")),
                "client hooks " + ttCls + ".positionTooltip with clampTooltipScreenWidth");
        }
        testTooltipScreenWidthClampHooks();
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TOAST_MANAGER, false, false, false),
            "base client targets ToastManager");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TOAST_MANAGER, true),
            "dedicated server skips ToastManager");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_TOAST_MANAGER, false, false, false).stream().anyMatch(h ->
            h.methodName().equals("extractRenderState")
                && h.methodDesc().equals(Mc264Hooks.DESC_TOAST_EXTRACT)
                && h.point() == ClassFileHooker.Point.AFTER_INVOKE
                && h.targetOwner().equals(Mc264Hooks.BRIDGE)
                && h.targetName().equals("clampToastRightX")
                && h.targetDesc().equals("(I)I")),
            "client hooks ToastManager.extractRenderState guiWidth() with clampToastRightX");
        testToastManagerRightXClampHook();
        for (String internal : serverTargets) {
            for (ClassFileHooker.Hook h : Mc264Hooks.hooksFor(internal, true)) {
                check(!Mc264Hooks.CREATIVE_TAB_PAGES.equals(h.targetOwner()),
                    "dedicated server hook must not target CreativeTabPages: " + internal + "." + h.methodName());
                check(!Mc264Hooks.SCREEN_TEXT.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264ScreenText: " + internal + "." + h.methodName());
                check(!Mc264Hooks.CONTAINER_SCREEN.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264ContainerScreen: " + internal + "." + h.methodName());
                check(!Mc264Hooks.HUD_PHASES.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264HudPhases: " + internal + "." + h.methodName());
                check(!Mc264Hooks.DETACHED_CAM.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264DetachedCamera: " + internal + "." + h.methodName());
                check(!Mc264Hooks.ITEM_TOOLTIPS.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264ItemTooltips: " + internal + "." + h.methodName());
                check(!Mc264Hooks.DEBUG_SCREEN.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264DebugScreen: " + internal + "." + h.methodName());
                check(!Mc264Hooks.WEARABLES.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264Wearables: " + internal + "." + h.methodName());
                check(!Mc264Hooks.HELD_ITEM_TINT.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264HeldItemTint: " + internal + "." + h.methodName());
                check(!Mc264Hooks.CLIENT_PARTICLES.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264ClientParticles: " + internal + "." + h.methodName());
                check(!Mc264Hooks.WEATHER_CTRL.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264WeatherControl: " + internal + "." + h.methodName());
                check(!Mc264Hooks.FLUIDS_CLIENT.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264FluidsClient: " + internal + "." + h.methodName());
                check(!Mc264Hooks.TERRAIN_MATERIAL.equals(h.targetOwner()),
                    "dedicated server hook must not target TerrainMaterialClassifier: " + internal + "." + h.methodName());
                check(!Mc264Hooks.TERRAIN_SUBDIV.equals(h.targetOwner()),
                    "dedicated server hook must not target TerrainStrandSubdivider: " + internal + "." + h.methodName());
                check(!Mc264Hooks.ENTITY_TRAITS_CLIENT.equals(h.targetOwner()),
                    "dedicated server hook must not target Mc264EntityTraitsClient: " + internal + "." + h.methodName());
                check(!"clampTooltipScreenWidth".equals(h.targetName()),
                    "dedicated server hook must not target clampTooltipScreenWidth: " + internal + "." + h.methodName());
                check(!"clampToastRightX".equals(h.targetName()),
                    "dedicated server hook must not target clampToastRightX: " + internal + "." + h.methodName());
            }
        }
        testCreativeTabPageLayoutAndMultiClotRebase();
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER, true), "server targets Player");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER, false), "client targets Player");
        check(HostCoreRuntime.EV_FLAG_ENTITY_INTERACT == (1 << 5), "EV_FLAG_ENTITY_INTERACT is bit 5");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_LEVEL_CHUNK, true), "server targets LevelChunk");
        for (boolean dedi : new boolean[] { true, false }) {
            List<ClassFileHooker.Hook> lcHooks = Mc264Hooks.hooksFor(Mc264Hooks.CLS_LEVEL_CHUNK, dedi);
            check(lcHooks.stream().anyMatch(h ->
                h.methodName().equals("<init>")
                    && h.methodDesc().equals("(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V")
                    && h.point() == ClassFileHooker.Point.TAIL
                    && h.targetName().equals("onLevelChunkPromoted")),
                "LevelChunk ProtoChunk <init> tail hook present (dedi=" + dedi + ")");
            check(lcHooks.stream().anyMatch(h ->
                h.methodName().equals("setUnsavedListener")
                    && h.methodDesc().equals("(Lnet/minecraft/world/level/chunk/LevelChunk$UnsavedListener;)V")
                    && h.point() == ClassFileHooker.Point.TAIL
                    && h.targetName().equals("onLevelChunkUnsavedListenerSet")),
                "LevelChunk.setUnsavedListener tail hook present (dedi=" + dedi + ")");
            check(lcHooks.stream().anyMatch(h ->
                h.methodName().equals("setBlockState")
                    && h.point() == ClassFileHooker.Point.BEFORE_INVOKE
                    && h.targetOwner().equals(Mc264Hooks.ADAPTER)
                    && h.targetName().equals("onBeforeLevelChunkSetBlock")),
                "LevelChunk.setBlockState snapshots before section write (dedi=" + dedi + ")");
            check(lcHooks.stream().anyMatch(h ->
                h.methodName().equals("setBlockState")
                    && h.point() == ClassFileHooker.Point.AFTER_INVOKE
                    && h.targetName().equals("onBlockSet")),
                "LevelChunk.setBlockState reports the block right after the section (dedi=" + dedi + ")");
        }
        check(HostAbi.isHookWired(Long.numberOfTrailingZeros(HostAbi.HOOK_CHUNK_GEN)), "HOOK_CHUNK_GEN marked wired");
        check(HostAbi.isHookWired(Long.numberOfTrailingZeros(HostAbi.HOOK_ENTITY_TICK)), "HOOK_ENTITY_TICK marked wired");
        check("marrow.world_seed".equals(HostCoreRuntime.CFG_WORLD_SEED), "world seed config key");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BLOCK_ENTITY, true), "server targets BlockEntity");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BLOCK_ENTITY, false), "client targets BlockEntity");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_LEVEL_CHUNK, true).stream().anyMatch(hook ->
            hook.methodName().equals("setBlockEntity")
                && hook.point() == ClassFileHooker.Point.AFTER_INVOKE
                && hook.targetName().equals("onLevelChunkSetBlockEntity")),
            "server hooks LevelChunk.setBlockEntity after Map.put");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_LEVEL_CHUNK, true).stream().anyMatch(hook ->
            hook.methodName().equals("removeBlockEntity")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetName().equals("onLevelChunkRemoveBlockEntity")),
            "server hooks LevelChunk.removeBlockEntity tail");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_BLOCK_ENTITY, true).stream().anyMatch(hook ->
            hook.methodName().equals("setChanged")
                && hook.methodDesc().equals("(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetName().equals("onBlockEntityChanged")),
            "server hooks static BlockEntity.setChanged(Level, BlockPos, BlockState) tail");
        for (boolean ded : new boolean[] { true, false }) {
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_LEVEL_CHUNK, ded).stream().anyMatch(hook ->
                hook.methodName().equals("clearAllBlockEntities")
                    && hook.methodDesc().equals("()V")
                    && hook.point() == ClassFileHooker.Point.TAIL
                    && hook.targetName().equals("onLevelChunkClearBlockEntities")),
                "hooks LevelChunk.clearAllBlockEntities tail (ded=" + ded + ")");
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_BLOCK_ENTITY, ded).stream().anyMatch(hook ->
                hook.methodName().equals("loadWithComponents")
                    && hook.methodDesc().equals("(Lnet/minecraft/world/level/storage/ValueInput;)V")
                    && hook.point() == ClassFileHooker.Point.TAIL
                    && hook.targetName().equals("onBlockEntityLoaded")),
                "hooks BlockEntity.loadWithComponents tail (ded=" + ded + ")");
            for (var entry : CONTAINER_MIRROR_HOOKS.entrySet()) {
                String cls = entry.getKey();
                check(Mc264Hooks.isTargetClass(cls, ded), "targets " + cls + " (ded=" + ded + ")");
                List<ClassFileHooker.Hook> hooks = Mc264Hooks.hooksFor(cls, ded);
                for (String[] sig : entry.getValue()) {
                    check(hooks.stream().anyMatch(hook ->
                        hook.methodName().equals(sig[0])
                            && hook.methodDesc().equals(sig[1])
                            && hook.point() == ClassFileHooker.Point.TAIL
                            && hook.targetOwner().equals(Mc264Hooks.ADAPTER)
                            && hook.targetName().equals("onContainerBlockEntityChanged")
                            && hook.targetDesc().equals(Mc264Hooks.DESC_CONTAINER_CHANGED)),
                        "hooks " + cls + "." + sig[0] + sig[1] + " tail (ded=" + ded + ")");
                }
            }
        }
        testContainerMirrorHooksSynthetic();
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE, true).stream().anyMatch(hook ->
            hook.methodName().equals("destroyBlock")
                && hook.point() == ClassFileHooker.Point.HEAD_VETO
                && hook.targetName().equals("onBeforeDestroyBlock")),
            "server hooks ServerPlayerGameMode.destroyBlock headVeto");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE, true).stream().anyMatch(hook ->
            hook.methodName().equals("destroyBlock")
                && hook.point() == ClassFileHooker.Point.FINALLY
                && hook.targetName().equals("onAfterDestroyBlock")),
            "server hooks ServerPlayerGameMode.destroyBlock exit (FINALLY)");
        for (boolean dedi : new boolean[] { true, false }) {
            List<ClassFileHooker.Hook> biHooks = Mc264Hooks.hooksFor(Mc264Hooks.CLS_BLOCK_ITEM, dedi);
            check(biHooks.stream().anyMatch(hook ->
                hook.methodName().equals("place")
                    && hook.point() == ClassFileHooker.Point.HEAD
                    && hook.targetOwner().equals(Mc264Hooks.ADAPTER)
                    && hook.targetName().equals("onEnterBlockItemPlace")),
                "BlockItem.place HEAD onEnterBlockItemPlace (dedi=" + dedi + ")");
            check(biHooks.stream().anyMatch(hook ->
                hook.methodName().equals("place")
                    && hook.point() == ClassFileHooker.Point.BEFORE_INVOKE
                    && hook.targetOwner().equals(Mc264Hooks.ADAPTER)
                    && hook.targetName().equals("onBeforeBlockItemPlaceBlock")),
                "BlockItem.place BEFORE_INVOKE onBeforeBlockItemPlaceBlock (dedi=" + dedi + ")");
            check(biHooks.stream().anyMatch(hook ->
                hook.methodName().equals("place")
                    && hook.point() == ClassFileHooker.Point.REDIRECT_INVOKE
                    && hook.targetOwner().equals(Mc264Hooks.ADAPTER)
                    && hook.targetName().equals("onBlockItemSetPlacedBy")),
                "BlockItem.place redirectInvoke on Block.setPlacedBy (dedi=" + dedi + ")");
            check(biHooks.stream().anyMatch(hook ->
                hook.methodName().equals("place")
                    && hook.point() == ClassFileHooker.Point.FINALLY
                    && hook.targetOwner().equals(Mc264Hooks.ADAPTER)
                    && hook.targetName().equals("onExitBlockItemPlace")),
                "BlockItem.place FINALLY onExitBlockItemPlace (dedi=" + dedi + ")");
        }
        // patchBlockItemPlaceCancel fails closed when Block.setPlacedBy is absent.
        {
            byte[] noSpb = ClassFile.of().build(ClassDesc.ofInternalName(Mc264Hooks.CLS_BLOCK_ITEM), cb ->
                cb.withFlags(ClassFile.ACC_PUBLIC).withMethodBody(
                    "place",
                    MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;"),
                    ClassFile.ACC_PUBLIC,
                    c -> c.aconst_null().areturn()));
            boolean threw = false;
            try {
                Mc264Hooks.patchBlockItemPlaceCancel(noSpb, null);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            check(threw, "patchBlockItemPlaceCancel rejects BlockItem.place without Block.setPlacedBy");
        }
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER, true).stream().anyMatch(hook ->
            hook.methodName().equals("die")
                && hook.point() == ClassFileHooker.Point.HEAD
                && hook.targetName().equals("onServerPlayerDie")),
            "server hooks ServerPlayer.die head");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER, true).stream().anyMatch(hook ->
            hook.methodName().equals("die")
                && hook.point() == ClassFileHooker.Point.HEAD
                && hook.targetName().equals("onPlayerDeath")),
            "server hooks ServerPlayer.die head with onPlayerDeath");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER, true).stream().anyMatch(hook ->
            hook.methodName().equals("die")
                && hook.point() == ClassFileHooker.Point.FINALLY
                && hook.targetName().equals("onAfterPlayerDeath")),
            "server hooks ServerPlayer.die exit (FINALLY) with onAfterPlayerDeath");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER, true).stream().anyMatch(hook ->
            hook.methodName().equals("initMenu")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetName().equals("onServerPlayerInitMenu")),
            "server hooks ServerPlayer.initMenu tail with onServerPlayerInitMenu");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER, true).stream().anyMatch(hook ->
            hook.methodName().equals("doCloseContainer")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetName().equals("onServerPlayerCloseContainer")),
            "server hooks ServerPlayer.doCloseContainer tail with onServerPlayerCloseContainer");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE, true).stream().anyMatch(hook ->
            hook.methodName().equals("useItemOn")
                && hook.point() == ClassFileHooker.Point.REDIRECT_INVOKE
                && hook.targetName().equals("onBlockStateUseItemOn")),
            "server hooks ServerPlayerGameMode.useItemOn BlockState.useItemOn redirect");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE, true).stream().anyMatch(hook ->
            hook.methodName().equals("useItemOn")
                && hook.point() == ClassFileHooker.Point.REDIRECT_INVOKE
                && hook.targetName().equals("onBlockStateUseWithoutItem")),
            "server hooks ServerPlayerGameMode.useItemOn BlockState.useWithoutItem redirect");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE, true).stream().anyMatch(hook ->
            hook.methodName().equals("useItemOn")
                && hook.point() == ClassFileHooker.Point.FINALLY
                && hook.targetName().equals("onAfterUseItemOn")),
            "server hooks ServerPlayerGameMode.useItemOn exit (FINALLY) with onAfterUseItemOn");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_LIVING_ENTITY, true).stream().anyMatch(hook ->
            hook.methodName().equals("dropAllDeathLoot")
                && hook.point() == ClassFileHooker.Point.HEAD_VETO
                && hook.targetName().equals("shouldSuppressDeathLoot")),
            "server hooks LivingEntity.dropAllDeathLoot headVeto with shouldSuppressDeathLoot");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_DEDICATED_SERVER, true).stream().anyMatch(hook ->
            hook.methodName().equals("isUnderSpawnProtection")
                && hook.point() == ClassFileHooker.Point.HEAD_VETO
                && hook.targetName().equals("shouldBypassSpawnProtection")),
            "server hooks DedicatedServer.isUnderSpawnProtection headVeto");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_END_PLATFORM_FEATURE, true).stream().anyMatch(hook ->
            hook.methodName().equals("createEndPlatform")
                && hook.point() == ClassFileHooker.Point.REDIRECT_INVOKE
                && hook.targetName().equals("shouldSkipEndPlatformReplace")),
            "server hooks EndPlatformFeature.createEndPlatform redirectInvoke");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_PLAYER_LIST, true).stream().anyMatch(hook ->
            hook.methodName().equals("respawn")
                && hook.point() == ClassFileHooker.Point.TAIL_FILTER_RETURN
                && hook.targetName().equals("onPlayerRespawn")),
            "server hooks PlayerList.respawn tailFilterReturn with onPlayerRespawn");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_ENTITY, true).stream().anyMatch(hook ->
            hook.methodName().equals("addPairing")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetName().equals("onEntityTrackStart")),
            "server hooks ServerEntity.addPairing tail with onEntityTrackStart");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER_ENTITY, true).stream().anyMatch(hook ->
            hook.methodName().equals("removePairing")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetName().equals("onEntityTrackStop")),
            "server hooks ServerEntity.removePairing tail with onEntityTrackStop");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER, true).stream().anyMatch(hook ->
            hook.methodName().equals("stopServer")
                && hook.point() == ClassFileHooker.Point.HEAD
                && hook.targetName().equals("onBeforeServerStop")),
            "server hooks MinecraftServer.stopServer head with onBeforeServerStop");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SERVER, true).stream().anyMatch(hook ->
            hook.methodName().equals("stopServer")
                && hook.point() == ClassFileHooker.Point.FINALLY
                && hook.targetName().equals("onServerStop")),
            "server hooks MinecraftServer.stopServer exit (FINALLY) with onServerStop");
        check(HostCoreAgent.Boot.class.getName().replace('.', '/').equals(Mc264Hooks.AGENT_BOOT),
            "AGENT_BOOT names HostCoreAgent.Boot");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_MAIN, true),
            "dedicated server skips client.main.Main");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_MAIN, true).isEmpty(),
            "dedicated server has no hooks for client.main.Main");
        for (boolean dedicated : new boolean[] { true, false }) {
            String mainClass = dedicated ? Mc264Hooks.CLS_SERVER_MAIN : Mc264Hooks.CLS_CLIENT_MAIN;
            check(Mc264Hooks.hooksFor(mainClass, dedicated).stream().anyMatch(hook ->
                hook.methodName().equals("main")
                    && hook.methodDesc().equals("([Ljava/lang/String;)V")
                    && hook.point() == ClassFileHooker.Point.REDIRECT_INVOKE
                    && hook.targetOwner().equals(Mc264Hooks.AGENT_BOOT)
                    && hook.targetName().equals("addGameShutdownHook")
                    && hook.targetDesc().equals("(Ljava/lang/Runtime;Ljava/lang/Thread;)V")),
                mainClass + ".main redirects addShutdownHook to addGameShutdownHook");
        }
        testFinallyHookRunsOnReturnAndThrowNotVeto();
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SERVER_CHUNK_CACHE, true), "server targets ServerChunkCache");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CHUNK_MAP, true), "server targets ChunkMap");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_LEVEL, false), "client targets ClientLevel");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_LEVEL, true), "dedicated server skips ClientLevel");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_LEVEL, false, false, false).size() == 17,
            "ClientLevel has 17 client hooks (incl. block-ack prediction, mimic particle, particle-filter, weather, held-item tint prune, and sky-override hooks)");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_LEVEL, true, false, false).isEmpty(),
            "dedicated server has 0 ClientLevel hooks");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_WEATHER_EFFECT_RENDERER, false, false, false).size() == 5,
            "WeatherEffectRenderer has 5 client hooks (extractRenderState head/tail/rain, prepare head, uploadVertexBuffer head)");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_WEATHER_EFFECT_RENDERER, true, false, false).isEmpty(),
            "dedicated server has 0 WeatherEffectRenderer hooks");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SKY_RENDERER, false, false, false).size() == 1,
            "SkyRenderer has 1 client hook (extractRenderState rain redirect)");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_SKY_RENDERER, true, false, false).isEmpty(),
            "dedicated server has 0 SkyRenderer hooks");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ATMOSPHERIC_FOG_ENV, false, false, false).size() == 3,
            "AtmosphericFogEnvironment has 3 client hooks (getBaseColor rain/thunder, updateRainFogState rain)");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_ATMOSPHERIC_FOG_ENV, true, false, false).isEmpty(),
            "dedicated server has 0 AtmosphericFogEnvironment hooks");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_CHUNK_CACHE, false), "client targets ClientChunkCache");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CLIENT_CHUNK_CACHE, true), "dedicated server skips ClientChunkCache");
        for (String method : List.of("updateViewRadius", "updateViewCenter")) {
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_CHUNK_CACHE, false).stream().anyMatch(hook ->
                hook.methodName().equals(method)
                    && hook.point() == ClassFileHooker.Point.TAIL
                    && hook.targetName().equals("onClientViewChanged")),
                "client looks for lost chunks after " + method);
        }
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_CHUNK_CACHE, false).stream().anyMatch(hook ->
            hook.methodName().equals("replaceBiomes")
                && hook.methodDesc().equals("(IILnet/minecraft/network/FriendlyByteBuf;)V")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetName().equals("onClientBiomesReplaced")),
            "client hooks ClientChunkCache.replaceBiomes tail");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CHUNK_MAP, true).stream().anyMatch(hook ->
            hook.methodName().equals("resendBiomesForChunks")
                && hook.methodDesc().equals("(Ljava/util/List;)V")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetName().equals("onServerBiomesChanged")),
            "server hooks ChunkMap.resendBiomesForChunks tail");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_CHUNK_MAP, true).stream().anyMatch(hook ->
            hook.methodName().equals("<init>")
                && hook.methodDesc().equals("(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lcom/mojang/datafixers/DataFixer;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;Ljava/util/concurrent/Executor;Lnet/minecraft/util/thread/BlockableEventLoop;Lnet/minecraft/world/level/chunk/LightChunkGetter;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/entity/ChunkStatusUpdateListener;Lnet/minecraft/world/level/TicketStorage;IZ)V")
                && hook.point() == ClassFileHooker.Point.TAIL
                && hook.targetOwner().equals(Mc264Hooks.WORLD_QUERY)
                && hook.targetName().equals("onChunkMapInit")),
            "server hooks ChunkMap.<init> tail with Mc264WorldQuery.onChunkMapInit");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_COMMANDS, true).stream()
            .map(ClassFileHooker.Hook::methodName).toList().equals(List.of("performCommand", "registerVanillaCommands")),
            "commands are caught once, where typed, console and command block commands meet");
        testChunkIngestEncoderAndQueue();
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_CONTAINER_MENU, false), "client targets AbstractContainerMenu");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_CONTAINER_MENU, true), "dedicated server skips AbstractContainerMenu");
        check("marrow.menu_mirror_ring".equals(HostCoreRuntime.CFG_MENU_MIRROR_RING), "menu mirror config key");
        check(HostCoreRuntime.MENU_MIRROR_RING_CAPACITY == 128L * 1024L, "menu mirror ring capacity is 128 KiB");
        check("marrow.menu_action_ring".equals(HostCoreRuntime.CFG_MENU_ACTION_RING), "menu action config key");
        check(HostCoreRuntime.MENU_ACTION_RING_CAPACITY == 16L * 1024L, "menu action ring capacity is 16 KiB");
        check(HostAbi.CAP_MENU_WRITE == (1L << 11), "CAP_MENU_WRITE is bit 11");
        check((HostAbi.CAP_ENGINE_MASK & HostAbi.CAP_MENU_WRITE) != 0L, "CAP_ENGINE_MASK includes CAP_MENU_WRITE");
        check(HostAbi.CAP_AUDIO == (1L << 13), "CAP_AUDIO is bit 13");
        check(HostAbi.CAP_MIC == (1L << 14), "CAP_MIC is bit 14");
        check(HostAbi.CAP_FILES == (1L << 15), "CAP_FILES is bit 15");
        check((HostAbi.CAP_ENGINE_MASK & HostAbi.CAP_AUDIO) != 0L, "CAP_ENGINE_MASK includes CAP_AUDIO");
        check((HostAbi.CAP_ENGINE_MASK & HostAbi.CAP_MIC) != 0L, "CAP_ENGINE_MASK includes CAP_MIC");
        check((HostAbi.CAP_ENGINE_MASK & HostAbi.CAP_FILES) != 0L, "CAP_ENGINE_MASK includes CAP_FILES");
        check(HostAbi.CAP_CACHE == (1L << 19), "CAP_CACHE is bit 19");
        check((HostAbi.CAP_ENGINE_MASK & HostAbi.CAP_CACHE) != 0L, "CAP_ENGINE_MASK includes CAP_CACHE");
        check((HostAbi.CAP_HOST_MASK & HostAbi.CAP_CACHE) == 0L, "CAP_HOST_MASK excludes CAP_CACHE");
        check("marrow.audio_mirror_ring".equals(HostCoreRuntime.CFG_AUDIO_MIRROR_RING), "audio mirror config key");
        check("marrow.audio_cmd_ring".equals(HostCoreRuntime.CFG_AUDIO_CMD_RING), "audio cmd config key");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_WINDOW, false), "client targets Window");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_WINDOW, true), "dedicated server skips Window");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_WINDOW, false, false, false).stream()
            .anyMatch(h -> "onFocus".equals(h.methodName())
                && "(Z)V".equals(h.methodDesc())
                && h.point() == ClassFileHooker.Point.TAIL
                && Mc264Hooks.ADAPTER.equals(h.targetOwner())
                && "onWindowFocus".equals(h.targetName())
                && "(Z)V".equals(h.targetDesc())),
            "client hooks Window.onFocus(Z)V tail -> Mc264Adapter.onWindowFocus(Z)V");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_WINDOW, true, false, false).isEmpty(),
            "dedicated server installs zero Window hooks");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_INPUT_CONSTANTS, false), "client full set targets InputConstants");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_INPUT_CONSTANTS, true), "dedicated server skips InputConstants");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TEXT_INPUT_MANAGER, false), "client full set targets TextInputManager");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TEXT_INPUT_MANAGER, true), "dedicated server skips TextInputManager");
        // Agent-off runs must not install any agent-only or headless-agent hooks (zero overhead).
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TEXT_INPUT_MANAGER, false, false, false), "agent=false skips TextInputManager");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TEXT_INPUT_MANAGER, false, false, true), "agent=false headless=true skips TextInputManager");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_INPUT_CONSTANTS, false, false, true), "agent=false skips InputConstants");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_WINDOW, false, false, true).stream()
            .noneMatch(h -> "isFocused".equals(h.methodName())), "agent=false skips Window.isFocused");
        // Non-headless agent runs track TextInputManager only, never faking focus or isKeyDown.
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TEXT_INPUT_MANAGER, false, true, false), "agent=true targets TextInputManager");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_INPUT_CONSTANTS, false, true, false), "headless=false skips InputConstants");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_WINDOW, false, true, false).stream()
            .noneMatch(h -> "isFocused".equals(h.methodName())), "headless=false skips Window.isFocused");
        // Headless agent runs install Window.isFocused (vetoReturnTrue), InputConstants.isKeyDown (vetoReturnTrue), and TextInputManager.
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_WINDOW, false, true, true).stream()
            .anyMatch(h -> "isFocused".equals(h.methodName()) && h.vetoReturnTrue() && !h.invertVeto()),
            "headless+agent hooks Window.isFocused returning true");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_INPUT_CONSTANTS, false, true, true).stream()
            .anyMatch(h -> "isKeyDown".equals(h.methodName()) && h.vetoReturnTrue() && !h.invertVeto()),
            "headless+agent hooks InputConstants.isKeyDown returning true");
        check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_TEXT_INPUT_MANAGER, false, true, true).size() == 2,
            "agent hooks TextInputManager startTextInput(Object) and stopTextInput()");
        check(clientTargets.containsAll(serverTargets), "client targets include all server targets");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DEFAULT_ATTRIBUTES, true), "server targets DefaultAttributes");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ENTITY_RENDERERS, false), "client targets EntityRenderers");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ENTITY_RENDERERS, true), "dedicated server skips EntityRenderers");
        check("marrow.entity_mirror_ring".equals(HostCoreRuntime.CFG_ENTITY_MIRROR_RING), "entity mirror config key");
        check(HostCoreRuntime.ENTITY_MIRROR_RING_CAPACITY == 16L * 1024L * 1024L, "entity mirror ring capacity is 16 MiB");
        check("minecraft:speed".equals(HostCoreRuntime.canonicalVanillaEffectId(1)), "canonicalVanillaEffectId(1)");
        check(HostCoreRuntime.canonicalVanillaEffectId(0) == null, "canonicalVanillaEffectId(0) is null");
        check("minecraft:breath_of_the_nautilus".equals(HostCoreRuntime.canonicalVanillaEffectId(40)), "canonicalVanillaEffectId(40)");
        check("minecraft:freezing".equals(HostCoreRuntime.canonicalVanillaEffectId(41)), "canonicalVanillaEffectId(41)");
        check(HostCoreRuntime.canonicalVanillaEffectId(42) == null, "canonicalVanillaEffectId(42) is null");
        McntDefs.EnchantmentDef enc = new McntDefs.EnchantmentDef(0, "marrow:test", 1L, 0, 11, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0);
        check(McntDefs.synthesizeEnchantmentJson(enc, HostAbi.MC_26_4_1, "marrow:test") != null, "McntDefs accepts MC_26_4_1");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER_LIST, true), "server targets PlayerList");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CONNECTION, true), "server targets Connection");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CONNECTION, false), "client targets Connection");
        check("marrow.bulk_net_tx_ring".equals(HostCoreRuntime.CFG_BULK_NET_TX_RING), "bulk net tx config key");
        check("marrow.bulk_net_rx_ring".equals(HostCoreRuntime.CFG_BULK_NET_RX_RING), "bulk net rx config key");
        check(HostCoreRuntime.BULK_NET_RING_CAPACITY == 8L * 1024L * 1024L, "bulk net ring capacity is 8 MiB");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MINECRAFT, true), "dedicated server skips Minecraft client");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MINECRAFT, false), "client targets Minecraft");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_REGISTRY_BUILDER, true), "server targets BuiltinRegistryBuilder");
        check(Mc264Hooks.patchClass("java/lang/Object", new byte[0], false, null) == null, "untargeted returns null");
        check(HostCoreAgent.parseMcVersion("26.4.1") == HostAbi.MC_26_4_1, "parseMcVersion(26.4.1) == MC_26_4_1");
        check(HostAbi.MC_26_4_1 == 260401, "MC_26_4_1 == 260401");
        testDecodeBlocksFromMcnt();
        testDecodeEntitySeatsFromMcnt();
        testShapesSoundsTabsAndMultiClot();
        expectIae(() -> Mc264Hooks.patchClass(Mc264Hooks.CLS_PACK_REPOSITORY,
            buildEmptyStub(Mc264Hooks.CLS_PACK_REPOSITORY), false, null),
            "PackRepository without the expected constructor must not load unpatched in silence");
        testVersionPolicy();
        testHeadlessSdl3Synthetic();
        testMc264ClassTransformerSynthetic();
        testNonSaveableMountHooksSynthetic();
        testWorldDimensionsBakeHookSynthetic();
        testPalettedContainerAccessSynthetic();
        testBlockStateLightAccessSynthetic();
        Path tmpGame = Files.createTempDirectory("marrow-mc264-test-");
        HostCoreRuntime rt = new HostCoreRuntime(new FfmNativeBackend(), tmpGame, HostAbi.MC_26_4_1, true, false, false);
        try {
            byte[] eName = "marrow:drone".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            byte[] fName = "marrow:haste".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            int entOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
            int effOff = entOff + McntDefs.STRIDE_ENTITY;
            int poolOff = effOff + McntDefs.STRIDE_EFFECT;
            int total = poolOff + eName.length + fName.length;
            java.nio.ByteBuffer mb = java.nio.ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            mb.putInt(0, ItemDef88.MCNT_MAGIC);
            mb.putInt(4, ItemDef88.MCNT_VERSION);
            mb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
            mb.putLong(16, total);
            mb.putInt(24, poolOff);
            mb.putInt(28, eName.length + fName.length);
            int dEnt = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_ENTITY * ItemDef88.MCNT_DIR_ENTRY_BYTES;
            mb.putInt(dEnt, entOff);
            mb.putInt(dEnt + 4, 1);
            mb.putInt(dEnt + 8, McntDefs.STRIDE_ENTITY);
            mb.putLong(entOff, Xxh64.hash("marrow:drone"));
            mb.putInt(entOff + 8, 0);
            mb.putInt(entOff + 12, eName.length);
            mb.putFloat(entOff + 16, 0.8f);
            mb.putFloat(entOff + 20, 0.8f);
            mb.putFloat(entOff + 24, 0.4f);
            mb.putFloat(entOff + 28, 30.0f);
            mb.putFloat(entOff + 32, 0.25f);
            mb.putFloat(entOff + 36, 4.0f);
            mb.putFloat(entOff + 40, 2.0f);
            int dEff = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_EFFECT * ItemDef88.MCNT_DIR_ENTRY_BYTES;
            mb.putInt(dEff, effOff);
            mb.putInt(dEff + 4, 1);
            mb.putInt(dEff + 8, McntDefs.STRIDE_EFFECT);
            mb.putLong(effOff, Xxh64.hash("marrow:haste"));
            mb.putInt(effOff + 8, eName.length);
            mb.putInt(effOff + 12, fName.length);
            mb.position(poolOff);
            mb.put(eName);
            mb.put(fName);
            rt.loadContentDefs(mb.array());
            McntDefs.EntityDef[] eds = rt.entityDefs();
            McntDefs.EffectDef[] fds = rt.effectDefs();
            check(eds.length == 1 && "marrow:drone".equals(eds[0].id) && eds[0].maxHp == 30.0f, "loadContentDefs parsed EntityDef");
            check(fds.length == 1 && "marrow:haste".equals(fds[0].id), "loadContentDefs parsed EffectDef");
            byte[] mem1 = new byte[16];
            mem1[0] = 'M'; mem1[1] = 'E'; mem1[2] = 'M'; mem1[3] = '1';
            check(rt.publishEntityMirrorBatch(mem1, 0, mem1.length), "publishEntityMirrorBatch enqueued");
            check(rt.entityMirrorRing() != null, "entityMirrorRing allocated");
            byte[] mmn1 = new byte[40];
            mmn1[0] = 'M'; mmn1[1] = 'M'; mmn1[2] = 'N'; mmn1[3] = '1';
            check(rt.publishMenuMirrorSnapshot(mmn1, 0, mmn1.length), "publishMenuMirrorSnapshot enqueued");
            OffHeapRegion mmRegion = rt.menuMirrorRing();
            check(mmRegion != null, "menuMirrorRing allocated");
            int mmn1MaxBytes = 64 + 512 * 24 + 256 * 4 + 128 * 104;
            check(mmn1MaxBytes == 26688 && mmn1MaxBytes * 2L < HostCoreRuntime.MENU_MIRROR_RING_CAPACITY,
                "max MMN1 snapshot (with 128 offers) fits twice inside 64 KiB ring");
            byte[] mmn1Max = new byte[mmn1MaxBytes];
            mmn1Max[0] = 'M'; mmn1Max[1] = 'M'; mmn1Max[2] = 'N'; mmn1Max[3] = '1';
            mmn1Max[4] = 1; // MMN1_FLAG_OPEN
            mmn1Max[36] = (byte) 128; // offer_count = 128
            check(rt.publishMenuMirrorSnapshot(mmn1Max, 0, mmn1Max.length), "publishMenuMirrorSnapshot max-size enqueued");
            DualSpscRing mmRing = DualSpscRing.attach(mmRegion);
            byte[] mmPop = new byte[mmn1MaxBytes];
            check(mmRing.tryPop(mmPop) == 40, "menuMirrorRing pops 40 B closed MMN1");
            check(mmRing.tryPop(mmPop) == mmn1MaxBytes && (mmPop[36] & 0xFF) == 128,
                "menuMirrorRing pops 26688 B max MMN1 with offer_count=128");
            OffHeapRegion maRegion = rt.menuActionRing();
            check(maRegion != null, "menuActionRing allocated");
            DualSpscRing maRing = DualSpscRing.attach(maRegion);
            byte[] mma1 = new byte[24];
            mma1[0] = 'M'; mma1[1] = 'M'; mma1[2] = 'A'; mma1[3] = '1';
            mma1[4] = 2; // MMA1_OP_BUTTON
            mma1[8] = 7; // container_id
            mma1[12] = 3; // button
            check(maRing.tryPush(mma1), "menuActionRing push");
            byte[] mma1Trade = new byte[24];
            mma1Trade[0] = 'M'; mma1Trade[1] = 'M'; mma1Trade[2] = 'A'; mma1Trade[3] = '1';
            mma1Trade[4] = 4; // MMA1_OP_SELECT_TRADE
            mma1Trade[8] = 9; // container_id
            mma1Trade[20] = 5; // offer_index
            check(maRing.tryPush(mma1Trade), "menuActionRing push select_trade");
            byte[] popped = new byte[24];
            check(rt.pollMenuAction(popped) == 24 && popped[4] == 2 && popped[8] == 7 && popped[12] == 3, "pollMenuAction FIFO");
            check(rt.pollMenuAction(popped) == 24 && popped[4] == 4 && popped[8] == 9 && popped[20] == 5, "pollMenuAction FIFO select_trade");
            check(rt.pollMenuAction(popped) == -1, "pollMenuAction empty");
            check(maRing.tryPush(mma1), "menuActionRing push before clear");
            rt.clearMenuActionRing();
            check(rt.pollMenuAction(popped) == -1, "clearMenuActionRing discards unread");
        } finally {
            rt.shutdown();
            Files.walk(tmpGame).sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
            });
        }

        Path jarPath = findMc264Jar();
        int verified = 0;
        if (jarPath != null) {
            try (JarFile jar = new JarFile(jarPath.toFile())) {
                ClassHierarchyResolver resolver = ClassFileHooker.offlineResolver(ClassFileHooker.resolverForJar(jar));
                for (String internal : clientTargets) {
                    JarEntry entry = jar.getJarEntry(internal + ".class");
                    check(entry != null, "26.4.1 JAR contains " + internal);
                    byte[] raw;
                    try (InputStream in = jar.getInputStream(entry)) {
                        raw = in.readAllBytes();
                    }
                    byte[] patched = Mc264Hooks.patchClass(internal, raw, false, resolver);
                    check(patched != null && patched.length > 0, "patched " + internal);
                    Set<String> baseline = new java.util.HashSet<>();
                    for (VerifyError e : ClassFileHooker.verify(raw, resolver)) {
                        baseline.add(String.valueOf(e.getMessage())
                            .replaceAll(" @\\d+", " @*")
                            .replaceAll("exception handler \\d+", "exception handler *"));
                    }
                    List<VerifyError> newErrs = ClassFileHooker.verify(patched, resolver).stream()
                        .filter(e -> !baseline.contains(String.valueOf(e.getMessage())
                            .replaceAll(" @\\d+", " @*")
                            .replaceAll("exception handler \\d+", "exception handler *")))
                        .toList();
                    check(newErrs.isEmpty(), "ClassFile.verify introduced errors in " + internal + ": " + newErrs);
                    if (Mc264Hooks.CLS_LEVEL_RENDERER.equals(internal)) {
                        List<String> seq = new ArrayList<>();
                        ClassModel lrm = ClassFile.of().parse(patched);
                        for (java.lang.classfile.MethodModel mm : lrm.methods()) {
                            if ("lambda$addMainPass$0".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement el : mm.code().get()) {
                                    if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        String n = inv.name().stringValue();
                                        if (Set.of(
                                            "onLodPrepare", "onBloodstreamMainPass", "getImprovedFogTextures",
                                            "executeSolid", "onLodRenderOpaque", "blitSky",
                                            "onCaptureOpaqueDepthClassic", "onLodRenderTranslucent",
                                            "executeClassicTransparency", "onCaptureOpaqueDepthOit",
                                            "onLodRenderTranslucentOit", "executeOit", "executeOutline"
                                        ).contains(n)) {
                                            seq.add(n);
                                        }
                                    }
                                }
                                // Confirm onCaptureOpaqueDepthClassic stores the returned RenderPass back into local 14
                                // before onLodRenderTranslucent / executeClassicTransparency and try-with-resources close.
                                boolean sawClassic = false;
                                boolean storedLocal14 = false;
                                for (java.lang.classfile.CodeElement el : mm.code().get()) {
                                    if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        String n = inv.name().stringValue();
                                        if ("onCaptureOpaqueDepthClassic".equals(n)) {
                                            sawClassic = true;
                                        } else if (sawClassic && "onLodRenderTranslucent".equals(n)) {
                                            break;
                                        }
                                    } else if (sawClassic
                                        && el instanceof java.lang.classfile.instruction.StoreInstruction st
                                        && st.slot() == 14) {
                                        storedLocal14 = true;
                                    }
                                }
                                check(sawClassic && storedLocal14,
                                    "onCaptureOpaqueDepthClassic updates local 14 RenderPass before onLodRenderTranslucent");
                            }
                        }
                        List<String> expected = List.of(
                            "onLodPrepare", "onBloodstreamMainPass", "getImprovedFogTextures",
                            "executeSolid", "onLodRenderOpaque", "blitSky",
                            "onCaptureOpaqueDepthClassic", "onLodRenderTranslucent",
                            "executeClassicTransparency", "onCaptureOpaqueDepthOit",
                            "onLodRenderTranslucentOit", "executeOit", "executeOutline"
                        );
                        check(expected.equals(seq),
                            "patched 26.4.1 LevelRenderer.lambda$addMainPass$0 LOD/opaque-depth hook order: " + seq);
                        check(Mc264Hooks.patchLevelRendererMainPass(patched, resolver) == null,
                            "patchLevelRendererMainPass is idempotent");
                    }
                    if (Mc264Hooks.CLS_CAMERA.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "update", "(Lnet/minecraft/client/DeltaTracker;)V");
                        check(inv.contains(Mc264Hooks.ADAPTER + ".onCameraDepthFar")
                            && !inv.contains("java/lang/Math.max"),
                            "patched 26.4.1 Camera.update redirects Math.max -> onCameraDepthFar: " + inv);
                        Set<String> cullInv = methodInvokes(patched, "createCullFrustum",
                            "()Lnet/minecraft/client/renderer/culling/Frustum;");
                        check(cullInv.contains(Mc264Hooks.ADAPTER + ".onCameraCullFov")
                            && !cullInv.contains("java/lang/Math.max"),
                            "patched 26.4.1 Camera.createCullFrustum redirects Math.max -> onCameraCullFov: " + cullInv);
                        Set<String> probeInv = methodInvokes(patched, "attributeProbe",
                            "()Lnet/minecraft/world/attribute/EnvironmentAttributeProbe;");
                        check(probeInv.contains(Mc264Hooks.WEATHER_CTRL + ".onCameraAttributeProbe"),
                            "patched 26.4.1 Camera.attributeProbe filters via onCameraAttributeProbe: " + probeInv);
                    }
                    if (Mc264Hooks.CLS_SKY_RENDERER.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "extractRenderState",
                            "(Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/state/level/SkyRenderState;)V");
                        check(inv.contains(Mc264Hooks.WEATHER_CTRL + ".onRenderRainLevel")
                            && !inv.contains(Mc264Hooks.CLS_CLIENT_LEVEL + ".getRainLevel"),
                            "patched 26.4.1 SkyRenderer.extractRenderState redirects getRainLevel -> onRenderRainLevel: " + inv);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 SkyRenderer");
                    }
                    if (Mc264Hooks.CLS_WEATHER_EFFECT_RENDERER.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "extractRenderState",
                            "(Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V");
                        check(inv.contains(Mc264Hooks.WEATHER_CTRL + ".onRenderRainLevel")
                            && !inv.contains(Mc264Hooks.CLS_CLIENT_LEVEL + ".getRainLevel"),
                            "patched 26.4.1 WeatherEffectRenderer.extractRenderState redirects getRainLevel -> onRenderRainLevel: " + inv);
                    }
                    if (Mc264Hooks.CLS_ATMOSPHERIC_FOG_ENV.equals(internal)) {
                        Set<String> baseInv = methodInvokes(patched, "getBaseColor",
                            "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/Camera;IF)Lorg/joml/Vector3fc;");
                        check(baseInv.contains(Mc264Hooks.WEATHER_CTRL + ".onRenderRainLevel")
                            && baseInv.contains(Mc264Hooks.WEATHER_CTRL + ".onRenderThunderLevel")
                            && !baseInv.contains(Mc264Hooks.CLS_CLIENT_LEVEL + ".getRainLevel")
                            && !baseInv.contains(Mc264Hooks.CLS_CLIENT_LEVEL + ".getThunderLevel"),
                            "patched 26.4.1 AtmosphericFogEnvironment.getBaseColor redirects rain/thunder: " + baseInv);
                        Set<String> fogInv = methodInvokes(patched, "updateRainFogState",
                            "(Lnet/minecraft/client/Camera;Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/DeltaTracker;)V");
                        check(fogInv.contains(Mc264Hooks.WEATHER_CTRL + ".onRenderRainLevel")
                            && !fogInv.contains(Mc264Hooks.CLS_CLIENT_LEVEL + ".getRainLevel"),
                            "patched 26.4.1 AtmosphericFogEnvironment.updateRainFogState redirects getRainLevel: " + fogInv);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 AtmosphericFogEnvironment");
                    }
                    if (Mc264Hooks.CLS_GAME_RENDERER.equals(internal)) {
                        Set<String> handInv = methodInvokes(patched, "renderItemInHand",
                            "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V");
                        check(handInv.contains(Mc264Hooks.ADAPTER + ".shouldHideFirstPersonHand"),
                            "patched 26.4.1 GameRenderer.renderItemInHand vetoes via shouldHideFirstPersonHand: " + handInv);
                        String hud3dDesc = "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/OptionsRenderState;Z)V";
                        Set<String> hud3dInv = methodInvokes(patched, "render3dHud", hud3dDesc);
                        check(hud3dInv.contains(Mc264Hooks.ADAPTER + ".onAfterRenderItemInHand"),
                            "patched 26.4.1 GameRenderer.render3dHud invokes onAfterRenderItemInHand: " + hud3dInv);
                        List<String> hud3dSeq = new ArrayList<>();
                        for (var mm : ClassFile.of().parse(patched).methods()) {
                            if ("render3dHud".equals(mm.methodName().stringValue())
                                && hud3dDesc.equals(mm.methodType().stringValue())) {
                                mm.code().ifPresent(code -> {
                                    for (var el : code) {
                                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                                            String mn = ii.name().stringValue();
                                            if ("renderItemInHand".equals(mn)
                                                || "onAfterRenderItemInHand".equals(mn)
                                                || ("submit".equals(mn) && "net/minecraft/client/renderer/ScreenEffectRenderer".equals(ii.owner().asInternalName()))) {
                                                hud3dSeq.add(mn);
                                            }
                                        }
                                    }
                                });
                            }
                        }
                        check(List.of("renderItemInHand", "onAfterRenderItemInHand", "submit").equals(hud3dSeq),
                            "patched 26.4.1 GameRenderer.render3dHud hook order: " + hud3dSeq);
                        Set<String> extInv = methodInvokes(patched, "extract",
                            "(Lnet/minecraft/client/DeltaTracker;Z)V");
                        check(extInv.contains(Mc264Hooks.ENTITY_CARRIER_CLIENT + ".onBeforeExtract"),
                            "patched 26.4.1 GameRenderer.extract invokes onBeforeExtract: " + extInv);
                    }
                    if (Mc264Hooks.CLS_LOCAL_PLAYER.equals(internal)) {
                        Set<String> scInv = methodInvokes(patched, "sendChanges", "()V");
                        check(scInv.contains(Mc264Hooks.ENTITY_CARRIER_CLIENT + ".onBeforeSendChanges"),
                            "patched 26.4.1 LocalPlayer.sendChanges invokes onBeforeSendChanges: " + scInv);
                    }
                    if (Mc264Hooks.CLS_SERVER_GAME_NET.equals(internal)) {
                        Set<String> posInv = methodInvokes(patched, "handlePlayerPositionChange", "(DDDFFZZ)V");
                        check(posInv.contains(Mc264Hooks.ENTITY_CARRIER + ".onPlayerPositionChange"),
                            "patched 26.4.1 SGPLI.handlePlayerPositionChange invokes onPlayerPositionChange: " + posInv);
                        Set<String> nbInv = methodInvokes(patched, "noBlocksAround", "(Lnet/minecraft/world/entity/Entity;)Z");
                        check(nbInv.contains(Mc264Hooks.ENTITY_CARRIER + ".isCarriedServer"),
                            "patched 26.4.1 SGPLI.noBlocksAround invokes isCarriedServer: " + nbInv);
                    }
                    if (Mc264Hooks.CLS_LEVEL_RENDERER.equals(internal)) {
                        Set<String> outInv = methodInvokes(patched, "submitBlockOutline",
                            "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V");
                        check(outInv.contains(Mc264Hooks.ADAPTER + ".shouldSuppressBlockOutline"),
                            "patched 26.4.1 LevelRenderer.submitBlockOutline vetoes via shouldSuppressBlockOutline: " + outInv);
                        Set<String> featInv = methodInvokes(patched, "submitFeatures",
                            "(Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;Z)V");
                        check(featInv.contains(Mc264Hooks.ADAPTER + ".onSubmitEntities"),
                            "patched 26.4.1 LevelRenderer.submitFeatures invokes onSubmitEntities: " + featInv);
                    }
                    if (Mc264Hooks.CLS_FIRST_PERSON_HANDS.equals(internal)) {
                        Set<String> fpInv = methodInvokes(patched, "submitArmWithItem",
                            "(Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V");
                        check(fpInv.contains(Mc264Hooks.ADAPTER + ".onFirstPersonItemSubmit"),
                            "patched 26.4.1 FirstPersonHandsAndItemsRenderer.submitArmWithItem invokes onFirstPersonItemSubmit: " + fpInv);
                        check(fpInv.contains(Mc264Hooks.HELD_ITEM_TINT + ".submitFirstPersonItem"),
                            "patched 26.4.1 FirstPersonHandsAndItemsRenderer.submitArmWithItem invokes submitFirstPersonItem: " + fpInv);
                        check(!fpInv.contains("net/minecraft/client/renderer/item/ItemStackRenderState.submit"),
                            "patched 26.4.1 FirstPersonHandsAndItemsRenderer.submitArmWithItem redirects all ItemStackRenderState.submit calls: " + fpInv);
                    }
                    if (Mc264Hooks.CLS_ITEM_IN_HAND_LAYER.equals(internal)) {
                        Set<String> ihInv = methodInvokes(patched, "submitArmWithItem",
                            "(Lnet/minecraft/client/renderer/entity/state/ArmedEntityRenderState;Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/HumanoidArm;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V");
                        check(ihInv.contains(Mc264Hooks.HELD_ITEM_TINT + ".submitThirdPersonItem")
                                && !ihInv.contains("net/minecraft/client/renderer/item/ItemStackRenderState.submit"),
                            "patched 26.4.1 ItemInHandLayer.submitArmWithItem redirects ItemStackRenderState.submit: " + ihInv);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ItemInHandLayer");
                    }
                    if (Mc264Hooks.CLS_PLAYER_ITEM_IN_HAND_LAYER.equals(internal)) {
                        Set<String> pihInv = methodInvokes(patched, "renderItemHeldToEye",
                            "(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lnet/minecraft/world/entity/HumanoidArm;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V");
                        check(pihInv.contains(Mc264Hooks.HELD_ITEM_TINT + ".submitThirdPersonItem")
                                && !pihInv.contains("net/minecraft/client/renderer/item/ItemStackRenderState.submit"),
                            "patched 26.4.1 PlayerItemInHandLayer.renderItemHeldToEye redirects ItemStackRenderState.submit: " + pihInv);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 PlayerItemInHandLayer");
                    }
                    if (Mc264Hooks.CLS_FOG_RENDERER.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "updateBuffer", Mc264Hooks.DESC_FOG_UPDATE_BUFFER);
                        check(inv.contains(Mc264Hooks.ADAPTER + ".onFogUpdateBuffer"),
                            "patched 26.4.1 FogRenderer.updateBuffer invokes onFogUpdateBuffer: " + inv);
                    }
                    if (Mc264Hooks.CLS_ENTITY.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "startRiding", "(Lnet/minecraft/world/entity/Entity;ZZ)Z");
                        check(inv.contains(Mc264Hooks.ADAPTER + ".canEntityAcceptServerRider")
                                && !inv.contains(Mc264Hooks.CLS_ENTITY_TYPE + ".canSerialize"),
                            "patched 26.4.1 Entity.startRiding redirects EntityType.canSerialize");
                        check(methodInvokes(patched, "collide",
                                "(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;")
                                .contains(Mc264Hooks.ENTITY_MOVES + ".collide"),
                            "patched 26.4.1 Entity.collide asks EntityMoves first");
                        check(methodInvokes(patched, "getGravity", "()D")
                                .contains(Mc264Hooks.ENTITY_CARRIER + ".isCarried"),
                            "patched 26.4.1 Entity.getGravity vetoes via Mc264EntityCarrier.isCarried");
                    } else if (Mc264Hooks.CLS_ENTITY_TYPE.equals(internal)) {
                        String etCreateDesc = "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnRequest;)Lnet/minecraft/world/entity/Entity;";
                        int hookCalls = 0;
                        int retCount = 0;
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                            if ("create".equals(mm.methodName().stringValue())
                                && etCreateDesc.equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                        && Mc264Hooks.ADAPTER.equals(inv.owner().asInternalName())
                                        && "onEntityTypeCreate".equals(inv.name().stringValue())) {
                                        hookCalls++;
                                    } else if (ce instanceof java.lang.classfile.instruction.ReturnInstruction) {
                                        retCount++;
                                    }
                                }
                            }
                        }
                        check(retCount >= 1 && hookCalls == retCount,
                            "patched 26.4.1 EntityType.create calls onEntityTypeCreate on every return (hooks="
                                + hookCalls + ", returns=" + retCount + ")");
                    } else if (Mc264Hooks.CLS_SERVER_ENTITY_CALLBACKS.equals(internal)) {
                        for (String name : List.of("onTrackingStart", "onTrackingEnd")) {
                            check(methodInvokes(patched, name, "(Lnet/minecraft/world/entity/Entity;)V")
                                    .contains(Mc264Hooks.ENTITY_MOVES + "." + name),
                                "patched 26.4.1 ServerLevel.EntityCallbacks." + name + " calls EntityMoves");
                        }
                        List<String> tsOrder = new java.util.ArrayList<>();
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                            if ("onTrackingStart".equals(mm.methodName().stringValue())
                                && "(Lnet/minecraft/world/entity/Entity;)V".equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        tsOrder.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                    }
                                }
                            }
                        }
                        int addIdx = tsOrder.indexOf("net/minecraft/server/level/ServerChunkCache.addEntity");
                        int tailIdx = tsOrder.lastIndexOf(Mc264Hooks.ADAPTER + ".onServerEntityTrackingStart");
                        check(addIdx >= 0 && tailIdx > addIdx,
                            "patched 26.4.1 ServerLevel.EntityCallbacks.onTrackingStart calls onServerEntityTrackingStart after ServerChunkCache.addEntity");
                    } else if (Mc264Hooks.CLS_CHUNK_MAP.equals(internal)) {
                        String cmDesc = "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lcom/mojang/datafixers/DataFixer;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;Ljava/util/concurrent/Executor;Lnet/minecraft/util/thread/BlockableEventLoop;Lnet/minecraft/world/level/chunk/LightChunkGetter;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/entity/ChunkStatusUpdateListener;Lnet/minecraft/world/level/TicketStorage;IZ)V";
                        java.util.List<String> cmOrder = new java.util.ArrayList<>();
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                            if ("<init>".equals(mm.methodName().stringValue())
                                && cmDesc.equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        cmOrder.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                    }
                                }
                            }
                        }
                        int superIdx = cmOrder.indexOf("net/minecraft/world/level/chunk/storage/SimpleRegionStorage.<init>");
                        int hookIdx = cmOrder.lastIndexOf(Mc264Hooks.WORLD_QUERY + ".onChunkMapInit");
                        check(superIdx >= 0 && hookIdx > superIdx,
                            "patched 26.4.1 ChunkMap.<init> calls Mc264WorldQuery.onChunkMapInit after super.<init>");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null
                            && methodInvokes(srvPatched, "<init>", cmDesc).contains(Mc264Hooks.WORLD_QUERY + ".onChunkMapInit"),
                            "dedicated server patches 26.4.1 ChunkMap.<init> with onChunkMapInit");
                    } else if (Mc264Hooks.CLS_BOOTSTRAP.equals(internal)) {
                        List<String> bsOrder = new java.util.ArrayList<>();
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                            if ("wrapStreams".equals(mm.methodName().stringValue())
                                && "()V".equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        bsOrder.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                    }
                                }
                            }
                        }
                        int lastSetOut = bsOrder.lastIndexOf("java/lang/System.setOut");
                        int lastSetErr = bsOrder.lastIndexOf("java/lang/System.setErr");
                        int hookIdx = bsOrder.lastIndexOf(Mc264Hooks.ADAPTER + ".onBootstrapStreamsWrapped");
                        check(lastSetOut >= 0 && lastSetErr >= 0 && hookIdx > lastSetOut && hookIdx > lastSetErr,
                            "patched 26.4.1 Bootstrap.wrapStreams calls onBootstrapStreamsWrapped after setErr/setOut");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null
                            && methodInvokes(srvPatched, "wrapStreams", "()V")
                                .contains(Mc264Hooks.ADAPTER + ".onBootstrapStreamsWrapped"),
                            "dedicated server patches 26.4.1 Bootstrap.wrapStreams with onBootstrapStreamsWrapped");
                    } else if (Mc264Hooks.CLS_LIVING_ENTITY.equals(internal)) {
                        check(methodInvokes(patched, "completeUsingItem", "()V")
                                .contains(Mc264Hooks.ITEM_COMPONENTS + ".onFinishUsingItem"),
                            "patched 26.4.1 LivingEntity.completeUsingItem calls Mc264ItemComponents.onFinishUsingItem");
                        check(methodInvokes(patched, "addEffect",
                                "(Lnet/minecraft/world/effect/MobEffectInstance;Lnet/minecraft/world/entity/Entity;)Z")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".filterAddEffect"),
                            "patched 26.4.1 LivingEntity.addEffect calls filterAddEffect");
                        check(methodInvokes(patched, "knockback",
                                "(DDDLnet/minecraft/world/damagesource/DamageSource;FZ)V")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".scaleKnockback"),
                            "patched 26.4.1 LivingEntity.knockback calls scaleKnockback");
                        check(methodInvokes(patched, "getDamageAfterMagicAbsorb",
                                "(Lnet/minecraft/world/damagesource/DamageSource;F)F")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".applyMagicAbsorb"),
                            "patched 26.4.1 LivingEntity.getDamageAfterMagicAbsorb calls applyMagicAbsorb");
                        check(methodInvokes(patched, "getEntityBounciness", "()D")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".filterEntityBounciness"),
                            "patched 26.4.1 LivingEntity.getEntityBounciness calls filterEntityBounciness");
                        check(methodInvokes(patched, "causeFallDamage",
                                "(DFLnet/minecraft/world/damagesource/DamageSource;)Z")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".shouldCancelBouncyFallDamage"),
                            "patched 26.4.1 LivingEntity.causeFallDamage calls shouldCancelBouncyFallDamage");
                        String effAddedDesc = "(Lnet/minecraft/world/effect/MobEffectInstance;Lnet/minecraft/world/entity/Entity;)V";
                        String effUpdatedDesc = "(Lnet/minecraft/world/effect/MobEffectInstance;ZLnet/minecraft/world/entity/Entity;)V";
                        check(methodInvokes(patched, "onEffectAdded", effAddedDesc)
                                .contains(Mc264Hooks.ENTITY_INSPECT + ".onLivingEffectApplied"),
                            "patched 26.4.1 LivingEntity.onEffectAdded calls onLivingEffectApplied");
                        check(methodInvokes(patched, "onEffectUpdated", effUpdatedDesc)
                                .contains(Mc264Hooks.ENTITY_INSPECT + ".onLivingEffectUpdated"),
                            "patched 26.4.1 LivingEntity.onEffectUpdated calls onLivingEffectUpdated");
                        java.util.List<String> faOrder = new java.util.ArrayList<>();
                        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(patched).methods()) {
                            if ("forceAddEffect".equals(mm.methodName().stringValue())
                                && effAddedDesc.equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        faOrder.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                    }
                                }
                            }
                        }
                        int faUpdIdx = faOrder.indexOf(Mc264Hooks.CLS_LIVING_ENTITY + ".onEffectUpdated");
                        int faAppIdx = faOrder.indexOf(Mc264Hooks.ENTITY_INSPECT + ".onLivingEffectApplied");
                        check(faUpdIdx >= 0 && faAppIdx == faUpdIdx + 1,
                            "patched 26.4.1 LivingEntity.forceAddEffect calls onLivingEffectApplied right after onEffectUpdated: " + faOrder);
                        Set<String> readSaveInv = methodInvokes(patched, "readAdditionalSaveData",
                            "(Lnet/minecraft/world/level/storage/ValueInput;)V");
                        check(!readSaveInv.contains(Mc264Hooks.ENTITY_INSPECT + ".onLivingEffectApplied")
                                && !readSaveInv.contains(Mc264Hooks.ENTITY_INSPECT + ".onLivingEffectUpdated")
                                && !readSaveInv.contains(Mc264Hooks.CLS_LIVING_ENTITY + ".onEffectAdded")
                                && !readSaveInv.contains(Mc264Hooks.CLS_LIVING_ENTITY + ".onEffectUpdated"),
                            "26.4.1 LivingEntity.readAdditionalSaveData leaves loaded effect timing unknown");
                        check(Mc264Hooks.patchLivingEntityEffectsAndTraits(patched, resolver) == null,
                            "patchLivingEntityEffectsAndTraits is idempotent");
                        byte[] srvLe = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvLe != null
                                && methodInvokes(srvLe, "onEffectAdded", effAddedDesc)
                                    .contains(Mc264Hooks.ENTITY_INSPECT + ".onLivingEffectApplied")
                                && methodInvokes(srvLe, "onEffectUpdated", effUpdatedDesc)
                                    .contains(Mc264Hooks.ENTITY_INSPECT + ".onLivingEffectUpdated")
                                && methodInvokes(srvLe, "forceAddEffect", effAddedDesc)
                                    .contains(Mc264Hooks.ENTITY_INSPECT + ".onLivingEffectApplied"),
                            "dedicated-server 26.4.1 LivingEntity wires effect timing hooks");
                        Set<String> leBaseline = new java.util.HashSet<>();
                        for (VerifyError e : ClassFileHooker.verify(raw, resolver)) {
                            leBaseline.add(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*"));
                        }
                        List<VerifyError> leErrs = ClassFileHooker.verify(srvLe, resolver).stream()
                            .filter(e -> !leBaseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
                            .toList();
                        check(leErrs.isEmpty(),
                            "dedicated-server patched 26.4.1 LivingEntity adds zero ClassFile.verify errors: " + leErrs);
                    } else if (Mc264Hooks.CLS_PISTON_STRUCTURE_RESOLVER.equals(internal)) {
                        check(methodInvokes(patched, "isSticky", "(Lnet/minecraft/world/level/block/state/BlockState;)Z")
                                .contains(Mc264Hooks.BLOCK_EXTRAS + ".filterPistonIsSticky"),
                            "patched 26.4.1 PistonStructureResolver.isSticky calls filterPistonIsSticky");
                        check(methodInvokes(patched, "canStickToEachOther",
                                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)Z")
                                .contains(Mc264Hooks.BLOCK_EXTRAS + ".filterPistonCanStick"),
                            "patched 26.4.1 PistonStructureResolver.canStickToEachOther calls filterPistonCanStick");
                    } else if (Mc264Hooks.CLS_FLOWER_POT_BLOCK.equals(internal)) {
                        check(methodInvokes(patched, "<clinit>", "()V")
                                .contains(Mc264Hooks.FLOWER_POTS + ".onFlowerPotClinit"),
                            "patched 26.4.1 FlowerPotBlock.<clinit> calls onFlowerPotClinit");
                    } else if (Mc264Hooks.CLS_ANVIL_MENU.equals(internal)) {
                        check(methodInvokes(patched, "createResult", "()V")
                                .contains(Mc264Hooks.ITEM_DISPLAY + ".shouldVetoAnvil"),
                            "patched 26.4.1 AnvilMenu.createResult calls Mc264ItemDisplay.shouldVetoAnvil");
                        check(methodInvokes(patched, "createResult", "()V")
                                .contains(Mc264Hooks.PICKUP_ANVIL + ".onAnvilCreateResult"),
                            "patched 26.4.1 AnvilMenu.createResult calls Mc264PickupAnvil.onAnvilCreateResult");
                        check(methodInvokes(patched, "setItemName", "(Ljava/lang/String;)Z")
                                .contains(Mc264Hooks.ITEM_DISPLAY + ".validateAnvilName"),
                            "patched 26.4.1 AnvilMenu.setItemName calls Mc264ItemDisplay.validateAnvilName");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "AnvilMenu patch is idempotent");
                    } else if (Mc264Hooks.CLS_SERVER_GAME_NET.equals(internal)) {
                        ClassModel sgpModel = ClassFile.of().parse(patched);
                        check(sgpModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.SERVER_GAME_NET_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 ServerGamePacketListenerImpl implements ServerGameNetAccess");
                        check(sgpModel.methods().stream()
                                .anyMatch(mm -> "marrow$getAwaitingPositionFromClient".equals(mm.methodName().stringValue())
                                    && "()Lnet/minecraft/world/phys/Vec3;".equals(mm.methodType().stringValue())),
                            "patched 26.4.1 ServerGamePacketListenerImpl exposes marrow$getAwaitingPositionFromClient");
                        check(ClassFileHooker.implementFieldAccessors(
                                patched,
                                Mc264Hooks.SERVER_GAME_NET_ACCESS,
                                List.of(new ClassFileHooker.FieldAccessor(
                                    "awaitingPositionFromClient",
                                    "Lnet/minecraft/world/phys/Vec3;",
                                    "marrow$getAwaitingPositionFromClient",
                                    null)),
                                List.of(),
                                resolver) == null,
                            "ServerGameNetAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.SERVER_GAME_NET_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 ServerGamePacketListenerImpl implements ServerGameNetAccess");
                    } else if (Mc264Hooks.CLS_LECTERN_BLOCK_ENTITY.equals(internal)) {
                        check(methodInvokes(patched, "hasBook", "()Z")
                                .contains(Mc264Hooks.LECTERN + ".filterHasBook"),
                            "patched 26.4.1 LecternBlockEntity.hasBook calls Mc264Lectern.filterHasBook");
                        check(methodInvokes(patched, "getPageCount", "(Lnet/minecraft/world/item/ItemStack;)I")
                                .contains(Mc264Hooks.LECTERN + ".filterGetPageCount"),
                            "patched 26.4.1 LecternBlockEntity.getPageCount calls Mc264Lectern.filterGetPageCount");
                        check(ClassFile.of().parse(patched).interfaces().stream().anyMatch(ie -> Mc264Hooks.LECTERN_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 LecternBlockEntity implements LecternAccess");
                    } else if (Mc264Hooks.CLS_BLOCK_STATE_BASE.equals(internal)) {
                        ClassModel bsbModel = ClassFile.of().parse(patched);
                        check(bsbModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_BLOCK_STATE_LIGHT_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 BlockStateBase implements MarrowBlockStateLightAccess");
                        check(bsbModel.fields().stream().anyMatch(fm ->
                                "lightEmission".equals(fm.fieldName().stringValue())
                                    && "I".equals(fm.fieldType().stringValue())
                                    && (fm.flags().flagsMask() & ClassFile.ACC_FINAL) == 0
                                    && (fm.flags().flagsMask() & ClassFile.ACC_STATIC) == 0),
                            "patched 26.4.1 BlockStateBase.lightEmission has ACC_FINAL cleared");
                        check(bsbModel.methods().stream().anyMatch(mm ->
                                "marrow$setLightEmission".equals(mm.methodName().stringValue())
                                    && "(I)V".equals(mm.methodType().stringValue())),
                            "patched 26.4.1 BlockStateBase exposes marrow$setLightEmission(I)V");
                        check(methodInvokes(patched, "getSignal",
                                "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)I")
                                .contains(Mc264Hooks.VIRTUAL_REDSTONE + ".filterGetSignal"),
                            "patched 26.4.1 BlockStateBase keeps getSignal hook");
                        check(Mc264Hooks.patchBlockStateLightAccess(patched, resolver) == null,
                            "BlockStateBase light-access patch is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_BLOCK_STATE_LIGHT_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 BlockStateBase implements MarrowBlockStateLightAccess");
                    } else if (Mc264Hooks.CLS_PALETTED_CONTAINER.equals(internal)) {
                        check(ClassFile.of().parse(patched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_PALETTED_CONTAINER_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 PalettedContainer implements MarrowPalettedContainerAccess");
                        check(countDataGetfields(patched) == 1,
                            "patched 26.4.1 PalettedContainer.marrow$snapshotData reads data once");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "PalettedContainer patch is idempotent");
                    } else if (Mc264Hooks.CLS_ANVIL_SCREEN.equals(internal)) {
                        check(ClassFile.of().parse(patched).interfaces().stream().anyMatch(ie -> Mc264Hooks.ANVIL_SCREEN_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 AnvilScreen implements AnvilScreenAccess");
                    } else if (Mc264Hooks.CLS_CHAT_SCREEN.equals(internal)) {
                        var chatModel = ClassFile.of().parse(patched);
                        check(chatModel.interfaces().stream().anyMatch(ie -> Mc264Hooks.CHAT_SCREEN_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 ChatScreen implements ChatScreenAccess");
                        check(chatModel.methods().stream().anyMatch(mm -> mm.methodName().stringValue().equals("marrow$getInput")
                                && mm.methodType().stringValue().equals("()Lnet/minecraft/client/gui/components/EditBox;")),
                            "patched 26.4.1 ChatScreen exposes marrow$getInput");
                        check(chatModel.methods().stream().anyMatch(mm -> mm.methodName().stringValue().equals("marrow$getCommandSuggestions")
                                && mm.methodType().stringValue().equals("()Lnet/minecraft/client/gui/components/CommandSuggestions;")),
                            "patched 26.4.1 ChatScreen exposes marrow$getCommandSuggestions");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server does not patch ChatScreen");
                    } else if (Mc264Hooks.CLS_POTION_CONTENTS.equals(internal)) {
                        check(methodInvokes(patched, "getColorOr", "(I)I")
                                .contains(Mc264Hooks.ITEM_DISPLAY + ".filterPotionColor"),
                            "patched 26.4.1 PotionContents.getColorOr calls Mc264ItemDisplay.filterPotionColor");
                    } else if (Mc264Hooks.CLS_SPAWNER_BLOCK_ENTITY.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "serverTick",
                            "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/SpawnerBlockEntity;)V");
                        check(inv.contains(Mc264Hooks.SPAWN_HOOKS + ".onSpawnerBlockEntityServerTick"),
                            "patched 26.4.1 SpawnerBlockEntity.serverTick calls onSpawnerBlockEntityServerTick");
                        check(!inv.contains(Mc264Hooks.CLS_BASE_SPAWNER + ".serverTick"),
                            "patched 26.4.1 SpawnerBlockEntity.serverTick redirects BaseSpawner.serverTick");
                    } else if (Mc264Hooks.CLS_BASE_SPAWNER.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "serverTick",
                            "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V");
                        check(inv.contains(Mc264Hooks.SPAWN_HOOKS + ".onBaseSpawnerCheckObstruction"),
                            "patched 26.4.1 BaseSpawner.serverTick calls onBaseSpawnerCheckObstruction");
                        check(inv.contains(Mc264Hooks.SPAWN_HOOKS + ".onBaseSpawnerFinalizeSpawn"),
                            "patched 26.4.1 BaseSpawner.serverTick calls onBaseSpawnerFinalizeSpawn");
                    } else if (Mc264Hooks.CLS_TRIAL_SPAWNER.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "spawnMob",
                            "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)Ljava/util/Optional;");
                        check(inv.contains(Mc264Hooks.SPAWN_HOOKS + ".onTrialSpawnerCheckRules"),
                            "patched 26.4.1 TrialSpawner.spawnMob calls onTrialSpawnerCheckRules");
                        check(inv.contains(Mc264Hooks.SPAWN_HOOKS + ".onTrialSpawnerFinalizeSpawn"),
                            "patched 26.4.1 TrialSpawner.spawnMob calls onTrialSpawnerFinalizeSpawn");
                    } else if (Mc264Hooks.CLS_VILLAGE_SIEGE.equals(internal)) {
                        check(methodInvokes(patched, "tryToSetupSiege", "(Lnet/minecraft/server/level/ServerLevel;)Z")
                                .contains(Mc264Hooks.SPAWN_HOOKS + ".filterVillageSiegePos"),
                            "patched 26.4.1 VillageSiege.tryToSetupSiege calls Mc264SpawnHooks.filterVillageSiegePos");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "VillageSiege patch is idempotent");
                    } else if (Mc264Hooks.CLS_CONNECTION.equals(internal)) {
                        check(methodInvokes(patched, "channelActive", "(Lio/netty/channel/ChannelHandlerContext;)V")
                                .contains(Mc264Hooks.BULK_NET + ".onChannelActive"),
                            "patched 26.4.1 Connection.channelActive calls Mc264BulkNet.onChannelActive");
                        check(methodInvokes(patched, "channelInactive", "(Lio/netty/channel/ChannelHandlerContext;)V")
                                .contains(Mc264Hooks.BULK_NET + ".onChannelInactive"),
                            "patched 26.4.1 Connection.channelInactive calls Mc264BulkNet.onChannelInactive");
                    } else if (Mc264Hooks.CLS_PLAYER_LIST.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "placeNewPlayer",
                            "(Lnet/minecraft/network/Connection;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/server/network/CommonListenerCookie;)V");
                        check(inv.contains(Mc264Hooks.BULK_NET + ".onPlaceNewPlayer")
                                && inv.contains(Mc264Hooks.ADAPTER + ".onPlayerJoin"),
                            "patched 26.4.1 PlayerList.placeNewPlayer calls Mc264BulkNet.onPlaceNewPlayer and onPlayerJoin");
                        Set<String> respInv = methodInvokes(patched, "respawn",
                            "(Lnet/minecraft/server/level/ServerPlayer;ZLnet/minecraft/world/entity/Entity$RemovalReason;)Lnet/minecraft/server/level/ServerPlayer;");
                        check(respInv.contains(Mc264Hooks.ADAPTER + ".onPlayerRespawn"),
                            "patched 26.4.1 PlayerList.respawn calls onPlayerRespawn");
                    } else if (Mc264Hooks.CLS_ORE_FEATURE.equals(internal)) {
                        check(methodInvokes(patched, "place",
                                "(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z")
                                .contains(Mc264Hooks.ENTITY_MOVES + ".onOrePlace"),
                            "patched 26.4.1 OreFeature.place calls EntityMoves");
                    } else if (Mc264Hooks.CLS_DISPENSER_BLOCK.equals(internal)) {
                        check(methodInvokes(patched, "dispenseFrom",
                                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)V")
                                .contains(Mc264Hooks.CRAFT_BLOCK_OPS + ".onDispenseBehavior"),
                            "patched 26.4.1 DispenserBlock.dispenseFrom redirects to onDispenseBehavior");
                    } else if (Mc264Hooks.CLS_BLOCK_ENTITY_TYPE.equals(internal)) {
                        check(methodInvokes(patched, "isValid", "(Lnet/minecraft/world/level/block/state/BlockState;)Z")
                                .contains(Mc264Hooks.CRAFT_BLOCK_OPS + ".filterBlockEntityValid"),
                            "patched 26.4.1 BlockEntityType.isValid calls filterBlockEntityValid");
                    } else if (Mc264Hooks.CLS_FIRE_BLOCK.equals(internal)) {
                        check(methodInvokes(patched, "getIgniteOdds", "(Lnet/minecraft/world/level/block/state/BlockState;)I")
                                .contains(Mc264Hooks.CRAFT_BLOCK_OPS + ".filterFireIgniteOdds")
                            && methodInvokes(patched, "getBurnOdds", "(Lnet/minecraft/world/level/block/state/BlockState;)I")
                                .contains(Mc264Hooks.CRAFT_BLOCK_OPS + ".filterFireBurnOdds"),
                            "patched 26.4.1 FireBlock filters ignite and burn odds");
                    } else if (Mc264Hooks.CLS_CAMPFIRE_BLOCK.equals(internal)) {
                        check(methodInvokes(patched, "isSmokeSource", "(Lnet/minecraft/world/level/block/state/BlockState;)Z")
                                .contains(Mc264Hooks.CRAFT_BLOCK_OPS + ".filterCampfireSmokeSource"),
                            "patched 26.4.1 CampfireBlock.isSmokeSource calls filterCampfireSmokeSource");
                    } else if (Mc264Hooks.CLS_STRUCTURE_TEMPLATE_POOL.equals(internal)) {
                        check(methodInvokes(patched, "getTemplates", "()Ljava/util/List;")
                                .contains(Mc264Hooks.WORLDGEN_ADDITIONS + ".filterRawTemplates"),
                            "patched 26.4.1 StructureTemplatePool.getTemplates calls filterRawTemplates");
                    } else if (Mc264Hooks.CLS_STRUCTURE_PROCESSOR_LIST.equals(internal)) {
                        check(methodInvokes(patched, "list", "()Ljava/util/List;")
                                .contains(Mc264Hooks.WORLDGEN_ADDITIONS + ".filterProcessorList"),
                            "patched 26.4.1 StructureProcessorList.list calls filterProcessorList");
                    } else if (Mc264Hooks.CLS_JIGSAW_PLACER.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "tryPlacingChildren", Mc264Hooks.DESC_JIGSAW_TRY_PLACING);
                        check(inv.contains(Mc264Hooks.WORLDGEN_ADDITIONS + ".getShuffledTemplates")
                                && !inv.contains(Mc264Hooks.CLS_STRUCTURE_TEMPLATE_POOL + ".getShuffledTemplates"),
                            "patched 26.4.1 JigsawPlacement$Placer.tryPlacingChildren redirects getShuffledTemplates");
                    } else if (Mc264Hooks.CLS_MULTI_NOISE_BIOME_SOURCE.equals(internal)) {
                        check(methodInvokes(patched, "parameters", "()Lnet/minecraft/world/level/biome/Climate$ParameterList;")
                                .contains(Mc264Hooks.BIOME_REGIONS + ".filterParameters"),
                            "patched 26.4.1 MultiNoiseBiomeSource.parameters calls filterParameters");
                        check(methodInvokes(patched, "createResolver",
                                "(Lnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/world/level/biome/NoiseBiomeResolver;")
                                .contains(Mc264Hooks.BIOME_REGIONS + ".wrapResolver"),
                            "patched 26.4.1 MultiNoiseBiomeSource.createResolver calls wrapResolver");
                        check(methodInvokes(patched, "createResolverForChunk",
                                "(Lnet/minecraft/world/level/biome/Climate$Sampler;IIIIII)Lnet/minecraft/world/level/biome/NoiseBiomeResolver;")
                                .contains(Mc264Hooks.BIOME_REGIONS + ".overrideResolverForChunk"),
                            "patched 26.4.1 MultiNoiseBiomeSource.createResolverForChunk calls overrideResolverForChunk");
                    } else if (Mc264Hooks.CLS_BIOME_SOURCE.equals(internal)) {
                        check(methodInvokes(patched, "possibleBiomes", "()Ljava/util/Set;")
                                .contains(Mc264Hooks.BIOME_REGIONS + ".filterPossibleBiomes"),
                            "patched 26.4.1 BiomeSource.possibleBiomes calls filterPossibleBiomes");
                    } else if (Mc264Hooks.CLS_CHUNK_GENERATOR.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "<init>",
                            "(Lnet/minecraft/world/level/biome/BiomeSource;Ljava/util/function/Function;)V");
                        check(inv.contains(Mc264Hooks.BIOME_REGIONS + ".wrapFeaturesPerStep")
                                && !inv.contains("com/google/common/base/Suppliers.memoize"),
                            "patched 26.4.1 ChunkGenerator.<init> redirects Suppliers.memoize to wrapFeaturesPerStep");
                    } else if (Mc264Hooks.CLS_SEQUENCE_RULE.equals(internal)) {
                        check(methodInvokes(patched, "compile",
                                "(Lnet/minecraft/world/level/levelgen/material/MaterialRuleContext;)"
                                    + "Lnet/minecraft/world/level/levelgen/material/rule/RuleEvaluator;")
                                .contains(Mc264Hooks.MATERIAL_RULES + ".overrideSequenceCompile"),
                            "patched 26.4.1 SequenceRule.compile calls overrideSequenceCompile");
                        check(methodInvokes(patched, "sequence", "()Ljava/util/List;")
                                .contains(Mc264Hooks.MATERIAL_RULES + ".filterSequence"),
                            "patched 26.4.1 SequenceRule.sequence calls filterSequence");
                    } else if (Mc264Hooks.CLS_MATERIAL_RULE_HOLDER.equals(internal)) {
                        check(methodInvokes(patched, "compile",
                                "(Lnet/minecraft/world/level/levelgen/material/MaterialRuleContext;)"
                                    + "Lnet/minecraft/world/level/levelgen/material/rule/RuleEvaluator;")
                                .contains(Mc264Hooks.MATERIAL_RULES + ".overrideHolderCompile"),
                            "patched 26.4.1 MaterialRule$HolderHolder.compile calls overrideHolderCompile");
                    } else if (Mc264Hooks.CLS_NOISE_GENERATOR_SETTINGS.equals(internal)) {
                        check(methodInvokes(patched, "materialRule", "()Lnet/minecraft/core/Holder;")
                                .contains(Mc264Hooks.MATERIAL_RULES + ".filterSettingsRule"),
                            "patched 26.4.1 NoiseGeneratorSettings.materialRule calls filterSettingsRule");
                        check(methodInvokes(patched, "aquifers", "()Ljava/util/Optional;")
                                .contains(Mc264Hooks.BIOME_MODIFIERS + ".filterAquifers"),
                            "patched 26.4.1 NoiseGeneratorSettings.aquifers calls filterAquifers");
                    } else if (Mc264Hooks.CLS_BIOME_GENERATION_SETTINGS.equals(internal)) {
                        check(methodInvokes(patched, "features", "()Ljava/util/List;")
                                .contains(Mc264Hooks.BIOME_MODIFIERS + ".filterFeatures"),
                            "patched 26.4.1 BiomeGenerationSettings.features calls filterFeatures");
                        check(methodInvokes(patched, "hasFeature", "(Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;)Z")
                                .contains(Mc264Hooks.BIOME_MODIFIERS + ".filterHasFeature"),
                            "patched 26.4.1 BiomeGenerationSettings.hasFeature calls filterHasFeature");
                    } else if (Mc264Hooks.CLS_BIOME.equals(internal)) {
                        check(methodInvokes(patched, "getGrassColor", "(DD)I")
                                .contains(Mc264Hooks.BLOCK_POLISH + ".filterGrassColor"),
                            "patched 26.4.1 Biome.getGrassColor calls filterGrassColor");
                        check(methodInvokes(patched, "getAttributes",
                                "()Lnet/minecraft/world/attribute/EnvironmentAttributeMap;")
                                .contains(Mc264Hooks.BIOME_MODIFIERS + ".filterBiomeAttributes"),
                            "patched 26.4.1 Biome.getAttributes calls filterBiomeAttributes");
                    } else if (Mc264Hooks.CLS_TEMPLATE_STRUCTURE_PIECE.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "postProcess", Mc264Hooks.DESC_TEMPLATE_PIECE_POST_PROCESS);
                        check(inv.contains(Mc264Hooks.BIOME_MODIFIERS + ".placeTemplateWithRepalettes"),
                            "patched 26.4.1 TemplateStructurePiece.postProcess redirects placeInWorld");
                    } else if (Mc264Hooks.CLS_PARTICLE_RESOURCES.equals(internal)) {
                        Set<String> prInv = methodInvokes(patched, "bootstrap", "(Lnet/minecraft/core/WritableRegistry;)V");
                        check(prInv.contains(Mc264Hooks.CLIENT_REGISTRY_SWAP + ".captureVanillaParticleProvidersOnce")
                                && prInv.contains(Mc264Hooks.PARTICLES + ".onRegisterParticleProviders"),
                            "patched 26.4.1 ParticleResources.bootstrap snapshots vanilla and calls onRegisterParticleProviders");
                        Set<String> prInitInv = methodInvokes(patched, "<init>", "()V");
                        check(prInitInv.contains(Mc264Hooks.CLIENT_REGISTRY_SWAP + ".onParticleResourcesInit"),
                            "patched 26.4.1 ParticleResources.<init> calls onParticleResourcesInit");
                    } else if (Mc264Hooks.CLS_LIVING_ENTITY.equals(internal)) {
                        check(methodInvokes(patched, "hurtServer",
                                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z")
                                .contains(Mc264Hooks.ADAPTER + ".onLivingHurt"),
                            "patched 26.4.1 LivingEntity.hurtServer calls onLivingHurt");
                        check(methodInvokes(patched, "checkTotemDeathProtection",
                                "(Lnet/minecraft/world/damagesource/DamageSource;)Z")
                                .contains(Mc264Hooks.ENTITY_INSPECT + ".onCheckTotemDeathProtection"),
                            "patched 26.4.1 LivingEntity.checkTotemDeathProtection calls onCheckTotemDeathProtection");
                        check(methodInvokes(patched, "getLiquidCollisionShape",
                                "()Lnet/minecraft/world/phys/shapes/VoxelShape;")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".filterLiquidCollisionShape"),
                            "patched 26.4.1 LivingEntity.getLiquidCollisionShape calls filterLiquidCollisionShape");
                        check(methodInvokes(patched, "actuallyHurt",
                                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)V")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".onLivingActuallyHurt"),
                            "patched 26.4.1 LivingEntity.actuallyHurt calls onLivingActuallyHurt");
                        check(methodInvokes(patched, "die",
                                "(Lnet/minecraft/world/damagesource/DamageSource;)V")
                                .contains(Mc264Hooks.ENTITY_INSPECT + ".onLivingDie"),
                            "patched 26.4.1 LivingEntity.die calls onLivingDie");
                        check(methodInvokes(patched, "dropAllDeathLoot",
                                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;)V")
                                .contains(Mc264Hooks.ADAPTER + ".shouldSuppressDeathLoot"),
                            "patched 26.4.1 LivingEntity.dropAllDeathLoot calls shouldSuppressDeathLoot");
                    } else if (Mc264Hooks.CLS_PLAYER.equals(internal)) {
                        Set<String> atkInv = methodInvokes(patched, "attack", "(Lnet/minecraft/world/entity/Entity;)V");
                        check(atkInv.contains(Mc264Hooks.ADAPTER + ".onPlayerAttackBegin")
                                && atkInv.contains(Mc264Hooks.ADAPTER + ".onPlayerAttackEnd"),
                            "patched 26.4.1 Player.attack brackets attack strength capture");
                        check(atkInv.contains(Mc264Hooks.ENTITY_TRAITS + ".scaleCriticalFactor"),
                            "patched 26.4.1 Player.attack calls scaleCriticalFactor");
                        check(methodInvokes(patched, "getDestroySpeed",
                                "(Lnet/minecraft/world/level/block/state/BlockState;)F")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".filterDestroySpeedOnGround"),
                            "patched 26.4.1 Player.getDestroySpeed calls filterDestroySpeedOnGround");
                        check(methodInvokes(patched, "interactOn",
                                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/InteractionResult;")
                                .contains(Mc264Hooks.ENTITY_INSPECT + ".onPlayerInteractOn"),
                            "patched 26.4.1 Player.interactOn calls onPlayerInteractOn");
                    } else if (Mc264Hooks.CLS_SERVER_PLAYER.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "saveParentVehicle",
                            "(Lnet/minecraft/world/level/storage/ValueOutput;)V");
                        check(inv.contains(Mc264Hooks.ADAPTER + ".shouldSkipSaveParentVehicle"),
                            "patched 26.4.1 ServerPlayer.saveParentVehicle calls shouldSkipSaveParentVehicle");
                        Set<String> dieInv = methodInvokes(patched, "die",
                            "(Lnet/minecraft/world/damagesource/DamageSource;)V");
                        check(dieInv.contains(Mc264Hooks.ADAPTER + ".onServerPlayerDie")
                                && dieInv.contains(Mc264Hooks.ADAPTER + ".onPlayerDeath")
                                && dieInv.contains(Mc264Hooks.ADAPTER + ".onAfterPlayerDeath"),
                            "patched 26.4.1 ServerPlayer.die calls onServerPlayerDie, onPlayerDeath, and onAfterPlayerDeath");
                        check(methodInvokes(patched, "initMenu",
                                "(Lnet/minecraft/world/inventory/AbstractContainerMenu;)V")
                                .contains(Mc264Hooks.ADAPTER + ".onServerPlayerInitMenu"),
                            "patched 26.4.1 ServerPlayer.initMenu calls onServerPlayerInitMenu");
                        check(methodInvokes(patched, "doCloseContainer", "()V")
                                .contains(Mc264Hooks.ADAPTER + ".onServerPlayerCloseContainer"),
                            "patched 26.4.1 ServerPlayer.doCloseContainer calls onServerPlayerCloseContainer");
                        check(methodInvokes(patched, "startSleepInBed",
                                "(Lnet/minecraft/world/level/block/AbstractBedBlock;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/attribute/BedRule;Lnet/minecraft/core/BlockPos;)Lcom/mojang/datafixers/util/Either;")
                                .contains(Mc264Hooks.BLOCK_LIFECYCLE + ".onStartSleepInBed"),
                            "patched 26.4.1 ServerPlayer.startSleepInBed calls onStartSleepInBed");
                    } else if (Mc264Hooks.CLS_DOOR_BLOCK.equals(internal)) {
                        check(methodInvokes(patched, "setOpen",
                                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Z)V")
                                .contains(Mc264Hooks.BLOCK_LIFECYCLE + ".onDoorSetOpen"),
                            "patched 26.4.1 DoorBlock.setOpen calls onDoorSetOpen");
                        check(methodInvokes(patched, "onExplosionHit",
                                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/Explosion;Ljava/util/function/BiConsumer;)V")
                                .contains(Mc264Hooks.BLOCK_LIFECYCLE + ".onDoorExplosionSetOpen"),
                            "patched 26.4.1 DoorBlock.onExplosionHit calls onDoorExplosionSetOpen");
                        check(methodInvokes(patched, "neighborChanged",
                                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;Z)V")
                                .contains(Mc264Hooks.BLOCK_LIFECYCLE + ".onRedstoneOpenSetBlock"),
                            "patched 26.4.1 DoorBlock.neighborChanged calls onRedstoneOpenSetBlock");
                    } else if (Mc264Hooks.CLS_TRAP_DOOR_BLOCK.equals(internal)) {
                        check(methodInvokes(patched, "neighborChanged",
                                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;Z)V")
                                .contains(Mc264Hooks.BLOCK_LIFECYCLE + ".onRedstoneOpenSetBlock"),
                            "patched 26.4.1 TrapDoorBlock.neighborChanged calls onRedstoneOpenSetBlock");
                        check(methodInvokes(patched, "onExplosionHit",
                                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/Explosion;Ljava/util/function/BiConsumer;)V")
                                .contains(Mc264Hooks.BLOCK_LIFECYCLE + ".onExplosionOpenChanged"),
                            "patched 26.4.1 TrapDoorBlock.onExplosionHit calls onExplosionOpenChanged");
                        ClassModel tdModel = ClassFile.of().parse(patched);
                        check(tdModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.TRAPDOOR_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 TrapDoorBlock implements TrapDoorAccess");
                        check(tdModel.methods().stream()
                                .anyMatch(mm -> "marrow$getType".equals(mm.methodName().stringValue())
                                    && "()Lnet/minecraft/world/level/block/state/properties/BlockSetType;"
                                        .equals(mm.methodType().stringValue())),
                            "patched 26.4.1 TrapDoorBlock exposes marrow$getType");
                        check(ClassFileHooker.implementFieldAccessors(
                                patched,
                                Mc264Hooks.TRAPDOOR_ACCESS,
                                List.of(),
                                List.of(new ClassFileHooker.MethodInvoker(
                                    "getType",
                                    "()Lnet/minecraft/world/level/block/state/properties/BlockSetType;",
                                    "marrow$getType")),
                                resolver) == null,
                            "TrapDoorAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.TRAPDOOR_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 TrapDoorBlock implements TrapDoorAccess");
                        check(srvPatched != null && methodInvokes(srvPatched, "neighborChanged",
                                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;Z)V")
                                .contains(Mc264Hooks.BLOCK_LIFECYCLE + ".onRedstoneOpenSetBlock"),
                            "dedicated-server 26.4.1 TrapDoorBlock keeps onRedstoneOpenSetBlock hook");
                    } else if (Mc264Hooks.CLS_TADPOLE.equals(internal)) {
                        ClassModel tpModel = ClassFile.of().parse(patched);
                        check(tpModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_TADPOLE_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 Tadpole implements MarrowTadpoleAccess");
                        check(tpModel.methods().stream()
                                .anyMatch(mm -> "marrow$getTicksLeftUntilAdult".equals(mm.methodName().stringValue())
                                    && "()I".equals(mm.methodType().stringValue())),
                            "patched 26.4.1 Tadpole exposes marrow$getTicksLeftUntilAdult()I");
                        check(methodInvokes(patched, "marrow$getTicksLeftUntilAdult", "()I")
                                .contains(Mc264Hooks.CLS_TADPOLE + ".getTicksLeftUntilAdult"),
                            "patched 26.4.1 Tadpole.marrow$getTicksLeftUntilAdult calls getTicksLeftUntilAdult");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "MarrowTadpoleAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_TADPOLE_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 Tadpole implements MarrowTadpoleAccess");
                        check(ClassFileHooker.verify(srvPatched, resolver).isEmpty(),
                            "dedicated-server patched 26.4.1 Tadpole passes ClassFile.verify");
                    } else if (Mc264Hooks.CLS_CAMPFIRE_BLOCK_ENTITY.equals(internal)) {
                        ClassModel cfModel = ClassFile.of().parse(patched);
                        check(cfModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_CAMPFIRE_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 CampfireBlockEntity implements MarrowCampfireAccess");
                        check(cfModel.methods().stream()
                                .anyMatch(mm -> "marrow$getCookingProgress".equals(mm.methodName().stringValue())
                                    && "()[I".equals(mm.methodType().stringValue())
                                    && mm.code().isPresent()
                                    && mm.code().get().elementStream().anyMatch(ce ->
                                        ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                            && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                                            && Mc264Hooks.CLS_CAMPFIRE_BLOCK_ENTITY.equals(fi.owner().asInternalName())
                                            && "cookingProgress".equals(fi.name().stringValue())
                                            && "[I".equals(fi.type().stringValue()))),
                            "patched 26.4.1 CampfireBlockEntity exposes marrow$getCookingProgress()[I via GETFIELD");
                        check(cfModel.methods().stream()
                                .anyMatch(mm -> "marrow$getCookingTime".equals(mm.methodName().stringValue())
                                    && "()[I".equals(mm.methodType().stringValue())
                                    && mm.code().isPresent()
                                    && mm.code().get().elementStream().anyMatch(ce ->
                                        ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                            && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                                            && Mc264Hooks.CLS_CAMPFIRE_BLOCK_ENTITY.equals(fi.owner().asInternalName())
                                            && "cookingTime".equals(fi.name().stringValue())
                                            && "[I".equals(fi.type().stringValue()))),
                            "patched 26.4.1 CampfireBlockEntity exposes marrow$getCookingTime()[I via GETFIELD");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "MarrowCampfireAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_CAMPFIRE_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 CampfireBlockEntity implements MarrowCampfireAccess");
                        check(ClassFileHooker.verify(srvPatched, resolver).isEmpty(),
                            "dedicated-server patched 26.4.1 CampfireBlockEntity passes ClassFile.verify");
                    } else if (Mc264Hooks.CLS_TRIAL_SPAWNER_STATE_DATA.equals(internal)) {
                        ClassModel tsModel = ClassFile.of().parse(patched);
                        check(tsModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_TRIAL_SPAWNER_STATE_DATA_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 TrialSpawnerStateData implements MarrowTrialSpawnerStateDataAccess");
                        check(tsModel.methods().stream()
                                .anyMatch(mm -> "marrow$getCooldownEndsAt".equals(mm.methodName().stringValue())
                                    && "()J".equals(mm.methodType().stringValue())
                                    && mm.code().isPresent()
                                    && mm.code().get().elementStream().anyMatch(ce ->
                                        ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                            && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                                            && Mc264Hooks.CLS_TRIAL_SPAWNER_STATE_DATA.equals(fi.owner().asInternalName())
                                            && "cooldownEndsAt".equals(fi.name().stringValue())
                                            && "J".equals(fi.type().stringValue()))),
                            "patched 26.4.1 TrialSpawnerStateData exposes marrow$getCooldownEndsAt()J via GETFIELD");
                        check(tsModel.methods().stream()
                                .filter(mm -> mm.methodName().stringValue().startsWith("marrow$"))
                                .noneMatch(mm -> mm.code().isPresent()
                                    && mm.code().get().elementStream().anyMatch(ce ->
                                        ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                            && !"cooldownEndsAt".equals(fi.name().stringValue()))),
                            "patched 26.4.1 TrialSpawnerStateData only reads cooldownEndsAt");
                        check(methodInvokes(patched, "marrow$getCooldownEndsAt", "()J").isEmpty(),
                            "patched 26.4.1 TrialSpawnerStateData.marrow$getCooldownEndsAt invokes no methods");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "MarrowTrialSpawnerStateDataAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_TRIAL_SPAWNER_STATE_DATA_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 TrialSpawnerStateData implements MarrowTrialSpawnerStateDataAccess");
                        check(ClassFileHooker.verify(srvPatched, resolver).isEmpty(),
                            "dedicated-server patched 26.4.1 TrialSpawnerStateData passes ClassFile.verify");
                    } else if (Mc264Hooks.CLS_ABSTRACT_VILLAGER.equals(internal)) {
                        ClassModel avModel = ClassFile.of().parse(patched);
                        check(avModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.ABSTRACT_VILLAGER_OFFERS_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 AbstractVillager implements AbstractVillagerOffersAccess");
                        check(avModel.methods().stream()
                                .anyMatch(mm -> "marrow$getRawOffers".equals(mm.methodName().stringValue())
                                    && "()Lnet/minecraft/world/item/trading/MerchantOffers;".equals(mm.methodType().stringValue())
                                    && mm.code().isPresent()
                                    && mm.code().get().elementStream().anyMatch(ce ->
                                        ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                            && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                                            && Mc264Hooks.CLS_ABSTRACT_VILLAGER.equals(fi.owner().asInternalName())
                                            && "offers".equals(fi.name().stringValue())
                                            && "Lnet/minecraft/world/item/trading/MerchantOffers;".equals(fi.type().stringValue()))),
                            "patched 26.4.1 AbstractVillager exposes marrow$getRawOffers via GETFIELD");
                        check(methodInvokes(patched, "marrow$getRawOffers",
                                "()Lnet/minecraft/world/item/trading/MerchantOffers;").isEmpty(),
                            "patched 26.4.1 AbstractVillager.marrow$getRawOffers invokes no methods (never getOffers)");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "AbstractVillagerOffersAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.ABSTRACT_VILLAGER_OFFERS_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 AbstractVillager implements AbstractVillagerOffersAccess");
                        check(ClassFileHooker.verify(srvPatched, resolver).isEmpty(),
                            "dedicated-server patched 26.4.1 AbstractVillager passes ClassFile.verify");
                    } else if (Mc264Hooks.CLS_VILLAGER.equals(internal)) {
                        ClassModel vModel = ClassFile.of().parse(patched);
                        check(vModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_VILLAGER_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 Villager implements MarrowVillagerAccess");
                        check(vModel.methods().stream()
                                .anyMatch(mm -> "marrow$getNumberOfRestocksToday".equals(mm.methodName().stringValue())
                                    && "()I".equals(mm.methodType().stringValue())
                                    && mm.code().isPresent()
                                    && mm.code().get().elementStream().anyMatch(ce ->
                                        ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                            && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                                            && Mc264Hooks.CLS_VILLAGER.equals(fi.owner().asInternalName())
                                            && "numberOfRestocksToday".equals(fi.name().stringValue())
                                            && "I".equals(fi.type().stringValue()))),
                            "patched 26.4.1 Villager exposes marrow$getNumberOfRestocksToday()I via GETFIELD");
                        check(vModel.methods().stream()
                                .anyMatch(mm -> "marrow$getLastRestockGameTime".equals(mm.methodName().stringValue())
                                    && "()J".equals(mm.methodType().stringValue())
                                    && mm.code().isPresent()
                                    && mm.code().get().elementStream().anyMatch(ce ->
                                        ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                            && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                                            && Mc264Hooks.CLS_VILLAGER.equals(fi.owner().asInternalName())
                                            && "lastRestockGameTime".equals(fi.name().stringValue())
                                            && "J".equals(fi.type().stringValue()))),
                            "patched 26.4.1 Villager exposes marrow$getLastRestockGameTime()J via GETFIELD");
                        check(methodInvokes(patched, "updateSpecialPrices",
                                "(Lnet/minecraft/world/entity/player/Player;)V")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".getVillagerReputation"),
                            "patched 26.4.1 Villager keeps getVillagerReputation redirect");
                        check(ClassFileHooker.implementFieldAccessors(
                                patched,
                                Mc264Hooks.IFACE_VILLAGER_ACCESS,
                                List.of(
                                    new ClassFileHooker.FieldAccessor(
                                        "numberOfRestocksToday", "I", "marrow$getNumberOfRestocksToday", null),
                                    new ClassFileHooker.FieldAccessor(
                                        "lastRestockGameTime", "J", "marrow$getLastRestockGameTime", null)),
                                List.of(),
                                resolver) == null,
                            "MarrowVillagerAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_VILLAGER_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 Villager implements MarrowVillagerAccess");
                        check(methodInvokes(srvPatched, "updateSpecialPrices",
                                "(Lnet/minecraft/world/entity/player/Player;)V")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".getVillagerReputation"),
                            "dedicated-server 26.4.1 Villager keeps getVillagerReputation redirect");
                        check(ClassFileHooker.verify(srvPatched, resolver).isEmpty(),
                            "dedicated-server patched 26.4.1 Villager passes ClassFile.verify");
                    } else if (Mc264Hooks.CLS_MOB_EFFECT_INSTANCE.equals(internal)) {
                        ClassModel meiModel = ClassFile.of().parse(patched);
                        check(meiModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_MOB_EFFECT_INSTANCE_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 MobEffectInstance implements MarrowMobEffectInstanceAccess");
                        check(meiModel.fields().stream()
                                .anyMatch(fm -> "marrow$appliedNanos".equals(fm.fieldName().stringValue())
                                    && "J".equals(fm.fieldType().stringValue())),
                            "patched 26.4.1 MobEffectInstance has marrow$appliedNanos:J");
                        check(meiModel.fields().stream()
                                .anyMatch(fm -> "marrow$updatedNanos".equals(fm.fieldName().stringValue())
                                    && "J".equals(fm.fieldType().stringValue())),
                            "patched 26.4.1 MobEffectInstance has marrow$updatedNanos:J");
                        for (String[] sig : new String[][] {
                            { "marrow$getAppliedNanos", "()J" },
                            { "marrow$setAppliedNanos", "(J)V" },
                            { "marrow$getUpdatedNanos", "()J" },
                            { "marrow$setUpdatedNanos", "(J)V" },
                        }) {
                            check(meiModel.methods().stream()
                                    .anyMatch(mm -> sig[0].equals(mm.methodName().stringValue())
                                        && sig[1].equals(mm.methodType().stringValue())),
                                "patched 26.4.1 MobEffectInstance exposes " + sig[0] + sig[1]);
                        }
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "MarrowMobEffectInstanceAccess injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_MOB_EFFECT_INSTANCE_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 MobEffectInstance implements MarrowMobEffectInstanceAccess");
                        Set<String> meiBaseline = new java.util.HashSet<>();
                        for (VerifyError e : ClassFileHooker.verify(raw, resolver)) {
                            meiBaseline.add(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*"));
                        }
                        List<VerifyError> meiErrs = ClassFileHooker.verify(srvPatched, resolver).stream()
                            .filter(e -> !meiBaseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
                            .toList();
                        check(meiErrs.isEmpty(),
                            "dedicated-server patched 26.4.1 MobEffectInstance adds zero ClassFile.verify errors: " + meiErrs);
                    } else if (Mc264Hooks.CLS_ZOMBIE_VILLAGER.equals(internal)) {
                        ClassModel zvModel = ClassFile.of().parse(patched);
                        check(zvModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_ZOMBIE_VILLAGER_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 ZombieVillager implements MarrowZombieVillagerAccess");
                        check(zvModel.methods().stream()
                                .anyMatch(mm -> "marrow$getVillagerConversionTime".equals(mm.methodName().stringValue())
                                    && "()I".equals(mm.methodType().stringValue())
                                    && mm.code().isPresent()
                                    && mm.code().get().elementStream().anyMatch(ce ->
                                        ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                            && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                                            && Mc264Hooks.CLS_ZOMBIE_VILLAGER.equals(fi.owner().asInternalName())
                                            && "villagerConversionTime".equals(fi.name().stringValue())
                                            && "I".equals(fi.type().stringValue()))),
                            "patched 26.4.1 ZombieVillager exposes marrow$getVillagerConversionTime()I via GETFIELD");
                        check(zvModel.methods().stream()
                                .filter(mm -> mm.methodName().stringValue().startsWith("marrow$"))
                                .noneMatch(mm -> mm.code().isPresent()
                                    && mm.code().get().elementStream().anyMatch(ce ->
                                        ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                            && "conversionStarter".equals(fi.name().stringValue()))),
                            "patched 26.4.1 ZombieVillager never exposes conversionStarter");
                        check(methodInvokes(patched, "marrow$getVillagerConversionTime", "()I").isEmpty(),
                            "patched 26.4.1 ZombieVillager.marrow$getVillagerConversionTime invokes no methods");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "MarrowZombieVillagerAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_ZOMBIE_VILLAGER_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 ZombieVillager implements MarrowZombieVillagerAccess");
                        check(ClassFileHooker.verify(srvPatched, resolver).isEmpty(),
                            "dedicated-server patched 26.4.1 ZombieVillager passes ClassFile.verify");
                    } else if (Mc264Hooks.CLS_ARMADILLO.equals(internal)) {
                        ClassModel armModel = ClassFile.of().parse(patched);
                        check(armModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_ARMADILLO_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 Armadillo implements MarrowArmadilloAccess");
                        check(armModel.methods().stream()
                                .anyMatch(mm -> "marrow$getScuteTime".equals(mm.methodName().stringValue())
                                    && "()I".equals(mm.methodType().stringValue())
                                    && mm.code().isPresent()
                                    && mm.code().get().elementStream().anyMatch(ce ->
                                        ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                            && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                                            && Mc264Hooks.CLS_ARMADILLO.equals(fi.owner().asInternalName())
                                            && "scuteTime".equals(fi.name().stringValue())
                                            && "I".equals(fi.type().stringValue()))),
                            "patched 26.4.1 Armadillo exposes marrow$getScuteTime()I via GETFIELD");
                        check(methodInvokes(patched, "marrow$getScuteTime", "()I").isEmpty(),
                            "patched 26.4.1 Armadillo.marrow$getScuteTime invokes no methods");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "MarrowArmadilloAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.IFACE_ARMADILLO_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 Armadillo implements MarrowArmadilloAccess");
                        check(ClassFileHooker.verify(srvPatched, resolver).isEmpty(),
                            "dedicated-server patched 26.4.1 Armadillo passes ClassFile.verify");
                    } else if (Mc264Hooks.CLS_ITEM_DISPLAY.equals(internal)) {
                        ClassModel idModel = ClassFile.of().parse(patched);
                        check(idModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.ITEM_DISPLAY_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 Display$ItemDisplay implements ItemDisplayAccess");
                        check(idModel.methods().stream()
                                .anyMatch(mm -> "marrow$getItemStack".equals(mm.methodName().stringValue())
                                    && "()Lnet/minecraft/world/item/ItemStack;".equals(mm.methodType().stringValue())),
                            "patched 26.4.1 Display$ItemDisplay exposes marrow$getItemStack");
                        check(methodInvokes(patched, "marrow$getItemStack", "()Lnet/minecraft/world/item/ItemStack;")
                                .contains(Mc264Hooks.CLS_ITEM_DISPLAY + ".getItemStack"),
                            "patched 26.4.1 Display$ItemDisplay.marrow$getItemStack calls getItemStack");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "ItemDisplayAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.ITEM_DISPLAY_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 Display$ItemDisplay implements ItemDisplayAccess");
                        check(ClassFileHooker.verify(srvPatched, resolver).isEmpty(),
                            "dedicated-server patched 26.4.1 Display$ItemDisplay passes ClassFile.verify");
                    } else if (Mc264Hooks.CLS_BLOCK_DISPLAY.equals(internal)) {
                        ClassModel bdModel = ClassFile.of().parse(patched);
                        check(bdModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.BLOCK_DISPLAY_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 Display$BlockDisplay implements BlockDisplayAccess");
                        check(bdModel.methods().stream()
                                .anyMatch(mm -> "marrow$getBlockState".equals(mm.methodName().stringValue())
                                    && "()Lnet/minecraft/world/level/block/state/BlockState;".equals(mm.methodType().stringValue())),
                            "patched 26.4.1 Display$BlockDisplay exposes marrow$getBlockState");
                        check(methodInvokes(patched, "marrow$getBlockState", "()Lnet/minecraft/world/level/block/state/BlockState;")
                                .contains(Mc264Hooks.CLS_BLOCK_DISPLAY + ".getBlockState"),
                            "patched 26.4.1 Display$BlockDisplay.marrow$getBlockState calls getBlockState");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "BlockDisplayAccess accessor injection is idempotent");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && ClassFile.of().parse(srvPatched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.BLOCK_DISPLAY_ACCESS.equals(ie.asInternalName())),
                            "dedicated-server 26.4.1 Display$BlockDisplay implements BlockDisplayAccess");
                        check(ClassFileHooker.verify(srvPatched, resolver).isEmpty(),
                            "dedicated-server patched 26.4.1 Display$BlockDisplay passes ClassFile.verify");
                    } else if (Mc264Hooks.CLS_FENCE_GATE_BLOCK.equals(internal)) {
                        check(methodInvokes(patched, "neighborChanged",
                                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;Z)V")
                                .contains(Mc264Hooks.BLOCK_LIFECYCLE + ".onRedstoneOpenSetBlock"),
                            "patched 26.4.1 FenceGateBlock.neighborChanged calls onRedstoneOpenSetBlock");
                        check(methodInvokes(patched, "onExplosionHit",
                                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/Explosion;Ljava/util/function/BiConsumer;)V")
                                .contains(Mc264Hooks.BLOCK_LIFECYCLE + ".onExplosionOpenChanged"),
                            "patched 26.4.1 FenceGateBlock.onExplosionHit calls onExplosionOpenChanged");
                    } else if (Mc264Hooks.CLS_CREATE_WORLD_MORE_TAB.equals(internal)) {
                        check(methodInvokes(patched, "<init>",
                                "(Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;)V")
                                .contains(Mc264Hooks.SCREEN_HOOKS + ".onCreateWorldMoreTabInit"),
                            "patched 26.4.1 CreateWorldScreen$MoreTab.<init> calls onCreateWorldMoreTabInit");
                    } else if (Mc264Hooks.CLS_GIVE_GIFT_TO_HERO.equals(internal)) {
                        check(methodInvokes(patched, "getLootTableToThrow",
                                "(Lnet/minecraft/world/entity/npc/villager/Villager;)Lnet/minecraft/resources/ResourceKey;")
                                .contains(Mc264Hooks.VILLAGER_POI + ".filterHeroGiftLootTable"),
                            "patched 26.4.1 GiveGiftToHero.getLootTableToThrow calls filterHeroGiftLootTable");
                    } else if (Mc264Hooks.CLS_DEDICATED_SERVER.equals(internal)) {
                        check(methodInvokes(patched, "isUnderSpawnProtection",
                                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;)Z")
                                .contains(Mc264Hooks.WORLD_OPS + ".shouldBypassSpawnProtection"),
                            "patched 26.4.1 DedicatedServer.isUnderSpawnProtection calls shouldBypassSpawnProtection");
                    } else if (Mc264Hooks.CLS_WORLD_DIMENSIONS.equals(internal)) {
                        check(methodInvokes(patched, "bake", Mc264Hooks.DESC_WORLD_DIMENSIONS_BAKE)
                                .contains(Mc264Hooks.ADAPTER + ".filterBakedDimensions"),
                            "patched 26.4.1 WorldDimensions.bake calls Mc264Adapter.filterBakedDimensions");
                    } else if (Mc264Hooks.CLS_TAG_LOADER.equals(internal)) {
                        Set<String> tlInv = methodInvokes(patched, "loadPendingTags",
                            "(Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/core/Registry;)Ljava/util/Optional;");
                        check(tlInv.contains(Mc264Hooks.RECIPE_CONDITIONS + ".prepareTagReloadAndRecord"),
                            "patched 26.4.1 TagLoader.loadPendingTags calls prepareTagReloadAndRecord");
                        check(!tlInv.contains("net/minecraft/core/Registry.prepareTagReload"),
                            "patched 26.4.1 TagLoader.loadPendingTags redirects Registry.prepareTagReload");
                    } else if (Mc264Hooks.CLS_REGISTRY_PENDING_REGISTRATION.equals(internal)) {
                        Set<String> prInv = methodInvokes(patched, "loadFromResource",
                            "(Lcom/mojang/serialization/Decoder;Lnet/minecraft/resources/RegistryOps;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/server/packs/resources/Resource;)Lcom/mojang/datafixers/util/Either;");
                        check(prInv.contains(Mc264Hooks.RECIPE_CONDITIONS + ".parseRegistryElement"),
                            "patched 26.4.1 PendingRegistration.loadFromResource calls parseRegistryElement");
                        check(!prInv.contains("com/mojang/serialization/Decoder.parse"),
                            "patched 26.4.1 PendingRegistration.loadFromResource redirects Decoder.parse");
                    } else if (Mc264Hooks.CLS_END_PLATFORM_FEATURE.equals(internal)) {
                        check(methodInvokes(patched, "createEndPlatform",
                                "(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Z)V")
                                .contains(Mc264Hooks.WORLD_OPS + ".shouldSkipEndPlatformReplace"),
                            "patched 26.4.1 EndPlatformFeature.createEndPlatform calls shouldSkipEndPlatformReplace");
                    } else if (Mc264Hooks.CLS_MULTI_PLAYER_GAME_MODE.equals(internal)) {
                        check(methodInvokes(patched, "startDestroyBlock", "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z")
                                .contains(Mc264Hooks.BLOCK_OPS_CLIENT + ".filterCreativeInstabuild"),
                            "patched 26.4.1 MultiPlayerGameMode.startDestroyBlock filters instabuild");
                        check(methodInvokes(patched, "continueDestroyBlock", "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z")
                                .contains(Mc264Hooks.BLOCK_OPS_CLIENT + ".filterCreativeInstabuild"),
                            "patched 26.4.1 MultiPlayerGameMode.continueDestroyBlock filters instabuild");
                    } else if (Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE.equals(internal)) {
                        check(methodInvokes(patched, "handleBlockBreakAction",
                                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket$Action;Lnet/minecraft/core/Direction;II)V")
                                .contains(Mc264Hooks.BLOCK_OPS + ".filterCreativeInstabuild"),
                            "patched 26.4.1 ServerPlayerGameMode.handleBlockBreakAction filters instabuild");
                        Set<String> inv = methodInvokes(patched, "destroyBlock", "(Lnet/minecraft/core/BlockPos;)Z");
                        check(inv.contains(Mc264Hooks.ADAPTER + ".onBeforeDestroyBlock")
                                && inv.contains(Mc264Hooks.ADAPTER + ".onAfterDestroyBlock"),
                            "patched 26.4.1 ServerPlayerGameMode.destroyBlock brackets with onBefore/onAfterDestroyBlock");
                        boolean hasCatchAll = false;
                        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(patched).methods()) {
                            if ("destroyBlock".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                                hasCatchAll = mm.code().get().exceptionHandlers().stream()
                                    .anyMatch(eh -> eh.catchType().isEmpty());
                            }
                        }
                        check(hasCatchAll, "patched 26.4.1 destroyBlock installs catch-all FINALLY handler");
                        Set<String> uioInv = methodInvokes(patched, "useItemOn",
                            "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;");
                        check(uioInv.contains(Mc264Hooks.ADAPTER + ".onBeforeUseItemOn")
                                && uioInv.contains(Mc264Hooks.ADAPTER + ".onBlockStateUseItemOn")
                                && uioInv.contains(Mc264Hooks.ADAPTER + ".onBlockStateUseWithoutItem")
                                && !uioInv.contains("net/minecraft/world/level/block/state/BlockState.useItemOn")
                                && !uioInv.contains("net/minecraft/world/level/block/state/BlockState.useWithoutItem")
                                && uioInv.contains(Mc264Hooks.ADAPTER + ".onAfterUseItemOn"),
                            "patched 26.4.1 ServerPlayerGameMode.useItemOn brackets and redirects BlockState use calls");
                        Set<String> uiInv = methodInvokes(patched, "useItem",
                            "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;");
                        check(uiInv.contains(Mc264Hooks.ADAPTER + ".onBeforeUseItem"),
                            "patched 26.4.1 ServerPlayerGameMode.useItem calls onBeforeUseItem");
                    } else if (Mc264Hooks.CLS_BLOCK_ITEM.equals(internal)) {
                        String placeDesc = "(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;";
                        Set<String> placeInv = methodInvokes(patched, "place", placeDesc);
                        check(placeInv.contains(Mc264Hooks.ADAPTER + ".onBlockItemSetPlacedBy")
                                && !placeInv.contains("net/minecraft/world/level/block/Block.setPlacedBy"),
                            "patched 26.4.1 BlockItem.place redirects Block.setPlacedBy to onBlockItemSetPlacedBy");
                        check(invokesBefore(patched, "place", placeDesc,
                                Mc264Hooks.ADAPTER + ".onEnterBlockItemPlace",
                                Mc264Hooks.ADAPTER + ".onBeforeBlockItemPlaceBlock")
                                && invokesBefore(patched, "place", placeDesc,
                                    Mc264Hooks.ADAPTER + ".onBeforeBlockItemPlaceBlock",
                                    Mc264Hooks.CLS_BLOCK_ITEM + ".placeBlock")
                                && invokesBefore(patched, "place", placeDesc,
                                    Mc264Hooks.CLS_BLOCK_ITEM + ".placeBlock",
                                    Mc264Hooks.ADAPTER + ".onBlockItemSetPlacedBy")
                                && invokesBefore(patched, "place", placeDesc,
                                    Mc264Hooks.ADAPTER + ".onBlockItemSetPlacedBy",
                                    Mc264Hooks.ADAPTER + ".isCurrentBlockItemPlaceCancelled")
                                && invokesBefore(patched, "place", placeDesc,
                                    Mc264Hooks.ADAPTER + ".isCurrentBlockItemPlaceCancelled",
                                    "net/minecraft/advancements/triggers/ItemUsedOnLocationTrigger.trigger")
                                && invokesBefore(patched, "place", placeDesc,
                                    Mc264Hooks.ADAPTER + ".isCurrentBlockItemPlaceCancelled",
                                    "net/minecraft/world/item/ItemStack.consume"),
                            "patched 26.4.1 BlockItem.place orders enter/before/placeBlock/setPlacedBy/cancel/consume (#954)");
                        check(Mc264Hooks.patchBlockItemPlaceCancel(patched, resolver) == null,
                            "patchBlockItemPlaceCancel is idempotent on already-patched 26.4.1 BlockItem");
                        testRealBlockItemPlaceExecution(patched, "real-26.4.1(client)");
                    } else if (Mc264Hooks.CLS_SERVER_MAIN.equals(internal) || Mc264Hooks.CLS_CLIENT_MAIN.equals(internal)) {
                        Set<String> mainInv = methodInvokes(patched, "main", "([Ljava/lang/String;)V");
                        check(mainInv.contains(Mc264Hooks.AGENT_BOOT + ".addGameShutdownHook")
                                && !mainInv.contains("java/lang/Runtime.addShutdownHook"),
                            "patched 26.4.1 " + internal + ".main registers its shutdown hook through HostCoreAgent.Boot");
                    } else if (Mc264Hooks.CLS_SERVER.equals(internal)) {
                        ClassModel sm = ClassFile.of().parse(patched);
                        int iBefore = -1, iSave = -1, iStop = -1, stopCalls = 0;
                        boolean sawTypedBeforeCatchAll = false;
                        boolean hasCatchAll = false;
                        for (java.lang.classfile.MethodModel mm : sm.methods()) {
                            if (!"stopServer".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) continue;
                            int k = 0;
                            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                                    String n = ii.name().stringValue();
                                    if ("onBeforeServerStop".equals(n) && iBefore < 0) iBefore = k;
                                    if ("saveAllChunks".equals(n)) iSave = k;
                                    if ("onServerStop".equals(n)) {
                                        if (iStop < 0) iStop = k;
                                        stopCalls++;
                                    }
                                    k++;
                                }
                            }
                            int lastTyped = -1, firstCatchAll = -1, ei = 0;
                            for (java.lang.classfile.instruction.ExceptionCatch eh : mm.code().get().exceptionHandlers()) {
                                if (eh.catchType().isPresent()) {
                                    lastTyped = ei;
                                } else if (firstCatchAll < 0) {
                                    firstCatchAll = ei;
                                }
                                ei++;
                            }
                            hasCatchAll = firstCatchAll >= 0;
                            sawTypedBeforeCatchAll = hasCatchAll && (lastTyped < 0 || lastTyped < firstCatchAll);
                        }
                        check(iBefore >= 0 && iSave > iBefore && iStop > iSave && stopCalls >= 2,
                            "patched 26.4.1 stopServer orders onBeforeServerStop < saveAllChunks < onServerStop (return + finally)");
                        check(hasCatchAll && sawTypedBeforeCatchAll,
                            "patched 26.4.1 stopServer places catch-all FINALLY after original typed handlers");
                    } else if (Mc264Hooks.CLS_ENTITY_STORAGE.equals(internal)) {
                        Set<String> inv = methodInvokes(patched, "storeEntities",
                            "(Lnet/minecraft/world/level/entity/ChunkEntities;)V");
                        check(inv.contains(Mc264Hooks.ADAPTER + ".onStoreChunkEntities")
                                && !inv.contains("net/minecraft/nbt/CompoundTag.put"),
                            "patched 26.4.1 EntityStorage.storeEntities redirects CompoundTag.put");
                    } else if (Mc264Hooks.CLS_LEVEL_CHUNK.equals(internal)) {
                        java.lang.classfile.ClassModel lcm = java.lang.classfile.ClassFile.of().parse(patched);
                        int promotedCalls = 0;
                        int unsavedCalls = 0;
                        int otherInitPromotedCalls = 0;
                        String promoDesc = "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V";
                        for (java.lang.classfile.MethodModel mm : lcm.methods()) {
                            if (mm.code().isEmpty()) {
                                continue;
                            }
                            String mn = mm.methodName().stringValue();
                            String md = mm.methodType().stringValue();
                            for (java.lang.classfile.CodeElement el : mm.code().get()) {
                                if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                    && "com/marrow/mc264/Mc264Adapter".equals(inv.owner().asInternalName())) {
                                    if ("onLevelChunkPromoted".equals(inv.name().stringValue())) {
                                        if ("<init>".equals(mn) && promoDesc.equals(md)) {
                                            promotedCalls++;
                                        } else {
                                            otherInitPromotedCalls++;
                                        }
                                    } else if ("onLevelChunkUnsavedListenerSet".equals(inv.name().stringValue())
                                        && "setUnsavedListener".equals(mn)) {
                                        unsavedCalls++;
                                    }
                                }
                            }
                        }
                        check(promotedCalls == 1, "patched LevelChunk ProtoChunk <init> calls onLevelChunkPromoted once, got " + promotedCalls);
                        check(otherInitPromotedCalls == 0, "other LevelChunk constructors skip onLevelChunkPromoted, got " + otherInitPromotedCalls);
                        check(unsavedCalls == 1, "patched LevelChunk.setUnsavedListener calls onLevelChunkUnsavedListenerSet once, got " + unsavedCalls);
                        String sbsDesc = "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Lnet/minecraft/world/level/block/state/BlockState;";
                        check(invokesBefore(patched, "setBlockState", sbsDesc,
                                Mc264Hooks.ADAPTER + ".onBeforeLevelChunkSetBlock",
                                "net/minecraft/world/level/chunk/LevelChunkSection.setBlockState")
                                && invokesBefore(patched, "setBlockState", sbsDesc,
                                    "net/minecraft/world/level/chunk/LevelChunkSection.setBlockState",
                                    "com/marrow/mc264/EntityMoves.onBlockSet"),
                            "patched 26.4.1 LevelChunk.setBlockState orders onBeforeLevelChunkSetBlock < section.setBlockState < onBlockSet (#954)");
                    } else if (Mc264Hooks.CLS_CREATIVE_SCREEN.equals(internal)) {
                        ClassModel crModel = ClassFile.of().parse(patched);
                        check(crModel.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.CREATIVE_SCREEN_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 CreativeModeInventoryScreen implements CreativeScreenAccess");
                        check(crModel.methods().stream()
                                .anyMatch(mm -> "marrow$destroyItemSlot".equals(mm.methodName().stringValue())),
                            "patched 26.4.1 CreativeModeInventoryScreen defines marrow$destroyItemSlot");
                        Set<String> initInv = methodInvokes(patched, "init", "()V");
                        check(initInv.contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".visibleTabs")
                                && !initInv.contains(Mc264Hooks.CLS_CREATIVE_MODE_TABS + ".tabs"),
                            "patched 26.4.1 CreativeModeInventoryScreen.init redirects CreativeModeTabs.tabs");
                        boolean sawSelectedTabIntoVisibleTabs = false;
                        for (java.lang.classfile.MethodModel mm : ClassFile.of().parse(patched).methods()) {
                            if ("init".equals(mm.methodName().stringValue())
                                && "()V".equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                java.lang.classfile.CodeElement prev = null;
                                for (java.lang.classfile.CodeElement el : mm.code().get()) {
                                    if (el instanceof java.lang.classfile.instruction.InvokeInstruction ii
                                        && Mc264Hooks.CREATIVE_TAB_PAGES.equals(ii.owner().asInternalName())
                                        && "visibleTabs".equals(ii.name().stringValue())
                                        && "(Lnet/minecraft/world/item/CreativeModeTab;)Ljava/util/List;".equals(ii.type().stringValue())
                                        && prev instanceof java.lang.classfile.instruction.FieldInstruction fi
                                        && fi.opcode() == java.lang.classfile.Opcode.GETSTATIC
                                        && Mc264Hooks.CLS_CREATIVE_SCREEN.equals(fi.owner().asInternalName())
                                        && "selectedTab".equals(fi.name().stringValue())) {
                                        sawSelectedTabIntoVisibleTabs = true;
                                    }
                                    if (el instanceof java.lang.classfile.Instruction) {
                                        prev = el;
                                    }
                                }
                            }
                        }
                        check(sawSelectedTabIntoVisibleTabs,
                            "patched 26.4.1 CreativeModeInventoryScreen.init passes getstatic selectedTab to visibleTabs");
                        check(initInv.contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".displayRow")
                                && !initInv.contains(Mc264Hooks.CLS_CREATIVE_MODE_TAB + ".row"),
                            "patched 26.4.1 CreativeModeInventoryScreen.init redirects CreativeModeTab.row");
                        check(initInv.contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".displayColumn")
                                && !initInv.contains(Mc264Hooks.CLS_CREATIVE_MODE_TAB + ".column"),
                            "patched 26.4.1 CreativeModeInventoryScreen.init redirects CreativeModeTab.column");
                        check(initInv.contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".onAfterInit"),
                            "patched 26.4.1 CreativeModeInventoryScreen.init calls onAfterInit");
                        Set<String> bgInv = methodInvokes(patched, "extractBackground",
                            "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V");
                        check(bgInv.contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".displayRow")
                                && !bgInv.contains(Mc264Hooks.CLS_CREATIVE_MODE_TAB + ".row"),
                            "patched 26.4.1 CreativeModeInventoryScreen.extractBackground redirects CreativeModeTab.row");
                        check(methodInvokes(patched, "showTab", "(Lnet/minecraft/world/item/CreativeModeTab;)V")
                                .contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".onShowTab"),
                            "patched 26.4.1 CreativeModeInventoryScreen.showTab calls onShowTab");
                        check(methodInvokes(patched, "selectTab", "(Lnet/minecraft/world/item/CreativeModeTab;)V")
                                .contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".onSelectTab"),
                            "patched 26.4.1 CreativeModeInventoryScreen.selectTab calls onSelectTab");
                        check(methodInvokes(patched, "extractRenderState", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V")
                                .contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".onExtractRenderState"),
                            "patched 26.4.1 CreativeModeInventoryScreen.extractRenderState calls onExtractRenderState");
                        check(methodInvokes(patched, "mouseClicked", "(Lnet/minecraft/client/input/MouseButtonEvent;Z)Z")
                                .contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".onMouseClicked"),
                            "patched 26.4.1 CreativeModeInventoryScreen.mouseClicked calls onMouseClicked");
                        check(methodInvokes(patched, "hasClickedOutside", "(DD)Z")
                                .contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".isTabBarOrPageButtonOver"),
                            "patched 26.4.1 CreativeModeInventoryScreen.hasClickedOutside calls isTabBarOrPageButtonOver");
                        check(methodInvokes(patched, "removed", "()V")
                                .contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".onRemoved"),
                            "patched 26.4.1 CreativeModeInventoryScreen.removed calls onRemoved");
                        Set<String> resetInv = methodInvokes(patched, "marrow$resetStaticState", "()V");
                        check(resetInv.contains(Mc264Hooks.CLS_CREATIVE_MODE_TABS + ".getDefaultTab")
                                && resetInv.contains("net/minecraft/world/SimpleContainer.clearContent"),
                            "patched 26.4.1 CreativeModeInventoryScreen.marrow$resetStaticState resets tab + CONTAINER");
                        check(methodInvokes(patched, "<clinit>", "()V")
                                .contains(Mc264Hooks.CREATIVE_RESET + ".registerScreenResetter"),
                            "patched 26.4.1 CreativeModeInventoryScreen.<clinit> registers screen resetter");
                        check(Mc264Hooks.patchCreativeModeInventoryScreen(patched, resolver) == null,
                            "CreativeModeInventoryScreen static resetter patch is idempotent");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips CreativeModeInventoryScreen");
                    } else if (Mc264Hooks.CLS_MAPPED_REGISTRY.equals(internal)) {
                        ClassModel cm = ClassFile.of().parse(patched);
                        check(cm.interfaces().stream().anyMatch(
                                ie -> Mc264Hooks.IFACE_REGISTRY_RESET.equals(ie.asInternalName())),
                            "patched MappedRegistry implements MarrowRegistryReset");
                        Set<String> mnames = new java.util.HashSet<>();
                        for (java.lang.classfile.MethodModel mm : cm.methods()) {
                            mnames.add(mm.methodName().stringValue() + mm.methodType().stringValue());
                        }
                        for (String sig : List.of(
                            "marrow$isIntrusive()Z",
                            "marrow$isFrozen()Z",
                            "marrow$lifecycle()Ljava/lang/Object;",
                            "marrow$frozenTagKeys()Ljava/util/Set;",
                            "marrow$captureBoundTags()Ljava/lang/Object;",
                            "marrow$restoreBoundTags(Ljava/lang/Object;)V",
                            "marrow$bindUnboundFrozenTagsToEmpty()V",
                            "marrow$rebuildComponentLookup()V",
                            "marrow$revertAndUnfreeze(IZLjava/lang/Object;Ljava/util/Set;)V"
                        )) {
                            check(mnames.contains(sig), "patched MappedRegistry defines " + sig);
                        }
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "MappedRegistry patch is idempotent");
                    } else if (Mc264Hooks.CLS_ID_MAPPER.equals(internal)) {
                        ClassModel cm = ClassFile.of().parse(patched);
                        check(cm.interfaces().stream().anyMatch(
                                ie -> Mc264Hooks.IFACE_ID_MAPPER_RESET.equals(ie.asInternalName())),
                            "patched IdMapper implements MarrowIdMapperReset");
                        check(methodInvokes(patched, "marrow$truncate", "(I)V")
                                .contains(Mc264Hooks.REGISTRY_SWAP + ".truncateIdMapperBacking"),
                            "patched IdMapper.marrow$truncate delegates to truncateIdMapperBacking");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "IdMapper patch is idempotent");
                    } else if (Mc264Hooks.CLS_DATA_COMPONENT_INITIALIZERS.equals(internal)) {
                        ClassModel cm = ClassFile.of().parse(patched);
                        check(cm.interfaces().stream().anyMatch(
                                ie -> Mc264Hooks.IFACE_LIST_RESET.equals(ie.asInternalName())),
                            "patched DataComponentInitializers implements MarrowListReset");
                        check(methodInvokes(patched, "marrow$truncate", "(I)V")
                                .contains(Mc264Hooks.REGISTRY_SWAP + ".truncateList"),
                            "patched DataComponentInitializers.marrow$truncate delegates to truncateList");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "DataComponentInitializers patch is idempotent");
                    } else if (Mc264Hooks.CLS_STAT_TYPE.equals(internal)) {
                        ClassModel cm = ClassFile.of().parse(patched);
                        check(cm.interfaces().stream().anyMatch(
                                ie -> Mc264Hooks.IFACE_STAT_TYPE_RESET.equals(ie.asInternalName())),
                            "patched StatType implements MarrowStatTypeReset");
                        check(methodInvokes(patched, "marrow$pruneUnregistered", "()I")
                                .contains(Mc264Hooks.REGISTRY_SWAP + ".pruneStatTypeMap"),
                            "patched StatType.marrow$pruneUnregistered delegates to pruneStatTypeMap");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "StatType patch is idempotent");
                    } else if (Mc264Hooks.CLS_CREATIVE_MODE_TAB.equals(internal)) {
                        check(methodInvokes(patched, "getIconItem", "()Lnet/minecraft/world/item/ItemStack;")
                                .contains(Mc264Hooks.CREATIVE_VARIANTS + ".overrideIconItem"),
                            "patched CreativeModeTab.getIconItem hooks Mc264CreativeVariants.overrideIconItem");
                        check(methodInvokes(patched, "buildContents",
                                "(Lnet/minecraft/world/item/CreativeModeTab$ItemDisplayParameters;)V")
                                .contains(Mc264Hooks.ADAPTER + ".onBuildCreativeTabContents"),
                            "patched CreativeModeTab.buildContents hooks Mc264Adapter.onBuildCreativeTabContents");
                    } else if (Mc264Hooks.CLS_CREATIVE_MODE_TABS.equals(internal)) {
                        ClassModel cm = ClassFile.of().parse(patched);
                        check(cm.methods().stream().anyMatch(mm ->
                                "marrow$clearCachedParameters".equals(mm.methodName().stringValue())
                                    && "()V".equals(mm.methodType().stringValue())),
                            "patched CreativeModeTabs defines marrow$clearCachedParameters()V");
                        check(methodInvokes(patched, "<clinit>", "()V")
                                .contains(Mc264Hooks.CREATIVE_RESET + ".registerTabsResetter"),
                            "patched CreativeModeTabs.<clinit> registers tabs resetter");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "CreativeModeTabs patch is idempotent");
                    } else if (Mc264Hooks.CLS_CLIENT_PACKET_LISTENER.equals(internal)) {
                        for (String[] spec : new String[][] {
                            { "handleLogin", "(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V", "onClientLogin" },
                            { "handleRespawn", "(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V", "onClientRespawn" },
                        }) {
                            java.util.List<String> order = new java.util.ArrayList<>();
                            for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                                if (spec[0].equals(mm.methodName().stringValue())
                                    && spec[1].equals(mm.methodType().stringValue())
                                    && mm.code().isPresent()) {
                                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                            order.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                        }
                                    }
                                }
                            }
                            int setLvlIdx = order.indexOf("net/minecraft/client/Minecraft.setLevel");
                            int hookIdx = order.indexOf(Mc264Hooks.WORLD_IDENTITY_CLIENT + "." + spec[2]);
                            check(setLvlIdx >= 0 && hookIdx > setLvlIdx,
                                "patched 26.4.1 ClientPacketListener." + spec[0] + " calls " + spec[2]
                                    + " after Minecraft.setLevel: " + order);
                        }
                        for (String[] spec : new String[][] {
                            { "handleEntityEvent", "(Lnet/minecraft/network/protocol/game/ClientboundEntityEventPacket;)V", "onClientEntityEvent" },
                            { "handleSoundEvent", "(Lnet/minecraft/network/protocol/game/ClientboundSoundPacket;)V", "onClientSoundEvent" },
                            { "handleSoundEntityEvent", "(Lnet/minecraft/network/protocol/game/ClientboundSoundEntityPacket;)V", "onClientSoundEntityEvent" },
                        }) {
                            java.util.List<String> order = new java.util.ArrayList<>();
                            for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                                if (spec[0].equals(mm.methodName().stringValue())
                                    && spec[1].equals(mm.methodType().stringValue())
                                    && mm.code().isPresent()) {
                                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                            order.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                        }
                                    }
                                }
                            }
                            int ensureIdx = order.indexOf("net/minecraft/network/protocol/PacketUtils.ensureRunningOnSameThread");
                            int hookIdx = order.indexOf(Mc264Hooks.CLIENT_PARTICLES + "." + spec[2]);
                            int lastHookIdx = order.lastIndexOf(Mc264Hooks.CLIENT_PARTICLES + "." + spec[2]);
                            check(ensureIdx >= 0 && hookIdx == ensureIdx + 1 && hookIdx == lastHookIdx,
                                "patched 26.4.1 ClientPacketListener." + spec[0] + " calls " + spec[2]
                                    + " once immediately after ensureRunningOnSameThread: " + order);
                        }
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ClientPacketListener");
                    } else if (Mc264Hooks.CLS_TEXTURE_ATLAS.equals(internal)) {
                        var inv = methodInvokes(patched, "upload",
                            "(Lnet/minecraft/client/renderer/texture/SpriteLoader$Preparations;)V");
                        check(inv.contains(Mc264Hooks.BLOCK_APPEARANCE + ".onTextureAtlasUploadHead"),
                            "patched 26.4.1 TextureAtlas.upload calls onTextureAtlasUploadHead");
                        check(inv.contains(Mc264Hooks.ADAPTER + ".onTextureAtlasUpload"),
                            "patched 26.4.1 TextureAtlas.upload keeps onTextureAtlasUpload tail");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 TextureAtlas");
                    } else if (Mc264Hooks.CLS_SPRITE_CONTENTS.equals(internal)) {
                        check(methodInvokes(patched, "uploadFirstFrame",
                                "(Lcom/mojang/renderpearl/api/textures/GpuTexture;I)V")
                                .contains(Mc264Hooks.BLOCK_APPEARANCE + ".onSpriteUploadFirstFrame"),
                            "patched 26.4.1 SpriteContents.uploadFirstFrame calls onSpriteUploadFirstFrame");
                        check(methodInvokes(patched, "createAnimationState",
                                "(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;I)Lnet/minecraft/client/renderer/texture/SpriteContents$AnimationState;")
                                .contains(Mc264Hooks.BLOCK_APPEARANCE + ".onSpriteCreateAnimationState"),
                            "patched 26.4.1 SpriteContents.createAnimationState calls onSpriteCreateAnimationState");
                        boolean readsOriginal = false;
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                            if ("uploadFirstFrame".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                                        && "originalImage".equals(fi.name().stringValue())
                                        && "Lcom/mojang/blaze3d/platform/NativeImage;".equals(fi.type().stringValue())) {
                                        readsOriginal = true;
                                    }
                                }
                            }
                        }
                        check(readsOriginal, "patched 26.4.1 SpriteContents.uploadFirstFrame reads originalImage");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 SpriteContents");
                    } else if (Mc264Hooks.CLS_MODEL_MANAGER.equals(internal)) {
                        check(methodInvokes(patched, "apply",
                                "(Lnet/minecraft/client/resources/model/ModelManager$ReloadState;)V")
                                .contains(Mc264Hooks.BLOCK_APPEARANCE + ".onModelManagerApply"),
                            "patched 26.4.1 ModelManager.apply calls onModelManagerApply");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ModelManager");
                    } else if (Mc264Hooks.CLS_SECTION_COMPILER.equals(internal)) {
                        var scInv = methodInvokes(patched, "compile",
                            "(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;");
                        check(scInv.contains(Mc264Hooks.MIMIC_MODELS + ".onTesselateBlock"),
                            "patched 26.4.1 SectionCompiler.compile redirects tesselateBlock -> onTesselateBlock: " + scInv);
                        check(scInv.contains(Mc264Hooks.FLUIDS_CLIENT + ".onTesselateFluid"),
                            "patched 26.4.1 SectionCompiler.compile redirects FluidRenderer.tesselate -> onTesselateFluid: " + scInv);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 SectionCompiler");
                    } else if (Mc264Hooks.CLS_LOCAL_PLAYER.equals(internal)) {
                        check(methodInvokes(patched, "itemUseSpeedMultiplier", "()F")
                                .contains(Mc264Hooks.ENTITY_TRAITS_CLIENT + ".filterItemUseSpeedMultiplier"),
                            "patched 26.4.1 LocalPlayer.itemUseSpeedMultiplier calls filterItemUseSpeedMultiplier");
                        check(methodInvokes(patched, "aiStep", "()V")
                                .contains(Mc264Hooks.ENTITY_TRAITS_CLIENT + ".onLocalPlayerAiStep"),
                            "patched 26.4.1 LocalPlayer.aiStep calls onLocalPlayerAiStep");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 LocalPlayer");
                    } else if (Mc264Hooks.CLS_EQUIPMENT_LAYER_RENDERER.equals(internal)) {
                        String renderDesc = "(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;"
                            + "Lnet/minecraft/resources/ResourceKey;"
                            + "Lnet/minecraft/client/model/Model;"
                            + "Ljava/lang/Object;"
                            + "Lnet/minecraft/world/item/ItemStack;"
                            + "Lcom/mojang/blaze3d/vertex/PoseStack;"
                            + "Lnet/minecraft/client/renderer/SubmitNodeCollector;"
                            + "ILnet/minecraft/resources/Identifier;II)I";
                        var elrInv = methodInvokes(patched, "renderLayers", renderDesc);
                        check(elrInv.contains(Mc264Hooks.ARMOR_LAYERS + ".filterBaseLayers"),
                            "patched 26.4.1 EquipmentLayerRenderer.renderLayers calls filterBaseLayers: " + elrInv);
                        check(elrInv.contains(Mc264Hooks.ARMOR_LAYERS + ".isEmptyAfterCustom"),
                            "patched 26.4.1 EquipmentLayerRenderer.renderLayers calls isEmptyAfterCustom: " + elrInv);
                        check(elrInv.contains(Mc264Hooks.ARMOR_LAYERS + ".renderCustomLayers"),
                            "patched 26.4.1 EquipmentLayerRenderer.renderLayers calls renderCustomLayers: " + elrInv);
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "EquipmentLayerRenderer patch is idempotent");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 EquipmentLayerRenderer");
                    } else if (Mc264Hooks.CLS_SHADER_MANAGER.equals(internal)) {
                        String validDesc = "(Lnet/minecraft/resources/Identifier;Ljava/util/Set;)Z";
                        String idDesc = "Lnet/minecraft/resources/Identifier;";
                        check(!methodReadsStaticField(raw, "isPostEffectValid", validDesc,
                                Mc264Hooks.CLS_GAME_RENDERER, "END_OF_FRAME_POST_EFFECT", idDesc),
                            "raw 26.4.1 ShaderManager.isPostEffectValid lacks END_OF_FRAME_POST_EFFECT guard");
                        check(methodReadsStaticField(patched, "isPostEffectValid", validDesc,
                                Mc264Hooks.CLS_GAME_RENDERER, "END_OF_FRAME_POST_EFFECT", idDesc),
                            "patched 26.4.1 ShaderManager.isPostEffectValid reads END_OF_FRAME_POST_EFFECT");
                        int eofPos = -1;
                        int eqPos = -1;
                        int warn1Pos = -1;
                        int warn2Pos = -1;
                        int pos = 0;
                        ClassModel smModel = ClassFile.of().parse(patched);
                        for (java.lang.classfile.MethodModel mm : smModel.methods()) {
                            if ("isPostEffectValid".equals(mm.methodName().stringValue())
                                && validDesc.equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement el : mm.code().orElseThrow()) {
                                    if (el instanceof java.lang.classfile.instruction.FieldInstruction fi
                                        && fi.opcode() == java.lang.classfile.Opcode.GETSTATIC
                                        && Mc264Hooks.CLS_GAME_RENDERER.equals(fi.owner().asInternalName())
                                        && "END_OF_FRAME_POST_EFFECT".equals(fi.name().stringValue())) {
                                        eofPos = pos;
                                    } else if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        String owner = inv.owner().asInternalName();
                                        String nm = inv.name().stringValue();
                                        String tp = inv.type().stringValue();
                                        if ("net/minecraft/resources/Identifier".equals(owner)
                                            && "equals".equals(nm)
                                            && "(Ljava/lang/Object;)Z".equals(tp)) {
                                            eqPos = pos;
                                        } else if ("org/slf4j/Logger".equals(owner) && "warn".equals(nm)) {
                                            if ("(Ljava/lang/String;Ljava/lang/Object;)V".equals(tp)) {
                                                warn1Pos = pos;
                                            } else if ("(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V".equals(tp)) {
                                                warn2Pos = pos;
                                            }
                                        }
                                    }
                                    pos++;
                                }
                            }
                        }
                        check(eofPos >= 0 && eqPos > eofPos && warn1Pos > eqPos && warn2Pos > warn1Pos,
                            "patched 26.4.1 ShaderManager.isPostEffectValid checks END_OF_FRAME_POST_EFFECT before "
                                + "missing-effect warn and keeps both warns (eof=" + eofPos + ", eq=" + eqPos
                                + ", warn1=" + warn1Pos + ", warn2=" + warn2Pos + ")");
                        JarEntry grEntry = jar.getJarEntry(Mc264Hooks.CLS_GAME_RENDERER + ".class");
                        check(grEntry != null, "26.4.1 JAR contains GameRenderer for END_OF_FRAME_POST_EFFECT check");
                        try (InputStream grIn = jar.getInputStream(grEntry)) {
                            ClassModel grModel = ClassFile.of().parse(grIn.readAllBytes());
                            boolean hasEofField = false;
                            for (FieldModel fm : grModel.fields()) {
                                if ("END_OF_FRAME_POST_EFFECT".equals(fm.fieldName().stringValue())
                                    && idDesc.equals(fm.fieldType().stringValue())
                                    && fm.flags().has(java.lang.reflect.AccessFlag.PUBLIC)
                                    && fm.flags().has(java.lang.reflect.AccessFlag.STATIC)) {
                                    hasEofField = true;
                                }
                            }
                            check(hasEofField, "26.4.1 GameRenderer exposes public static Identifier END_OF_FRAME_POST_EFFECT");
                        }
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "ShaderManager patch is idempotent");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ShaderManager");
                        byte[] chained = Mc264TerrainHooks.patchClass(internal, patched, false, resolver);
                        List<VerifyError> smChainErrs = chained == null ? List.of()
                            : ClassFileHooker.verify(chained, resolver).stream()
                                .filter(ve -> !baseline.contains(String.valueOf(ve.getMessage())
                                    .replaceAll(" @\\d+", " @*")
                                    .replaceAll("exception handler \\d+", "exception handler *")))
                                .toList();
                        check(chained != null && smChainErrs.isEmpty(),
                            "ShaderManager chains cleanly with Mc264TerrainHooks: " + smChainErrs);
                        check(methodReadsStaticField(chained, "isPostEffectValid", validDesc,
                                Mc264Hooks.CLS_GAME_RENDERER, "END_OF_FRAME_POST_EFFECT", idDesc),
                            "chained ShaderManager retains END_OF_FRAME_POST_EFFECT guard");
                        check(methodInvokes(chained, "loadConfigs",
                                "(Lnet/minecraft/server/packs/resources/ResourceManager;)"
                                    + "Lnet/minecraft/client/renderer/ShaderManager$Configs;")
                                .contains(Mc264TerrainHooks.SHADER_HOOKS + ".beginReload"),
                            "chained ShaderManager retains TerrainShaderHooks.beginReload");
                        byte[] strippedSm = stripMethod(raw, "isPostEffectValid", validDesc, resolver);
                        boolean smThrew = false;
                        try {
                            Mc264Hooks.patchClass(internal, strippedSm, false, resolver);
                        } catch (IllegalStateException expected) {
                            smThrew = true;
                        }
                        check(smThrew, "ShaderManager missing isPostEffectValid fails closed");
                    } else if (Mc264Hooks.CLS_MODEL_BLOCK_RENDERER.equals(internal)) {
                        String tessDesc = "(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
                            + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                            + "Lnet/minecraft/core/BlockPos;"
                            + "Lnet/minecraft/world/level/block/state/BlockState;"
                            + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V";
                        var mbrInv = methodInvokes(patched, "tesselateBlock", tessDesc);
                        check(mbrInv.contains(Mc264Hooks.TERRAIN_MATERIAL + ".beginBlock"),
                            "patched 26.4.1 ModelBlockRenderer.tesselateBlock calls beginBlock: " + mbrInv);
                        check(mbrInv.contains(Mc264Hooks.TERRAIN_MATERIAL + ".endBlock"),
                            "patched 26.4.1 ModelBlockRenderer.tesselateBlock calls endBlock: " + mbrInv);
                        int rawCatches = countExceptionCatches(raw, "tesselateBlock", tessDesc);
                        int patchedCatches = countExceptionCatches(patched, "tesselateBlock", tessDesc);
                        check(patchedCatches == rawCatches + 1,
                            "patched 26.4.1 ModelBlockRenderer.tesselateBlock appends outer catch-all ("
                                + rawCatches + " -> " + patchedCatches + ")");
                        check(lastExceptionCatchIsCatchAll(patched, "tesselateBlock", tessDesc),
                            "patched 26.4.1 ModelBlockRenderer.tesselateBlock last exception handler is catch-all");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "ModelBlockRenderer material patch is idempotent");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ModelBlockRenderer");
                        byte[] strippedMbr = stripMethod(raw, "tesselateBlock", tessDesc, resolver);
                        boolean mbrThrew = false;
                        try {
                            Mc264Hooks.patchClass(internal, strippedMbr, false, resolver);
                        } catch (IllegalStateException expected) {
                            mbrThrew = true;
                        }
                        check(mbrThrew, "ModelBlockRenderer missing tesselateBlock fails closed");
                    } else if (Mc264Hooks.CLS_SECTION_BUFFER_BUILDER.equals(internal)) {
                        String pubAddQuadDesc = "(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;"
                            + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V";
                        String addQuadDesc = "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;FFFIIJ)V";
                        String addFluidDesc = "(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;III)V";
                        var paqInv = methodInvokes(patched, "addQuad", pubAddQuadDesc);
                        check(paqInv.contains(Mc264Hooks.TERRAIN_SUBDIV + ".tryAddSubdivided"),
                            "patched 26.4.1 SectionBufferBuilder public addQuad calls tryAddSubdivided: " + paqInv);
                        var aqInv = methodInvokes(patched, "addQuad", addQuadDesc);
                        check(aqInv.contains(Mc264Hooks.TERRAIN_MATERIAL + ".stampFace"),
                            "patched 26.4.1 SectionBufferBuilder.addQuad calls stampFace: " + aqInv);
                        check(aqInv.contains(Mc264Hooks.TERRAIN_SUBDIV + ".stampAux"),
                            "patched 26.4.1 SectionBufferBuilder.addQuad calls stampAux: " + aqInv);
                        var afInv = methodInvokes(patched, "addFluidQuad", addFluidDesc);
                        check(afInv.contains(Mc264Hooks.TERRAIN_MATERIAL + ".beginRigid")
                                && afInv.contains(Mc264Hooks.TERRAIN_MATERIAL + ".endBlock"),
                            "patched 26.4.1 SectionBufferBuilder.addFluidQuad scopes beginRigid/endBlock: " + afInv);
                        check(lastExceptionCatchIsCatchAll(patched, "addFluidQuad", addFluidDesc),
                            "patched 26.4.1 SectionBufferBuilder.addFluidQuad has catch-all cleanup");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "SectionBufferBuilder material patch is idempotent");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 SectionBufferBuilder");
                        byte[] chained = Mc264TerrainHooks.patchClass(internal, patched, false, resolver);
                        Set<String> sbbBaseline = new java.util.HashSet<>();
                        for (VerifyError ve : ClassFileHooker.verify(raw, resolver)) {
                            sbbBaseline.add(String.valueOf(ve.getMessage()).replaceAll(" @\\d+", " @*"));
                        }
                        List<VerifyError> sbbChainErrs = chained == null ? List.of()
                            : ClassFileHooker.verify(chained, resolver).stream()
                                .filter(ve -> !sbbBaseline.contains(String.valueOf(ve.getMessage()).replaceAll(" @\\d+", " @*")))
                                .toList();
                        check(chained != null && sbbChainErrs.isEmpty(),
                            "SectionBufferBuilder chains cleanly with Mc264TerrainHooks: " + sbbChainErrs);
                        check(methodInvokes(chained, "addQuad", addQuadDesc)
                                .contains(Mc264Hooks.TERRAIN_MATERIAL + ".stampFace")
                                && methodInvokes(chained, "addQuad", addQuadDesc)
                                .contains(Mc264Hooks.TERRAIN_SUBDIV + ".stampAux")
                                && methodInvokes(chained, "addQuad", pubAddQuadDesc)
                                .contains(Mc264Hooks.TERRAIN_SUBDIV + ".tryAddSubdivided"),
                            "chained SectionBufferBuilder retains stampFace, stampAux, and tryAddSubdivided");
                        for (String[] missing : new String[][] {
                            { "addQuad", pubAddQuadDesc },
                            { "addQuad", addQuadDesc },
                            { "addFluidQuad", addFluidDesc }
                        }) {
                            byte[] stripped = stripMethod(raw, missing[0], missing[1], resolver);
                            boolean threw = false;
                            try {
                                Mc264Hooks.patchClass(internal, stripped, false, resolver);
                            } catch (IllegalStateException expected) {
                                threw = true;
                            }
                            check(threw, "SectionBufferBuilder missing " + missing[0] + " fails closed");
                        }
                    } else if (Mc264Hooks.CLS_ITEM_MODELS.equals(internal)) {
                        var imInv = methodInvokes(patched, "bootstrap",
                            "(Lnet/minecraft/core/WritableRegistry;)V");
                        check(imInv.contains(Mc264Hooks.MIMIC_MODELS + ".onItemModelsBootstrap"),
                            "patched 26.4.1 ItemModels.bootstrap calls onItemModelsBootstrap: " + imInv);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ItemModels");
                    } else if (Mc264Hooks.CLS_SPECIAL_MODEL_RENDERERS.equals(internal)) {
                        var smrInv = methodInvokes(patched, "bootstrap",
                            "(Lnet/minecraft/core/WritableRegistry;)V");
                        check(smrInv.contains(Mc264Hooks.ENTITY_ITEM_RENDERER + ".onSpecialModelRenderersBootstrap"),
                            "patched 26.4.1 SpecialModelRenderers.bootstrap calls onSpecialModelRenderersBootstrap: " + smrInv);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 SpecialModelRenderers");
                    } else if (Mc264Hooks.CLS_SERVER_COMMON_NET.equals(internal)) {
                        check(methodInvokes(patched, "<init>",
                                "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/network/Connection;Lnet/minecraft/server/network/CommonListenerCookie;)V")
                                .contains(Mc264Hooks.ADAPTER + ".onServerListenerInit"),
                            "patched 26.4.1 ServerCommonPacketListenerImpl.<init> calls onServerListenerInit");
                        check(methodInvokes(patched, "handlePong",
                                "(Lnet/minecraft/network/protocol/common/ServerboundPongPacket;)V")
                                .contains(Mc264Hooks.ADAPTER + ".onServerPong"),
                            "patched 26.4.1 ServerCommonPacketListenerImpl.handlePong calls onServerPong");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null
                                && methodInvokes(srvPatched, "<init>",
                                    "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/network/Connection;Lnet/minecraft/server/network/CommonListenerCookie;)V")
                                    .contains(Mc264Hooks.ADAPTER + ".onServerListenerInit")
                                && methodInvokes(srvPatched, "handlePong",
                                    "(Lnet/minecraft/network/protocol/common/ServerboundPongPacket;)V")
                                    .contains(Mc264Hooks.ADAPTER + ".onServerPong"),
                            "dedicated server patches 26.4.1 ServerCommonPacketListenerImpl.<init> and handlePong");
                    } else if (Mc264Hooks.CLS_SERVER_CONFIG_NET.equals(internal)) {
                        java.util.List<String> startOrder = new java.util.ArrayList<>();
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                            if ("startConfiguration".equals(mm.methodName().stringValue())
                                && "()V".equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        startOrder.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                    }
                                }
                            }
                        }
                        int hookIdx = startOrder.indexOf(Mc264Hooks.ADAPTER + ".onServerStartConfiguration");
                        int syncIdx = startOrder.indexOf(
                            "net/minecraft/server/network/config/SynchronizeRegistriesTask.<init>");
                        check(hookIdx >= 0 && syncIdx >= 0 && hookIdx < syncIdx,
                            "patched 26.4.1 startConfiguration invokes onServerStartConfiguration before SynchronizeRegistriesTask: "
                                + startOrder);
                        check(methodInvokes(patched, "onDisconnect",
                                "(Lnet/minecraft/network/DisconnectionDetails;)V")
                                .contains(Mc264Hooks.ADAPTER + ".onServerConfigDisconnect"),
                            "patched 26.4.1 ServerConfigurationPacketListenerImpl.onDisconnect calls onServerConfigDisconnect");
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && methodInvokes(srvPatched, "startConfiguration", "()V")
                                .contains(Mc264Hooks.ADAPTER + ".onServerStartConfiguration"),
                            "dedicated server patches 26.4.1 ServerConfigurationPacketListenerImpl");
                    } else if (Mc264Hooks.CLS_CLIENT_COMMON_NET.equals(internal)) {
                        check(methodInvokes(patched, "<init>",
                                "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/network/Connection;Lnet/minecraft/client/multiplayer/CommonListenerCookie;)V")
                                .contains(Mc264Hooks.PACK_SYNC_CLIENT + ".onClientListenerInit"),
                            "patched 26.4.1 ClientCommonPacketListenerImpl.<init> calls onClientListenerInit");
                        check(methodInvokes(patched, "onDisconnect",
                                "(Lnet/minecraft/network/DisconnectionDetails;)V")
                                .contains(Mc264Hooks.PACK_SYNC_CLIENT + ".onClientListenerDisconnect"),
                            "patched 26.4.1 ClientCommonPacketListenerImpl.onDisconnect calls onClientListenerDisconnect");
                        java.util.List<String> xferOrder = new java.util.ArrayList<>();
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                            if ("handleTransfer".equals(mm.methodName().stringValue())
                                && "(Lnet/minecraft/network/protocol/common/ClientboundTransferPacket;)V".equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        xferOrder.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                    }
                                }
                            }
                        }
                        int firstHook = xferOrder.indexOf(Mc264Hooks.PACK_SYNC_CLIENT + ".onClientTransferConnecting");
                        int lastHook = xferOrder.lastIndexOf(Mc264Hooks.PACK_SYNC_CLIENT + ".onClientTransferConnecting");
                        int startConn = xferOrder.indexOf("net/minecraft/client/gui/screens/ConnectScreen.startConnecting");
                        check(firstHook >= 0 && startConn > firstHook && lastHook > startConn,
                            "patched 26.4.1 handleTransfer brackets ConnectScreen.startConnecting: " + xferOrder);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ClientCommonPacketListenerImpl");
                    } else if (Mc264Hooks.CLS_CLIENT_CONFIG_NET.equals(internal)) {
                        check(methodInvokes(patched, "handleSelectKnownPacks",
                                "(Lnet/minecraft/network/protocol/configuration/ClientboundSelectKnownPacks;)V")
                                .contains(Mc264Hooks.PACK_SYNC_CLIENT + ".onClientConfigSelectKnownPacks"),
                            "patched 26.4.1 ClientConfigurationPacketListenerImpl.handleSelectKnownPacks calls onClientConfigSelectKnownPacks");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ClientConfigurationPacketListenerImpl");
                    } else if (Mc264Hooks.CLS_MINECRAFT.equals(internal)) {
                        check(methodInvokes(patched, "onResourceLoadFinished",
                                "(Lnet/minecraft/client/GameLoadCookie;)V")
                                .contains(Mc264Hooks.BLOCK_APPEARANCE + ".onResourceLoadFinished"),
                            "patched 26.4.1 Minecraft.onResourceLoadFinished calls onResourceLoadFinished");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 Minecraft");
                    } else if (Mc264Hooks.CLS_CLIENT_LEVEL.equals(internal)) {
                        Set<String> twInv = methodInvokes(patched, "tickWeatherEffects", "()V");
                        check(twInv.contains(Mc264Hooks.WEATHER_CTRL + ".onRenderRainLevel")
                            && !twInv.contains(Mc264Hooks.CLS_CLIENT_LEVEL + ".getRainLevel"),
                            "patched 26.4.1 ClientLevel.tickWeatherEffects redirects getRainLevel -> onRenderRainLevel: " + twInv);
                        check(methodInvokes(patched, "getBlockStatePredictionHandler",
                                "()Lnet/minecraft/client/multiplayer/prediction/BlockStatePredictionHandler;")
                                .contains(Mc264Hooks.ADAPTER + ".onClientPredictionHandler"),
                            "patched 26.4.1 ClientLevel.getBlockStatePredictionHandler calls onClientPredictionHandler");
                        check(methodInvokes(patched, "removeEntity",
                                "(ILnet/minecraft/world/entity/Entity$RemovalReason;)V")
                                .contains(Mc264Hooks.HELD_ITEM_TINT + ".onEntityRemoved"),
                            "patched 26.4.1 ClientLevel.removeEntity calls Mc264HeldItemTint.onEntityRemoved");
                        java.util.List<String> ackOrder = new java.util.ArrayList<>();
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                            if ("handleBlockChangedAck".equals(mm.methodName().stringValue())
                                && "(I)V".equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        ackOrder.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                    }
                                }
                            }
                        }
                        int endIdx = ackOrder.indexOf(
                            "net/minecraft/client/multiplayer/prediction/BlockStatePredictionHandler.endPredictionsUpTo");
                        int hookIdx = ackOrder.indexOf(Mc264Hooks.ADAPTER + ".onClientBlockChangedAck");
                        check(endIdx >= 0 && hookIdx > endIdx,
                            "patched 26.4.1 ClientLevel.handleBlockChangedAck calls onClientBlockChangedAck after endPredictionsUpTo: "
                                + ackOrder);
                        boolean sawDoAddParticleFlags = false;
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                            if ("doAddParticle".equals(mm.methodName().stringValue())
                                && "(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V".equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                        && Mc264Hooks.CLIENT_PARTICLES.equals(inv.owner().asInternalName())
                                        && "onDoAddParticle".equals(inv.name().stringValue())
                                        && "(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)Z".equals(inv.type().stringValue())) {
                                        sawDoAddParticleFlags = true;
                                    }
                                }
                            }
                        }
                        check(sawDoAddParticleFlags,
                            "patched 26.4.1 ClientLevel.doAddParticle forwards overrideLimiter and alwaysShow to onDoAddParticle");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ClientLevel");
                    } else if (Mc264Hooks.CLS_CLIENT_CHUNK_CACHE.equals(internal)) {
                        java.util.List<String> bioOrder = new java.util.ArrayList<>();
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(patched).methods()) {
                            if ("replaceBiomes".equals(mm.methodName().stringValue())
                                && "(IILnet/minecraft/network/FriendlyByteBuf;)V".equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        bioOrder.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                    }
                                }
                            }
                        }
                        int lcIdx = bioOrder.indexOf("net/minecraft/world/level/chunk/LevelChunk.replaceBiomes");
                        int hookIdx = bioOrder.lastIndexOf(Mc264Hooks.ADAPTER + ".onClientBiomesReplaced");
                        check(lcIdx >= 0 && hookIdx > lcIdx,
                            "patched 26.4.1 ClientChunkCache.replaceBiomes calls onClientBiomesReplaced after LevelChunk.replaceBiomes: "
                                + bioOrder);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ClientChunkCache");
                    } else if (Mc264Hooks.CLS_OPTIONS.equals(internal)) {
                        Set<String> optInitInv = methodInvokes(patched, "<init>",
                            "(Lnet/minecraft/client/Minecraft;Ljava/io/File;)V");
                        check(!optInitInv.contains(Mc264Hooks.ADAPTER + ".appendModKeyMappings"),
                            "patched 26.4.1 Options.<init> does not call appendModKeyMappings");
                        check(optInitInv.contains(Mc264Hooks.CLS_OPTIONS + ".load"),
                            "patched 26.4.1 Options.<init> calls Options.load");
                        ClassModel optModel = ClassFile.of().parse(patched);
                        boolean hasOptIface = optModel.interfaces().stream()
                            .anyMatch(ie -> Mc264Hooks.OPTIONS_ACCESS.equals(ie.asInternalName()));
                        check(hasOptIface, "patched 26.4.1 Options implements OptionsAccess");
                        boolean kmNonFinal = optModel.fields().stream()
                            .filter(fm -> "keyMappings".equals(fm.fieldName().stringValue()))
                            .anyMatch(fm -> (fm.flags().flagsMask() & ClassFile.ACC_FINAL) == 0);
                        check(kmNonFinal, "patched 26.4.1 Options.keyMappings clears ACC_FINAL");
                        java.util.List<String> loadOrder = new java.util.ArrayList<>();
                        for (java.lang.classfile.MethodModel mm : optModel.methods()) {
                            if ("load".equals(mm.methodName().stringValue())
                                && "()V".equals(mm.methodType().stringValue())
                                && mm.code().isPresent()) {
                                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                        loadOrder.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                    }
                                }
                            }
                        }
                        int headIdx = loadOrder.indexOf(Mc264Hooks.KEYBINDS + ".onOptionsLoadHead");
                        int existsIdx = loadOrder.indexOf("java/io/File.exists");
                        check(headIdx >= 0 && existsIdx > headIdx,
                            "patched 26.4.1 Options.load calls onOptionsLoadHead before File.exists: " + loadOrder);
                        check(loadOrder.contains(Mc264Hooks.KEYBINDS + ".onOptionsLoadTail"),
                            "patched 26.4.1 Options.load calls onOptionsLoadTail");
                        Set<String> loadRpInv = methodInvokes(patched, "loadSelectedResourcePacks",
                            "(Lnet/minecraft/server/packs/repository/PackRepository;)V");
                        check(loadRpInv.contains(Mc264Hooks.ADAPTER + ".onBeforeLoadSelectedResourcePacks"),
                            "patched 26.4.1 Options.loadSelectedResourcePacks calls onBeforeLoadSelectedResourcePacks");
                        try (java.io.InputStream kbIn = Mc264HooksTest.class.getClassLoader()
                                .getResourceAsStream(Mc264Hooks.KEYBINDS + ".class")) {
                            if (kbIn != null) {
                                ClassModel kbModel = ClassFile.of().parse(kbIn.readAllBytes());
                                Set<String> regInv = new java.util.HashSet<>();
                                for (java.lang.classfile.MethodModel mm : kbModel.methods()) {
                                    if ("registerIntoOptionsLocked".equals(mm.methodName().stringValue())
                                        && mm.code().isPresent()) {
                                        for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                            if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                                regInv.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                                            }
                                        }
                                    }
                                }
                                check(regInv.contains(Mc264Hooks.KEYBINDS + "$MarrowKeyMapping.<init>"),
                                    "Mc264Keybinds constructs MarrowKeyMapping: " + regInv);
                                check(!regInv.contains(Mc264Hooks.CLS_KEY_MAPPING + ".<init>"),
                                    "Mc264Keybinds never constructs plain KeyMapping: " + regInv);
                                check(!regInv.contains("net/minecraft/resources/Identifier.tryParse"),
                                    "Mc264Keybinds does not gate keybind IDs on Identifier.tryParse: " + regInv);
                            }
                        }
                        try (java.io.InputStream adIn = Mc264HooksTest.class.getClassLoader()
                                .getResourceAsStream(Mc264Hooks.ADAPTER + ".class")) {
                            if (adIn != null) {
                                ClassModel adModel = ClassFile.of().parse(adIn.readAllBytes());
                                check(adModel.methods().stream()
                                        .noneMatch(mm -> "appendModKeyMappings".equals(mm.methodName().stringValue())),
                                    "Mc264Adapter removes appendModKeyMappings");
                            }
                        }
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 Options");
                    } else if (Mc264Hooks.CLS_KEY_MAPPING.equals(internal)) {
                        Set<String> initInv = methodInvokes(patched, "<init>",
                            "(Ljava/lang/String;Lcom/mojang/blaze3d/platform/InputConstants$Type;ILnet/minecraft/client/KeyMapping$Category;I)V");
                        check(initInv.contains(Mc264Hooks.KEYBINDS + ".onKeyMappingCreated"),
                            "patched 26.4.1 KeyMapping.<init> calls onKeyMappingCreated");
                        Set<String> setInv = methodInvokes(patched, "setKey",
                            "(Lcom/mojang/blaze3d/platform/InputConstants$Key;)V");
                        check(setInv.contains(Mc264Hooks.KEYBINDS + ".onKeyMappingSetKey"),
                            "patched 26.4.1 KeyMapping.setKey calls onKeyMappingSetKey");
                    } else if (Mc264Hooks.CLS_KEY_MAPPING_CATEGORY.equals(internal)) {
                        Set<String> clInv = methodInvokes(patched, "<clinit>", "()V");
                        check(clInv.contains(Mc264Hooks.KEYBINDS + ".onCategoryClinit"),
                            "patched 26.4.1 KeyMapping$Category.<clinit> calls onCategoryClinit");
                    } else if (Mc264Hooks.CLS_INPUT_CONSTANTS_KEY.equals(internal)) {
                        Set<String> clInv = methodInvokes(patched, "<clinit>", "()V");
                        check(clInv.contains(Mc264Hooks.KEYBINDS + ".onInputKeyClinit"),
                            "patched 26.4.1 InputConstants$Key.<clinit> calls onInputKeyClinit");
                    } else if (Mc264Hooks.CLS_ABSTRACT_CONTAINER_SCREEN.equals(internal)) {
                        ClassModel acsModel = ClassFile.of().parse(patched);
                        boolean hasAcsIface = acsModel.interfaces().stream()
                            .anyMatch(ie -> Mc264Hooks.CONTAINER_SCREEN_ACCESS.equals(ie.asInternalName()));
                        check(hasAcsIface, "patched 26.4.1 AbstractContainerScreen implements ContainerScreenAccess");
                        for (String mName : List.of(
                            "marrow$leftPos", "marrow$topPos", "marrow$imageWidth", "marrow$imageHeight",
                            "marrow$slotGroups", "marrow$hoveredSlot", "marrow$focusedSlot",
                            "marrow$isQuickCrafting", "marrow$quickCraftingButton", "marrow$quickCraftSlots",
                            "marrow$setQuickCrafting", "marrow$setSkipNextRelease", "marrow$slotClicked", "marrow$playerInventoryTitle"
                        )) {
                            boolean hasM = acsModel.methods().stream()
                                .anyMatch(mm -> mName.equals(mm.methodName().stringValue()));
                            check(hasM, "patched 26.4.1 AbstractContainerScreen defines " + mName);
                        }
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "AbstractContainerScreen ContainerScreenAccess patch is idempotent");
                        check(methodInvokes(patched, "removed", "()V")
                                .contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onScreenRemoved"),
                            "patched 26.4.1 AbstractContainerScreen.removed calls Mc264TooltipBridge.onScreenRemoved");
                        check(methodInvokes(patched, "extractContents", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V")
                                .contains(Mc264Hooks.HUD_PHASES + ".onContainerContentsTail"),
                            "patched 26.4.1 AbstractContainerScreen.extractContents calls Mc264HudPhases.onContainerContentsTail");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 AbstractContainerScreen");
                    } else if (Mc264Hooks.CLS_CREATIVE_SLOT_WRAPPER.equals(internal)) {
                        ClassModel sw = ClassFile.of().parse(patched);
                        check(sw.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.SLOT_WRAPPER_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 SlotWrapper implements SlotWrapperAccess");
                        check(sw.methods().stream().anyMatch(mm -> "marrow$targetSlot".equals(mm.methodName().stringValue())),
                            "patched 26.4.1 SlotWrapper defines marrow$targetSlot");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "SlotWrapper patch is idempotent");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 SlotWrapper");
                    } else if (Mc264Hooks.CLS_LIVING_ENTITY_RENDER_STATE.equals(internal)) {
                        ClassModel lers = ClassFile.of().parse(patched);
                        check(lers.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.ENTITY_RENDER_STATE_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 LivingEntityRenderState implements EntityRenderStateAccess");
                        check(lers.fields().stream()
                                .anyMatch(fm -> "marrow$entityId".equals(fm.fieldName().stringValue())
                                    && "I".equals(fm.fieldType().stringValue())),
                            "patched 26.4.1 LivingEntityRenderState defines synthetic int marrow$entityId");
                        check(lers.methods().stream()
                                .anyMatch(mm -> "marrow$entityId".equals(mm.methodName().stringValue())
                                    && "()I".equals(mm.methodType().stringValue())),
                            "patched 26.4.1 LivingEntityRenderState defines marrow$entityId()I");
                        check(lers.methods().stream()
                                .anyMatch(mm -> "marrow$setEntityId".equals(mm.methodName().stringValue())
                                    && "(I)V".equals(mm.methodType().stringValue())),
                            "patched 26.4.1 LivingEntityRenderState defines marrow$setEntityId(I)V");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "LivingEntityRenderState EntityRenderStateAccess patch is idempotent");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 LivingEntityRenderState");
                    } else if (Mc264Hooks.CLS_BLOCK_ENTITY_RENDER_STATE.equals(internal)) {
                        ClassModel bers = ClassFile.of().parse(patched);
                        check(bers.interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.BLOCK_ENTITY_RENDER_STATE_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 BlockEntityRenderState implements BlockEntityRenderStateAccess");
                        check(bers.methods().stream()
                                .anyMatch(mm -> "marrow$getBlockState".equals(mm.methodName().stringValue())
                                    && "()Lnet/minecraft/world/level/block/state/BlockState;".equals(mm.methodType().stringValue())),
                            "patched 26.4.1 BlockEntityRenderState defines marrow$getBlockState");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "BlockEntityRenderState accessor patch is idempotent");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 BlockEntityRenderState");
                    } else if (Mc264Hooks.CLS_CHEST_RENDERER.equals(internal)) {
                        Set<String> subInv = methodInvokes(
                            patched,
                            "submit",
                            "(Lnet/minecraft/client/renderer/blockentity/state/ChestRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V");
                        check(subInv.contains(Mc264Hooks.CHESTS_CLIENT + ".chooseChestSprite"),
                            "patched 26.4.1 ChestRenderer.submit calls Mc264ChestsClient.chooseChestSprite: " + subInv);
                        check(!subInv.contains("net/minecraft/client/renderer/Sheets.chooseSprite"),
                            "patched 26.4.1 ChestRenderer.submit redirects Sheets.chooseSprite");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ChestRenderer");
                    } else if (Mc264Hooks.CLS_SHULKER_BOX_RENDERER.equals(internal)) {
                        Set<String> subInv = methodInvokes(
                            patched,
                            "submit",
                            "(Lnet/minecraft/client/renderer/blockentity/state/ShulkerBoxRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V");
                        check(subInv.contains(Mc264Hooks.CHESTS_CLIENT + ".submitCustomShulkerBox"),
                            "patched 26.4.1 ShulkerBoxRenderer.submit calls Mc264ChestsClient.submitCustomShulkerBox: " + subInv);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ShulkerBoxRenderer");
                    } else if (Mc264Hooks.CLS_LIVING_ENTITY_RENDERER.equals(internal)) {
                        Set<String> extInv = methodInvokes(
                            patched,
                            "extractRenderState",
                            "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V");
                        check(extInv.contains(Mc264Hooks.ENTITY_POSE + ".onExtractRenderState"),
                            "patched 26.4.1 LivingEntityRenderer.extractRenderState calls onExtractRenderState: " + extInv);
                        Set<String> subInv = methodInvokes(
                            patched,
                            "submit",
                            "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V");
                        check(subInv.contains(Mc264Hooks.ENTITY_POSE + ".onAfterSetupAnim"),
                            "patched 26.4.1 LivingEntityRenderer.submit calls onAfterSetupAnim: " + subInv);
                        check(subInv.contains("net/minecraft/client/model/EntityModel.setupAnim"),
                            "patched 26.4.1 LivingEntityRenderer.submit preserves EntityModel.setupAnim");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 LivingEntityRenderer");
                    } else if (Mc264Hooks.CLS_MODEL_FEATURE_RENDERER.equals(internal)) {
                        Set<String> prepInv = methodInvokes(
                            patched,
                            "prepareModel",
                            "(Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$Submit;)V");
                        check(prepInv.contains(Mc264Hooks.ENTITY_POSE + ".onAfterPrepareModel"),
                            "patched 26.4.1 ModelFeatureRenderer.prepareModel calls onAfterPrepareModel: " + prepInv);
                        check(prepInv.contains("net/minecraft/client/model/Model.setupAnim"),
                            "patched 26.4.1 ModelFeatureRenderer.prepareModel preserves Model.setupAnim");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ModelFeatureRenderer");
                    } else if (Mc264Hooks.CLS_BANNER_RENDERER.equals(internal)) {
                        Set<String> subInv = methodInvokes(
                            patched,
                            "submit",
                            "(Lnet/minecraft/client/renderer/blockentity/state/BannerRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V");
                        check(subInv.contains(Mc264Hooks.BANNER_CLOTH + ".selectFlagModel"),
                            "patched 26.4.1 BannerRenderer.submit calls selectFlagModel: " + subInv);
                        check(subInv.contains(Mc264Hooks.CLS_BANNER_RENDERER + ".flagModel"),
                            "patched 26.4.1 BannerRenderer.submit preserves flagModel");
                        Set<String> specInv = methodInvokes(
                            patched,
                            "submitSpecial",
                            "(Lnet/minecraft/world/level/block/BannerBlock$AttachmentType;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IILnet/minecraft/world/item/DyeColor;Lnet/minecraft/world/level/block/entity/BannerPatternLayers;I)V");
                        check(!specInv.contains(Mc264Hooks.BANNER_CLOTH + ".selectFlagModel"),
                            "patched 26.4.1 BannerRenderer.submitSpecial stays untouched: " + specInv);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 BannerRenderer");
                    } else if (Mc264Hooks.CLS_BLOCK_ENTITY_RENDER_DISPATCHER.equals(internal)) {
                        Set<String> subInv = methodInvokes(
                            patched,
                            "submit",
                            "(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V");
                        check(subInv.contains(Mc264Hooks.BLOCK_ENTITY_POSE + ".submitWithPose"),
                            "patched 26.4.1 BlockEntityRenderDispatcher.submit calls submitWithPose: " + subInv);
                        check(!subInv.contains("net/minecraft/client/renderer/blockentity/BlockEntityRenderer.submit"),
                            "patched 26.4.1 BlockEntityRenderDispatcher.submit redirects BlockEntityRenderer.submit: " + subInv);
                        check(subInv.contains("net/minecraft/CrashReport.forThrowable"),
                            "patched 26.4.1 BlockEntityRenderDispatcher.submit preserves CrashReport handler");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 BlockEntityRenderDispatcher");
                    } else if (Mc264Hooks.CLS_SLOT_WIDGET.equals(internal)) {
                        Set<String> swInv = methodInvokes(patched, "extractTooltipForNextRenderPass", Mc264Hooks.DESC_TOAST_EXTRACT);
                        check(swInv.contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onSlotWidgetTooltipHead"),
                            "patched 26.4.1 SlotWidget calls onSlotWidgetTooltipHead");
                        check(swInv.contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onSlotWidgetTooltipExit"),
                            "patched 26.4.1 SlotWidget calls onSlotWidgetTooltipExit");
                    } else if (Mc264Hooks.CLS_SCREEN.equals(internal)) {
                        Set<String> scInv = methodInvokes(patched, "extractRenderStateWithTooltipAndSubtitles", Mc264Hooks.DESC_TOAST_EXTRACT);
                        check(scInv.contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onScreenExtractHead"),
                            "patched 26.4.1 Screen calls onScreenExtractHead");
                        check(scInv.contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onScreenExtractExit"),
                            "patched 26.4.1 Screen calls onScreenExtractExit");
                        check(methodInvokes(patched, "init", "(II)V")
                                .contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onScreenInit"),
                            "patched 26.4.1 Screen.init calls onScreenInit");
                        check(methodInvokes(patched, "removed", "()V")
                                .contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onScreenRemoved"),
                            "patched 26.4.1 Screen.removed calls onScreenRemoved");
                    } else if (Mc264Hooks.CLS_GUI_GRAPHICS_EXTRACTOR.equals(internal)) {
                        check(ClassFile.of().parse(patched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.GUI_GRAPHICS_TOOLTIP_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 GuiGraphicsExtractor implements GuiGraphicsTooltipAccess");
                        check(ClassFile.of().parse(patched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.GUI_GRAPHICS_BLIT_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 GuiGraphicsExtractor implements GuiGraphicsBlitAccess");
                        check(methodInvokes(patched, "setTooltipForNextFrameInternal",
                                "(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/Identifier;ZI)V")
                                .contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onSetTooltipForNextFrameInternal"),
                            "patched 26.4.1 GuiGraphicsExtractor.setTooltipForNextFrameInternal hooked");
                        check(methodInvokes(patched, "tooltip",
                                "(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/Identifier;I)V")
                                .contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onExtractTooltipBackground"),
                            "patched 26.4.1 GuiGraphicsExtractor.tooltip redirects extractTooltipBackground");
                        check(methodInvokes(patched, "extractDeferredElements", "()V")
                                .contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onBeforeExtractDeferredElements"),
                            "patched 26.4.1 GuiGraphicsExtractor.extractDeferredElements hooked");
                    } else if (Mc264Hooks.CLS_HUD.equals(internal)) {
                        verifyPatchedRealHud(raw, patched);
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 Hud");
                    } else if (Mc264Hooks.CLS_GUI_RENDER_STATE.equals(internal)) {
                        check(methodInvokes(patched, "addItem",
                                "(Lnet/minecraft/client/renderer/state/gui/GuiItemRenderState;)V")
                                .contains(Mc264Hooks.HUD_PHASES + ".onGuiRenderStateAddItem"),
                            "patched 26.4.1 GuiRenderState.addItem calls onGuiRenderStateAddItem");
                        check(methodInvokes(patched, "reset", "()V")
                                .contains(Mc264Hooks.HUD_PHASES + ".onGuiRenderStateReset"),
                            "patched 26.4.1 GuiRenderState.reset calls onGuiRenderStateReset");
                    } else if (Mc264Hooks.CLS_GUI_RENDERER.equals(internal)) {
                        check(methodInvokes(patched, "submitBlitFromItemAtlas",
                                "(Lnet/minecraft/client/renderer/state/gui/GuiItemRenderState;Lnet/minecraft/client/gui/render/GuiItemAtlas$SlotView;)V")
                                .contains(Mc264Hooks.HUD_PHASES + ".onItemAtlasAddBlit"),
                            "patched 26.4.1 GuiRenderer.submitBlitFromItemAtlas redirects addBlitToCurrentLayer");
                    } else if (Mc264Hooks.CLS_ENCHANTMENT.equals(internal)) {
                        check(methodInvokes(patched, "isPrimaryItem", "(Lnet/minecraft/world/item/ItemStack;)Z")
                                .contains(Mc264Hooks.BLOCK_ENTITY_NBT + ".shouldDenyPrimaryEnchant"),
                            "patched 26.4.1 Enchantment.isPrimaryItem hooked");
                        check(methodInvokes(patched, "isSupportedItem", "(Lnet/minecraft/world/item/ItemStack;)Z")
                                .contains(Mc264Hooks.BLOCK_ENTITY_NBT + ".shouldDenySupportedEnchant"),
                            "patched 26.4.1 Enchantment.isSupportedItem hooked");
                        check(methodInvokes(patched, "canEnchant", "(Lnet/minecraft/world/item/ItemStack;)Z")
                                .contains(Mc264Hooks.BLOCK_ENTITY_NBT + ".shouldDenySupportedEnchant"),
                            "patched 26.4.1 Enchantment.canEnchant hooked");
                    } else if (Mc264Hooks.CLS_SHULKER_BOX_SLOT.equals(internal)) {
                        check(methodInvokes(patched, "mayPlace", "(Lnet/minecraft/world/item/ItemStack;)Z")
                                .contains(Mc264Hooks.ITEM_COMPONENTS + ".isBlockedFromContainer"),
                            "patched 26.4.1 ShulkerBoxSlot.mayPlace calls isBlockedFromContainer");
                    } else if (Mc264Hooks.CLS_BUNDLE_CONTENTS.equals(internal)) {
                        check(methodInvokes(patched, "canItemBeInBundle", "(Lnet/minecraft/world/item/ItemStack;)Z")
                                .contains(Mc264Hooks.ITEM_COMPONENTS + ".isBlockedFromContainer"),
                            "patched 26.4.1 BundleContents.canItemBeInBundle calls isBlockedFromContainer");
                    } else if (Mc264Hooks.CLS_SHULKER_BOX_BLOCK_ENTITY.equals(internal)) {
                        check(methodInvokes(patched, "canPlaceItemThroughFace", "(ILnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/Direction;)Z")
                                .contains(Mc264Hooks.ITEM_COMPONENTS + ".isBlockedFromContainer"),
                            "patched 26.4.1 ShulkerBoxBlockEntity.canPlaceItemThroughFace calls isBlockedFromContainer");
                    } else if (Mc264Hooks.CLS_PLAYER_TAB_OVERLAY.equals(internal)) {
                        check(ClassFile.of().parse(patched).interfaces().stream()
                                .anyMatch(ie -> Mc264Hooks.PLAYER_TAB_ACCESS.equals(ie.asInternalName())),
                            "patched 26.4.1 PlayerTabOverlay implements PlayerTabAccess");
                        check(methodInvokes(patched, "marrow$playerInfos", "()Ljava/util/List;")
                                .contains(Mc264Hooks.CLS_PLAYER_TAB_OVERLAY + ".getPlayerInfos"),
                            "patched 26.4.1 PlayerTabOverlay.marrow$playerInfos returns getPlayerInfos");
                        Set<String> listInv = methodInvokes(raw, "getPlayerInfos", "()Ljava/util/List;");
                        check(listInv.contains(Mc264Hooks.CLS_CLIENT_PACKET_LISTENER + ".getListedOnlinePlayers")
                                && listInv.contains("java/util/stream/Stream.sorted")
                                && listInv.contains("java/util/stream/Stream.limit"),
                            "26.4.1 PlayerTabOverlay.getPlayerInfos returns listed players, sorted and limited");
                        check(Mc264Hooks.patchClass(internal, patched, false, resolver) == null,
                            "PlayerTabOverlay PlayerTabAccess patch is idempotent");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 PlayerTabOverlay");
                    } else if (Mc264Hooks.CLS_MOUSE.equals(internal)) {
                        Set<String> btnInv = methodInvokes(patched, "onButton", "(JLnet/minecraft/client/input/MouseButtonInfo;I)V");
                        check(btnInv.contains(Mc264Hooks.CONTAINER_SCREEN + ".onScreenMouseClicked"),
                            "patched 26.4.1 MouseHandler.onButton redirects Screen.mouseClicked");
                        check(btnInv.contains(Mc264Hooks.CONTAINER_SCREEN + ".onScreenMouseReleased"),
                            "patched 26.4.1 MouseHandler.onButton redirects Screen.mouseReleased");
                        check(!btnInv.contains(Mc264Hooks.CLS_SCREEN + ".mouseClicked"),
                            "patched 26.4.1 MouseHandler.onButton leaves no unredirected Screen.mouseClicked");
                        check(!btnInv.contains(Mc264Hooks.CLS_SCREEN + ".mouseReleased"),
                            "patched 26.4.1 MouseHandler.onButton leaves no unredirected Screen.mouseReleased");
                        Set<String> dragInv = methodInvokes(patched, "handleAccumulatedMovement", "()V");
                        check(dragInv.contains(Mc264Hooks.CONTAINER_SCREEN + ".onScreenMouseDragged"),
                            "patched 26.4.1 MouseHandler.handleAccumulatedMovement redirects Screen.mouseDragged");
                        check(!dragInv.contains(Mc264Hooks.CLS_SCREEN + ".mouseDragged"),
                            "patched 26.4.1 MouseHandler.handleAccumulatedMovement leaves no unredirected Screen.mouseDragged");
                        Set<String> scrInv = methodInvokes(patched, "onScroll", "(JDD)V");
                        check(scrInv.contains(Mc264Hooks.CONTAINER_SCREEN + ".onScreenMouseScrolled"),
                            "patched 26.4.1 MouseHandler.onScroll redirects Screen.mouseScrolled");
                        check(!scrInv.contains(Mc264Hooks.CLS_SCREEN + ".mouseScrolled"),
                            "patched 26.4.1 MouseHandler.onScroll leaves no unredirected Screen.mouseScrolled");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 MouseHandler");
                    } else if (Mc264Hooks.CLS_ABSTRACT_SIGN_EDIT_SCREEN.equals(internal)) {
                        check(methodInvokes(patched, "init", "()V")
                                .contains(Mc264Hooks.SCREEN_TEXT + ".onSignEditInit"),
                            "patched 26.4.1 AbstractSignEditScreen.init calls onSignEditInit");
                        check(methodInvokes(patched, "removed", "()V")
                                .contains(Mc264Hooks.SCREEN_TEXT + ".onSignEditRemoved"),
                            "patched 26.4.1 AbstractSignEditScreen.removed calls onSignEditRemoved");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 AbstractSignEditScreen");
                    } else if (Mc264Hooks.CLS_BOOK_EDIT_SCREEN.equals(internal)) {
                        check(methodInvokes(patched, "updatePageContent", "()V")
                                .contains(Mc264Hooks.SCREEN_TEXT + ".onBookPageUpdated"),
                            "patched 26.4.1 BookEditScreen.updatePageContent calls onBookPageUpdated");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 BookEditScreen");
                    } else if (Mc264Hooks.CLS_DYNAMIC_ATLAS_ALLOCATOR.equals(internal)) {
                        check(methodInvokes(patched, "reclaimSpaceFor", "(Ljava/util/Set;)Z")
                                .contains(Mc264Hooks.CREATIVE_TAB_PAGES + ".filterReclaimSpaceFor"),
                            "patched 26.4.1 DynamicAtlasAllocator.reclaimSpaceFor calls filterReclaimSpaceFor");
                    } else if (Mc264Hooks.CLS_DEFAULT_TOOLTIP_POSITIONER.equals(internal)
                        || Mc264Hooks.CLS_MENU_TOOLTIP_POSITIONER.equals(internal)) {
                        check(methodInvokes(patched, "positionTooltip", Mc264Hooks.DESC_POSITION_TOOLTIP)
                                .contains(Mc264Hooks.BRIDGE + ".clampTooltipScreenWidth"),
                            "patched 26.4.1 " + internal + ".positionTooltip calls clampTooltipScreenWidth");
                        check(startsWithTooltipWidthClamp(patched),
                            "patched 26.4.1 " + internal + ".positionTooltip filters slot 1 at HEAD");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 " + internal);
                        if (Mc264Hooks.CLS_DEFAULT_TOOLTIP_POSITIONER.equals(internal)) {
                            testRealDefaultTooltipPositionerClamp(jar, patched);
                        }
                    } else if (Mc264Hooks.CLS_TOAST_MANAGER.equals(internal)) {
                        check(methodInvokes(patched, "extractRenderState", Mc264Hooks.DESC_TOAST_EXTRACT)
                                .contains(Mc264Hooks.BRIDGE + ".clampToastRightX"),
                            "patched 26.4.1 ToastManager.extractRenderState calls clampToastRightX");
                        check(clampsToastGuiWidth(patched),
                            "patched 26.4.1 ToastManager.extractRenderState filters guiWidth() immediately");
                        check(Mc264Hooks.patchClass(internal, raw, true, resolver) == null,
                            "dedicated server skips patching 26.4.1 ToastManager");
                    } else if (Mc264Hooks.CLS_ITEM_STACK.equals(internal)) {
                        check(methodInvokes(patched, "getTooltipLines",
                                "(Lnet/minecraft/world/item/Item$TooltipContext;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/TooltipFlag;)Ljava/util/List;")
                                .contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onGetTooltipLines"),
                            "patched 26.4.1 ItemStack.getTooltipLines calls onGetTooltipLines");
                        check(methodInvokes(patched, "getTooltipImage", "()Ljava/util/Optional;")
                                .contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onGetTooltipImage"),
                            "patched 26.4.1 ItemStack.getTooltipImage calls onGetTooltipImage");
                        var invs = methodInvokes(patched, "addDetailsToTooltip", Mc264Hooks.DESC_ADD_DETAILS_TO_TOOLTIP);
                        check(invs.contains(Mc264Hooks.ITEM_TOOLTIPS + ".onAfterAppendHoverText"),
                            "patched 26.4.1 ItemStack.addDetailsToTooltip calls onAfterAppendHoverText");
                        check(invs.contains(Mc264Hooks.ITEM_TOOLTIPS + ".onBeforeAdvancedTooltip"),
                            "patched 26.4.1 ItemStack.addDetailsToTooltip calls onBeforeAdvancedTooltip");
                        byte[] srvStack = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvStack != null, "dedicated server patches 26.4.1 ItemStack common hooks");
                        check(methodInvokes(srvStack, "getUseDuration", "(Lnet/minecraft/world/entity/LivingEntity;)I")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".filterUseDuration"),
                            "server ItemStack.getUseDuration calls filterUseDuration");
                        check(methodInvokes(srvStack, "processDurabilityChange",
                                "(ILnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/level/ServerPlayer;)I")
                                .contains(Mc264Hooks.ENTITY_TRAITS + ".filterDurabilityChange"),
                            "server ItemStack.processDurabilityChange calls filterDurabilityChange");
                        check(!methodInvokes(srvStack, "getTooltipLines",
                                "(Lnet/minecraft/world/item/Item$TooltipContext;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/TooltipFlag;)Ljava/util/List;")
                                .contains(Mc264Hooks.TOOLTIP_BRIDGE + ".onGetTooltipLines"),
                            "server ItemStack omits client tooltip hook");
                        for (byte[] bytes : new byte[][] { patched, srvStack }) {
                            var craftInvs = methodInvokes(bytes, "onCraftedBy",
                                "(Lnet/minecraft/world/entity/player/Player;I)V");
                            check(craftInvs.contains(Mc264Hooks.WORLD_OPS + ".onItemStackCraftedBy"),
                                "patched 26.4.1 ItemStack.onCraftedBy calls onItemStackCraftedBy");
                            check(!craftInvs.contains(Mc264Hooks.CLS_ITEM + ".onCraftedBy"),
                                "patched 26.4.1 ItemStack.onCraftedBy redirects Item.onCraftedBy");
                        }
                    } else if (Mc264Hooks.CLS_BREWING_STAND_BLOCK_ENTITY.equals(internal)) {
                        String doBrewDesc = "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BrewingStandBlockEntity;)V";
                        String isBrewableDesc = "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/block/entity/BrewingStandBlockEntity;)Z";
                        byte[] srvBrew = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvBrew != null, "dedicated server patches 26.4.1 BrewingStandBlockEntity");
                        for (byte[] bytes : new byte[][] { patched, srvBrew }) {
                            check(methodInvokes(bytes, "doBrew", doBrewDesc)
                                    .contains(Mc264Hooks.CUSTOM_BREWING + ".onDoBrew"),
                                "patched 26.4.1 BrewingStandBlockEntity.doBrew calls onDoBrew");
                            check(!methodInvokes(bytes, "isBrewable", isBrewableDesc)
                                    .contains(Mc264Hooks.CUSTOM_BREWING + ".onDoBrew"),
                                "patched 26.4.1 BrewingStandBlockEntity.isBrewable stays unhooked");
                        }
                    } else if (Mc264Hooks.CLS_CRAFTING_MENU.equals(internal)) {
                        String qmDesc = "(Lnet/minecraft/world/entity/player/Player;I)Lnet/minecraft/world/item/ItemStack;";
                        byte[] srvMenu = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvMenu != null, "dedicated server patches 26.4.1 CraftingMenu");
                        for (byte[] bytes : new byte[][] { patched, srvMenu }) {
                            var qmInvs = methodInvokes(bytes, "quickMoveStack", qmDesc);
                            check(qmInvs.contains(Mc264Hooks.WORLD_OPS + ".onCraftingMenuQuickCraft"),
                                "patched 26.4.1 CraftingMenu.quickMoveStack calls onCraftingMenuQuickCraft");
                            check(!qmInvs.contains("net/minecraft/world/inventory/Slot.onQuickCraft"),
                                "patched 26.4.1 CraftingMenu.quickMoveStack redirects Slot.onQuickCraft");
                            check(qmInvs.contains(Mc264Hooks.CLS_ITEM + ".onCraftedBy"),
                                "patched 26.4.1 CraftingMenu.quickMoveStack keeps pre-move Item.onCraftedBy");
                        }
                    }
                    List<String[]> containerSigs = CONTAINER_MIRROR_HOOKS.get(internal);
                    if (containerSigs != null) {
                        for (String[] sig : containerSigs) {
                            verifyContainerDirtyTail(internal, raw, patched, sig[0], sig[1]);
                        }
                        if (Mc264Hooks.CLS_ABSTRACT_FURNACE_BLOCK_ENTITY.equals(internal)) {
                            testRealFurnaceSetItemExecution(patched, "real-26.4.1(client)");
                        }
                    }
                    if (Mc264Hooks.CLS_ENTITY.equals(internal)
                        || Mc264Hooks.CLS_ENTITY_TYPE.equals(internal)
                        || Mc264Hooks.CLS_SERVER_PLAYER.equals(internal)
                        || Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE.equals(internal)
                        || Mc264Hooks.CLS_BLOCK_ITEM.equals(internal)
                        || Mc264Hooks.CLS_SERVER.equals(internal)
                        || Mc264Hooks.CLS_ENTITY_STORAGE.equals(internal)
                        || Mc264Hooks.CLS_LEVEL_CHUNK.equals(internal)
                        || Mc264Hooks.CLS_BLOCK_ENTITY.equals(internal)
                        || Mc264Hooks.CLS_BREWING_STAND_BLOCK_ENTITY.equals(internal)
                        || containerSigs != null
                        || Mc264Hooks.CLS_SERVER_ENTITY_CALLBACKS.equals(internal)
                        || Mc264Hooks.CLS_PIGLIN_AI.equals(internal)
                        || Mc264Hooks.CLS_POWDER_SNOW_BLOCK.equals(internal)
                        || Mc264Hooks.CLS_ITEM_ENTITY.equals(internal)
                        || Mc264Hooks.CLS_ABSTRACT_ARROW.equals(internal)
                        || Mc264Hooks.CLS_ENDERMAN.equals(internal)
                        || Mc264Hooks.CLS_SHULKER.equals(internal)
                        || Mc264Hooks.CLS_THROWN_ENDERPEARL.equals(internal)
                        || Mc264Hooks.CLS_TELEPORT_RANDOMLY_EFFECT.equals(internal)
                        || Mc264Hooks.CLS_BLOCK_COLLISIONS.equals(internal)
                        || Mc264Hooks.CLS_NODE_EVALUATOR.equals(internal)
                        || Mc264Hooks.CLS_ABSTRACT_THROWN_POTION.equals(internal)
                        || Mc264Hooks.CLS_APPLY_BONUS_COUNT.equals(internal)
                        || Mc264Hooks.CLS_ENCHANTED_COUNT_INCREASE.equals(internal)
                        || Mc264Hooks.CLS_DISPENSER_BLOCK.equals(internal)
                        || Mc264Hooks.CLS_SERVER_PLACE_RECIPE.equals(internal)
                        || Mc264Hooks.CLS_TAG_LOADER.equals(internal)
                        || Mc264Hooks.CLS_REGISTRY_PENDING_REGISTRATION.equals(internal)
                        || Mc264Hooks.CLS_ORE_FEATURE.equals(internal)
                        || Mc264Hooks.CLS_WORLD_DIMENSIONS.equals(internal)
                        || Mc264Hooks.CLS_MAPPED_REGISTRY.equals(internal)
                        || Mc264Hooks.CLS_ID_MAPPER.equals(internal)
                        || Mc264Hooks.CLS_DATA_COMPONENT_INITIALIZERS.equals(internal)
                        || Mc264Hooks.CLS_STAT_TYPE.equals(internal)
                        || Mc264Hooks.CLS_CREATIVE_MODE_TABS.equals(internal)
                        || Mc264Hooks.CLS_PALETTED_CONTAINER.equals(internal)) {
                        byte[] srvPatched = Mc264Hooks.patchClass(internal, raw, true, resolver);
                        check(srvPatched != null && srvPatched.length > 0, "server-patched " + internal);
                        List<VerifyError> srvErrs = ClassFileHooker.verify(srvPatched, resolver).stream()
                            .filter(e -> !baseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
                            .toList();
                        check(srvErrs.isEmpty(), "server ClassFile.verify introduced errors in " + internal + ": " + srvErrs);
                        if (containerSigs != null) {
                            for (String[] sig : containerSigs) {
                                verifyContainerDirtyTail(internal, raw, srvPatched, sig[0], sig[1]);
                            }
                            if (Mc264Hooks.CLS_ABSTRACT_FURNACE_BLOCK_ENTITY.equals(internal)) {
                                testRealFurnaceSetItemExecution(srvPatched, "real-26.4.1(server)");
                            }
                        }
                        if (Mc264Hooks.CLS_BLOCK_ITEM.equals(internal)) {
                            testRealBlockItemPlaceExecution(srvPatched, "real-26.4.1(server)");
                        }
                    }
                    verified++;
                }
            }
        }
        Path classesRoot = Path.of("host", "build", "core-classes-agent");
        Path adapterClass = classesRoot.resolve("com/marrow/mc264/Mc264Adapter.class");
        if (!Files.isRegularFile(adapterClass)) {
            classesRoot = Path.of("host", "build", "core-classes-mc264");
            adapterClass = classesRoot.resolve("com/marrow/mc264/Mc264Adapter.class");
        }
        if (Files.isRegularFile(adapterClass)) {
            java.lang.classfile.ClassModel am = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(adapterClass));
            Map<String, Set<String>> exportedByOwner = new HashMap<>();
            for (String internal : clientTargets) {
                for (ClassFileHooker.Hook h : Mc264Hooks.hooksFor(internal, false)) {
                    String owner = h.targetOwner();
                    Set<String> exported = exportedByOwner.get(owner);
                    if (exported == null) {
                        Path ownerClass = classesRoot.resolve(owner + ".class");
                        if (!Files.isRegularFile(ownerClass) && Mc264Hooks.BRIDGE.equals(owner)) {
                            ownerClass = Path.of("host", "build", "core-classes-bridge").resolve(owner + ".class");
                        }
                        check(Files.isRegularFile(ownerClass), "compiled hook target class exists: " + owner);
                        java.lang.classfile.ClassModel om = java.lang.classfile.ClassFile.of()
                            .parse(Files.readAllBytes(ownerClass));
                        check(om.flags().has(java.lang.reflect.AccessFlag.PUBLIC),
                            "hook target class is public: " + owner);
                        exported = new java.util.HashSet<>();
                        for (java.lang.classfile.MethodModel mm : om.methods()) {
                            if (mm.flags().has(java.lang.reflect.AccessFlag.PUBLIC)
                                && mm.flags().has(java.lang.reflect.AccessFlag.STATIC)) {
                                exported.add(mm.methodName().stringValue() + mm.methodType().stringValue());
                            }
                        }
                        exportedByOwner.put(owner, exported);
                    }
                    String sig = h.targetName() + h.targetDesc();
                    check(exported.contains(sig), owner + " exports public static " + sig);
                }
            }
            Set<String> adapterExported = exportedByOwner.getOrDefault("com/marrow/mc264/Mc264Adapter", Set.of());
            check(adapterExported.contains("onBloodstreamMainPass" + Mc264Hooks.DESC_BS_MAIN_PASS),
                "Mc264Adapter exports public static onBloodstreamMainPass" + Mc264Hooks.DESC_BS_MAIN_PASS);
            check(adapterExported.contains("onBloodstreamRedirectPipeline" + Mc264Hooks.DESC_BS_REDIRECT_PIPELINE),
                "Mc264Adapter exports public static onBloodstreamRedirectPipeline" + Mc264Hooks.DESC_BS_REDIRECT_PIPELINE);
            check(adapterExported.contains("onLodPrepare" + Mc264Hooks.DESC_LOD_PREPARE),
                "Mc264Adapter exports public static onLodPrepare" + Mc264Hooks.DESC_LOD_PREPARE);
            check(adapterExported.contains("onLodRenderOpaque" + Mc264Hooks.DESC_LOD_RENDER_PASS),
                "Mc264Adapter exports public static onLodRenderOpaque" + Mc264Hooks.DESC_LOD_RENDER_PASS);
            check(adapterExported.contains("onLodRenderTranslucent" + Mc264Hooks.DESC_LOD_RENDER_PASS),
                "Mc264Adapter exports public static onLodRenderTranslucent" + Mc264Hooks.DESC_LOD_RENDER_PASS);
            check(adapterExported.contains("onLodRenderTranslucentOit" + Mc264Hooks.DESC_LOD_RENDER_OIT),
                "Mc264Adapter exports public static onLodRenderTranslucentOit" + Mc264Hooks.DESC_LOD_RENDER_OIT);
            check(adapterExported.contains("onCaptureOpaqueDepthClassic" + Mc264Hooks.DESC_OPAQUE_DEPTH_CLASSIC),
                "Mc264Adapter exports public static onCaptureOpaqueDepthClassic" + Mc264Hooks.DESC_OPAQUE_DEPTH_CLASSIC);
            check(adapterExported.contains("onCaptureOpaqueDepthOit" + Mc264Hooks.DESC_OPAQUE_DEPTH_OIT),
                "Mc264Adapter exports public static onCaptureOpaqueDepthOit" + Mc264Hooks.DESC_OPAQUE_DEPTH_OIT);
            check(adapterExported.contains("onCameraDepthFar(FF)F"),
                "Mc264Adapter exports public static onCameraDepthFar(FF)F");
            check(adapterExported.contains("onCameraCullFov(FF)F"),
                "Mc264Adapter exports public static onCameraCullFov(FF)F");
            check(adapterExported.contains("shouldHideFirstPersonHand()Z"),
                "Mc264Adapter exports public static shouldHideFirstPersonHand()Z");
            check(adapterExported.contains("onAfterRenderItemInHand(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"),
                "Mc264Adapter exports public static onAfterRenderItemInHand");
            check(adapterExported.contains("shouldSuppressBlockOutline()Z"),
                "Mc264Adapter exports public static shouldSuppressBlockOutline()Z");
            check(adapterExported.contains("onFirstPersonItemSubmit(Lnet/minecraft/world/InteractionHand;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V"),
                "Mc264Adapter exports public static onFirstPersonItemSubmit");
            check(adapterExported.contains("onFogUpdateBuffer" + Mc264Hooks.DESC_FOG_UPDATE_BUFFER),
                "Mc264Adapter exports public static onFogUpdateBuffer" + Mc264Hooks.DESC_FOG_UPDATE_BUFFER);
            // Verify Mc264RegistrySwap exports every static trampoline invoked by injected reset methods,
            // and that neither Mc264RegistrySwap nor Mc264ClientRegistrySwap uses reflection or Unsafe.
            Path swapClass = classesRoot.resolve(Mc264Hooks.REGISTRY_SWAP + ".class");
            check(Files.isRegularFile(swapClass), "compiled Mc264RegistrySwap.class exists");
            ClassModel sm = ClassFile.of().parse(Files.readAllBytes(swapClass));
            Set<String> swapExported = new java.util.HashSet<>();
            for (java.lang.classfile.MethodModel mm : sm.methods()) {
                if (mm.flags().has(java.lang.reflect.AccessFlag.PUBLIC)
                    && mm.flags().has(java.lang.reflect.AccessFlag.STATIC)) {
                    swapExported.add(mm.methodName().stringValue() + mm.methodType().stringValue());
                }
            }
            for (String sig : List.of(
                "truncateRegistryBacking" + Mc264Hooks.DESC_TRUNCATE_REGISTRY_BACKING,
                "truncateIdMapperBacking" + Mc264Hooks.DESC_TRUNCATE_ID_MAPPER_BACKING,
                "truncateList" + Mc264Hooks.DESC_TRUNCATE_LIST,
                "copyIdentityKeySet" + Mc264Hooks.DESC_COPY_IDENTITY_KEY_SET,
                "pruneStatTypeMap" + Mc264Hooks.DESC_PRUNE_STAT_TYPE_MAP
            )) {
                check(swapExported.contains(sig), "Mc264RegistrySwap exports public static " + sig);
            }
            Path clientSwapClass = classesRoot.resolve(Mc264Hooks.CLIENT_REGISTRY_SWAP + ".class");
            check(Files.isRegularFile(clientSwapClass), "compiled Mc264ClientRegistrySwap.class exists");
            ClassModel csm = ClassFile.of().parse(Files.readAllBytes(clientSwapClass));
            Set<String> clientSwapExported = new java.util.HashSet<>();
            for (java.lang.classfile.MethodModel mm : csm.methods()) {
                if (mm.flags().has(java.lang.reflect.AccessFlag.PUBLIC)
                    && mm.flags().has(java.lang.reflect.AccessFlag.STATIC)) {
                    clientSwapExported.add(mm.methodName().stringValue() + mm.methodType().stringValue());
                }
            }
            check(clientSwapExported.contains("captureVanillaParticleProvidersOnce(Lnet/minecraft/core/WritableRegistry;Ljava/util/Map;)V"),
                "Mc264ClientRegistrySwap exports captureVanillaParticleProvidersOnce");
            check(clientSwapExported.contains("onParticleResourcesInit(Ljava/util/Map;)V"),
                "Mc264ClientRegistrySwap exports onParticleResourcesInit");
            for (Path p : List.of(swapClass, clientSwapClass)) {
                check(Files.isRegularFile(p), "compiled swap class exists: " + p.getFileName());
                ClassModel pm = ClassFile.of().parse(Files.readAllBytes(p));
                for (java.lang.classfile.constantpool.PoolEntry pe : pm.constantPool()) {
                    if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                        String cn = ce.asInternalName();
                        check(!cn.startsWith("java/lang/reflect/") && !cn.equals("sun/misc/Unsafe")
                                && !cn.equals("jdk/internal/misc/Unsafe"),
                            p.getFileName() + " must not reference " + cn);
                        if (p.equals(swapClass)) {
                            check(!cn.startsWith("net/minecraft/client/"),
                                "Mc264RegistrySwap must not reference client class " + cn);
                        }
                    } else if (pe instanceof java.lang.classfile.constantpool.MemberRefEntry mre) {
                        String mn = mre.name().stringValue();
                        check(!"setAccessible".equals(mn) && !"privateLookupIn".equals(mn),
                            p.getFileName() + " must not call " + mn);
                    }
                }
            }
            Path bridgeRoot = Path.of("host", "build", "core-classes-bridge");
            for (String bName : List.of(
                Mc264Hooks.IFACE_REGISTRY_RESET,
                Mc264Hooks.IFACE_ID_MAPPER_RESET,
                Mc264Hooks.IFACE_LIST_RESET,
                Mc264Hooks.IFACE_STAT_TYPE_RESET,
                Mc264Hooks.CREATIVE_RESET
            )) {
                Path bp = bridgeRoot.resolve(bName + ".class");
                check(Files.isRegularFile(bp), "bridge class exists: " + bName);
                ClassModel bm = ClassFile.of().parse(Files.readAllBytes(bp));
                for (java.lang.classfile.constantpool.PoolEntry pe : bm.constantPool()) {
                    if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                        check(!ce.asInternalName().startsWith("net/minecraft/"),
                            bName + " must not reference net.minecraft.*: " + ce.asInternalName());
                    }
                }
            }
            testMc264AdapterRegistrationContract(adapterClass, am);
            // Deferred HOOK_CHUNK_GEN writes must never invoke Level/ServerLevel.setBlock (cascading worldgen).
            boolean sawDeferredApply = false;
            boolean sawDeferredSetBlockState = false;
            boolean sawDeferredBoundsCheck = false;
            boolean sawApplyBoundsCheck = false;
            for (java.lang.classfile.MethodModel mm : am.methods()) {
                if (mm.code().isEmpty()) {
                    continue;
                }
                String mn = mm.methodName().stringValue();
                boolean isDeferred = "drainDeferredChunkGenWrites".equals(mn)
                    || "flushDeferredChunkGenWritesForChunk".equals(mn)
                    || "applyDeferredWritesToChunk".equals(mn);
                if (!isDeferred && !"applyServerBlockWrite".equals(mn)) {
                    continue;
                }
                if ("applyDeferredWritesToChunk".equals(mn)) {
                    sawDeferredApply = true;
                }
                for (java.lang.classfile.CodeElement el : mm.code().get()) {
                    if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (isDeferred) {
                            check(!"setBlock".equals(name),
                                "Mc264Adapter." + mn + " must not call " + owner + ".setBlock");
                            if ("applyDeferredWritesToChunk".equals(mn)) {
                                if (Mc264Hooks.CLS_LEVEL_CHUNK.equals(owner) && "setBlockState".equals(name)) {
                                    sawDeferredSetBlockState = true;
                                }
                                if ("isInValidBounds".equals(name)) {
                                    sawDeferredBoundsCheck = true;
                                }
                            }
                        } else if ("isInValidBounds".equals(name)) {
                            sawApplyBoundsCheck = true;
                        }
                    }
                }
            }
            check(sawDeferredApply && sawDeferredSetBlockState && sawDeferredBoundsCheck,
                "applyDeferredWritesToChunk checks isInValidBounds and writes via LevelChunk.setBlockState");
            check(sawApplyBoundsCheck, "applyServerBlockWrite checks isInValidBounds during HOOK_CHUNK_GEN");
            // Startup lifecycle checkpoints must invoke verifyMc264Hooks -> Boot.requireMc264HooksHealthy.
            Set<String> hookCheckpoints = Set.of(
                "onBootstrapStreamsWrapped",
                "onBeforeRegistryFreeze",
                "onBeforeWindowCreate",
                "onClientInit",
                "onBeforeServerLoadLevel",
                "onServerLoadLevel"
            );
            Set<String> wiredCheckpoints = new java.util.HashSet<>();
            boolean helperCallsBoot = false;
            for (java.lang.classfile.MethodModel mm : am.methods()) {
                if (mm.code().isEmpty()) {
                    continue;
                }
                String mn = mm.methodName().stringValue();
                if (hookCheckpoints.contains(mn)) {
                    for (java.lang.classfile.CodeElement el : mm.code().get()) {
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && Mc264Hooks.ADAPTER.equals(inv.owner().asInternalName())
                            && "verifyMc264Hooks".equals(inv.name().stringValue())) {
                            wiredCheckpoints.add(mn);
                        }
                    }
                } else if ("verifyMc264Hooks".equals(mn)) {
                    for (java.lang.classfile.CodeElement el : mm.code().get()) {
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && "com/marrow/hostcore/HostCoreAgent$Boot".equals(inv.owner().asInternalName())
                            && "requireMc264HooksHealthy".equals(inv.name().stringValue())) {
                            helperCallsBoot = true;
                        }
                    }
                }
            }
            check(wiredCheckpoints.equals(hookCheckpoints),
                "Mc264Adapter startup checkpoints call verifyMc264Hooks: " + wiredCheckpoints);
            check(helperCallsBoot, "Mc264Adapter.verifyMc264Hooks delegates to Boot.requireMc264HooksHealthy");
            verifyMc264HudPhasesClass(adapterClass.resolveSibling("Mc264HudPhases.class"));
            testRenderpearlWorldBridgeSamplers(adapterClass.resolveSibling("RenderpearlWorldBridge.class"));
            testTerrainMaterialClassifierClass(adapterClass.resolveSibling("TerrainMaterialClassifier.class"));
            testTerrainStrandSubdividerClass(adapterClass.resolveSibling("TerrainStrandSubdivider.class"));
            testMetalPrimitiveTopology(
                adapterClass.resolveSibling("metal").resolve("MetalBackend$MetalDeviceBackend.class"));
        }
        testPendingBakeQueue();
        testHostWiringMatchesSchema(adapterClass);
        testMc264ClassTransformerRealJar(jarPath);
        int sdlVerified = testHeadlessSdl3RealJar(jarPath);
        System.out.println("[Mc264HooksTest] PASS (" + checks + " checks, real264ClassesVerified=" + verified + ", realSdlClassesVerified=" + sdlVerified + ")");
    }
}
