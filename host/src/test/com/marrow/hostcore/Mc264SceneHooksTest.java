package com.marrow.hostcore;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Verifies {@link Mc264SceneHooks} target-set invariants, chaining after {@link Mc264Hooks},
 * {@code LevelExtractor} method-scope boundaries, {@code ClassFile.verify} against a real
 * Minecraft {@code 26.4.1} {@code client.jar} (when supplied via {@code MARROW_MC264_JAR} or
 * {@code host/build/mc-cache/26.4.1/client.jar}), and exact {@code public static} bridge exports.
 */
public final class Mc264SceneHooksTest {
    private static int checks;

    private Mc264SceneHooksTest() {}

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
        String prop = System.getProperty("marrow.mc264.jar");
        if (prop != null && !prop.isBlank()) {
            Path p = Path.of(prop.trim());
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        Path cached = Path.of("host", "build", "mc-cache", "26.4.1", "client.jar");
        return Files.isRegularFile(cached) ? cached : null;
    }

    private static Map<String, Set<String>> loadBridgeExports() throws Exception {
        Map<String, Set<String>> out = new HashMap<>();
        String[] bridges = {
            Mc264SceneHooks.BRIDGE_ENTITY_CULL,
            Mc264SceneHooks.BRIDGE_ANIM_SPRITE,
            Mc264SceneHooks.BRIDGE_HUD_CACHE
        };
        for (String internal : bridges) {
            Path cls = Path.of("host", "build", "core-classes-agent").resolve(internal + ".class");
            if (!Files.isRegularFile(cls)) {
                continue;
            }
            ClassModel cm = ClassFile.of().parse(Files.readAllBytes(cls));
            Set<String> sigs = new HashSet<>();
            for (MethodModel mm : cm.methods()) {
                if (mm.flags().has(AccessFlag.PUBLIC) && mm.flags().has(AccessFlag.STATIC)) {
                    sigs.add(mm.methodName().stringValue() + mm.methodType().stringValue());
                }
            }
            out.put(internal, sigs);
        }
        return out;
    }

