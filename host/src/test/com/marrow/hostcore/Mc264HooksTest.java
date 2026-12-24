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
        check(serverTargets.size() == 7, "expected 7 dedicated-server target classes, got " + serverTargets.size());
        check(clientTargets.size() == 13, "expected 13 client target classes, got " + clientTargets.size());
        check(clientTargets.containsAll(serverTargets), "client targets include all server targets");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER_LIST, true), "server targets PlayerList");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MINECRAFT, true), "dedicated server skips Minecraft client");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_MINECRAFT, false), "client targets Minecraft");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_REGISTRY_BUILDER, true), "server targets BuiltinRegistryBuilder");
        check(Mc264Hooks.patchClass("java/lang/Object", new byte[0], false, null) == null, "untargeted returns null");
        check(HostCoreAgent.parseMcVersion("26.4.1") == HostAbi.MC_26_4_1, "parseMcVersion(26.4.1) == MC_26_4_1");
        check(HostAbi.MC_26_4_1 == 260401, "MC_26_4_1 == 260401");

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
