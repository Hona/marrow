package com.marrow.hostcore;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/**
 * Verifies {@link Mc264RenderAccelHooks} against real Minecraft {@code 26.4.1} bytecode
 * (including chained after {@link Mc264Hooks#patchClass}), checks every exported helper
 * signature, and validates {@code RenderAccelState} default-off and {@code CLOTIMG1} gating.
 */
public final class Mc264RenderAccelHooksTest {
    private static int checks;

    private Mc264RenderAccelHooksTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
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
        return Files.isRegularFile(cached) ? cached : null;
    }

    private static List<JarFile> openClasspathJars(Path primaryJar) throws IOException {
        List<JarFile> jars = new ArrayList<>();
        jars.add(new JarFile(primaryJar.toFile()));
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp != null && !cp.isBlank()) {
            for (String part : cp.split(Pattern.quote(File.pathSeparator))) {
                if (part.isBlank()) continue;
                Path p = Path.of(part.trim());
                if (Files.isRegularFile(p) && p.toString().endsWith(".jar") && !p.equals(primaryJar)) {
                    jars.add(new JarFile(p.toFile()));
                }
            }
        }
        return jars;
    }

    private static ClassHierarchyResolver resolverForJars(List<JarFile> jars) {
        ClassHierarchyResolver fromJars = ClassHierarchyResolver.ofResourceParsing((ClassDesc cd) -> {
            String desc = cd.descriptorString();
            if (!desc.startsWith("L") || !desc.endsWith(";")) {
                return null;
            }
            String entryName = desc.substring(1, desc.length() - 1) + ".class";
            for (JarFile jf : jars) {
                JarEntry e = jf.getJarEntry(entryName);
                if (e != null) {
                    try {
                        return jf.getInputStream(e);
                    } catch (IOException ex) {
                        return null;
                    }
                }
            }
            return null;
        });
        return ClassFileHooker.offlineResolver(fromJars.orElse(ClassHierarchyResolver.defaultResolver()));
    }

    private static Set<String> publicStaticMethods(Path classFile) throws IOException {
        ClassModel cm = ClassFile.of().parse(Files.readAllBytes(classFile));
        Set<String> out = new HashSet<>();
        for (MethodModel mm : cm.methods()) {
            if (mm.flags().has(AccessFlag.PUBLIC) && mm.flags().has(AccessFlag.STATIC)) {
                out.add(mm.methodName().stringValue() + mm.methodType().stringValue());
            }
        }
        return out;
    }

    private static void testDisjointOwnershipAndSideGating() {
        check(Mc264RenderAccelHooks.targetClasses(true).isEmpty(), "dedicated server has zero render accel targets");
        Set<String> cli = Mc264RenderAccelHooks.targetClasses(false);
        check(cli.size() >= 25, "expected at least 25 client render accel targets, got " + cli.size());
        check(!Mc264RenderAccelHooks.isTargetClass(Mc264RenderAccelHooks.CLS_VK_CMD_ENCODER, true),
            "server rejects VulkanCommandEncoder");
        check(Mc264RenderAccelHooks.patchClass(Mc264RenderAccelHooks.CLS_VK_CMD_ENCODER, new byte[0], true, null) == null,
            "server patchClass returns null");

        // Verify disjoint ownership with parallel builders.
        for (String forbidden : List.of(
            "net/minecraft/client/renderer/extract/LevelExtractor",
            "net/minecraft/client/renderer/chunk/SectionCompiler",
            "com/mojang/blaze3d/vertex/SectionBufferBuilder",
            "net/minecraft/client/renderer/texture/TextureAtlas",
            "net/minecraft/client/gui/render/GuiRenderer"
        )) {
            check(!cli.contains(forbidden), "must not target " + forbidden);
        }
        for (ClassFileHooker.Hook h : Mc264RenderAccelHooks.hooksFor(Mc264RenderAccelHooks.CLS_GAME_RENDERER, false)) {
            check("render".equals(h.methodName()) || "render3dHud".equals(h.methodName()),
                "GameRenderer hook restricted to render/render3dHud, got " + h.methodName());
        }
        Set<String> allowedLr = Set.of(
            "addMainPass", "lambda$addMainPass$0", "addCloudsPass", "lambda$addCloudsPass$0",
            "getImprovedFogTextures", "addSkyPass", "lambda$addSkyPass$0", "blitSky");
        for (ClassFileHooker.Hook h : Mc264RenderAccelHooks.hooksFor(Mc264RenderAccelHooks.CLS_LEVEL_RENDERER, false)) {
            check(allowedLr.contains(h.methodName()),
                "LevelRenderer hook outside owned methods: " + h.methodName());
        }
    }

    private static void testExportedSignaturesAndState() throws Exception {
        Path base = Path.of("host", "build", "core-classes-agent");
        Path stateCls = base.resolve("com/marrow/mc264/RenderAccelState.class");
        Path vkCls = base.resolve("com/marrow/mc264/RenderpearlVulkanAccel.class");
        Path frCls = base.resolve("com/marrow/mc264/RenderpearlFrameAccel.class");
        if (!Files.isRegularFile(stateCls) || !Files.isRegularFile(vkCls) || !Files.isRegularFile(frCls)) {
            return;
        }
        Map<String, Set<String>> exports = new HashMap<>();
        exports.put(Mc264RenderAccelHooks.STATE, publicStaticMethods(stateCls));
        exports.put(Mc264RenderAccelHooks.VK_ACCEL, publicStaticMethods(vkCls));
        exports.put(Mc264RenderAccelHooks.FRAME_ACCEL, publicStaticMethods(frCls));

        for (String target : Mc264RenderAccelHooks.targetClasses(false)) {
            for (ClassFileHooker.Hook h : Mc264RenderAccelHooks.hooksFor(target, false)) {
                Set<String> set = exports.get(h.targetOwner());
                String sig = h.targetName() + h.targetDesc();
                check(set != null && set.contains(sig),
                    h.targetOwner() + " exports public static " + sig);
            }
        }
        // Custom CodeTransform entrypoints.
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains("shouldDeferTransientCmdBuf()Z"),
            "exports shouldDeferTransientCmdBuf");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains(
            "allocLazyTransientCmdBuf(Lcom/mojang/renderpearl/backend/vulkan/VulkanCommandEncoder;)Lorg/lwjgl/vulkan/VkCommandBuffer;"),
            "exports allocLazyTransientCmdBuf");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains(
            "takePendingTransientCmdBuf()Lorg/lwjgl/vulkan/VkCommandBuffer;"),
            "exports takePendingTransientCmdBuf");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains(
            "pollSubmitSemaphore(Lcom/mojang/renderpearl/backend/vulkan/VulkanDevice;JJ)J"),
            "exports pollSubmitSemaphore");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains(
            "repushFeUniforms(Ljava/util/HashMap;Lcom/mojang/renderpearl/frontend/FrontendRenderPipeline;"
                + "Lcom/mojang/renderpearl/backend/api/RenderPassBackend;)V"),
            "exports repushFeUniforms");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains(
            "acquireMovingBlockRenderer(ZZLnet/minecraft/client/color/block/BlockColors;)"
                + "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;"),
            "exports acquireMovingBlockRenderer");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains(
            "onDeviceInitTail(Lcom/mojang/renderpearl/backend/vulkan/VulkanDevice;)V"),
            "exports onDeviceInitTail");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains("queryMemoryInfo([J)Z"),
            "exports queryMemoryInfo");
        check(exports.get(Mc264RenderAccelHooks.VK_ACCEL).contains("onEmptyTransientSkipped()V"),
            "exports onEmptyTransientSkipped");
        check(exports.get(Mc264RenderAccelHooks.FRAME_ACCEL).contains(
            "extractAttachmentTextures(Ljava/util/List;)Ljava/util/List;"),
            "exports extractAttachmentTextures");

        // Ensure RenderpearlFrameAccel has zero Vulkan backend or LWJGL Vulkan references.
        String frBytesAscii = new String(Files.readAllBytes(frCls), StandardCharsets.ISO_8859_1);
        check(!frBytesAscii.contains("org/lwjgl/vulkan") && !frBytesAscii.contains("backend/vulkan"),
            "RenderpearlFrameAccel stays backend-agnostic (zero Vulkan references)");

        // Validate RenderAccelState default-off, syncFromHooksMask, and CLOTIMG1 header scan.
        Class<?> ras = Class.forName("com.marrow.mc264.RenderAccelState");
        Field sd = ras.getField("stateDedup");
        Field force = ras.getField("FORCE");
        if (!force.getBoolean(null)) {
            check(!sd.getBoolean(null), "stateDedup defaults to false on bare Marrow");
        }
        Method sync = ras.getMethod("syncFromHooksMask", long.class);
        sync.invoke(null, HostAbi.HOOK_STATE_DEDUP);
        check(sd.getBoolean(null), "syncFromHooksMask enables stateDedup on bit 44");
        sync.invoke(null, 0L);
        if (!force.getBoolean(null)) {
            check(!sd.getBoolean(null), "syncFromHooksMask disables stateDedup when bit 44 cleared");
        }

        Method clotCheck = ras.getMethod("clotDeclaresHook", Path.class, long.class);
        Path tmp = Files.createTempFile("marrow-accel-clot-", ".clot");
        try {
            // 320-byte header+dir + 64-byte aligned SECT_MOD_TABLE (1 mod = 32 B + 32 B pad).
            ByteBuffer img = ByteBuffer.allocate(384).order(ByteOrder.LITTLE_ENDIAN);
            img.put("CLOTIMG1".getBytes(StandardCharsets.US_ASCII));
            img.putInt(8, 1);       // version
            img.putLong(16, 384L);  // total bytes (64-byte aligned)
            img.putInt(24, 1);      // mod_count
            img.putInt(28, 10);     // sect_count
            img.putInt(64, 5);      // off_g = 320 >> 6 = 5
            img.putInt(68, 1);      // elem_count = 1
            img.putLong(72, 32L);   // byte_len = 32
            img.putLong(320 + 24, 1L << 4); // unrelated hook bit
            Files.write(tmp, img.array());
            check(Boolean.FALSE.equals(clotCheck.invoke(null, tmp, HostAbi.HOOK_STATE_DEDUP)),
                "clotDeclaresHook false when bit 44 absent");

            img.putLong(320 + 24, HostAbi.HOOK_STATE_DEDUP | 1L);
            Files.write(tmp, img.array());
            check(Boolean.TRUE.equals(clotCheck.invoke(null, tmp, HostAbi.HOOK_STATE_DEDUP)),
                "clotDeclaresHook true when bit 44 present");
        } finally {
            Files.deleteIfExists(tmp);
        }

        Method summary = ras.getMethod("statsSummary");
        String s = (String) summary.invoke(null);
        check(s != null && s.contains("barriers(") && s.contains("asyncPresent("),
            "statsSummary contains expected fields: " + s);
    }

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors();
        testDisjointOwnershipAndSideGating();
        testExportedSignaturesAndState();

        Path jarPath = findMc264Jar();
        int verified = 0;
        int chained = 0;
        if (jarPath != null) {
            List<JarFile> jars = openClasspathJars(jarPath);
            try {
                JarFile clientJar = jars.get(0);
                ClassHierarchyResolver resolver = resolverForJars(jars);
                boolean hasFullCp = jars.size() > 1;
                for (String internal : Mc264RenderAccelHooks.targetClasses(false)) {
                    JarEntry entry = clientJar.getJarEntry(internal + ".class");
                    check(entry != null, "26.4.1 JAR contains " + internal);
                    byte[] raw;
                    try (InputStream in = clientJar.getInputStream(entry)) {
                        raw = in.readAllBytes();
                    }
                    // 1. Standalone patch + verify.
                    byte[] patched = Mc264RenderAccelHooks.patchClass(internal, raw, false, resolver);
                    check(patched != null && patched.length > 0, "patched " + internal);
                    List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
                    if (hasFullCp) {
                        check(errs.isEmpty(), "ClassFile.verify errors in " + internal + ": " + errs);
                    } else {
                        Set<String> baseline = new HashSet<>();
                        for (VerifyError e : ClassFileHooker.verify(raw, resolver)) {
                            baseline.add(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*"));
                        }
                        List<VerifyError> newErrs = errs.stream()
                            .filter(e -> !baseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
                            .toList();
                        check(newErrs.isEmpty(), "ClassFile.verify introduced errors in " + internal + ": " + newErrs);
                    }
                    // 2. Chained after Mc264Hooks.patchClass when shared.
                    if (Mc264Hooks.isTargetClass(internal, false)) {
                        byte[] core = Mc264Hooks.patchClass(internal, raw, false, resolver);
                        check(core != null && core.length > 0, "Mc264Hooks patched shared " + internal);
                        byte[] both = Mc264RenderAccelHooks.patchClass(internal, core, false, resolver);
                        check(both != null && both.length > 0, "chained patch " + internal);
                        List<VerifyError> bothErrs = ClassFileHooker.verify(both, resolver);
                        if (hasFullCp) {
                            check(bothErrs.isEmpty(), "chained ClassFile.verify errors in " + internal + ": " + bothErrs);
                        } else {
                            Set<String> baseline = new HashSet<>();
                            for (VerifyError e : ClassFileHooker.verify(core, resolver)) {
                                baseline.add(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*"));
                            }
                            List<VerifyError> newErrs = bothErrs.stream()
                                .filter(e -> !baseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
                                .toList();
                            check(newErrs.isEmpty(), "chained ClassFile.verify introduced errors in " + internal + ": " + newErrs);
                        }
                        chained++;
                    }
                    verified++;
                }
                check(chained >= 1, "expected at least 1 shared class chained with Mc264Hooks (GameRenderer)");
            } finally {
                for (JarFile jf : jars) {
                    try {
                        jf.close();
                    } catch (IOException ignored) {
                        // Best-effort close.
                    }
                }
            }
        }
        System.out.println("[Mc264RenderAccelHooksTest] PASS (" + checks
            + " checks, real264ClassesVerified=" + verified + ", chained=" + chained + ")");
    }
}
