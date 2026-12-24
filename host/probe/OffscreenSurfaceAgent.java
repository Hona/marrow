package com.marrow.probe;

import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.device.SurfaceException;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.GpuSurfaceBackend;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayDeque;
import java.util.Collection;

/**
 * Opt-in benchmark-only agent that replaces swapchain drawable acquisition/present on
 * {@code FrontendGpuSurface} with a 3-frame-in-flight {@link GpuFence} ring, bypassing
 * macOS 27.0.1 WindowServer's {@code CAMetalLayer.nextDrawable} 60/120 Hz cap identically
 * across Metal, Vulkan (MoltenVK), and OpenGL while keeping full GPU rendering and completion.
 */
public final class OffscreenSurfaceAgent {
    private static final int MAX_IN_FLIGHT = Integer.getInteger("bench.offscreen.inFlight", 3);
    private static final String TARGET = "com/mojang/renderpearl/frontend/FrontendGpuSurface";
    private static final ClassDesc SELF = ClassDesc.of("com.marrow.probe.OffscreenSurfaceAgent");
    private static final ClassDesc BACKEND = ClassDesc.of("com.mojang.renderpearl.backend.api.GpuSurfaceBackend");

    public static void premain(String args, Instrumentation inst) {
        inst.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain pd, byte[] buf) {
                if (!TARGET.equals(name)) return null;
                ClassFile cf = ClassFile.of();
                ClassModel cm = cf.parse(buf);
                return cf.transformClass(cm, ClassTransform.transformingMethods(
                    mm -> mm.methodName().equalsString("<init>"),
                    MethodTransform.transformingCode((cb, el) -> {
                        if (el instanceof FieldInstruction fi
                            && fi.opcode() == Opcode.PUTFIELD
                            && fi.name().equalsString("backend")) {
                            cb.invokestatic(SELF, "wrap", MethodTypeDesc.of(BACKEND, BACKEND));
                        }
                        cb.with(el);
                    })
                ));
            }
        });
    }

    public static GpuSurfaceBackend wrap(GpuSurfaceBackend inner) {
        return inner instanceof Wrapper ? inner : new Wrapper(inner);
    }

    private static final class Wrapper implements GpuSurfaceBackend {
        private final GpuSurfaceBackend inner;
        private final ArrayDeque<GpuFence> ring = new ArrayDeque<>(MAX_IN_FLIGHT + 1);
        private GpuFence pending;

        Wrapper(GpuSurfaceBackend inner) { this.inner = inner; }

        @Override public boolean isDXGI() { return inner.isDXGI(); }
        @Override public void configure(GpuSurface.Configuration cfg) throws SurfaceException { inner.configure(cfg); }
        @Override public boolean isSuboptimal() { return false; }
        @Override public Collection<GpuSurface.PresentMode> supportedPresentModes() { return inner.supportedPresentModes(); }
        @Override public void acquireNextTexture() {}

        @Override public void blitFromTexture(CommandEncoderBackend enc, GpuTextureView view) {
            GpuFence f = enc.createFence();
            enc.submit();
            if (pending != null) {
                ring.addLast(pending);
            }
            pending = f;
        }

        @Override public void present() {
            if (pending != null) {
                ring.addLast(pending);
                pending = null;
            }
            while (ring.size() >= MAX_IN_FLIGHT) {
                GpuFence old = ring.removeFirst();
                try {
                    if (!old.awaitCompletion(5_000_000_000L)) throw new IllegalStateException("OFFSCREEN_FENCE_NOT_SIGNALED");
                } finally {
                    old.close();
                }
            }
        }

        @Override public void close() {
            if (pending != null) { ring.addLast(pending); pending = null; }
            while (!ring.isEmpty()) {
                GpuFence f = ring.removeFirst();
                try { f.awaitCompletion(5_000_000_000L); } catch (Throwable ignored) {}
                try { f.close(); } catch (Throwable ignored) {}
            }
            inner.close();
        }
    }
}