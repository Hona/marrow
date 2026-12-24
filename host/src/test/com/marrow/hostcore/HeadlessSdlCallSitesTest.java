package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Reads every call that the real {@code 26.4.1} client jar makes into SDL from its bytecode, and fails on one that the
 * headless transform leaves unchanged and that is not listed as harmless with a reason. Dialogs and launches by other
 * ways (TinyFileDialogs, AWT, Swing, processes) are looked for as well.
 *
 * <p>The jars come from {@code MARROW_MC264_JAR} or {@code host/build/mc-cache/26.4.1}, and LWJGL also from
 * {@code MARROW_MC264_CP}. No native SDL library is on a class path, so no call here can reach the desktop.
 */
public final class HeadlessSdlCallSitesTest {
    private static final String MESSAGE_BOX = "org/lwjgl/sdl/SDLMessageBox";
    private static int checks;

    private HeadlessSdlCallSitesTest() {}

    /**
     * SDL functions that the game calls and the transform leaves alone, each with why that can't show, raise or focus a
     * window, make it fill the screen, grab or move the mouse, reach the clipboard or open anything.
     */
    private static final Map<String, String> HARMLESS = harmless();

    private static Map<String, String> harmless() {
        Map<String, String> all = new HashMap<>();
        reason(all, "loads or starts SDL", "SDL.getLibrary", "SDLInit.SDL_Init", "SDLInit.SDL_Quit",
            "SDLInit.SDL_SetAppMetadataProperty", "SDLHints.SDL_SetHint");
        reason(all, "reads errors, events, names, time or memory", "SDLError.SDL_GetError",
            "SDLEvents.SDL_PollEvent", "SDLEvents.SDL_PumpEvents", "SDLEvents.SDL_FlushEvents",
            "SDLEvents.SDL_GetWindowFromEvent", "SDLPlatform.SDL_GetPlatform", "SDLTimer.SDL_GetTicksNS",
            "SDLProperties.SDL_GetPointerProperty", "SDLStdinc.SDL_free", "SDLPixels.SDL_GetPixelFormatDetails");
        reason(all, "log settings", "SDLLog.SDL_SetLogOutputFunction", "SDLLog.SDL_SetLogPriorities");
        reason(all, "reads the keyboard or the mouse, moves nothing", "SDLKeyboard.SDL_GetKeyboardState",
            "SDLKeyboard.SDL_GetKeyFromScancode", "SDLKeyboard.SDL_GetKeyName", "SDLKeyboard.SDL_GetModState",
            "SDLMouse.SDL_GetMouseState", "SDLMouse.SDL_GetGlobalMouseState");
        reason(all, "makes a cursor without setting it", "SDLMouse.SDL_CreateSystemCursor",
            "SDLMouse.SDL_GetDefaultCursor");
        reason(all, "input method of the own window, which is hidden and never has the keyboard focus; the game turns"
            + " the screen keyboard off by hint", "SDLKeyboard.SDL_StartTextInput", "SDLKeyboard.SDL_StopTextInput",
            "SDLKeyboard.SDL_ClearComposition", "SDLKeyboard.SDL_SetTextInputArea");
        reason(all, "pixels in memory", "SDLSurface.SDL_CreateSurfaceFrom",
            "SDLSurface.SDL_AddSurfaceAlternateImage", "SDLSurface.SDL_DestroySurface");
        reason(all, "reads about displays and windows", "SDLVideo.SDL_GetDisplays", "SDLVideo.SDL_GetDisplayName",
            "SDLVideo.SDL_GetDisplayBounds", "SDLVideo.SDL_GetPrimaryDisplay", "SDLVideo.SDL_GetDisplayForWindow",
            "SDLVideo.SDL_GetCurrentDisplayMode", "SDLVideo.SDL_GetDesktopDisplayMode",
            "SDLVideo.SDL_GetFullscreenDisplayModes", "SDLVideo.SDL_GetClosestFullscreenDisplayMode",
            "SDLVideo.SDL_GetCurrentVideoDriver", "SDLVideo.SDL_GetWindowFlags",
            "SDLVideo.SDL_GetWindowFullscreenMode", "SDLVideo.SDL_GetWindowPixelDensity",
            "SDLVideo.SDL_GetWindowPosition", "SDLVideo.SDL_GetWindowProperties",
            "SDLVideo.SDL_GetWindowSizeInPixels");
        reason(all, "looks, size or place of a window, which stays hidden", "SDLVideo.SDL_SetWindowTitle",
            "SDLVideo.SDL_SetWindowIcon", "SDLVideo.SDL_SetWindowBordered", "SDLVideo.SDL_SetWindowSize",
            "SDLVideo.SDL_SetWindowMinimumSize", "SDLVideo.SDL_SetWindowMaximumSize",
            "SDLVideo.SDL_SetWindowPosition", "SDLVideo.SDL_SyncWindow", "SDLVideo.SDL_DestroyWindow");
        reason(all, "OpenGL context and drawing", "SDLVideo.SDL_GL_LoadLibrary", "SDLVideo.SDL_GL_UnloadLibrary",
            "SDLVideo.SDL_GL_GetProcAddress", "SDLVideo.SDL_GL_SetAttribute", "SDLVideo.SDL_GL_GetAttribute",
            "SDLVideo.SDL_GL_CreateContext", "SDLVideo.SDL_GL_DestroyContext", "SDLVideo.SDL_GL_MakeCurrent",
            "SDLVideo.SDL_GL_SetSwapInterval", "SDLVideo.SDL_GL_SwapWindow");
        reason(all, "Vulkan loader and surface", "SDLVulkan.SDL_Vulkan_LoadLibrary",
            "SDLVulkan.SDL_Vulkan_UnloadLibrary", "SDLVulkan.SDL_Vulkan_CreateSurface",
            "SDLVulkan.SDL_Vulkan_GetInstanceExtensions", "SDLVulkan.SDL_Vulkan_GetPresentationSupport",
            "SDLVulkan.SDL_Vulkan_GetVkGetInstanceProcAddr");
        return Map.copyOf(all);
    }

