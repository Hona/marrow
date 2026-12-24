package com.marrow.hostcore;

import java.io.File;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.constant.ClassDesc;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The {@code 26.4.1} adapter must load on a dedicated server, whose jar has no client classes. Naming one in a method
 * is fine as long as the method never runs there, but the JVM verifies a class as a whole, and it loads any class whose
 * place in the hierarchy it has to know, such as a {@code ClientLevel} passed as a {@code Level}.
 */
public final class DedicatedServerTest {
    private static final List<String> CLIENT_ONLY =
        List.of("net/minecraft/client/", "com/mojang/blaze3d/", "com/mojang/renderpearl/", "org/lwjgl/");

    private DedicatedServerTest() {}

    private static boolean clientOnly(String internalName) {
        return CLIENT_ONLY.stream().anyMatch(internalName::startsWith);
    }

    private static boolean hasClientSupertype(ClassModel type) {
        return type.superclass().map(ClassEntry::asInternalName).filter(DedicatedServerTest::clientOnly).isPresent()
            || type.interfaces().stream().map(ClassEntry::asInternalName).anyMatch(DedicatedServerTest::clientOnly);
    }

    /** Client classes that verifying {@code type} loads, each with the method that needs it. */
    private static Set<String> loadedByVerifier(ClassModel type, ClassHierarchyResolver game) {
        Set<String> found = new TreeSet<>();
        for (MethodModel method : type.methods()) {
            ClassHierarchyResolver recording = desc -> {
                String name = internalName(desc);
                if (clientOnly(name)) {
                    found.add(method.methodName().stringValue() + " needs " + name);
                }
                return game.getClassInfo(desc);
            };
            ClassFile verifier = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(recording));
            verifier.verify(verifier.transformClass(type, (builder, element) -> {
                if (!(element instanceof MethodModel other) || other == method) {
                    builder.with(element);
                }
            }));
        }
        return found;
    }

    /** Client classes that creating {@code type} uses. */
    private static Set<String> usedByInitializers(ClassModel type) {
        Set<String> found = new TreeSet<>();
        for (MethodModel method : type.methods()) {
            String name = method.methodName().stringValue();
            if (!name.startsWith("<") || method.code().isEmpty()) {
                continue;
            }
            for (CodeElement element : method.code().get()) {
                ClassEntry used = switch (element) {
                    case NewObjectInstruction i -> i.className();
                    case NewReferenceArrayInstruction i -> i.componentType();
                    case FieldInstruction i -> i.owner();
                    case InvokeInstruction i -> i.owner();
                    default -> null;
                };
                if (used != null && clientOnly(used.asInternalName())) {
                    found.add(name + " uses " + used.asInternalName());
                }
            }
        }
        return found;
    }

    private static String internalName(ClassDesc desc) {
        String descriptor = desc.descriptorString();
        return descriptor.startsWith("L") ? descriptor.substring(1, descriptor.length() - 1) : descriptor;
    }

    public static void main(String[] args) throws IOException {
        Path dir = Path.of("host", "build", "core-classes-agent", "com", "marrow", "mc264");
        String gameJars = System.getenv("MARROW_MC264_CP");
        if (!Files.isDirectory(dir) || gameJars == null || gameJars.isBlank()) {
            System.out.println("[DedicatedServerTest] SKIPPED: com.marrow.mc264 was not compiled");
            return;
        }
        List<URL> urls = new ArrayList<>();
        urls.add(Path.of("host", "build", "core-classes-agent").toUri().toURL());
        for (String jar : gameJars.split(File.pathSeparator)) {
            urls.add(Path.of(jar.trim()).toUri().toURL());
        }
        int checked = 0;
        List<String> failures = new ArrayList<>();
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
             DirectoryStream<Path> classes = Files.newDirectoryStream(dir, "*.class")) {
            ClassHierarchyResolver game = ClassHierarchyResolver.ofResourceParsing(loader).cached();
            for (Path file : classes) {
                ClassModel type = ClassFile.of().parse(Files.readAllBytes(file));
                // A dedicated server never creates the renderer or a class that extends a client one.
                if (file.getFileName().toString().startsWith("Renderpearl") || hasClientSupertype(type)) {
                    continue;
                }
                checked++;
                for (String need : loadedByVerifier(type, game)) {
                    failures.add(file.getFileName() + ": " + need);
                }
                for (String use : usedByInitializers(type)) {
                    failures.add(file.getFileName() + ": " + use);
                }
            }
        }
        if (checked == 0 || !failures.isEmpty()) {
            throw new AssertionError("a dedicated server cannot load the adapter:\n  " + String.join("\n  ", failures));
        }
        System.out.println("[DedicatedServerTest] PASS (" + checked + " classes)");
    }
}