    private static void verifyNoNewErrors(
        String label,
        byte[] raw,
        byte[] patched,
        ClassHierarchyResolver resolver
    ) {
        Set<String> baseline = new HashSet<>();
        for (VerifyError e : ClassFileHooker.verify(raw, resolver)) {
            baseline.add(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*"));
        }
        List<VerifyError> newErrs = ClassFileHooker.verify(patched, resolver).stream()
            .filter(e -> !baseline.contains(String.valueOf(e.getMessage()).replaceAll(" @\\d+", " @*")))
            .toList();
        check(newErrs.isEmpty(), "ClassFile.verify introduced errors in " + label + ": " + newErrs);
    }

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors();

        Set<String> clientTargets = Mc264SceneHooks.targetClasses(false);
        Set<String> serverTargets = Mc264SceneHooks.targetClasses(true);
        check(!clientTargets.isEmpty(), "client target set non-empty");
        check(serverTargets.isEmpty(), "dedicated server target set is empty");
        check(!Mc264SceneHooks.isTargetClass(Mc264SceneHooks.CLS_LEVEL_EXTRACTOR, true), "server skips LevelExtractor");
        check(Mc264SceneHooks.isTargetClass(Mc264SceneHooks.CLS_LEVEL_EXTRACTOR, false), "client targets LevelExtractor");
        check(!Mc264SceneHooks.isTargetClass(null, false), "null class name rejected");
        check(Mc264SceneHooks.patchClass(null, new byte[0], false, null) == null, "null name returns null");
        check(Mc264SceneHooks.patchClass("java/lang/Object", new byte[0], false, null) == null, "untargeted returns null");
        check(Mc264SceneHooks.patchClass(Mc264SceneHooks.CLS_HUD, new byte[0], true, null) == null, "server returns null");

        // Disjoint from forbidden renderer/mesher targets owned by other builders.
        check(!clientTargets.contains("net/minecraft/client/renderer/GameRenderer"), "does not target GameRenderer");
        check(!clientTargets.contains("net/minecraft/client/renderer/LevelRenderer"), "does not target LevelRenderer");
        check(!clientTargets.contains("com/mojang/blaze3d/vertex/SectionBufferBuilder"), "does not target SectionBufferBuilder");
        check(!clientTargets.contains("net/minecraft/client/renderer/chunk/SectionCompiler"), "does not target SectionCompiler");

        // Ensure Mc264SceneHooks itself never references net.minecraft.* as a class constant (safe pre-transform init).
        Path hooksCls = Path.of("host", "build", "core-classes-agent", "com", "marrow", "hostcore", "Mc264SceneHooks.class");
        if (Files.isRegularFile(hooksCls)) {
            ClassModel hm = ClassFile.of().parse(Files.readAllBytes(hooksCls));
            for (var entry : hm.constantPool()) {
                if (entry instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                    String name = ce.asInternalName();
                    check(!name.startsWith("net/minecraft/") && !name.startsWith("com/mojang/"),
                        "Mc264SceneHooks must not link MC class: " + name);
                }
            }
        }

        Map<String, Set<String>> bridgeExports = loadBridgeExports();
        Path jarPath = findMc264Jar();
        int verified = 0;
        int bridgeCallsChecked = 0;
        if (jarPath != null) {
            Set<String> allowedLeMethods = Set.of(
                "applyFrustum",
                "extractVisibleEntities",
                "isEntityVisible",
                "extractVisibleBlockEntities"
            );
            try (JarFile jar = new JarFile(jarPath.toFile())) {
                ClassHierarchyResolver resolver = ClassFileHooker.offlineResolver(ClassFileHooker.resolverForJar(jar));
                for (String internal : clientTargets) {
                    JarEntry entry = jar.getJarEntry(internal + ".class");
                    check(entry != null, "26.4.1 JAR contains " + internal);
                    byte[] raw;
                    try (InputStream in = jar.getInputStream(entry)) {
                        raw = in.readAllBytes();
                    }
                    byte[] patched = Mc264SceneHooks.patchClass(internal, raw, false, resolver);
                    check(patched != null && patched.length > 0, "patched " + internal);
                    verifyNoNewErrors(internal, raw, patched, resolver);

                    // Also verify chaining after Mc264Hooks (e.g. ClientLevel).
                    if (Mc264Hooks.isTargetClass(internal, false)) {
                        byte[] p1 = Mc264Hooks.patchClass(internal, raw, false, resolver);
                        check(p1 != null && p1.length > 0, "Mc264Hooks patched " + internal);
                        byte[] p2 = Mc264SceneHooks.patchClass(internal, p1, false, resolver);
                        check(p2 != null && p2.length > 0, "chained Mc264SceneHooks patched " + internal);
                        verifyNoNewErrors(internal + " (chained)", raw, p2, resolver);
                    }

                    // Inspect every emitted com/marrow/mc264/* invocation and LevelExtractor method scope.
                    ClassModel pm = ClassFile.of().parse(patched);
                    int classBridgeCalls = 0;
                    for (MethodModel mm : pm.methods()) {
                        if (mm.code().isEmpty()) {
                            continue;
                        }
                        String mName = mm.methodName().stringValue();
                        for (CodeElement el : mm.code().get()) {
                            if (el instanceof InvokeInstruction ii) {
                                String owner = ii.owner().asInternalName();
                                if (owner.startsWith("com/marrow/mc264/")) {
                                    classBridgeCalls++;
                                    if (Mc264SceneHooks.CLS_LEVEL_EXTRACTOR.equals(internal)) {
                                        check(allowedLeMethods.contains(mName),
                                            "LevelExtractor hook restricted to allowed methods, saw " + mName);
                                    }
                                    Set<String> exports = bridgeExports.get(owner);
                                    if (exports != null) {
                                        String sig = ii.name().stringValue() + ii.type().stringValue();
                                        check(exports.contains(sig), owner + " exports public static " + sig);
                                        bridgeCallsChecked++;
                                    }
                                }
                            }
                        }
                    }
                    check(classBridgeCalls > 0, internal + " contains injected bridge call(s)");
                    verified++;
                }
            }
        }

        // Also check bridge classes export statsSummary(), resetStats(), and default-false enabled flag.
        if (!bridgeExports.isEmpty()) {
            for (String b : List.of(
                Mc264SceneHooks.BRIDGE_ENTITY_CULL,
                Mc264SceneHooks.BRIDGE_ANIM_SPRITE,
                Mc264SceneHooks.BRIDGE_HUD_CACHE
            )) {
                Set<String> exports = bridgeExports.get(b);
                check(exports != null && exports.contains("statsSummary()Ljava/lang/String;"),
                    b + " exports statsSummary()");
                check(exports != null && exports.contains("resetStats()V"),
                    b + " exports resetStats()");
            }
            check(bridgeExports.get(Mc264SceneHooks.BRIDGE_ANIM_SPRITE)
                    .contains("updateVisibleTerrainSprites([Ljava/lang/Object;J)V"),
                "AnimatedSpriteAccel exports updateVisibleTerrainSprites");
            check(bridgeExports.get(Mc264SceneHooks.BRIDGE_ANIM_SPRITE)
                    .contains("markSpriteVisible(Lnet/minecraft/client/renderer/texture/SpriteContents;)V"),
                "AnimatedSpriteAccel exports markSpriteVisible");
        }

        System.out.println("[Mc264SceneHooksTest] PASS (" + checks + " checks, real264ClassesVerified="
            + verified + ", bridgeCallsChecked=" + bridgeCallsChecked + ")");
    }
}