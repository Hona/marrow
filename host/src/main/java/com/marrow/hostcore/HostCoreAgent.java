package com.marrow.hostcore;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarFile;

/**
 * Unified pure Java 8 {@code -javaagent} entrypoint for Marrow across Minecraft
 * 1.7.10, 1.21.1, and 26.1.2 (Java 8..21 JNI and Java 22+ FFM via multi-release JAR).
 *
 * <p>Kept strictly free of static references to {@code com.marrow.bridge.*} so
 * {@link #premain(String, Instrumentation)} appends {@code marrow-bridge-core.jar}
 * to the bootstrap classloader search path before any bridge class links.
 */
public final class HostCoreAgent {
    /** File name of the bootstrap bridge JAR paired with {@code marrow-agent-core.jar}. */
    public static final String BRIDGE_JAR_NAME = "marrow-bridge-core.jar";

    private static final String EMBEDDED_BRIDGE_RESOURCE = "/META-INF/" + BRIDGE_JAR_NAME;
    private static final String BRIDGE_CLASS_NAME = "com.marrow.bridge.MarrowBridge";
    private static final String BOOT_CLASS_NAME = "com.marrow.hostcore.HostCoreAgent$Boot";
    private static final byte[] EMPTY_BYTES = new byte[0];

    /** Internal JVM name of LWJGL 3's GLFW entry-point class. */
    public static final String GLFW_INTERNAL_NAME = "org/lwjgl/glfw/GLFW";

    private static final String BRIDGE_INTERNAL_NAME = "com/marrow/bridge/MarrowBridge";
    private static final String MOJANG_KEY_MAPPING = "net/minecraft/client/KeyMapping";
    private static final String MCP_KEY_BINDING_17 = "net/minecraft/client/settings/KeyBinding";

    private static final int GLFW_FOCUSED = 0x00020001;
    private static final int GLFW_VISIBLE = 0x00020004;
    private static final int GLFW_AUTO_ICONIFY = 0x00020006;
    private static final int GLFW_FOCUS_ON_SHOW = 0x0002000C;
    private static final int GLFW_CURSOR_DISABLED = 0x00034003;
    private static final List<ClassFilePatcherV2.MethodHook> HEADLESS_GLFW_HOOKS = buildHeadlessGlfwHooks();
    private static final AtomicLong PREMAIN_NS = new AtomicLong();

    /** Returns the monotonic {@code System.nanoTime()} captured at agent {@code premain}, or {@code 0L} if unset. */
    static long premainNanoTime() {
        return PREMAIN_NS.get();
    }

    private static final String[] EXCLUDED_PREFIXES = {
        "java/",
        "javax/",
        "sun/",
        "jdk/",
        "com/sun/",
        "com/marrow/"
    };

    private static List<ClassFilePatcherV2.MethodHook> buildHeadlessGlfwHooks() {
        List<ClassFilePatcherV2.MethodHook> hooks = new ArrayList<ClassFilePatcherV2.MethodHook>(13);
        int[] falseHints = { GLFW_VISIBLE, GLFW_FOCUSED, GLFW_FOCUS_ON_SHOW, GLFW_AUTO_ICONIFY };
        String[] createDescs = {
            "(IILjava/lang/CharSequence;JJ)J",
            "(IILjava/nio/ByteBuffer;JJ)J"
        };
        ClassFilePatcherV2.Arg zero = ClassFilePatcherV2.Arg.intConst(0);
        for (int d = 0; d < createDescs.length; d++) {
            String desc = createDescs[d];
            for (int i = 0; i < falseHints.length; i++) {
                hooks.add(ClassFilePatcherV2.MethodHook.head(
                    "glfwCreateWindow",
                    desc,
                    GLFW_INTERNAL_NAME,
                    "glfwWindowHint",
                    "(II)V",
                    ClassFilePatcherV2.Arg.intConst(falseHints[i]),
                    zero
                ));
            }
        }
        // Call java.base helpers so HEAD_VETO works inside named JPMS modules without redefineModule.
        ClassFilePatcherV2.Arg one = ClassFilePatcherV2.Arg.intConst(1);
        String[] vetoVoidMethods = {
            "glfwShowWindow",
            "glfwFocusWindow",
            "glfwRequestWindowAttention",
            "glfwRestoreWindow"
        };
        for (int i = 0; i < vetoVoidMethods.length; i++) {
            hooks.add(ClassFilePatcherV2.MethodHook.headVeto(
                vetoVoidMethods[i],
                "(J)V",
                "java/lang/Boolean",
                "logicalAnd",
                "(ZZ)Z",
                one,
                one
            ));
        }
        // Veto glfwSetInputMode(window, mode, GLFW_CURSOR_DISABLED) when value matches (compare == 0).
        hooks.add(ClassFilePatcherV2.MethodHook.headVeto(
            "glfwSetInputMode",
            "(JII)V",
            "java/lang/Integer",
            "compare",
            "(II)I",
            false,
            true,
            ClassFilePatcherV2.Arg.ILOAD_3,
            ClassFilePatcherV2.Arg.intConst(GLFW_CURSOR_DISABLED)
        ));
        return Collections.unmodifiableList(hooks);
    }

    /**
     * Patches {@code org/lwjgl/glfw/GLFW} bytecode so headless runs always force hidden,
     * unfocused window hints before {@code glfwCreateWindow}, veto window show/focus/restore/attention
     * calls, and suppress {@code GLFW_CURSOR_DISABLED} grabs.
     *
     * @return patched classfile bytes, or {@code null} when no target method matched or input is {@code null}
     */
    public static byte[] patchHeadlessGlfw(byte[] classfileBuffer) {
        if (classfileBuffer == null) {
            return null;
        }
        return ClassFilePatcherV2.patch(classfileBuffer, HEADLESS_GLFW_HOOKS);
    }

    /** Lightweight {@link ClassFileTransformer} applying {@link #patchHeadlessGlfw(byte[])} to {@code org/lwjgl/glfw/GLFW}. */
    public static final class HeadlessGlfwTransformer implements ClassFileTransformer {
        private final HostDiagRing diag;

        /** Creates a headless GLFW transformer that records errors to {@code diag} when non-null. */
        public HeadlessGlfwTransformer(HostDiagRing diag) {
            this.diag = diag;
        }

