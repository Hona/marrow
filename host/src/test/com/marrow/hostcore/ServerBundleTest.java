package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

/** Unpacking a bundled server jar and joining its class loader to the agent's. */
public final class ServerBundleTest {
    private static int checks;

    private ServerBundleTest() {}

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    private static String sha256Hex(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static String entry(byte[] data, String path) throws Exception {
        return sha256Hex(data) + "\tid\t" + path;
    }

    private static byte[] tinyJar(String marker) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (JarOutputStream jos = new JarOutputStream(out)) {
            jos.putNextEntry(new JarEntry("marker.txt"));
            jos.write(marker.getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
        return out.toByteArray();
    }

    private static void put(Path root, String name, byte[] data) throws IOException {
        Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        Files.write(file, data);
    }

    private static URLClassLoader loader(Path root) throws IOException {
        return new URLClassLoader(new URL[] {root.toUri().toURL()}, null);
    }

    private static long countPartFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return 0L;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".part")).count();
        }
    }

    private static void testUnpack(Path tmp) throws Exception {
        check(!ServerBundle.isBundle(null), "null loader is not a bundle");
        Path bundle = tmp.resolve("bundle");
        Path repo = tmp.resolve("repo");
        byte[] server = "server".getBytes(StandardCharsets.UTF_8);
        byte[] lib = "library".getBytes(StandardCharsets.UTF_8);
        put(bundle, "META-INF/versions/1/server.jar", server);
        put(bundle, "META-INF/libraries/a/b/lib.jar", lib);
        put(bundle, "META-INF/versions.list", entry(server, "1/server.jar").getBytes(StandardCharsets.UTF_8));
        // Uppercase SHA-256 and CRLF line ending.
        put(bundle, "META-INF/libraries.list",
            (sha256Hex(lib).toUpperCase(Locale.ROOT) + "\tid\ta/b/lib.jar\r\n").getBytes(StandardCharsets.UTF_8));
        try (URLClassLoader from = loader(bundle)) {
            check(!ServerBundle.isBundle(from), "without the bundler's main class it is no bundle");
            put(bundle, ServerBundle.BUNDLER + ".class", new byte[0]);
        }
        try (URLClassLoader from = loader(bundle)) {
            check(ServerBundle.isBundle(from), "recognized");
            Path jar = repo.resolve("versions/1/server.jar").toAbsolutePath().normalize();
            Path libJar = repo.resolve("libraries/a/b/lib.jar").toAbsolutePath().normalize();
            check(ServerBundle.unpack(from, repo).equals(List.of(jar, libJar)), "server first, then libraries");
            check(Files.readString(jar).equals("server") && Files.readString(libJar).equals("library"), "contents");
            check(countPartFiles(repo) == 0L, "no leftover .part files after unpack");

            var written = Files.getLastModifiedTime(libJar);
            Files.writeString(jar, "broken");
            ServerBundle.unpack(from, repo);
            check(Files.readString(jar).equals("server"), "a file with the wrong hash is replaced");
            check(Files.getLastModifiedTime(libJar).equals(written), "a good file is kept");

            put(bundle, "META-INF/versions.list", entry(lib, "1/server.jar").getBytes(StandardCharsets.UTF_8));
            Files.delete(jar);
            checkFails(from, repo, "wrong hash");
            check(!Files.exists(jar), "nothing is left of a damaged entry");
            check(countPartFiles(repo) == 0L, "no leftover .part file after wrong hash");

            // Missing resource leaves no target or .part file.
            put(bundle, "META-INF/versions.list", entry(server, "1/missing.jar").getBytes(StandardCharsets.UTF_8));
            checkFails(from, repo, "has no META-INF/versions/1/missing.jar");
            check(!Files.exists(repo.resolve("versions/1/missing.jar")), "missing entry creates no target");
            check(countPartFiles(repo) == 0L, "no leftover .part file after missing entry");

            // Traversal, absolute, backslash, Windows drive/ADS, and trailing dot/space paths.
            String[] escaping = {
                "../../escape.jar",
                "a/../b.jar",
                ".",
                "..",
                "a/./b.jar",
                "a//b.jar",
                "/abs/escape.jar",
                "1/server.jar/",
                "..\\..\\escape.jar",
                "1\\server.jar",
                "C:/escape.jar",
                "C:escape.jar",
                "1/server.jar:ads",
                "1/server.jar.",
                "1/server.jar "
            };
            Path untouchedRepo = tmp.resolve("untouched-repo");
            for (String bad : escaping) {
                put(bundle, "META-INF/versions.list", entry(server, bad).getBytes(StandardCharsets.UTF_8));
                checkFails(from, untouchedRepo, "outside its directory");
            }
            put(bundle, "META-INF/versions.list", entry(server, "1/bad\0.jar").getBytes(StandardCharsets.UTF_8));
            checkFails(from, untouchedRepo, "invalid file path");
            check(!Files.exists(untouchedRepo), "invalid manifest entries do not create repo directories");

            // Malformed list lines and invalid SHA-256 digests.
            for (String malformed : new String[] {
                "only-one-field",
                sha256Hex(server) + "\tid",
                sha256Hex(server) + "\tid\t1/server.jar\textra",
                sha256Hex(server) + "\t\t1/server.jar",
                sha256Hex(server) + "\tid\t"
            }) {
                put(bundle, "META-INF/versions.list", malformed.getBytes(StandardCharsets.UTF_8));
                checkFails(from, untouchedRepo, "malformed entry");
            }
            for (String badHash : new String[] {"abcd", "z".repeat(64)}) {
                put(bundle, "META-INF/versions.list",
                    (badHash + "\tid\t1/server.jar").getBytes(StandardCharsets.UTF_8));
                checkFails(from, untouchedRepo, "invalid SHA-256");
            }

            // Target exists as a directory.
            put(bundle, "META-INF/versions.list", entry(server, "1/server.jar").getBytes(StandardCharsets.UTF_8));
            Files.createDirectories(jar);
            checkFails(from, repo, "not a regular file");
            Files.delete(jar);

            // Symlink rejection for target file and parent directory (when permitted by the OS).
            Path outside = tmp.resolve("outside");
            Files.createDirectories(outside);
            Path outsideFile = outside.resolve("secret.jar");
            Files.write(outsideFile, server);
            boolean symlinkCreated = false;
            try {
                Files.createSymbolicLink(jar, outsideFile);
                symlinkCreated = true;
            } catch (FileSystemException | UnsupportedOperationException | SecurityException ignored) {
                // Unprivileged Windows without Developer Mode cannot create symlinks.
            }
            if (symlinkCreated) {
                checkFails(from, repo, "symbolic link");
                Files.delete(jar);
                Path symRepo = tmp.resolve("sym-repo");
                Files.createDirectories(symRepo.resolve("versions"));
                Files.createSymbolicLink(symRepo.resolve("versions/1"), outside);
                checkFails(from, symRepo, "symbolic link");
                check(!Files.exists(outside.resolve("server.jar")), "symlinked parent is never written through");
                Files.delete(symRepo.resolve("versions/1"));
            }
        }
    }

    private static void testResolveRepoDir(Path tmp) throws IOException {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        check(ServerBundle.resolveRepoDir(null).equals(cwd), "null bundlerRepoDir defaults to cwd");
        check(ServerBundle.resolveRepoDir("").equals(cwd), "empty bundlerRepoDir defaults to cwd");
        check(ServerBundle.resolveRepoDir("   ").equals(cwd), "blank bundlerRepoDir defaults to cwd");
        check(ServerBundle.resolveRepoDir(tmp.resolve("sub/..").toString()).equals(tmp.toAbsolutePath().normalize()),
            "bundlerRepoDir is normalized");
        try {
            ServerBundle.resolveRepoDir("bad\0dir");
            check(false, "NUL in bundlerRepoDir must fail");
        } catch (IOException e) {
            check(e.getMessage().contains("bundlerRepoDir"), e.getMessage());
        }
    }

    private static void checkFails(ClassLoader from, Path repo, String message) {
        try {
            ServerBundle.unpack(from, repo);
        } catch (IOException e) {
            check(e.getMessage() != null && e.getMessage().contains(message),
                "expected '" + message + "' in: " + e.getMessage());
            return;
        }
        check(false, "expected a failure: " + message);
    }

    private static byte[] bundler(int getParentCalls) {
        return bundler(ServerBundle.BUNDLER, getParentCalls);
    }

    private static byte[] bundler(String internalName, int getParentCalls) {
        ClassDesc loader = ClassDesc.of("java.lang.ClassLoader");
        return ClassFile.of().build(ClassDesc.ofInternalName(internalName), type -> type.withMethodBody(
            "pick", MethodTypeDesc.of(loader, loader), ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                for (int i = 0; i < getParentCalls; i++) {
                    code.invokevirtual(loader, "getParent", MethodTypeDesc.of(loader));
                }
                code.areturn();
            }).withSuperclass(ConstantDescs.CD_Object));
    }

    private static byte[] realisticBundler() {
        ClassDesc self = ClassDesc.ofInternalName(ServerBundle.BUNDLER);
        ClassDesc cls = ConstantDescs.CD_Class;
        ClassDesc loader = ClassDesc.of("java.lang.ClassLoader");
        ClassDesc urlLoader = ClassDesc.of("java.net.URLClassLoader");
        ClassDesc urlArray = ClassDesc.of("java.net.URL").arrayType();
        return ClassFile.of().build(self, type -> type
            .withSuperclass(ConstantDescs.CD_Object)
            .withMethodBody("make", MethodTypeDesc.of(urlLoader, urlArray),
                ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC, code -> {
                    code.new_(urlLoader);
                    code.dup();
                    code.aload(0);
                    code.ldc(self);
                    code.invokevirtual(cls, "getClassLoader", MethodTypeDesc.of(loader));
                    code.invokevirtual(loader, "getParent", MethodTypeDesc.of(loader));
                    code.invokespecial(urlLoader, "<init>",
                        MethodTypeDesc.of(ConstantDescs.CD_void, urlArray, loader));
                    code.areturn();
                }));
    }

    private static void expectPatchRefused(byte[] bytes, String what) {
        try {
            ServerBundle.keepAgentLoader(bytes);
        } catch (IllegalStateException e) {
            checks++;
            return;
        }
        check(false, what);
    }

    private static void testBundlerPatch() throws Exception {
        byte[] patched = ServerBundle.keepAgentLoader(bundler(1));
        for (MethodModel method : ClassFile.of().parse(patched).methods()) {
            for (CodeElement element : method.code().orElseThrow()) {
                check(!(element instanceof InvokeInstruction), "the call to getParent is gone");
            }
        }
        // Execute the patched class and confirm it returns the loader itself rather than its parent.
        ClassLoader defining = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
            Class<?> define(byte[] b) {
                return defineClass(ServerBundle.BUNDLER_BINARY, b, 0, b.length);
            }
        };
        Method def = defining.getClass().getDeclaredMethod("define", byte[].class);
        def.setAccessible(true);
        Class<?> patchedCls = (Class<?>) def.invoke(defining, (Object) patched);
        Object returned = patchedCls.getMethod("pick", ClassLoader.class).invoke(null, defining);
        check(returned == defining, "patched bundler keeps the agent class loader");

        // Realistic URLClassLoader(urls, Main.class.getClassLoader().getParent()) keeps the other invokes.
        byte[] realisticPatched = ServerBundle.keepAgentLoader(realisticBundler());
        List<String> remaining = new ArrayList<>();
        for (MethodModel method : ClassFile.of().parse(realisticPatched).methods()) {
            for (CodeElement element : method.code().orElseThrow()) {
                if (element instanceof InvokeInstruction call) {
                    remaining.add(call.owner().asInternalName() + "." + call.name().stringValue());
                }
            }
        }
        check(remaining.equals(List.of("java/lang/Class.getClassLoader", "java/net/URLClassLoader.<init>")),
            "only ClassLoader.getParent() is stripped: " + remaining);

        expectPatchRefused(bundler(0), "bundler with 0 getParent calls is refused");
        expectPatchRefused(bundler(2), "bundler with 2 getParent calls is refused");
        expectPatchRefused(bundler("com/example/Other", 1), "unexpected class name is refused");
        expectPatchRefused(new byte[] {1, 2, 3, 4}, "malformed class bytes are refused");

        // Wrong descriptor / wrong opcode / wrong owner must not be stripped.
        ClassDesc self = ClassDesc.ofInternalName(ServerBundle.BUNDLER);
        ClassDesc loader = ClassDesc.of("java.lang.ClassLoader");
        ClassDesc path = ClassDesc.of("java.nio.file.Path");
        byte[] wrongOwner = ClassFile.of().build(self, type -> type
            .withSuperclass(ConstantDescs.CD_Object)
            .withMethodBody("pick", MethodTypeDesc.of(path, path),
                ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.invokeinterface(path, "getParent", MethodTypeDesc.of(path));
                    code.areturn();
                }));
        expectPatchRefused(wrongOwner, "Path.getParent is not mistaken for ClassLoader.getParent");

        byte[] wrongDesc = ClassFile.of().build(self, type -> type
            .withSuperclass(ConstantDescs.CD_Object)
            .withMethodBody("pick", MethodTypeDesc.of(loader, loader),
                ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.iconst_0();
                    code.invokevirtual(loader, "getParent", MethodTypeDesc.of(loader, ConstantDescs.CD_int));
                    code.areturn();
                }));
        expectPatchRefused(wrongDesc, "getParent with unexpected descriptor is refused");

        byte[] wrongOpcode = ClassFile.of().build(self, type -> type
            .withSuperclass(ConstantDescs.CD_Object)
            .withMethodBody("pick", MethodTypeDesc.of(loader),
                ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC, code -> {
                    code.invokestatic(loader, "getParent", MethodTypeDesc.of(loader));
                    code.areturn();
                }));
        expectPatchRefused(wrongOpcode, "invokestatic getParent is refused");
    }

    private static final class FakeInstState {
        final List<JarFile> appended = new ArrayList<>();
        final List<ClassFileTransformer> transformers = new ArrayList<>();
        final AtomicBoolean retransformed = new AtomicBoolean();
        final AtomicReference<JarFile> failedJar = new AtomicReference<>();
        boolean failAppend;
        boolean canRetransform = true;
        boolean modifiable = true;
        Class<?>[] loaded = new Class<?>[0];
        byte[] retransformBytes;
        ClassLoader retransformLoader;

        Instrumentation proxy() {
            return (Instrumentation) Proxy.newProxyInstance(
                Instrumentation.class.getClassLoader(),
                new Class<?>[] {Instrumentation.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getAllLoadedClasses" -> loaded;
                    case "isRetransformClassesSupported" -> canRetransform;
                    case "isModifiableClass" -> modifiable;
                    case "appendToSystemClassLoaderSearch" -> {
                        JarFile jf = (JarFile) args[0];
                        if (failAppend) {
                            failedJar.set(jf);
                            throw new IllegalStateException("simulated append failure");
                        }
                        appended.add(jf);
                        yield null;
                    }
                    case "addTransformer" -> {
                        transformers.add((ClassFileTransformer) args[0]);
                        yield null;
                    }
                    case "removeTransformer" -> transformers.remove(args[0]);
                    case "retransformClasses" -> {
                        retransformed.set(true);
                        if (retransformBytes != null) {
                            for (ClassFileTransformer tx : List.copyOf(transformers)) {
                                tx.transform(retransformLoader, ServerBundle.BUNDLER, loaded[0], null, retransformBytes);
                            }
                        }
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        }

        void closeAll() throws IOException {
            for (JarFile jf : appended) {
                jf.close();
            }
            appended.clear();
        }
    }

    private static void testOpen(Path tmp) throws Exception {
        Path bundle = tmp.resolve("open-bundle");
        byte[] serverJar = tinyJar("server");
        byte[] libJar = tinyJar("lib");
        byte[] validMain = bundler(1);
        put(bundle, "META-INF/versions/1/server.jar", serverJar);
        put(bundle, "META-INF/libraries/a/lib.jar", libJar);
        put(bundle, "META-INF/versions.list", entry(serverJar, "1/server.jar").getBytes(StandardCharsets.UTF_8));
        put(bundle, "META-INF/libraries.list", entry(libJar, "a/lib.jar").getBytes(StandardCharsets.UTF_8));

        // 1. Not a bundle -> returns null without touching Instrumentation.
        try (URLClassLoader from = loader(bundle)) {
            FakeInstState st = new FakeInstState();
            check(ServerBundle.open(st.proxy(), from, tmp.resolve("open-none"), null) == null, "non-bundle returns null");
            check(st.appended.isEmpty() && st.transformers.isEmpty(), "non-bundle leaves instrumentation untouched");
        }

        // 2. Unknown bundler fails eagerly before unpacking or appending jars.
        put(bundle, ServerBundle.BUNDLER + ".class", bundler(0));
        try (URLClassLoader from = loader(bundle)) {
            FakeInstState st = new FakeInstState();
            Path badRepo = tmp.resolve("open-bad");
            try {
                ServerBundle.open(st.proxy(), from, badRepo, null);
                check(false, "unknown bundler must fail eagerly in open()");
            } catch (IllegalStateException e) {
                check(e.getMessage().contains("expected one"), e.getMessage());
            }
            check(!Files.exists(badRepo) && st.appended.isEmpty() && st.transformers.isEmpty(),
                "failed eager validation does not unpack or register");
        }

        // 3. appendToSystemClassLoaderSearch failure closes the JarFile.
        put(bundle, ServerBundle.BUNDLER + ".class", validMain);
        try (URLClassLoader from = loader(bundle)) {
            FakeInstState st = new FakeInstState();
            st.failAppend = true;
            try {
                ServerBundle.open(st.proxy(), from, tmp.resolve("open-fail-append"), null);
                check(false, "append failure must propagate");
            } catch (IllegalStateException e) {
                check(e.getMessage().contains("simulated append failure"), e.getMessage());
            }
            JarFile failed = st.failedJar.get();
            check(failed != null, "append was attempted");
            try {
                failed.size();
                check(false, "failed JarFile must be closed");
            } catch (IllegalStateException closed) {
                checks++;
            }
            check(st.transformers.isEmpty(), "no transformer registered after append failure");
        }

        // 4. Happy path + transformer filtering + error logging on bad transform input.
        try (URLClassLoader from = loader(bundle)) {
            FakeInstState st = new FakeInstState();
            HostDiagRing diag = new HostDiagRing();
            try {
                ClassFileTransformer tx = ServerBundle.open(st.proxy(), from, tmp.resolve("open-ok"), diag);
                check(tx != null && st.transformers.size() == 1, "transformer registered");
                check(st.appended.size() == 2, "both jars appended");
                check(tx.transform(from, "com/example/Other", null, null, validMain) == null, "other classes ignored");
                check(tx.transform(ClassLoader.getPlatformClassLoader(), ServerBundle.BUNDLER, null, null, validMain) == null,
                    "other loaders ignored");
                byte[] out = tx.transform(from, ServerBundle.BUNDLER, null, null, validMain);
                check(out != null && out.length > 0, "bundler class is transformed");
                check(tx.transform(from, ServerBundle.BUNDLER, null, null, bundler(0)) == null,
                    "bad bytes during transform return null cleanly");
                check(diag.snapshot().stream().anyMatch(e -> "SERVER_BUNDLE_PATCH_FAIL".equals(e.code())),
                    "transform failure is recorded in HostDiagRing");
            } finally {
                st.closeAll();
            }
        }

        // 5. Already-loaded bundler: refused when retransform unsupported; retransformed when supported;
        //    removed and throws when transform fails during retransform.
        try (URLClassLoader from = loader(bundle)) {
            Class<?> loadedMain = Class.forName(ServerBundle.BUNDLER_BINARY, false, from);

            FakeInstState noRetx = new FakeInstState();
            noRetx.loaded = new Class<?>[] {loadedMain};
            noRetx.canRetransform = false;
            try {
                ServerBundle.open(noRetx.proxy(), from, tmp.resolve("open-noretx"), null);
                check(false, "already-loaded bundler without retransform must fail");
            } catch (IllegalStateException e) {
                check(e.getMessage().contains("already loaded"), e.getMessage());
            }

            FakeInstState okRetx = new FakeInstState();
            okRetx.loaded = new Class<?>[] {loadedMain};
            okRetx.retransformLoader = from;
            okRetx.retransformBytes = validMain;
            try {
                ClassFileTransformer tx = ServerBundle.open(okRetx.proxy(), from, tmp.resolve("open-retx-ok"), null);
                check(tx != null && okRetx.retransformed.get(), "already-loaded bundler is retransformed");
            } finally {
                okRetx.closeAll();
            }

            FakeInstState badRetx = new FakeInstState();
            badRetx.loaded = new Class<?>[] {loadedMain};
            badRetx.retransformLoader = from;
            badRetx.retransformBytes = bundler(0);
            try {
                try {
                    ServerBundle.open(badRetx.proxy(), from, tmp.resolve("open-retx-bad"), new HostDiagRing());
                    check(false, "failed retransform must throw");
                } catch (IllegalStateException e) {
                    check(e.getMessage().contains("already-loaded"), e.getMessage());
                }
                check(badRetx.transformers.isEmpty(), "transformer removed after failed retransform");
            } finally {
                badRetx.closeAll();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("marrow-bundle");
        try {
            testUnpack(tmp);
            testResolveRepoDir(tmp);
            testOpen(tmp);
        } finally {
            try (Stream<Path> files = Files.walk(tmp)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(file);
                }
            }
        }
        testBundlerPatch();
        System.out.println("[ServerBundleTest] PASS (" + checks + " checks)");
    }
}
