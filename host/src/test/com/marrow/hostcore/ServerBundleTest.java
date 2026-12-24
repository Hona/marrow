package com.marrow.hostcore;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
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

    private static String entry(byte[] data, String path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)) + "\tid\t" + path;
    }

    private static void put(Path root, String name, byte[] data) throws IOException {
        Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        Files.write(file, data);
    }

    private static URLClassLoader loader(Path root) throws IOException {
        return new URLClassLoader(new URL[] {root.toUri().toURL()}, null);
    }

    private static void testUnpack(Path tmp) throws Exception {
        Path bundle = tmp.resolve("bundle");
        Path repo = tmp.resolve("repo");
        byte[] server = "server".getBytes(StandardCharsets.UTF_8);
        byte[] lib = "library".getBytes(StandardCharsets.UTF_8);
        put(bundle, "META-INF/versions/1/server.jar", server);
        put(bundle, "META-INF/libraries/a/b/lib.jar", lib);
        put(bundle, "META-INF/versions.list", entry(server, "1/server.jar").getBytes(StandardCharsets.UTF_8));
        put(bundle, "META-INF/libraries.list", (entry(lib, "a/b/lib.jar") + "\r\n").getBytes(StandardCharsets.UTF_8));
        try (URLClassLoader from = loader(bundle)) {
            check(!ServerBundle.isBundle(from), "without the bundler's main class it is no bundle");
            put(bundle, ServerBundle.BUNDLER + ".class", new byte[0]);
        }
        try (URLClassLoader from = loader(bundle)) {
            check(ServerBundle.isBundle(from), "recognized");
            Path jar = repo.resolve("versions/1/server.jar").toAbsolutePath();
            Path libJar = repo.resolve("libraries/a/b/lib.jar").toAbsolutePath();
            check(ServerBundle.unpack(from, repo).equals(List.of(jar, libJar)), "server first, then libraries");
            check(Files.readString(jar).equals("server") && Files.readString(libJar).equals("library"), "contents");

            var written = Files.getLastModifiedTime(libJar);
            Files.writeString(jar, "broken");
            ServerBundle.unpack(from, repo);
            check(Files.readString(jar).equals("server"), "a file with the wrong hash is replaced");
            check(Files.getLastModifiedTime(libJar).equals(written), "a good file is kept");

            put(bundle, "META-INF/versions.list", entry(lib, "1/server.jar").getBytes(StandardCharsets.UTF_8));
            Files.delete(jar);
            checkFails(from, repo, "wrong hash");
            check(!Files.exists(jar), "nothing is left of a damaged entry");
            put(bundle, "META-INF/versions.list", entry(server, "../../escape.jar").getBytes(StandardCharsets.UTF_8));
            checkFails(from, repo, "outside its directory");
        }
    }

    private static void checkFails(ClassLoader from, Path repo, String message) {
        try {
            ServerBundle.unpack(from, repo);
        } catch (IOException e) {
            check(e.getMessage().contains(message), e.getMessage());
            return;
        }
        check(false, "expected a failure: " + message);
    }

    private static byte[] bundler(int getParentCalls) {
        ClassDesc loader = ClassDesc.of("java.lang.ClassLoader");
        return ClassFile.of().build(ClassDesc.ofInternalName(ServerBundle.BUNDLER), type -> type.withMethodBody(
            "pick", MethodTypeDesc.of(loader, loader), ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC, code -> {
                code.aload(0);
                for (int i = 0; i < getParentCalls; i++) {
                    code.invokevirtual(loader, "getParent", MethodTypeDesc.of(loader));
                }
                code.areturn();
            }).withSuperclass(ConstantDescs.CD_Object));
    }

    private static void testBundlerPatch() {
        for (MethodModel method : ClassFile.of().parse(ServerBundle.keepAgentLoader(bundler(1))).methods()) {
            for (CodeElement element : method.code().orElseThrow()) {
                check(!(element instanceof InvokeInstruction), "the call to getParent is gone");
            }
        }
        for (int calls : new int[] {0, 2}) {
            try {
                ServerBundle.keepAgentLoader(bundler(calls));
            } catch (IllegalStateException e) {
                checks++;
                continue;
            }
            check(false, "an unknown bundler is refused");
        }
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("marrow-bundle");
        try {
            testUnpack(tmp);
        } finally {
            try (Stream<Path> files = Files.walk(tmp)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(file);
                }
            }
        }
        testBundlerPatch();
        System.out.println("[ServerBundleTest] PASS (" + checks + " checks)");
    }
}
