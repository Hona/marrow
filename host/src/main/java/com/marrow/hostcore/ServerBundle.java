package com.marrow.hostcore;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.jar.JarFile;

/**
 * Lets the agent share classes with a dedicated server started as {@code java -jar server.jar}.
 *
 * <p>That jar is a bundle: its main class unpacks the real server and its libraries, and runs them in a class loader
 * that does not have the agent's as a parent. The version adapter links against the game directly, so it would find
 * none of it. This unpacks the same files to the same place first, makes them visible to the agent's own loader, and
 * has the bundle's loader ask that one first, so there is one copy of every class.
 */
public final class ServerBundle {
    static final String BUNDLER = "net/minecraft/bundler/Main";
    private static final List<String> PARTS = List.of("versions", "libraries");

    private ServerBundle() {}

    /** Whether {@code loader} runs a bundled server jar. */
    static boolean isBundle(ClassLoader loader) {
        return loader.getResource(BUNDLER + ".class") != null && loader.getResource("META-INF/versions.list") != null;
    }

    /** Opens the bundle that the JVM was started with, and returns whether it was one. */
    static boolean open(Instrumentation inst) throws IOException {
        ClassLoader loader = ClassLoader.getSystemClassLoader();
        if (!isBundle(loader)) {
            return false;
        }
        for (Path jar : unpack(loader, Path.of(System.getProperty("bundlerRepoDir", "")))) {
            // The JVM keeps using the JarFile, so it stays open.
            inst.appendToSystemClassLoaderSearch(new JarFile(jar.toFile()));
        }
        inst.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(
                ClassLoader from, String name, Class<?> redefined, ProtectionDomain domain, byte[] bytes
            ) {
                return BUNDLER.equals(name) ? keepAgentLoader(bytes) : null;
            }
        });
        return true;
    }

    /** Unpacks every jar listed in the bundle under {@code repo}, as the bundle itself does, and returns them in order. */
    static List<Path> unpack(ClassLoader bundle, Path repo) throws IOException {
        List<Path> jars = new ArrayList<>();
        for (String part : PARTS) {
            Path dir = repo.resolve(part).toAbsolutePath().normalize();
            for (String line : new String(read(bundle, "META-INF/" + part + ".list"), StandardCharsets.UTF_8).split("\n")) {
                String[] fields = line.strip().split("\t");
                if (fields.length != 3) {
                    continue;
                }
                Path jar = dir.resolve(fields[2]).normalize();
                if (!jar.startsWith(dir)) {
                    throw new IOException("Server bundle names a file outside its directory: " + fields[2]);
                }
                if (!Files.isRegularFile(jar) || !fields[0].equalsIgnoreCase(sha256(jar))) {
                    Files.createDirectories(jar.getParent());
                    Path partial = jar.resolveSibling(jar.getFileName() + ".part");
                    Files.write(partial, read(bundle, "META-INF/" + part + "/" + fields[2]));
                    if (!fields[0].equalsIgnoreCase(sha256(partial))) {
                        Files.delete(partial);
                        throw new IOException("Server bundle is damaged: wrong hash for " + fields[2]);
                    }
                    Files.move(partial, jar, StandardCopyOption.REPLACE_EXISTING);
                }
                jars.add(jar);
            }
        }
        return jars;
    }

    /** Makes the bundle pass its own class loader as the parent of the server's, instead of that loader's parent. */
    static byte[] keepAgentLoader(byte[] bundler) {
        ClassFile classFile = ClassFile.of(ClassFile.ConstantPoolSharingOption.NEW_POOL);
        ClassModel type = classFile.parse(bundler);
        int[] dropped = {0};
        byte[] patched = classFile.transformClass(type, ClassTransform.transformingMethodBodies(
            CodeTransform.ofStateful(() -> (code, element) -> {
                if (element instanceof InvokeInstruction call
                    && "java/lang/ClassLoader".equals(call.owner().asInternalName())
                    && "getParent".equals(call.name().stringValue())) {
                    // Leaves the loader itself on the stack.
                    dropped[0]++;
                } else {
                    code.with(element);
                }
            })));
        if (dropped[0] != 1) {
            throw new IllegalStateException("Unknown server bundle: expected one getParent call, found " + dropped[0]);
        }
        return patched;
    }

    private static byte[] read(ClassLoader bundle, String name) throws IOException {
        try (InputStream in = bundle.getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException("Server bundle has no " + name);
            }
            return in.readAllBytes();
        }
    }

    private static String sha256(Path file) throws IOException {
        try (DigestInputStream in = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(in.getMessageDigest().digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