    private static void reason(Map<String, String> all, String why, String... functions) {
        for (String function : functions) {
            all.put(function, why);
        }
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError("FAIL: " + message);
        }
    }

    private static Path lwjgl(String env, String namePattern, String cachedName) {
        String explicit = System.getenv(env);
        if (explicit != null && Files.isRegularFile(Path.of(explicit))) {
            return Path.of(explicit);
        }
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp != null) {
            for (String entry : cp.split(File.pathSeparator)) {
                Path path = Path.of(entry);
                if (path.getFileName() != null && path.getFileName().toString().matches(namePattern)
                        && Files.isRegularFile(path)) {
                    return path;
                }
            }
        }
        Path cached = Path.of("host", "build", "mc-cache", "26.4.1", "libs", cachedName);
        return Files.isRegularFile(cached) ? cached : null;
    }

    private static byte[] read(JarFile jar, JarEntry entry) throws IOException {
        try (InputStream in = jar.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    /** One method that the client calls, and one place that does. */
    private record Call(String owner, String name, String desc) implements Comparable<Call> {
        String shortName() {
            return owner.substring(owner.lastIndexOf('/') + 1) + "." + name;
        }

        @Override
        public int compareTo(Call other) {
            return (owner + name + desc).compareTo(other.owner + other.name + other.desc);
        }
    }

    /** Every method the classes of {@code client} name, in calls and in method references, with a caller. */
    private static Map<Call, String> callsOf(Path client) throws IOException {
        Map<Call, String> calls = new TreeMap<>();
        try (JarFile jar = new JarFile(client.toFile())) {
            for (JarEntry entry : java.util.Collections.list(jar.entries())) {
                if (!entry.getName().endsWith(".class")) {
                    continue;
                }
                for (MethodModel method : ClassFile.of().parse(read(jar, entry)).methods()) {
                    if (method.code().isEmpty()) {
                        continue;
                    }
                    for (CodeElement element : method.code().get()) {
                        if (element instanceof InvokeInstruction call) {
                            calls.putIfAbsent(new Call(call.owner().asInternalName(), call.name().stringValue(),
                                call.type().stringValue()), entry.getName());
                        } else if (element instanceof InvokeDynamicInstruction dynamic) {
                            for (var argument : dynamic.bootstrapArgs()) {
                                if (argument instanceof DirectMethodHandleDesc handle) {
                                    String owner = handle.owner().descriptorString();
                                    calls.putIfAbsent(new Call(owner.substring(1, owner.length() - 1),
                                        handle.methodName(), handle.lookupDescriptor()), entry.getName());
                                }
                            }
                        }
                    }
                }
            }
        }
        return calls;
    }

    /** The instructions of each method, to see which ones the transform changed. */
    private static Map<String, String> bodies(byte[] classBytes) {
        Map<String, String> bodies = new HashMap<>();
        for (MethodModel method : ClassFile.of().parse(classBytes).methods()) {
            StringBuilder body = new StringBuilder();
            method.code().ifPresent(code -> {
                for (CodeElement element : code) {
                    if (element instanceof Instruction instruction) {
                        body.append(instruction.opcode()).append(' ');
                    }
                }
            });
            bodies.put(method.methodName().stringValue() + method.methodType().stringValue(), body.toString());
        }
        return bodies;
    }

    private static List<String> verifyErrors(byte[] classBytes, ClassHierarchyResolver resolver) {
        return ClassFileHooker.verify(classBytes, resolver).stream()
            .map(error -> String.valueOf(error.getMessage()).replaceAll(" @\\d+", " @*"))
            .toList();
    }

    private static void testSdlCalls(Map<Call, String> calls, Path sdl, Path core) throws Exception {
        var transformer = new HostCoreAgent.CoreClassTransformer(true, false, new HostDiagRing(64, 0L));
        Set<String> unknown = new TreeSet<>();
        Set<String> suppressed = new TreeSet<>();
        URL[] urls = { sdl.toUri().toURL(), core.toUri().toURL() };
        try (URLClassLoader loader = new URLClassLoader(urls); JarFile bindings = new JarFile(sdl.toFile())) {
            ClassHierarchyResolver resolver = ClassFileHooker.resolverFor(loader);
            Map<String, Map<String, String>> before = new HashMap<>();
            Map<String, Map<String, String>> after = new HashMap<>();
            for (Map.Entry<Call, String> site : calls.entrySet()) {
                Call call = site.getKey();
                // Classes named SDL_* are structs.
                if (!call.owner().startsWith("org/lwjgl/sdl/") || call.owner().startsWith("org/lwjgl/sdl/SDL_")) {
                    continue;
                }
                if (!before.containsKey(call.owner())) {
                    byte[] raw = read(bindings, bindings.getJarEntry(call.owner() + ".class"));
                    byte[] patched = transformer.transform(loader, call.owner(), null, null, raw);
                    before.put(call.owner(), bodies(raw));
                    after.put(call.owner(), bodies(patched == null ? raw : patched));
                    if (patched != null) {
                        List<String> added = new ArrayList<>(verifyErrors(patched, resolver));
                        added.removeAll(verifyErrors(raw, resolver));
                        check(added.isEmpty(), "ClassFile.verify " + call.owner() + ": " + added);
                    }
                }
                Map<String, String> was = before.get(call.owner());
                Map<String, String> is = after.get(call.owner());
                check(was.containsKey(call.name() + call.desc()), "the bindings have " + call);
                if (was.get(call.name() + call.desc()).equals(is.get(call.name() + call.desc()))) {
                    if (!HARMLESS.containsKey(call.shortName())) {
                        unknown.add(call.shortName() + call.desc() + " in " + site.getValue());
                    }
                    continue;
                }
                suppressed.add(call.shortName());
                // A suppressed function stays suppressed in every overload and in its raw pointer form.
                for (String method : was.keySet()) {
                    String name = method.substring(0, method.indexOf('('));
                    if ((name.equals(call.name()) || name.equals("n" + call.name()))
                            && was.get(method).equals(is.get(method))) {
                        unknown.add("unpatched form " + call.owner() + "." + method);
                    }
                }
            }
        }
        check(unknown.isEmpty(), "SDL calls of the client that are neither suppressed nor listed as harmless: "
            + unknown);
        check(!suppressed.isEmpty(), "the client calls SDL");
        System.out.println("[HeadlessSdlCallSitesTest] suppressed SDL functions the client calls: " + suppressed);
    }

    /** No other way onto the desktop: TinyFileDialogs, AWT and Swing windows, and launched programs. */
    private static void testOtherWays(Map<Call, String> calls) {
        List<String> found = new ArrayList<>();
        for (Map.Entry<Call, String> site : calls.entrySet()) {
            Call call = site.getKey();
            boolean opens = call.owner().startsWith("org/lwjgl/util/tinyfd/")
                || call.owner().matches("java/awt/(Desktop|Robot|Window|Frame|Dialog|FileDialog|Toolkit)")
                || call.owner().startsWith("java/awt/datatransfer/")
                || call.owner().matches("javax/swing/J(Frame|Dialog|Window|OptionPane|FileChooser)")
                || call.owner().equals("java/lang/ProcessBuilder") && call.name().equals("start")
                || call.owner().equals("java/lang/Runtime") && call.name().equals("exec");
            // The window of the dedicated server, which a client never opens.
            if (opens && !site.getValue().startsWith("net/minecraft/server/gui/")) {
                found.add(call.shortName() + " in " + site.getValue());
            }
        }
        check(found.isEmpty(), "dialogs, windows or launches outside SDL: " + found);
    }

    /** Runs the patched boxes, only after checking that nothing in them calls SDL any more. */
    private static void testMessageBoxes(Path sdl, Path core) throws Exception {
        byte[] raw;
        try (JarFile bindings = new JarFile(sdl.toFile())) {
            raw = read(bindings, bindings.getJarEntry(MESSAGE_BOX + ".class"));
        }
        var transformer = new HostCoreAgent.CoreClassTransformer(true, false, new HostDiagRing(64, 0L));
        byte[] patched = transformer.transform(null, MESSAGE_BOX, null, null, raw);
        check(patched != null, "a headless run patches " + MESSAGE_BOX);
        int forms = 0;
        for (MethodModel method : ClassFile.of().parse(patched).methods()) {
            String name = method.methodName().stringValue();
            if (!name.endsWith("MessageBox")) {
                continue;
            }
            forms++;
            for (CodeElement element : method.code().orElseThrow()) {
                if (element instanceof InvokeInstruction call) {
                    String owner = call.owner().asInternalName();
                    check(owner.equals("com/marrow/bridge/MarrowBridge")
                        || owner.equals("org/lwjgl/sdl/SDL_MessageBoxData"), name + " still calls " + owner);
                }
            }
        }
        check(forms >= 5, "every form of both boxes: " + forms);
        URL[] urls = { sdl.toUri().toURL(), core.toUri().toURL() };
        try (URLClassLoader loader = new URLClassLoader(urls) {
            @Override
            protected Class<?> findClass(String type) throws ClassNotFoundException {
                return type.replace('.', '/').equals(MESSAGE_BOX)
                    ? defineClass(type, patched, 0, patched.length) : super.findClass(type);
            }
        }) {
            Class<?> box = loader.loadClass(MESSAGE_BOX.replace('/', '.'));
            Method text = box.getMethod(
                "SDL_ShowSimpleMessageBox", int.class, CharSequence.class, CharSequence.class, long.class);
            Method utf8 = box.getMethod(
                "SDL_ShowSimpleMessageBox", int.class, ByteBuffer.class, ByteBuffer.class, long.class);
            ByteArrayOutputStream log = new ByteArrayOutputStream();
            PrintStream stderr = System.err;
            System.setErr(new PrintStream(log, true, StandardCharsets.UTF_8));
            Object first;
            Object second;
            try {
                first = text.invoke(null, 16, "Minecraft", "no window", 0L);
                second = utf8.invoke(null, 16, terminated("Minecraft"), terminated("no buffers"), 0L);
            } finally {
                System.setErr(stderr);
            }
            String said = log.toString(StandardCharsets.UTF_8);
            check(Boolean.FALSE.equals(first) && Boolean.FALSE.equals(second), "the boxes report not shown");
            check(said.contains("Minecraft: no window") && said.contains("Minecraft: no buffers"),
                "their text is on stderr: " + said);
        }
    }

    private static ByteBuffer terminated(String text) {
        byte[] bytes = (text + "\0").getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocateDirect(bytes.length).put(bytes).flip();
    }

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors();
        Path sdl = lwjgl("MARROW_LWJGL_SDL_JAR", "lwjgl-sdl-(?!.*natives).*\\.jar", "lwjgl-sdl.jar");
        Path core = lwjgl("MARROW_LWJGL_JAR", "lwjgl-[0-9](?!.*natives).*\\.jar", "lwjgl.jar");
        String env = System.getenv("MARROW_MC264_JAR");
        Path client = env != null ? Path.of(env) : Path.of("host", "build", "mc-cache", "26.4.1", "client.jar");
        if (sdl == null || core == null || !Files.isRegularFile(client)) {
            System.out.println("[HeadlessSdlCallSitesTest] SKIPPED, nothing checked: no 26.4.1 client jar and LWJGL "
                + "jars (MARROW_MC264_JAR, MARROW_MC264_CP)");
            return;
        }
        Map<Call, String> calls = callsOf(client);
        testSdlCalls(calls, sdl, core);
        testOtherWays(calls);
        testMessageBoxes(sdl, core);
        System.out.println("[HeadlessSdlCallSitesTest] PASS (" + checks + " checks)");
    }
}
