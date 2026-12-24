package com.marrow.probe;

import java.io.File;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayDeque;
import java.util.function.UnaryOperator;
import java.util.jar.JarFile;

/**
 * Opt-in benchmark-only agent that replaces swapchain drawable acquisition and presentation on
 * {@code FrontendGpuSurface} with a bounded {@code GpuFence} ring, bypassing macOS WindowServer's
 * {@code CAMetalLayer.nextDrawable} refresh cap identically across Metal, Vulkan (MoltenVK), and
 * OpenGL while keeping full GPU rendering and completion.
 *
 * <p>Has zero compile-time dependency on Minecraft/Renderpearl and injects only {@code java.*}
 * class references into {@code FrontendGpuSurface.<init>}, so it works identically under Vanilla,
 * Marrow, and isolating classloaders such as Fabric's {@code KnotClassLoader} with no extra flags.
 *
 * <p>Does NOT call {@code CommandEncoderBackend.submit()} inside {@code blitFromTexture}:
 * {@code Minecraft.renderFrame} submits immediately after {@code blitFromTexture} and before
 * {@code present}. Default {@code inFlight=2} matches vanilla {@code VulkanCommandEncoder} and
 * {@code GlCommandEncoder} ({@code MAX_SUBMITS_IN_FLIGHT = 2}).
 */
public final class OffscreenSurfaceAgent implements ClassFileTransformer {
    public static final int DEFAULT_IN_FLIGHT = 2;
    private static final long FENCE_TIMEOUT_NS = 5_000_000_000L;
    private static final String SELF_BIN = "com.marrow.probe.OffscreenSurfaceAgent";
    private static final String TARGET = "com/mojang/renderpearl/frontend/FrontendGpuSurface";
    private static final String BACKEND_BIN = "com.mojang.renderpearl.backend.api.GpuSurfaceBackend";
    private static final String ENCODER_BIN = "com.mojang.renderpearl.backend.api.CommandEncoderBackend";
    private static final String FENCE_BIN = "com.mojang.renderpearl.api.commands.GpuFence";

