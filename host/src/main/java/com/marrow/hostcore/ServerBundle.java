package com.marrow.hostcore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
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
    static final String BUNDLER_BINARY = "net.minecraft.bundler.Main";
    private static final String GET_PARENT_DESC = "()Ljava/lang/ClassLoader;";
    private static final int SHA256_HEX_LEN = 64;
    private static final List<String> PARTS = List.of("versions", "libraries");

    private record BundleEntry(byte[] sha256, String rel, String[] segments) {}

    private ServerBundle() {}

    /** Whether {@code loader} runs a bundled server jar. */
    static boolean isBundle(ClassLoader loader) {
        return loader != null
            && loader.getResource(BUNDLER + ".class") != null
            && loader.getResource("META-INF/versions.list") != null;
    }

    /** Resolves {@code bundlerRepoDir} the same way as Mojang's bundler, rejecting malformed paths cleanly. */
    static Path resolveRepoDir(String raw) throws IOException {
        String effective = raw == null || raw.isBlank() ? "" : raw;
        try {
            return Path.of(effective).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new IOException("Invalid bundlerRepoDir: " + raw, e);
        }
    }

    /**
     * Opens the bundle that the JVM was started with. Returns the registered {@link ClassFileTransformer}, or
     * {@code null} when the system class loader is not a bundled server jar.
     */
    static ClassFileTransformer open(Instrumentation inst, HostDiagRing diag) throws IOException {
        ClassLoader loader = ClassLoader.getSystemClassLoader();
        if (!isBundle(loader)) {
            return null;
        }
        Path repo = resolveRepoDir(System.getProperty("bundlerRepoDir", ""));
        return open(inst, loader, repo, diag);
    }

    /** Package-private entry point for tests with an explicit bundle loader and repository directory. */
    static ClassFileTransformer open(
        Instrumentation inst, ClassLoader loader, Path repo, HostDiagRing diag
    ) throws IOException {
        Objects.requireNonNull(inst, "inst");
        Objects.requireNonNull(repo, "repo");
        if (!isBundle(loader)) {
            return null;
        }
        ClassHierarchyResolver resolver = ClassFileHooker.resolverFor(loader);
        // Validate eagerly before unpacking or appending jars: the JVM swallows exceptions thrown inside transform().
        keepAgentLoader(read(loader, BUNDLER + ".class"), resolver);

        Class<?> alreadyLoaded = findLoadedBundler(inst, loader);
        boolean canRetransform = inst.isRetransformClassesSupported();
        if (alreadyLoaded != null && (!canRetransform || !inst.isModifiableClass(alreadyLoaded))) {
            throw new IllegalStateException(
                "Server bundle main class is already loaded and cannot be retransformed: " + BUNDLER_BINARY);
        }

        List<Path> jars = unpack(loader, repo);
        for (Path jar : jars) {
            JarFile jarFile = new JarFile(jar.toFile());
            try {
                // Per Instrumentation.appendToSystemClassLoaderSearch, leave JarFile open for the JVM on success.
                inst.appendToSystemClassLoaderSearch(jarFile);
            } catch (RuntimeException | Error e) {
                try {
                    jarFile.close();
                } catch (IOException closeErr) {
                    e.addSuppressed(closeErr);
                }
                throw e;
            }
        }

        AtomicReference<Throwable> transformFailure = new AtomicReference<>();
        ClassFileTransformer transformer = new ClassFileTransformer() {
            @Override
            public byte[] transform(
                ClassLoader from, String name, Class<?> redefined, ProtectionDomain domain, byte[] bytes
            ) {
                if (from != loader || !BUNDLER.equals(name) || bytes == null) {
                    return null;
                }
                try {
                    return keepAgentLoader(bytes, resolver);
                } catch (Throwable t) {
                    transformFailure.compareAndSet(null, t);
                    String msg = "Failed to patch server bundle " + BUNDLER + ": " + t;
                    if (diag != null) {
                        diag.error("SERVER_BUNDLE_PATCH_FAIL", msg);
                    } else {
                        System.err.println("[Marrow] " + msg);
                    }
                    if (t instanceof VirtualMachineError vme) {
                        throw vme;
                    }
                    return null;
                }
            }
        };
        inst.addTransformer(transformer, canRetransform);
        if (alreadyLoaded != null) {
            try {
                inst.retransformClasses(alreadyLoaded);
            } catch (UnmodifiableClassException | RuntimeException | Error e) {
                inst.removeTransformer(transformer);
                throw new IllegalStateException("Failed to retransform already-loaded " + BUNDLER_BINARY, e);
            }
            Throwable failed = transformFailure.get();
            if (failed != null) {
                inst.removeTransformer(transformer);
                throw new IllegalStateException("Failed to patch already-loaded " + BUNDLER_BINARY, failed);
            }
        }
        return transformer;
    }

    private static Class<?> findLoadedBundler(Instrumentation inst, ClassLoader loader) {
        Class<?>[] loaded = inst.getAllLoadedClasses();
        if (loaded == null) {
            return null;
        }
        for (Class<?> cls : loaded) {
            if (cls != null && BUNDLER_BINARY.equals(cls.getName()) && cls.getClassLoader() == loader) {
                return cls;
            }
        }
        return null;
    }

    /** Unpacks every jar listed in the bundle under {@code repo}, as the bundle itself does, and returns them in order. */
    static List<Path> unpack(ClassLoader bundle, Path repo) throws IOException {
        Objects.requireNonNull(bundle, "bundle");
        Objects.requireNonNull(repo, "repo");
        Path repoAbs = repo.toAbsolutePath().normalize();

        // Parse and validate every manifest line before touching the filesystem.
        Map<String, List<BundleEntry>> parsed = new LinkedHashMap<>();
        for (String part : PARTS) {
            Path dir = repoAbs.resolve(part).normalize();
            String listName = "META-INF/" + part + ".list";
            String text = new String(read(bundle, listName), StandardCharsets.UTF_8);
            List<BundleEntry> entries = new ArrayList<>();
            for (String rawLine : text.split("\n", -1)) {
                String line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
                if (line.isBlank()) {
                    continue;
                }
                String[] fields = line.split("\t", -1);
                if (fields.length != 3 || fields[0].isBlank() || fields[1].isBlank() || fields[2].isEmpty()) {
                    throw new IOException("Server bundle has a malformed entry in " + listName);
                }
                String rel = fields[2];
                String[] segments = validateRelativePath(rel);
                byte[] expected = parseSha256(fields[0].strip(), rel);
                Path resolved;
                try {
                    resolved = dir.resolve(rel).normalize();
                } catch (InvalidPathException e) {
                    throw new IOException("Server bundle names a file outside its directory: " + rel, e);
                }
                if (!resolved.startsWith(dir) || resolved.equals(dir)) {
                    throw new IOException("Server bundle names a file outside its directory: " + rel);
                }
                entries.add(new BundleEntry(expected, rel, segments));
            }
            parsed.put(part, entries);
        }

        // Allow repo itself to be a symlinked directory (for example /var -> /private/var on macOS).
        if (!Files.isDirectory(repoAbs)) {
            Files.createDirectories(repoAbs);
        }
        Path realRepo = repoAbs.toRealPath();

        List<Path> jars = new ArrayList<>();
        for (Map.Entry<String, List<BundleEntry>> partEntries : parsed.entrySet()) {
            String part = partEntries.getKey();
            Path dir = repoAbs.resolve(part).normalize();
            Path realDir = ensureSafeDirectory(dir, realRepo, part);
            for (BundleEntry entry : partEntries.getValue()) {
                Path parent = dir;
                for (int i = 0; i < entry.segments().length - 1; i++) {
                    parent = parent.resolve(entry.segments()[i]);
                    ensureSafeDirectory(parent, realDir, entry.rel());
                }
                Path jar = parent.resolve(entry.segments()[entry.segments().length - 1]);
                boolean needsWrite = true;
                if (Files.exists(jar, LinkOption.NOFOLLOW_LINKS)) {
                    BasicFileAttributes attrs = Files.readAttributes(
                        jar, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (attrs.isSymbolicLink() || attrs.isOther()) {
                        throw new IOException("Server bundle target is a symbolic link: " + entry.rel());
                    }
                    if (!attrs.isRegularFile()) {
                        throw new IOException("Server bundle target is not a regular file: " + entry.rel());
                    }
                    if (!jar.toRealPath().startsWith(realDir)) {
                        throw new IOException("Server bundle names a file outside its directory: " + entry.rel());
                    }
                    needsWrite = !MessageDigest.isEqual(entry.sha256(), sha256(jar));
                }
                if (needsWrite) {
                    writeVerified(bundle, "META-INF/" + part + "/" + entry.rel(), entry.rel(), entry.sha256(), parent, jar);
                }
                jars.add(jar);
            }
        }
        return jars;
    }

    private static String[] validateRelativePath(String rel) throws IOException {
        if (rel.isEmpty() || rel.startsWith("/") || rel.endsWith("/")
            || rel.indexOf('\\') >= 0 || rel.indexOf(':') >= 0) {
            throw new IOException("Server bundle names a file outside its directory: " + rel);
        }
        for (int i = 0; i < rel.length(); i++) {
            char c = rel.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IOException("Server bundle names an invalid file path");
            }
        }
        String[] segments = rel.split("/", -1);
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)
                || seg.endsWith(".") || seg.endsWith(" ")) {
                throw new IOException("Server bundle names a file outside its directory: " + rel);
            }
        }
        return segments;
    }

    private static byte[] parseSha256(String hex, String rel) throws IOException {
        if (hex.length() != SHA256_HEX_LEN) {
            throw new IOException("Server bundle has an invalid SHA-256 hash for " + rel);
        }
        try {
            return HexFormat.of().parseHex(hex);
        } catch (IllegalArgumentException e) {
            throw new IOException("Server bundle has an invalid SHA-256 hash for " + rel, e);
        }
    }

    private static Path ensureSafeDirectory(Path dir, Path realRoot, String label) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            try {
                Files.createDirectory(dir);
            } catch (FileAlreadyExistsException ignored) {
                // Created concurrently; validate the existing entry below.
            }
        }
        BasicFileAttributes attrs = Files.readAttributes(dir, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.isSymbolicLink() || attrs.isOther()) {
            throw new IOException("Server bundle path contains a symbolic link: " + label);
        }
        if (!attrs.isDirectory()) {
            throw new IOException("Server bundle path is not a directory: " + label);
        }
        Path real = dir.toRealPath();
        if (!real.startsWith(realRoot) || real.equals(realRoot)) {
            throw new IOException("Server bundle names a file outside its directory: " + label);
        }
        return real;
    }

    private static void writeVerified(
        ClassLoader bundle, String resource, String rel, byte[] expectedHash, Path parent, Path jar
    ) throws IOException {
        Path partial = Files.createTempFile(parent, jar.getFileName().toString() + ".", ".part");
        try {
            MessageDigest digest = newSha256();
            try (InputStream raw = bundle.getResourceAsStream(resource)) {
                if (raw == null) {
                    throw new IOException("Server bundle has no " + resource);
                }
                try (DigestInputStream in = new DigestInputStream(raw, digest);
                     OutputStream out = Files.newOutputStream(partial)) {
                    in.transferTo(out);
                }
            }
            if (!MessageDigest.isEqual(expectedHash, digest.digest())) {
                throw new IOException("Server bundle is damaged: wrong hash for " + rel);
            }
            try {
                Files.move(partial, jar, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(partial, jar, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    /** Makes the bundle pass its own class loader as the parent of the server's, instead of that loader's parent. */
    static byte[] keepAgentLoader(byte[] bundler) {
        return keepAgentLoader(bundler, ClassFileHooker.resolverFor(null));
    }

    /** Same as {@link #keepAgentLoader(byte[])}, resolving class hierarchy entries without loading classes. */
    static byte[] keepAgentLoader(byte[] bundler, ClassHierarchyResolver resolver) {
        Objects.requireNonNull(bundler, "bundler");
        ClassHierarchyResolver eff = resolver != null ? resolver : ClassFileHooker.resolverFor(null);
        ClassFile classFile = ClassFile.of(
            ClassFile.ConstantPoolSharingOption.NEW_POOL,
            ClassFile.ClassHierarchyResolverOption.of(eff));
        ClassModel type;
        try {
            type = classFile.parse(bundler);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Unknown server bundle: malformed class file", e);
        }
        String internalName = type.thisClass().asInternalName();
        if (!BUNDLER.equals(internalName)) {
            throw new IllegalStateException("Unknown server bundle: expected " + BUNDLER + ", found " + internalName);
        }
        int[] dropped = {0};
        byte[] patched;
        try {
            patched = classFile.transformClass(type, ClassTransform.transformingMethodBodies(
                (code, element) -> {
                    if (element instanceof InvokeInstruction call
                        && call.opcode() == Opcode.INVOKEVIRTUAL
                        && "java/lang/ClassLoader".equals(call.owner().asInternalName())
                        && "getParent".equals(call.name().stringValue())
                        && GET_PARENT_DESC.equals(call.type().stringValue())) {
                        // Leaves the loader itself on the stack.
                        dropped[0]++;
                    } else {
                        code.with(element);
                    }
                }));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Unknown server bundle: failed to transform " + BUNDLER, e);
        }
        if (dropped[0] != 1) {
            throw new IllegalStateException(
                "Unknown server bundle: expected one ClassLoader.getParent() call, found " + dropped[0]);
        }
        List<VerifyError> errors = classFile.verify(patched);
        if (!errors.isEmpty()) {
            VerifyError first = errors.getFirst();
            throw new IllegalStateException(
                "Patched server bundle failed bytecode verification: " + first.getMessage(), first);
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

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] sha256(Path file) throws IOException {
        MessageDigest digest = newSha256();
        try (DigestInputStream in = new DigestInputStream(
            Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
            return digest.digest();
        }
    }
}
