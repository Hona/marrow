package com.marrow.hostcore;

import java.io.InputStream;
import java.lang.classfile.ClassHierarchyResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
        bb.putLong(24, 0x8609CD4896C848AFL);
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
        buf.putInt(blkOff + 32, McntDefs.BLK_REQUIRES_TOOL | McntDefs.BLK_EMITS_REDSTONE);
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
        check(d.stateBits() == 4 && d.flags() == (McntDefs.BLK_REQUIRES_TOOL | McntDefs.BLK_EMITS_REDSTONE), "block flags");
        check(d.modelId() == 7 && d.lootTableId() == 8 && d.mapColor() == 0xFF884422, "block ids/color");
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

    public static void main(String[] args) throws Exception {
        Set<String> serverTargets = Mc264Hooks.targetClasses(true);
        Set<String> clientTargets = Mc264Hooks.targetClasses(false);
        check(serverTargets.size() == 10, "expected 10 dedicated-server target classes, got " + serverTargets.size());
        check(clientTargets.size() == 18, "expected 18 client target classes, got " + clientTargets.size());
        check(clientTargets.containsAll(serverTargets), "client targets include all server targets");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_DEFAULT_ATTRIBUTES, true), "server targets DefaultAttributes");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ENTITY_RENDERERS, false), "client targets EntityRenderers");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ENTITY_RENDERERS, true), "dedicated server skips EntityRenderers");
        check("marrow.entity_mirror_ring".equals(HostCoreRuntime.CFG_ENTITY_MIRROR_RING), "entity mirror config key");
        check(HostCoreRuntime.ENTITY_MIRROR_RING_CAPACITY == 512L * 1024L, "entity mirror ring capacity is 512 KiB");
        check("minecraft:speed".equals(HostCoreRuntime.canonicalVanillaEffectId(1)), "canonicalVanillaEffectId(1)");
        check(HostCoreRuntime.canonicalVanillaEffectId(0) == null, "canonicalVanillaEffectId(0) is null");
        McntDefs.EnchantmentDef enc = new McntDefs.EnchantmentDef(0, "marrow:test", 1L, 0, 11, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0);
        check(McntDefs.synthesizeEnchantmentJson(enc, HostAbi.MC_26_4_1, "marrow:test") != null, "McntDefs accepts MC_26_4_1");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER_LIST, true), "server targets PlayerList");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MINECRAFT, true), "dedicated server skips Minecraft client");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MINECRAFT, false), "client targets Minecraft");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_REGISTRY_BUILDER, true), "server targets BuiltinRegistryBuilder");
        check(Mc264Hooks.patchClass("java/lang/Object", new byte[0], false, null) == null, "untargeted returns null");
        check(HostCoreAgent.parseMcVersion("26.4.1") == HostAbi.MC_26_4_1, "parseMcVersion(26.4.1) == MC_26_4_1");
        check(HostAbi.MC_26_4_1 == 260401, "MC_26_4_1 == 260401");
        testDecodeBlocksFromMcnt();
        testVersionPolicy();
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
                        baseline.add(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*"));
                    }
                    List<VerifyError> newErrs = ClassFileHooker.verify(patched, resolver).stream()
                        .filter(e -> !baseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
                        .toList();
                    check(newErrs.isEmpty(), "ClassFile.verify introduced errors in " + internal + ": " + newErrs);
                    verified++;
                }
            }
        }
        Path adapterClass = Path.of("host", "build", "core-classes-agent", "com", "marrow", "mc264", "Mc264Adapter.class");
        if (!Files.isRegularFile(adapterClass)) {
            adapterClass = Path.of("host", "build", "core-classes-mc264", "com", "marrow", "mc264", "Mc264Adapter.class");
        }
        if (Files.isRegularFile(adapterClass)) {
            java.lang.classfile.ClassModel am = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(adapterClass));
            Set<String> exported = new java.util.HashSet<>();
            for (java.lang.classfile.MethodModel mm : am.methods()) {
                if (mm.flags().has(java.lang.reflect.AccessFlag.PUBLIC)
                    && mm.flags().has(java.lang.reflect.AccessFlag.STATIC)) {
                    exported.add(mm.methodName().stringValue() + mm.methodType().stringValue());
                }
            }
            for (String internal : clientTargets) {
                for (ClassFileHooker.Hook h : Mc264Hooks.hooksFor(internal, false)) {
                    String sig = h.targetName() + h.targetDesc();
                    check(exported.contains(sig), "Mc264Adapter exports public static " + sig);
                }
            }
        }
        System.out.println("[Mc264HooksTest] PASS (" + checks + " checks, real264ClassesVerified=" + verified + ")");
    }
}
