package com.marrow.mc264.metal;

import com.mojang.renderpearl.api.device.GpuBackend;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;

/**
 * Minimal JDK 25 {@link ClassFile} hook that selects {@link MetalBackend} in
 * {@code net.minecraft.client.PreferredGraphicsApi.getBackendsToTry()}.
 *
 * <p>When {@code PreferredGraphicsApi.DEFAULT} is selected, returns only {@link MetalBackend}
 * and never silently falls back to OpenGL or MoltenVK. When a user explicitly selects
 * {@code OPENGL} or {@code VULKAN} via {@code --graphicsBackend} (or via {@code options.txt}
 * in auto-enabled mode), the original backend list is preserved.
 */
public final class MetalBackendAgent {
    private static final String TARGET = "net/minecraft/client/PreferredGraphicsApi";
    private static final ClassDesc CD_SELF = ClassDesc.of("com.marrow.mc264.metal.MetalBackendAgent");
    private static final MethodTypeDesc MTD_SHOULD_USE = MethodTypeDesc.ofDescriptor("(Ljava/lang/Enum;)Z");
    private static final MethodTypeDesc MTD_BACKENDS = MethodTypeDesc.ofDescriptor(
        "()[Lcom/mojang/renderpearl/api/device/GpuBackend;");

    private static volatile boolean autoMode;

    private MetalBackendAgent() {}

    public static void premain(String args, Instrumentation inst) {
        autoMode = "auto".equalsIgnoreCase(args);
        inst.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String className, Class<?> cls, ProtectionDomain pd, byte[] buf) {
                if (!TARGET.equals(className) || buf == null) return null;
                return patchPreferredGraphicsApi(buf, loader);
            }
        }, false);
    }

    /**
     * Returns {@code true} when {@link MetalBackend} should replace the backend list for {@code api}.
     */
    public static boolean shouldUseMetal(Enum<?> api) {
        String prop = System.getProperty("marrow.metal");
        if ("false".equalsIgnoreCase(prop)) return false;
        if (api == null || "DEFAULT".equals(api.name())) return true;
        // Never override an explicit --graphicsBackend OPENGL/VULKAN launch argument.
        if (hasExplicitGraphicsBackendArg()) return false;
        // In auto mode, also honor explicit preferredGraphicsBackend:opengl/vulkan in options.txt.
        return !autoMode && "true".equalsIgnoreCase(prop);
    }

    private static boolean hasExplicitGraphicsBackendArg() {
        String cmd = System.getProperty("sun.java.command", "");
        if (cmd.contains("--graphicsBackend")) return true;
        try {
            String[] args = ProcessHandle.current().info().arguments().orElse(null);
            if (args != null) {
                for (String a : args) {
                    if ("--graphicsBackend".equals(a) || a.startsWith("--graphicsBackend=")) {
                        return true;
                    }
                }
            }
        } catch (SecurityException ignored) {
            // Fall back to sun.java.command only.
        }
        return false;
    }

    /** Returns the single-element {@link MetalBackend} array used by the patched method. */
    public static GpuBackend[] metalOnlyBackends() {
        return new GpuBackend[] { new MetalBackend() };
    }

    /** Rewrites {@code PreferredGraphicsApi.getBackendsToTry()} to select {@link MetalBackend} when enabled. */
    public static byte[] patchPreferredGraphicsApi(byte[] bytes) {
        return patchPreferredGraphicsApi(bytes, MetalBackendAgent.class.getClassLoader());
    }

    /** Rewrites {@code PreferredGraphicsApi.getBackendsToTry()} using {@code loader} for offline stack-map resolution. */
    public static byte[] patchPreferredGraphicsApi(byte[] bytes, ClassLoader loader) {
        ClassHierarchyResolver resolver = loader != null
            ? ClassHierarchyResolver.ofResourceParsing(loader).orElse(ClassHierarchyResolver.defaultResolver())
            : ClassHierarchyResolver.defaultResolver();
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
        ClassModel cm = cf.parse(bytes);
        CodeTransform prepend = new CodeTransform() {
            @Override
            public void atStart(CodeBuilder cb) {
                Label keepOriginal = cb.newLabel();
                cb.aload(0);
                cb.invokestatic(CD_SELF, "shouldUseMetal", MTD_SHOULD_USE);
                cb.ifeq(keepOriginal);
                cb.invokestatic(CD_SELF, "metalOnlyBackends", MTD_BACKENDS);
                cb.areturn();
                cb.labelBinding(keepOriginal);
            }

            @Override
            public void accept(CodeBuilder cb, CodeElement element) {
                cb.with(element);
            }
        };
        return cf.transformClass(cm, ClassTransform.transformingMethodBodies(
            (MethodModel mm) -> "getBackendsToTry".equals(mm.methodName().stringValue())
                && "()[Lcom/mojang/renderpearl/api/device/GpuBackend;".equals(mm.methodType().stringValue()),
            prepend
        ));
    }
}
