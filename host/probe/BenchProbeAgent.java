package com.marrow.probe;

import java.io.*;
import java.lang.instrument.*;
import java.lang.reflect.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/** Neutral, read-only frame-timer javaagent matching tests/bench/bench_ab.ts (Java 8, 21, 25). */
public final class BenchProbeAgent {
    private static final String HOOK_BIN = "com.marrow.probe.BenchProbeAgent$Hook", HOOK_INT = "com/marrow/probe/BenchProbeAgent$Hook";
    private static final int GLFW_FOCUSED = 0x00020001, GLFW_VISIBLE = 0x00020004, GLFW_AUTO_ICONIFY = 0x00020006, GLFW_FOCUS_ON_SHOW = 0x0002000C;
    private static final long SDL_WINDOW_HIDDEN = 0x0000000000000008L;
    private static Class<?> hookClass;
    private static Method mSetSwap, mSetGl, mSetMc, mSetEarly;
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
            byte[] out = patchStatic(buf, "SDL_GL_SwapWindow", "(J)Z", "onSdl");
            if (isHeadless()) {
                byte[] base = out != null ? out : buf;
                byte[] h1 = patchSdlCreateWindowHeadless(base, "(Ljava/lang/CharSequence;IIJ)J", "cs");
                if (h1 != null) { out = h1; base = h1; }
                byte[] h2 = patchSdlCreateWindowHeadless(base, "(Ljava/nio/ByteBuffer;IIJ)J", "bb");
                if (h2 != null) { out = h2; base = h2; }
                byte[] h3 = patchStaticReturnTrueJZ(base, "SDL_ShowWindow");
                if (h3 != null) { out = h3; }
            }
            return out;
        }
        if ("com/mojang/renderpearl/frontend/FrontendGpuSurface".equals(name)) {
            byte[] out = patchInstanceVoid(buf, "present", "onRenderpearl");
            byte[] base = out != null ? out : buf;
            byte[] b2 = patchInstanceTwoRefVoid(
                base, "blitFromTexture",
                "(Lcom/mojang/renderpearl/api/commands/CommandEncoder;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V",
                "onRenderpearlBlit");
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
        if (out != null) { openModule(inst, mod, hookClass, false); call(mSetSwap, cl); }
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
    /** Renames a non-static ()V method to $$probe$<name> and adds a branchless wrapper calling Hook.<hook>(this). */
    public static byte[] patchInstanceVoid(byte[] b, String name, String hook) {
        if (b == null || b.length < 24 || name == null || hook == null || i4(b, 0) != 0xCAFEBABE) return null;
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
                        if (ni == 0 && name.equals(s)) ni = i;
                        else if (di == 0 && "()V".equals(s)) di = i;
                        else if (ci == 0 && "Code".equals(s)) ci = i;
                        else if (ei == 0 && "Exceptions".equals(s)) ei = i;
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
                if (mn == ni && md == di && (ma & 0x0508) == 0) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int base = cpCount, oRef = base + 2, hRef = base + 8, oAc = 0, wAc = 0, ap = ts + 8;
            byte[] code = new byte[] {
                0x2A, (byte) 0xB7, (byte) (oRef >>> 8), (byte) oRef,
                0x2A, (byte) 0xB8, (byte) (hRef >>> 8), (byte) hRef,
                (byte) 0xB1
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
            d.writeByte(1); d.writeUTF(HOOK_INT); d.writeByte(7); d.writeShort(base + 3);
            d.writeByte(1); d.writeUTF(hook); d.writeByte(1); d.writeUTF("(Ljava/lang/Object;)V");
            d.writeByte(12); d.writeShort(base + 5); d.writeShort(base + 6);
            d.writeByte(10); d.writeShort(base + 4); d.writeShort(base + 7);
            d.write(b, cpEnd, mcPos - cpEnd); d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt(12 + code.length); d.writeShort(1); d.writeShort(1);
            d.writeInt(code.length); d.write(code); d.writeInt(0); d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchInstanceVoid failed for " + name + ": " + t);
            return null;
        }
    }
    /** Renames a non-static (L...;L...;)V method and adds a branchless wrapper calling Hook.<hook>(arg2). */
    public static byte[] patchInstanceTwoRefVoid(byte[] b, String name, String desc, String hook) {
        if (b == null || b.length < 24 || name == null || desc == null || hook == null || i4(b, 0) != 0xCAFEBABE) return null;
        try {
            int cpCount = u2(b, 8), p = 10, ni = 0, di = 0, ci = 0, ei = 0;
            String renamed = "$$probe$" + name;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 160) {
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
            if (ni == 0 || di == 0 || ci == 0 || cpCount + 9 >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p, thisCls = u2(b, p + 2); p += 6; p += u2(b, p) * 2 + 2;
            int fc = u2(b, p); p += 2; for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p), mStart = p + 2, ts = -1, te = -1, ta = 0, tac = 0; p = mStart;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int base = cpCount, oRef = base + 2, hRef = base + 8, oAc = 0, wAc = 0, ap = ts + 8;
            byte[] code = new byte[] {
                0x2A, 0x2B, 0x2C, (byte) 0xB7, (byte) (oRef >>> 8), (byte) oRef,
                0x2C, (byte) 0xB8, (byte) (hRef >>> 8), (byte) hRef,
                (byte) 0xB1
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
            d.writeByte(1); d.writeUTF(HOOK_INT); d.writeByte(7); d.writeShort(base + 3);
            d.writeByte(1); d.writeUTF(hook); d.writeByte(1); d.writeUTF("(Ljava/lang/Object;)V");
            d.writeByte(12); d.writeShort(base + 5); d.writeShort(base + 6);
            d.writeByte(10); d.writeShort(base + 4); d.writeShort(base + 7);
            d.write(b, cpEnd, mcPos - cpEnd); d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt(12 + code.length); d.writeShort(3); d.writeShort(3);
            d.writeInt(code.length); d.write(code); d.writeInt(0); d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchInstanceTwoRefVoid failed for " + name + ": " + t);
            return null;
        }
    }
    /** Renames a static SDLVideo.SDL_CreateWindow overload and ORs SDL_WINDOW_HIDDEN into its flags argument. */
    public static byte[] patchSdlCreateWindowHeadless(byte[] b, String desc, String suffix) {
        boolean okDesc = "(Ljava/lang/CharSequence;IIJ)J".equals(desc) || "(Ljava/nio/ByteBuffer;IIJ)J".equals(desc);
        if (b == null || b.length < 24 || !okDesc || suffix == null || suffix.isEmpty() || i4(b, 0) != 0xCAFEBABE) return null;
        try {
            int cpCount = u2(b, 8), p = 10, ni = 0, di = 0, ci = 0, ei = 0;
            String renamed = "$$probe$SDL_CreateWindow$" + suffix;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 64) {
                        String s = new String(b, p, len, StandardCharsets.ISO_8859_1);
                        if (renamed.equals(s)) return null;
                        if (ni == 0 && "SDL_CreateWindow".equals(s)) ni = i;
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
            if (ni == 0 || di == 0 || ci == 0 || cpCount + 5 >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p, thisCls = u2(b, p + 2); p += 6; p += u2(b, p) * 2 + 2;
            int fc = u2(b, p); p += 2; for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p), mStart = p + 2, ts = -1, te = -1, ta = 0, tac = 0; p = mStart;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0x0008) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int base = cpCount, oRef = base + 2, flagIdx = base + 3, oAc = 0, wAc = 0, ap = ts + 8;
            byte[] code = new byte[] {
                0x2A, 0x1B, 0x1C, 0x21,
                0x14, (byte) (flagIdx >>> 8), (byte) flagIdx,
                (byte) 0x81,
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
            d.write(b, 0, 8); d.writeShort(cpCount + 5); d.write(b, 10, cpEnd - 10);
            d.writeByte(1); d.writeUTF(renamed);
            d.writeByte(12); d.writeShort(base); d.writeShort(di);
            d.writeByte(10); d.writeShort(thisCls); d.writeShort(base + 1);
            d.writeByte(5); d.writeLong(SDL_WINDOW_HIDDEN);
            d.write(b, cpEnd, mcPos - cpEnd); d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt(12 + code.length); d.writeShort(7); d.writeShort(5);
            d.writeInt(code.length); d.write(code); d.writeInt(0); d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchSdlCreateWindowHeadless failed for " + desc + ": " + t);
            return null;
        }
    }
    /** Renames a static (J)Z method (such as SDL_ShowWindow) and replaces it with a branchless return true in headless mode. */
    public static byte[] patchStaticReturnTrueJZ(byte[] b, String name) {
        if (b == null || b.length < 24 || name == null || i4(b, 0) != 0xCAFEBABE) return null;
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
                        if (ni == 0 && name.equals(s)) ni = i;
                        else if (di == 0 && "(J)Z".equals(s)) di = i;
                        else if (ci == 0 && "Code".equals(s)) ci = i;
                        else if (ei == 0 && "Exceptions".equals(s)) ei = i;
                    }
                    p += len;
                } else if (tag == 5 || tag == 6) { p += 8; i++; }
                else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) p += 4;
                else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) p += 2;
                else if (tag == 15) p += 3; else return null;
            }
            if (ni == 0 || di == 0 || ci == 0 || cpCount + 1 >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p; p += 6; p += u2(b, p) * 2 + 2;
            int fc = u2(b, p); p += 2; for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p), mStart = p + 2, ts = -1, te = -1, ta = 0, tac = 0; p = mStart;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0x0008) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int base = cpCount, oAc = 0, wAc = 0, ap = ts + 8;
            byte[] code = new byte[] { 0x04, (byte) 0xAC };
            ByteArrayOutputStream oA = new ByteArrayOutputStream(), wA = new ByteArrayOutputStream(), out = new ByteArrayOutputStream(b.length + 128);
            for (int i = 0; i < tac; i++, ap += 6 + i4(b, ap + 2)) {
                int an = u2(b, ap), al = 6 + i4(b, ap + 2);
                if (an == ci || an == ei) { oA.write(b, ap, al); oAc++; }
                if (an != ci) { wA.write(b, ap, al); wAc++; }
            }
            DataOutputStream d = new DataOutputStream(out);
            d.write(b, 0, 8); d.writeShort(cpCount + 1); d.write(b, 10, cpEnd - 10);
            d.writeByte(1); d.writeUTF(renamed);
            d.write(b, cpEnd, mcPos - cpEnd); d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt(12 + code.length); d.writeShort(1); d.writeShort(2);
            d.writeInt(code.length); d.write(code); d.writeInt(0); d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchStaticReturnTrueJZ failed for " + name + ": " + t);
            return null;
        }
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
        private static final int MIN_RENDER_DIST = 2, MAX_RENDER_DIST = 64;
        private static final double MAX_CAM_XZ = 30_000_000.0, MAX_CAM_Y = 4096.0, MAX_CAM_YAW = 360.0, MAX_CAM_PITCH = 90.0;
        private static final int GL_READ_FRAMEBUFFER = 0x8CA8, GL_READ_FRAMEBUFFER_BINDING = 0x8CAA;
        private static final int GL_PIXEL_PACK_BUFFER = 0x88EB, GL_PIXEL_PACK_BUFFER_BINDING = 0x88ED;

        private static int kind, warmLeft, warmCfg, reqW, reqH, reqRd, glW, glH, startGlW, startGlH, delay, settleNeed, settleCur, boot, mcState, mcInspectRetries, glInfoState, warnMask;
        private static long startNs, splashNs, lastWin, reqTime, rssSteady, rssPeak, heapUsed, heapTotal, commitVm, settleMsCfg, settleDelayNs, settleDeadlineNs;
        private static long durationMsCfg, sampleDurationNs, sampleDeadlineNs, chunkWaitTimeoutNs, chunkWaitStartNs, chunkWaitDeadlineNs, chunkQuietSinceNs, chunkNextPollNs;
        private static double coldMs, joinMs, chunkWaitMs;
        private static double[] reqCamera;
        private static volatile boolean earlyDisplaySeen;
        private static boolean splashDone, finished, quit, waitWorld, verifyPngWritten, hideHud, hideHand, hudApplied, hudHidden, handHidden, settlePending;
        private static boolean waitChunks, chunkWaitPending, chunkHookProbed, chunksSettled;
        private static boolean overridesApplied, cameraApplied, timeApplied, rdApplied;
        private static volatile String mcName;
        private static volatile ClassLoader mcCl;
        private static volatile Thread renderThread;
        private static String outPath, verifyPngPath, verifyPngSha256, glVendor, glRenderer, glVersion;
        private static ClassLoader swapCl, glCl;
        private static volatile Object lastSurface, lastBlitView;
        private static Method mInst, mSetRenderHand, mHasRenderedAll, mGuiScreen, mGuiOverlay;
        private static Field fLvl, fScr, fOv, fGui, fGameThread, fOpts, fHideGui, fGameRenderer, fRenderHand, fPlayer, fLevelRenderer;

        public static synchronized void init() {
            warmCfg = pInt("warmup", 120, 0);
            durationMsCfg = pLong("durationMs", 0L, 0L, MAX_DURATION_MS);
            sampleDurationNs = durationMsCfg * 1_000_000L;
            sampleDeadlineNs = 0L;
            int reqFrames = pInt("frames", 300, 1);
            samples = new long[durationMsCfg > 0L ? Math.max(reqFrames, DURATION_SAMPLE_CAP) : reqFrames];
            reqW = pInt("width", 0, 0); reqH = pInt("height", 0, 0); delay = pInt("delayFrames", 0, 0); settleNeed = pInt("settle", 5, 1);
            settleMsCfg = pLong("settleMs", 0L, 0L, MAX_SETTLE_MS); settleDelayNs = settleMsCfg * 1_000_000L; settleDeadlineNs = 0L;
            waitChunks = Boolean.parseBoolean(System.getProperty("bench.probe.waitChunks", "false"));
            chunkWaitTimeoutNs = pLong("waitChunksTimeoutMs", 45_000L, 0L, MAX_SETTLE_MS) * 1_000_000L;
            chunkWaitStartNs = chunkWaitDeadlineNs = chunkQuietSinceNs = chunkNextPollNs = 0L;
            chunkWaitMs = 0.0;
            chunkWaitPending = chunkHookProbed = chunksSettled = false;
            reqCamera = parseCamera(System.getProperty("bench.probe.camera"));
            reqTime = parseTime(System.getProperty("bench.probe.time"));
            reqRd = parseRd(System.getProperty("bench.probe.rd"));
            outPath = System.getProperty("bench.probe.out", "");
            verifyPngPath = System.getProperty("bench.probe.verifyPng", "");
            quit = Boolean.parseBoolean(System.getProperty("bench.probe.quit", "true"));
            waitWorld = Boolean.parseBoolean(System.getProperty("bench.probe.waitWorld", "true")) && !System.getProperty("bench.probe.world", "").isEmpty();
            hideHud = Boolean.parseBoolean(System.getProperty("bench.probe.hideHud", "false"));
            hideHand = Boolean.parseBoolean(System.getProperty("bench.probe.hideHand", "false"));
            state = kind = count = glW = glH = startGlW = startGlH = settleCur = boot = mcState = mcInspectRetries = glInfoState = warnMask = 0; warmLeft = warmCfg;
            lastWin = 0L; lastSurface = null; lastBlitView = null; rssSteady = rssPeak = commitVm = -1L; coldMs = joinMs = 0.0;
            splashDone = finished = verifyPngWritten = earlyDisplaySeen = hudApplied = hudHidden = handHidden = settlePending = false;
            overridesApplied = cameraApplied = timeApplied = rdApplied = false;
            verifyPngSha256 = glVendor = glRenderer = glVersion = null;
            renderThread = null;
            mInst = mSetRenderHand = mHasRenderedAll = mGuiScreen = mGuiOverlay = null;
            fLvl = fScr = fOv = fGui = fGameThread = fOpts = fHideGui = fGameRenderer = fRenderHand = fPlayer = fLevelRenderer = null;
            chunkHookProbed = false;
            startNs = splashNs = prevNs = System.nanoTime();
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
        public static void setSwapLoader(ClassLoader cl) { if (cl != null) swapCl = cl; }
        public static void setGlLoader(ClassLoader cl) { glCl = cl; }
        public static void markEarlyDisplay() { earlyDisplaySeen = true; }
        public static synchronized void setMc(String name, ClassLoader cl) {
            mcName = name; mcCl = cl; mcState = 0; mcInspectRetries = 0; hudApplied = false; overridesApplied = false;
            mInst = mSetRenderHand = mHasRenderedAll = mGuiScreen = mGuiOverlay = null;
            fLvl = fScr = fOv = fGui = fGameThread = fOpts = fHideGui = fGameRenderer = fRenderHand = fPlayer = fLevelRenderer = null;
            chunkHookProbed = false;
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
        public static void onGlfw(long win) { if (state == 2 && Thread.currentThread() == renderThread) recordFrame(); else slow(1, win); }
        public static void onSdl(long win) { if (state == 3 && Thread.currentThread() == renderThread) recordFrame(); else slow(2, win); }
        public static void onDisplay() { if (state == 4 && Thread.currentThread() == renderThread) recordFrame(); else slow(3, 0L); }
        public static void onRenderpearlBlit(Object view) { if (view != null) lastBlitView = view; }
        public static void onRenderpearl(Object surface) {
            if (state == 6 && Thread.currentThread() == renderThread) recordFrame();
            else { if (surface != null) lastSurface = surface; slow(4, 0L); }
        }
        public static void recordFrame() {
            long now = System.nanoTime(), d = now - prevNs; prevNs = now; int i = count; long[] buf = samples;
            if (i < buf.length) {
                buf[i++] = d > 0L ? d : 1L;
                count = i;
                long dl = sampleDeadlineNs;
                if (i == buf.length || (dl != 0L && now - dl >= 0L)) finish();
            }
        }
        private static synchronized void slow(int k, long win) {
            if (finished || state < 0 || state >= 2) return;
            Thread cur = Thread.currentThread();
            if (isIgnoredThread(cur)) return;
            if (renderThread != null && cur != renderThread) return;
            if (state == 0 && earlyDisplaySeen && isEarlyDisplayStack(cur)) return;
            if (mcName == null && (waitWorld || earlyDisplaySeen)) return;
            if (kind != 0 && kind != k) return;
            if (state == 0) {
                if (!isReady(cur)) return;
                kind = k; if (win != 0L) lastWin = win;
                renderThread = cur;
                if (glInfoState == 0) captureGlInfo(false);
                long now = System.nanoTime(); if (!splashDone) emitSplash(now);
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
                if (settleDelayNs > 0L) {
                    settleDeadlineNs = System.nanoTime() + settleDelayNs;
                    settlePending = true;
                } else {
                    settlePending = false;
                    if (waitChunks) beginChunkWait(System.nanoTime());
                    else if (warmLeft == 0) beginSampling();
                }
            } else if (state == 1) {
                if (win != 0L) lastWin = win;
                if (glInfoState == 0) captureGlInfo(false);
                if (settlePending) {
                    long now = System.nanoTime();
                    if (now - settleDeadlineNs < 0L) return;
                    settlePending = false;
                    if (waitChunks) beginChunkWait(now);
                    else if (warmLeft == 0) beginSampling();
                    return;
                }
                if (chunkWaitPending) {
                    if (!pollChunkWait(System.nanoTime())) return;
                    chunkWaitPending = false;
                    if (warmLeft == 0) beginSampling();
                    return;
                }
                if (--warmLeft <= 0) beginSampling();
            }
        }
        private static void beginChunkWait(long now) {
            chunkWaitStartNs = now;
            chunkWaitDeadlineNs = now + chunkWaitTimeoutNs;
            chunkQuietSinceNs = 0L;
            chunkNextPollNs = now;
            chunkWaitPending = true;
        }
        private static boolean pollChunkWait(long now) {
            if (now - chunkNextPollNs < 0L) return false;
            chunkNextPollNs = now + CHUNK_POLL_NS;
            int st = checkChunksRendered();
            if (st < 0) {
                chunksSettled = false;
                chunkWaitMs = (now - chunkWaitStartNs) * 1e-6;
                System.out.println("[BenchProbe] chunks_settled=unavailable");
                System.out.flush();
                return true;
            }
            if (st == 1) {
                if (chunkQuietSinceNs == 0L) chunkQuietSinceNs = now;
                if (now - chunkQuietSinceNs >= CHUNK_QUIET_NS) {
                    chunksSettled = true;
                    chunkWaitMs = (now - chunkWaitStartNs) * 1e-6;
                    System.out.println("[BenchProbe] chunks_settled=true wait_ms=" + fmt(chunkWaitMs, 1));
                    System.out.flush();
                    return true;
                }
            } else {
                chunkQuietSinceNs = 0L;
            }
            if (now - chunkWaitDeadlineNs >= 0L) {
                chunksSettled = false;
                chunkWaitMs = (now - chunkWaitStartNs) * 1e-6;
                warn("waitChunks timed out after " + fmt(chunkWaitMs, 1) + " ms; proceeding with pending chunks", null);
                return true;
            }
            return false;
        }
        /** Returns 1 if all sections finished compiling, 0 if still busy, -1 if hook unavailable. */
        private static int checkChunksRendered() {
            String name = mcName;
            if (name == null || mInst == null) return -1;
            try {
                Object mc = mInst.invoke(null);
                if (mc == null) return 0;
                boolean obf21 = "fgo".equals(name);
                if (!chunkHookProbed) {
                    chunkHookProbed = true;
                    if (obf21) fLevelRenderer = findFTypeName(mc.getClass(), "gex", "f");
                    else if ("net.minecraft.class_310".equals(name)) fLevelRenderer = findIntermediaryField(mc.getClass(), "net.minecraft.class_761", "field_1769");
                    else fLevelRenderer = findF(mc.getClass(), "levelRenderer");
                    makeAccessible(fLevelRenderer);
                }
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
            queryViewport();
            startGlW = glW;
            startGlH = glH;
            sampleMem();
            System.out.println("[BenchProbe] sampling_start");
            System.out.flush();
            prevNs = System.nanoTime();
            sampleDeadlineNs = sampleDurationNs > 0L ? (prevNs + sampleDurationNs) : 0L;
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
        private static void applyTrialOverrides() {
            String name = mcName;
            if ((reqCamera == null && reqTime < 0L && reqRd <= 0) || overridesApplied || name == null) return;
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
            if (reqCamera != null) {
                try {
                    cameraApplied = applyCamera(mc, obf21, obf17, fabricInt);
                    if (!cameraApplied) warnOnce(16384, "camera requested but player move hook unavailable on " + name, null);
                } catch (Throwable t) {
                    warnOnce(16384, "apply camera failed", t);
                }
            }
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
        private static boolean applyCamera(Object mc, boolean obf21, boolean obf17, boolean fabricInt) throws Exception {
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
            float yaw = (float) reqCamera[3], pitch = (float) reqCamera[4];
            mMove.invoke(player, Double.valueOf(reqCamera[0]), Double.valueOf(reqCamera[1]), Double.valueOf(reqCamera[2]),
                Float.valueOf(yaw), Float.valueOf(pitch));
            if (!obf21 && !obf17 && !fabricInt) {
                for (String mn : new String[] { "setYHeadRot", "setRotationYawHead", "func_70034_d" }) {
                    Method mHead = optVoidMethod(pc, mn, float.class);
                    if (mHead != null) { mHead.invoke(player, Float.valueOf(yaw)); break; }
                }
            }
            return true;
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
            ClassLoader[] cls = new ClassLoader[] { swapCl, mcCl, Thread.currentThread().getContextClassLoader() };
            for (ClassLoader cl : cls) {
                if (cl == null) continue;
                try {
                    Class<?> rs = Class.forName("com.mojang.blaze3d.systems.RenderSystem", false, cl);
                    Method mTry = optMethod(rs, "tryGetDevice");
                    if (mTry == null) continue;
                    Object dev = mTry.invoke(null);
                    if (dev == null) return false;
                    Method mInfo = optMethod(dev.getClass(), "getDeviceInfo");
                    if (mInfo == null) return false;
                    Object info = mInfo.invoke(dev);
                    if (info == null) return false;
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
                    return false;
                } catch (ClassNotFoundException ignored) {
                    continue;
                } catch (Throwable t) {
                    warnOnce(1048576, "Renderpearl DeviceInfo query failed", t);
                    return false;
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
            if (Files.isRegularFile(proc)) try (BufferedReader r = Files.newBufferedReader(proc, StandardCharsets.UTF_8)) {
                for (String ln; (ln = r.readLine()) != null; ) {
                    if (ln.startsWith("VmRSS:")) rssSteady = Long.parseLong(ln.replaceAll("[^0-9]", "")) * 1024L;
                    else if (ln.startsWith("VmHWM:")) rssPeak = Math.max(rssPeak, Long.parseLong(ln.replaceAll("[^0-9]", "")) * 1024L);
                }
                if (rssSteady > rssPeak) rssPeak = rssSteady;
            } catch (Throwable t) { warnOnce(32, "proc status read failed", t); }
            try {
                Object os = Class.forName("java.lang.management.ManagementFactory").getMethod("getOperatingSystemMXBean").invoke(null);
                Class<?> mx = Class.forName("com.sun.management.OperatingSystemMXBean");
                if (mx.isInstance(os)) { long n = ((Number) mx.getMethod("getCommittedVirtualMemorySize").invoke(os)).longValue(); if (n >= 0L) commitVm = n; }
            } catch (Throwable t) { warnOnce(64, "committed VM query failed", t); }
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
                try { ((AutoCloseable) o).close(); } catch (Throwable ignored) {}
            }
        }
        private static void captureRenderpearlVerifyPng(Path target) {
            Object view = lastBlitView;
            if (view == null) { warn("verifyPng skipped: no Renderpearl blitFromTexture view captured", null); return; }
            ClassLoader cl = swapCl != null ? swapCl : (mcCl != null ? mcCl : Thread.currentThread().getContextClassLoader());
            Object buf = null, fence = null, mv = null;
            try {
                Class<?> rs = Class.forName("com.mojang.blaze3d.systems.RenderSystem", false, cl);
                Class<?> cDev = Class.forName("com.mojang.renderpearl.api.device.GpuDevice", false, cl);
                Class<?> cEnc = Class.forName("com.mojang.renderpearl.api.commands.CommandEncoder", false, cl);
                Class<?> cFence = Class.forName("com.mojang.renderpearl.api.commands.GpuFence", false, cl);
                Class<?> cView = Class.forName("com.mojang.renderpearl.api.textures.GpuTextureView", false, cl);
                Class<?> cTex = Class.forName("com.mojang.renderpearl.api.textures.GpuTexture", false, cl);
                Class<?> cBuf = Class.forName("com.mojang.renderpearl.api.buffers.GpuBuffer", false, cl);
                Class<?> cMv = Class.forName("com.mojang.renderpearl.api.buffers.GpuBufferSlice$MappedView", false, cl);
                Object dev = rs.getMethod("tryGetDevice").invoke(null);
                if (dev == null) { warn("verifyPng skipped: RenderSystem.tryGetDevice() is null", null); return; }
                Object tex = cView.getMethod("texture").invoke(view);
                if (tex == null) { warn("verifyPng skipped: blit view texture is null", null); return; }
                int w = ((Number) cTex.getMethod("getWidth", int.class).invoke(tex, Integer.valueOf(0))).intValue();
                int h = ((Number) cTex.getMethod("getHeight", int.class).invoke(tex, Integer.valueOf(0))).intValue();
                if (w <= 0 || h <= 0 || w > 32768 || h > 32768 || (long) w * (long) h > 64_000_000L) {
                    warn("verifyPng skipped: invalid Renderpearl texture size " + w + "x" + h, null);
                    return;
                }
                // Renderpearl main color targets are stored bottom-up on both OpenGL and Vulkan/Metal.
                boolean topDown = false;
                long totalBytes = (long) w * (long) h * 4L;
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
                int rowBytes = w * 4;
                byte[] bottomUp = new byte[(int) totalBytes];
                int base = src.position();
                for (int y = 0; y < h; y++) {
                    int dstY = topDown ? (h - 1 - y) : y;
                    ((Buffer) src).position(base + y * rowBytes);
                    src.get(bottomUp, dstY * rowBytes, rowBytes);
                }
                for (int i = 3; i < bottomUp.length; i += 4) bottomUp[i] = (byte) 0xFF;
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
            if (kind == 4) { captureRenderpearlVerifyPng(target); return; }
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
            if (finished) return;
            finished = true;
            queryViewport();
            int endGlW = glW, endGlH = glH;
            boolean startOk = startGlW > 0 && startGlH > 0;
            boolean endOk = endGlW > 0 && endGlH > 0;
            boolean resized = startOk && endOk && (startGlW != endGlW || startGlH != endGlH);
            boolean sizeOk = startOk && endOk && !resized;
            if (!sizeOk) { glW = 0; glH = 0; }
            state = sizeOk ? 5 : -1;
            if (glInfoState != 2) captureGlInfo(true);
            sampleMem();
            String rejectReason = null;
            if (resized) {
                rejectReason = "framebuffer resized during sampling (" + startGlW + "x" + startGlH + " -> " + endGlW + "x" + endGlH + ")";
            } else if (!startOk && !endOk) {
                rejectReason = "framebuffer size unknown" + (reqW > 0 && reqH > 0 ? " (requested " + reqW + "x" + reqH + ")" : "");
            } else if (!startOk) {
                rejectReason = "framebuffer size unknown at start of sampling (end " + endGlW + "x" + endGlH + ")";
            } else if (!endOk) {
                rejectReason = "framebuffer size unknown at end of sampling (start " + startGlW + "x" + startGlH + ")";
            }
            if (verifyPngPath != null && !verifyPngPath.isEmpty()) {
                if (sizeOk) captureVerifyPng();
                else warn("verifyPng skipped: " + rejectReason, null);
            }
            int ec = sizeOk ? 0 : 1;
            if (!sizeOk) {
                warn("trial rejected: " + rejectReason, null);
            }
            if (outPath != null && !outPath.isEmpty()) try {
                long minNs = Long.MAX_VALUE;
                for (int i = 0; i < count; i++) {
                    if (samples[i] < minNs) minNs = samples[i];
                }
                String minMsJson = count > 0 ? fmt(minNs * 1e-6, 4) : "null";
                StringBuilder sb = new StringBuilder(count * 10 + 544)
                    .append("{\"gl_width\":").append(sizeOk ? Integer.toString(glW) : "null")
                    .append(",\"gl_height\":").append(sizeOk ? Integer.toString(glH) : "null")
                    .append(",\"gl_vendor\":").append(jsonEscape(glVendor)).append(",\"gl_renderer\":").append(jsonEscape(glRenderer))
                    .append(",\"gl_version\":").append(jsonEscape(glVersion))
                    .append(",\"cold_startup_ms\":").append(fmt(coldMs, 2)).append(",\"world_join_ms\":").append(fmt(joinMs, 2))
                    .append(",\"draw_calls_per_frame\":null,\"rss_mb_steady\":").append(mb(rssSteady)).append(",\"rss_mb_peak\":").append(mb(rssPeak))
                    .append(",\"heap_used_mb\":").append(mb(heapUsed)).append(",\"heap_total_mb\":").append(mb(heapTotal)).append(",\"committed_vm_mb\":").append(mb(commitVm))
                    .append(",\"settle_ms\":").append(settleMsCfg).append(",\"duration_ms\":").append(durationMsCfg)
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
                    .append(",\"camera_applied\":").append(cameraApplied)
                    .append(",\"time_applied\":").append(timeApplied)
                    .append(",\"render_distance_applied\":").append(rdApplied)
                    .append(",\"frame_ns\":[");
                for (int i = 0; i < count; i++) { if (i > 0) sb.append(','); sb.append(samples[i]); }
                Path out = Paths.get(outPath).toAbsolutePath(), tmp = out.resolveSibling(out.getFileName().toString() + ".tmp");
                if (out.getParent() != null) Files.createDirectories(out.getParent());
                Files.write(tmp, sb.append("]}\n").toString().getBytes(StandardCharsets.UTF_8));
                moveReplace(tmp, out);
            } catch (Throwable t) { warn("write failed", t); ec = 1; }
            System.out.println("[BenchProbe] done frames=" + count + " res=" + (sizeOk ? (glW + "x" + glH) : (resized ? "resized" : "unknown"))); System.out.flush(); System.err.flush();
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
        private static void warnOnce(int bit, String msg, Throwable t) { if ((warnMask & bit) == 0) { warnMask |= bit; warn(msg, t); } }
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
        private static String fmt(double v, int d) { return String.format(Locale.ROOT, "%." + d + "f", Double.valueOf(Double.isFinite(v) ? v : 0.0)); }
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
