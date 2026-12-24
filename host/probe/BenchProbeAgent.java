package com.marrow.probe;

import java.io.*;
import java.lang.instrument.*;
import java.lang.invoke.*;
import java.lang.reflect.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.ObjIntConsumer;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/** Neutral, read-only frame-timer javaagent matching tests/bench/bench_ab.ts (Java 8, 21, 25). */
public final class BenchProbeAgent {
    private static final String HOOK_BIN = "com.marrow.probe.BenchProbeAgent$Hook", HOOK_INT = "com/marrow/probe/BenchProbeAgent$Hook";
    private static final String RENDERPEARL_SURFACE = "com/mojang/renderpearl/frontend/FrontendGpuSurface";
    private static final int GLFW_FOCUSED = 0x00020001, GLFW_VISIBLE = 0x00020004, GLFW_AUTO_ICONIFY = 0x00020006, GLFW_FOCUS_ON_SHOW = 0x0002000C;
    static final long SDL_WINDOW_FULLSCREEN = 0x0000000000000001L;
    static final long SDL_WINDOW_HIDDEN = 0x0000000000000008L;
    static final long SDL_WINDOW_BORDERLESS = 0x0000000000000010L;
    static final long SDL_WINDOW_RESIZABLE = 0x0000000000000020L;
    static final long SDL_WINDOW_MAXIMIZED = 0x0000000000000080L;
    static final long SDL_WINDOW_MOUSE_GRABBED = 0x0000000000000100L;
    static final long SDL_WINDOW_ALWAYS_ON_TOP = 0x0000000000010000L;
    static final long SDL_WINDOW_KEYBOARD_GRABBED = 0x0000000000100000L;
    static final long SDL_WINDOW_NOT_FOCUSABLE = 0x0000000080000000L;
    static final long SDL_WINDOW_HEADLESS_SET_MASK = SDL_WINDOW_HIDDEN | SDL_WINDOW_BORDERLESS | SDL_WINDOW_NOT_FOCUSABLE;
    static final long SDL_WINDOW_HEADLESS_CLEAR_MASK = SDL_WINDOW_FULLSCREEN
        | SDL_WINDOW_RESIZABLE
        | SDL_WINDOW_MAXIMIZED
        | SDL_WINDOW_MOUSE_GRABBED
        | SDL_WINDOW_KEYBOARD_GRABBED
        | SDL_WINDOW_ALWAYS_ON_TOP;
    private static final byte[] STUB_RET_TRUE = { 0x04, (byte) 0xAC };
    private static final byte[] STUB_RET_VOID = { (byte) 0xB1 };
    private static final String[][] SDL_VIDEO_SUPPRESS_TRUE = {
        { "SDL_ShowWindow", "(J)Z" },
        { "SDL_RaiseWindow", "(J)Z" },
        { "SDL_RestoreWindow", "(J)Z" },
        { "SDL_MaximizeWindow", "(J)Z" },
        { "SDL_FlashWindow", "(JI)Z" },
        { "SDL_SetWindowMouseGrab", "(JZ)Z" },
        { "SDL_SetWindowKeyboardGrab", "(JZ)Z" },
        { "SDL_SetWindowFullscreen", "(JZ)Z" },
        { "SDL_SetWindowFocusable", "(JZ)Z" },
        { "SDL_SetWindowAlwaysOnTop", "(JZ)Z" },
        { "SDL_SetWindowFullscreenMode", "(JLorg/lwjgl/sdl/SDL_DisplayMode;)Z" },
        { "nSDL_SetWindowFullscreenMode", "(JJ)Z" },
        { "SDL_ShowWindowSystemMenu", "(JII)Z" }
    };
    private static final String[][] SDL_MOUSE_SUPPRESS_TRUE = {
        { "SDL_WarpMouseGlobal", "(FF)Z" },
        { "SDL_SetWindowRelativeMouseMode", "(JZ)Z" },
        { "SDL_CaptureMouse", "(Z)Z" },
        { "SDL_HideCursor", "()Z" },
        { "SDL_ShowCursor", "()Z" },
        { "SDL_SetCursor", "(J)Z" }
    };
    private static Class<?> hookClass;
    private static Method mSetSwap, mSetGl, mSetMc, mSetEarly, mSetRenderpearl;
    private BenchProbeAgent() {}

