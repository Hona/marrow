package com.marrow.hostcore;

import java.io.File;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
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

/**
 * Verifies {@link Mc264TerrainHooks} target-set invariants, disjoint method ownership on shared
 * Minecraft classes, callback-signature parity with {@code com.marrow.mc264}, and (when a real
 * Minecraft {@code 26.4.1} {@code client.jar} is available via {@code MARROW_MC264_JAR} or
 * {@code host/build/mc-cache/26.4.1/client.jar}) runs JDK 25 {@link ClassFile#verify} on every
 * hooked class, both standalone and chained after {@link Mc264Hooks#patchClass}.
 */
public final class Mc264TerrainHooksTest {
    private static int checks;

    private Mc264TerrainHooksTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void testTargetSetInvariants() {
        check(Mc264TerrainHooks.targetClasses(true).isEmpty(), "dedicated server targets empty");
        Set<String> client = Mc264TerrainHooks.targetClasses(false);
        check(client.size() == 18, "expected 18 client targets, got " + client.size());
        for (String cls : client) {
            check(Mc264TerrainHooks.isTargetClass(cls, false), "isTargetClass client: " + cls);
            check(!Mc264TerrainHooks.isTargetClass(cls, true), "isTargetClass server false: " + cls);
            check(Mc264TerrainHooks.patchClass(cls, null, false, null) == null, "null bytes -> null: " + cls);
            check(Mc264TerrainHooks.patchClass(cls, new byte[4], true, null) == null, "server -> null: " + cls);
        }
        check(!Mc264TerrainHooks.isTargetClass(null, false), "null name -> false");
        check(!Mc264TerrainHooks.isTargetClass("net/minecraft/client/Minecraft", false), "Minecraft not targeted");
        check(!Mc264TerrainHooks.isTargetClass("net/minecraft/client/renderer/GameRenderer", false),
            "GameRenderer not targeted");
        check(Mc264TerrainHooks.patchClass("java/lang/String", new byte[4], false, null) == null,
            "untargeted -> null");
    }

