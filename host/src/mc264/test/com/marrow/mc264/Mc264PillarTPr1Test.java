package com.marrow.mc264;

import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.vertex.PoseStack;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.decoration.ArmorStand;

/**
 * Unit checks for Pillar T PR 1 (zero-ABI fixes: {@code SKULL_PRESET_SPIDER = 6},
 * {@code LivingEntity.damageCooldownTime}-only {@code entity_set_invulnerable_time},
 * and cancellable {@code MarrowCrossbowItem}/{@code MarrowBowItem.onUseTick} before {@code super}).
 */
public final class Mc264PillarTPr1Test {
    private static int checks;

    private Mc264PillarTPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarTPr1Test] FAIL: " + msg);
        }
    }

    private static void checkNear(float actual, float expected, float eps, String msg) {
        check(Math.abs(actual - expected) <= eps, msg + " (expected " + expected + ", got " + actual + ")");
    }

    private static boolean hasRuntimeCp() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException");
            Class.forName("org.slf4j.LoggerFactory");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    private static ClassModel readClass(String resource) throws Exception {
        try (InputStream in = Mc264PillarTPr1Test.class.getClassLoader().getResourceAsStream(resource)) {
            check(in != null, "class resource present: " + resource);
            return ClassFile.of().parse(in.readAllBytes());
        }
    }

    private static MethodModel findMethod(ClassModel cm, String name) {
        for (MethodModel mm : cm.methods()) {
            if (mm.methodName().equalsString(name)) {
                return mm;
            }
        }
        throw new AssertionError("missing method " + name + " in " + cm.thisClass().asInternalName());
    }

    private static void testMsklSpiderParse() {
        check(McntExtDir.SKULL_PRESET_SPIDER == 6, "SKULL_PRESET_SPIDER == 6");
        check(McntExtDir.SKULL_PRESET_MAX == 6, "SKULL_PRESET_MAX == 6");

        byte[] tex = "minecraft:textures/entity/spider/spider.png".getBytes(StandardCharsets.UTF_8);
        byte[] ov = "minecraft:textures/entity/spider/spider_eyes.png".getBytes(StandardCharsets.UTF_8);
        byte[] snd = "minecraft:entity.spider.ambient".getBytes(StandardCharsets.UTF_8);

        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = tex.length + ov.length + snd.length;
        int msklOff = (poolOff + poolLen + 7) & ~7;
        int msklLen = 16 + McntExtDir.STRIDE_SKULL_DEF;
        int mextOff = (msklOff + msklLen + 7) & ~7;
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        System.arraycopy(tex, 0, raw, poolOff, tex.length);
        System.arraycopy(ov, 0, raw, poolOff + tex.length, ov.length);
        System.arraycopy(snd, 0, raw, poolOff + tex.length + ov.length, snd.length);

        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        long h = Xxh64.hash("spartanweaponry:spider_head");
        bb.putInt(msklOff, McntExtDir.MSKL_MAGIC);
        bb.putInt(msklOff + 4, 1);
        bb.putInt(msklOff + 8, McntExtDir.STRIDE_SKULL_DEF);
        bb.putInt(msklOff + 12, McntExtDir.MSKL_VERSION);
        int rec = msklOff + 16;
        bb.putLong(rec, h);
        bb.putInt(rec + 8, 0);
        bb.putInt(rec + 12, tex.length);
        bb.putInt(rec + 16, tex.length);
        bb.putInt(rec + 20, ov.length);
        bb.put(rec + 24, (byte) McntExtDir.SKULL_PRESET_SPIDER);
        bb.put(rec + 25, (byte) McntExtDir.SKULL_FLAG_OVERLAY_EMISSIVE);
        bb.putShort(rec + 26, (short) 64);
        bb.putShort(rec + 28, (short) 32);
        bb.putShort(rec + 30, (short) 0);
        bb.putInt(rec + 32, tex.length + ov.length);
        bb.putInt(rec + 36, snd.length);

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MSKL_MAGIC);
        bb.putInt(mextOff + 20, msklOff);
        bb.putInt(mextOff + 24, msklLen);
        bb.putShort(mextOff + 28, (short) McntExtDir.MSKL_VERSION);
        bb.putShort(mextOff + 30, (short) 0);

        McntExtDir.Parsed parsed = McntExtDir.parse(raw);
        check(parsed.skulls().length == 1, "MSKL parsed 1 spider skull");
        McntExtDir.SkullDef sd = parsed.skulls()[0];
        check(sd.blockHash() == h, "MSKL spider blockHash");
        check(sd.preset() == McntExtDir.SKULL_PRESET_SPIDER, "MSKL spider preset");
        check(sd.overlayEmissive(), "MSKL spider overlayEmissive");
        check(sd.texW() == 64 && sd.texH() == 32, "MSKL spider 64x32");

        // Preset 7 (SKULL_PRESET_MAX + 1) must fail closed.
        bb.put(rec + 24, (byte) (McntExtDir.SKULL_PRESET_MAX + 1));
        boolean rejected = false;
        try {
            McntExtDir.parse(raw);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "MSKL rejects preset > SKULL_PRESET_MAX");
    }

    private static void testSpiderLayerUvs() {
        ModelPart root = Mc264SkullsClient.buildSpiderLayer(0, 0).bakeRoot();
        check(root.hasChild("head"), "spider layer has head child");
        ModelPart head = root.getChild("head");
        List<ModelPart.Cube> cubes = new ArrayList<>();
        head.visit(new PoseStack(), (pose, path, idx, cube) -> cubes.add(cube));
        check(cubes.size() == 1, "spider head has 1 cube");
        ModelPart.Cube cube = cubes.get(0);
        checkNear(cube.minX, -4.0f, 1e-4f, "spider minX");
        checkNear(cube.minY, -8.0f, 1e-4f, "spider minY");
        checkNear(cube.minZ, -4.0f, 1e-4f, "spider minZ");
        checkNear(cube.maxX, 4.0f, 1e-4f, "spider maxX");
        checkNear(cube.maxY, 0.0f, 1e-4f, "spider maxY");
        checkNear(cube.maxZ, 4.0f, 1e-4f, "spider maxZ");

        float minU = Float.POSITIVE_INFINITY;
        float maxU = Float.NEGATIVE_INFINITY;
        float minV = Float.POSITIVE_INFINITY;
        float maxV = Float.NEGATIVE_INFINITY;
        for (ModelPart.Polygon poly : cube.polygons) {
            for (ModelPart.Vertex v : poly.vertices()) {
                minU = Math.min(minU, v.u());
                maxU = Math.max(maxU, v.u());
                minV = Math.min(minV, v.v());
                maxV = Math.max(maxV, v.v());
            }
        }
        // 8x8x8 box at texOffs(32, 4) on 64x32 spans U in [32, 64]/64 and V in [4, 20]/32.
        checkNear(minU, 32.0f / 64.0f, 1e-4f, "spider minU (32/64)");
        checkNear(maxU, 64.0f / 64.0f, 1e-4f, "spider maxU (64/64)");
        checkNear(minV, 4.0f / 32.0f, 1e-4f, "spider minV (4/32)");
        checkNear(maxV, 20.0f / 32.0f, 1e-4f, "spider maxV (20/32)");

        // Custom texture dimensions override defaults.
        ModelPart root128 = Mc264SkullsClient.buildSpiderLayer(128, 64).bakeRoot();
        List<ModelPart.Cube> cubes128 = new ArrayList<>();
        root128.getChild("head").visit(new PoseStack(), (pose, path, idx, c) -> cubes128.add(c));
        float minU128 = Float.POSITIVE_INFINITY;
        float minV128 = Float.POSITIVE_INFINITY;
        for (ModelPart.Polygon poly : cubes128.get(0).polygons) {
            for (ModelPart.Vertex v : poly.vertices()) {
                minU128 = Math.min(minU128, v.u());
                minV128 = Math.min(minV128, v.v());
            }
        }
        checkNear(minU128, 32.0f / 128.0f, 1e-4f, "spider 128x64 minU");
        checkNear(minV128, 4.0f / 64.0f, 1e-4f, "spider 128x64 minV");
    }

    private static void testBytecodeContracts() throws Exception {
        // GAP-SW-F1: buildModel delegates SKULL_PRESET_SPIDER to buildSpiderLayer.
        ClassModel skulls = readClass("com/marrow/mc264/Mc264SkullsClient.class");
        boolean callsSpiderLayer = false;
        for (CodeElement el : findMethod(skulls, "buildModel").code().orElseThrow()) {
            if (el instanceof InvokeInstruction inv && inv.name().equalsString("buildSpiderLayer")) {
                callsSpiderLayer = true;
            }
        }
        check(callsSpiderLayer, "Mc264SkullsClient.buildModel calls buildSpiderLayer");

        // GAP-SW-F2: applyInvulnTime writes damageCooldownTime and setInvulnerableTime on disjoint branches.
        ClassModel proj = readClass("com/marrow/mc264/Mc264Projectiles.class");
        int idx = 0;
        int putCooldown = -1;
        int callSetInvuln = -1;
        int branchOrReturnBetween = -1;
        for (CodeElement el : findMethod(proj, "applyInvulnTime").code().orElseThrow()) {
            if (el instanceof FieldInstruction fi && fi.name().equalsString("damageCooldownTime")) {
                putCooldown = idx;
            } else if (el instanceof InvokeInstruction inv && inv.name().equalsString("setInvulnerableTime")) {
                callSetInvuln = idx;
            } else if (putCooldown >= 0 && callSetInvuln < 0
                && (el instanceof BranchInstruction || el instanceof ReturnInstruction)) {
                branchOrReturnBetween = idx;
            }
            idx++;
        }
        check(putCooldown >= 0 && callSetInvuln > putCooldown && branchOrReturnBetween > putCooldown,
            "applyInvulnTime puts setInvulnerableTime in else branch after damageCooldownTime");

        // GAP-SW-F3: MarrowCrossbowItem and MarrowBowItem onUseTick dispatch before super and can return early.
        for (String cls : new String[] {
            "com/marrow/mc264/MarrowRangedItems$MarrowCrossbowItem.class",
            "com/marrow/mc264/MarrowRangedItems$MarrowBowItem.class",
        }) {
            ClassModel cm = readClass(cls);
            int i = 0;
            int dispatchAt = -1;
            int earlyRetAt = -1;
            int superAt = -1;
            for (CodeElement el : findMethod(cm, "onUseTick").code().orElseThrow()) {
                if (el instanceof InvokeInstruction inv) {
                    if (inv.name().equalsString("dispatchUseLifecycle")) {
                        dispatchAt = i;
                    } else if (inv.name().equalsString("onUseTick")) {
                        superAt = i;
                    }
                } else if (el instanceof ReturnInstruction && dispatchAt >= 0 && superAt < 0) {
                    earlyRetAt = i;
                }
                i++;
            }
            check(dispatchAt >= 0 && earlyRetAt > dispatchAt && superAt > earlyRetAt,
                cls + ".onUseTick dispatches and returns on cancel before super.onUseTick");
        }
    }

    private static void testRuntimeBehavior() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        java.lang.reflect.Field f = unsafeCls.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        java.lang.reflect.Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

        // GAP-SW-F2: LivingEntity updates only damageCooldownTime; non-living updates invulnerableTime.
        LivingEntity living = (LivingEntity) alloc.invoke(unsafe, ArmorStand.class);
        living.damageCooldownTime = 20;
        living.setInvulnerableTime(0);
        Mc264Projectiles.applyInvulnTime(living, 14);
        check(living.damageCooldownTime == 14, "LivingEntity.damageCooldownTime set to 14");
        check(living.getInvulnerableTime() == 0, "LivingEntity.invulnerableTime left at 0");
        check(!living.isTemporarilyInvulnerable(), "LivingEntity not temporarily invulnerable");

        Entity nonLiving = (Entity) alloc.invoke(unsafe, Marker.class);
        nonLiving.setInvulnerableTime(0);
        Mc264Projectiles.applyInvulnTime(nonLiving, 12);
        check(nonLiving.getInvulnerableTime() == 12, "non-living Entity.invulnerableTime set to 12");
        check(nonLiving.isTemporarilyInvulnerable(), "non-living Entity is temporarily invulnerable");
    }

    public static void main(String[] args) throws Exception {
        testMsklSpiderParse();
        testBytecodeContracts();
        boolean rt = hasRuntimeCp();
        if (rt) {
            testSpiderLayerUvs();
            testRuntimeBehavior();
        }
        System.out.println("[Mc264PillarTPr1Test] PASS (" + checks + " checks, runtimeCp=" + rt + ")");
    }
}