    public static void premain(String args, Instrumentation inst) {
        try {
            CodeSource cs = BenchProbeAgent.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                File jar = new File(cs.getLocation().toURI());
                if (jar.isFile()) inst.appendToBootstrapClassLoaderSearch(new JarFile(jar));
            }
            hookClass = Class.forName(HOOK_BIN, true, null);
            hookClass.getMethod("init").invoke(null);
            mSetSwap = hookClass.getMethod("setSwapLoader", ClassLoader.class);
            mSetGl = hookClass.getMethod("setGlLoader", ClassLoader.class);
            mSetMc = hookClass.getMethod("setMc", String.class, ClassLoader.class);
            mSetEarly = hookClass.getMethod("markEarlyDisplay");
            mSetRenderpearl = hookClass.getMethod("markRenderpearlSeen");
            inst.addTransformer((ClassFileTransformer) Proxy.newProxyInstance(
                BenchProbeAgent.class.getClassLoader(), new Class<?>[] { ClassFileTransformer.class },
                (p, m, a) -> "transform".equals(m.getName())
                    ? (a.length == 6 ? onTransform(inst, a[0], (ClassLoader) a[1], (String) a[2], (byte[]) a[5])
                                     : onTransform(inst, null, (ClassLoader) a[0], (String) a[1], (byte[]) a[4]))
                    : "equals".equals(m.getName()) ? Boolean.valueOf(p == a[0])
                    : "hashCode".equals(m.getName()) ? Integer.valueOf(System.identityHashCode(p)) : "BenchProbe"), false);
        } catch (Throwable t) { System.err.println("[BenchProbe] premain failed: " + t); }
    }
    public static void agentmain(String args, Instrumentation inst) { premain(args, inst); }

    static boolean isHeadless() {
        return Boolean.getBoolean("marrow.headless")
            || Boolean.getBoolean("marrow.probe.headless")
            || "1".equals(System.getenv("MARROW_HEADLESS"));
    }

    public static byte[] transformClass(String name, byte[] buf) {
        if ("org/lwjgl/glfw/GLFW".equals(name)) {
            byte[] out = patchStatic(buf, "glfwSwapBuffers", "(J)V", "onGlfw");
            if (isHeadless()) {
                byte[] base = out != null ? out : buf;
                byte[] h1 = patchGlfwCreateWindowHeadless(base, "(IILjava/lang/CharSequence;JJ)J", "cs");
                if (h1 != null) { out = h1; base = h1; }
                byte[] h2 = patchGlfwCreateWindowHeadless(base, "(IILjava/nio/ByteBuffer;JJ)J", "bb");
                if (h2 != null) { out = h2; }
            }
            return out;
        }
        if ("org/lwjgl/sdl/SDLVideo".equals(name)) {
            byte[] out = patchStaticLongBool(buf, "SDL_GL_SwapWindow", "ON_SDL");
            if (isHeadless()) {
                byte[] base = out != null ? out : buf;
                byte[] h = patchSdlCreateWindowHeadless(base, "(Ljava/lang/CharSequence;IIJ)J", "cs");
                if (h != null) { out = h; base = h; }
                h = patchSdlCreateWindowHeadless(base, "(Ljava/nio/ByteBuffer;IIJ)J", "bb");
                if (h != null) { out = h; base = h; }
                h = patchSdlCreateWindowHeadless(base, "nSDL_CreateWindow", "(JIIJ)J", "raw");
                if (h != null) { out = h; base = h; }
                h = patchSdlCreateWindowWithPropertiesHeadless(base);
                if (h != null) { out = h; base = h; }
                for (int i = 0; i < SDL_VIDEO_SUPPRESS_TRUE.length; i++) {
                    h = patchStaticStub(base, SDL_VIDEO_SUPPRESS_TRUE[i][0], SDL_VIDEO_SUPPRESS_TRUE[i][1], STUB_RET_TRUE, 1);
                    if (h != null) { out = h; base = h; }
                }
            }
            return out;
        }
        if ("org/lwjgl/sdl/SDLMouse".equals(name)) {
            if (!isHeadless()) return null;
            byte[] out = null, base = buf;
            byte[] h = patchStaticStub(base, "SDL_WarpMouseInWindow", "(JFF)V", STUB_RET_VOID, 0);
            if (h != null) { out = h; base = h; }
            for (int i = 0; i < SDL_MOUSE_SUPPRESS_TRUE.length; i++) {
                h = patchStaticStub(base, SDL_MOUSE_SUPPRESS_TRUE[i][0], SDL_MOUSE_SUPPRESS_TRUE[i][1], STUB_RET_TRUE, 1);
                if (h != null) { out = h; base = h; }
            }
            return out;
        }
        if ("org/lwjgl/sdl/SDLMessageBox".equals(name)) {
            return isHeadless() ? patchSdlMessageBoxHeadless(buf) : null;
        }
        if (RENDERPEARL_SURFACE.equals(name)) {
            byte[] out = patchInstanceVoid(buf, "present", "ON_PRESENT");
            byte[] base = out != null ? out : buf;
            byte[] b2 = patchInstanceTwoRefVoid(
                base, "blitFromTexture",
                "(Lcom/mojang/renderpearl/api/commands/CommandEncoder;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V",
                "ON_BLIT");
            if (b2 != null) out = b2;
            return out;
        }
        return "org/lwjgl/opengl/Display".equals(name) ? patchStatic(buf, "swapBuffers", "()V", "onDisplay") : null;
    }
    /** Returns true when internalName identifies a supported Minecraft client entry class. */
    public static boolean isMinecraftClass(String name) {
        return "net/minecraft/client/Minecraft".equals(name)
            || "net/minecraft/class_310".equals(name)
            || "fgo".equals(name)
            || "bao".equals(name);
    }
    private static byte[] onTransform(Instrumentation inst, Object mod, ClassLoader cl, String name, byte[] buf) {
        if (name == null || buf == null) return null;
        if (name.startsWith("net/neoforged/fml/earlydisplay/") || name.startsWith("net/minecraftforge/fml/earlydisplay/")) {
            call(mSetEarly);
            return null;
        }
        if ("org/lwjgl/opengl/GL11".equals(name)) { call(mSetGl, cl); return null; }
        if (isMinecraftClass(name)) {
            boolean openMc = "net/minecraft/client/Minecraft".equals(name) || "net/minecraft/class_310".equals(name);
            openModule(inst, mod, hookClass, openMc);
            call(mSetMc, name.replace('/', '.'), cl);
            return null;
        }
        byte[] out = transformClass(name, buf);
        if (out != null) {
            openModule(inst, mod, hookClass, false);
            if (RENDERPEARL_SURFACE.equals(name)) call(mSetRenderpearl);
            if (!"org/lwjgl/sdl/SDLMouse".equals(name) && !"org/lwjgl/sdl/SDLMessageBox".equals(name)) {
                call(mSetSwap, cl);
            }
        }
        return out;
    }
    private static void call(Method m, Object... a) {
        try { if (m != null) m.invoke(null, a); } catch (Throwable t) { System.err.println("[BenchProbe] hook call failed: " + t); }
    }
    private static void openModule(Instrumentation inst, Object mod, Class<?> target, boolean openMc) {
        if (inst == null || mod == null || target == null) return;
        try {
            Class<?> modCls = mod.getClass();
            if (!((Boolean) modCls.getMethod("isNamed").invoke(mod)).booleanValue()) return;
            Set<?> reads = Collections.singleton(Class.class.getMethod("getModule").invoke(target));
            Map<?, ?> empty = Collections.emptyMap();
            Map<String, Set<?>> opens = emptyMapStrSet();
            if (openMc) {
                Set<?> pkgs = (Set<?>) modCls.getMethod("getPackages").invoke(mod);
                if (pkgs != null && (pkgs.contains("net.minecraft.client")
                    || pkgs.contains("net.minecraft.client.renderer")
                    || pkgs.contains("net.minecraft"))) {
                    opens = new HashMap<String, Set<?>>();
                    if (pkgs.contains("net.minecraft.client")) opens.put("net.minecraft.client", reads);
                    if (pkgs.contains("net.minecraft.client.renderer")) opens.put("net.minecraft.client.renderer", reads);
                    if (pkgs.contains("net.minecraft")) opens.put("net.minecraft", reads);
                }
            }
            Instrumentation.class.getMethod("redefineModule", modCls, Set.class, Map.class, Map.class, Set.class, Map.class)
                .invoke(inst, mod, reads, opens, opens, Collections.emptySet(), empty);
        } catch (Throwable t) { System.err.println("[BenchProbe] openModule failed: " + t); }
    }
    private static Map<String, Set<?>> emptyMapStrSet() { return Collections.emptyMap(); }

    /** Renames a static method to $$probe$<name> and adds a branchless wrapper calling Hook.<hook>. */
    public static byte[] patchStatic(byte[] b, String name, String desc, String hook) {
        boolean isJZ = "(J)Z".equals(desc), hasLong = "(J)V".equals(desc) || isJZ;
        if (b == null || b.length < 24 || (!hasLong && !"()V".equals(desc)) || i4(b, 0) != 0xCAFEBABE) return null;
        try {
            int cpCount = u2(b, 8), p = 10, ni = 0, di = 0, ci = 0, ei = 0;
            String renamed = "$$probe$" + name;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 64) {
                        String s = new String(b, p, len, StandardCharsets.ISO_8859_1);
                        if (renamed.equals(s)) return null;
                        if (ni == 0 && name.equals(s)) ni = i; else if (di == 0 && desc.equals(s)) di = i;
                        else if (ci == 0 && "Code".equals(s)) ci = i; else if (ei == 0 && "Exceptions".equals(s)) ei = i;
                    }
                    p += len;
                } else if (tag == 5 || tag == 6) { p += 8; i++; }
                else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) p += 4;
                else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) p += 2;
                else if (tag == 15) p += 3; else return null;
            }
            if (ni == 0 || di == 0 || ci == 0 || cpCount + 9 >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p, thisCls = u2(b, p + 2); p += 6; p += u2(b, p) * 2 + 2;
            int fc = u2(b, p); p += 2; for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p), mStart = p + 2, ts = -1, te = -1, ta = 0, tac = 0; p = mStart;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0x0008) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int base = cpCount, oRef = base + 2, hRef = base + 8, oAc = 0, wAc = 0, ap = ts + 8;
            byte[] code = hasLong
                ? new byte[] { 0x1e, (byte) 0xb8, (byte) (oRef >>> 8), (byte) oRef, 0x1e, (byte) 0xb8, (byte) (hRef >>> 8), (byte) hRef, (byte) (isJZ ? 0xac : 0xb1) }
                : new byte[] { (byte) 0xb8, (byte) (oRef >>> 8), (byte) oRef, (byte) 0xb8, (byte) (hRef >>> 8), (byte) hRef, (byte) 0xb1 };
            ByteArrayOutputStream oA = new ByteArrayOutputStream(), wA = new ByteArrayOutputStream(), out = new ByteArrayOutputStream(b.length + 256);
            for (int i = 0; i < tac; i++, ap += 6 + i4(b, ap + 2)) {
                int an = u2(b, ap), al = 6 + i4(b, ap + 2);
                if (an == ci || an == ei) { oA.write(b, ap, al); oAc++; }
                if (an != ci) { wA.write(b, ap, al); wAc++; }
            }
            DataOutputStream d = new DataOutputStream(out);
            d.write(b, 0, 8); d.writeShort(cpCount + 9); d.write(b, 10, cpEnd - 10);
            d.writeByte(1); d.writeUTF(renamed); d.writeByte(12); d.writeShort(base); d.writeShort(di); d.writeByte(10); d.writeShort(thisCls); d.writeShort(base + 1);
            d.writeByte(1); d.writeUTF(HOOK_INT); d.writeByte(7); d.writeShort(base + 3);
            d.writeByte(1); d.writeUTF(hook); d.writeByte(1); d.writeUTF(hasLong ? "(J)V" : "()V");
            d.writeByte(12); d.writeShort(base + 5); d.writeShort(base + 6); d.writeByte(10); d.writeShort(base + 4); d.writeShort(base + 7);
            d.write(b, cpEnd, mcPos - cpEnd); d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt(12 + code.length); d.writeShort(isJZ ? 3 : hasLong ? 2 : 0); d.writeShort(hasLong ? 2 : 0);
            d.writeInt(code.length); d.write(code); d.writeInt(0); d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchStatic failed for " + name + ": " + t);
            return null;
        }
    }
    /** Renames a static GLFW.glfwCreateWindow overload and adds a branchless wrapper setting headless hints first. */
    public static byte[] patchGlfwCreateWindowHeadless(byte[] b, String desc, String suffix) {
        boolean okDesc = "(IILjava/lang/CharSequence;JJ)J".equals(desc) || "(IILjava/nio/ByteBuffer;JJ)J".equals(desc);
        if (b == null || b.length < 24 || !okDesc || suffix == null || suffix.isEmpty() || i4(b, 0) != 0xCAFEBABE) return null;
        try {
            int cpCount = u2(b, 8), p = 10, ni = 0, di = 0, ci = 0, ei = 0, hni = 0, hdi = 0;
            String renamed = "$$probe$glfwCreateWindow$" + suffix;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 64) {
                        String s = new String(b, p, len, StandardCharsets.ISO_8859_1);
                        if (renamed.equals(s)) return null;
                        if (ni == 0 && "glfwCreateWindow".equals(s)) ni = i;
                        else if (di == 0 && desc.equals(s)) di = i;
                        else if (ci == 0 && "Code".equals(s)) ci = i;
                        else if (ei == 0 && "Exceptions".equals(s)) ei = i;
                        else if (hni == 0 && "glfwWindowHint".equals(s)) hni = i;
                        else if (hdi == 0 && "(II)V".equals(s)) hdi = i;
                    }
                    p += len;
                } else if (tag == 5 || tag == 6) { p += 8; i++; }
                else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) p += 4;
                else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) p += 2;
                else if (tag == 15) p += 3; else return null;
            }
            if (ni == 0 || di == 0 || ci == 0 || hni == 0 || hdi == 0 || cpCount + 9 >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p, thisCls = u2(b, p + 2); p += 6; p += u2(b, p) * 2 + 2;
            int fc = u2(b, p); p += 2; for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p), mStart = p + 2, ts = -1, te = -1, ta = 0, tac = 0; p = mStart;
            boolean hasHint = false;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0x0008 && ts < 0) { ts = ms; te = p; ta = ma; tac = ac; }
                if (mn == hni && md == hdi && (ma & 0x0408) == 0x0008) { hasHint = true; }
                if (ts >= 0 && hasHint) break;
            }
            if (ts < 0 || !hasHint) return null;
            int base = cpCount, oRef = base + 2, hRef = base + 4, oAc = 0, wAc = 0, ap = ts + 8;
            byte[] code = new byte[] {
                0x13, (byte) ((base + 5) >>> 8), (byte) (base + 5), 0x03, (byte) 0xB8, (byte) (hRef >>> 8), (byte) hRef,
                0x13, (byte) ((base + 6) >>> 8), (byte) (base + 6), 0x03, (byte) 0xB8, (byte) (hRef >>> 8), (byte) hRef,
                0x13, (byte) ((base + 7) >>> 8), (byte) (base + 7), 0x03, (byte) 0xB8, (byte) (hRef >>> 8), (byte) hRef,
                0x13, (byte) ((base + 8) >>> 8), (byte) (base + 8), 0x03, (byte) 0xB8, (byte) (hRef >>> 8), (byte) hRef,
                0x1A, 0x1B, 0x2C, 0x21, 0x16, 0x05,
                (byte) 0xB8, (byte) (oRef >>> 8), (byte) oRef,
                (byte) 0xAD
            };
            ByteArrayOutputStream oA = new ByteArrayOutputStream(), wA = new ByteArrayOutputStream(), out = new ByteArrayOutputStream(b.length + 256);
            for (int i = 0; i < tac; i++, ap += 6 + i4(b, ap + 2)) {
                int an = u2(b, ap), al = 6 + i4(b, ap + 2);
                if (an == ci || an == ei) { oA.write(b, ap, al); oAc++; }
                if (an != ci) { wA.write(b, ap, al); wAc++; }
            }
            DataOutputStream d = new DataOutputStream(out);
            d.write(b, 0, 8); d.writeShort(cpCount + 9); d.write(b, 10, cpEnd - 10);
            d.writeByte(1); d.writeUTF(renamed);
            d.writeByte(12); d.writeShort(base); d.writeShort(di);
            d.writeByte(10); d.writeShort(thisCls); d.writeShort(base + 1);
            d.writeByte(12); d.writeShort(hni); d.writeShort(hdi);
            d.writeByte(10); d.writeShort(thisCls); d.writeShort(base + 3);
            d.writeByte(3); d.writeInt(GLFW_VISIBLE);
            d.writeByte(3); d.writeInt(GLFW_FOCUSED);
            d.writeByte(3); d.writeInt(GLFW_FOCUS_ON_SHOW);
            d.writeByte(3); d.writeInt(GLFW_AUTO_ICONIFY);
            d.write(b, cpEnd, mcPos - cpEnd); d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt(12 + code.length); d.writeShort(7); d.writeShort(7);
            d.writeInt(code.length); d.write(code); d.writeInt(0); d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchGlfwCreateWindowHeadless failed for " + desc + ": " + t);
            return null;
        }
    }
    /**
     * Renames a non-static ()V method to $$probe$<name> and adds a wrapper invoking the cached
     * bootstrap {@code Hook.<hookField>} {@link Consumer} with {@code this}. Emits only
     * {@code java.*} class references so isolating classloaders (e.g. KnotClassLoader) succeed.
     */
    public static byte[] patchInstanceVoid(byte[] b, String name, String hookField) {
        return patchInstanceConsumer(b, name, "()V", false, hookField);
    }
    /**
     * Renames a non-static (L...;L...;)V method to $$probe$<name> and adds a wrapper invoking the
     * cached bootstrap {@code Hook.<hookField>} {@link Consumer} with {@code arg2}. Emits only
     * {@code java.*} class references so isolating classloaders (e.g. KnotClassLoader) succeed.
     */
    public static byte[] patchInstanceTwoRefVoid(byte[] b, String name, String desc, String hookField) {
        return patchInstanceConsumer(b, name, desc, true, hookField);
    }
    private static byte[] patchInstanceConsumer(byte[] b, String name, String desc, boolean passArg2, String hookField) {
        if (b == null || b.length < 24 || name == null || desc == null || hookField == null || i4(b, 0) != 0xCAFEBABE) return null;
        try {
            int major = u2(b, 6), cpCount = u2(b, 8), p = 10, ni = 0, di = 0, ci = 0, ei = 0, si = 0;
            String renamed = "$$probe$" + name, fieldName = "$$probe$c$" + name;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 160) {
                        String s = new String(b, p, len, StandardCharsets.ISO_8859_1);
                        if (renamed.equals(s) || fieldName.equals(s)) return null;
                        if (ni == 0 && name.equals(s)) ni = i;
                        else if (di == 0 && desc.equals(s)) di = i;
                        else if (ci == 0 && "Code".equals(s)) ci = i;
                        else if (ei == 0 && "Exceptions".equals(s)) ei = i;
                        else if (si == 0 && "StackMapTable".equals(s)) si = i;
                    }
                    p += len;
                } else if (tag == 5 || tag == 6) { p += 8; i++; }
                else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) p += 4;
                else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) p += 2;
                else if (tag == 15) p += 3; else return null;
            }
            boolean emitSmt = major >= 50;
            int cpAdd = (emitSmt && si == 0) ? 34 : 33;
            if (ni == 0 || di == 0 || ci == 0 || cpCount + cpAdd >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p, thisCls = u2(b, p + 2); p += 6; p += u2(b, p) * 2 + 2;
            int fcPos = p, fc = u2(b, p), fStart = p + 2; p = fStart;
            for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p), mStart = p + 2, ts = -1, te = -1, ta = 0, tac = 0; p = mStart;
            if (fc >= 0xFFFF || mCount >= 0xFFFF) return null;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int base = cpCount;
            int oRef = base + 2, fRef = base + 6, cConsumer = base + 8, mAccept = base + 12;
            int sHookBin = base + 14, sHookField = base + 16;
            int mForName = base + 22, mGetField = base + 26, mFieldGet = base + 32;
            int smtIdx = si != 0 ? si : (base + 33);
            int k = passArg2 ? 6 : 4;
            byte[] code = new byte[k + 40];
            int c = 0;
            code[c++] = 0x2A;
            if (passArg2) { code[c++] = 0x2B; code[c++] = 0x2C; }
            code[c++] = (byte) 0xB7; code[c++] = (byte) (oRef >>> 8); code[c++] = (byte) oRef;
            // Lazy-load and cache bootstrap Hook.<hookField> Consumer using only java.* classes.
            code[c++] = (byte) 0xB2; code[c++] = (byte) (fRef >>> 8); code[c++] = (byte) fRef;
            code[c++] = 0x59; // dup
            code[c++] = (byte) 0xC7; code[c++] = 0x00; code[c++] = 0x1D; // ifnonnull -> k + 33
            code[c++] = 0x57; // pop
            code[c++] = 0x13; code[c++] = (byte) (sHookBin >>> 8); code[c++] = (byte) sHookBin;
            code[c++] = 0x03; // iconst_0
            code[c++] = 0x01; // aconst_null (bootstrap classloader)
            code[c++] = (byte) 0xB8; code[c++] = (byte) (mForName >>> 8); code[c++] = (byte) mForName;
            code[c++] = 0x13; code[c++] = (byte) (sHookField >>> 8); code[c++] = (byte) sHookField;
            code[c++] = (byte) 0xB6; code[c++] = (byte) (mGetField >>> 8); code[c++] = (byte) mGetField;
            code[c++] = 0x01; // aconst_null
            code[c++] = (byte) 0xB6; code[c++] = (byte) (mFieldGet >>> 8); code[c++] = (byte) mFieldGet;
            code[c++] = (byte) 0xC0; code[c++] = (byte) (cConsumer >>> 8); code[c++] = (byte) cConsumer;
            code[c++] = 0x59; // dup
            code[c++] = (byte) 0xB3; code[c++] = (byte) (fRef >>> 8); code[c++] = (byte) fRef;
            // k + 33: stack is [Consumer], locals unchanged.
            code[c++] = passArg2 ? (byte) 0x2C : (byte) 0x2A;
            code[c++] = (byte) 0xB9; code[c++] = (byte) (mAccept >>> 8); code[c++] = (byte) mAccept;
            code[c++] = 0x02; code[c++] = 0x00;
            code[c++] = (byte) 0xB1; // return
            int oAc = 0, wAc = 0, ap = ts + 8;
            ByteArrayOutputStream oA = new ByteArrayOutputStream(), wA = new ByteArrayOutputStream(), out = new ByteArrayOutputStream(b.length + 768);
            for (int i = 0; i < tac; i++, ap += 6 + i4(b, ap + 2)) {
                int an = u2(b, ap), al = 6 + i4(b, ap + 2);
                if (an == ci || an == ei) { oA.write(b, ap, al); oAc++; }
                if (an != ci) { wA.write(b, ap, al); wAc++; }
            }
            DataOutputStream d = new DataOutputStream(out);
            d.write(b, 0, 8); d.writeShort(cpCount + cpAdd); d.write(b, 10, cpEnd - 10);
            // base + 0..2: this.$$probe$<name>
            d.writeByte(1); d.writeUTF(renamed);
            d.writeByte(12); d.writeShort(base); d.writeShort(di);
            d.writeByte(10); d.writeShort(thisCls); d.writeShort(base + 1);
            // base + 3..6: private static synthetic Consumer $$probe$c$<name>
            d.writeByte(1); d.writeUTF(fieldName);
            d.writeByte(1); d.writeUTF("Ljava/util/function/Consumer;");
            d.writeByte(12); d.writeShort(base + 3); d.writeShort(base + 4);
            d.writeByte(9); d.writeShort(thisCls); d.writeShort(base + 5);
            // base + 7..12: java/util/function/Consumer.accept(Object)V
            d.writeByte(1); d.writeUTF("java/util/function/Consumer");
            d.writeByte(7); d.writeShort(base + 7);
            d.writeByte(1); d.writeUTF("accept");
            d.writeByte(1); d.writeUTF("(Ljava/lang/Object;)V");
            d.writeByte(12); d.writeShort(base + 9); d.writeShort(base + 10);
            d.writeByte(11); d.writeShort(cConsumer); d.writeShort(base + 11);
            // base + 13..16: String constants for HOOK_BIN and hookField (never CONSTANT_Class)
            d.writeByte(1); d.writeUTF(HOOK_BIN);
            d.writeByte(8); d.writeShort(base + 13);
            d.writeByte(1); d.writeUTF(hookField);
            d.writeByte(8); d.writeShort(base + 15);
            // base + 17..26: java/lang/Class.forName & getField
            d.writeByte(1); d.writeUTF("java/lang/Class");
            d.writeByte(7); d.writeShort(base + 17);
            d.writeByte(1); d.writeUTF("forName");
            d.writeByte(1); d.writeUTF("(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;");
            d.writeByte(12); d.writeShort(base + 19); d.writeShort(base + 20);
            d.writeByte(10); d.writeShort(base + 18); d.writeShort(base + 21);
            d.writeByte(1); d.writeUTF("getField");
            d.writeByte(1); d.writeUTF("(Ljava/lang/String;)Ljava/lang/reflect/Field;");
            d.writeByte(12); d.writeShort(base + 23); d.writeShort(base + 24);
            d.writeByte(10); d.writeShort(base + 18); d.writeShort(base + 25);
            // base + 27..32: java/lang/reflect/Field.get
            d.writeByte(1); d.writeUTF("java/lang/reflect/Field");
            d.writeByte(7); d.writeShort(base + 27);
            d.writeByte(1); d.writeUTF("get");
            d.writeByte(1); d.writeUTF("(Ljava/lang/Object;)Ljava/lang/Object;");
            d.writeByte(12); d.writeShort(base + 29); d.writeShort(base + 30);
            d.writeByte(10); d.writeShort(base + 28); d.writeShort(base + 31);
            if (emitSmt && si == 0) { d.writeByte(1); d.writeUTF("StackMapTable"); }
            // Fields: append private static synthetic $$probe$c$<name>
            d.write(b, cpEnd, fcPos - cpEnd);
            d.writeShort(fc + 1);
            d.write(b, fStart, mcPos - fStart);
            d.writeShort(0x100A); d.writeShort(base + 3); d.writeShort(base + 4); d.writeShort(0);
            // Methods: rename original, emit wrapper
            d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt((emitSmt ? 24 : 12) + code.length);
            d.writeShort(3); d.writeShort(passArg2 ? 3 : 1);
            d.writeInt(code.length); d.write(code);
            d.writeShort(0); // exception_table_length
            if (emitSmt) {
                d.writeShort(1); // attributes_count
                d.writeShort(smtIdx); d.writeInt(6);
                d.writeShort(1); // 1 frame: same_locals_1_stack_item_frame at k + 33
                d.writeByte(64 + k + 33);
                d.writeByte(7); d.writeShort(cConsumer);
            } else {
                d.writeShort(0);
            }
            d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchInstanceConsumer failed for " + name + ": " + t);
            return null;
        }
    }
    /**
     * Renames a static (J)Z method (such as SDL_GL_SwapWindow) to $$probe$<name> and adds a wrapper
     * invoking the cached bootstrap {@code Hook.<hookField>} {@link LongConsumer} with {@code arg0}.
     * Emits only {@code java.*} class references so isolating classloaders (e.g. KnotClassLoader) succeed.
     */
    public static byte[] patchStaticLongBool(byte[] b, String name, String hookField) {
        if (b == null || b.length < 24 || name == null || hookField == null || i4(b, 0) != 0xCAFEBABE) return null;
        try {
            int major = u2(b, 6), cpCount = u2(b, 8), p = 10, ni = 0, di = 0, ci = 0, ei = 0, si = 0;
            String renamed = "$$probe$" + name, fieldName = "$$probe$c$" + name;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 160) {
                        String s = new String(b, p, len, StandardCharsets.ISO_8859_1);
                        if (renamed.equals(s) || fieldName.equals(s)) return null;
                        if (ni == 0 && name.equals(s)) ni = i;
                        else if (di == 0 && "(J)Z".equals(s)) di = i;
                        else if (ci == 0 && "Code".equals(s)) ci = i;
                        else if (ei == 0 && "Exceptions".equals(s)) ei = i;
                        else if (si == 0 && "StackMapTable".equals(s)) si = i;
                    }
                    p += len;
                } else if (tag == 5 || tag == 6) { p += 8; i++; }
                else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) p += 4;
                else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) p += 2;
                else if (tag == 15) p += 3; else return null;
            }
            boolean emitSmt = major >= 50;
            int cpAdd = (emitSmt && si == 0) ? 34 : 33;
            if (ni == 0 || di == 0 || ci == 0 || cpCount + cpAdd >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p, thisCls = u2(b, p + 2); p += 6; p += u2(b, p) * 2 + 2;
            int fcPos = p, fc = u2(b, p), fStart = p + 2; p = fStart;
            for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p), mStart = p + 2, ts = -1, te = -1, ta = 0, tac = 0; p = mStart;
            if (fc >= 0xFFFF || mCount >= 0xFFFF) return null;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0x0008) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int base = cpCount;
            int oRef = base + 2, fRef = base + 6, cConsumer = base + 8, mAccept = base + 12;
            int sHookBin = base + 14, sHookField = base + 16;
            int mForName = base + 22, mGetField = base + 26, mFieldGet = base + 32;
            int smtIdx = si != 0 ? si : (base + 33);
            byte[] code = new byte[46];
            int c = 0;
            code[c++] = 0x1E; // lload_0
            code[c++] = (byte) 0xB8; code[c++] = (byte) (oRef >>> 8); code[c++] = (byte) oRef;
            code[c++] = 0x3D; // istore_2 (preserve boolean return value)
            // 5: lazy-load and cache bootstrap Hook.<hookField> LongConsumer using only java.* classes.
            code[c++] = (byte) 0xB2; code[c++] = (byte) (fRef >>> 8); code[c++] = (byte) fRef;
            code[c++] = 0x59; // dup
            code[c++] = (byte) 0xC7; code[c++] = 0x00; code[c++] = 0x1D; // ifnonnull -> 38
            code[c++] = 0x57; // pop
            code[c++] = 0x13; code[c++] = (byte) (sHookBin >>> 8); code[c++] = (byte) sHookBin;
            code[c++] = 0x03; // iconst_0
            code[c++] = 0x01; // aconst_null (bootstrap classloader)
            code[c++] = (byte) 0xB8; code[c++] = (byte) (mForName >>> 8); code[c++] = (byte) mForName;
            code[c++] = 0x13; code[c++] = (byte) (sHookField >>> 8); code[c++] = (byte) sHookField;
            code[c++] = (byte) 0xB6; code[c++] = (byte) (mGetField >>> 8); code[c++] = (byte) mGetField;
            code[c++] = 0x01; // aconst_null
            code[c++] = (byte) 0xB6; code[c++] = (byte) (mFieldGet >>> 8); code[c++] = (byte) mFieldGet;
            code[c++] = (byte) 0xC0; code[c++] = (byte) (cConsumer >>> 8); code[c++] = (byte) cConsumer;
            code[c++] = 0x59; // dup
            code[c++] = (byte) 0xB3; code[c++] = (byte) (fRef >>> 8); code[c++] = (byte) fRef;
            // 38: stack is [LongConsumer], locals are [long, int].
            code[c++] = 0x1E; // lload_0
            code[c++] = (byte) 0xB9; code[c++] = (byte) (mAccept >>> 8); code[c++] = (byte) mAccept;
            code[c++] = 0x03; code[c++] = 0x00; // count = 1 (this) + 2 (long)
            code[c++] = 0x1C; // iload_2
            code[c++] = (byte) 0xAC; // ireturn
            int oAc = 0, wAc = 0, ap = ts + 8;
            ByteArrayOutputStream oA = new ByteArrayOutputStream(), wA = new ByteArrayOutputStream(), out = new ByteArrayOutputStream(b.length + 768);
            for (int i = 0; i < tac; i++, ap += 6 + i4(b, ap + 2)) {
                int an = u2(b, ap), al = 6 + i4(b, ap + 2);
                if (an == ci || an == ei) { oA.write(b, ap, al); oAc++; }
                if (an != ci) { wA.write(b, ap, al); wAc++; }
            }
            DataOutputStream d = new DataOutputStream(out);
            d.write(b, 0, 8); d.writeShort(cpCount + cpAdd); d.write(b, 10, cpEnd - 10);
            // base + 0..2: this.$$probe$<name>
            d.writeByte(1); d.writeUTF(renamed);
            d.writeByte(12); d.writeShort(base); d.writeShort(di);
            d.writeByte(10); d.writeShort(thisCls); d.writeShort(base + 1);
            // base + 3..6: private static synthetic LongConsumer $$probe$c$<name>
            d.writeByte(1); d.writeUTF(fieldName);
            d.writeByte(1); d.writeUTF("Ljava/util/function/LongConsumer;");
            d.writeByte(12); d.writeShort(base + 3); d.writeShort(base + 4);
            d.writeByte(9); d.writeShort(thisCls); d.writeShort(base + 5);
            // base + 7..12: java/util/function/LongConsumer.accept(J)V
            d.writeByte(1); d.writeUTF("java/util/function/LongConsumer");
            d.writeByte(7); d.writeShort(base + 7);
            d.writeByte(1); d.writeUTF("accept");
            d.writeByte(1); d.writeUTF("(J)V");
            d.writeByte(12); d.writeShort(base + 9); d.writeShort(base + 10);
            d.writeByte(11); d.writeShort(cConsumer); d.writeShort(base + 11);
            // base + 13..16: String constants for HOOK_BIN and hookField (never CONSTANT_Class)
            d.writeByte(1); d.writeUTF(HOOK_BIN);
            d.writeByte(8); d.writeShort(base + 13);
            d.writeByte(1); d.writeUTF(hookField);
            d.writeByte(8); d.writeShort(base + 15);
            // base + 17..26: java/lang/Class.forName & getField
            d.writeByte(1); d.writeUTF("java/lang/Class");
            d.writeByte(7); d.writeShort(base + 17);
            d.writeByte(1); d.writeUTF("forName");
            d.writeByte(1); d.writeUTF("(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;");
            d.writeByte(12); d.writeShort(base + 19); d.writeShort(base + 20);
            d.writeByte(10); d.writeShort(base + 18); d.writeShort(base + 21);
            d.writeByte(1); d.writeUTF("getField");
            d.writeByte(1); d.writeUTF("(Ljava/lang/String;)Ljava/lang/reflect/Field;");
            d.writeByte(12); d.writeShort(base + 23); d.writeShort(base + 24);
            d.writeByte(10); d.writeShort(base + 18); d.writeShort(base + 25);
            // base + 27..32: java/lang/reflect/Field.get
            d.writeByte(1); d.writeUTF("java/lang/reflect/Field");
            d.writeByte(7); d.writeShort(base + 27);
            d.writeByte(1); d.writeUTF("get");
            d.writeByte(1); d.writeUTF("(Ljava/lang/Object;)Ljava/lang/Object;");
            d.writeByte(12); d.writeShort(base + 29); d.writeShort(base + 30);
            d.writeByte(10); d.writeShort(base + 28); d.writeShort(base + 31);
            if (emitSmt && si == 0) { d.writeByte(1); d.writeUTF("StackMapTable"); }
            // Fields: append private static synthetic $$probe$c$<name>
            d.write(b, cpEnd, fcPos - cpEnd);
            d.writeShort(fc + 1);
            d.write(b, fStart, mcPos - fStart);
            d.writeShort(0x100A); d.writeShort(base + 3); d.writeShort(base + 4); d.writeShort(0);
            // Methods: rename original, emit wrapper
            d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt((emitSmt ? 32 : 12) + code.length);
            d.writeShort(3); d.writeShort(3);
            d.writeInt(code.length); d.write(code);
            d.writeShort(0); // exception_table_length
            if (emitSmt) {
                d.writeShort(1); // attributes_count
                d.writeShort(smtIdx); d.writeInt(14);
                d.writeShort(1); // 1 frame: full_frame at offset 38
                d.writeByte(255); d.writeShort(38);
                d.writeShort(2); d.writeByte(4); d.writeByte(1); // locals: [long, int]
                d.writeShort(1); d.writeByte(7); d.writeShort(cConsumer); // stack: [LongConsumer]
            } else {
                d.writeShort(0);
            }
            d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchStaticLongBool failed for " + name + ": " + t);
            return null;
        }
    }
    /** Renames a static SDLVideo.SDL_CreateWindow overload and applies headless window flag masks. */
    public static byte[] patchSdlCreateWindowHeadless(byte[] b, String desc, String suffix) {
        return patchSdlCreateWindowHeadless(b, "SDL_CreateWindow", desc, suffix);
    }
    /** Renames a static SDLVideo.SDL_CreateWindow or nSDL_CreateWindow overload and applies headless window flag masks. */
    public static byte[] patchSdlCreateWindowHeadless(byte[] b, String methodName, String desc, String suffix) {
        boolean isRaw = "nSDL_CreateWindow".equals(methodName) && "(JIIJ)J".equals(desc);
        boolean isRef = "SDL_CreateWindow".equals(methodName)
            && ("(Ljava/lang/CharSequence;IIJ)J".equals(desc) || "(Ljava/nio/ByteBuffer;IIJ)J".equals(desc));
        if (b == null || b.length < 24 || (!isRaw && !isRef) || suffix == null || suffix.isEmpty() || i4(b, 0) != 0xCAFEBABE) return null;
        try {
            int cpCount = u2(b, 8), p = 10, ni = 0, di = 0, ci = 0, ei = 0;
            String renamed = "$$probe$" + methodName + "$" + suffix;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 128) {
                        String s = new String(b, p, len, StandardCharsets.ISO_8859_1);
                        if (renamed.equals(s)) return null;
                        if (ni == 0 && methodName.equals(s)) ni = i;
                        else if (di == 0 && desc.equals(s)) di = i;
                        else if (ci == 0 && "Code".equals(s)) ci = i;
                        else if (ei == 0 && "Exceptions".equals(s)) ei = i;
                    }
                    p += len;
                } else if (tag == 5 || tag == 6) { p += 8; i++; }
                else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) p += 4;
                else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) p += 2;
                else if (tag == 15) p += 3; else return null;
            }
            if (ni == 0 || di == 0 || ci == 0 || cpCount + 7 >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p, thisCls = u2(b, p + 2); p += 6; p += u2(b, p) * 2 + 2;
            int fc = u2(b, p); p += 2; for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p), mStart = p + 2, ts = -1, te = -1, ta = 0, tac = 0; p = mStart;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0x0008) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int base = cpCount, oRef = base + 2, keepIdx = base + 3, setIdx = base + 5, oAc = 0, wAc = 0, ap = ts + 8;
            byte[] code = isRaw
                ? new byte[] {
                    0x1E, 0x1C, 0x1D, 0x16, 0x04,
                    0x14, (byte) (keepIdx >>> 8), (byte) keepIdx, 0x7F,
                    0x14, (byte) (setIdx >>> 8), (byte) setIdx, (byte) 0x81,
                    (byte) 0xB8, (byte) (oRef >>> 8), (byte) oRef,
                    (byte) 0xAD
                }
                : new byte[] {
                    0x2A, 0x1B, 0x1C, 0x21,
                    0x14, (byte) (keepIdx >>> 8), (byte) keepIdx, 0x7F,
                    0x14, (byte) (setIdx >>> 8), (byte) setIdx, (byte) 0x81,
                    (byte) 0xB8, (byte) (oRef >>> 8), (byte) oRef,
                    (byte) 0xAD
                };
            ByteArrayOutputStream oA = new ByteArrayOutputStream(), wA = new ByteArrayOutputStream(), out = new ByteArrayOutputStream(b.length + 256);
            for (int i = 0; i < tac; i++, ap += 6 + i4(b, ap + 2)) {
                int an = u2(b, ap), al = 6 + i4(b, ap + 2);
                if (an == ci || an == ei) { oA.write(b, ap, al); oAc++; }
                if (an != ci) { wA.write(b, ap, al); wAc++; }
            }
            DataOutputStream d = new DataOutputStream(out);
            d.write(b, 0, 8); d.writeShort(cpCount + 7); d.write(b, 10, cpEnd - 10);
            d.writeByte(1); d.writeUTF(renamed);
            d.writeByte(12); d.writeShort(base); d.writeShort(di);
            d.writeByte(10); d.writeShort(thisCls); d.writeShort(base + 1);
            d.writeByte(5); d.writeLong(~SDL_WINDOW_HEADLESS_CLEAR_MASK);
            d.writeByte(5); d.writeLong(SDL_WINDOW_HEADLESS_SET_MASK);
            d.write(b, cpEnd, mcPos - cpEnd); d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt(12 + code.length); d.writeShort(isRaw ? 8 : 7); d.writeShort(isRaw ? 6 : 5);
            d.writeInt(code.length); d.write(code); d.writeInt(0); d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchSdlCreateWindowHeadless failed for " + methodName + desc + ": " + t);
            return null;
        }
    }
    /**
     * Wraps SDLVideo.SDL_CreateWindowWithProperties(I)J with a branchless {@code java.*}-only
     * lookup of {@code Hook.APPLY_HEADLESS_SDL_PROPS} so isolating classloaders (e.g. KnotClassLoader)
     * never receive a {@code CONSTANT_Class} reference to {@code BenchProbeAgent$Hook}.
     */
    public static byte[] patchSdlCreateWindowWithPropertiesHeadless(byte[] b) {
        if (b == null || b.length < 24 || i4(b, 0) != 0xCAFEBABE || u2(b, 6) < 49) return null;
        try {
            int cpCount = u2(b, 8), p = 10, ni = 0, di = 0, ci = 0, ei = 0;
            String name = "SDL_CreateWindowWithProperties", desc = "(I)J", renamed = "$$probe$" + name;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 128) {
                        String s = new String(b, p, len, StandardCharsets.ISO_8859_1);
                        if (renamed.equals(s)) return null;
                        if (ni == 0 && name.equals(s)) ni = i;
                        else if (di == 0 && desc.equals(s)) di = i;
                        else if (ci == 0 && "Code".equals(s)) ci = i;
                        else if (ei == 0 && "Exceptions".equals(s)) ei = i;
                    }
                    p += len;
                } else if (tag == 5 || tag == 6) { p += 8; i++; }
                else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) p += 4;
                else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) p += 2;
                else if (tag == 15) p += 3; else return null;
            }
            int cpAdd = 35;
            if (ni == 0 || di == 0 || ci == 0 || cpCount + cpAdd >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p, thisCls = u2(b, p + 2); p += 6; p += u2(b, p) * 2 + 2;
            int fc = u2(b, p); p += 2; for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p), mStart = p + 2, ts = -1, te = -1, ta = 0, tac = 0; p = mStart;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0x0008) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int base = cpCount, oRef = base + 2, cIface = base + 4, mAccept = base + 8;
            int sHookBin = base + 10, sHookField = base + 12, mSysCl = base + 18;
            int mForName = base + 24, mGetField = base + 28, mFieldGet = base + 34;
            int oAc = 0, wAc = 0, ap = ts + 8;
            byte[] code = new byte[] {
                0x13, (byte) (sHookBin >>> 8), (byte) sHookBin,
                0x03, // iconst_0
                (byte) 0xB8, (byte) (mSysCl >>> 8), (byte) mSysCl,
                (byte) 0xB8, (byte) (mForName >>> 8), (byte) mForName,
                0x13, (byte) (sHookField >>> 8), (byte) sHookField,
                (byte) 0xB6, (byte) (mGetField >>> 8), (byte) mGetField,
                0x01, // aconst_null
                (byte) 0xB6, (byte) (mFieldGet >>> 8), (byte) mFieldGet,
                (byte) 0xC0, (byte) (cIface >>> 8), (byte) cIface,
                0x13, (byte) (thisCls >>> 8), (byte) thisCls,
                0x1A, // iload_0
                (byte) 0xB9, (byte) (mAccept >>> 8), (byte) mAccept, 0x03, 0x00,
                0x1A, // iload_0
                (byte) 0xB8, (byte) (oRef >>> 8), (byte) oRef,
                (byte) 0xAD // lreturn
            };
            ByteArrayOutputStream oA = new ByteArrayOutputStream(), wA = new ByteArrayOutputStream(), out = new ByteArrayOutputStream(b.length + 768);
            for (int i = 0; i < tac; i++, ap += 6 + i4(b, ap + 2)) {
                int an = u2(b, ap), al = 6 + i4(b, ap + 2);
                if (an == ci || an == ei) { oA.write(b, ap, al); oAc++; }
                if (an != ci) { wA.write(b, ap, al); wAc++; }
            }
            DataOutputStream d = new DataOutputStream(out);
            d.write(b, 0, 8); d.writeShort(cpCount + cpAdd); d.write(b, 10, cpEnd - 10);
            // base + 0..2: this.$$probe$SDL_CreateWindowWithProperties
            d.writeByte(1); d.writeUTF(renamed);
            d.writeByte(12); d.writeShort(base); d.writeShort(di);
            d.writeByte(10); d.writeShort(thisCls); d.writeShort(base + 1);
            // base + 3..8: java/util/function/ObjIntConsumer.accept(Ljava/lang/Object;I)V
            d.writeByte(1); d.writeUTF("java/util/function/ObjIntConsumer");
            d.writeByte(7); d.writeShort(base + 3);
            d.writeByte(1); d.writeUTF("accept");
            d.writeByte(1); d.writeUTF("(Ljava/lang/Object;I)V");
            d.writeByte(12); d.writeShort(base + 5); d.writeShort(base + 6);
            d.writeByte(11); d.writeShort(cIface); d.writeShort(base + 7);
            // base + 9..12: String constants for HOOK_BIN and APPLY_HEADLESS_SDL_PROPS
            d.writeByte(1); d.writeUTF(HOOK_BIN);
            d.writeByte(8); d.writeShort(base + 9);
            d.writeByte(1); d.writeUTF("APPLY_HEADLESS_SDL_PROPS");
            d.writeByte(8); d.writeShort(base + 11);
            // base + 13..18: java/lang/ClassLoader.getSystemClassLoader()Ljava/lang/ClassLoader;
            d.writeByte(1); d.writeUTF("java/lang/ClassLoader");
            d.writeByte(7); d.writeShort(base + 13);
            d.writeByte(1); d.writeUTF("getSystemClassLoader");
            d.writeByte(1); d.writeUTF("()Ljava/lang/ClassLoader;");
            d.writeByte(12); d.writeShort(base + 15); d.writeShort(base + 16);
            d.writeByte(10); d.writeShort(base + 14); d.writeShort(base + 17);
            // base + 19..28: java/lang/Class.forName & getField
            d.writeByte(1); d.writeUTF("java/lang/Class");
            d.writeByte(7); d.writeShort(base + 19);
            d.writeByte(1); d.writeUTF("forName");
            d.writeByte(1); d.writeUTF("(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;");
            d.writeByte(12); d.writeShort(base + 21); d.writeShort(base + 22);
            d.writeByte(10); d.writeShort(base + 20); d.writeShort(base + 23);
            d.writeByte(1); d.writeUTF("getField");
            d.writeByte(1); d.writeUTF("(Ljava/lang/String;)Ljava/lang/reflect/Field;");
            d.writeByte(12); d.writeShort(base + 25); d.writeShort(base + 26);
            d.writeByte(10); d.writeShort(base + 20); d.writeShort(base + 27);
            // base + 29..34: java/lang/reflect/Field.get
            d.writeByte(1); d.writeUTF("java/lang/reflect/Field");
            d.writeByte(7); d.writeShort(base + 29);
            d.writeByte(1); d.writeUTF("get");
            d.writeByte(1); d.writeUTF("(Ljava/lang/Object;)Ljava/lang/Object;");
            d.writeByte(12); d.writeShort(base + 31); d.writeShort(base + 32);
            d.writeByte(10); d.writeShort(base + 30); d.writeShort(base + 33);
            d.write(b, cpEnd, mcPos - cpEnd); d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt(12 + code.length); d.writeShort(3); d.writeShort(1);
            d.writeInt(code.length); d.write(code); d.writeInt(0); d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchSdlCreateWindowWithPropertiesHeadless failed: " + t);
            return null;
        }
    }
    /** Replaces a static (J)Z method body (such as SDL_ShowWindow) with a branchless return true in headless mode. */
    public static byte[] patchStaticReturnTrueJZ(byte[] b, String name) {
        return patchStaticStub(b, name, "(J)Z", STUB_RET_TRUE, 1);
    }
    /** Replaces a static method's Code attribute in place with a branchless stub, returning null when already stubbed. */
    public static byte[] patchStaticStub(byte[] b, String name, String desc, byte[] stub, int maxStack) {
        if (b == null || b.length < 24 || name == null || desc == null || stub == null || i4(b, 0) != 0xCAFEBABE) return null;
        try {
            int cpCount = u2(b, 8), p = 10, ni = 0, di = 0, ci = 0;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 128) {
                        String s = new String(b, p, len, StandardCharsets.ISO_8859_1);
                        if (ni == 0 && name.equals(s)) ni = i;
                        else if (di == 0 && desc.equals(s)) di = i;
                        else if (ci == 0 && "Code".equals(s)) ci = i;
                    }
                    p += len;
                } else if (tag == 5 || tag == 6) { p += 8; i++; }
                else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) p += 4;
                else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) p += 2;
                else if (tag == 15) p += 3; else return null;
            }
            if (ni == 0 || di == 0 || ci == 0 || (u2(b, p) & 0x0200) != 0) return null;
            p += 6; p += u2(b, p) * 2 + 2;
            int fc = u2(b, p); p += 2; for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mCount = u2(b, p); p += 2;
            int ts = -1, te = -1, ta = 0, tac = 0;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0x0008) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int ap = ts + 8, wAc = 0;
            boolean already = false;
            ByteArrayOutputStream wA = new ByteArrayOutputStream();
            for (int i = 0; i < tac; i++, ap += 6 + i4(b, ap + 2)) {
                int an = u2(b, ap), al = 6 + i4(b, ap + 2);
                if (an == ci) {
                    int clen = i4(b, ap + 10);
                    if (clen == stub.length && u2(b, ap + 14 + clen) == 0) {
                        boolean same = true;
                        for (int k = 0; k < clen; k++) if (b[ap + 14 + k] != stub[k]) { same = false; break; }
                        if (same) already = true;
                    }
                } else {
                    wA.write(b, ap, al);
                    wAc++;
                }
            }
            if (already) return null;
            int maxLocals = countStaticParamSlots(desc);
            ByteArrayOutputStream out = new ByteArrayOutputStream(b.length + 32);
            DataOutputStream d = new DataOutputStream(out);
            d.write(b, 0, ts);
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt(12 + stub.length); d.writeShort(maxStack); d.writeShort(maxLocals);
            d.writeInt(stub.length); d.write(stub); d.writeInt(0);
            d.write(wA.toByteArray());
            d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchStaticStub failed for " + name + desc + ": " + t);
            return null;
        }
    }
    /** Replaces SDLMessageBox entry points with stderr-logging stubs returning false; skips when already patched by probe or Marrow. */
    public static byte[] patchSdlMessageBoxHeadless(byte[] b) {
        if (b == null || b.length < 24 || i4(b, 0) != 0xCAFEBABE) return null;
        try {
            int cpCount = u2(b, 8), p = 10, ci = 0;
            String[] utf8 = new String[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 128) {
                        String s = new String(b, p, len, StandardCharsets.ISO_8859_1);
                        if (HOOK_INT.equals(s) || "com/marrow/bridge/MarrowBridge".equals(s)) return null;
                        utf8[i] = s;
                        if (ci == 0 && "Code".equals(s)) ci = i;
                    }
                    p += len;
                } else if (tag == 5 || tag == 6) { p += 8; i++; }
                else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) p += 4;
                else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) p += 2;
                else if (tag == 15) p += 3; else return null;
            }
            if (ci == 0 || cpCount + 6 >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p; p += 6; p += u2(b, p) * 2 + 2;
            int fc = u2(b, p); p += 2; for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p); p += 2;
            int base = cpCount, hRef = base + 5;
            boolean matched = false;
            ByteArrayOutputStream methodsOut = new ByteArrayOutputStream(b.length);
            DataOutputStream mdOut = new DataOutputStream(methodsOut);
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6);
                p = skipMember(b, p);
                String name = mn < cpCount ? utf8[mn] : null;
                String desc = md < cpCount ? utf8[md] : null;
                byte[] code = null;
                if ((ma & 0x0508) == 0x0008 && name != null && desc != null) {
                    if ("SDL_ShowSimpleMessageBox".equals(name)
                        && ("(ILjava/lang/CharSequence;Ljava/lang/CharSequence;J)Z".equals(desc)
                            || "(ILjava/nio/ByteBuffer;Ljava/nio/ByteBuffer;J)Z".equals(desc))) {
                        code = new byte[] { 0x2B, 0x2C, (byte) 0xB8, (byte) (hRef >>> 8), (byte) hRef, (byte) 0xAC };
                    } else if ("SDL_ShowMessageBox".equals(name)
                        && "(Lorg/lwjgl/sdl/SDL_MessageBoxData;Ljava/nio/IntBuffer;)Z".equals(desc)) {
                        code = new byte[] { 0x2A, 0x01, (byte) 0xB8, (byte) (hRef >>> 8), (byte) hRef, (byte) 0xAC };
                    } else if (("nSDL_ShowSimpleMessageBox".equals(name) && "(IJJJ)Z".equals(desc))
                        || ("nSDL_ShowMessageBox".equals(name) && "(JJ)Z".equals(desc))) {
                        code = new byte[] { 0x01, 0x01, (byte) 0xB8, (byte) (hRef >>> 8), (byte) hRef, (byte) 0xAC };
                    }
                }
                if (code == null) {
                    mdOut.write(b, ms, p - ms);
                } else {
                    matched = true;
                    ByteArrayOutputStream wA = new ByteArrayOutputStream();
                    int wAc = 0, ap = ms + 8;
                    for (int k = 0; k < ac; k++, ap += 6 + i4(b, ap + 2)) {
                        int an = u2(b, ap), al = 6 + i4(b, ap + 2);
                        if (an != ci) { wA.write(b, ap, al); wAc++; }
                    }
                    mdOut.writeShort(ma & ~0x20); mdOut.writeShort(mn); mdOut.writeShort(md); mdOut.writeShort(wAc + 1);
                    mdOut.writeShort(ci); mdOut.writeInt(12 + code.length); mdOut.writeShort(2); mdOut.writeShort(countStaticParamSlots(desc));
                    mdOut.writeInt(code.length); mdOut.write(code); mdOut.writeInt(0);
                    mdOut.write(wA.toByteArray());
                }
            }
            if (!matched) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream(b.length + 128);
            DataOutputStream d = new DataOutputStream(out);
            d.write(b, 0, 8); d.writeShort(cpCount + 6); d.write(b, 10, cpEnd - 10);
            d.writeByte(1); d.writeUTF(HOOK_INT);
            d.writeByte(7); d.writeShort(base);
            d.writeByte(1); d.writeUTF("suppressSdlMessageBox");
            d.writeByte(1); d.writeUTF("(Ljava/lang/Object;Ljava/lang/Object;)Z");
            d.writeByte(12); d.writeShort(base + 2); d.writeShort(base + 3);
            d.writeByte(10); d.writeShort(base + 1); d.writeShort(base + 4);
            d.write(b, cpEnd, mcPos + 2 - cpEnd);
            d.write(methodsOut.toByteArray());
            d.write(b, p, b.length - p);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchSdlMessageBoxHeadless failed: " + t);
            return null;
        }
    }
    static int countStaticParamSlots(String desc) {
        int slots = 0, i = 1, n = desc.length();
        while (i < n && desc.charAt(i) != ')') {
            char c = desc.charAt(i);
            if (c == 'J' || c == 'D') { slots += 2; i++; }
            else if (c == 'L') { int semi = desc.indexOf(';', i); i = semi < 0 ? n : semi + 1; slots++; }
            else if (c == '[') {
                while (i < n && desc.charAt(i) == '[') i++;
                if (i < n && desc.charAt(i) == 'L') { int semi = desc.indexOf(';', i); i = semi < 0 ? n : semi + 1; }
                else i++;
                slots++;
            } else { slots++; i++; }
        }
        return slots;
    }
    private static int skipMember(byte[] b, int p) { int c = u2(b, p + 6); p += 8; for (int i = 0; i < c; i++) p += 6 + i4(b, p + 2); return p; }
    private static int u2(byte[] b, int p) { return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF); }
    private static int i4(byte[] b, int p) { return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF); }

    /** Bootstrap-loaded hook keeping the measured hot path zero-allocation. */
    public static final class Hook {
        private static final byte[] PNG_SIG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n' };
        private static final byte[] CHUNK_IHDR = { 'I', 'H', 'D', 'R' };
        private static final byte[] CHUNK_IDAT = { 'I', 'D', 'A', 'T' };
        private static final byte[] CHUNK_IEND = { 'I', 'E', 'N', 'D' };
        private static final byte[] EMPTY_BYTES = new byte[0];
        private static final String HEX_DIGITS = "0123456789abcdef";

        /** Bootstrap-visible Consumer callbacks cached by patched FrontendGpuSurface (no extra .class files). */
        public static final Consumer<Object> ON_PRESENT = Hook::onRenderpearl;
        public static final Consumer<Object> ON_BLIT = Hook::onRenderpearlBlit;
        public static final LongConsumer ON_SDL = Hook::onSdl;
        public static final ObjIntConsumer<Class<?>> APPLY_HEADLESS_SDL_PROPS = (cls, props) -> applyHeadlessSdlProps(props, cls);
        private static final Runnable SERVER_SYNC_TASK = Hook::runServerSync;
        // Keeps Hook's CONSTANT_String literals interned so HotSpot's one-time
        // ConstantPool::resolve_string_constants on first C2 (tier 4) submission
        // allocates zero bytes on the render thread during sampling.
        private static String[] pinnedStrings;

        public static volatile int state;
        public static long[] samples = new long[300];
        public static long prevNs;
        public static int count;
        private static final long MAX_WORLD_TIME = 4_294_967_295L;
        private static final long MAX_SETTLE_MS = 600_000L;
        private static final long MAX_DURATION_MS = 600_000L;
        private static final int DURATION_SAMPLE_CAP = 200_000;
        private static final long CHUNK_QUIET_NS = 1_500_000_000L;
        private static final long CHUNK_POLL_NS = 50_000_000L;
        private static final long SPIKE_16_7_NS = 16_700_000L;
        private static final long SPIKE_33_3_NS = 33_300_000L;
        private static final long SPIKE_100_NS = 100_000_000L;
        private static final long SERVER_SYNC_INTERVAL_NS = 50_000_000L;
        private static final long MAX_PLAUSIBLE_MEM_BYTES = 1L << 50;
        private static final int MIN_RENDER_DIST = 2, MAX_RENDER_DIST = 64, AUTO_MIN_CHUNKS_MAX_RD = 32;
        private static final int MAX_MIN_CHUNKS = 1_000_000;
        private static final double MAX_CAM_XZ = 30_000_000.0, MAX_CAM_Y = 4096.0, MAX_CAM_YAW = 360.0, MAX_CAM_PITCH = 90.0;
        private static final double MAX_PAN_DEG_PER_SEC = 36_000.0, MAX_FLY_VEL = 10_000.0;
        private static final int GL_READ_FRAMEBUFFER = 0x8CA8, GL_READ_FRAMEBUFFER_BINDING = 0x8CAA;
        private static final int GL_PIXEL_PACK_BUFFER = 0x88EB, GL_PIXEL_PACK_BUFFER_BINDING = 0x88ED;

        private static final long FLIGHT_SERVER_SYNC_NS = 250_000_000L;
        private static final long SERVER_RETRY_NS = 200_000_000L;
        private static final long SERVER_OVERRIDE_TIMEOUT_NS = 10_000_000_000L;
        private static final int SERVER_MAX_RETRIES = 15;
        private static final int STATE_BUSY = 8;

        private static int kind, warmLeft, warmCfg, reqW, reqH, reqRd, glW, glH, startGlW, startGlH, finalEndGlW, finalEndGlH, delay, settleNeed, settleCur, boot, mcState, mcInspectRetries, glInfoState;
        private static long warnMask;
        private static int minChunks, loadedChunks, renderedSections, lastQuietLoadedChunks;
        private static int t0Kind, serverOverrideAttempts, flightLastCx, flightLastCz, chunksCrossed, irisSwapPhase;
        private static long startNs, splashNs, firstFrameNs, worldJoinNs, sampleStartNs, sampleStartEpochMs, sampleEndEpochMs, lastWin, reqTime;
        private static long rssSteady, rssPeak, privateSteady, footprintPeak, heapUsed, heapTotal, commitVm;
        private static long settleMsCfg, settleDelayNs, settleDeadlineNs, warmMsCfg, warmDurationNs, warmDeadlineNs;
        private static long durationMsCfg, sampleDurationNs, sampleDeadlineNs, chunkWaitTimeoutNs, chunkWaitStartNs, chunkWaitDeadlineNs, chunkQuietSinceNs, chunkNextPollNs;
        private static long firstPresentNs, preSamplePrevNs, preSampleMaxNs, preSampleFrames, preSampleGt16, preSampleGt33, preSampleGt100;
        private static long serverOverrideNextNs, serverOverrideDeadlineNs, flightNextServerSyncNs, irisSwapStartNs;
        private static double coldMs, joinMs, chunkWaitMs, firstFrameMs, samplingStartMs;
        private static double irisSwapABReloadMs, irisSwapABTotalMs, irisSwapBAReloadMs, irisSwapBATotalMs;
        private static double[] reqCamera, flyVel;
        private static double[][] reqFlight;
        private static final double[] flightPose = new double[5];
        private static double panDegPerSec, baseX, baseY, baseZ, baseYaw, basePitch;
        private static String[] reqCmds;
        private static String reqWeather, throttleReason, irisSwapPack, irisSwapPackA, irisSwapError;
        private static Boolean surfaceIsDxgi, irisSwapBFallback, irisSwapAFallback;
        private static volatile boolean earlyDisplaySeen, renderpearlSeen, serverOverridesPending, serverOverridesInFlight, serverOverridesTimedOut, serverCmdsRan;
        private static volatile int cmdsExecuted;
        private static boolean splashDone, finished, inFinish, inIrisReload, sampleFinalized, postOverrideStarted, quit, waitWorld, strictSize, recordT0, saveWorld, reqSpectator, verifyPngWritten, hideHud, hideHand, hudApplied, hudHidden, handHidden, settlePending;
        private static boolean waitChunks, requireChunksSettled, chunkWaitPending, chunkHookProbed, chunksSettled;
        private static boolean chunkSourceProbed, renderedSecProbed, renderedSecOnExtractor, ffmUnavailable;
        private static volatile boolean overridesApplied, cameraApplied, timeApplied, rdApplied, weatherApplied;
        private static boolean freezeCamera, motionActive;
        private static volatile String mcName;
        private static volatile ClassLoader mcCl;
        private static volatile Thread renderThread;
        private static String outPath, verifyPngPath, verifyPngSha256, glVendor, glRenderer, glVersion;
        private static ClassLoader swapCl, glCl;
        private static volatile Object lastSurface, lastBlitView;
        private static Object flightPlayer, irisCfgObj;
        private static Class<?> irisCls;
        private static Method mInst, mSetRenderHand, mHasRenderedAll, mGuiScreen, mGuiOverlay;
        private static Method mGetChunkSource, mGetLoadedChunksCount, mCountRenderedSections;
        private static Field fLvl, fScr, fOv, fGui, fGameThread, fOpts, fHideGui, fGameRenderer, fRenderHand, fPlayer, fLevelRenderer, fLevelExtractor;
        // Cached zero-boxing handles for opt-in deterministic wall-clock camera motion.
        private static Object motionPlayer;
        private static MethodHandle mhAbsSnapTo, mhSetPos, mhSetDelta, mhSetYRot, mhSetXRot, mhSetYRotO, mhSetXRotO;
        private static MethodHandle mhSetYHeadRot, mhSetYHeadRotO, mhSetYBodyRot, mhSetYBodyRotO;
        private static MethodHandle mhSetXo, mhSetYo, mhSetZo, mhSetXOld, mhSetYOld, mhSetZOld;
        private static long nextServerSyncNs;
        private static volatile Executor syncServerExec;
        private static volatile Object syncServerObj;
        private static volatile UUID syncPlayerUuid;
        private static volatile double syncX, syncY, syncZ;
        private static volatile float syncYaw, syncPitch;
        private static volatile boolean syncQueued, syncNoPhysics;

        public static synchronized void init() {
            warmCfg = pInt("warmup", 120, 0);
            warmMsCfg = pLong("warmupMs", 0L, 0L, MAX_SETTLE_MS);
            warmDurationNs = warmMsCfg * 1_000_000L;
            warmDeadlineNs = 0L;
            durationMsCfg = pLong("durationMs", 0L, 0L, MAX_DURATION_MS);
            sampleDurationNs = durationMsCfg * 1_000_000L;
            sampleDeadlineNs = 0L;
            int reqFrames = pInt("frames", 300, 1);
            samples = new long[durationMsCfg > 0L ? Math.max(reqFrames, DURATION_SAMPLE_CAP) : reqFrames];
            reqW = pInt("width", 0, 0); reqH = pInt("height", 0, 0); delay = pInt("delayFrames", 0, 0); settleNeed = pInt("settle", 5, 1);
            strictSize = Boolean.parseBoolean(System.getProperty("bench.probe.strictSize", "false"));
            recordT0 = Boolean.parseBoolean(System.getProperty("bench.probe.recordT0", "false"));
            saveWorld = Boolean.parseBoolean(System.getProperty("bench.probe.saveWorld", "false"));
            reqSpectator = Boolean.parseBoolean(System.getProperty("bench.probe.spectator", "false"));
            settleMsCfg = pLong("settleMs", 0L, 0L, MAX_SETTLE_MS); settleDelayNs = settleMsCfg * 1_000_000L; settleDeadlineNs = 0L;
            reqCamera = parseCamera(System.getProperty("bench.probe.camera"));
            reqFlight = parseFlight(System.getProperty("bench.probe.flight"));
            reqTime = parseTime(System.getProperty("bench.probe.time"));
            reqRd = parseRd(System.getProperty("bench.probe.rd"));
            reqWeather = parseWeather(System.getProperty("bench.probe.weather"));
            reqCmds = parseCmds(System.getProperty("bench.probe.cmds"));
            String rawSwap = System.getProperty("bench.probe.irisSwap", "");
            irisSwapPack = (rawSwap != null && !rawSwap.trim().isEmpty()) ? rawSwap.trim() : null;
            waitChunks = Boolean.parseBoolean(System.getProperty("bench.probe.waitChunks", "false"));
            requireChunksSettled = Boolean.parseBoolean(System.getProperty("bench.probe.requireChunksSettled", "false"));
            minChunks = parseMinChunks(System.getProperty("bench.probe.minChunks"), reqRd);
            chunkWaitTimeoutNs = pLong("waitChunksTimeoutMs", 45_000L, 0L, MAX_SETTLE_MS) * 1_000_000L;
            chunkWaitStartNs = chunkWaitDeadlineNs = chunkQuietSinceNs = chunkNextPollNs = 0L;
            chunkWaitMs = 0.0;
            loadedChunks = renderedSections = lastQuietLoadedChunks = -1;
            chunkWaitPending = chunkHookProbed = chunksSettled = chunkSourceProbed = renderedSecProbed = renderedSecOnExtractor = false;
            panDegPerSec = parsePanDegPerSec(System.getProperty("bench.probe.panDegPerSec"));
            flyVel = parseFlyVel(System.getProperty("bench.probe.flyVel"));
            freezeCamera = Boolean.parseBoolean(System.getProperty("bench.probe.freezeCamera", "false"));
            outPath = System.getProperty("bench.probe.out", "");
            verifyPngPath = System.getProperty("bench.probe.verifyPng", "");
            quit = Boolean.parseBoolean(System.getProperty("bench.probe.quit", "true"));
            waitWorld = Boolean.parseBoolean(System.getProperty("bench.probe.waitWorld", "true")) && !System.getProperty("bench.probe.world", "").isEmpty();
            hideHud = Boolean.parseBoolean(System.getProperty("bench.probe.hideHud", "false"));
            hideHand = Boolean.parseBoolean(System.getProperty("bench.probe.hideHand", "false"));
            state = kind = count = glW = glH = startGlW = startGlH = finalEndGlW = finalEndGlH = settleCur = boot = mcState = mcInspectRetries = glInfoState = 0; warnMask = 0L; warmLeft = warmCfg;
            t0Kind = serverOverrideAttempts = flightLastCx = flightLastCz = chunksCrossed = irisSwapPhase = cmdsExecuted = 0;
            firstPresentNs = preSamplePrevNs = preSampleMaxNs = preSampleFrames = preSampleGt16 = preSampleGt33 = preSampleGt100 = 0L;
            lastWin = firstFrameNs = worldJoinNs = sampleStartNs = sampleStartEpochMs = sampleEndEpochMs = 0L;
            serverOverrideNextNs = serverOverrideDeadlineNs = flightNextServerSyncNs = irisSwapStartNs = 0L;
            lastSurface = null; lastBlitView = null;
            rssSteady = rssPeak = privateSteady = footprintPeak = commitVm = -1L;
            coldMs = joinMs = 0.0; firstFrameMs = samplingStartMs = -1.0;
            irisSwapABReloadMs = irisSwapABTotalMs = irisSwapBAReloadMs = irisSwapBATotalMs = -1.0;
            splashDone = finished = inFinish = inIrisReload = sampleFinalized = postOverrideStarted = verifyPngWritten = earlyDisplaySeen = renderpearlSeen = hudApplied = hudHidden = handHidden = settlePending = false;
            serverOverridesPending = serverOverridesInFlight = serverOverridesTimedOut = serverCmdsRan = false;
            overridesApplied = cameraApplied = timeApplied = rdApplied = weatherApplied = false;
            verifyPngSha256 = glVendor = glRenderer = glVersion = throttleReason = irisSwapPackA = irisSwapError = null;
            surfaceIsDxgi = irisSwapBFallback = irisSwapAFallback = null;
            irisCfgObj = null; irisCls = null;
            renderThread = null;
            clearMcHandles();
            preInternHookStrings();
            startNs = splashNs = prevNs = System.nanoTime();
        }
        /**
         * Pre-interns all CONSTANT_String entries in BenchProbeAgent$Hook once per JVM.
         * HotSpot calls ConstantPool::resolve_string_constants on the calling Java thread
         * when the first method of a class is enqueued for C2 (tier 4) compilation;
         * pinning them during init() prevents that one-time ~27 KB allocation mid-sampling.
         */
        private static void preInternHookStrings() {
            if (pinnedStrings != null) return;
            pinnedStrings = new String[0];
            InputStream raw = Hook.class.getResourceAsStream("BenchProbeAgent$Hook.class");
            if (raw == null) {
                raw = ClassLoader.getSystemResourceAsStream("com/marrow/probe/BenchProbeAgent$Hook.class");
            }
            if (raw == null) return;
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 8192))) {
                if (in.readInt() != 0xCAFEBABE) return;
                in.readUnsignedShort(); // minor
                in.readUnsignedShort(); // major
                int cpCount = in.readUnsignedShort();
                String[] utf8 = new String[cpCount];
                int[] strIdx = new int[cpCount];
                int strN = 0;
                for (int i = 1; i < cpCount; i++) {
                    int tag = in.readUnsignedByte();
                    if (tag == 1) {
                        utf8[i] = in.readUTF();
                    } else if (tag == 8) {
                        strIdx[strN++] = in.readUnsignedShort();
                    } else if (tag == 5 || tag == 6) {
                        in.readLong(); i++;
                    } else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) {
                        in.readInt();
                    } else if (tag == 7 || tag == 16 || tag == 19 || tag == 20) {
                        in.readUnsignedShort();
                    } else if (tag == 15) {
                        in.readUnsignedByte(); in.readUnsignedShort();
                    } else {
                        return;
                    }
                }
                String[] pinned = new String[strN];
                for (int i = 0; i < strN; i++) {
                    int idx = strIdx[i];
                    if (idx > 0 && idx < cpCount && utf8[idx] != null) {
                        pinned[i] = utf8[idx].intern();
                    }
                }
                pinnedStrings = pinned;
            } catch (Throwable t) { warnOnce(1L << 33, "preInternHookStrings failed", t); }
        }
        private static void clearMcHandles() {
            mInst = mSetRenderHand = mHasRenderedAll = mGuiScreen = mGuiOverlay = null;
            mGetChunkSource = mGetLoadedChunksCount = mCountRenderedSections = null;
            fLvl = fScr = fOv = fGui = fGameThread = fOpts = fHideGui = fGameRenderer = fRenderHand = fPlayer = fLevelRenderer = fLevelExtractor = null;
            chunkHookProbed = chunkSourceProbed = renderedSecProbed = renderedSecOnExtractor = false;
            motionActive = false;
            motionPlayer = null;
            mhAbsSnapTo = mhSetPos = mhSetDelta = mhSetYRot = mhSetXRot = mhSetYRotO = mhSetXRotO = null;
            mhSetYHeadRot = mhSetYHeadRotO = mhSetYBodyRot = mhSetYBodyRotO = null;
            mhSetXo = mhSetYo = mhSetZo = mhSetXOld = mhSetYOld = mhSetZOld = null;
            baseX = baseY = baseZ = baseYaw = basePitch = 0.0;
            nextServerSyncNs = 0L;
            syncServerExec = null; syncServerObj = null; syncPlayerUuid = null;
            syncQueued = false; syncNoPhysics = false;
            flightPlayer = null;
        }
        /** Applies headless SDL3 window-creation properties for SDL_CreateWindowWithProperties(props). */
        public static void applyHeadlessSdlProps(int props, Class<?> sdlVideoCls) {
            if (props == 0 || sdlVideoCls == null) return;
            try {
                Class<?> sp = Class.forName("org.lwjgl.sdl.SDLProperties", false, sdlVideoCls.getClassLoader());
                Method m = sp.getMethod("SDL_SetBooleanProperty", int.class, CharSequence.class, boolean.class);
                Integer id = Integer.valueOf(props);
                m.invoke(null, id, "SDL.window.create.hidden", Boolean.TRUE);
                m.invoke(null, id, "SDL.window.create.borderless", Boolean.TRUE);
                m.invoke(null, id, "SDL.window.create.resizable", Boolean.FALSE);
                m.invoke(null, id, "SDL.window.create.focusable", Boolean.FALSE);
                m.invoke(null, id, "SDL.window.create.fullscreen", Boolean.FALSE);
                m.invoke(null, id, "SDL.window.create.maximized", Boolean.FALSE);
                m.invoke(null, id, "SDL.window.create.mouse_grabbed", Boolean.FALSE);
                m.invoke(null, id, "SDL.window.create.always_on_top", Boolean.FALSE);
            } catch (Throwable t) {
                warnOnce(1L << 30, "applyHeadlessSdlProps failed", t);
            }
        }
        /** Logs a suppressed SDL3 message box to stderr and returns false so callers never block on a dialog. */
        public static boolean suppressSdlMessageBox(Object titleOrData, Object message) {
            String title = "raw pointers", msg = "text not read";
            try {
                if (titleOrData instanceof CharSequence || titleOrData instanceof ByteBuffer || message != null) {
                    title = decodeSdlText(titleOrData);
                    msg = decodeSdlText(message);
                } else if (titleOrData != null) {
                    Method mt = optMethod(titleOrData.getClass(), "titleString");
                    Method mm = optMethod(titleOrData.getClass(), "messageString");
                    title = mt != null ? String.valueOf(mt.invoke(titleOrData)) : titleOrData.getClass().getSimpleName();
                    msg = mm != null ? String.valueOf(mm.invoke(titleOrData)) : "";
                }
            } catch (Throwable t) {
                msg = "decode failed: " + t;
            }
            System.err.println("[BenchProbe] suppressed SDL message box: " + cleanLine(title) + ": " + cleanLine(msg));
            return false;
        }
        private static String decodeSdlText(Object v) {
            if (v == null) return "";
            if (v instanceof CharSequence) return v.toString();
            if (v instanceof ByteBuffer) {
                ByteBuffer dup = ((ByteBuffer) v).duplicate();
                int rem = dup.remaining();
                byte[] tmp = new byte[Math.min(rem, 4096)];
                dup.get(tmp);
                int end = 0;
                while (end < tmp.length && tmp[end] != 0) end++;
                return new String(tmp, 0, end, StandardCharsets.UTF_8);
            }
            return String.valueOf(v);
        }
        /** Parses bench.probe.camera ("x,y,z,yaw,pitch") defensively, returning null when unset or invalid. */
        public static double[] parseCamera(String raw) {
            if (raw == null) return null;
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) return null;
            String[] parts = trimmed.split(",", -1);
            if (parts.length != 5) {
                warn("invalid bench.probe.camera (expected 5 comma-separated numbers x,y,z,yaw,pitch): " + cleanLine(raw), null);
                return null;
            }
            double[] out = new double[5];
            for (int i = 0; i < 5; i++) {
                String tok = parts[i].trim();
                if (tok.isEmpty()) {
                    warn("invalid bench.probe.camera (empty component): " + cleanLine(raw), null);
                    return null;
                }
                char last = tok.charAt(tok.length() - 1);
                if (tok.indexOf('x') >= 0 || tok.indexOf('X') >= 0 || last == 'd' || last == 'D' || last == 'f' || last == 'F') {
                    warn("invalid bench.probe.camera (unsupported float literal): " + cleanLine(raw), null);
                    return null;
                }
                double v;
                try { v = Double.parseDouble(tok); } catch (NumberFormatException e) {
                    warn("invalid bench.probe.camera (non-numeric value): " + cleanLine(raw), null);
                    return null;
                }
                if (!Double.isFinite(v)) {
                    warn("invalid bench.probe.camera (non-finite value): " + cleanLine(raw), null);
                    return null;
                }
                out[i] = (v == 0.0) ? 0.0 : v;
            }
            if (Math.abs(out[0]) > MAX_CAM_XZ || Math.abs(out[2]) > MAX_CAM_XZ
                || out[1] < -MAX_CAM_Y || out[1] > MAX_CAM_Y
                || out[3] < -MAX_CAM_YAW || out[3] > MAX_CAM_YAW
                || out[4] < -MAX_CAM_PITCH || out[4] > MAX_CAM_PITCH) {
                warn("bench.probe.camera out of range (x/z in [-3e7,3e7], y in [-4096,4096], yaw in [-360,360], pitch in [-90,90]): " + cleanLine(raw), null);
                return null;
            }
            return out;
        }
        /** Parses bench.probe.time (integer world ticks in [0, 4294967295]), returning -1 when unset or invalid. */
        public static long parseTime(String raw) {
            if (raw == null) return -1L;
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) return -1L;
            long v;
            try { v = Long.parseLong(trimmed); } catch (NumberFormatException e) {
                warn("invalid bench.probe.time (expected integer ticks in [0, " + MAX_WORLD_TIME + "]): " + cleanLine(raw), null);
                return -1L;
            }
            if (v < 0L || v > MAX_WORLD_TIME) {
                warn("bench.probe.time out of range (expected [0, " + MAX_WORLD_TIME + "]): " + cleanLine(raw), null);
                return -1L;
            }
            return v;
        }
        /** Parses bench.probe.rd (integer render distance in [2, 64]), returning -1 when unset or invalid. */
        public static int parseRd(String raw) {
            if (raw == null) return -1;
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) return -1;
            int v;
            try { v = Integer.parseInt(trimmed); } catch (NumberFormatException e) {
                warn("invalid bench.probe.rd (expected integer in [" + MIN_RENDER_DIST + ", " + MAX_RENDER_DIST + "]): " + cleanLine(raw), null);
                return -1;
            }
            if (v < MIN_RENDER_DIST || v > MAX_RENDER_DIST) {
                warn("bench.probe.rd out of range (expected [" + MIN_RENDER_DIST + ", " + MAX_RENDER_DIST + "]): " + cleanLine(raw), null);
                return -1;
            }
            return v;
        }
        /**
         * Parses bench.probe.minChunks (non-negative integer or "auto" -> circular inner-ring
         * ChunkTrackingView.isWithinDistance count with buffer 1 for min(rd, 32)), returning 0 when unset or invalid.
         */
        public static int parseMinChunks(String raw, int rd) {
            if (raw == null) return 0;
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) return 0;
            if ("auto".equalsIgnoreCase(trimmed)) {
                if (rd <= 0) {
                    warn("bench.probe.minChunks=auto ignored because bench.probe.rd is unset", null);
                    return 0;
                }
                return circularChunkCount(Math.min(rd, AUTO_MIN_CHUNKS_MAX_RD), 1);
            }
            int v;
            try { v = Integer.parseInt(trimmed); } catch (NumberFormatException e) {
                warn("invalid bench.probe.minChunks (expected integer >= 0 or 'auto'): " + cleanLine(raw), null);
                return 0;
            }
            if (v < 0) {
                warn("bench.probe.minChunks out of range (expected >= 0): " + cleanLine(raw), null);
                return 0;
            }
            return Math.min(v, MAX_MIN_CHUNKS);
        }
        /** Counts chunks matching ChunkTrackingView.isWithinDistance (dx = max(0, |x| - buf), dx^2 + dz^2 < r^2). */
        private static int circularChunkCount(int r, int buf) {
            int limit = r + buf;
            int r2 = r * r;
            int count = 0;
            for (int x = -limit; x <= limit; x++) {
                int dx = Math.max(0, Math.abs(x) - buf);
                int dx2 = dx * dx;
                for (int z = -limit; z <= limit; z++) {
                    int dz = Math.max(0, Math.abs(z) - buf);
                    if (dx2 + dz * dz < r2) count++;
                }
            }
            return count;
        }
        /** Parses bench.probe.panDegPerSec (finite degrees/sec in [-36000, 36000]), returning 0.0 when unset or invalid. */
        public static double parsePanDegPerSec(String raw) {
            if (raw == null) return 0.0;
            String tok = raw.trim();
            if (tok.isEmpty()) return 0.0;
            if (isUnsupportedFloatLiteral(tok)) {
                warn("invalid bench.probe.panDegPerSec (unsupported float literal): " + cleanLine(raw), null);
                return 0.0;
            }
            double v;
            try { v = Double.parseDouble(tok); } catch (NumberFormatException e) {
                warn("invalid bench.probe.panDegPerSec (non-numeric value): " + cleanLine(raw), null);
                return 0.0;
            }
            if (!Double.isFinite(v) || Math.abs(v) > MAX_PAN_DEG_PER_SEC) {
                warn("bench.probe.panDegPerSec out of range (expected finite in [-36000, 36000]): " + cleanLine(raw), null);
                return 0.0;
            }
            return v == 0.0 ? 0.0 : v;
        }
        /** Parses bench.probe.flyVel ("vx,vy,vz" blocks/sec), returning null when unset, zero, or invalid. */
        public static double[] parseFlyVel(String raw) {
            if (raw == null) return null;
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) return null;
            String[] parts = trimmed.split(",", -1);
            if (parts.length != 3) {
                warn("invalid bench.probe.flyVel (expected 3 comma-separated numbers vx,vy,vz): " + cleanLine(raw), null);
                return null;
            }
            double[] out = new double[3];
            boolean anyNonZero = false;
            for (int i = 0; i < 3; i++) {
                String tok = parts[i].trim();
                if (tok.isEmpty() || isUnsupportedFloatLiteral(tok)) {
                    warn("invalid bench.probe.flyVel (bad component): " + cleanLine(raw), null);
                    return null;
                }
                double v;
                try { v = Double.parseDouble(tok); } catch (NumberFormatException e) {
                    warn("invalid bench.probe.flyVel (non-numeric value): " + cleanLine(raw), null);
                    return null;
                }
                if (!Double.isFinite(v) || Math.abs(v) > MAX_FLY_VEL) {
                    warn("bench.probe.flyVel out of range (expected finite in [-10000, 10000]): " + cleanLine(raw), null);
                    return null;
                }
                out[i] = v == 0.0 ? 0.0 : v;
                if (out[i] != 0.0) anyNonZero = true;
            }
            return anyNonZero ? out : null;
        }
        private static boolean isUnsupportedFloatLiteral(String tok) {
            char last = tok.charAt(tok.length() - 1);
            return tok.indexOf('x') >= 0 || tok.indexOf('X') >= 0 || last == 'd' || last == 'D' || last == 'f' || last == 'F';
        }
        /** Parses bench.probe.weather ("clear", "rain", or "thunder"), returning null when unset or invalid. */
        public static String parseWeather(String raw) {
            if (raw == null) return null;
            String t = raw.trim().toLowerCase(Locale.ROOT);
            if (t.isEmpty()) return null;
            if ("clear".equals(t) || "rain".equals(t) || "thunder".equals(t)) return t;
            warn("invalid bench.probe.weather (expected clear, rain, or thunder): " + cleanLine(raw), null);
            return null;
        }
        /** Parses bench.probe.cmds (semicolon-separated commands), returning null when unset or empty. */
        public static String[] parseCmds(String raw) {
            if (raw == null || raw.trim().isEmpty()) return null;
            String[] parts = raw.split(";");
            List<String> list = new ArrayList<String>(parts.length);
            for (int i = 0; i < parts.length; i++) {
                String c = parts[i].trim();
                if (!c.isEmpty()) list.add(c);
            }
            return list.isEmpty() ? null : list.toArray(new String[list.size()]);
        }
        /** Parses bench.probe.flight ("x0,y0,z0,yaw0,pitch0;x1,y1,z1,yaw1,pitch1;..."), requiring >= 2 valid waypoints. */
        public static double[][] parseFlight(String raw) {
            if (raw == null || raw.trim().isEmpty()) return null;
            String[] parts = raw.split(";");
            List<double[]> list = new ArrayList<double[]>(parts.length);
            for (int i = 0; i < parts.length; i++) {
                String seg = parts[i].trim();
                if (seg.isEmpty()) continue;
                double[] wp = parseCamera(seg);
                if (wp == null) {
                    warn("invalid bench.probe.flight waypoint #" + i + ": " + cleanLine(seg), null);
                    return null;
                }
                list.add(wp);
            }
            if (list.size() < 2) {
                warn("invalid bench.probe.flight (expected at least 2 waypoints): " + cleanLine(raw), null);
                return null;
            }
            return list.toArray(new double[list.size()][]);
        }
        /** Wraps an angle in degrees into [-180, 180]. */
        public static double wrapDegrees(double deg) {
            double d = deg % 360.0;
            if (d >= 180.0) d -= 360.0;
            if (d < -180.0) d += 360.0;
            return d == 0.0 ? 0.0 : d;
        }
        private static double catmullRom(double p0, double p1, double p2, double p3, double u) {
            double u2 = u * u, u3 = u2 * u;
            return 0.5 * ((2.0 * p1)
                + (-p0 + p2) * u
                + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * u2
                + (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * u3);
        }
        /** Interpolates a flight path at normalized t in [0, 1] (linear for 2 waypoints, Catmull-Rom for 3+, shortest-angle yaw). */
        public static void interpolateFlight(double[][] wps, double t, double[] out) {
            int n = wps.length;
            double tc = t <= 0.0 ? 0.0 : (t >= 1.0 ? 1.0 : t);
            if (n == 2) {
                double[] a = wps[0], b = wps[1];
                out[0] = a[0] + (b[0] - a[0]) * tc;
                out[1] = a[1] + (b[1] - a[1]) * tc;
                out[2] = a[2] + (b[2] - a[2]) * tc;
                out[3] = wrapDegrees(a[3] + wrapDegrees(b[3] - a[3]) * tc);
                out[4] = Math.max(-90.0, Math.min(90.0, a[4] + (b[4] - a[4]) * tc));
                return;
            }
            double scaled = tc * (n - 1);
            int seg = (int) Math.floor(scaled);
            if (seg >= n - 1) seg = n - 2;
            double u = scaled - seg;
            double[] p0 = wps[Math.max(0, seg - 1)];
            double[] p1 = wps[seg];
            double[] p2 = wps[seg + 1];
            double[] p3 = wps[Math.min(n - 1, seg + 2)];
            out[0] = catmullRom(p0[0], p1[0], p2[0], p3[0], u);
            out[1] = catmullRom(p0[1], p1[1], p2[1], p3[1], u);
            out[2] = catmullRom(p0[2], p1[2], p2[2], p3[2], u);
            double y1 = p1[3];
            double y0 = y1 + wrapDegrees(p0[3] - y1);
            double y2 = y1 + wrapDegrees(p2[3] - y1);
            double y3 = y2 + wrapDegrees(p3[3] - y2);
            out[3] = wrapDegrees(catmullRom(y0, y1, y2, y3, u));
            double pitch = catmullRom(p0[4], p1[4], p2[4], p3[4], u);
            out[4] = Math.max(-90.0, Math.min(90.0, pitch));
        }
        public static void setSwapLoader(ClassLoader cl) { if (cl != null) swapCl = cl; }
        public static void setGlLoader(ClassLoader cl) { glCl = cl; }
        public static void markEarlyDisplay() { earlyDisplaySeen = true; }
        public static void markRenderpearlSeen() { renderpearlSeen = true; }
        public static synchronized void setMc(String name, ClassLoader cl) {
            mcName = name; mcCl = cl; mcState = 0; mcInspectRetries = 0; hudApplied = false; overridesApplied = false;
            clearMcHandles();
        }
        /** Returns true when the calling thread belongs to an earlydisplay/FML worker pool rather than the MC render thread. */
        public static boolean isIgnoredThread(Thread t) {
            if (t == null) return true;
            String name = t.getName();
            if (name == null || name.isEmpty()) return false;
            String low = name.toLowerCase(Locale.ROOT);
            return low.startsWith("pool-")
                || low.startsWith("fml")
                || low.contains("earlydisplay")
                || low.contains("earlywindow")
                || low.contains("forkjoinpool")
                || low.startsWith("worker-")
                || low.startsWith("bootstrap");
        }
        private static boolean isEarlyDisplayStack(Thread cur) {
            StackTraceElement[] st = cur.getStackTrace();
            for (int i = 0; i < st.length; i++) {
                String cn = st[i].getClassName();
                if (cn.startsWith("net.neoforged.fml.earlydisplay.")
                    || cn.startsWith("net.minecraftforge.fml.earlydisplay.")
                    || cn.startsWith("net.neoforged.fml.loading.ImmediateWindowHandler")
                    || cn.startsWith("net.minecraftforge.fml.loading.ImmediateWindowHandler")) {
                    return true;
                }
            }
            return false;
        }
        public static void onGlfw(long win) {
            int s = state;
            if (s == 2 && Thread.currentThread() == renderThread) recordFrame();
            else if ((s >= 0 && s < 2) || s == 7) slow(1, win);
        }
        public static void onSdl(long win) {
            if (renderpearlSeen) return;
            int s = state;
            if (s == 3 && Thread.currentThread() == renderThread) recordFrame();
            else if ((s >= 0 && s < 2) || s == 7) slow(2, win);
        }
        public static void onDisplay() {
            int s = state;
            if (s == 4 && Thread.currentThread() == renderThread) recordFrame();
            else if ((s >= 0 && s < 2) || s == 7) slow(3, 0L);
        }
        public static void onRenderpearlBlit(Object view) {
            if (view != null && view != lastBlitView) {
                lastBlitView = view;
                if (!renderpearlSeen) renderpearlSeen = true;
            }
        }
        public static void onRenderpearl(Object surface) {
            int s = state;
            if (s == 6 && Thread.currentThread() == renderThread) recordFrame();
            else if ((s >= 0 && s < 2) || s == 7) {
                if (!renderpearlSeen) renderpearlSeen = true;
                if (surface != null) lastSurface = surface;
                slow(4, 0L);
            }
        }
        public static void recordFrame() {
            long now = System.nanoTime(), d = now - prevNs; prevNs = now; int i = count; long[] buf = samples;
            if (i < buf.length) {
                buf[i++] = d > 0L ? d : 1L;
                count = i;
                long dl = sampleDeadlineNs;
                if (i == buf.length || (dl != 0L && now - dl >= 0L)) finish();
                else if (reqFlight != null) stepFlight(now);
                else if (motionActive) stepCameraMotion(now);
            }
        }
        private static void recordPreSampleFrame(int k, long now) {
            if (!recordT0) return;
            if (t0Kind == 0) t0Kind = k;
            else if (t0Kind != k) return;
            if (firstPresentNs == 0L) {
                firstPresentNs = now;
                preSamplePrevNs = now;
                return;
            }
            long d = now - preSamplePrevNs;
            preSamplePrevNs = now;
            if (d < 0L) d = 0L;
            preSampleFrames++;
            if (d > preSampleMaxNs) preSampleMaxNs = d;
            if (d > SPIKE_16_7_NS) preSampleGt16++;
            if (d > SPIKE_33_3_NS) preSampleGt33++;
            if (d > SPIKE_100_NS) preSampleGt100++;
        }
        private static synchronized void slow(int k, long win) {
            if (finished || inFinish || inIrisReload || state < 0) return;
            if (k == 2 && renderpearlSeen) return;
            if (state == 7) {
                if (kind == k && Thread.currentThread() == renderThread) stepIrisSwap();
                return;
            }
            if (state >= 2) return;
            Thread cur = Thread.currentThread();
            if (isIgnoredThread(cur)) return;
            if (renderThread != null && cur != renderThread) return;
            if (state == 0 && earlyDisplaySeen && isEarlyDisplayStack(cur)) return;
            if (firstFrameNs == 0L) {
                firstFrameNs = System.nanoTime();
                firstFrameMs = (firstFrameNs - startNs) * 1e-6;
            }
            if (kind != 0 && kind != k) return;
            if (recordT0) recordPreSampleFrame(k, System.nanoTime());
            if (mcName == null && (waitWorld || earlyDisplaySeen)) return;
            if (state == 0) {
                if (!isReady(cur)) return;
                kind = k; if (win != 0L) lastWin = win;
                renderThread = cur;
                if (glInfoState == 0) captureGlInfo(false);
                long now = System.nanoTime(); if (!splashDone) emitSplash(now);
                worldJoinNs = now;
                joinMs = (now - splashNs) * 1e-6;
                applyHideHudAndHand();
                if (hideHud && !hudHidden) {
                    failTrial("hideHud requested but HUD could not be hidden on " + (mcName != null ? mcName : "unknown client"));
                    return;
                }
                if (hideHand && !handHidden) {
                    failTrial("hideHand requested but hand could not be hidden on " + (mcName != null ? mcName : "unknown client"));
                    return;
                }
                applyTrialOverrides();
                warmLeft = warmCfg; state = 1;
                long tNow = System.nanoTime();
                if (settleDelayNs > 0L) {
                    settleDeadlineNs = tNow + settleDelayNs;
                    settlePending = true;
                    postOverrideStarted = false;
                } else {
                    settlePending = false;
                    if (!serverOverridesPending) {
                        postOverrideStarted = true;
                        if (waitChunks) beginChunkWait(tNow);
                        else beginWarmup(tNow);
                    } else {
                        postOverrideStarted = false;
                    }
                }
            } else if (state == 1) {
                if (win != 0L) lastWin = win;
                if (glInfoState == 0) captureGlInfo(false);
                long now = System.nanoTime();
                if (serverOverridesPending) {
                    if (serverOverrideDeadlineNs != 0L && now - serverOverrideDeadlineNs >= 0L) {
                        serverOverridesPending = false;
                        serverOverridesTimedOut = true;
                        warn("server overrides timed out after " + (SERVER_OVERRIDE_TIMEOUT_NS / 1_000_000L) + " ms; proceeding", null);
                    } else if (!serverOverridesInFlight && now - serverOverrideNextNs >= 0L) {
                        retryServerOverrides(now);
                    }
                }
                if (settlePending) {
                    if (now - settleDeadlineNs < 0L) return;
                    settlePending = false;
                }
                if (serverOverridesPending) return;
                if (!postOverrideStarted) {
                    postOverrideStarted = true;
                    if (waitChunks) beginChunkWait(now);
                    else beginWarmup(now);
                    return;
                }
                if (chunkWaitPending) {
                    if (!pollChunkWait(now)) return;
                    chunkWaitPending = false;
                    beginWarmup(now);
                    return;
                }
                if (warmLeft > 0) warmLeft--;
                if (warmLeft <= 0 && (warmDeadlineNs == 0L || now - warmDeadlineNs >= 0L)) beginSampling();
            }
        }
        private static void beginWarmup(long now) {
            warmDeadlineNs = warmDurationNs > 0L ? (now + warmDurationNs) : 0L;
            if (warmLeft <= 0 && warmDurationNs <= 0L) beginSampling();
        }
        private static void beginChunkWait(long now) {
            chunkWaitStartNs = now;
            chunkWaitDeadlineNs = now + chunkWaitTimeoutNs;
            chunkQuietSinceNs = 0L;
            chunkNextPollNs = now;
            lastQuietLoadedChunks = -1;
            chunkWaitPending = true;
        }
        private static boolean pollChunkWait(long now) {
            if (now - chunkNextPollNs < 0L) return false;
            chunkNextPollNs = now + CHUNK_POLL_NS;
            int st = checkChunksRendered();
            int lc = queryLoadedChunks();
            if (lc >= 0) loadedChunks = lc;
            if (st < 0 || (minChunks > 0 && lc == -1)) {
                chunksSettled = false;
                chunkWaitMs = (now - chunkWaitStartNs) * 1e-6;
                String why = st < 0 ? "hasRenderedAllSections unavailable" : "getLoadedChunksCount unavailable for minChunks=" + minChunks;
                System.out.println("[BenchProbe] chunks_settled=unavailable");
                System.out.flush();
                if (requireChunksSettled) {
                    failTrial("waitChunks could not query chunk readiness (" + why + ")");
                    return false;
                }
                return true;
            }
            boolean ready = st == 1 && lc != -2 && (minChunks <= 0 || lc >= minChunks);
            if (ready) {
                if (chunkQuietSinceNs == 0L || (lc >= 0 && lc != lastQuietLoadedChunks)) {
                    chunkQuietSinceNs = now;
                    lastQuietLoadedChunks = lc;
                }
                if (now - chunkQuietSinceNs >= CHUNK_QUIET_NS) {
                    chunksSettled = true;
                    chunkWaitMs = (now - chunkWaitStartNs) * 1e-6;
                    sampleChunkStats();
                    System.out.println("[BenchProbe] chunks_settled=true wait_ms=" + fmt(chunkWaitMs, 1)
                        + " loaded_chunks=" + (loadedChunks >= 0 ? Integer.toString(loadedChunks) : "null")
                        + " rendered_sections=" + (renderedSections >= 0 ? Integer.toString(renderedSections) : "null")
                        + (minChunks > 0 ? " min_chunks=" + minChunks : ""));
                    System.out.flush();
                    return true;
                }
            } else {
                chunkQuietSinceNs = 0L;
                lastQuietLoadedChunks = -1;
            }
            if (now - chunkWaitDeadlineNs >= 0L) {
                chunksSettled = false;
                chunkWaitMs = (now - chunkWaitStartNs) * 1e-6;
                sampleChunkStats();
                String detail = "waitChunks timed out after " + fmt(chunkWaitMs, 1) + " ms"
                    + " (loaded_chunks=" + (loadedChunks >= 0 ? Integer.toString(loadedChunks) : "null")
                    + ", rendered_sections=" + (renderedSections >= 0 ? Integer.toString(renderedSections) : "null")
                    + ", min_chunks=" + minChunks + ")";
                if (requireChunksSettled) {
                    failTrial(detail);
                    return false;
                }
                warn(detail + "; proceeding with pending chunks", null);
                return true;
            }
            return false;
        }
        private static void ensureLevelRendererField(Object mc, String name) {
            if (chunkHookProbed) return;
            chunkHookProbed = true;
            if ("fgo".equals(name)) fLevelRenderer = findFTypeName(mc.getClass(), "gex", "f");
            else if ("net.minecraft.class_310".equals(name)) fLevelRenderer = findIntermediaryField(mc.getClass(), "net.minecraft.class_761", "field_1769");
            else fLevelRenderer = findF(mc.getClass(), "levelRenderer");
            makeAccessible(fLevelRenderer);
        }
        /** Returns loaded chunk count >= 0, -2 if mc/level/chunkSource is temporarily null, or -1 if hook unavailable. */
        private static int queryLoadedChunks() {
            String name = mcName;
            if (name == null) return -1;
            if (mcState == 0) inspectMcClass();
            if (mInst == null || fLvl == null) return -1;
            try {
                Object mc = mInst.invoke(null);
                if (mc == null) return -2;
                Object lvl = fLvl.get(mc);
                if (lvl == null) return -2;
                if (!chunkSourceProbed) {
                    Method mCs = optMethod(lvl.getClass(), "getChunkSource");
                    if (mCs != null && mCs.getReturnType() != void.class) mGetChunkSource = mCs;
                    chunkSourceProbed = true;
                }
                if (mGetChunkSource == null) return -1;
                Object cs = mGetChunkSource.invoke(lvl);
                if (cs == null) return -2;
                if (mGetLoadedChunksCount == null) {
                    Method mCnt = optMethod(cs.getClass(), "getLoadedChunksCount");
                    if (mCnt != null && mCnt.getReturnType() == int.class) mGetLoadedChunksCount = mCnt;
                    else return -1;
                }
                int n = ((Number) mGetLoadedChunksCount.invoke(cs)).intValue();
                return n >= 0 ? n : -1;
            } catch (Throwable t) {
                return -1;
            }
        }
        /** Returns rendered section count via LevelRenderer or 26.4+ LevelExtractor, or -1 if unavailable. */
        private static int queryRenderedSections() {
            String name = mcName;
            if (name == null) return -1;
            if (mcState == 0) inspectMcClass();
            if (mInst == null) return -1;
            try {
                Object mc = mInst.invoke(null);
                if (mc == null) return -1;
                ensureLevelRendererField(mc, name);
                if (!renderedSecProbed) {
                    if (fLevelRenderer != null) {
                        Object lr = fLevelRenderer.get(mc);
                        if (lr != null) {
                            Method cand = optMethod(lr.getClass(), "countRenderedSections");
                            if (cand != null && cand.getReturnType() == int.class) {
                                mCountRenderedSections = cand;
                                renderedSecOnExtractor = false;
                                renderedSecProbed = true;
                            }
                        }
                    }
                    if (!renderedSecProbed) {
                        // Minecraft 26.4+ moved countRenderedSections() to mc.levelExtractor.
                        if (fLevelExtractor == null) {
                            fLevelExtractor = findF(mc.getClass(), "levelExtractor");
                            makeAccessible(fLevelExtractor);
                        }
                        if (fLevelExtractor != null) {
                            Object le = fLevelExtractor.get(mc);
                            if (le != null) {
                                Method cand = optMethod(le.getClass(), "countRenderedSections");
                                if (cand != null && cand.getReturnType() == int.class) {
                                    mCountRenderedSections = cand;
                                    renderedSecOnExtractor = true;
                                }
                                renderedSecProbed = true;
                            }
                        } else if (fLevelRenderer == null || fLevelRenderer.get(mc) != null) {
                            renderedSecProbed = true;
                        }
                    }
                }
                if (mCountRenderedSections == null) return -1;
                Object target = renderedSecOnExtractor
                    ? (fLevelExtractor != null ? fLevelExtractor.get(mc) : null)
                    : (fLevelRenderer != null ? fLevelRenderer.get(mc) : null);
                if (target == null) return -1;
                int n = ((Number) mCountRenderedSections.invoke(target)).intValue();
                return n >= 0 ? n : -1;
            } catch (Throwable t) {
                return -1;
            }
        }
        private static void sampleChunkStats() {
            int lc = queryLoadedChunks();
            if (lc >= 0) loadedChunks = lc;
            int rs = queryRenderedSections();
            if (rs >= 0) renderedSections = rs;
        }
        /** Returns 1 if all sections finished compiling, 0 if still busy, -1 if hook unavailable. */
        private static int checkChunksRendered() {
            String name = mcName;
            if (name == null) return -1;
            if (mcState == 0) inspectMcClass();
            if (mInst == null) return -1;
            try {
                Object mc = mInst.invoke(null);
                if (mc == null) return 0;
                boolean obf21 = "fgo".equals(name);
                ensureLevelRendererField(mc, name);
                if (fLevelRenderer == null) return -1;
                Object lr = fLevelRenderer.get(mc);
                if (lr == null) return 0;
                if (mHasRenderedAll == null) {
                    Method cand = obf21
                        ? optMethod(lr.getClass(), "q")
                        : optMethod(lr.getClass(), "hasRenderedAllSections");
                    if (cand != null && cand.getReturnType() == boolean.class) {
                        mHasRenderedAll = cand;
                    } else {
                        return -1;
                    }
                }
                Object res = mHasRenderedAll.invoke(lr);
                if (!Boolean.TRUE.equals(res)) return 0;
                String marrowPending = System.getProperty("marrow.probe.terrainPending");
                if (marrowPending != null) {
                    try {
                        if (Long.parseLong(marrowPending.trim()) > 0L) return 0;
                    } catch (NumberFormatException ignored) {
                        return 0;
                    }
                }
                return 1;
            } catch (Throwable t) {
                warnOnce(524288, "waitChunks hasRenderedAllSections check failed", t);
                return -1;
            }
        }
        private static void beginSampling() {
            if (reqWeather != null && mcState == 1 && mInst != null) {
                try {
                    Object mc = mInst.invoke(null);
                    if (mc != null) applyClientWeather(mc, reqWeather);
                } catch (Throwable t) {
                    warnOnce(1L << 31, "beginSampling client weather refresh failed", t);
                }
            }
            queryViewport();
            startGlW = glW;
            startGlH = glH;
            querySurfaceAndThrottle();
            sampleMem();
            if (reqFlight != null) {
                motionActive = false;
                prepareFlight();
            } else if (panDegPerSec != 0.0 || flyVel != null || freezeCamera) {
                prepareCameraMotion();
            } else {
                motionActive = false;
            }
            System.out.println("[BenchProbe] sampling_start");
            System.out.flush();
            sampleStartEpochMs = System.currentTimeMillis();
            long now = System.nanoTime();
            sampleStartNs = prevNs = now;
            samplingStartMs = (now - startNs) * 1e-6;
            if (reqFlight != null) flightNextServerSyncNs = now + FLIGHT_SERVER_SYNC_NS;
            sampleDeadlineNs = sampleDurationNs > 0L ? (now + sampleDurationNs) : 0L;
            if (motionActive && reqFlight == null) stepCameraMotion(now);
            state = kind == 4 ? 6 : (1 + kind);
        }
        private static void emitSplash(long now) { splashDone = true; splashNs = now; coldMs = (now - startNs) * 1e-6; System.out.println("[BenchProbe] splash_done"); System.out.flush(); }
        private static void inspectMcClass() {
            String name = mcName;
            ClassLoader cl = mcCl;
            if (name == null) return;
            try {
                Class<?> c = Class.forName(name, false, cl);
                boolean fabricInt = "net.minecraft.class_310".equals(name);
                if (fabricInt) {
                    // Fabric Intermediary MinecraftClient: method_1551 getInstance, field_1687 world,
                    // field_1755 currentScreen, field_18175 overlay, field_1696 thread (field_1704 inGameHud).
                    Method cand = optMethod(c, "method_1551");
                    if (cand != null && Modifier.isStatic(cand.getModifiers()) && cand.getReturnType() == c) mInst = cand;
                    if (mInst == null) mInst = findUniqueStaticMethod(c, c);
                    fLvl = findIntermediaryField(c, "net.minecraft.class_638", "field_1687");
                    fScr = findIntermediaryField(c, "net.minecraft.class_437", "field_1755");
                    fOv = findIntermediaryField(c, "net.minecraft.class_4071", "field_18175");
                    fGameThread = findFType(c, Thread.class, "field_1696");
                    if (fGameThread == null) fGameThread = findUniqueInstanceFieldByType(c, Thread.class);
                } else {
                    for (String n : new String[] { "getInstance", "Q", "B", "func_71410_x", "getMinecraft" }) {
                        if (mInst == null) {
                            Method cand = optMethod(c, n);
                            if (cand != null && Modifier.isStatic(cand.getModifiers())) mInst = cand;
                        }
                    }
                    fLvl = findF(c, "level", "r", "f", "field_71441_e", "theWorld");
                    fScr = findF(c, "screen", "y", "n", "field_71462_r", "currentScreen");
                    fOv = findF(c, "overlay", "aW");
                    if (fScr == null || fOv == null) {
                        fGui = findF(c, "gui");
                        makeAccessible(fGui);
                    }
                    fGameThread = findFType(c, Thread.class, "gameThread", "aY");
                }
                if (fOv != null) {
                    try { fOv.setAccessible(true); } catch (Throwable e) { fOv = null; warnOnce(1, "overlay field inaccessible", e); }
                }
                if (fGameThread != null) {
                    try { fGameThread.setAccessible(true); } catch (Throwable e) { fGameThread = null; warnOnce(8192, "gameThread field inaccessible", e); }
                }
                if (mInst != null && fLvl != null) {
                    mcState = 1;
                } else {
                    mcState = -1;
                    String missing = (mInst == null && fLvl == null) ? "instance getter and level field"
                        : (mInst == null ? "instance getter" : "level field");
                    warnOnce(2, "Minecraft class inspection missing " + missing + " on " + name, null);
                }
            } catch (ClassNotFoundException e) {
                if (++mcInspectRetries >= 60) {
                    mcState = -1;
                    warnOnce(2, "Minecraft class inspection failed after retries", e);
                }
            } catch (Throwable t) {
                mcState = -1;
                warnOnce(2, "Minecraft class inspection failed", t);
            }
        }
        private static boolean isReady(Thread cur) {
            if (!waitWorld) return ++boot > delay;
            if (mcName == null) return false;
            if (mcState == 0) inspectMcClass();
            if (mcState == 0) return false;
            if (mcState < 0) {
                failTrial("Minecraft class inspection failed for " + mcName + " with waitWorld=true");
                return false;
            }
            try {
                Object mc = mInst.invoke(null); if (mc == null) return false;
                if (fGameThread != null && fGameThread.get(mc) != cur) return false;
                Object lvl = fLvl.get(mc), scr = fScr != null ? fScr.get(mc) : null, ov = fOv != null ? fOv.get(mc) : null;
                if ((fScr == null || fOv == null) && fGui != null) {
                    Object gui = fGui.get(mc);
                    if (gui != null) {
                        if (fScr == null) {
                            if (mGuiScreen == null) mGuiScreen = optMethod(gui.getClass(), "screen");
                            if (mGuiScreen != null) scr = mGuiScreen.invoke(gui);
                        }
                        if (fOv == null) {
                            if (mGuiOverlay == null) mGuiOverlay = optMethod(gui.getClass(), "overlay");
                            if (mGuiOverlay != null) ov = mGuiOverlay.invoke(gui);
                        }
                    }
                }
                if (!splashDone && ov == null && (scr != null || lvl != null)) emitSplash(System.nanoTime());
                if (lvl != null && scr == null && ov == null) return ++settleCur >= settleNeed + delay;
                settleCur = 0;
            } catch (Throwable t) { warnOnce(4, "Minecraft state read failed", t); }
            return false;
        }
        private static Object resolveOptions(Object mc, String name) throws IllegalAccessException {
            if (fOpts == null) {
                if ("fgo".equals(name)) fOpts = findFTypeName(mc.getClass(), "fgs", "m");
                else if ("bao".equals(name)) fOpts = findFTypeName(mc.getClass(), "bbj", "u");
                else if ("net.minecraft.class_310".equals(name)) fOpts = findIntermediaryField(mc.getClass(), "net.minecraft.class_315", "field_1690");
                else fOpts = findF(mc.getClass(), "options", "gameSettings", "field_71474_y");
                makeAccessible(fOpts);
            }
            return fOpts != null ? fOpts.get(mc) : null;
        }
        /** Minecraft 26.4+: hides HUD (and first-person hand) via mc.gui.hud.isHidden() / toggle(). */
        private static boolean tryHideHud26(Object mc) {
            try {
                if (fGui == null) { fGui = findF(mc.getClass(), "gui"); makeAccessible(fGui); }
                Object gui = fGui != null ? fGui.get(mc) : null;
                if (gui == null) return false;
                Field fHud = findF(gui.getClass(), "hud");
                makeAccessible(fHud);
                Object hud = fHud != null ? fHud.get(gui) : null;
                if (hud == null) return false;
                Method mIs = optMethod(hud.getClass(), "isHidden");
                Method mTog = optMethod(hud.getClass(), "toggle");
                if (mIs == null || mTog == null) return false;
                if (!Boolean.TRUE.equals(mIs.invoke(hud))) mTog.invoke(hud);
                return Boolean.TRUE.equals(mIs.invoke(hud));
            } catch (Throwable t) {
                return false;
            }
        }
        private static void applyHideHudAndHand() {
            String name = mcName;
            if ((!hideHud && !hideHand) || hudApplied || name == null) return;
            if (mcState == 0) inspectMcClass();
            if (mcState <= 0 || mInst == null) return;
            hudApplied = true;
            try {
                Object mc = mInst.invoke(null);
                if (mc == null) { hudApplied = false; return; }
                boolean obf21 = "fgo".equals(name);
                boolean obf17 = "bao".equals(name);
                boolean fabricInt = "net.minecraft.class_310".equals(name);
                if (hideHud) {
                    Object opts = resolveOptions(mc, name);
                    if (opts != null) {
                        if (fHideGui == null) {
                            if (obf21) fHideGui = findFType(opts.getClass(), boolean.class, "Y");
                            else if (obf17) fHideGui = findFType(opts.getClass(), boolean.class, "av");
                            else if (fabricInt) fHideGui = findFType(opts.getClass(), boolean.class, "field_1842", "hudHidden");
                            else fHideGui = findFType(opts.getClass(), boolean.class, "hideGui", "hideGUI", "field_74319_N");
                            makeAccessible(fHideGui);
                        }
                        if (fHideGui != null) {
                            fHideGui.setBoolean(opts, true);
                            hudHidden = true;
                        } else if (tryHideHud26(mc)) {
                            hudHidden = true;
                        } else {
                            warnOnce(1024, "hideHud requested but hideGui field not found on " + opts.getClass().getName(), null);
                        }
                    } else {
                        warnOnce(1024, "hideHud requested but options field unavailable on " + name, null);
                    }
                }
                if (hideHand) {
                    if (fGameRenderer == null) {
                        if (obf21) fGameRenderer = findFTypeName(mc.getClass(), "ges", "j");
                        else if (fabricInt) fGameRenderer = findIntermediaryField(mc.getClass(), "net.minecraft.class_757", "field_1773");
                        else if (!obf17) fGameRenderer = findF(mc.getClass(), "gameRenderer");
                        makeAccessible(fGameRenderer);
                    }
                    Object gr = fGameRenderer != null ? fGameRenderer.get(mc) : null;
                    if (gr != null) {
                        if (mSetRenderHand == null) {
                            Method cand = obf21
                                ? optMethod(gr.getClass(), "a", boolean.class)
                                : optMethod(gr.getClass(), "setRenderHand", boolean.class);
                            if (cand != null && cand.getReturnType() == void.class) mSetRenderHand = cand;
                        }
                        if (mSetRenderHand != null) {
                            try {
                                mSetRenderHand.invoke(gr, Boolean.FALSE);
                                handHidden = true;
                            } catch (Throwable t) {
                                warnOnce(2048, "hideHand setRenderHand(false) failed", t);
                            }
                        } else if (fabricInt) {
                            if (fRenderHand == null) {
                                // Fabric Intermediary GameRenderer.renderHand (setRenderHand only assigns this field).
                                fRenderHand = findFType(gr.getClass(), boolean.class, "field_3992", "renderHand");
                                makeAccessible(fRenderHand);
                            }
                            if (fRenderHand != null) {
                                try {
                                    fRenderHand.setBoolean(gr, false);
                                    handHidden = true;
                                } catch (Throwable t) {
                                    warnOnce(2048, "hideHand renderHand field write failed", t);
                                }
                            } else if (hudHidden) {
                                handHidden = true;
                            } else {
                                warnOnce(2048, "hideHand requested but renderHand toggle not found on " + gr.getClass().getName(), null);
                            }
                        } else if (hudHidden) {
                            handHidden = true;
                        } else {
                            warnOnce(2048, "hideHand requested but setRenderHand not found on " + gr.getClass().getName(), null);
                        }
                    } else if (hudHidden) {
                        handHidden = true;
                    } else if (obf17) {
                        warnOnce(2048, "hideHand without hideHud is unsupported on obfuscated 1.7.10 (bao)", null);
                    } else {
                        warnOnce(2048, "hideHand requested but gameRenderer unavailable on " + name, null);
                    }
                }
            } catch (Throwable t) {
                warnOnce(4096, "applyHideHudAndHand failed", t);
            }
        }
        private static double[] initialCamera() {
            return reqCamera != null ? reqCamera : (reqFlight != null ? reqFlight[0] : null);
        }
        private static void applyTrialOverrides() {
            String name = mcName;
            double[] initCam = initialCamera();
            boolean anyReq = initCam != null || reqSpectator || reqTime >= 0L || reqRd > 0 || reqWeather != null || reqCmds != null;
            if (!anyReq || overridesApplied || name == null) return;
            if (mcState == 0) inspectMcClass();
            if (mcState <= 0 || mInst == null) return;
            overridesApplied = true;
            Object mc;
            try {
                mc = mInst.invoke(null);
            } catch (Throwable t) {
                warnOnce(262144, "applyTrialOverrides failed to read Minecraft instance", t);
                return;
            }
            if (mc == null) { overridesApplied = false; return; }
            boolean obf21 = "fgo".equals(name);
            boolean obf17 = "bao".equals(name);
            boolean fabricInt = "net.minecraft.class_310".equals(name);
            if (reqRd > 0) {
                try {
                    rdApplied = applyRenderDistance(mc, name, obf21, obf17, fabricInt);
                    if (!rdApplied) warnOnce(65536, "rd=" + reqRd + " requested but renderDistance hook unavailable on " + name, null);
                } catch (Throwable t) {
                    warnOnce(65536, "apply renderDistance=" + reqRd + " failed", t);
                }
            }
            if (reqTime >= 0L) {
                try {
                    timeApplied = applyWorldTime(mc, obf21, obf17, fabricInt);
                    if (!timeApplied) warnOnce(32768, "time=" + reqTime + " requested but setDayTime hook unavailable on " + name, null);
                } catch (Throwable t) {
                    warnOnce(32768, "apply world_time_ticks=" + reqTime + " failed", t);
                }
            }
            if (reqWeather != null) {
                try {
                    if (applyClientWeather(mc, reqWeather)) weatherApplied = true;
                } catch (Throwable t) {
                    warnOnce(1L << 31, "apply client weather=" + reqWeather + " failed", t);
                }
            }
            if (initCam != null) {
                try {
                    boolean ok = applyCamera(mc, obf21, obf17, fabricInt, initCam);
                    if (reqCamera != null) cameraApplied = ok;
                    if (!ok) warnOnce(16384, "camera requested but player move hook unavailable on " + name, null);
                } catch (Throwable t) {
                    warnOnce(16384, "apply camera failed", t);
                }
            }
            if (!obf21 && !obf17 && !fabricInt && (initCam != null || reqSpectator || reqTime >= 0L || reqWeather != null || reqCmds != null)) {
                long now = System.nanoTime();
                serverOverridesPending = true;
                serverOverridesTimedOut = false;
                serverOverrideAttempts = 0;
                serverOverrideDeadlineNs = now + SERVER_OVERRIDE_TIMEOUT_NS;
                scheduleServerOverrides(mc, now);
            }
        }
        private static boolean applyClientWeather(Object mc, String w) throws Exception {
            Object lvl = fLvl != null ? fLvl.get(mc) : null;
            if (lvl == null) return false;
            boolean rain = "rain".equals(w) || "thunder".equals(w);
            boolean thunder = "thunder".equals(w);
            Method mRain = optVoidMethod(lvl.getClass(), "setRainLevel", float.class);
            Method mThun = optVoidMethod(lvl.getClass(), "setThunderLevel", float.class);
            if (mRain == null && mThun == null) return false;
            if (mRain != null) mRain.invoke(lvl, Float.valueOf(rain ? 1.0f : 0.0f));
            if (mThun != null) mThun.invoke(lvl, Float.valueOf(thunder ? 1.0f : 0.0f));
            return true;
        }
        private static Object getIntegratedServer(Object mc) {
            if (mc == null) return null;
            try {
                Method mSrv = optMethod(mc.getClass(), "getSingleplayerServer");
                return mSrv != null ? mSrv.invoke(mc) : null;
            } catch (Throwable t) {
                warnOnce(1L << 32, "getSingleplayerServer failed", t);
                return null;
            }
        }
        private static void retryServerOverrides(long now) {
            if (mInst == null || serverOverrideAttempts >= SERVER_MAX_RETRIES) {
                if (serverOverrideAttempts >= SERVER_MAX_RETRIES) {
                    serverOverridesTimedOut = true;
                    warn("server overrides exhausted " + SERVER_MAX_RETRIES + " retries waiting for player; proceeding", null);
                }
                serverOverridesPending = false;
                return;
            }
            try {
                Object mc = mInst.invoke(null);
                if (mc != null) scheduleServerOverrides(mc, now);
                else serverOverrideNextNs = now + SERVER_RETRY_NS;
            } catch (Throwable t) {
                serverOverridesPending = false;
                warnOnce(1L << 32, "retryServerOverrides failed", t);
            }
        }
        private static boolean hasServerOverrideHooks(Class<?> sc) {
            if (optMethod(sc, "getCommands") != null || optMethod(sc, "clockManager") != null) return true;
            if (optVoidMethod(sc, "setWeatherParameters", int.class, int.class, boolean.class, boolean.class) != null) return true;
            Method mPl = optMethod(sc, "getPlayerList");
            return mPl != null && optMethod(mPl.getReturnType(), "getPlayers") != null;
        }
        private static void scheduleServerOverrides(Object mc, long now) {
            final Object server = getIntegratedServer(mc);
            if (!(server instanceof Executor) || !hasServerOverrideHooks(server.getClass())) {
                serverOverridesPending = false;
                return;
            }
            serverOverrideAttempts++;
            serverOverrideNextNs = now + SERVER_RETRY_NS;
            serverOverridesInFlight = true;
            final double[] initCam = initialCamera();
            final boolean hasReqCam = reqCamera != null;
            final boolean spectator = reqSpectator;
            final boolean canRetry = serverOverrideAttempts < SERVER_MAX_RETRIES;
            final long timeTicks = reqTime;
            final String weather = reqWeather;
            final String[] cmds = reqCmds;
            try {
                ((Executor) server).execute(() -> runServerOverrides(server, initCam, hasReqCam, spectator, canRetry, timeTicks, weather, cmds));
            } catch (Throwable t) {
                serverOverridesInFlight = false;
                serverOverridesPending = false;
                warnOnce(1L << 32, "server.execute failed for overrides", t);
            }
        }
        private static void runServerOverrides(Object server, double[] initCam, boolean hasReqCam, boolean spectator, boolean canRetry, long timeTicks, String weather, String[] cmds) {
            boolean keepPending = false;
            try {
                Class<?> sc = server.getClass();
                Method mGetCmds = optMethod(sc, "getCommands");
                Method mMkSrc = optMethod(sc, "createCommandSourceStack");
                Object cmdMgr = mGetCmds != null ? mGetCmds.invoke(server) : null;
                Object rawSrc = mMkSrc != null ? mMkSrc.invoke(server) : null;
                Object quietSrc = rawSrc;
                if (rawSrc != null) {
                    Method mSup = optMethod(rawSrc.getClass(), "withSuppressedOutput");
                    if (mSup != null) quietSrc = mSup.invoke(rawSrc);
                }
                Method mPerf = (cmdMgr != null && rawSrc != null)
                    ? findMethodByNameAndArity(cmdMgr.getClass(), "performPrefixedCommand", 2) : null;

                if (timeTicks >= 0L) {
                    boolean ok = applyServerTime(server, timeTicks);
                    if (!ok && mPerf != null && quietSrc != null) {
                        mPerf.invoke(cmdMgr, quietSrc, "time set " + timeTicks);
                        ok = true;
                    }
                    if (ok) timeApplied = true;
                }
                if (weather != null) {
                    if (applyServerWeather(server, weather)) {
                        weatherApplied = true;
                    } else if (mPerf != null && quietSrc != null) {
                        mPerf.invoke(cmdMgr, quietSrc, "weather " + weather + " 1000000");
                        weatherApplied = true;
                    }
                }
                boolean needPlayer = initCam != null || spectator || (cmds != null && !serverCmdsRan);
                List<?> players = getServerPlayers(server);
                if (needPlayer && (players == null || players.isEmpty())) {
                    if (canRetry) {
                        keepPending = true;
                    } else {
                        serverOverridesTimedOut = true;
                        warn("server overrides exhausted " + SERVER_MAX_RETRIES + " retries waiting for player; proceeding", null);
                    }
                    return; // Retry on next tick until integrated-server player joins.
                }
                boolean specOk = false;
                if (spectator && players != null) {
                    for (Object sp : players) {
                        if (sp != null && setServerPlayerSpectator(sp)) specOk = true;
                    }
                    if (!specOk && mPerf != null && quietSrc != null) {
                        mPerf.invoke(cmdMgr, quietSrc, "gamemode spectator @a");
                    }
                }
                if (initCam != null && players != null) {
                    boolean tpOk = false;
                    for (Object sp : players) {
                        if (sp == null) continue;
                        if (teleportServerPlayer(server, sp, initCam[0], initCam[1], initCam[2], (float) initCam[3], (float) initCam[4])) {
                            tpOk = true;
                        }
                    }
                    if (!tpOk && mPerf != null && quietSrc != null) {
                        mPerf.invoke(cmdMgr, quietSrc, String.format(Locale.ROOT, "tp @a %.4f %.4f %.4f %.2f %.2f",
                            Double.valueOf(initCam[0]), Double.valueOf(initCam[1]), Double.valueOf(initCam[2]),
                            Double.valueOf(initCam[3]), Double.valueOf(initCam[4])));
                        tpOk = true;
                    }
                    if (tpOk && hasReqCam) cameraApplied = true;
                }
                if (cmds != null && !serverCmdsRan && mPerf != null && rawSrc != null) {
                    serverCmdsRan = true;
                    for (int i = 0; i < cmds.length; i++) {
                        String c = cmds[i];
                        try {
                            System.out.println("[BenchProbe] cmd: " + cleanLine(c));
                            mPerf.invoke(cmdMgr, rawSrc, c);
                            cmdsExecuted++;
                        } catch (Throwable ct) {
                            warn("server cmd failed (" + cleanLine(c) + ")", ct);
                        }
                    }
                    System.out.flush();
                }
            } catch (Throwable t) {
                warnOnce(1L << 32, "runServerOverrides failed", t);
            } finally {
                if (!keepPending) serverOverridesPending = false;
                serverOverridesInFlight = false;
            }
        }
        private static boolean applyServerTime(Object server, long ticks) {
            try {
                Method mCm = optMethod(server.getClass(), "clockManager");
                if (mCm == null) return false;
                Object cm = mCm.invoke(server);
                if (cm == null) return false;
                Field fClocks = findF(cm.getClass(), "clocks");
                makeAccessible(fClocks);
                Object mapObj = fClocks != null ? fClocks.get(cm) : null;
                if (!(mapObj instanceof Map) || ((Map<?, ?>) mapObj).isEmpty()) return false;
                Method mSetTicks = findMethodByNameAndArity(cm.getClass(), "setTotalTicks", 2);
                Method mSetPaused = findMethodByNameAndArity(cm.getClass(), "setPaused", 2);
                if (mSetTicks == null) return false;
                boolean any = false;
                for (Object holder : ((Map<?, ?>) mapObj).keySet()) {
                    if (holder == null) continue;
                    mSetTicks.invoke(cm, holder, Long.valueOf(ticks));
                    if (mSetPaused != null) mSetPaused.invoke(cm, holder, Boolean.TRUE);
                    any = true;
                }
                return any;
            } catch (Throwable t) {
                warnOnce(1L << 24, "applyServerTime via ServerClockManager failed", t);
                return false;
            }
        }
        private static boolean applyServerWeather(Object server, String w) {
            boolean rain = "rain".equals(w) || "thunder".equals(w);
            boolean thunder = "thunder".equals(w);
            int clearTicks = rain ? 0 : 1_000_000;
            int weatherTicks = rain ? 1_000_000 : 0;
            boolean ok = false;
            try {
                Method mSw = optVoidMethod(server.getClass(), "setWeatherParameters", int.class, int.class, boolean.class, boolean.class);
                if (mSw != null) {
                    mSw.invoke(server, Integer.valueOf(clearTicks), Integer.valueOf(weatherTicks), Boolean.valueOf(rain), Boolean.valueOf(thunder));
                    ok = true;
                }
                Method mOw = optMethod(server.getClass(), "overworld");
                Object ow = mOw != null ? mOw.invoke(server) : null;
                if (ow != null) {
                    if (!ok) {
                        Method mLw = optVoidMethod(ow.getClass(), "setWeatherParameters", int.class, int.class, boolean.class, boolean.class);
                        if (mLw != null) {
                            mLw.invoke(ow, Integer.valueOf(clearTicks), Integer.valueOf(weatherTicks), Boolean.valueOf(rain), Boolean.valueOf(thunder));
                            ok = true;
                        }
                    }
                    Method mRain = optVoidMethod(ow.getClass(), "setRainLevel", float.class);
                    Method mThun = optVoidMethod(ow.getClass(), "setThunderLevel", float.class);
                    if (mRain != null) mRain.invoke(ow, Float.valueOf(rain ? 1.0f : 0.0f));
                    if (mThun != null) mThun.invoke(ow, Float.valueOf(thunder ? 1.0f : 0.0f));
                }
            } catch (Throwable t) {
                warnOnce(1L << 31, "applyServerWeather failed", t);
            }
            return ok;
        }
        private static List<?> getServerPlayers(Object server) {
            try {
                Method mPl = optMethod(server.getClass(), "getPlayerList");
                Object pl = mPl != null ? mPl.invoke(server) : null;
                if (pl == null) return null;
                Method mGp = optMethod(pl.getClass(), "getPlayers");
                Object res = mGp != null ? mGp.invoke(pl) : null;
                return res instanceof List ? (List<?>) res : null;
            } catch (Throwable t) {
                warnOnce(1L << 32, "getServerPlayers failed", t);
                return null;
            }
        }
        private static boolean setServerPlayerSpectator(Object sp) {
            try {
                Class<?> gt = Class.forName("net.minecraft.world.level.GameType", false, sp.getClass().getClassLoader());
                Object spec = gt.getField("SPECTATOR").get(null);
                Method mSet = optMethod(sp.getClass(), "setGameMode", gt);
                if (mSet != null && spec != null) {
                    mSet.invoke(sp, spec);
                    return true;
                }
            } catch (Throwable t) {
                warnOnce(1L << 32, "setServerPlayerSpectator failed", t);
            }
            return false;
        }
        private static boolean teleportServerPlayer(Object server, Object sp, double x, double y, double z, float yaw, float pitch) {
            try {
                Object lvl = null;
                Method mLvl = optMethod(sp.getClass(), "level");
                if (mLvl != null) lvl = mLvl.invoke(sp);
                if (lvl == null) {
                    Method mOw = optMethod(server.getClass(), "overworld");
                    if (mOw != null) lvl = mOw.invoke(server);
                }
                Method mTp8 = findMethodByNameAndArity(sp.getClass(), "teleportTo", 8);
                if (mTp8 != null && lvl != null && mTp8.getParameterTypes()[0].isInstance(lvl)) {
                    mTp8.invoke(sp, lvl, Double.valueOf(x), Double.valueOf(y), Double.valueOf(z),
                        Collections.emptySet(), Float.valueOf(yaw), Float.valueOf(pitch), Boolean.FALSE);
                    Method mDelta = optVoidMethod(sp.getClass(), "setDeltaMovement", double.class, double.class, double.class);
                    if (mDelta != null) mDelta.invoke(sp, Double.valueOf(0.0), Double.valueOf(0.0), Double.valueOf(0.0));
                    return true;
                }
                Method mTp3 = optVoidMethod(sp.getClass(), "teleportTo", double.class, double.class, double.class);
                if (mTp3 != null) {
                    mTp3.invoke(sp, Double.valueOf(x), Double.valueOf(y), Double.valueOf(z));
                    return true;
                }
            } catch (Throwable t) {
                warnOnce(1L << 32, "teleportServerPlayer failed", t);
            }
            return false;
        }
        private static void prepareFlight() {
            double[] w0 = reqFlight[0];
            flightLastCx = ((int) Math.floor(w0[0])) >> 4;
            flightLastCz = ((int) Math.floor(w0[2])) >> 4;
            chunksCrossed = 0;
            flightPlayer = null;
            if (mcState != 1 || mInst == null) return;
            try {
                Object mc = mInst.invoke(null);
                if (mc == null) return;
                if (fPlayer == null) {
                    fPlayer = findFObj(mc.getClass(), "player", "thePlayer", "field_71439_g");
                    makeAccessible(fPlayer);
                }
                Object p = fPlayer != null ? fPlayer.get(mc) : null;
                if (p == null) return;
                bindPoseHandles(mc, p, true, true);
                if (mhAbsSnapTo != null || mhSetPos != null) {
                    flightPlayer = p;
                    applyPose(p, w0[0], w0[1], w0[2], (float) w0[3], (float) w0[4], true);
                    enqueueServerSync(w0[0], w0[1], w0[2], (float) w0[3], (float) w0[4]);
                } else {
                    warnOnce(1L << 25, "flight requested but player pose setters unavailable on " + p.getClass().getName(), null);
                }
            } catch (Throwable t) {
                flightPlayer = null;
                warnOnce(1L << 25, "prepareFlight failed", t);
            }
        }
        private static void stepFlight(long now) {
            double[][] wps = reqFlight;
            if (wps == null) return;
            double t = sampleDurationNs > 0L
                ? (double) (now - sampleStartNs) / (double) sampleDurationNs
                : (double) count / (double) Math.max(1, samples.length);
            interpolateFlight(wps, t, flightPose);
            double x = flightPose[0], y = flightPose[1], z = flightPose[2];
            float yaw = (float) flightPose[3], pitch = (float) flightPose[4];
            int cx = ((int) Math.floor(x)) >> 4;
            int cz = ((int) Math.floor(z)) >> 4;
            if (cx != flightLastCx || cz != flightLastCz) {
                chunksCrossed += Math.abs(cx - flightLastCx) + Math.abs(cz - flightLastCz);
                flightLastCx = cx;
                flightLastCz = cz;
            }
            Object p = flightPlayer;
            if (p != null) {
                try {
                    applyPose(p, x, y, z, yaw, pitch, true);
                } catch (Throwable err) {
                    warnOnce(1L << 25, "stepFlight client move failed", err);
                }
            }
            if (syncServerExec != null && now - flightNextServerSyncNs >= 0L) {
                flightNextServerSyncNs = now + FLIGHT_SERVER_SYNC_NS;
                enqueueServerSync(x, y, z, yaw, pitch);
            }
        }
        private static void saveIntegratedServer() {
            if (mcState != 1 || mInst == null) return;
            try {
                Object mc = mInst.invoke(null);
                final Object server = getIntegratedServer(mc);
                if (!(server instanceof Executor)) return;
                final Method mSave = optMethod(server.getClass(), "saveEverything", boolean.class, boolean.class, boolean.class);
                if (mSave == null) return;
                final CountDownLatch latch = new CountDownLatch(1);
                ((Executor) server).execute(() -> {
                    try {
                        Object ok = mSave.invoke(server, Boolean.FALSE, Boolean.TRUE, Boolean.TRUE);
                        System.out.println("[BenchProbe] saveWorld=" + ok);
                        System.out.flush();
                    } catch (Throwable t) {
                        warn("saveWorld failed", t);
                    } finally {
                        latch.countDown();
                    }
                });
                if (!latch.await(30L, TimeUnit.SECONDS)) {
                    warn("saveWorld timed out after 30s", null);
                }
            } catch (Throwable t) {
                warn("saveIntegratedServer failed", t);
            }
        }
        private static void querySurfaceAndThrottle() {
            Object surf = lastSurface;
            if (surf != null) {
                try {
                    Method mDxgi = optMethod(surf.getClass(), "isDXGI");
                    if (mDxgi != null && mDxgi.getReturnType() == boolean.class) {
                        Object v = mDxgi.invoke(surf);
                        if (v instanceof Boolean) surfaceIsDxgi = (Boolean) v;
                    }
                } catch (Throwable t) {
                    warnOnce(1L << 26, "GpuSurface.isDXGI query failed", t);
                }
            }
            if (mcState == 1 && mInst != null) {
                try {
                    Object mc = mInst.invoke(null);
                    if (mc != null) {
                        Method mTrk = optMethod(mc.getClass(), "getFramerateLimitTracker");
                        Object trk = mTrk != null ? mTrk.invoke(mc) : null;
                        if (trk != null) {
                            Method mRsn = optMethod(trk.getClass(), "getThrottleReason");
                            Object rsn = mRsn != null ? mRsn.invoke(trk) : null;
                            if (rsn != null) {
                                throttleReason = (rsn instanceof Enum) ? ((Enum<?>) rsn).name() : rsn.toString();
                            }
                        }
                    }
                } catch (Throwable t) {
                    warnOnce(1L << 27, "FramerateLimitTracker.getThrottleReason query failed", t);
                }
            }
        }
        private static boolean startIrisSwapToB() {
            if (inIrisReload) return false;
            inIrisReload = true;
            state = STATE_BUSY;
            try {
                Object view = lastBlitView;
                ClassLoader[] cls = { mcCl, view != null ? view.getClass().getClassLoader() : null, Thread.currentThread().getContextClassLoader(), swapCl };
                Class<?> found = null;
                for (int i = 0; i < cls.length; i++) {
                    ClassLoader cl = cls[i];
                    if (cl == null || isDupLoader(cls, i)) continue;
                    try { found = Class.forName("net.irisshaders.iris.Iris", false, cl); break; }
                    catch (ClassNotFoundException ignored) { continue; }
                    catch (Throwable t) {
                        if (t instanceof VirtualMachineError) throw (VirtualMachineError) t;
                        warnOnce(1L << 35, "irisSwap Class.forName failed on " + cl.getClass().getName(), t);
                        continue;
                    }
                }
                if (found == null) {
                    irisSwapError = "net.irisshaders.iris.Iris not found";
                    irisSwapPhase = 3;
                    return false;
                }
                irisCls = found;
                irisCfgObj = found.getMethod("getIrisConfig").invoke(null);
                Object curName = found.getMethod("getCurrentPackName").invoke(null);
                irisSwapPackA = curName != null ? curName.toString() : "";
                long t0 = System.nanoTime();
                irisSwapStartNs = t0;
                invokeIrisReload(irisSwapPack);
                irisSwapABReloadMs = (System.nanoTime() - t0) * 1e-6;
                irisSwapPhase = 1;
                state = 7;
                return true;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) throw (VirtualMachineError) t;
                irisSwapError = String.valueOf(t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t);
                warn("irisSwap A->B failed", t);
                irisSwapPhase = 3;
                return false;
            } finally {
                inIrisReload = false;
            }
        }
        private static void stepIrisSwap() {
            if (finished || inFinish || inIrisReload) return;
            inIrisReload = true;
            state = STATE_BUSY;
            boolean done = false;
            long now = System.nanoTime();
            try {
                if (irisSwapPhase == 1) {
                    irisSwapABTotalMs = (now - irisSwapStartNs) * 1e-6;
                    irisSwapBFallback = Boolean.valueOf(Boolean.TRUE.equals(irisCls.getMethod("isFallback").invoke(null)));
                    long t0 = System.nanoTime();
                    irisSwapStartNs = t0;
                    invokeIrisReload(irisSwapPackA);
                    irisSwapBAReloadMs = (System.nanoTime() - t0) * 1e-6;
                    irisSwapPhase = 2;
                    state = 7;
                    return;
                }
                if (irisSwapPhase == 2) {
                    irisSwapBATotalMs = (now - irisSwapStartNs) * 1e-6;
                    irisSwapAFallback = Boolean.valueOf(Boolean.TRUE.equals(irisCls.getMethod("isFallback").invoke(null)));
                }
                irisSwapPhase = 3;
                done = true;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) throw (VirtualMachineError) t;
                irisSwapError = String.valueOf(t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t);
                warn("irisSwap step failed", t);
                irisSwapPhase = 3;
                done = true;
            } finally {
                inIrisReload = false;
            }
            if (done) finish();
        }
        private static void invokeIrisReload(String packName) throws Exception {
            Class<?> cc = irisCfgObj.getClass();
            boolean enable = packName != null && !packName.isEmpty() && !"(off)".equalsIgnoreCase(packName);
            cc.getMethod("setShaderPackName", String.class).invoke(irisCfgObj, enable ? packName : null);
            cc.getMethod("setShadersEnabled", boolean.class).invoke(irisCfgObj, Boolean.valueOf(enable));
            cc.getMethod("save").invoke(irisCfgObj);
            irisCls.getMethod("reload").invoke(null);
        }
        private static boolean isDupLoader(ClassLoader[] cls, int idx) {
            for (int j = 0; j < idx; j++) if (cls[j] == cls[idx]) return true;
            return false;
        }
        private static boolean applyRenderDistance(Object mc, String name, boolean obf21, boolean obf17, boolean fabricInt) throws Exception {
            Object opts = resolveOptions(mc, name);
            if (opts == null) return false;
            Class<?> oc = opts.getClass();
            if (obf17 || (!obf21 && !fabricInt)) {
                Field fInt = obf17 ? findFType(oc, int.class, "c") : findFType(oc, int.class, "renderDistanceChunks", "field_151451_c");
                if (fInt != null) {
                    makeAccessible(fInt);
                    if (fInt.getInt(opts) != reqRd) fInt.setInt(opts, reqRd);
                    return true;
                }
                if (obf17) return false;
            }
            Object opt = null;
            if (obf21) {
                Method mg = optMethod(oc, "e");
                if (mg != null && "fgr".equals(mg.getReturnType().getName())) opt = mg.invoke(opts);
                if (opt == null) {
                    Field fr = findFTypeName(oc, "fgr", "aq");
                    if (fr != null) { makeAccessible(fr); opt = fr.get(opts); }
                }
            } else if (fabricInt) {
                Method mg = optMethod(oc, "method_42503");
                if (mg == null) mg = optMethod(oc, "getViewDistance");
                if (mg != null && mg.getReturnType() != void.class) opt = mg.invoke(opts);
            } else {
                Method mg = optMethod(oc, "renderDistance");
                if (mg != null && mg.getReturnType() != void.class) opt = mg.invoke(opts);
                if (opt == null) {
                    Field fr = findFObj(oc, "renderDistance");
                    if (fr != null) { makeAccessible(fr); opt = fr.get(opts); }
                }
            }
            if (opt == null) return false;
            Class<?> tc = opt.getClass();
            Method mGet, mSet;
            if (obf21) {
                mGet = optMethod(tc, "c");
                mSet = optMethod(tc, "a", Object.class);
            } else if (fabricInt) {
                mGet = optMethod(tc, "getValue");
                if (mGet == null) mGet = findUniqueInstanceMethod(tc, Object.class);
                mSet = optMethod(tc, "setValue", Object.class);
                if (mSet == null) mSet = findUniqueInstanceMethod(tc, void.class, Object.class);
            } else {
                mGet = optMethod(tc, "get");
                mSet = optMethod(tc, "set", Object.class);
            }
            if (mSet == null || mSet.getReturnType() != void.class) return false;
            if (mGet != null) {
                Object cur = mGet.invoke(opt);
                if (cur instanceof Number && ((Number) cur).intValue() == reqRd) return true;
            }
            mSet.invoke(opt, Integer.valueOf(reqRd));
            return true;
        }
        private static boolean applyWorldTime(Object mc, boolean obf21, boolean obf17, boolean fabricInt) throws Exception {
            Object lvl = fLvl != null ? fLvl.get(mc) : null;
            if (lvl == null) return false;
            Class<?> lc = lvl.getClass();
            Method mSet = null;
            if (obf21) mSet = optVoidMethod(lc, "c", long.class);
            else if (obf17) mSet = optVoidMethod(lc, "b", long.class);
            else if (fabricInt) {
                mSet = optVoidMethod(lc, "setTimeOfDay", long.class);
                if (mSet == null) mSet = optVoidMethod(lc, "setDayTime", long.class);
                // ClientWorld (class_638) declares only method_29089 (setTime) and setTimeOfDay with (J)V in 1.21.1.
                if (mSet == null) mSet = findUniqueDeclaredLongSetterExcluding(lc, "net.minecraft.class_638", "method_29089");
            } else {
                for (String mn : new String[] { "setDayTime", "setTimeOfDay", "setWorldTime", "func_72877_b" }) {
                    mSet = optVoidMethod(lc, mn, long.class);
                    if (mSet != null) break;
                }
            }
            if (mSet == null) {
                // Minecraft 26.4+: ClientLevel.clockManager() holds ClientClockInstance entries.
                Method mCm = optMethod(lc, "clockManager");
                if (mCm != null) {
                    Object cm = mCm.invoke(lvl);
                    if (cm != null) {
                        Field fClocks = findF(cm.getClass(), "clocks");
                        makeAccessible(fClocks);
                        Object mapObj = fClocks != null ? fClocks.get(cm) : null;
                        if (mapObj instanceof Map && !((Map<?, ?>) mapObj).isEmpty()) {
                            boolean any = false;
                            for (Object inst : ((Map<?, ?>) mapObj).values()) {
                                if (inst == null) continue;
                                Field fTicks = findFType(inst.getClass(), long.class, "totalTicks");
                                Field fRate = findFType(inst.getClass(), float.class, "rate");
                                makeAccessible(fTicks);
                                makeAccessible(fRate);
                                if (fTicks != null) { fTicks.setLong(inst, reqTime); any = true; }
                                if (fRate != null) fRate.setFloat(inst, 0f);
                            }
                            if (any) return true;
                        }
                    }
                }
                return false;
            }
            mSet.invoke(lvl, Long.valueOf(reqTime));
            return true;
        }
        private static boolean applyCamera(Object mc, boolean obf21, boolean obf17, boolean fabricInt, double[] cam) throws Exception {
            if (fPlayer == null) {
                Class<?> mcCls = mc.getClass();
                if (obf21) fPlayer = findFTypeName(mcCls, "geb", "s");
                else if (obf17) fPlayer = findFTypeName(mcCls, "bjk", "h");
                else if (fabricInt) fPlayer = findIntermediaryField(mcCls, "net.minecraft.class_746", "field_1724");
                else fPlayer = findFObj(mcCls, "player", "thePlayer", "field_71439_g");
                makeAccessible(fPlayer);
            }
            Object player = fPlayer != null ? fPlayer.get(mc) : null;
            if (player == null) return false;
            Class<?> pc = player.getClass();
            Method mMove = null;
            if (obf21) mMove = optVoidMethod(pc, "a", double.class, double.class, double.class, float.class, float.class);
            else if (obf17) mMove = optVoidMethod(pc, "b", double.class, double.class, double.class, float.class, float.class);
            else if (fabricInt) {
                for (String mn : new String[] { "method_5641", "method_5808", "updatePositionAndAngles", "refreshPositionAndAngles", "absMoveTo", "absSnapTo" }) {
                    mMove = optVoidMethod(pc, mn, double.class, double.class, double.class, float.class, float.class);
                    if (mMove != null) break;
                }
            } else {
                for (String mn : new String[] { "absSnapTo", "absMoveTo", "setLocationAndAngles", "func_70012_b", "moveTo" }) {
                    mMove = optVoidMethod(pc, mn, double.class, double.class, double.class, float.class, float.class);
                    if (mMove != null) break;
                }
            }
            if (mMove == null) return false;
            float yaw = (float) cam[3], pitch = (float) cam[4];
            mMove.invoke(player, Double.valueOf(cam[0]), Double.valueOf(cam[1]), Double.valueOf(cam[2]),
                Float.valueOf(yaw), Float.valueOf(pitch));
            if (!obf21 && !obf17 && !fabricInt) {
                for (String mn : new String[] { "setYHeadRot", "setRotationYawHead", "func_70034_d" }) {
                    Method mHead = optVoidMethod(pc, mn, float.class);
                    if (mHead != null) { mHead.invoke(player, Float.valueOf(yaw)); break; }
                }
                if (freezeCamera || flyVel != null || reqFlight != null) {
                    enableFlightOnEntity(player, flyVel != null || reqFlight != null);
                    Method mDelta = optVoidMethod(pc, "setDeltaMovement", double.class, double.class, double.class);
                    if (mDelta != null) mDelta.invoke(player, Double.valueOf(0.0), Double.valueOf(0.0), Double.valueOf(0.0));
                }
            }
            return true;
        }
        private static void enableFlightOnEntity(Object entity, boolean noPhysics) {
            if (entity == null) return;
            Class<?> ec = entity.getClass();
            try {
                Method mAb = optMethod(ec, "getAbilities");
                Object ab = mAb != null ? mAb.invoke(entity) : null;
                if (ab == null) {
                    Field fAb = findFDeep(ec, null, "abilities");
                    if (fAb != null) { makeAccessible(fAb); ab = fAb.get(entity); }
                }
                if (ab != null) {
                    Field fMay = findFType(ab.getClass(), boolean.class, "mayfly");
                    Field fFly = findFType(ab.getClass(), boolean.class, "flying");
                    if (fMay != null) { makeAccessible(fMay); fMay.setBoolean(ab, true); }
                    if (fFly != null) { makeAccessible(fFly); fFly.setBoolean(ab, true); }
                    Method mUpd = optVoidMethod(ec, "onUpdateAbilities");
                    if (mUpd != null) {
                        try { mUpd.invoke(entity); } catch (Throwable t) { warnOnce(1L << 34, "onUpdateAbilities failed", t); }
                    }
                }
                Method mNoGrav = optVoidMethod(ec, "setNoGravity", boolean.class);
                if (mNoGrav != null) mNoGrav.invoke(entity, Boolean.TRUE);
                if (noPhysics) {
                    Field fNp = findFDeep(ec, boolean.class, "noPhysics");
                    if (fNp != null) { makeAccessible(fNp); fNp.setBoolean(entity, true); }
                }
            } catch (Throwable t) { warnOnce(1L << 34, "enableFlightOnEntity failed", t); }
        }
        private static MethodHandle floatSetter(MethodHandles.Lookup lk, Class<?> c, String methodName, String fieldName) {
            try {
                if (methodName != null) {
                    Method m = optVoidMethod(c, methodName, float.class);
                    if (m != null) {
                        return lk.unreflect(m).asType(MethodType.methodType(void.class, Object.class, float.class));
                    }
                }
                if (fieldName != null) {
                    Field f = findFDeep(c, float.class, fieldName);
                    if (f != null) {
                        makeAccessible(f);
                        return lk.unreflectSetter(f).asType(MethodType.methodType(void.class, Object.class, float.class));
                    }
                }
            } catch (Throwable t) { return null; }
            return null;
        }
        private static MethodHandle doubleFieldSetter(MethodHandles.Lookup lk, Class<?> c, String fieldName) {
            try {
                Field f = findFDeep(c, double.class, fieldName);
                if (f != null) {
                    makeAccessible(f);
                    return lk.unreflectSetter(f).asType(MethodType.methodType(void.class, Object.class, double.class));
                }
            } catch (Throwable t) { return null; }
            return null;
        }
        private static double readDoubleProp(Object obj, String methodName, String fieldName, double def) {
            try {
                Method m = optMethod(obj.getClass(), methodName);
                if (m != null && (m.getReturnType() == double.class || m.getReturnType() == float.class)) {
                    return ((Number) m.invoke(obj)).doubleValue();
                }
                Field f = findFDeep(obj.getClass(), null, fieldName);
                if (f != null && (f.getType() == double.class || f.getType() == float.class)) {
                    makeAccessible(f);
                    return f.getDouble(obj);
                }
            } catch (Throwable t) { return def; }
            return def;
        }
        private static void prepareCameraMotion() {
            motionActive = false;
            motionPlayer = null;
            String name = mcName;
            if (name == null) return;
            if (mcState == 0) inspectMcClass();
            if (mcState <= 0 || mInst == null) return;
            try {
                Object mc = mInst.invoke(null);
                if (mc == null) return;
                if (fPlayer == null) {
                    fPlayer = findFObj(mc.getClass(), "player", "thePlayer", "field_71439_g");
                    makeAccessible(fPlayer);
                }
                Object player = fPlayer != null ? fPlayer.get(mc) : null;
                if (player == null) {
                    warnOnce(4194304, "camera motion requested but mc.player is null", null);
                    return;
                }
                if (reqCamera != null) {
                    baseX = reqCamera[0]; baseY = reqCamera[1]; baseZ = reqCamera[2];
                    baseYaw = reqCamera[3]; basePitch = reqCamera[4];
                } else {
                    baseX = readDoubleProp(player, "getX", "x", 0.0);
                    baseY = readDoubleProp(player, "getY", "y", 0.0);
                    baseZ = readDoubleProp(player, "getZ", "z", 0.0);
                    baseYaw = readDoubleProp(player, "getYRot", "yRot", 0.0);
                    basePitch = readDoubleProp(player, "getXRot", "xRot", 0.0);
                }
                Class<?> pc = player.getClass();
                bindPoseHandles(mc, player, flyVel != null || freezeCamera, flyVel != null);
                motionPlayer = player;
                nextServerSyncNs = 0L;
                if (freezeCamera && panDegPerSec == 0.0 && flyVel == null) {
                    // Pin once at sampling start while keeping zero per-frame overhead on the fast path.
                    applyPose(player, baseX, baseY, baseZ, (float) baseYaw, (float) basePitch, true);
                    enqueueServerSync(baseX, baseY, baseZ, (float) baseYaw, (float) basePitch);
                    motionActive = false;
                    return;
                }
                if (freezeCamera && flyVel == null) {
                    applyPose(player, baseX, baseY, baseZ, (float) baseYaw, (float) basePitch, true);
                    enqueueServerSync(baseX, baseY, baseZ, (float) baseYaw, (float) basePitch);
                }
                boolean canPan = mhSetYRot != null || mhAbsSnapTo != null;
                boolean canFly = mhAbsSnapTo != null || mhSetPos != null;
                if ((flyVel != null && !canFly) || (flyVel == null && panDegPerSec != 0.0 && !canPan)) {
                    warnOnce(4194304, "camera motion requested but player pose setters unavailable on " + pc.getName(), null);
                    return;
                }
                motionActive = (panDegPerSec != 0.0 || flyVel != null);
            } catch (Throwable t) {
                motionActive = false;
                warnOnce(4194304, "prepareCameraMotion failed", t);
            }
        }
        private static void bindPoseHandles(Object mc, Object player, boolean wantServerSync, boolean noPhysics) throws Exception {
            Class<?> pc = player.getClass();
            MethodHandles.Lookup lk = MethodHandles.lookup();
            mhAbsSnapTo = mhSetPos = mhSetDelta = null;
            for (String mn : new String[] { "absSnapTo", "absMoveTo", "setLocationAndAngles", "moveTo" }) {
                Method m = optVoidMethod(pc, mn, double.class, double.class, double.class, float.class, float.class);
                if (m != null) {
                    mhAbsSnapTo = lk.unreflect(m).asType(MethodType.methodType(
                        void.class, Object.class, double.class, double.class, double.class, float.class, float.class));
                    break;
                }
            }
            Method mPos = optVoidMethod(pc, "setPos", double.class, double.class, double.class);
            if (mPos != null) {
                mhSetPos = lk.unreflect(mPos).asType(MethodType.methodType(
                    void.class, Object.class, double.class, double.class, double.class));
            }
            Method mDelta = optVoidMethod(pc, "setDeltaMovement", double.class, double.class, double.class);
            if (mDelta != null) {
                mhSetDelta = lk.unreflect(mDelta).asType(MethodType.methodType(
                    void.class, Object.class, double.class, double.class, double.class));
            }
            mhSetYRot = floatSetter(lk, pc, "setYRot", "yRot");
            mhSetXRot = floatSetter(lk, pc, "setXRot", "xRot");
            mhSetYRotO = floatSetter(lk, pc, null, "yRotO");
            mhSetXRotO = floatSetter(lk, pc, null, "xRotO");
            mhSetYHeadRot = floatSetter(lk, pc, "setYHeadRot", "yHeadRot");
            mhSetYHeadRotO = floatSetter(lk, pc, null, "yHeadRotO");
            mhSetYBodyRot = floatSetter(lk, pc, "setYBodyRot", "yBodyRot");
            mhSetYBodyRotO = floatSetter(lk, pc, null, "yBodyRotO");
            mhSetXo = doubleFieldSetter(lk, pc, "xo");
            mhSetYo = doubleFieldSetter(lk, pc, "yo");
            mhSetZo = doubleFieldSetter(lk, pc, "zo");
            mhSetXOld = doubleFieldSetter(lk, pc, "xOld");
            mhSetYOld = doubleFieldSetter(lk, pc, "yOld");
            mhSetZOld = doubleFieldSetter(lk, pc, "zOld");

            // Resolve optional integrated server Executor for ServerPlayer sync (prevents
            // rubber-banding and ensures ChunkMap streams new chunks during flight).
            syncServerExec = null; syncServerObj = null; syncPlayerUuid = null; syncQueued = false;
            if (wantServerSync) {
                Method mSrv = optMethod(mc.getClass(), "getSingleplayerServer");
                Object srv = mSrv != null ? mSrv.invoke(mc) : null;
                if (srv instanceof Executor) {
                    Method mUuid = optMethod(pc, "getUUID");
                    Object u = mUuid != null ? mUuid.invoke(player) : null;
                    if (u instanceof UUID) {
                        syncServerObj = srv;
                        syncServerExec = (Executor) srv;
                        syncPlayerUuid = (UUID) u;
                    }
                }
                syncNoPhysics = noPhysics;
                enableFlightOnEntity(player, noPhysics);
            }
        }
        private static void applyPose(Object player, double x, double y, double z, float yaw, float pitch, boolean movePos) throws Throwable {
            float wy = yaw % 360.0f;
            if (wy == 0.0f) wy = 0.0f;
            if (movePos) {
                if (mhAbsSnapTo != null) {
                    mhAbsSnapTo.invokeExact(player, x, y, z, wy, pitch);
                } else if (mhSetPos != null) {
                    mhSetPos.invokeExact(player, x, y, z);
                    if (mhSetYRot != null) mhSetYRot.invokeExact(player, wy);
                    if (mhSetXRot != null) mhSetXRot.invokeExact(player, pitch);
                }
                if (mhSetXo != null) mhSetXo.invokeExact(player, x);
                if (mhSetYo != null) mhSetYo.invokeExact(player, y);
                if (mhSetZo != null) mhSetZo.invokeExact(player, z);
                if (mhSetXOld != null) mhSetXOld.invokeExact(player, x);
                if (mhSetYOld != null) mhSetYOld.invokeExact(player, y);
                if (mhSetZOld != null) mhSetZOld.invokeExact(player, z);
                if (mhSetDelta != null) mhSetDelta.invokeExact(player, 0.0, 0.0, 0.0);
            } else if (mhSetYRot != null) {
                mhSetYRot.invokeExact(player, wy);
                if (mhSetXRot != null) mhSetXRot.invokeExact(player, pitch);
            } else if (mhAbsSnapTo != null) {
                mhAbsSnapTo.invokeExact(player, x, y, z, wy, pitch);
            }
            if (mhSetYRotO != null) mhSetYRotO.invokeExact(player, wy);
            if (mhSetXRotO != null) mhSetXRotO.invokeExact(player, pitch);
            if (mhSetYHeadRot != null) mhSetYHeadRot.invokeExact(player, wy);
            if (mhSetYHeadRotO != null) mhSetYHeadRotO.invokeExact(player, wy);
            if (mhSetYBodyRot != null) mhSetYBodyRot.invokeExact(player, wy);
            if (mhSetYBodyRotO != null) mhSetYBodyRotO.invokeExact(player, wy);
        }
        private static void stepCameraMotion(long now) {
            Object player = motionPlayer;
            if (player == null) { motionActive = false; return; }
            try {
                long dtNs = now - sampleStartNs;
                double elapsed = dtNs > 0L ? dtNs * 1e-9 : 0.0;
                float yaw = (float) (baseYaw + elapsed * panDegPerSec);
                float pitch = (float) basePitch;
                double[] vel = flyVel;
                if (vel != null) {
                    double x = Math.max(-MAX_CAM_XZ, Math.min(MAX_CAM_XZ, baseX + vel[0] * elapsed));
                    double y = Math.max(-MAX_CAM_Y, Math.min(MAX_CAM_Y, baseY + vel[1] * elapsed));
                    double z = Math.max(-MAX_CAM_XZ, Math.min(MAX_CAM_XZ, baseZ + vel[2] * elapsed));
                    applyPose(player, x, y, z, yaw, pitch, true);
                    if (syncServerExec != null && (nextServerSyncNs == 0L || now - nextServerSyncNs >= 0L)) {
                        nextServerSyncNs = now + SERVER_SYNC_INTERVAL_NS;
                        enqueueServerSync(x, y, z, yaw % 360.0f, pitch);
                    }
                } else {
                    applyPose(player, baseX, baseY, baseZ, yaw, pitch, false);
                }
            } catch (Throwable t) {
                motionActive = false;
                warnOnce(4194304, "camera motion step failed", t);
            }
        }
        private static void enqueueServerSync(double x, double y, double z, float yaw, float pitch) {
            Executor exec = syncServerExec;
            if (exec == null) return;
            syncX = x; syncY = y; syncZ = z; syncYaw = yaw; syncPitch = pitch;
            if (!syncQueued) {
                syncQueued = true;
                try {
                    exec.execute(SERVER_SYNC_TASK);
                } catch (Throwable t) {
                    syncQueued = false;
                    warnOnce(2097152, "server camera sync enqueue failed", t);
                }
            }
        }
        private static void runServerSync() {
            syncQueued = false;
            Object srv = syncServerObj;
            UUID uuid = syncPlayerUuid;
            if (srv == null || uuid == null) return;
            double x = syncX, y = syncY, z = syncZ;
            float yaw = syncYaw, pitch = syncPitch;
            boolean np = syncNoPhysics;
            try {
                Method mPl = optMethod(srv.getClass(), "getPlayerList");
                Object pl = mPl != null ? mPl.invoke(srv) : null;
                if (pl == null) return;
                Method mGet = optMethod(pl.getClass(), "getPlayer", UUID.class);
                Object sp = mGet != null ? mGet.invoke(pl, uuid) : null;
                if (sp == null) return;
                enableFlightOnEntity(sp, np);
                Class<?> spc = sp.getClass();
                Method mSnap = optVoidMethod(spc, "absSnapTo", double.class, double.class, double.class, float.class, float.class);
                if (mSnap != null) {
                    mSnap.invoke(sp, Double.valueOf(x), Double.valueOf(y), Double.valueOf(z), Float.valueOf(yaw), Float.valueOf(pitch));
                }
                Method mDelta = optVoidMethod(spc, "setDeltaMovement", double.class, double.class, double.class);
                if (mDelta != null) mDelta.invoke(sp, Double.valueOf(0.0), Double.valueOf(0.0), Double.valueOf(0.0));
                Field fConn = findFObj(spc, "connection");
                Object conn = fConn != null ? fConn.get(sp) : null;
                if (conn != null) {
                    Method mReset = optVoidMethod(conn.getClass(), "resetPosition");
                    if (mReset != null) mReset.invoke(conn);
                    Field fAbove = findFDeep(conn.getClass(), int.class, "aboveGroundTickCount");
                    if (fAbove != null) { makeAccessible(fAbove); fAbove.setInt(conn, 0); }
                }
                // Notify ServerChunkCache immediately so ChunkMap streams chunks along the flight path.
                Method mLvl = optMethod(spc, "level");
                if (mLvl == null) mLvl = optMethod(spc, "serverLevel");
                Object lvl = mLvl != null ? mLvl.invoke(sp) : null;
                if (lvl != null) {
                    Method mCs = optMethod(lvl.getClass(), "getChunkSource");
                    Object cs = mCs != null ? mCs.invoke(lvl) : null;
                    if (cs != null) {
                        for (Class<?> cur = spc; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                            Method mMove = optVoidMethod(cs.getClass(), "move", cur);
                            if (mMove != null) { mMove.invoke(cs, sp); break; }
                        }
                    }
                }
            } catch (Throwable t) {
                warnOnce(2097152, "server camera sync failed", t);
            }
        }
        private static Class<?> findGl11() {
            ClassLoader[] cls = { glCl, swapCl, mcCl, Thread.currentThread().getContextClassLoader() };
            for (int i = 0; i < cls.length; i++) {
                ClassLoader cl = cls[i];
                if (cl == null) continue;
                boolean dup = false;
                for (int j = 0; j < i; j++) if (cls[j] == cl) { dup = true; break; }
                if (dup) continue;
                try {
                    return Class.forName("org.lwjgl.opengl.GL11", false, cl);
                } catch (ClassNotFoundException e) {
                    continue;
                } catch (Throwable t) {
                    warnOnce(128, "load org.lwjgl.opengl.GL11 failed", t);
                }
            }
            return null;
        }
        private static boolean captureRenderpearlDeviceInfo() {
            Object view = lastBlitView, surf = lastSurface;
            ClassLoader[] cls = new ClassLoader[] {
                surf != null ? surf.getClass().getClassLoader() : null,
                view != null ? view.getClass().getClassLoader() : null,
                mcCl,
                swapCl,
                Thread.currentThread().getContextClassLoader()
            };
            for (int i = 0; i < cls.length; i++) {
                ClassLoader cl = cls[i];
                if (cl == null || isDupLoader(cls, i)) continue;
                try {
                    Class<?> rs = Class.forName("com.mojang.blaze3d.systems.RenderSystem", false, cl);
                    Method mTry = optMethod(rs, "tryGetDevice");
                    if (mTry == null) continue;
                    Object dev = mTry.invoke(null);
                    if (dev == null) continue;
                    Method mInfo = optMethod(dev.getClass(), "getDeviceInfo");
                    if (mInfo == null) continue;
                    Object info = mInfo.invoke(dev);
                    if (info == null) continue;
                    Class<?> ic = info.getClass();
                    Method mVendor = optMethod(ic, "vendorName");
                    Method mName = optMethod(ic, "name");
                    Method mBackend = optMethod(ic, "backendName");
                    Method mDriver = optMethod(ic, "driverInfo");
                    glVendor = mVendor != null ? (String) mVendor.invoke(info) : null;
                    glRenderer = mName != null ? (String) mName.invoke(info) : null;
                    String be = mBackend != null ? (String) mBackend.invoke(info) : null;
                    String dr = mDriver != null ? (String) mDriver.invoke(info) : null;
                    if (be != null && dr != null && !dr.isEmpty()) glVersion = be + " " + dr;
                    else glVersion = be != null ? be : dr;
                    if (glVendor != null || glRenderer != null || glVersion != null) {
                        glInfoState = 2;
                        System.out.println("[BenchProbe] gl_renderer=" + cleanLine(glRenderer != null ? glRenderer : "unknown"));
                        System.out.flush();
                        return true;
                    }
                } catch (ClassNotFoundException ignored) {
                    continue;
                } catch (Throwable t) {
                    warnOnce(1048576, "Renderpearl DeviceInfo query failed", t);
                }
            }
            return false;
        }
        private static void captureGlInfo(boolean finalAttempt) {
            if (kind == 4 && captureRenderpearlDeviceInfo()) return;
            Class<?> gl = findGl11();
            if (gl == null) {
                if (finalAttempt) {
                    glInfoState = 2;
                    warnOnce(512, "org.lwjgl.opengl.GL11 unavailable; skipping GL info", null);
                } else {
                    glInfoState = 1;
                }
                return;
            }
            try {
                Method mGetStr = gl.getMethod("glGetString", int.class);
                glVendor = (String) mGetStr.invoke(null, Integer.valueOf(0x1F00));
                glRenderer = (String) mGetStr.invoke(null, Integer.valueOf(0x1F01));
                glVersion = (String) mGetStr.invoke(null, Integer.valueOf(0x1F02));
            } catch (Throwable t) {
                warnOnce(256, "GL11.glGetString failed", t);
            }
            if (glVendor != null || glRenderer != null || glVersion != null) {
                glInfoState = 2;
                System.out.println("[BenchProbe] gl_renderer=" + cleanLine(glRenderer != null ? glRenderer : "unknown"));
                System.out.flush();
            } else if (finalAttempt) {
                glInfoState = 2;
                System.out.println("[BenchProbe] gl_renderer=unknown");
                System.out.flush();
            } else {
                glInfoState = 1;
            }
        }
        private static void queryViewport() {
            glW = 0;
            glH = 0;
            ClassLoader cl = swapCl != null ? swapCl : Thread.currentThread().getContextClassLoader();
            try {
                if (kind == 1 && lastWin != 0L) {
                    int[] w = new int[1], h = new int[1];
                    Class.forName("org.lwjgl.glfw.GLFW", false, cl).getMethod("glfwGetFramebufferSize", long.class, int[].class, int[].class).invoke(null, Long.valueOf(lastWin), w, h);
                    if (w[0] > 0 && h[0] > 0) { glW = w[0]; glH = h[0]; }
                    return;
                }
                if (kind == 2 && lastWin != 0L) {
                    IntBuffer w = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer(), h = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer();
                    Class.forName("org.lwjgl.sdl.SDLVideo", false, cl).getMethod("SDL_GetWindowSizeInPixels", long.class, IntBuffer.class, IntBuffer.class).invoke(null, Long.valueOf(lastWin), w, h);
                    int sw = w.get(0), sh = h.get(0);
                    if (sw > 0 && sh > 0) { glW = sw; glH = sh; }
                    return;
                }
                if (kind == 4 && lastSurface != null) {
                    Object surf = lastSurface;
                    Method mCfg = optMethod(surf.getClass(), "currentConfiguration");
                    if (mCfg != null) {
                        Object opt = mCfg.invoke(surf);
                        if (opt instanceof Optional && ((Optional<?>) opt).isPresent()) {
                            Object cfg = ((Optional<?>) opt).get();
                            Method mW = optMethod(cfg.getClass(), "width");
                            Method mH = optMethod(cfg.getClass(), "height");
                            if (mW != null && mH != null) {
                                int cw = ((Number) mW.invoke(cfg)).intValue();
                                int ch = ((Number) mH.invoke(cfg)).intValue();
                                if (cw > 0 && ch > 0) { glW = cw; glH = ch; }
                            }
                        }
                    }
                    return;
                }
                if (kind == 3) {
                    Class<?> c = Class.forName("org.lwjgl.opengl.Display", false, cl);
                    Method mScale = optMethod(c, "getPixelScaleFactor");
                    float rawScale = mScale != null ? ((Number) mScale.invoke(null)).floatValue() : 1f;
                    float s = (rawScale > 0f && Float.isFinite(rawScale)) ? rawScale : 1f;
                    int dw = Math.round(((Number) c.getMethod("getWidth").invoke(null)).intValue() * s);
                    int dh = Math.round(((Number) c.getMethod("getHeight").invoke(null)).intValue() * s);
                    if (dw > 0 && dh > 0) { glW = dw; glH = dh; }
                    return;
                }
            } catch (Throwable t) { warnOnce(8, "window viewport query failed", t); }
            Class<?> gl = findGl11();
            if (gl != null) {
                Method mVp = optMethod(gl, "glGetIntegerv", int.class, int[].class);
                if (mVp != null) {
                    try {
                        int[] vp = new int[4];
                        mVp.invoke(null, Integer.valueOf(0x0BA2), vp);
                        if (vp[2] > 0 && vp[3] > 0) { glW = vp[2]; glH = vp[3]; return; }
                    } catch (Throwable t) { warnOnce(16, "GL viewport query failed", t); }
                }
            }
        }
        private static void sampleMem() {
            Runtime rt = Runtime.getRuntime(); heapTotal = rt.totalMemory(); heapUsed = heapTotal - rt.freeMemory();
            Path proc = Paths.get("/proc/self/status");
            if (Files.isRegularFile(proc)) {
                try (BufferedReader r = Files.newBufferedReader(proc, StandardCharsets.UTF_8)) {
                    for (String ln; (ln = r.readLine()) != null; ) {
                        if (ln.startsWith("VmRSS:")) rssSteady = Long.parseLong(ln.replaceAll("[^0-9]", "")) * 1024L;
                        else if (ln.startsWith("VmHWM:")) rssPeak = Math.max(rssPeak, Long.parseLong(ln.replaceAll("[^0-9]", "")) * 1024L);
                    }
                    if (rssSteady > rssPeak) rssPeak = rssSteady;
                } catch (Throwable t) { warnOnce(32, "proc status read failed", t); }
            } else if (!ffmUnavailable) {
                sampleNativeMemFfm();
            }
            try {
                Object os = Class.forName("java.lang.management.ManagementFactory").getMethod("getOperatingSystemMXBean").invoke(null);
                Class<?> mx = Class.forName("com.sun.management.OperatingSystemMXBean");
                if (mx.isInstance(os)) { long n = ((Number) mx.getMethod("getCommittedVirtualMemorySize").invoke(os)).longValue(); if (n >= 0L) commitVm = n; }
            } catch (Throwable t) { warnOnce(64, "committed VM query failed", t); }
        }
        /** Queries Windows/macOS RSS and peak RSS via reflective JDK 22+ FFM (keeps --release 8 compatibility). */
        private static int javaSpecMajor() {
            String v = System.getProperty("java.specification.version", "");
            if (v.startsWith("1.")) v = v.substring(2);
            int dot = v.indexOf('.');
            if (dot >= 0) v = v.substring(0, dot);
            try { return Integer.parseInt(v); } catch (NumberFormatException e) { return 0; }
        }
        private static void sampleNativeMemFfm() {
            // FFM was finalized in JDK 22 (JEP 454); skip preview FFM on JDK 21 and earlier.
            if (javaSpecMajor() < 22) { ffmUnavailable = true; return; }
            String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            boolean isWin = osName.contains("win");
            boolean isMac = osName.contains("mac") || osName.contains("darwin");
            if (!isWin && !isMac) return;
            Object arena = null;
            try {
                Class<?> cLinker = Class.forName("java.lang.foreign.Linker");
                Class<?> cLookup = Class.forName("java.lang.foreign.SymbolLookup");
                Class<?> cArena = Class.forName("java.lang.foreign.Arena");
                Class<?> cSeg = Class.forName("java.lang.foreign.MemorySegment");
                Class<?> cDesc = Class.forName("java.lang.foreign.FunctionDescriptor");
                Class<?> cLayout = Class.forName("java.lang.foreign.MemoryLayout");
                Class<?> cVal = Class.forName("java.lang.foreign.ValueLayout");
                Class<?> cOpt = Class.forName("java.lang.foreign.Linker$Option");
                Object javaInt = cVal.getField("JAVA_INT").get(null);
                Object addr = cVal.getField("ADDRESS").get(null);
                // Struct offsets below are strictly for 64-bit (LLP64 Windows / LP64 macOS).
                if (((Number) cLayout.getMethod("byteSize").invoke(addr)).longValue() != 8L) {
                    ffmUnavailable = true;
                    return;
                }
                Object linker = cLinker.getMethod("nativeLinker").invoke(null);
                arena = cArena.getMethod("ofConfined").invoke(null);
                Method mFind = cLookup.getMethod("find", String.class);
                Method mLibLookup = cLookup.getMethod("libraryLookup", String.class, cArena);
                Method mAlloc = cArena.getMethod("allocate", long.class, long.class);
                Method mAsBb = cSeg.getMethod("asByteBuffer");
                Object emptyOpts = Array.newInstance(cOpt, 0);
                Class<?> layoutArrCls = Array.newInstance(cLayout, 0).getClass();
                Method mDescOf = cDesc.getMethod("of", cLayout, layoutArrCls);
                Method mDowncall = cLinker.getMethod("downcallHandle", cSeg, cDesc, emptyOpts.getClass());
                if (isWin) {
                    // PROCESS_MEMORY_COUNTERS_EX (x64/arm64, 80 B):
                    //   cb=0 (4), PageFaultCount=4 (4), PeakWorkingSetSize=8 (8),
                    //   WorkingSetSize=16 (8), ..., PrivateUsage=72 (8).
                    Object k32 = mLibLookup.invoke(null, "kernel32.dll", arena);
                    Object symProc = ffmFind(mFind, k32, "GetCurrentProcess");
                    Object symMem = ffmFind(mFind, k32, "K32GetProcessMemoryInfo");
                    if (symMem == null) {
                        Object psapi = mLibLookup.invoke(null, "psapi.dll", arena);
                        symMem = ffmFind(mFind, psapi, "GetProcessMemoryInfo");
                    }
                    if (symProc == null || symMem == null) return;
                    MethodHandle mhProc = ffmDowncall(mDescOf, mDowncall, linker, cLayout, emptyOpts, symProc, addr);
                    MethodHandle mhMem = ffmDowncall(mDescOf, mDowncall, linker, cLayout, emptyOpts, symMem, javaInt, addr, addr, javaInt);
                    Object hProc = mhProc.invokeWithArguments();
                    Object seg = mAlloc.invoke(arena, Long.valueOf(80L), Long.valueOf(8L));
                    ByteBuffer bb = ((ByteBuffer) mAsBb.invoke(seg)).order(ByteOrder.nativeOrder());
                    bb.putInt(0, 80);
                    int ok = ((Number) mhMem.invokeWithArguments(hProc, seg, Integer.valueOf(80))).intValue();
                    if (ok != 0) {
                        long peak = bb.getLong(8);
                        long ws = bb.getLong(16);
                        long priv = bb.getLong(72);
                        if (isPlausibleMem(ws)) rssSteady = ws;
                        if (isPlausibleMem(peak)) rssPeak = Math.max(rssPeak, peak);
                        if (rssSteady > rssPeak) rssPeak = rssSteady;
                        if (isPlausibleMem(priv)) privateSteady = priv;
                    }
                } else {
                    Object defLookup = cLinker.getMethod("defaultLookup").invoke(linker);
                    Object libSys = null;
                    Object symGetRusage = ffmFind(mFind, defLookup, "getrusage");
                    Object symGetPid = ffmFind(mFind, defLookup, "getpid");
                    Object symProcRusage = ffmFind(mFind, defLookup, "proc_pid_rusage");
                    if (symGetRusage == null || symGetPid == null || symProcRusage == null) {
                        try { libSys = mLibLookup.invoke(null, "/usr/lib/libSystem.B.dylib", arena); } catch (Throwable t) { libSys = null; }
                        if (libSys != null) {
                            if (symGetRusage == null) symGetRusage = ffmFind(mFind, libSys, "getrusage");
                            if (symGetPid == null) symGetPid = ffmFind(mFind, libSys, "getpid");
                            if (symProcRusage == null) symProcRusage = ffmFind(mFind, libSys, "proc_pid_rusage");
                        }
                    }
                    // Darwin LP64 struct rusage (144 B): ru_utime (0..15), ru_stime (16..31),
                    // ru_maxrss (offset 32, long, in bytes on macOS).
                    if (symGetRusage != null) {
                        MethodHandle mhRu = ffmDowncall(mDescOf, mDowncall, linker, cLayout, emptyOpts, symGetRusage, javaInt, javaInt, addr);
                        Object seg = mAlloc.invoke(arena, Long.valueOf(256L), Long.valueOf(8L));
                        int rc = ((Number) mhRu.invokeWithArguments(Integer.valueOf(0), seg)).intValue();
                        if (rc == 0) {
                            ByteBuffer bb = ((ByteBuffer) mAsBb.invoke(seg)).order(ByteOrder.nativeOrder());
                            long maxRss = bb.getLong(32);
                            if (isPlausibleMem(maxRss)) rssPeak = Math.max(rssPeak, maxRss);
                        }
                    }
                    // Darwin XNU bsd/sys/resource.h struct rusage_info_v4 (RUSAGE_INFO_V4 = 4, 296 B):
                    //   ri_uuid[16]=0, then 35 uint64_t fields:
                    //   ri_resident_size=64 (16+6*8), ri_phys_footprint=72 (16+7*8),
                    //   ri_proc_start_abstime=80, ri_proc_exit_abstime=88 (0 while alive),
                    //   ri_lifetime_max_phys_footprint=240 (16+28*8; 216 is ri_billed_system_time).
                    if (symGetPid != null && symProcRusage != null) {
                        MethodHandle mhPid = ffmDowncall(mDescOf, mDowncall, linker, cLayout, emptyOpts, symGetPid, javaInt);
                        MethodHandle mhPr = ffmDowncall(mDescOf, mDowncall, linker, cLayout, emptyOpts, symProcRusage, javaInt, javaInt, javaInt, addr);
                        int pid = ((Number) mhPid.invokeWithArguments()).intValue();
                        Object seg = mAlloc.invoke(arena, Long.valueOf(512L), Long.valueOf(8L));
                        int rc = ((Number) mhPr.invokeWithArguments(Integer.valueOf(pid), Integer.valueOf(4), seg)).intValue();
                        if (rc == 0) {
                            ByteBuffer bb = ((ByteBuffer) mAsBb.invoke(seg)).order(ByteOrder.nativeOrder());
                            long startAbs = bb.getLong(80);
                            long exitAbs = bb.getLong(88);
                            if (startAbs != 0L && exitAbs == 0L) {
                                long res = bb.getLong(64);
                                long fp = bb.getLong(72);
                                long fpMax = bb.getLong(240);
                                if (isPlausibleMem(res)) rssSteady = res;
                                if (isPlausibleMem(fpMax) && (!isPlausibleMem(fp) || fpMax >= fp)) {
                                    footprintPeak = Math.max(footprintPeak, fpMax);
                                } else if (isPlausibleMem(fp)) {
                                    footprintPeak = Math.max(footprintPeak, fp);
                                }
                            }
                        }
                    }
                    if (rssSteady > rssPeak) rssPeak = rssSteady;
                }
            } catch (ClassNotFoundException e) {
                ffmUnavailable = true;
            } catch (NoSuchMethodException e) {
                ffmUnavailable = true;
            } catch (Throwable t) {
                ffmUnavailable = true;
                warnOnce(8388608, "native RSS query via FFM unavailable", t);
            } finally {
                closeQuiet(arena);
            }
        }
        private static boolean isPlausibleMem(long bytes) {
            return bytes > 0L && bytes < MAX_PLAUSIBLE_MEM_BYTES;
        }
        private static Object ffmFind(Method mFind, Object lookup, String name) throws Exception {
            if (lookup == null) return null;
            Object opt = mFind.invoke(lookup, name);
            return (opt instanceof Optional && ((Optional<?>) opt).isPresent()) ? ((Optional<?>) opt).get() : null;
        }
        private static MethodHandle ffmDowncall(Method mDescOf, Method mDowncall, Object linker, Class<?> cLayout,
                Object emptyOpts, Object sym, Object retLayout, Object... argLayouts) throws Exception {
            Object arr = Array.newInstance(cLayout, argLayouts.length);
            for (int i = 0; i < argLayouts.length; i++) Array.set(arr, i, argLayouts[i]);
            Object fd = mDescOf.invoke(null, retLayout, arr);
            return (MethodHandle) mDowncall.invoke(linker, sym, fd, emptyOpts);
        }
        /** Validates a verifyPng output path, rejecting traversal segments and missing parent dirs. */
        public static Path validateVerifyPngPath(String raw) {
            if (raw == null || raw.isEmpty()) return null;
            if (raw.indexOf('\0') >= 0) { warn("verifyPng rejected: NUL byte in path", null); return null; }
            int start = 0;
            for (int i = 0; i <= raw.length(); i++) {
                if (i == raw.length() || raw.charAt(i) == '/' || raw.charAt(i) == '\\') {
                    if (i - start == 2 && raw.charAt(start) == '.' && raw.charAt(start + 1) == '.') {
                        warn("verifyPng rejected: '..' segment in path: " + raw, null);
                        return null;
                    }
                    start = i + 1;
                }
            }
            Path p;
            try { p = Paths.get(raw); } catch (InvalidPathException e) { warn("verifyPng rejected: invalid path: " + raw, e); return null; }
            for (Path seg : p) {
                if ("..".equals(seg.toString())) { warn("verifyPng rejected: '..' segment in path: " + raw, null); return null; }
            }
            Path fileName = p.getFileName();
            if (fileName == null || ".".equals(fileName.toString()) || "..".equals(fileName.toString())) {
                warn("verifyPng rejected: missing file name: " + raw, null);
                return null;
            }
            Path abs = p.toAbsolutePath(), parent = abs.getParent();
            if (parent == null || !Files.isDirectory(parent)) { warn("verifyPng rejected: parent directory missing: " + raw, null); return null; }
            if (Files.isSymbolicLink(abs) || Files.isDirectory(abs)) { warn("verifyPng rejected: target is symlink or directory: " + raw, null); return null; }
            return abs;
        }
        private static void closeQuiet(Object o) {
            if (o instanceof AutoCloseable) {
                try { ((AutoCloseable) o).close(); } catch (Throwable t) { warnOnce(1L << 28, "closeQuiet failed", t); }
            }
        }
        /** Converts an IEEE-754 binary16 half-float to binary32 float (Java 8 compatible). */
        public static float halfToFloat(int hbits) {
            int s = (hbits & 0x8000) << 16;
            int e = (hbits >>> 10) & 0x1F;
            int m = hbits & 0x03FF;
            if (e == 0) {
                if (m == 0) return Float.intBitsToFloat(s);
                while ((m & 0x0400) == 0) { m <<= 1; e--; }
                e++; m &= ~0x0400;
                return Float.intBitsToFloat(s | ((e + 112) << 23) | (m << 13));
            }
            if (e == 31) {
                return Float.intBitsToFloat(s | 0x7F800000 | (m << 13));
            }
            return Float.intBitsToFloat(s | ((e + 112) << 23) | (m << 13));
        }
        private static byte halfToUnorm8(int hbits) {
            float f = halfToFloat(hbits);
            if (!(f > 0.0f)) return 0;
            if (f >= 1.0f) return (byte) 0xFF;
            return (byte) Math.round(f * 255.0f);
        }
        /** Returns bytes per pixel for a supported Renderpearl readback format, or 0 when unsupported. */
        public static int renderpearlFormatBpp(String fmtName) {
            if ("RGBA8_UNORM".equals(fmtName) || "RGBA8_SRGB".equals(fmtName)
                || "BGRA8_UNORM".equals(fmtName) || "BGRA8_SRGB".equals(fmtName)) return 4;
            if ("RGBA16_FLOAT".equals(fmtName)) return 8;
            return 0;
        }
        /** Converts a mapped Renderpearl texture buffer into bottom-up opaque RGBA8 bytes, or returns null for unsupported formats. */
        public static byte[] convertRenderpearlPixels(ByteBuffer raw, int w, int h, String fmtName, boolean topDown) {
            int bpp = renderpearlFormatBpp(fmtName);
            if (bpp == 0) return null;
            boolean bgra = "BGRA8_UNORM".equals(fmtName) || "BGRA8_SRGB".equals(fmtName);
            boolean fp16 = "RGBA16_FLOAT".equals(fmtName);
            ByteBuffer src = raw.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            int srcRow = w * bpp, dstRow = w * 4, base = src.position();
            if (src.remaining() < (long) srcRow * (long) h) {
                throw new IllegalArgumentException("mapped buffer too small: " + src.remaining() + " < " + ((long) srcRow * h));
            }
            byte[] bottomUp = new byte[dstRow * h];
            for (int y = 0; y < h; y++) {
                int dstOff = (topDown ? (h - 1 - y) : y) * dstRow;
                int srcOff = base + y * srcRow;
                if (fp16) {
                    for (int x = 0; x < w; x++) {
                        int sp = srcOff + x * 8, dp = dstOff + x * 4;
                        bottomUp[dp] = halfToUnorm8(src.getShort(sp) & 0xFFFF);
                        bottomUp[dp + 1] = halfToUnorm8(src.getShort(sp + 2) & 0xFFFF);
                        bottomUp[dp + 2] = halfToUnorm8(src.getShort(sp + 4) & 0xFFFF);
                        bottomUp[dp + 3] = (byte) 0xFF;
                    }
                } else {
                    ((Buffer) src).position(srcOff);
                    src.get(bottomUp, dstOff, dstRow);
                    if (bgra) {
                        for (int x = 0; x < dstRow; x += 4) {
                            int dp = dstOff + x;
                            byte b = bottomUp[dp];
                            bottomUp[dp] = bottomUp[dp + 2];
                            bottomUp[dp + 2] = b;
                            bottomUp[dp + 3] = (byte) 0xFF;
                        }
                    } else {
                        for (int x = 3; x < dstRow; x += 4) bottomUp[dstOff + x] = (byte) 0xFF;
                    }
                }
            }
            return bottomUp;
        }
        private static void captureRenderpearlVerifyPng(Path target) {
            Object view = lastBlitView;
            if (view == null) { warn("verifyPng skipped: no Renderpearl blitFromTexture view captured", null); return; }
            Object surf = lastSurface;
            ClassLoader[] cls = new ClassLoader[] {
                view.getClass().getClassLoader(),
                mcCl,
                surf != null ? surf.getClass().getClassLoader() : null,
                swapCl,
                Thread.currentThread().getContextClassLoader()
            };
            ClassLoader cl = null;
            Class<?> cView = null;
            Object dev = null;
            for (int i = 0; i < cls.length; i++) {
                ClassLoader cand = cls[i];
                if (cand == null || isDupLoader(cls, i)) continue;
                try {
                    Class<?> rs = Class.forName("com.mojang.blaze3d.systems.RenderSystem", false, cand);
                    Class<?> cv = Class.forName("com.mojang.renderpearl.api.textures.GpuTextureView", false, cand);
                    if (!cv.isInstance(view)) continue;
                    Method mTry = optMethod(rs, "tryGetDevice");
                    if (mTry == null) continue;
                    Object d = mTry.invoke(null);
                    if (d == null) continue;
                    cl = cand; cView = cv; dev = d;
                    break;
                } catch (ClassNotFoundException ignored) {
                    continue;
                } catch (Throwable t) {
                    warnOnce(1L << 29, "verifyPng Renderpearl loader probe failed", t);
                }
            }
            if (cl == null || dev == null) {
                warn("verifyPng skipped: RenderSystem.tryGetDevice() is null across candidate loaders", null);
                return;
            }
            Object buf = null, fence = null, mv = null;
            try {
                Class<?> cDev = Class.forName("com.mojang.renderpearl.api.device.GpuDevice", false, cl);
                Class<?> cEnc = Class.forName("com.mojang.renderpearl.api.commands.CommandEncoder", false, cl);
                Class<?> cFence = Class.forName("com.mojang.renderpearl.api.commands.GpuFence", false, cl);
                Class<?> cTex = Class.forName("com.mojang.renderpearl.api.textures.GpuTexture", false, cl);
                Class<?> cBuf = Class.forName("com.mojang.renderpearl.api.buffers.GpuBuffer", false, cl);
                Class<?> cMv = Class.forName("com.mojang.renderpearl.api.buffers.GpuBufferSlice$MappedView", false, cl);
                Object tex = cView.getMethod("texture").invoke(view);
                if (tex == null) { warn("verifyPng skipped: blit view texture is null", null); return; }
                Method mFmt = optMethod(cTex, "getFormat");
                if (mFmt == null) { warn("verifyPng skipped: GpuTexture.getFormat() unavailable", null); return; }
                Object fmtObj = mFmt.invoke(tex);
                String fmtName = fmtObj instanceof Enum ? ((Enum<?>) fmtObj).name() : (fmtObj != null ? fmtObj.toString() : "null");
                int bpp = renderpearlFormatBpp(fmtName);
                if (bpp == 0) {
                    warn("verifyPng skipped: unsupported Renderpearl texture format " + cleanLine(fmtName), null);
                    return;
                }
                int w = ((Number) cTex.getMethod("getWidth", int.class).invoke(tex, Integer.valueOf(0))).intValue();
                int h = ((Number) cTex.getMethod("getHeight", int.class).invoke(tex, Integer.valueOf(0))).intValue();
                if (w <= 0 || h <= 0 || w > 32768 || h > 32768 || (long) w * (long) h > 64_000_000L) {
                    warn("verifyPng skipped: invalid Renderpearl texture size " + w + "x" + h, null);
                    return;
                }
                // Renderpearl main color targets are stored bottom-up on both OpenGL and Vulkan/Metal.
                boolean topDown = false;
                long totalBytes = (long) w * (long) h * (long) bpp;
                Class<?> cSup = java.util.function.Supplier.class;
                java.util.function.Supplier<String> lbl = () -> "bench-probe-vpng";
                // GpuBuffer.USAGE_COPY_DST (8) | USAGE_MAP_READ (1) = 9
                buf = cDev.getMethod("createBuffer", cSup, int.class, long.class)
                    .invoke(dev, lbl, Integer.valueOf(9), Long.valueOf(totalBytes));
                Object enc = cDev.getMethod("createCommandEncoder").invoke(dev);
                cEnc.getMethod("copyTextureToBuffer", cTex, cBuf, long.class, int.class)
                    .invoke(enc, tex, buf, Long.valueOf(0L), Integer.valueOf(0));
                fence = cEnc.getMethod("createFence").invoke(enc);
                cEnc.getMethod("submit").invoke(enc);
                boolean ok = Boolean.TRUE.equals(cFence.getMethod("awaitCompletion", long.class)
                    .invoke(fence, Long.valueOf(5_000_000_000L)));
                if (!ok) { warn("verifyPng skipped: Renderpearl readback fence timed out", null); return; }
                mv = cBuf.getMethod("map", boolean.class, boolean.class)
                    .invoke(buf, Boolean.TRUE, Boolean.FALSE);
                ByteBuffer src = ((ByteBuffer) cMv.getMethod("data").invoke(mv)).duplicate();
                if (src.remaining() < totalBytes) {
                    warn("verifyPng skipped: mapped readback buffer too small (" + src.remaining() + " < " + totalBytes + ")", null);
                    return;
                }
                byte[] bottomUp = convertRenderpearlPixels(src, w, h, fmtName, topDown);
                if (bottomUp == null) {
                    warn("verifyPng skipped: unsupported Renderpearl texture format " + cleanLine(fmtName), null);
                    return;
                }
                byte[] png = encodeRgbaPng(bottomUp, w, h);
                writeVerifyPngAtomic(target, png);
            } catch (Throwable t) {
                warn("verifyPng Renderpearl capture failed", t);
            } finally {
                closeQuiet(mv);
                closeQuiet(fence);
                closeQuiet(buf);
            }
        }
        private static void captureVerifyPng() {
            Path target = validateVerifyPngPath(verifyPngPath);
            if (target == null) return;
            if (glW <= 0 || glH <= 0 || glW > 32768 || glH > 32768 || (long) glW * (long) glH > 64_000_000L) {
                warn("verifyPng skipped: invalid framebuffer size " + glW + "x" + glH, null);
                return;
            }
            if (kind == 4 || lastBlitView != null) { captureRenderpearlVerifyPng(target); return; }
            Class<?> gl = findGl11();
            if (gl == null) { warn("verifyPng skipped: org.lwjgl.opengl.GL11 unavailable", null); return; }
            byte[] png;
            try {
                Method mGetInt = gl.getMethod("glGetInteger", int.class);
                Method mStore = gl.getMethod("glPixelStorei", int.class, int.class);
                Method mRead = gl.getMethod("glReadPixels", int.class, int.class, int.class, int.class, int.class, int.class, ByteBuffer.class);
                Method mErr = optMethod(gl, "glGetError");
                Method mReadBuf = optMethod(gl, "glReadBuffer", int.class);
                ClassLoader glLoader = gl.getClassLoader();
                Method mBindFbo = findGlMethod(glLoader, "org.lwjgl.opengl.GL30", "glBindFramebuffer", int.class, int.class);
                if (mBindFbo == null) mBindFbo = findGlMethod(glLoader, "org.lwjgl.opengl.ARBFramebufferObject", "glBindFramebuffer", int.class, int.class);
                Method mBindBuf = findGlMethod(glLoader, "org.lwjgl.opengl.GL15", "glBindBuffer", int.class, int.class);
                if (mErr != null) drainGlErr(mErr);
                int prevReadFbo = glInt(mGetInt, GL_READ_FRAMEBUFFER_BINDING);
                boolean haveReadFbo = (mErr == null || glInt0(mErr) == 0);
                if (!haveReadFbo) { prevReadFbo = 0; drainGlErr(mErr); }
                int prevPbo = glInt(mGetInt, GL_PIXEL_PACK_BUFFER_BINDING);
                boolean havePbo = (mErr == null || glInt0(mErr) == 0);
                if (!havePbo) { prevPbo = 0; drainGlErr(mErr); }
                int prevAlign = glInt(mGetInt, 0x0D05), prevRowLen = glInt(mGetInt, 0x0D02);
                int prevSkipRows = glInt(mGetInt, 0x0D03), prevSkipPix = glInt(mGetInt, 0x0D04);
                int prevReadBuf = 0;
                boolean changedReadBuf = false, changedReadFbo = false, changedPbo = false, changedPack = false;
                ByteBuffer buf = ByteBuffer.allocateDirect(glW * glH * 4);
                try {
                    if (mErr != null) drainGlErr(mErr);
                    if (haveReadFbo) {
                        if (mBindFbo == null) {
                            if (prevReadFbo != 0) { warn("verifyPng aborted: read FBO " + prevReadFbo + " bound but glBindFramebuffer unavailable", null); return; }
                        } else {
                            try {
                                mBindFbo.invoke(null, Integer.valueOf(GL_READ_FRAMEBUFFER), Integer.valueOf(0));
                                int ferr = mErr != null ? glInt0(mErr) : 0;
                                if (ferr != 0) {
                                    drainGlErr(mErr);
                                    if (prevReadFbo != 0) { warn("verifyPng aborted: glBindFramebuffer(0) error 0x" + Integer.toHexString(ferr), null); return; }
                                } else {
                                    changedReadFbo = true;
                                }
                            } catch (Throwable ft) {
                                if (prevReadFbo != 0) { warn("verifyPng aborted: failed to unbind read FBO " + prevReadFbo, ft); return; }
                                warn("verifyPng skipped GL_READ_FRAMEBUFFER bind(0)", ft);
                            }
                        }
                    }
                    if (havePbo) {
                        if (mBindBuf == null) {
                            if (prevPbo != 0) { warn("verifyPng aborted: pixel pack buffer " + prevPbo + " bound but glBindBuffer unavailable", null); return; }
                        } else {
                            try {
                                mBindBuf.invoke(null, Integer.valueOf(GL_PIXEL_PACK_BUFFER), Integer.valueOf(0));
                                int perr = mErr != null ? glInt0(mErr) : 0;
                                if (perr != 0) {
                                    drainGlErr(mErr);
                                    if (prevPbo != 0) { warn("verifyPng aborted: glBindBuffer(0) error 0x" + Integer.toHexString(perr), null); return; }
                                } else {
                                    changedPbo = true;
                                }
                            } catch (Throwable bt) {
                                if (prevPbo != 0) { warn("verifyPng aborted: failed to unbind pixel pack buffer " + prevPbo, bt); return; }
                                warn("verifyPng skipped GL_PIXEL_PACK_BUFFER bind(0)", bt);
                            }
                        }
                    }
                    // GL_READ_BUFFER is per-framebuffer state; inspect and adjust it while default FBO 0 is bound.
                    if (mReadBuf != null) {
                        prevReadBuf = glInt(mGetInt, 0x0C02);
                        if (mErr == null || glInt0(mErr) == 0) {
                            if (prevReadBuf == 0x0405) {
                                mReadBuf.invoke(null, Integer.valueOf(0x0404));
                                if (mErr != null && glInt0(mErr) != 0) { drainGlErr(mErr); mReadBuf.invoke(null, Integer.valueOf(prevReadBuf)); }
                                else changedReadBuf = true;
                            }
                        } else {
                            drainGlErr(mErr);
                        }
                    }
                    changedPack = true;
                    mStore.invoke(null, Integer.valueOf(0x0D05), Integer.valueOf(1));
                    mStore.invoke(null, Integer.valueOf(0x0D02), Integer.valueOf(0));
                    mStore.invoke(null, Integer.valueOf(0x0D03), Integer.valueOf(0));
                    mStore.invoke(null, Integer.valueOf(0x0D04), Integer.valueOf(0));
                    mRead.invoke(null, Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(glW), Integer.valueOf(glH),
                        Integer.valueOf(0x1908), Integer.valueOf(0x1401), buf);
                    if (mErr != null) {
                        int err = glInt0(mErr);
                        if (err != 0) { warn("verifyPng failed: glReadPixels error 0x" + Integer.toHexString(err), null); return; }
                    }
                } finally {
                    if (changedPack) {
                        int safeAlign = (prevAlign == 1 || prevAlign == 2 || prevAlign == 4 || prevAlign == 8) ? prevAlign : 4;
                        try {
                            mStore.invoke(null, Integer.valueOf(0x0D05), Integer.valueOf(safeAlign));
                            mStore.invoke(null, Integer.valueOf(0x0D02), Integer.valueOf(Math.max(0, prevRowLen)));
                            mStore.invoke(null, Integer.valueOf(0x0D03), Integer.valueOf(Math.max(0, prevSkipRows)));
                            mStore.invoke(null, Integer.valueOf(0x0D04), Integer.valueOf(Math.max(0, prevSkipPix)));
                        } catch (Throwable rt) { warn("verifyPng failed to restore GL pack state", rt); }
                    }
                    // Restore GL_READ_BUFFER while default FBO 0 is still bound.
                    if (changedReadBuf) {
                        try { mReadBuf.invoke(null, Integer.valueOf(prevReadBuf)); }
                        catch (Throwable rt) { warn("verifyPng failed to restore GL_READ_BUFFER", rt); }
                    }
                    if (changedPbo) {
                        try { mBindBuf.invoke(null, Integer.valueOf(GL_PIXEL_PACK_BUFFER), Integer.valueOf(Math.max(0, prevPbo))); }
                        catch (Throwable rt) { warn("verifyPng failed to restore GL_PIXEL_PACK_BUFFER", rt); }
                    }
                    if (changedReadFbo) {
                        try { mBindFbo.invoke(null, Integer.valueOf(GL_READ_FRAMEBUFFER), Integer.valueOf(Math.max(0, prevReadFbo))); }
                        catch (Throwable rt) { warn("verifyPng failed to restore GL_READ_FRAMEBUFFER", rt); }
                    }
                }
                int totalBytes = glW * glH * 4;
                for (int i = 3; i < totalBytes; i += 4) buf.put(i, (byte) 0xFF);
                ((Buffer) buf).rewind();
                png = encodeRgbaPng(buf, glW, glH);
            } catch (Throwable t) {
                warn("verifyPng capture failed", t);
                return;
            }
            writeVerifyPngAtomic(target, png);
        }
        private static void writeVerifyPngAtomic(Path target, byte[] png) {
            Path parent = target.getParent(), tmp = null;
            boolean moved = false;
            try {
                if (Files.isSymbolicLink(target) || Files.isDirectory(target)) { warn("verifyPng rejected: target is symlink or directory: " + target, null); return; }
                tmp = Files.createTempFile(parent, ".marrow-vpng-", ".tmp");
                Files.write(tmp, png);
                moveReplace(tmp, target);
                moved = true;
                verifyPngSha256 = sha256Hex(png);
                verifyPngWritten = true;
            } catch (Throwable t) {
                warn("verifyPng write failed for " + target.getFileName(), t);
            } finally {
                if (!moved && tmp != null) {
                    try { Files.deleteIfExists(tmp); } catch (IOException dt) { warn("verifyPng temp cleanup failed", dt); }
                }
            }
        }
        /** Encodes bottom-up RGBA8 pixels into a deflated RGBA PNG (bitDepth=8, colorType=6). */
        public static byte[] encodeRgbaPng(byte[] bottomUpRgba, int w, int h) throws IOException {
            if (bottomUpRgba == null) throw new IllegalArgumentException("RGBA buffer is null");
            return encodeRgbaPng(ByteBuffer.wrap(bottomUpRgba), w, h);
        }
        /** Encodes a bottom-up RGBA8 ByteBuffer into a deflated RGBA PNG without mutating its position. */
        public static byte[] encodeRgbaPng(ByteBuffer bottomUpRgba, int w, int h) throws IOException {
            if (bottomUpRgba == null || w <= 0 || h <= 0 || w > 32768 || h > 32768 || (long) w * (long) h > 64_000_000L) {
                throw new IllegalArgumentException("Invalid RGBA PNG dimensions: " + w + "x" + h);
            }
            int rowBytes = w * 4, needed = rowBytes * h;
            if (bottomUpRgba.remaining() < needed) {
                throw new IllegalArgumentException("RGBA buffer too small: " + bottomUpRgba.remaining() + " < " + needed);
            }
            ByteBuffer dup = bottomUpRgba.duplicate();
            int base = dup.position();
            ByteArrayOutputStream idat = new ByteArrayOutputStream(Math.max(64, (w * h) >>> 2));
            Deflater def = new Deflater(Deflater.BEST_SPEED);
            try (DeflaterOutputStream dos = new DeflaterOutputStream(idat, def, 8192)) {
                byte[] row = new byte[rowBytes + 1];
                row[0] = 0;
                for (int y = h - 1; y >= 0; y--) {
                    ((Buffer) dup).position(base + y * rowBytes);
                    dup.get(row, 1, rowBytes);
                    dos.write(row);
                }
                dos.finish();
            } finally {
                def.end();
            }
            byte[] idatBytes = idat.toByteArray();
            byte[] ihdr = new byte[] {
                (byte) (w >>> 24), (byte) (w >>> 16), (byte) (w >>> 8), (byte) w,
                (byte) (h >>> 24), (byte) (h >>> 16), (byte) (h >>> 8), (byte) h,
                8, 6, 0, 0, 0
            };
            ByteArrayOutputStream out = new ByteArrayOutputStream(PNG_SIG.length + 25 + 12 + idatBytes.length + 12);
            DataOutputStream d = new DataOutputStream(out);
            CRC32 crc = new CRC32();
            d.write(PNG_SIG);
            writeChunk(d, CHUNK_IHDR, ihdr, crc);
            writeChunk(d, CHUNK_IDAT, idatBytes, crc);
            writeChunk(d, CHUNK_IEND, EMPTY_BYTES, crc);
            d.flush();
            return out.toByteArray();
        }
        private static void writeChunk(DataOutputStream d, byte[] type, byte[] data, CRC32 crc) throws IOException {
            d.writeInt(data.length);
            d.write(type, 0, 4);
            if (data.length > 0) d.write(data);
            crc.reset();
            crc.update(type, 0, 4);
            if (data.length > 0) crc.update(data);
            d.writeInt((int) crc.getValue());
        }
        /** Returns a quoted RFC 8259 JSON string literal, or the bare literal null when input is null. */
        public static String jsonEscape(String s) {
            if (s == null) return "null";
            StringBuilder sb = new StringBuilder(s.length() + 8).append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '"') sb.append("\\\"");
                else if (c == '\\') sb.append("\\\\");
                else if (c == '\b') sb.append("\\b");
                else if (c == '\f') sb.append("\\f");
                else if (c == '\n') sb.append("\\n");
                else if (c == '\r') sb.append("\\r");
                else if (c == '\t') sb.append("\\t");
                else if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", Integer.valueOf(c)));
                else sb.append(c);
            }
            return sb.append('"').toString();
        }
        private static void failTrial(String reason) {
            if (finished) return;
            finished = true;
            state = -1;
            warn("trial failed: " + reason, null);
            System.out.flush();
            System.err.flush();
            if (quit) exitProcess(1);
        }
        private static void exitProcess(int code) {
            Thread wd = new Thread(() -> {
                try { Thread.sleep(5000L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                Runtime.getRuntime().halt(code);
            }, "bench-probe-exit");
            wd.setDaemon(true);
            wd.start();
            System.exit(code);
        }
        private static synchronized void finish() {
            if (finished || inFinish || inIrisReload) return;
            inFinish = true;
            state = STATE_BUSY;
            try {
                finishLocked();
            } finally {
                inFinish = false;
                if (state == STATE_BUSY && !finished) state = -1;
            }
        }
        private static void finishLocked() {
            if (!sampleFinalized) {
                sampleFinalized = true;
                motionActive = false;
                sampleEndEpochMs = System.currentTimeMillis();
                queryViewport();
                finalEndGlW = glW;
                finalEndGlH = glH;
                querySurfaceAndThrottle();
                if (glInfoState != 2) captureGlInfo(true);
                sampleMem();
                if (mcState == 1) sampleChunkStats();
                boolean sOk = startGlW > 0 && startGlH > 0;
                boolean eOk = finalEndGlW > 0 && finalEndGlH > 0;
                boolean szOk = sOk && eOk && startGlW == finalEndGlW && startGlH == finalEndGlH;
                if (verifyPngPath != null && !verifyPngPath.isEmpty()) {
                    if (szOk) captureVerifyPng();
                    else warn("verifyPng skipped: framebuffer size invalid or resized", null);
                }
                if (irisSwapPack != null && irisSwapPhase == 0) {
                    if (startIrisSwapToB()) return;
                }
            }
            finished = true;
            motionActive = false;
            int endGlW = finalEndGlW, endGlH = finalEndGlH;
            boolean startOk = startGlW > 0 && startGlH > 0;
            boolean endOk = endGlW > 0 && endGlH > 0;
            boolean resized = startOk && endOk && (startGlW != endGlW || startGlH != endGlH);
            boolean sizeOk = startOk && endOk && !resized;
            if (sizeOk) { glW = endGlW; glH = endGlH; }
            else { glW = 0; glH = 0; }
            boolean hasReqSize = reqW > 0 && reqH > 0;
            boolean sizeMismatch = hasReqSize && (!sizeOk || glW != reqW || glH != reqH);
            boolean strictFail = strictSize && sizeMismatch;
            boolean trialOk = sizeOk && !strictFail;
            state = trialOk ? 5 : -1;
            String rejectReason = null;
            if (resized) {
                rejectReason = "framebuffer resized during sampling (" + startGlW + "x" + startGlH + " -> " + endGlW + "x" + endGlH + ")";
            } else if (!startOk && !endOk) {
                rejectReason = "framebuffer size unknown" + (hasReqSize ? " (requested " + reqW + "x" + reqH + ")" : "");
            } else if (!startOk) {
                rejectReason = "framebuffer size unknown at start of sampling (end " + endGlW + "x" + endGlH + ")";
            } else if (!endOk) {
                rejectReason = "framebuffer size unknown at end of sampling (start " + startGlW + "x" + startGlH + ")";
            } else if (strictFail) {
                rejectReason = "framebuffer size mismatch (requested " + reqW + "x" + reqH + ", actual " + glW + "x" + glH + ")";
            }
            int ec = trialOk ? 0 : 1;
            if (!trialOk) {
                warn("trial rejected: " + rejectReason, null);
            }
            if (saveWorld) saveIntegratedServer();
            if (outPath != null && !outPath.isEmpty()) try {
                int sp16 = 0, sp33 = 0, sp100 = 0;
                String minMsJson = "null", p50MsJson = "null", p95MsJson = "null", p99MsJson = "null", p999MsJson = "null", maxMsJson = "null";
                String avgFpsJson = "null", medFpsJson = "null", p1LowJson = "null", p01LowJson = "null";
                if (count > 0) {
                    long[] sorted = Arrays.copyOf(samples, count);
                    double sumNs = 0.0;
                    for (int i = 0; i < count; i++) {
                        long v = sorted[i];
                        sumNs += v;
                        if (v > SPIKE_16_7_NS) sp16++;
                        if (v > SPIKE_33_3_NS) sp33++;
                        if (v > SPIKE_100_NS) sp100++;
                    }
                    Arrays.sort(sorted);
                    long minNs = sorted[0];
                    long p50Ns = percentileNs(sorted, 0.50);
                    long p95Ns = percentileNs(sorted, 0.95);
                    long p99Ns = percentileNs(sorted, 0.99);
                    long p999Ns = percentileNs(sorted, 0.999);
                    long maxNs = sorted[count - 1];
                    minMsJson = fmt(minNs * 1e-6, 4);
                    p50MsJson = fmt(p50Ns * 1e-6, 4);
                    p95MsJson = fmt(p95Ns * 1e-6, 4);
                    p99MsJson = fmt(p99Ns * 1e-6, 4);
                    p999MsJson = fmt(p999Ns * 1e-6, 4);
                    maxMsJson = fmt(maxNs * 1e-6, 4);
                    if (sumNs > 0.0) avgFpsJson = fmt((count * 1e9) / sumNs, 2);
                    if (p50Ns > 0L) medFpsJson = fmt(1e9 / p50Ns, 2);
                    if (p99Ns > 0L) p1LowJson = fmt(1e9 / p99Ns, 2);
                    if (p999Ns > 0L) p01LowJson = fmt(1e9 / p999Ns, 2);
                }
                StringBuilder sb = new StringBuilder(count * 10 + 1024)
                    .append("{\"gl_width\":").append(sizeOk ? Integer.toString(glW) : "null")
                    .append(",\"gl_height\":").append(sizeOk ? Integer.toString(glH) : "null")
                    .append(",\"requested_width\":").append(reqW > 0 ? Integer.toString(reqW) : "null")
                    .append(",\"requested_height\":").append(reqH > 0 ? Integer.toString(reqH) : "null")
                    .append(",\"size_mismatch\":").append(sizeMismatch)
                    .append(",\"strict_size\":").append(strictSize)
                    .append(",\"surface_is_dxgi\":").append(surfaceIsDxgi != null ? surfaceIsDxgi.toString() : "null")
                    .append(",\"throttle_reason\":").append(jsonEscape(throttleReason))
                    .append(",\"gl_vendor\":").append(jsonEscape(glVendor)).append(",\"gl_renderer\":").append(jsonEscape(glRenderer))
                    .append(",\"gl_version\":").append(jsonEscape(glVersion))
                    .append(",\"cold_startup_ms\":").append(fmt(coldMs, 2)).append(",\"world_join_ms\":").append(fmt(joinMs, 2))
                    .append(",\"sample_start_epoch_ms\":").append(sampleStartEpochMs > 0L ? Long.toString(sampleStartEpochMs) : "null")
                    .append(",\"sample_end_epoch_ms\":").append(sampleEndEpochMs > 0L ? Long.toString(sampleEndEpochMs) : "null")
                    .append(",\"draw_calls_per_frame\":null,\"rss_mb_steady\":").append(mb(rssSteady)).append(",\"rss_mb_peak\":").append(mb(rssPeak))
                    .append(",\"heap_used_mb\":").append(mb(heapUsed)).append(",\"heap_total_mb\":").append(mb(heapTotal)).append(",\"committed_vm_mb\":").append(mb(commitVm))
                    .append(",\"settle_ms\":").append(settleMsCfg).append(",\"warmup_ms\":").append(warmMsCfg).append(",\"duration_ms\":").append(durationMsCfg)
                    .append(",\"chunks_settled\":").append(waitChunks ? Boolean.toString(chunksSettled) : "null")
                    .append(",\"chunk_wait_ms\":").append(waitChunks ? fmt(chunkWaitMs, 2) : "null")
                    .append(",\"warmup_frames\":").append(warmCfg).append(",\"measured_frames\":").append(count)
                    .append(",\"min_ms\":").append(minMsJson)
                    .append(",\"verify_png_written\":").append(verifyPngWritten).append(",\"verify_png_sha256\":").append(jsonEscape(verifyPngSha256))
                    .append(",\"hud_hidden\":").append(hudHidden).append(",\"hand_hidden\":").append(handHidden)
                    .append(",\"camera\":");
                appendCameraJson(sb, reqCamera);
                sb.append(",\"world_time_ticks\":").append(reqTime >= 0L ? Long.toString(reqTime) : "null")
                    .append(",\"render_distance\":").append(reqRd > 0 ? Integer.toString(reqRd) : "null")
                    .append(",\"weather\":").append(jsonEscape(reqWeather))
                    .append(",\"spectator\":").append(reqSpectator)
                    .append(",\"camera_applied\":").append(cameraApplied)
                    .append(",\"time_applied\":").append(timeApplied)
                    .append(",\"render_distance_applied\":").append(rdApplied)
                    .append(",\"weather_applied\":").append(weatherApplied)
                    .append(",\"server_overrides_timed_out\":").append(serverOverridesTimedOut)
                    .append(",\"cmds_executed\":").append(cmdsExecuted)
                    .append(",\"flight_waypoints\":").append(reqFlight != null ? Integer.toString(reqFlight.length) : "null")
                    .append(",\"chunks_crossed\":").append(reqFlight != null ? Integer.toString(chunksCrossed) : "null")
                    .append(",\"private_mb_steady\":").append(mb(privateSteady))
                    .append(",\"footprint_mb_peak\":").append(mb(footprintPeak))
                    .append(",\"loaded_chunks\":").append(loadedChunks >= 0 ? Integer.toString(loadedChunks) : "null")
                    .append(",\"rendered_sections\":").append(renderedSections >= 0 ? Integer.toString(renderedSections) : "null")
                    .append(",\"spikes_gt_16_7ms\":").append(sp16)
                    .append(",\"spikes_gt_33_3ms\":").append(sp33)
                    .append(",\"spikes_gt_100ms\":").append(sp100)
                    .append(",\"spikes_gt_16_7_ms\":").append(sp16)
                    .append(",\"spikes_gt_33_3_ms\":").append(sp33)
                    .append(",\"spikes_gt_100_ms\":").append(sp100)
                    .append(",\"p50_ms\":").append(p50MsJson)
                    .append(",\"p95_ms\":").append(p95MsJson)
                    .append(",\"p99_ms\":").append(p99MsJson)
                    .append(",\"p999_ms\":").append(p999MsJson)
                    .append(",\"max_ms\":").append(maxMsJson)
                    .append(",\"avg_fps\":").append(avgFpsJson)
                    .append(",\"med_fps\":").append(medFpsJson)
                    .append(",\"p1_low_fps\":").append(p1LowJson)
                    .append(",\"p01_low_fps\":").append(p01LowJson)
                    .append(",\"first_frame_ms\":").append(firstFrameMs >= 0.0 ? fmt(firstFrameMs, 2) : "null")
                    .append(",\"sampling_start_ms\":").append(samplingStartMs >= 0.0 ? fmt(samplingStartMs, 2) : "null")
                    .append(",\"present_hook_kind\":").append(kind > 0 ? Integer.toString(kind) : "null");
                if (recordT0) {
                    sb.append(",\"t0_first_present_ms\":").append(firstPresentNs > 0L ? fmt((firstPresentNs - startNs) * 1e-6, 2) : "null")
                        .append(",\"t0_splash_done_ms\":").append(splashDone ? fmt((splashNs - startNs) * 1e-6, 2) : "null")
                        .append(",\"t0_world_join_ms\":").append(worldJoinNs > 0L ? fmt((worldJoinNs - startNs) * 1e-6, 2) : "null")
                        .append(",\"t0_sampling_start_ms\":").append(sampleStartNs > 0L ? fmt((sampleStartNs - startNs) * 1e-6, 2) : "null")
                        .append(",\"first_frame_to_sample_ms\":").append((firstPresentNs > 0L && sampleStartNs >= firstPresentNs) ? fmt((sampleStartNs - firstPresentNs) * 1e-6, 2) : "null")
                        .append(",\"pre_sample_frames\":").append(preSampleFrames)
                        .append(",\"pre_sample_max_ms\":").append(preSampleFrames > 0L ? fmt(preSampleMaxNs * 1e-6, 4) : "null")
                        .append(",\"pre_sample_spikes_gt_16_7_ms\":").append(preSampleGt16)
                        .append(",\"pre_sample_spikes_gt_33_3_ms\":").append(preSampleGt33)
                        .append(",\"pre_sample_spikes_gt_100_ms\":").append(preSampleGt100);
                }
                if (irisSwapPack != null) {
                    sb.append(",\"iris_swap\":{")
                        .append("\"pack_a\":").append(jsonEscape(irisSwapPackA))
                        .append(",\"pack_b\":").append(jsonEscape(irisSwapPack))
                        .append(",\"a_to_b_reload_ms\":").append(irisSwapABReloadMs >= 0.0 ? fmt(irisSwapABReloadMs, 2) : "null")
                        .append(",\"a_to_b_total_ms\":").append(irisSwapABTotalMs >= 0.0 ? fmt(irisSwapABTotalMs, 2) : "null")
                        .append(",\"b_fallback\":").append(irisSwapBFallback != null ? irisSwapBFallback.toString() : "null")
                        .append(",\"b_to_a_reload_ms\":").append(irisSwapBAReloadMs >= 0.0 ? fmt(irisSwapBAReloadMs, 2) : "null")
                        .append(",\"b_to_a_total_ms\":").append(irisSwapBATotalMs >= 0.0 ? fmt(irisSwapBATotalMs, 2) : "null")
                        .append(",\"a_fallback\":").append(irisSwapAFallback != null ? irisSwapAFallback.toString() : "null")
                        .append(",\"error\":").append(jsonEscape(irisSwapError))
                        .append('}');
                }
                sb.append(",\"frame_ns\":[");
                for (int i = 0; i < count; i++) { if (i > 0) sb.append(','); sb.append(samples[i]); }
                Path out = Paths.get(outPath).toAbsolutePath(), tmp = out.resolveSibling(out.getFileName().toString() + ".tmp");
                if (out.getParent() != null) Files.createDirectories(out.getParent());
                Files.write(tmp, sb.append("]}\n").toString().getBytes(StandardCharsets.UTF_8));
                moveReplace(tmp, out);
            } catch (Throwable t) { warn("write failed", t); ec = 1; }
            System.out.println("[BenchProbe] done frames=" + count + " res=" + (sizeOk ? (glW + "x" + glH) : (resized ? "resized" : "unknown"))
                + (sizeMismatch ? " size_mismatch=true" : ""));
            System.out.flush(); System.err.flush();
            if (quit) exitProcess(ec);
        }
        private static void moveReplace(Path src, Path dst) throws IOException {
            try { Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING); }
        }
        private static String sha256Hex(byte[] data) throws Exception {
            byte[] dig = MessageDigest.getInstance("SHA-256").digest(data);
            char[] hex = new char[dig.length * 2];
            for (int i = 0; i < dig.length; i++) {
                int v = dig[i] & 0xFF;
                hex[i * 2] = HEX_DIGITS.charAt(v >>> 4);
                hex[i * 2 + 1] = HEX_DIGITS.charAt(v & 0x0F);
            }
            return new String(hex);
        }
        private static String cleanLine(String s) {
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                sb.append((c == '\r' || c == '\n' || c < 0x20) ? ' ' : c);
            }
            return sb.toString();
        }
        private static void warn(String msg, Throwable t) { Throwable c = (t instanceof InvocationTargetException && t.getCause() != null) ? t.getCause() : t; System.err.println(c != null ? "[BenchProbe] " + msg + ": " + c : "[BenchProbe] " + msg); }
        private static void warnOnce(long bit, String msg, Throwable t) { if ((warnMask & bit) == 0L) { warnMask |= bit; warn(msg, t); } }
        private static int glInt(Method m, int pname) throws Exception { return ((Number) m.invoke(null, Integer.valueOf(pname))).intValue(); }
        private static int glInt0(Method m) throws Exception { return ((Number) m.invoke(null)).intValue(); }
        private static void drainGlErr(Method mErr) throws Exception {
            for (int i = 0; i < 16 && glInt0(mErr) != 0; i++) {}
        }
        private static Method findGlMethod(ClassLoader cl, String className, String methodName, Class<?>... params) {
            try {
                Class<?> c = Class.forName(className, false, cl);
                Method m = c.getMethod(methodName, params);
                return Modifier.isStatic(m.getModifiers()) ? m : null;
            } catch (ClassNotFoundException e) {
                return null;
            } catch (NoSuchMethodException e) {
                return null;
            } catch (Throwable t) {
                warnOnce(131072, "lookup " + className + "." + methodName + " failed", t);
                return null;
            }
        }
        private static void appendCameraJson(StringBuilder sb, double[] cam) {
            if (cam == null || cam.length != 5) { sb.append("null"); return; }
            sb.append('[');
            for (int i = 0; i < 5; i++) {
                if (i > 0) sb.append(',');
                double v = cam[i];
                sb.append(Double.toString(v == 0.0 ? 0.0 : v));
            }
            sb.append(']');
        }
        private static Method optMethod(Class<?> c, String name, Class<?>... params) {
            try { return c.getMethod(name, params); } catch (NoSuchMethodException e) { return null; }
        }
        private static Method optVoidMethod(Class<?> c, String name, Class<?>... params) {
            Method m = optMethod(c, name, params);
            return (m != null && m.getReturnType() == void.class) ? m : null;
        }
        private static Method findMethodByNameAndArity(Class<?> c, String name, int arity) {
            for (Method m : c.getMethods()) {
                if (!m.isSynthetic() && !m.isBridge() && name.equals(m.getName()) && m.getParameterCount() == arity) {
                    return m;
                }
            }
            return null;
        }
        private static Method findUniqueStaticMethod(Class<?> c, Class<?> retType, Class<?>... params) {
            Method found = null;
            for (Method m : c.getMethods()) {
                int mod = m.getModifiers();
                if (!Modifier.isStatic(mod) || m.isSynthetic() || m.isBridge()) continue;
                if (m.getReturnType() == retType && Arrays.equals(m.getParameterTypes(), params)) {
                    if (found != null) return null;
                    found = m;
                }
            }
            return found;
        }
        private static Method findUniqueInstanceMethod(Class<?> c, Class<?> retType, Class<?>... params) {
            Method found = null;
            for (Method m : c.getMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || m.isSynthetic() || m.isBridge() || m.getDeclaringClass() == Object.class) continue;
                if (m.getReturnType() == retType && Arrays.equals(m.getParameterTypes(), params)) {
                    if (found != null) return null;
                    found = m;
                }
            }
            return found;
        }
        private static Method findUniqueDeclaredLongSetterExcluding(Class<?> c, String targetClassName, String excludedName) {
            for (Class<?> cur = c; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                if (!targetClassName.equals(cur.getName())) continue;
                Method found = null;
                for (Method m : cur.getDeclaredMethods()) {
                    int mod = m.getModifiers();
                    if (!Modifier.isPublic(mod) || Modifier.isStatic(mod) || m.isSynthetic() || m.isBridge()) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    if (m.getReturnType() == void.class && pts.length == 1 && pts[0] == long.class && !excludedName.equals(m.getName())) {
                        if (found != null) return null;
                        found = m;
                    }
                }
                return found;
            }
            return null;
        }
        private static int pInt(String k, int def, int min) { return Math.max(min, Integer.getInteger("bench.probe." + k, def).intValue()); }
        private static long pLong(String k, long def, long min, long max) { return Math.max(min, Math.min(max, Long.getLong("bench.probe." + k, def).longValue())); }
        private static String mb(long b) { return b >= 0L ? fmt(b / 1048576.0, 1) : "null"; }
        private static long percentileNs(long[] sorted, double p) {
            int n = sorted.length;
            int idx = (int) Math.ceil(p * n) - 1;
            if (idx < 0) idx = 0;
            else if (idx >= n) idx = n - 1;
            return sorted[idx];
        }
        private static String fmt(double v, int d) { return String.format(Locale.ROOT, "%." + d + "f", Double.valueOf(Double.isFinite(v) ? v : 0.0)); }
        private static Field findFDeep(Class<?> c, Class<?> type, String name) {
            for (Class<?> cur = c; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                try {
                    Field f = cur.getDeclaredField(name);
                    if (type == null || f.getType() == type) return f;
                } catch (NoSuchFieldException ignored) {}
            }
            return null;
        }
        private static Field findF(Class<?> c, String... ns) {
            for (String n : ns) {
                try { return c.getField(n); } catch (NoSuchFieldException e) { /* check declared */ }
                try { return c.getDeclaredField(n); } catch (NoSuchFieldException e) { /* try next name */ }
            }
            return null;
        }
        private static Field findFObj(Class<?> c, String... ns) {
            for (String n : ns) {
                Field f = findF(c, n);
                if (f != null && !f.getType().isPrimitive()) return f;
            }
            return null;
        }
        private static Field findFType(Class<?> c, Class<?> type, String... ns) {
            for (String n : ns) {
                Field f = findF(c, n);
                if (f != null && f.getType() == type) return f;
            }
            return null;
        }
        private static Field findFTypeName(Class<?> c, String typeName, String... ns) {
            for (String n : ns) {
                Field f = findF(c, n);
                if (f != null && typeName.equals(f.getType().getName())) return f;
            }
            return null;
        }
        private static Field findUniqueFieldByTypeName(Class<?> c, String typeName) {
            Field found = null;
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (typeName.equals(f.getType().getName())) {
                    if (found != null) return null;
                    found = f;
                }
            }
            return found;
        }
        private static Field findUniqueInstanceFieldByType(Class<?> c, Class<?> type) {
            Field found = null;
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType() == type) {
                    if (found != null) return null;
                    found = f;
                }
            }
            return found;
        }
        private static Field findIntermediaryField(Class<?> c, String typeName, String fieldName) {
            Field f = findFTypeName(c, typeName, fieldName);
            if (f != null) return f;
            f = findFObj(c, fieldName);
            if (f != null) return f;
            return findUniqueFieldByTypeName(c, typeName);
        }
        private static void makeAccessible(Field f) {
            if (f == null) return;
            if (!Modifier.isPublic(f.getModifiers()) || !Modifier.isPublic(f.getDeclaringClass().getModifiers())) {
                try { f.setAccessible(true); } catch (Throwable t) { warn("field inaccessible: " + f.getName(), t); }
            }
        }
    }
}