    private static void testSourceHygiene() throws Exception {
        Path[] files = {
            Path.of("host", "src", "main", "java", "com", "marrow", "hostcore", "Mc264TerrainHooks.java"),
            Path.of("host", "src", "mc264", "java", "com", "marrow", "mc264", "RenderpearlTerrainAccel.java"),
            Path.of("host", "src", "mc264", "java", "com", "marrow", "mc264", "TerrainMaterialClassifier.java"),
            Path.of("host", "src", "mc264", "java", "com", "marrow", "mc264", "TerrainStrandSubdivider.java"),
            Path.of("host", "src", "mc264", "java", "com", "marrow", "mc264", "TerrainShaderAccel.java"),
            Path.of("host", "src", "mc264", "java", "com", "marrow", "mc264", "TerrainShaderHooks.java"),
            Path.of("host", "src", "mc264", "java", "com", "marrow", "mc264", "TerrainSwOccluder.java")
        };
        for (Path p : files) {
            if (!Files.isRegularFile(p)) {
                continue;
            }
            String src = Files.readString(p, StandardCharsets.UTF_8);
            check(!src.contains("org.lwjgl.vulkan"), p.getFileName() + " must not import org.lwjgl.vulkan");
            check(!src.contains("\u2014"), p.getFileName() + " must not contain em dash");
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

    private static Map<String, Set<String>> loadCompiledAccelMethods() throws Exception {
        Map<String, Set<String>> out = new HashMap<>();
        ClassLoader cl = Mc264TerrainHooksTest.class.getClassLoader();
        for (String internal : new String[] { Mc264TerrainHooks.ACCEL, Mc264TerrainHooks.SHADER_ACCEL, Mc264TerrainHooks.SHADER_HOOKS }) {
            try (InputStream in = cl.getResourceAsStream(internal + ".class")) {
                if (in == null) {
                    continue;
                }
                ClassModel cm = ClassFile.of().parse(in.readAllBytes());
                Set<String> sigs = new HashSet<>();
                for (MethodModel mm : cm.methods()) {
                    int flags = mm.flags().flagsMask();
                    if ((flags & ClassFile.ACC_PUBLIC) != 0 && (flags & ClassFile.ACC_STATIC) != 0) {
                        sigs.add(mm.methodName().stringValue() + mm.methodType().stringValue());
                    }
                }
                out.put(internal, sigs);
            }
        }
        return out;
    }

    private static boolean hasInterface(ClassModel cm, String internal) {
        for (ClassEntry ce : cm.interfaces()) {
            if (internal.equals(ce.asInternalName())) {
                return true;
            }
        }
        return false;
    }

    private static void verifyNoForbiddenMethodCalls(
        ClassModel cm, Set<String> forbiddenMethods, String clsName
    ) {
        for (MethodModel mm : cm.methods()) {
            String mName = mm.methodName().stringValue();
            if (!forbiddenMethods.contains(mName) || mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement el : mm.code().orElseThrow()) {
                if (el instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    check(!Mc264TerrainHooks.ACCEL.equals(owner) && !Mc264TerrainHooks.SHADER_ACCEL.equals(owner),
                        clsName + "." + mName + " must not be hooked by Mc264TerrainHooks");
                }
            }
        }
    }

    private static void verifyRealClientJar(Path jarPath) throws Exception {
        List<JarFile> extraJars = new ArrayList<>();
        try (JarFile clientJar = new JarFile(jarPath.toFile())) {
            ClassHierarchyResolver resolver = ClassFileHooker.resolverForJar(clientJar)
                .orElse(ClassFileHooker.resolverFor(Mc264TerrainHooksTest.class.getClassLoader()));
            String cpEnv = System.getenv("MARROW_MC264_CP");
            if (cpEnv != null && !cpEnv.isBlank()) {
                for (String entry : cpEnv.split(File.pathSeparator)) {
                    String trimmed = entry.trim();
                    if (trimmed.endsWith(".jar")) {
                        Path ep = Path.of(trimmed);
                        if (Files.isRegularFile(ep) && !ep.toAbsolutePath().equals(jarPath.toAbsolutePath())) {
                            JarFile jf = new JarFile(ep.toFile());
                            extraJars.add(jf);
                            resolver = resolver.orElse(ClassFileHooker.resolverForJar(jf));
                        }
                    }
                }
            }
            resolver = ClassFileHooker.offlineResolver(resolver);

            Map<String, Set<String>> accelMethods = loadCompiledAccelMethods();
            ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
            Set<String> targets = Mc264TerrainHooks.targetClasses(false);
            int verified = 0;
            int invokedCallbacks = 0;

            for (String internal : targets) {
                JarEntry entry = clientJar.getJarEntry(internal + ".class");
                check(entry != null, "client.jar contains " + internal);
                byte[] raw;
                try (InputStream in = clientJar.getInputStream(entry)) {
                    raw = in.readAllBytes();
                }

                // 1. Standalone patch + verify.
                byte[] patched = Mc264TerrainHooks.patchClass(internal, raw, false, resolver);
                check(patched != null && patched.length > 0, "patched non-null: " + internal);
                List<VerifyError> errs = cf.verify(patched);
                check(errs.isEmpty(), "ClassFile.verify standalone " + internal + ": " + errs);

                // 2. Full 4-way chain (Mc264Hooks -> Mc264RenderAccelHooks -> Mc264TerrainHooks -> Mc264SceneHooks).
                byte[] cur = raw;
                if (Mc264Hooks.isTargetClass(internal, false)) {
                    byte[] p = Mc264Hooks.patchClass(internal, cur, false, resolver);
                    if (p != null) cur = p;
                }
                if (Mc264RenderAccelHooks.isTargetClass(internal, false)) {
                    byte[] p = Mc264RenderAccelHooks.patchClass(internal, cur, false, resolver);
                    if (p != null) cur = p;
                }
                byte[] chained = Mc264TerrainHooks.patchClass(internal, cur, false, resolver);
                check(chained != null && chained.length > 0, "chained non-null: " + internal);
                if (Mc264SceneHooks.isTargetClass(internal, false)) {
                    byte[] p = Mc264SceneHooks.patchClass(internal, chained, false, resolver);
                    if (p != null) chained = p;
                }
                List<VerifyError> chainErrs = cf.verify(chained);
                check(chainErrs.isEmpty(), "ClassFile.verify 4-way chained " + internal + ": " + chainErrs);

                // 3. Verify every injected invokestatic matches a real public static method when compiled.
                ClassModel pm = cf.parse(chained);
                for (MethodModel mm : pm.methods()) {
                    if (mm.code().isEmpty()) {
                        continue;
                    }
                    for (CodeElement el : mm.code().orElseThrow()) {
                        if (el instanceof InvokeInstruction inv) {
                            String owner = inv.owner().asInternalName();
                            Set<String> sigs = accelMethods.get(owner);
                            if (sigs != null) {
                                String sig = inv.name().stringValue() + inv.type().stringValue();
                                check(sigs.contains(sig),
                                    "missing public static callback " + owner + "." + sig + " from " + internal);
                                invokedCallbacks++;
                            }
                        }
                    }
                }

                // 4. Verify injected interfaces & disjoint method ownership.
                if (Mc264TerrainHooks.CLS_COMPILED_MESH.equals(internal)
                    || Mc264TerrainHooks.CLS_DISPATCHER.equals(internal)
                    || Mc264TerrainHooks.CLS_SECTION_BUILDER.equals(internal)
                    || Mc264TerrainHooks.CLS_LIGHT_CACHE.equals(internal)) {
                    check(hasInterface(pm, "com/marrow/hostcore/Mc264TerrainHooks$MetaHolder"),
                        internal + " implements MetaHolder");
                }
                if (Mc264TerrainHooks.CLS_SECTION_BUILDER.equals(internal)) {
                    boolean sawStamp = false;
                    boolean sawRigid = false;
                    boolean sawSubdiv = false;
                    boolean sawAux = false;
                    for (MethodModel mm : pm.methods()) {
                        if (mm.code().isEmpty()) continue;
                        for (CodeElement el : mm.code().orElseThrow()) {
                            if (el instanceof InvokeInstruction inv) {
                                String owner = inv.owner().asInternalName();
                                String nm = inv.name().stringValue();
                                if (Mc264Hooks.TERRAIN_MATERIAL.equals(owner)) {
                                    if ("stampFace".equals(nm)) sawStamp = true;
                                    if ("beginRigid".equals(nm)) sawRigid = true;
                                } else if (Mc264Hooks.TERRAIN_SUBDIV.equals(owner)) {
                                    if ("tryAddSubdivided".equals(nm)) sawSubdiv = true;
                                    if ("stampAux".equals(nm)) sawAux = true;
                                }
                            }
                        }
                    }
                    check(sawStamp && sawRigid && sawSubdiv && sawAux,
                        "4-way chained SectionBufferBuilder preserves TerrainMaterialClassifier and TerrainStrandSubdivider hooks");
                }
                if (Mc264TerrainHooks.CLS_SHADER_MANAGER.equals(internal)) {
                    boolean sawBegin = false;
                    boolean sawEofGuard = false;
                    for (MethodModel mm : pm.methods()) {
                        if (mm.code().isEmpty()) continue;
                        boolean isValidMethod = "isPostEffectValid".equals(mm.methodName().stringValue())
                            && "(Lnet/minecraft/resources/Identifier;Ljava/util/Set;)Z"
                                .equals(mm.methodType().stringValue());
                        for (CodeElement el : mm.code().orElseThrow()) {
                            if (el instanceof InvokeInstruction inv
                                && Mc264TerrainHooks.SHADER_HOOKS.equals(inv.owner().asInternalName())
                                && "beginReload".equals(inv.name().stringValue())) {
                                sawBegin = true;
                            } else if (isValidMethod
                                && el instanceof FieldInstruction fi
                                && fi.opcode() == Opcode.GETSTATIC
                                && Mc264Hooks.CLS_GAME_RENDERER.equals(fi.owner().asInternalName())
                                && "END_OF_FRAME_POST_EFFECT".equals(fi.name().stringValue())) {
                                sawEofGuard = true;
                            }
                        }
                    }
                    check(sawBegin, "ShaderManager calls TerrainShaderHooks.beginReload");
                    check(sawEofGuard,
                        "4-way chained ShaderManager preserves Mc264Hooks END_OF_FRAME_POST_EFFECT guard");
                }
                if (Mc264TerrainHooks.CLS_PIPELINE_BUILDER.equals(internal)) {
                    boolean sawExtend = false;
                    int retryCount = 0;
                    for (MethodModel mm : pm.methods()) {
                        if (mm.code().isEmpty()) continue;
                        for (CodeElement el : mm.code().orElseThrow()) {
                            if (el instanceof InvokeInstruction inv
                                && Mc264TerrainHooks.SHADER_HOOKS.equals(inv.owner().asInternalName())) {
                                String nm = inv.name().stringValue();
                                if ("extendBindGroupLayouts".equals(nm)) sawExtend = true;
                                if ("retryIfFailed".equals(nm)) retryCount++;
                            }
                        }
                    }
                    check(sawExtend && retryCount >= 2,
                        "PipelineBuilder calls extendBindGroupLayouts and retryIfFailed (retries=" + retryCount + ")");
                }
                if (Mc264TerrainHooks.CLS_CHUNK_SECTIONS_TO_RENDER.equals(internal)) {
                    boolean sawBind = false;
                    for (MethodModel mm : pm.methods()) {
                        if (mm.code().isEmpty()) continue;
                        for (CodeElement el : mm.code().orElseThrow()) {
                            if (el instanceof InvokeInstruction inv
                                && Mc264TerrainHooks.SHADER_HOOKS.equals(inv.owner().asInternalName())
                                && "bindForVanillaPass".equals(inv.name().stringValue())) {
                                sawBind = true;
                            }
                        }
                    }
                    check(sawBind, "ChunkSectionsToRender calls TerrainShaderHooks.bindForVanillaPass");
                }
                if (Mc264TerrainHooks.CLS_UBER_BUFFER.equals(internal)) {
                    check(hasInterface(pm, "com/marrow/hostcore/Mc264TerrainHooks$UberTagHolder"),
                        internal + " implements UberTagHolder");
                }
                if (Mc264TerrainHooks.CLS_LEVEL_RENDERER.equals(internal)) {
                    verifyNoForbiddenMethodCalls(
                        pm,
                        Set.of("addMainPass", "addCloudsPass", "addSkyPass", "blitSky"),
                        internal
                    );
                }
                if (Mc264TerrainHooks.CLS_LEVEL_EXTRACTOR.equals(internal)) {
                    verifyNoForbiddenMethodCalls(
                        pm,
                        Set.of("applyFrustum", "isEntityVisible",
                            "extractVisibleBlockEntities", "extractVisibleEntities"),
                        internal
                    );
                }
                verified++;
            }

            if (!accelMethods.isEmpty()) {
                check(invokedCallbacks >= 20, "expected >= 20 verified callback sites, got " + invokedCallbacks);
            }
            System.out.println("[Mc264TerrainHooksTest] verified " + verified + " real 26.4.1 classes ("
                + invokedCallbacks + " callback sites checked)");
        } finally {
            for (JarFile jf : extraJars) {
                jf.close();
            }
        }
    }

    /** Test suite entrypoint invoked by {@code build-core.ps1} and {@code build-core.sh}. */
    public static void main(String[] args) throws Exception {
        testTargetSetInvariants();
        testSourceHygiene();
        Path jar = findMc264Jar();
        if (jar != null) {
            verifyRealClientJar(jar);
        } else {
            System.out.println("[Mc264TerrainHooksTest] MARROW_MC264_JAR not set; skipping real 26.4.1 verify");
        }
        System.out.println("[Mc264TerrainHooksTest] OK (" + checks + " checks)");
    }
}