    private static final ClassDesc CD_BACKEND = ClassDesc.of(BACKEND_BIN);
    private static final ClassDesc CD_CLASS = ConstantDescs.CD_Class;
    private static final ClassDesc CD_CLASS_LOADER = ClassDesc.of("java.lang.ClassLoader");
    private static final ClassDesc CD_FIELD = ClassDesc.of("java.lang.reflect.Field");
    private static final ClassDesc CD_FUNCTION = ClassDesc.of("java.util.function.Function");
    private static final MethodTypeDesc MTD_FOR_NAME = MethodTypeDesc.of(
        CD_CLASS, ConstantDescs.CD_String, ConstantDescs.CD_boolean, CD_CLASS_LOADER);
    private static final MethodTypeDesc MTD_GET_FIELD = MethodTypeDesc.of(CD_FIELD, ConstantDescs.CD_String);
    private static final MethodTypeDesc MTD_FIELD_GET = MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object);
    private static final MethodTypeDesc MTD_APPLY = MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object);

    private static final int MAX_IN_FLIGHT = parseInFlight(System.getProperty("bench.offscreen.inFlight"));

    /** Bootstrap-visible entry point invoked via {@code Class.forName(..., false, null)} from {@code FrontendGpuSurface.<init>}. */
    public static final UnaryOperator<Object> WRAP = OffscreenSurfaceAgent::wrap;

    private OffscreenSurfaceAgent() {}

    /** Parses {@code bench.offscreen.inFlight}, defaulting to {@link #DEFAULT_IN_FLIGHT} and requiring {@code >= 1}. */
    public static int parseInFlight(String raw) {
        if (raw == null) return DEFAULT_IN_FLIGHT;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return DEFAULT_IN_FLIGHT;
        int v;
        try {
            v = Integer.parseInt(trimmed);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid bench.offscreen.inFlight (expected integer >= 1): " + raw, e);
        }
        if (v < 1) {
            throw new IllegalArgumentException("Invalid bench.offscreen.inFlight (must be >= 1): " + v);
        }
        return v;
    }

    public static void premain(String args, Instrumentation inst) {
        if (MAX_IN_FLIGHT < 1) {
            throw new IllegalArgumentException("Invalid bench.offscreen.inFlight: " + MAX_IN_FLIGHT);
        }
        try {
            CodeSource cs = OffscreenSurfaceAgent.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                File jar = new File(cs.getLocation().toURI());
                if (jar.isFile()) {
                    inst.appendToBootstrapClassLoaderSearch(new JarFile(jar));
                }
            }
            // Eagerly initialize and register the transformer from the bootstrap copy so
            // all nested classes (such as Handler) share the bootstrap classloader with WRAP.
            Class<?> boot = Class.forName(SELF_BIN, true, null);
            boot.getMethod("install", Instrumentation.class).invoke(null, inst);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("[OffscreenSurface] failed to install on bootstrap classloader", t);
        }
    }

    /** Registers the transformer from the bootstrap-loaded copy of this class. */
    public static void install(Instrumentation inst) {
        inst.addTransformer(new OffscreenSurfaceAgent(), true);
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain pd, byte[] buf) {
        return transformClass(name, buf, loader);
    }

    public static void agentmain(String args, Instrumentation inst) {
        premain(args, inst);
    }

    /** Transforms {@code FrontendGpuSurface.<init>} to wrap its {@code backend} field through {@link #WRAP}. */
    public static byte[] transformClass(String name, byte[] buf) {
        return transformClass(name, buf, null);
    }

    /** Transforms {@code FrontendGpuSurface.<init>} using {@code loader} for optional hierarchy resolution. */
    public static byte[] transformClass(String name, byte[] buf, ClassLoader loader) {
        if (!TARGET.equals(name) || buf == null) return null;
        ClassHierarchyResolver chr = ClassHierarchyResolver.defaultResolver();
        if (loader != null) {
            chr = ClassHierarchyResolver.ofResourceParsing(loader).orElse(chr);
        }
        chr = chr.orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object));
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr));
        ClassModel cm = cf.parse(buf);
        for (PoolEntry pe : cm.constantPool()) {
            if (pe instanceof StringEntry se && SELF_BIN.equals(se.stringValue())) {
                return null;
            }
        }
        boolean[] patched = { false };
        byte[] out = cf.transformClass(cm, ClassTransform.transformingMethods(
            mm -> mm.methodName().equalsString("<init>"),
            MethodTransform.transformingCode((cb, el) -> {
                if (el instanceof FieldInstruction fi
                    && fi.opcode() == Opcode.PUTFIELD
                    && fi.name().equalsString("backend")
                    && fi.typeSymbol().equals(CD_BACKEND)) {
                    // Stack: [..., this, inner] -> [..., this, (GpuSurfaceBackend) WRAP.apply(inner)]
                    cb.loadConstant(SELF_BIN);
                    cb.iconst_0();
                    cb.aconst_null();
                    cb.invokestatic(CD_CLASS, "forName", MTD_FOR_NAME);
                    cb.loadConstant("WRAP");
                    cb.invokevirtual(CD_CLASS, "getField", MTD_GET_FIELD);
                    cb.aconst_null();
                    cb.invokevirtual(CD_FIELD, "get", MTD_FIELD_GET);
                    cb.checkcast(CD_FUNCTION);
                    cb.swap();
                    cb.invokeinterface(CD_FUNCTION, "apply", MTD_APPLY);
                    cb.checkcast(CD_BACKEND);
                    patched[0] = true;
                }
                cb.with(el);
            })
        ));
        return patched[0] ? out : null;
    }

    /** Wraps a {@code GpuSurfaceBackend} instance using the configured {@code bench.offscreen.inFlight} depth. */
    public static Object wrap(Object inner) {
        return wrap(inner, MAX_IN_FLIGHT);
    }

    /** Wraps a {@code GpuSurfaceBackend} instance with an explicit {@code maxInFlight >= 1} fence ring depth. */
    public static Object wrap(Object inner, int maxInFlight) {
        if (maxInFlight < 1) {
            throw new IllegalArgumentException("maxInFlight must be >= 1: " + maxInFlight);
        }
        if (inner == null) return null;
        if (Proxy.isProxyClass(inner.getClass()) && Proxy.getInvocationHandler(inner) instanceof Handler) {
            return inner;
        }
        ClassLoader innerCl = inner.getClass().getClassLoader();
        try {
            Class<?> backendIface = findInterface(inner.getClass(), BACKEND_BIN);
            if (backendIface == null) {
                backendIface = Class.forName(BACKEND_BIN, false, innerCl);
            }
            if (!backendIface.isInstance(inner)) {
                throw new IllegalArgumentException(inner.getClass().getName() + " does not implement " + BACKEND_BIN);
            }
            ClassLoader ifaceCl = backendIface.getClassLoader();
            Class<?> encIface = null;
            for (Method m : backendIface.getMethods()) {
                if ("blitFromTexture".equals(m.getName()) && m.getParameterCount() == 2) {
                    encIface = m.getParameterTypes()[0];
                    break;
                }
            }
            if (encIface == null) {
                encIface = Class.forName(ENCODER_BIN, false, ifaceCl);
            }
            Method mCreateFence = encIface.getMethod("createFence");
            Class<?> fenceIface = mCreateFence.getReturnType();
            if (!fenceIface.isInterface()) {
                fenceIface = Class.forName(FENCE_BIN, false, ifaceCl);
            }
            // Resolve MethodHandles on the public interfaces so package-private backend/fence
            // implementations (such as VulkanCommandEncoder$1) remain directly accessible.
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodHandle mhCreateFence = lookup.findVirtual(encIface, "createFence", MethodType.methodType(mCreateFence.getReturnType()))
                .asType(MethodType.methodType(Object.class, Object.class));
            MethodHandle mhAwait = lookup.findVirtual(fenceIface, "awaitCompletion", MethodType.methodType(boolean.class, long.class))
                .asType(MethodType.methodType(boolean.class, Object.class, long.class));
            MethodHandle mhFenceClose = lookup.findVirtual(fenceIface, "close", MethodType.methodType(void.class))
                .asType(MethodType.methodType(void.class, Object.class));
            MethodHandle mhInnerClose = lookup.findVirtual(backendIface, "close", MethodType.methodType(void.class))
                .asType(MethodType.methodType(void.class, Object.class));

            Handler handler = new Handler(inner, maxInFlight, mhCreateFence, mhAwait, mhFenceClose, mhInnerClose);
            Object proxy = Proxy.newProxyInstance(innerCl, new Class<?>[] { backendIface }, handler);
            System.out.println("[OffscreenSurface] wrapped " + inner.getClass().getName() + " inFlight=" + maxInFlight);
            System.out.flush();
            return proxy;
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("[OffscreenSurface] failed to wrap " + inner.getClass().getName(), t);
        }
    }

    private static Class<?> findInterface(Class<?> cls, String targetName) {
        for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
            for (Class<?> iface : cur.getInterfaces()) {
                if (targetName.equals(iface.getName())) return iface;
                Class<?> nested = findInterface(iface, targetName);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static final class Handler implements InvocationHandler {
        private final Object inner;
        private final int maxInFlight;
        private final MethodHandle mhCreateFence;
        private final MethodHandle mhAwait;
        private final MethodHandle mhFenceClose;
        private final MethodHandle mhInnerClose;
        private final ArrayDeque<Object> ring;
        private Object pending;

        Handler(Object inner, int maxInFlight, MethodHandle mhCreateFence, MethodHandle mhAwait,
                MethodHandle mhFenceClose, MethodHandle mhInnerClose) {
            this.inner = inner;
            this.maxInFlight = maxInFlight;
            this.mhCreateFence = mhCreateFence;
            this.mhAwait = mhAwait;
            this.mhFenceClose = mhFenceClose;
            this.mhInnerClose = mhInnerClose;
            this.ring = new ArrayDeque<>(Math.min(maxInFlight + 1, 64));
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                return switch (name) {
                    case "equals" -> Boolean.valueOf(proxy == args[0]);
                    case "hashCode" -> Integer.valueOf(System.identityHashCode(proxy));
                    case "toString" -> "OffscreenSurface[" + inner + ", inFlight=" + maxInFlight + "]";
                    default -> delegate(method, args);
                };
            }
            int argc = args == null ? 0 : args.length;
            if (argc == 0) {
                switch (name) {
                    case "isSuboptimal":
                        return Boolean.FALSE;
                    case "acquireNextTexture":
                        return null;
                    case "present":
                        onPresent();
                        return null;
                    case "close":
                        onClose();
                        return null;
                    default:
                        break;
                }
            } else if (argc == 2 && "blitFromTexture".equals(name)) {
                onBlit(args[0]);
                return null;
            }
            return delegate(method, args);
        }

        private void onBlit(Object enc) throws Throwable {
            // Do NOT call enc.submit() here: Minecraft.renderFrame submits right after
            // blitFromTexture and before present. A duplicate submit forces Vulkan/GL
            // (MAX_SUBMITS_IN_FLIGHT = 2) into synchronous inFlight=1.
            Object f = mhCreateFence.invokeExact(enc);
            if (pending != null) {
                ring.addLast(pending);
            }
            pending = f;
        }

        private void onPresent() throws Throwable {
            if (pending != null) {
                ring.addLast(pending);
                pending = null;
            }
            while (ring.size() >= maxInFlight) {
                Object old = ring.removeFirst();
                try {
                    boolean ok = (boolean) mhAwait.invokeExact(old, FENCE_TIMEOUT_NS);
                    if (!ok) {
                        throw new IllegalStateException("OFFSCREEN_FENCE_NOT_SIGNALED");
                    }
                } finally {
                    mhFenceClose.invokeExact(old);
                }
            }
        }

        private void onClose() throws Throwable {
            if (pending != null) {
                ring.addLast(pending);
                pending = null;
            }
            while (!ring.isEmpty()) {
                Object f = ring.removeFirst();
                try {
                    boolean ignored = (boolean) mhAwait.invokeExact(f, FENCE_TIMEOUT_NS);
                } catch (Throwable ignored) {}
                try {
                    mhFenceClose.invokeExact(f);
                } catch (Throwable ignored) {}
            }
            mhInnerClose.invokeExact(inner);
        }

        private Object delegate(Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(inner, args);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                throw cause != null ? cause : e;
            }
        }
    }
}
