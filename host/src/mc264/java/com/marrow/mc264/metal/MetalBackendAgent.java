package com.marrow.mc264.metal;

import com.mojang.renderpearl.api.device.GpuBackend;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeModel;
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
 * <p>Never silently falls back to OpenGL or MoltenVK.
 */
public final class MetalBackendAgent {
    private static final String TARGET = "net/minecraft/client/PreferredGraphicsApi";
    private static final ClassDesc CD_SELF = ClassDesc.of("com.marrow.mc264.metal.MetalBackendAgent");
    private static final MethodTypeDesc MTD_BACKENDS = MethodTypeDesc.ofDescriptor(
        "()[Lcom/mojang/renderpearl/api/device/GpuBackend;");

    private MetalBackendAgent() {}

    public static void premain(String args, Instrumentation inst) {
        inst.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String className, Class<?> cls, ProtectionDomain pd, byte[] buf) {
                if (!TARGET.equals(className) || buf == null) return null;
                return patchPreferredGraphicsApi(buf);
            }
        }, false);
    }

    /** Returns the single-element {@link MetalBackend} array used by the patched method. */
    public static GpuBackend[] metalOnlyBackends() {
        return new GpuBackend[] { new MetalBackend() };
    }

    /** Rewrites {@code PreferredGraphicsApi.getBackendsToTry()} to return {@link #metalOnlyBackends()}. */
    public static byte[] patchPreferredGraphicsApi(byte[] bytes) {
        ClassFile cf = ClassFile.of();
        ClassModel cm = cf.parse(bytes);
        return cf.transformClass(cm, ClassTransform.transformingMethods(
            (MethodModel mm) -> "getBackendsToTry".equals(mm.methodName().stringValue())
                && "()[Lcom/mojang/renderpearl/api/device/GpuBackend;".equals(mm.methodType().stringValue()),
            (mb, me) -> {
                if (me instanceof CodeModel) {
                    mb.withCode(cb -> {
                        cb.invokestatic(CD_SELF, "metalOnlyBackends", MTD_BACKENDS);
                        cb.areturn();
                    });
                } else {
                    mb.with(me);
                }
            }
        ));
    }
}