        @Override
        public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer
        ) {
            if (!GLFW_INTERNAL_NAME.equals(className) || classfileBuffer == null) {
                return null;
            }
            try {
                return patchHeadlessGlfw(classfileBuffer);
            } catch (Throwable t) {
                if (diag != null) {
                    diag.error("TRANSFORM_ERROR", "Failed transforming " + className + ": " + t);
                }
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return null;
            }
        }
    }

    private static String resolveKeyMappingInternalName(int mcVersion, SymbolTable symbols) {
        if (symbols == null) {
            return null;
        }
        String canonical;
        if (mcVersion == HostAbi.MC_1_7_10) {
            canonical = MCP_KEY_BINDING_17;
        } else if (mcVersion == HostAbi.MC_1_21_1 || mcVersion >= HostAbi.MC_26_1_2) {
            canonical = MOJANG_KEY_MAPPING;
        } else {
            return null;
        }
        String mapped = symbols.findClass(canonical);
        return (mapped != null && !mapped.isEmpty()) ? mapped : null;
    }

    private static List<ClassFilePatcherV2.MethodHook> buildKeyMappingHooks(
        int mcVersion, SymbolTable symbols, String mappedClass
    ) {
        if (symbols == null || mappedClass == null || mappedClass.isEmpty()) {
            return Collections.emptyList();
        }
        List<ClassFilePatcherV2.MethodHook> hooks = new ArrayList<ClassFilePatcherV2.MethodHook>(2);
        if (mcVersion == HostAbi.MC_1_7_10) {
            SymbolTable.Entry reset = symbols.findMethod(MCP_KEY_BINDING_17, "resetKeyBindingArrayAndHash", "()V");
            if (reset != null && !reset.name().isEmpty()) {
                hooks.add(ClassFilePatcherV2.MethodHook.tail(
                    reset.name(), "()V", BRIDGE_INTERNAL_NAME, "onKeybindResetMapping", "()V"
                ));
            }
        } else if (mcVersion == HostAbi.MC_1_21_1 || mcVersion >= HostAbi.MC_26_1_2) {
            SymbolTable.Entry reset = symbols.findMethod(MOJANG_KEY_MAPPING, "resetMapping", "()V");
            if (reset != null && !reset.name().isEmpty()) {
                hooks.add(ClassFilePatcherV2.MethodHook.tail(
                    reset.name(), "()V", BRIDGE_INTERNAL_NAME, "onKeybindResetMapping", "()V"
                ));
            }
            SymbolTable.Entry same = symbols.findMethod(
                MOJANG_KEY_MAPPING, "same", "(L" + MOJANG_KEY_MAPPING + ";)Z"
            );
            if (same != null && !same.name().isEmpty()) {
                String runtimeDesc = (same.desc() != null && !same.desc().isEmpty())
                    ? same.desc()
                    : ("(L" + mappedClass + ";)Z");
                hooks.add(ClassFilePatcherV2.MethodHook.headVeto(
                    same.name(),
                    runtimeDesc,
                    BRIDGE_INTERNAL_NAME,
                    "shouldSuppressKeybindConflict",
                    "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                    ClassFilePatcherV2.Arg.ALOAD_0,
                    ClassFilePatcherV2.Arg.ALOAD_1
                ));
            }
        }
        return hooks.isEmpty() ? Collections.<ClassFilePatcherV2.MethodHook>emptyList() : Collections.unmodifiableList(hooks);
    }

    /**
     * Patches Minecraft's {@code KeyMapping} ({@code 1.21.1} / {@code 26.1.2}) or
     * {@code KeyBinding} ({@code 1.7.10}) classfile bytes so {@code resetMapping()} /
     * {@code resetKeyBindingArrayAndHash()} restores vanilla lookup entries at its tail and
     * {@code same(KeyMapping)} vetoes disjoint-context / mismatched-modifier Marrow comparisons.
     *
     * @return patched classfile bytes, or {@code null} when no target method matched or input is {@code null}
     */
    public static byte[] patchKeyMapping(byte[] classfileBuffer, int mcVersion, SymbolTable symbols) {
        if (classfileBuffer == null || symbols == null) {
            return null;
        }
        String mapped = resolveKeyMappingInternalName(mcVersion, symbols);
        if (mapped == null) {
            return null;
        }
        List<ClassFilePatcherV2.MethodHook> hooks = buildKeyMappingHooks(mcVersion, symbols, mapped);
        if (hooks.isEmpty()) {
            return null;
        }
        return ClassFilePatcherV2.patch(classfileBuffer, hooks);
    }

    private HostCoreAgent() {}

    /** Standard JVM {@code -javaagent} startup entrypoint. */
    public static void premain(String args, Instrumentation inst) {
        PREMAIN_NS.compareAndSet(0L, System.nanoTime());
        try {
            Objects.requireNonNull(inst, "instrumentation");
            Path gameDir = resolveGameDir(parseAgentArgs(args));
            Path agentJar = locateAgentJar();
            ensureBridgeOnBootstrap(inst, agentJar, gameDir);
            Class<?> bootCls = Class.forName(BOOT_CLASS_NAME);
            bootCls.getMethod("install", Instrumentation.class, String.class, Path.class, Path.class)
                .invoke(null, inst, args, agentJar, gameDir);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            System.err.println("[Marrow] HostCoreAgent.premain failed: " + cause);
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            throw new IllegalStateException("HostCoreAgent.premain failed", cause);
        } catch (Throwable t) {
            System.err.println("[Marrow] HostCoreAgent.premain failed: " + t);
            if (t instanceof Error) {
                throw (Error) t;
            }
            if (t instanceof RuntimeException) {
                throw (RuntimeException) t;
            }
            throw new IllegalStateException("HostCoreAgent.premain failed", t);
        }
    }

    /** Dynamic JVM attach entrypoint. */
    public static void agentmain(String args, Instrumentation inst) {
        premain(args, inst);
    }

    /** CLI entrypoint supporting {@code --self-test} to verify hostcore initialization and print JSON status. */
    public static void main(String[] args) {
        boolean selfTest = false;
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                if ("--self-test".equals(args[i])) {
                    selfTest = true;
                } else {
                    System.err.println("[Marrow] Unknown argument: " + args[i] + " (expected --self-test)");
                    System.exit(2);
                }
            }
        }
        if (!selfTest) {
            System.err.println("Usage: java -jar marrow-agent-core.jar --self-test");
            System.exit(2);
        }
        try {
            Class<?> bootCls = Class.forName(BOOT_CLASS_NAME);
            String json = (String) bootCls.getMethod("runSelfTest").invoke(null);
            System.out.println(json);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            System.err.println("[Marrow] self-test failed: " + cause);
            System.exit(1);
        } catch (Throwable t) {
            System.err.println("[Marrow] self-test failed: " + t);
            System.exit(1);
        }
    }

    private static void ensureBridgeOnBootstrap(Instrumentation inst, Path agentJar, Path gameDir) throws IOException {
        try {
            Class.forName(BRIDGE_CLASS_NAME, false, null);
            return;
        } catch (ClassNotFoundException notYetLoaded) {
            System.err.println("[Marrow] Appending " + BRIDGE_JAR_NAME + " to bootstrap classloader search");
        }
        Path bridgeJar = resolveBridgeJar(agentJar, gameDir);
        if (bridgeJar == null) {
            throw new IllegalStateException(
                BRIDGE_JAR_NAME + " not found beside agent JAR or at " + EMBEDDED_BRIDGE_RESOURCE
            );
        }
        // Per Instrumentation.appendToBootstrapClassLoaderSearch, leave JarFile open for the JVM.
        inst.appendToBootstrapClassLoaderSearch(new JarFile(bridgeJar.toFile()));
    }

    static Path locateAgentJar() {
        try {
            CodeSource cs = HostCoreAgent.class.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return null;
            }
            return Paths.get(cs.getLocation().toURI());
        } catch (Throwable t) {
            System.err.println("[Marrow] Could not resolve agent JAR location: " + t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return null;
        }
    }

    static Path resolveBridgeJar(Path agentJar, Path gameDir) throws IOException {
        if (agentJar != null && agentJar.getParent() != null) {
            Path sibling = agentJar.getParent().resolve(BRIDGE_JAR_NAME);
            if (Files.isRegularFile(sibling)) {
                return sibling;
            }
        }
        try (InputStream in = HostCoreAgent.class.getResourceAsStream(EMBEDDED_BRIDGE_RESOURCE)) {
            if (in == null) {
                return null;
            }
            Path dir = gameDir.resolve(".marrow");
            Files.createDirectories(dir);
            Path dst = dir.resolve(BRIDGE_JAR_NAME);
            Path tmp = Files.createTempFile(dir, ".bridge-", ".jar.tmp");
            boolean moved = false;
            try {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                try {
                    Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException atomicUnsupported) {
                    Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
                }
                moved = true;
                return dst;
            } finally {
                if (!moved) {
                    try {
                        Files.deleteIfExists(tmp);
                    } catch (IOException cleanupErr) {
                        System.err.println("[Marrow] Failed cleaning up temp bridge JAR: " + cleanupErr);
                    }
                }
            }
        }
    }

    static Path resolveSafePath(String raw, String optionName) {
        if (raw == null) {
            throw new IllegalArgumentException(optionName + " path must not be null");
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException(optionName + " path must not be empty");
        }
        if (trimmed.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(optionName + " path contains NUL character");
        }
        int start = 0;
        int len = trimmed.length();
        for (int i = 0; i <= len; i++) {
            if (i == len || trimmed.charAt(i) == '/' || trimmed.charAt(i) == '\\') {
                if (i - start == 2 && trimmed.charAt(start) == '.' && trimmed.charAt(start + 1) == '.') {
                    throw new IllegalArgumentException(optionName + " path must not contain '..' traversal: " + trimmed);
                }
                start = i + 1;
            }
        }
        try {
            Path parsed = Paths.get(trimmed);
            for (Path part : parsed) {
                if ("..".equals(part.toString())) {
                    throw new IllegalArgumentException(optionName + " path must not contain '..' traversal: " + trimmed);
                }
            }
            return parsed.toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("Invalid " + optionName + " path '" + trimmed + "': " + e.getMessage(), e);
        }
    }

    static String validateClotPaths(String clotProp) {
        if (clotProp == null || clotProp.trim().isEmpty()) {
            return clotProp;
        }
        String sep = File.pathSeparator;
        int len = clotProp.length();
        for (int i = 0, j; i <= len; i = j + sep.length()) {
            j = clotProp.indexOf(sep, i);
            if (j < 0) {
                j = len;
            }
            String seg = clotProp.substring(i, j).trim();
            if (!seg.isEmpty()) {
                resolveSafePath(seg, "marrow.clot");
            }
        }
        return clotProp;
    }

    private static Path resolveGameDir(Map<String, String> parsedArgs) {
        String raw = option("marrow.gamedir", parsedArgs, "gamedir");
        if (raw == null || raw.isEmpty()) {
            raw = System.getProperty("user.dir", ".");
            return Paths.get(raw).toAbsolutePath().normalize();
        }
        return resolveSafePath(raw, "marrow.gamedir");
    }

    static Map<String, String> parseAgentArgs(String args) {
        if (args == null || args.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new HashMap<String, String>();
        String[] parts = args.split(",");
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i].trim();
            if (part.isEmpty()) {
                continue;
            }
            int eq = part.indexOf('=');
            if (eq > 0 && eq < part.length() - 1) {
                out.put(part.substring(0, eq).trim().toLowerCase(Locale.ROOT), part.substring(eq + 1).trim());
            } else {
                out.put(part.toLowerCase(Locale.ROOT), "true");
            }
        }
        return out;
    }

    static String option(String propName, Map<String, String> parsedArgs, String argKey) {
        String prop = System.getProperty(propName);
        if (prop != null && !prop.trim().isEmpty()) {
            return prop.trim();
        }
        if (parsedArgs != null && argKey != null) {
            String v = parsedArgs.get(argKey);
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }

    static boolean boolOption(String propName, Map<String, String> parsedArgs, String argKey) {
        String raw = option(propName, parsedArgs, argKey);
        return "true".equalsIgnoreCase(raw) || "1".equals(raw);
    }

    /**
     * Parses a Minecraft version string ({@code "1.7.10"}, {@code "1.21.1"}, {@code "26.1.2"},
     * generic {@code major.minor.patch}, or packed integer code) into its packed {@code HostAbi.MC_*} integer.
     */
    public static int parseMcVersion(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return HostAbi.MC_26_1_2;
        }
        String s = raw.trim();
        if ("1.7.10".equals(s)) {
            return HostAbi.MC_1_7_10;
        }
        if ("1.21.1".equals(s)) {
            return HostAbi.MC_1_21_1;
        }
        if ("26.1.2".equals(s)) {
            return HostAbi.MC_26_1_2;
        }
        String[] dots = s.split("\\.");
        if (dots.length == 2 || dots.length == 3) {
            try {
                int major = Integer.parseInt(dots[0]);
                int minor = Integer.parseInt(dots[1]);
                int patch = dots.length == 3 ? Integer.parseInt(dots[2]) : 0;
                if (major >= 0 && major <= 200000 && minor >= 0 && minor < 100 && patch >= 0 && patch < 100) {
                    return major * 10000 + minor * 100 + patch;
                }
            } catch (NumberFormatException ignoredForFallback) {
                throw new IllegalArgumentException("Invalid Minecraft version string: " + raw, ignoredForFallback);
            }
        }
        try {
            int code = Integer.parseInt(s);
            if (code > 0) {
                return code;
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid Minecraft version string: " + raw, e);
        }
        throw new IllegalArgumentException("Invalid Minecraft version string: " + raw);
    }

    /** Formats a packed version code the way {@link #parseMcVersion} reads it ({@code 260102} is {@code "26.1.2"}). */
    static String formatMcVersion(int mcCode) {
        String majorMinor = (mcCode / 10000) + "." + (mcCode / 100 % 100);
        int patch = mcCode % 100;
        return patch == 0 ? majorMinor : majorMinor + "." + patch;
    }

    static String nativeLibraryFileName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return "marrow.dll";
        }
        if (os.contains("mac")) {
            return "libmarrow.dylib";
        }
        return "libmarrow.so";
    }

    static Path findNativeLibrary(String explicitProp, Path agentDir, Path gameDir) {
        if (explicitProp != null && !explicitProp.trim().isEmpty()) {
            Path p = resolveSafePath(explicitProp, "marrow.dll");
            if (!Files.isRegularFile(p)) {
                throw new IllegalStateException("Explicit -Dmarrow.dll not found: " + p);
            }
            return p;
        }
        String name = nativeLibraryFileName();
        Path[] candidates = {
            agentDir != null ? agentDir.resolve(name) : null,
            gameDir.resolve(".marrow").resolve(name),
            gameDir.resolve(name)
        };
        for (int i = 0; i < candidates.length; i++) {
            Path c = candidates[i];
            if (c != null && Files.isRegularFile(c)) {
                return c.toAbsolutePath();
            }
        }
        return null;
    }

    static boolean isExcludedClass(String internalName) {
        if (internalName == null || internalName.isEmpty()) {
            return true;
        }
        for (int i = 0; i < EXCLUDED_PREFIXES.length; i++) {
            if (internalName.startsWith(EXCLUDED_PREFIXES[i])) {
                return true;
            }
        }
        return false;
    }

    /**
     * Remaps all {@code Lowner/Name;} class references inside a JVM field or method descriptor
     * using {@code symbols}. Returns {@code desc} unchanged when no class reference changes.
     */
    public static String remapDescriptor(String mojangDesc, SymbolTable symbols) {
        if (mojangDesc == null || mojangDesc.isEmpty() || symbols == null) {
            return mojangDesc;
        }
        int firstL = mojangDesc.indexOf('L');
        if (firstL < 0) {
            return mojangDesc;
        }
        StringBuilder sb = null;
        int i = 0;
        int len = mojangDesc.length();
        while (i < len) {
            char c = mojangDesc.charAt(i);
            if (c == 'L') {
                int semi = mojangDesc.indexOf(';', i + 1);
                if (semi < 0) {
                    return mojangDesc;
                }
                String orig = mojangDesc.substring(i + 1, semi);
                String mapped = symbols.findClass(orig);
                if (mapped != null && !mapped.equals(orig)) {
                    if (sb == null) {
                        sb = new StringBuilder(len + 16);
                        sb.append(mojangDesc, 0, i);
                    }
                    sb.append('L').append(mapped).append(';');
                } else if (sb != null) {
                    sb.append(mojangDesc, i, semi + 1);
                }
                i = semi + 1;
            } else {
                if (sb != null) {
                    sb.append(c);
                }
                i++;
            }
        }
        return sb == null ? mojangDesc : sb.toString();
    }

    /**
     * Single-pass {@link ClassFileTransformer} backed by {@link McptLowerer}
     * (covering all eight {@link McptPatchReader.PatchKind} variants with zero
     * deferred patch kinds), {@link SymbolTable}, and {@link TransformCache}.
     *
     * <p>Never swallows exceptions silently: every unresolved target, skipped patch, or
     * bytecode transform failure is recorded to {@link HostDiagRing}.
     */
    public static final class CoreClassTransformer implements ClassFileTransformer {
        private final boolean headless;
        private final boolean dedicatedServer;
        private final String keyMappingInternalName;
        private final List<ClassFilePatcherV2.MethodHook> keyMappingHooks;
        private final Map<String, List<ClassFilePatcherV2.MethodHook>> worldLoadHooks;
        private final McptLowerer lowerer;
        private final TransformCache cache;
        private final HostDiagRing diag;
        private final AtomicLong transformedCount = new AtomicLong();
        private final AtomicLong skippedCount = new AtomicLong();
        private final AtomicLong errorCount = new AtomicLong();
        volatile Runnable afterCacheKeyHookForTest;

        /** Builds a transformer for the supplied mapping table, patch table, and optional disk cache ({@code headless = false}). */
        public CoreClassTransformer(
            int mcVersion,
            boolean dedicatedServer,
            SymbolTable symbols,
            McptPatchReader.PatchTable patches,
            TransformCache cache,
            HostDiagRing diag
        ) {
            this(mcVersion, false, dedicatedServer, symbols, patches, cache, diag);
        }

        /** Builds a transformer for the supplied mode, mapping table, patch table, and optional disk cache. */
        public CoreClassTransformer(
            int mcVersion,
            boolean headless,
            boolean dedicatedServer,
            SymbolTable symbols,
            McptPatchReader.PatchTable patches,
            TransformCache cache,
            HostDiagRing diag
        ) {
            Objects.requireNonNull(symbols, "symbols");
            this.headless = headless;
            this.dedicatedServer = dedicatedServer;
            String kmInternal = dedicatedServer ? null : resolveKeyMappingInternalName(mcVersion, symbols);
            List<ClassFilePatcherV2.MethodHook> kmHooks = kmInternal != null
                ? buildKeyMappingHooks(mcVersion, symbols, kmInternal)
                : Collections.<ClassFilePatcherV2.MethodHook>emptyList();
            if (kmHooks.isEmpty()) {
                this.keyMappingInternalName = null;
                this.keyMappingHooks = Collections.emptyList();
            } else {
                this.keyMappingInternalName = kmInternal;
                this.keyMappingHooks = kmHooks;
            }
            this.worldLoadHooks = WorldLoadAccel.buildHooks(mcVersion, dedicatedServer, symbols);
            this.cache = cache;
            this.diag = Objects.requireNonNull(diag, "diag");
            this.lowerer = McptLowerer.compile(
                mcVersion,
                dedicatedServer,
                symbols,
                patches != null ? patches : McptPatchReader.PatchTable.EMPTY,
                this.diag
            );
        }

        /** Returns {@code true} when this transformer runs in headless mode. */
        public boolean isHeadless() {
            return headless;
        }

        /** Returns {@code true} when this transformer targets a dedicated server. */
        public boolean isDedicatedServer() {
            return dedicatedServer;
        }

        /** Returns the stage-, version-, and mode-scoped {@link TransformCache} key for {@code internalName}. */
        public String cacheKey(String internalName) {
            return lowerer.cacheKey(internalName, headless);
        }

        /** Returns the stage-, version-, mode-, and loader-scoped {@link TransformCache} key for {@code internalName}. */
        public String cacheKey(ClassLoader loader, String internalName) {
            return lowerer.cacheKey(loader, internalName, headless);
        }

        /** Returns the compiled {@link McptLowerer} backing this transformer. */
        public McptLowerer lowerer() {
            return lowerer;
        }

        /** Returns the number of distinct runtime class names with owner-scoped transforms. */
        public int targetClassCount() {
            return lowerer.targetClassCount();
        }

        /** Returns {@code true} if {@code internalName} has at least one owner-scoped patch entry. */
        public boolean targetsClass(String internalName) {
            return lowerer.targetsClass(internalName);
        }

        /** Returns {@code true} if {@code internalName} is not excluded and has owner-scoped patches or global redirects. */
        public boolean mayTransformClass(String internalName) {
            return !isExcludedClass(internalName)
                && ((headless && GLFW_INTERNAL_NAME.equals(internalName))
                    || (keyMappingInternalName != null && keyMappingInternalName.equals(internalName))
                    || worldLoadHooks.containsKey(internalName)
                    || lowerer.mayTransformClass(internalName));
        }

        /** Returns the total number of classes returned as transformed (including cache hits). */
        public long transformedCount() {
            return transformedCount.get();
        }

        /** Returns the total number of targeted classes where no bytecode change was emitted. */
        public long skippedCount() {
            return skippedCount.get();
        }

        /** Returns the total number of non-fatal transform errors recorded to {@link HostDiagRing}. */
        public long errorCount() {
            return errorCount.get();
        }

        @Override
        public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer
        ) {
            if (className == null || classfileBuffer == null || isExcludedClass(className)) {
                return null;
            }
            if (headless && GLFW_INTERNAL_NAME.equals(className)) {
                try {
                    byte[] patched = patchHeadlessGlfw(classfileBuffer);
                    if (patched == null) {
                        skippedCount.incrementAndGet();
                        return null;
                    }
                    transformedCount.incrementAndGet();
                    return patched;
                } catch (Throwable t) {
                    errorCount.incrementAndGet();
                    diag.error("TRANSFORM_ERROR", "Failed transforming " + className + ": " + t);
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    return null;
                }
            }
            byte[] inputBytes = classfileBuffer;
            boolean keyMappingPatched = false;
            boolean preTargeted = false;
            if (keyMappingInternalName != null && keyMappingInternalName.equals(className)) {
                preTargeted = true;
                try {
                    byte[] kmPatched = ClassFilePatcherV2.patch(inputBytes, keyMappingHooks);
                    if (kmPatched != null) {
                        inputBytes = kmPatched;
                        keyMappingPatched = true;
                    }
                } catch (Throwable t) {
                    errorCount.incrementAndGet();
                    diag.error("TRANSFORM_ERROR", "Failed transforming " + className + ": " + t);
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                }
            }
            List<ClassFilePatcherV2.MethodHook> wlHooks = worldLoadHooks.get(className);
            if (wlHooks != null) {
                preTargeted = true;
                try {
                    byte[] wlPatched = ClassFilePatcherV2.patch(inputBytes, wlHooks);
                    if (wlPatched != null) {
                        inputBytes = wlPatched;
                        keyMappingPatched = true;
                    }
                } catch (Throwable t) {
                    errorCount.incrementAndGet();
                    diag.error("TRANSFORM_ERROR", "Failed transforming " + className + ": " + t);
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                }
            }
            if (!lowerer.mayTransformClass(className)) {
                if (!preTargeted) {
                    return null;
                }
                if (!keyMappingPatched) {
                    skippedCount.incrementAndGet();
                    return null;
                }
                transformedCount.incrementAndGet();
                return inputBytes;
            }
            boolean targeted = lowerer.targetsClass(className);
            McptLowerer.RendererVerdictSnapshot snap =
                lowerer.snapshotRendererVerdicts(loader, className);
            String cacheKey = lowerer.cacheKeyForSnapshot(snap, className, headless);
            Runnable afterCacheKeyHook = this.afterCacheKeyHookForTest;
            if (afterCacheKeyHook != null) {
                afterCacheKeyHook.run();
            }
            try {
                byte[] patched;
                if (targeted) {
                    if (cache != null) {
                        byte[] cached = cache.get(cacheKey, inputBytes);
                        if (cached != null) {
                            lowerer.recordVerifiedRendererType(loader, className, cached);
                            transformedCount.incrementAndGet();
                            return cached;
                        }
                    }
                    patched = lowerer.transform(loader, snap, className, inputBytes);
                } else {
                    McptLowerer.ClassPlan plan = lowerer.lower(loader, snap, className, inputBytes);
                    if (plan.isEmpty()) {
                        if (keyMappingPatched) {
                            transformedCount.incrementAndGet();
                            return inputBytes;
                        }
                        return null;
                    }
                    if (cache != null) {
                        byte[] cached = cache.get(cacheKey, inputBytes);
                        if (cached != null) {
                            transformedCount.incrementAndGet();
                            return cached;
                        }
                    }
                    patched = plan.apply(inputBytes);
                }
                if (patched == null) {
                    if (keyMappingPatched) {
                        transformedCount.incrementAndGet();
                        return inputBytes;
                    }
                    skippedCount.incrementAndGet();
                    return null;
                }
                if (cache != null) {
                    cache.put(cacheKey, inputBytes, patched);
                }
                transformedCount.incrementAndGet();
                return patched;
            } catch (Throwable t) {
                errorCount.incrementAndGet();
                diag.error("TRANSFORM_ERROR", "Failed transforming " + className + ": " + t);
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return null;
            }
        }
    }

    /**
     * {@link ClassFileTransformer} applying {@link Mc26PatchPlan} hooks for Minecraft 26.1.2
     * with optional persistent {@link TransformCache} reuse and {@link HostDiagRing} error reporting.
     */
    public static final class Mc26PlanTransformer implements ClassFileTransformer {
        private final boolean dedicatedServer;
        private final boolean headless;
        private final boolean useBootstrapBridge;
        private final TransformCache cache;
        private final HostDiagRing diag;
        private final AtomicLong transformedCount = new AtomicLong();
        private final AtomicLong skippedCount = new AtomicLong();
        private final AtomicLong errorCount = new AtomicLong();

        /** Creates a transformer for the supplied process mode, optional cache, and diagnostic ring ({@code headless = false}). */
        public Mc26PlanTransformer(boolean dedicatedServer, TransformCache cache, HostDiagRing diag) {
            this(dedicatedServer, false, false, cache, diag);
        }

        /** Creates a transformer for the supplied server/headless mode, optional cache, and diagnostic ring ({@code useBootstrapBridge = false}). */
        public Mc26PlanTransformer(boolean dedicatedServer, boolean headless, TransformCache cache, HostDiagRing diag) {
            this(dedicatedServer, headless, false, cache, diag);
        }

        /** Creates a transformer for the supplied server/headless/bridge mode, optional cache, and diagnostic ring. */
        public Mc26PlanTransformer(
            boolean dedicatedServer,
            boolean headless,
            boolean useBootstrapBridge,
            TransformCache cache,
            HostDiagRing diag
        ) {
            this.dedicatedServer = dedicatedServer;
            this.headless = headless;
            this.useBootstrapBridge = useBootstrapBridge;
            this.cache = cache;
            this.diag = Objects.requireNonNull(diag, "diag");
        }

        /** Returns {@code true} when this transformer runs in headless mode. */
        public boolean isHeadless() {
            return headless;
        }

        /** Returns {@code true} when this transformer targets a dedicated server. */
        public boolean isDedicatedServer() {
            return dedicatedServer;
        }

        /** Returns {@code true} when this transformer routes trampolines through {@code MarrowBridge.Bridge26}. */
        public boolean usesBootstrapBridge() {
            return useBootstrapBridge;
        }

        /** Returns the stage-, mode-, and bridge-scoped {@link TransformCache} key for {@code internalName}. */
        public String cacheKey(String internalName) {
            return Mc26PatchPlan.cacheKey(internalName, dedicatedServer, headless, useBootstrapBridge);
        }

        /** Returns the number of distinct 26.1.2 runtime classes targeted by this transformer. */
        public int targetClassCount() {
            return Mc26PatchPlan.targetClasses(dedicatedServer).size();
        }

        /** Returns {@code true} if {@code internalName} is targeted by {@link Mc26PatchPlan}. */
        public boolean targetsClass(String internalName) {
            return Mc26PatchPlan.isTargetClass(internalName, dedicatedServer);
        }

        /** Returns the total number of classes returned as transformed (including cache hits). */
        public long transformedCount() {
            return transformedCount.get();
        }

        /** Returns the total number of targeted classes where no bytecode change was emitted. */
        public long skippedCount() {
            return skippedCount.get();
        }

        /** Returns the total number of non-fatal transform errors recorded to {@link HostDiagRing}. */
        public long errorCount() {
            return errorCount.get();
        }

        @Override
        public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer
        ) {
            if (className == null || classfileBuffer == null || isExcludedClass(className)) {
                return null;
            }
            if (!Mc26PatchPlan.isTargetClass(className, dedicatedServer)) {
                return null;
            }
            String cacheKey = cacheKey(className);
            try {
                if (cache != null) {
                    byte[] cached = cache.get(cacheKey, classfileBuffer);
                    if (cached != null) {
                        transformedCount.incrementAndGet();
                        return cached;
                    }
                }
                byte[] patched = Mc26PatchPlan.patchClass(
                    className, classfileBuffer, dedicatedServer, headless, useBootstrapBridge);
                if (patched == null) {
                    skippedCount.incrementAndGet();
                    return null;
                }
                if (cache != null) {
                    cache.put(cacheKey, classfileBuffer, patched);
                }
                transformedCount.incrementAndGet();
                return patched;
            } catch (Throwable t) {
                errorCount.incrementAndGet();
                diag.error("MC26_TRANSFORM_ERROR", "Failed patching " + className + ": " + t);
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return null;
            }
        }
    }

    /**
     * Post-bootstrap agent installer. Only loaded via reflection after {@code marrow-bridge-core.jar}
     * has been appended to the bootstrap classloader search path.
     */
    public static final class Boot {
        private static volatile HostCoreRuntime activeRuntime;
        private static volatile CoreClassTransformer activeTransformer;
        private static volatile ClassFileTransformer activeAdapterTransformer;
        private static volatile ClassFileTransformer activeDefaultAttributesTransformer;
        private static volatile com.marrow.bridge.MarrowBridge.DefaultAttributesWrapper activeDefaultAttributesWrapper;
        private static volatile com.marrow.bridge.MarrowBridge.DefaultAttributesWrapper activePreviousDefaultAttributesWrapper;
        private static volatile com.marrow.bridge.MarrowBridge.CustomPayloadCodecMapWrapper activeCustomPayloadCodecMapWrapper;
        private static volatile com.marrow.bridge.MarrowBridge.CustomPayloadCodecMapWrapper activePreviousCustomPayloadCodecMapWrapper;
        private static volatile com.marrow.bridge.MarrowBridge.KeybindHook activeKeybindHook;
        private static volatile com.marrow.bridge.MarrowBridge.KeybindHook activePreviousKeybindHook;
        private static volatile com.marrow.bridge.MarrowBridge.WorldLoadHook activeWorldLoadHook;
        private static volatile com.marrow.bridge.MarrowBridge.WorldLoadHook activePreviousWorldLoadHook;
        private static volatile WorldStemPrewarmer activeWorldStemPrewarmer;
        private static volatile WorldStemPrewarmer activePreviousWorldStemPrewarmer;
        private static volatile Object activeAdapter;
        private static volatile Runnable activeShutdownTask;
        private static volatile Thread activeShutdownHook;
        private static volatile Instrumentation activeInstrumentation;

        private Boot() {}

        /** Returns the installed runtime, or {@code null} if {@link #install} has not run. */
        public static HostCoreRuntime activeRuntime() {
            return activeRuntime;
        }

        /** Returns the installed classfile transformer, or {@code null} if {@link #install} has not run. */
        public static CoreClassTransformer activeTransformer() {
            return activeTransformer;
        }

        /** Returns the version-specific adapter transformer, or {@code null} when none is active. */
        public static ClassFileTransformer activeAdapterTransformer() {
            return activeAdapterTransformer;
        }

        /** Returns the eager {@code DefaultAttributes} transformer, or {@code null} when none is active. */
        public static ClassFileTransformer activeDefaultAttributesTransformer() {
            return activeDefaultAttributesTransformer;
        }

        /** Returns the active version-specific Minecraft adapter, or {@code null} when using the base bridge adapter. */
        public static Object activeAdapter() {
            return activeAdapter;
        }

        /** Installs {@link HostCoreRuntime}, wires {@code MarrowBridge}, and registers {@link CoreClassTransformer}. */
        public static synchronized HostCoreRuntime install(
            Instrumentation inst, String args, Path agentJar, Path gameDir
        ) throws IOException {
            return install(inst, args, agentJar, gameDir, NativeBackend.create());
        }

        static synchronized HostCoreRuntime install(
            Instrumentation inst, String args, Path agentJar, Path gameDir, NativeBackend backend
        ) throws IOException {
            Objects.requireNonNull(backend, "backend");
            long premainNs = premainNanoTime();
            WorldLoadAccel.phases().initOrigin(premainNs != 0L ? premainNs : System.nanoTime());
            Map<String, String> parsedArgs = parseAgentArgs(args);
            int mcVersion = parseMcVersion(option("marrow.mc", parsedArgs, "mc"));
            boolean headless = boolOption("marrow.headless", parsedArgs, "headless");
            boolean agent = boolOption("marrow.agent", parsedArgs, "agent");
            boolean server = boolOption("marrow.server", parsedArgs, "server");

            HostCoreRuntime runtime = new HostCoreRuntime(backend, gameDir, mcVersion, headless, agent, server);
            boolean installed = false;
            ClassFileTransformer registeredAdapterTx = null;
            CoreClassTransformer registeredCoreTx = null;
            ClassFileTransformer registeredDefaultAttrsTx = null;
            com.marrow.bridge.MarrowBridge.DefaultAttributesWrapper installedDefaultAttrsWrapper = null;
            com.marrow.bridge.MarrowBridge.DefaultAttributesWrapper previousDefaultAttrsWrapper = null;
            com.marrow.bridge.MarrowBridge.CustomPayloadCodecMapWrapper installedCodecMapWrapper = null;
            com.marrow.bridge.MarrowBridge.CustomPayloadCodecMapWrapper previousCodecMapWrapper = null;
            com.marrow.bridge.MarrowBridge.KeybindHook installedKeybindHook = null;
            com.marrow.bridge.MarrowBridge.KeybindHook previousKeybindHook = null;
            com.marrow.bridge.MarrowBridge.WorldLoadHook installedWorldLoadHook = null;
            com.marrow.bridge.MarrowBridge.WorldLoadHook previousWorldLoadHook = null;
            WorldStemPrewarmer installedWorldStemPrewarmer = null;
            WorldStemPrewarmer previousWorldStemPrewarmer = null;
            Runnable adapterCleanup = null;
            try {
            String strictProp = option("marrow.abi.strict", parsedArgs, "abi_strict");
            boolean strictAbi = strictProp == null
                || (!"false".equalsIgnoreCase(strictProp) && !"0".equals(strictProp));
            runtime.setStrictSchemaHash(strictAbi);

            Path agentDir = agentJar != null ? agentJar.getParent() : null;
            String dllProp = option("marrow.dll", parsedArgs, "dll");
            Path dll = findNativeLibrary(dllProp, agentDir, gameDir);
            if (dll != null) {
                if (!backend.bind(dll.toString())) {
                    String msg = "Failed to bind native library: " + dll + " via " + backend.backendName();
                    runtime.diagnostics().error("NATIVE_BIND_FAIL", msg);
                    throw new IllegalStateException(msg);
                }
                runtime.verifyNativeAbi();
                runtime.forwardSystemProperties();
            } else {
                runtime.diagnostics().info(
                    "NATIVE_LIB_ABSENT",
                    "Native library " + nativeLibraryFileName() + " not found; running in Java-only mode"
                );
                runtime.forwardSystemProperties();
            }

            String clotProp = validateClotPaths(option("marrow.clot", parsedArgs, "clot"));
            runtime.mountClots(clotProp);

            String mvmapProp = option("marrow.mvmap", parsedArgs, "mvmap");
            if (mvmapProp != null) {
                runtime.loadMappingsFromFile(resolveSafePath(mvmapProp, "marrow.mvmap"));
            } else {
                runtime.loadMappingsFromMountedClots();
            }

            String mcptProp = option("marrow.mcpt", parsedArgs, "mcpt");
            if (mcptProp != null) {
                runtime.loadMcptPatchesFromFile(resolveSafePath(mcptProp, "marrow.mcpt"));
            } else {
                runtime.loadMcptPatchesFromMountedClots();
            }

            runtime.ensureContentLoaded();

            byte[] agentDigest = hashAgentJar(agentJar, runtime.diagnostics());
            String cacheDirProp = option("marrow.cache_dir", parsedArgs, "cache_dir");
            Path cacheDir = cacheDirProp != null ? resolveSafePath(cacheDirProp, "marrow.cache_dir") : null;
            runtime.openTransformCache(cacheDir, agentDigest);
            TransformCache mcptCache = runtime.openTransformCache(
                cacheDir, agentDigest, HostCoreRuntime.CACHE_STAGE_MCPT
            );

            final HostCoreRuntime rtRef = runtime;
            CoreClassTransformer transformer = new CoreClassTransformer(
                mcVersion, headless, server, runtime.symbolTable(), runtime.patchTable(), mcptCache, runtime.diagnostics()
            );
            if (!server) {
                previousKeybindHook = com.marrow.bridge.MarrowBridge.keybindHook;
                installedKeybindHook = HostKeybindBridge.bridgeHook();
                com.marrow.bridge.MarrowBridge.setKeybindHook(installedKeybindHook);
                if (mcVersion == HostAbi.MC_1_21_1) {
                    previousWorldStemPrewarmer = WorldLoadAccel.worldStemPrewarmer();
                    installedWorldStemPrewarmer = new WorldStemPrewarmer(
                        runtime.symbolTable(),
                        runtime.worldLoadPhases(),
                        runtime.diagnostics(),
                        new java.util.function.Supplier<String>() {
                            @Override
                            public String get() {
                                return WorldStemPrewarmer.computeClotKey(rtRef);
                            }
                        }
                    );
                    WorldLoadAccel.setWorldStemPrewarmer(installedWorldStemPrewarmer);
                    previousWorldLoadHook = com.marrow.bridge.MarrowBridge.worldLoadHook;
                    installedWorldLoadHook = WorldLoadAccel.createBridgeHook(
                        runtime.symbolTable(),
                        runtime.worldLoadPhases(),
                        runtime.diagnostics(),
                        installedWorldStemPrewarmer
                    );
                    com.marrow.bridge.MarrowBridge.setWorldLoadHook(installedWorldLoadHook);
                }
            }

            ClassFileTransformer adapterTransformer = null;
            Object adapter = null;

            if (mcVersion == HostAbi.MC_1_21_1) {
                final MinecraftAdapter21 adapter21 = new MinecraftAdapter21(runtime);
                adapter21.setComponentMetaCodec(new MinecraftAdapter21.ComponentMetaCodec() {
                    @Override
                    public int internPatch(Object componentPatch, ComponentInternBridge bridge) {
                        byte[] mcp1 = rtRef.encodeHostComponentPatch(componentPatch);
                        if (mcp1 == null || mcp1.length <= ComponentInternBridge.PATCH_HEADER_BYTES || bridge == null) {
                            return ComponentInternBridge.META_ID_EMPTY;
                        }
                        return bridge.internCanonical(mcp1);
                    }
                });
                Mc21PatchPlan plan21 = adapter21.buildPatchPlan(headless);
                runtime.diagnostics().info(
                    "MC21_PLAN_READY",
                    "Resolved 1.21.1 patch plan: classes=" + plan21.targetClassCount()
                        + " hooks=" + plan21.totalHooks()
                        + " missingRequired=" + plan21.unresolvedRequired().size()
                        + " missingOptional=" + plan21.unresolvedOptional().size()
                );
                if (plan21.hasMissingRequired()) {
                    runtime.diagnostics().warn(
                        "MC21_PLAN_INCOMPLETE",
                        "1.21.1 patch plan has " + plan21.unresolvedRequired().size() + " unresolved required hooks"
                    );
                }
                previousCodecMapWrapper = com.marrow.bridge.MarrowBridge.customPayloadCodecMapWrapper;
                installedCodecMapWrapper = createCustomPayloadCodecMapWrapper(
                    rtRef,
                    new CodecMapBridgeProvider() {
                        @Override
                        public HostNetPayloadBridge resolve(ClassLoader cl) {
                            return adapter21.ensureNetPayloadBridge(cl);
                        }
                    }
                );
                com.marrow.bridge.MarrowBridge.setCustomPayloadCodecMapWrapper(installedCodecMapWrapper);
                if (plan21.targetClassCount() > 0
                        || !plan21.auxiliaryClassPlans().isEmpty()
                        || !plan21.supplementalClassPlans().isEmpty()) {
                    TransformCache mc21Cache = runtime.openTransformCache(
                        cacheDir, agentDigest, HostCoreRuntime.CACHE_STAGE_MC21
                    );
                    adapterTransformer = plan21.toClassFileTransformer(mc21Cache, runtime.diagnostics());
                    inst.addTransformer(adapterTransformer, false);
                    registeredAdapterTx = adapterTransformer;
                }
                inst.addTransformer(transformer, false);
                registeredCoreTx = transformer;
                if (hasDefaultAttributesMapping(runtime.symbolTable())) {
                    previousDefaultAttrsWrapper = com.marrow.bridge.MarrowBridge.defaultAttributesWrapper;
                    registeredDefaultAttrsTx = ProxyEntityFactory.installDefaultAttributesTransformer(
                        inst, runtime.symbolTable()
                    );
                    installedDefaultAttrsWrapper = com.marrow.bridge.MarrowBridge.defaultAttributesWrapper;
                }
                final com.marrow.bridge.VesselRuntime.TerrainDrawHandler terrain21 =
                    new com.marrow.bridge.VesselRuntime.TerrainDrawHandler() {
                        @Override
                        public boolean onTerrainDraw(
                            Object levelRenderer,
                            Object renderType,
                            double camX,
                            double camY,
                            double camZ,
                            Object modelView,
                            Object projection,
                            int versionTag
                        ) {
                            return adapter21.onTerrainDraw(
                                levelRenderer, renderType, camX, camY, camZ, modelView, projection, versionTag
                            );
                        }
                    };
                final AtomicBoolean cleaned21 = new AtomicBoolean();
                adapterCleanup = new Runnable() {
                    @Override
                    public void run() {
                        if (!cleaned21.compareAndSet(false, true)) {
                            return;
                        }
                        if (com.marrow.bridge.VesselRuntime.terrainDrawHandler == terrain21) {
                            com.marrow.bridge.VesselRuntime.terrainDrawHandler = null;
                        }
                        boolean vmError = false;
                        try {
                            adapter21.uninstall();
                        } catch (VirtualMachineError e) {
                            vmError = true;
                            throw e;
                        } finally {
                            if (!vmError) {
                                detachOwnedCallbacks(adapter21);
                            }
                        }
                    }
                };
                adapter21.install();
                com.marrow.bridge.VesselRuntime.terrainDrawHandler = terrain21;
                adapter = adapter21;
            } else if (mcVersion == HostAbi.MC_26_1_2) {
                final MinecraftAdapter26 adapter26 = new MinecraftAdapter26(runtime);
                adapter26.setComponentPatchSerializer(new MinecraftAdapter26.ComponentPatchSerializer() {
                    @Override
                    public byte[] encode(Object dataComponentPatch) {
                        return rtRef.encodeHostComponentPatch(dataComponentPatch);
                    }
                });
                adapter26.setContentRegistrationListener(new MinecraftAdapter26.ContentRegistrationListener() {
                    @Override
                    public void onRegisterContent(HostCoreRuntime rt, ClassLoader loader) {
                        rt.ensureContentLoaded();
                        if (rt.isDedicatedServer()) {
                            rt.ensureServerInitialized();
                        }
                    }
                });
                final com.marrow.bridge.VesselRuntime.TerrainDrawHandler terrain26 =
                    new com.marrow.bridge.VesselRuntime.TerrainDrawHandler() {
                        @Override
                        public boolean onTerrainDraw(
                            Object sectionsToRender,
                            Object layerGroup,
                            Object sampler,
                            int versionTag
                        ) {
                            return MinecraftAdapter26.onTerrainDraw(sectionsToRender, layerGroup, sampler);
                        }
                    };
                final AtomicBoolean cleaned26 = new AtomicBoolean();
                adapterCleanup = new Runnable() {
                    @Override
                    public void run() {
                        if (!cleaned26.compareAndSet(false, true)) {
                            return;
                        }
                        if (com.marrow.bridge.VesselRuntime.terrainDrawHandler == terrain26) {
                            com.marrow.bridge.VesselRuntime.terrainDrawHandler = null;
                        }
                        boolean vmError = false;
                        try {
                            adapter26.uninstall();
                        } catch (VirtualMachineError e) {
                            vmError = true;
                            throw e;
                        } finally {
                            if (!vmError) {
                                detachOwnedCallbacks(adapter26);
                            }
                        }
                    }
                };
                // Install adapter26 before registering Mc26PlanTransformer so MarrowBridge.bridge26 is already
                // populated when supported; stay on direct adapter mode if no Bridge26 listener is installed (N7).
                previousCodecMapWrapper = com.marrow.bridge.MarrowBridge.customPayloadCodecMapWrapper;
                installedCodecMapWrapper = createCustomPayloadCodecMapWrapper(
                    rtRef,
                    new CodecMapBridgeProvider() {
                        @Override
                        public HostNetPayloadBridge resolve(ClassLoader cl) {
                            return adapter26.ensureNetPayloadBridge(cl);
                        }
                    }
                );
                com.marrow.bridge.MarrowBridge.setCustomPayloadCodecMapWrapper(installedCodecMapWrapper);
                adapter26.install();
                boolean useBridge26 = (com.marrow.bridge.MarrowBridge.bridge26 != null);
                TransformCache mc26Cache = runtime.openTransformCache(
                    cacheDir, agentDigest, HostCoreRuntime.CACHE_STAGE_MC26
                );
                Mc26PlanTransformer planTx = new Mc26PlanTransformer(
                    server, headless, useBridge26, mc26Cache, runtime.diagnostics()
                );
                adapterTransformer = planTx;
                runtime.diagnostics().info(
                    "MC26_PLAN_READY",
                    "Registered 26.1.2 patch plan: classes=" + planTx.targetClassCount()
                        + " server=" + server
                        + " bridge26=" + useBridge26
                );
                inst.addTransformer(adapterTransformer, false);
                registeredAdapterTx = adapterTransformer;
                inst.addTransformer(transformer, false);
                registeredCoreTx = transformer;
                if (hasDefaultAttributesMapping(runtime.symbolTable())) {
                    previousDefaultAttrsWrapper = com.marrow.bridge.MarrowBridge.defaultAttributesWrapper;
                    registeredDefaultAttrsTx = ProxyEntityFactory.installDefaultAttributesTransformer(
                        inst, runtime.symbolTable()
                    );
                    installedDefaultAttrsWrapper = com.marrow.bridge.MarrowBridge.defaultAttributesWrapper;
                }
                com.marrow.bridge.VesselRuntime.terrainDrawHandler = terrain26;
                adapter = adapter26;
            } else if (mcVersion == HostAbi.MC_1_7_10) {
                final MinecraftAdapter17 adapter17 = new MinecraftAdapter17(runtime);
                HostDiagRing diag17 = runtime.diagnostics();
                McComponentSerializers.Legacy1710Serializer legacySerializer = runtime.legacyComponentSerializer();
                if (legacySerializer == null) {
                    diag17.warn("MC17_SERIALIZER_MISSING", "Legacy1710Serializer is absent for Minecraft 1.7.10");
                }
                final VirtualPackV2 virtualPack17 = runtime.getVirtualPack();
                if (virtualPack17 == null) {
                    diag17.warn("MC17_VPACK_MISSING", "VirtualPackV2 is absent for Minecraft 1.7.10");
                }
                Mc17PatchPlan plan17 = adapter17.buildPatchPlan();
                int targetClasses = plan17.targetRuntimeClasses().size();
                int missingReq = plan17.requiredUnresolved().size();
                int missingOpt = plan17.optionalUnresolved().size();
                diag17.info(
                    "MC17_PLAN_READY",
                    "Resolved 1.7.10 patch plan: classes=" + targetClasses
                        + " hooks=" + plan17.totalResolvedHooks()
                        + " missingRequired=" + missingReq
                        + " missingOptional=" + missingOpt
                        + " server=" + server
                        + " legacySerializer=" + (legacySerializer != null)
                        + " virtualPackFormat=" + (virtualPack17 != null ? virtualPack17.packFormat() : 0)
                        + " virtualPackSlots=" + (virtualPack17 != null ? virtualPack17.mountedSlotCount() : 0)
                );
                if (!plan17.isComplete()) {
                    diag17.warn(
                        "MC17_PLAN_INCOMPLETE",
                        "1.7.10 patch plan has " + missingReq + " unresolved required hooks"
                    );
                }
                if (targetClasses > 0) {
                    TransformCache mc17Cache = runtime.openTransformCache(
                        cacheDir, agentDigest, HostCoreRuntime.CACHE_STAGE_MC17
                    );
                    adapterTransformer = plan17.createTransformer(mc17Cache);
                    inst.addTransformer(adapterTransformer, false);
                    registeredAdapterTx = adapterTransformer;
                }
                inst.addTransformer(transformer, false);
                registeredCoreTx = transformer;
                final AtomicBoolean cleaned17 = new AtomicBoolean();
                adapterCleanup = new Runnable() {
                    @Override
                    public void run() {
                        if (!cleaned17.compareAndSet(false, true)) {
                            return;
                        }
                        boolean vmError = false;
                        try {
                            adapter17.uninstall();
                        } catch (VirtualMachineError e) {
                            vmError = true;
                            throw e;
                        } finally {
                            if (!vmError) {
                                detachOwnedCallbacks(adapter17);
                                if (virtualPack17 != null) {
                                    virtualPack17.clear();
                                }
                            }
                        }
                    }
                };
                adapter17.install();
                adapter = adapter17;
            } else {
                inst.addTransformer(transformer, false);
                registeredCoreTx = transformer;
                runtime.installIntoBridge();
            }

            if (server) {
                runtime.ensureServerInitialized();
            }

            final Runnable cleanupRef = adapterCleanup;
            final AtomicBoolean cleaned = new AtomicBoolean();
            final Runnable shutdownTask = new Runnable() {
                @Override
                public void run() {
                    if (!cleaned.compareAndSet(false, true)) {
                        return;
                    }
                    if (cleanupRef != null) {
                        try {
                            cleanupRef.run();
                        } catch (Throwable t) {
                            System.err.println("[Marrow] Adapter shutdown cleanup failed: " + t);
                            if (t instanceof VirtualMachineError) {
                                throw (VirtualMachineError) t;
                            }
                        }
                    }
                    try {
                        rtRef.shutdown();
                    } catch (Throwable t) {
                        System.err.println("[Marrow] Shutdown hook failed: " + t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    }
                }
            };

            activeRuntime = runtime;
            activeTransformer = transformer;
            activeAdapterTransformer = adapterTransformer;
            activeDefaultAttributesTransformer = registeredDefaultAttrsTx;
            activeDefaultAttributesWrapper = installedDefaultAttrsWrapper;
            activePreviousDefaultAttributesWrapper = previousDefaultAttrsWrapper;
            activeCustomPayloadCodecMapWrapper = installedCodecMapWrapper;
            activePreviousCustomPayloadCodecMapWrapper = previousCodecMapWrapper;
            activeKeybindHook = installedKeybindHook;
            activePreviousKeybindHook = previousKeybindHook;
            activeWorldLoadHook = installedWorldLoadHook;
            activePreviousWorldLoadHook = previousWorldLoadHook;
            activeWorldStemPrewarmer = installedWorldStemPrewarmer;
            activePreviousWorldStemPrewarmer = previousWorldStemPrewarmer;
            activeAdapter = adapter;
            activeShutdownTask = shutdownTask;
            activeInstrumentation = inst;

            Thread shutdownHook = new Thread(new Runnable() {
                @Override
                public void run() {
                    shutdownTask.run();
                    clearActiveIfMatching(rtRef);
                }
            }, "marrow-hostcore-shutdown");
            try {
                Runtime.getRuntime().addShutdownHook(shutdownHook);
                activeShutdownHook = shutdownHook;
            } catch (IllegalStateException shutdownInProgress) {
                activeShutdownHook = null;
                System.err.println("[Marrow] JVM shutdown in progress; skipped registering hook: " + shutdownInProgress);
            }

            installed = true;
            return runtime;
            } finally {
                if (!installed) {
                    clearActiveIfMatching(runtime);
                    removeTransformerSafely(inst, registeredAdapterTx);
                    removeTransformerSafely(inst, registeredCoreTx);
                    removeTransformerSafely(inst, registeredDefaultAttrsTx);
                    restoreDefaultAttributesWrapperIfOwned(
                        installedDefaultAttrsWrapper, previousDefaultAttrsWrapper
                    );
                    restoreCustomPayloadCodecMapWrapperIfOwned(
                        installedCodecMapWrapper, previousCodecMapWrapper
                    );
                    restoreKeybindHookIfOwned(installedKeybindHook, previousKeybindHook);
                    restoreWorldLoadHookIfOwned(installedWorldLoadHook, previousWorldLoadHook);
                    WorldLoadAccel.restoreWorldStemPrewarmerIfOwned(
                        installedWorldStemPrewarmer, previousWorldStemPrewarmer
                    );
                    if (adapterCleanup != null) {
                        try {
                            adapterCleanup.run();
                        } catch (Throwable t) {
                            System.err.println("[Marrow] Adapter cleanup after failed install threw: " + t);
                            if (t instanceof VirtualMachineError) {
                                throw (VirtualMachineError) t;
                            }
                        }
                    }
                    try {
                        runtime.shutdown();
                    } catch (Throwable t) {
                        System.err.println("[Marrow] Runtime shutdown after failed install threw: " + t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    }
                }
            }
        }

        private static boolean hasDefaultAttributesMapping(SymbolTable sym) {
            if (sym == null) {
                return false;
            }
            String mapped = sym.findClass(ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES);
            SymbolTable.Entry suppliers = sym.findField(ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS");
            return mapped != null && !mapped.isEmpty()
                && suppliers != null && !suppliers.name().isEmpty();
        }

        private interface CodecMapBridgeProvider {
            HostNetPayloadBridge resolve(ClassLoader cl);
        }

        private static com.marrow.bridge.MarrowBridge.CustomPayloadCodecMapWrapper createCustomPayloadCodecMapWrapper(
            final HostCoreRuntime rt,
            final CodecMapBridgeProvider provider
        ) {
            return new com.marrow.bridge.MarrowBridge.CustomPayloadCodecMapWrapper() {
                @Override
                public Map<?, ?> wrap(Map<?, ?> vanillaCodecMap) {
                    if (rt.isShutdown()) {
                        return vanillaCodecMap;
                    }
                    ClassLoader cl = HostNetPayloadBridge.resolveCodecMapClassLoader(vanillaCodecMap);
                    HostNetPayloadBridge bridge = provider.resolve(cl);
                    if (bridge == null) {
                        return vanillaCodecMap;
                    }
                    return HostNetPayloadBridge.wrapVanillaCodecMap(
                        vanillaCodecMap,
                        bridge,
                        rt.snapshotRegisteredNetChannels(),
                        new HostNetPayloadBridge.ChannelPredicate() {
                            @Override
                            public boolean test(String channelId) {
                                return rt.isNetChannelAllowed(channelId);
                            }
                        }
                    );
                }
            };
        }

        private static void restoreDefaultAttributesWrapperIfOwned(
            com.marrow.bridge.MarrowBridge.DefaultAttributesWrapper installed,
            com.marrow.bridge.MarrowBridge.DefaultAttributesWrapper previous
        ) {
            if (installed != null
                    && installed != previous
                    && com.marrow.bridge.MarrowBridge.defaultAttributesWrapper == installed) {
                // Defer the wrapper write while any deferred entity registration is in flight.
                ProxyEntityFactory.restoreDefaultAttributesWrapper(previous);
            }
        }

        private static void restoreKeybindHookIfOwned(
            com.marrow.bridge.MarrowBridge.KeybindHook installed,
            com.marrow.bridge.MarrowBridge.KeybindHook previous
        ) {
            if (installed != null
                    && installed != previous
                    && com.marrow.bridge.MarrowBridge.keybindHook == installed) {
                com.marrow.bridge.MarrowBridge.setKeybindHook(previous);
            }
        }

        private static void restoreWorldLoadHookIfOwned(
            com.marrow.bridge.MarrowBridge.WorldLoadHook installed,
            com.marrow.bridge.MarrowBridge.WorldLoadHook previous
        ) {
            if (installed != null
                    && installed != previous
                    && com.marrow.bridge.MarrowBridge.worldLoadHook == installed) {
                com.marrow.bridge.MarrowBridge.setWorldLoadHook(previous);
            }
        }

        private static void restoreCustomPayloadCodecMapWrapperIfOwned(
            com.marrow.bridge.MarrowBridge.CustomPayloadCodecMapWrapper installed,
            com.marrow.bridge.MarrowBridge.CustomPayloadCodecMapWrapper previous
        ) {
            if (installed != null
                    && installed != previous
                    && com.marrow.bridge.MarrowBridge.customPayloadCodecMapWrapper == installed) {
                com.marrow.bridge.MarrowBridge.setCustomPayloadCodecMapWrapper(previous);
            }
        }

        private static void removeTransformerSafely(Instrumentation inst, ClassFileTransformer tx) {
            if (inst == null || tx == null) {
                return;
            }
            try {
                inst.removeTransformer(tx);
            } catch (Throwable t) {
                System.err.println("[Marrow] Removing transformer after failed install threw: " + t);
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
            }
        }

        private static void detachOwnedCallbacks(Object adapter) {
            if (adapter == null) {
                return;
            }
            if (isOwnedByAdapter(com.marrow.bridge.MarrowBridge.dispatcher, adapter)) {
                com.marrow.bridge.MarrowBridge.dispatcher = null;
            }
            if (isOwnedByAdapter(com.marrow.bridge.MarrowBridge.extraDispatcher, adapter)) {
                com.marrow.bridge.MarrowBridge.setExtraDispatcher(null);
            }
            if (isOwnedByAdapter(com.marrow.bridge.MarrowBridge.bridge26, adapter)) {
                com.marrow.bridge.MarrowBridge.setBridge26(null);
            }
            if (isOwnedByAdapter(com.marrow.bridge.MarrowBridge.hooks17, adapter)) {
                com.marrow.bridge.MarrowBridge.hooks17 = null;
            }
            if (isOwnedByAdapter(com.marrow.bridge.MarrowBridge.errorSink, adapter)) {
                com.marrow.bridge.MarrowBridge.errorSink = null;
            }
            com.marrow.bridge.MarrowBridge.ChunkEntityHook21 chunkHook =
                com.marrow.bridge.MarrowBridge.chunkEntityHook21;
            if (isOwnedByAdapter(chunkHook, adapter)) {
                com.marrow.bridge.MarrowBridge.clearChunkEntityHook21If(chunkHook);
            }
            if (isOwnedByAdapter(readStaticField(ProxyBlockFactory.class, "posResolver"), adapter)) {
                ProxyBlockFactory.setPosResolver(null);
            }
            if (isOwnedByAdapter(readStaticField(ProxyBlockFactory.class, "stackCodec"), adapter)) {
                ProxyBlockFactory.setStackCodec(null);
            }
            if (isOwnedByAdapter(readStaticField(ProxyBlockFactory.class, "tileEntityFactory17"), adapter)) {
                ProxyBlockFactory.setTileEntityFactory17(null);
            }
        }

        private static Object readStaticField(Class<?> owner, String name) {
            try {
                Field f = owner.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(null);
            } catch (ReflectiveOperationException e) {
                System.err.println("[Marrow] Failed reading " + owner.getSimpleName() + "." + name + ": " + e);
                return null;
            }
        }

        private static boolean isOwnedByAdapter(Object callback, Object adapter) {
            if (callback == null || adapter == null) {
                return false;
            }
            if (callback == adapter) {
                return true;
            }
            Class<?> cbClass = callback.getClass();
            if (cbClass.getEnclosingClass() != adapter.getClass()) {
                return false;
            }
            try {
                Field outer = cbClass.getDeclaredField("this$0");
                outer.setAccessible(true);
                return outer.get(callback) == adapter;
            } catch (ReflectiveOperationException e) {
                System.err.println("[Marrow] Failed inspecting callback owner for " + cbClass.getName() + ": " + e);
                return false;
            }
        }

        private static synchronized void clearActiveIfMatching(HostCoreRuntime target) {
            if (activeRuntime == target) {
                activeRuntime = null;
                activeTransformer = null;
                activeAdapterTransformer = null;
                activeDefaultAttributesTransformer = null;
                activeDefaultAttributesWrapper = null;
                activePreviousDefaultAttributesWrapper = null;
                activeCustomPayloadCodecMapWrapper = null;
                activePreviousCustomPayloadCodecMapWrapper = null;
                activeKeybindHook = null;
                activePreviousKeybindHook = null;
                activeWorldLoadHook = null;
                activePreviousWorldLoadHook = null;
                activeWorldStemPrewarmer = null;
                activePreviousWorldStemPrewarmer = null;
                activeAdapter = null;
                activeShutdownTask = null;
                activeShutdownHook = null;
                activeInstrumentation = null;
            }
        }

        /** Shuts down the active runtime, uninstalls the active adapter, and clears static state (idempotent). */
        public static synchronized void shutdown() {
            Runnable task = activeShutdownTask;
            Thread hook = activeShutdownHook;
            Instrumentation inst = activeInstrumentation;
            ClassFileTransformer adapterTx = activeAdapterTransformer;
            CoreClassTransformer coreTx = activeTransformer;
            ClassFileTransformer defaultAttrsTx = activeDefaultAttributesTransformer;
            com.marrow.bridge.MarrowBridge.DefaultAttributesWrapper installedWrapper =
                activeDefaultAttributesWrapper;
            com.marrow.bridge.MarrowBridge.DefaultAttributesWrapper previousWrapper =
                activePreviousDefaultAttributesWrapper;
            com.marrow.bridge.MarrowBridge.CustomPayloadCodecMapWrapper installedCodecWrapper =
                activeCustomPayloadCodecMapWrapper;
            com.marrow.bridge.MarrowBridge.CustomPayloadCodecMapWrapper previousCodecWrapper =
                activePreviousCustomPayloadCodecMapWrapper;
            com.marrow.bridge.MarrowBridge.KeybindHook installedKbHook = activeKeybindHook;
            com.marrow.bridge.MarrowBridge.KeybindHook previousKbHook = activePreviousKeybindHook;
            com.marrow.bridge.MarrowBridge.WorldLoadHook installedWlHook = activeWorldLoadHook;
            com.marrow.bridge.MarrowBridge.WorldLoadHook previousWlHook = activePreviousWorldLoadHook;
            WorldStemPrewarmer installedWsp = activeWorldStemPrewarmer;
            WorldStemPrewarmer previousWsp = activePreviousWorldStemPrewarmer;
            activeRuntime = null;
            activeTransformer = null;
            activeAdapterTransformer = null;
            activeDefaultAttributesTransformer = null;
            activeDefaultAttributesWrapper = null;
            activePreviousDefaultAttributesWrapper = null;
            activeCustomPayloadCodecMapWrapper = null;
            activePreviousCustomPayloadCodecMapWrapper = null;
            activeKeybindHook = null;
            activePreviousKeybindHook = null;
            activeWorldLoadHook = null;
            activePreviousWorldLoadHook = null;
            activeWorldStemPrewarmer = null;
            activePreviousWorldStemPrewarmer = null;
            activeAdapter = null;
            activeShutdownTask = null;
            activeShutdownHook = null;
            activeInstrumentation = null;
            if (hook != null) {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException shutdownInProgress) {
                    System.err.println("[Marrow] Shutdown in progress while removing hook: " + shutdownInProgress);
                }
            }
            if (inst != null) {
                if (adapterTx != null) {
                    inst.removeTransformer(adapterTx);
                }
                if (coreTx != null) {
                    inst.removeTransformer(coreTx);
                }
                if (defaultAttrsTx != null) {
                    inst.removeTransformer(defaultAttrsTx);
                }
            }
            restoreDefaultAttributesWrapperIfOwned(installedWrapper, previousWrapper);
            restoreCustomPayloadCodecMapWrapperIfOwned(installedCodecWrapper, previousCodecWrapper);
            restoreKeybindHookIfOwned(installedKbHook, previousKbHook);
            restoreWorldLoadHookIfOwned(installedWlHook, previousWlHook);
            WorldLoadAccel.restoreWorldStemPrewarmerIfOwned(installedWsp, previousWsp);
            WorldLoadAccel.shutdownAsyncPublish();
            if (task != null) {
                task.run();
            }
        }

        private static byte[] hashAgentJar(Path agentJar, HostDiagRing diag) {
            if (agentJar != null && Files.isRegularFile(agentJar)) {
                try {
                    return TransformCache.hashFile(agentJar);
                } catch (IOException e) {
                    diag.warn("AGENT_JAR_HASH_FAIL", "Failed hashing " + agentJar + ": " + e.getMessage());
                }
            }
            return Blake3.hash(EMPTY_BYTES);
        }

        /** Executes a fast standalone smoke check without requiring a live JVM agent or native library. */
        public static String runSelfTest() {
            Path gameDir = Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath();
            int mcVersion = parseMcVersion(System.getProperty("marrow.mc"));
            NativeBackend backend = NativeBackend.create();
            HostCoreRuntime rt = new HostCoreRuntime(backend, gameDir, mcVersion, true, false, false);
            try {
                // Verify 4096-byte HostFrame header and SPSC ring round-trip.
                if (rt.hostFrame().byteSize() != HostAbi.HOST_FRAME_BYTES) {
                    throw new IllegalStateException("Unexpected HostFrame size: " + rt.hostFrame().byteSize());
                }
                if (rt.hostFrame().getInt(HostAbi.HF_MAGIC) != HostAbi.FRAME_MAGIC) {
                    throw new IllegalStateException("HostFrame magic mismatch");
                }
                byte[] ping = new byte[] { 1, 2, 3, 4 };
                if (!rt.rings().clientEvent.tryPush(ping)) {
                    throw new IllegalStateException("DualSpscRing tryPush failed");
                }
                byte[] pong = rt.rings().clientEvent.tryPop();
                if (!Arrays.equals(ping, pong)) {
                    throw new IllegalStateException("DualSpscRing round-trip mismatch");
                }
                // Exercise basic helpers.
                rt.startupDeduplicator().beginReload();
                int[] a = rt.startupDeduplicator().internIntArray(new int[] { 7, 8 });
                int[] b = rt.startupDeduplicator().internIntArray(new int[] { 7, 8 });
                if (a != b) {
                    throw new IllegalStateException("StartupDeduplicator intern mismatch");
                }
                rt.startupDeduplicator().endReload();
                rt.diagnostics().info("SELF_TEST", "HostCoreAgent self-test passed");
                return rt.toStatusJson();
            } finally {
                rt.shutdown();
            }
        }
    }
}