package com.marrow.mc264.bloodstream.zip;

import com.marrow.hostcore.BszpBundle;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.util.ShaderCompileException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.SPV;
import org.lwjgl.util.shaderc.SPVDiagnostic;
import org.lwjgl.util.shaderc.SPVPosition;
import org.lwjgl.util.shaderc.Shaderc;

/**
 * Parallel GLSL 450 to SPIR-V compiler backed by {@code lwjgl-shaderc} with
 * {@code shaderc_optimization_level_performance}, {@link SPV} binary validation (including
 * full {@link SPVDiagnostic} messages), in-batch deduplication, and a SHA-256-keyed disk cache
 * with atomic temp-file replacement.
 */
public final class BloodstreamShaderc {
    public static final int SPIRV_MAGIC = 0x0723_0203;
    public static final int MIN_SPIRV_BYTES = 20;
    public static final int MAX_SPIRV_BYTES = 16 * 1024 * 1024;
    public static final String MACRO_COMPACT_QUAD = "MARROW_COMPACT_QUAD";
    private static final String CACHE_SCHEMA = "marrow-bszp-spv-v2";
    private static final int MAX_WORKERS = 16;
    private static final HexFormat HEX = HexFormat.of();
    private static final AtomicBoolean LOGGED_CACHE_WARN = new AtomicBoolean();
    private static final AtomicInteger THREAD_SEQ = new AtomicInteger();

    /** Vulkan / SPIR-V target environment. */
    public enum TargetEnv {
        VULKAN_1_0(
            "vk1.0",
            Shaderc.shaderc_env_version_vulkan_1_0,
            Shaderc.shaderc_spirv_version_1_0,
            SPV.SPV_ENV_VULKAN_1_0
        ),
        VULKAN_1_2(
            "vk1.2",
            Shaderc.shaderc_env_version_vulkan_1_2,
            Shaderc.shaderc_spirv_version_1_5,
            SPV.SPV_ENV_VULKAN_1_2
        );

        final String tag;
        final int shadercEnvVersion;
        final int shadercSpirvVersion;
        final int spvEnv;

        TargetEnv(String tag, int shadercEnvVersion, int shadercSpirvVersion, int spvEnv) {
            this.tag = tag;
            this.shadercEnvVersion = shadercEnvVersion;
            this.shadercSpirvVersion = shadercSpirvVersion;
            this.spvEnv = spvEnv;
        }
    }

    /** Compiled SPIR-V pair (or error diagnostic) for a single {@link BszpBundle.Pass}. */
    public record CompiledPass(
        String name,
        byte[] vsSpv,
        byte[] fsSpv,
        String error
    ) {
        public boolean ok() {
            return error == null && vsSpv != null && fsSpv != null;
        }
    }

    /** Result of {@link #compileAll}. */
    public record BatchResult(
        List<CompiledPass> passes,
        int uniqueShaders,
        int cacheHits,
        int cacheMisses,
        long elapsedNanos,
        List<String> errors
    ) {
        public BatchResult {
            passes = List.copyOf(passes);
            errors = List.copyOf(errors);
        }

        public double elapsedMs() {
            return elapsedNanos * 1.0e-6;
        }

        public int succeededCount() {
            int n = 0;
            for (int i = 0; i < passes.size(); i++) {
                if (passes.get(i).ok()) n++;
            }
            return n;
        }
    }

    private static final class ShaderJob {
        final String key;
        final String label;
        final ShaderType stage;
        final byte[] glslUtf8;
        final boolean compactQuad;
        volatile byte[] spv;
        volatile String error;
        volatile boolean fromCache;

        ShaderJob(String key, String label, ShaderType stage, byte[] glslUtf8, boolean compactQuad) {
            this.key = key;
            this.label = label;
            this.stage = stage;
            this.glslUtf8 = glslUtf8;
            this.compactQuad = compactQuad;
        }
    }

    private BloodstreamShaderc() {}

    /** Compiles all passes in {@code bundle} for {@link TargetEnv#VULKAN_1_0}. */
    public static BatchResult compileAll(BszpBundle bundle, Path cacheDir) {
        return compileAll(bundle, cacheDir, TargetEnv.VULKAN_1_0);
    }

    /**
     * Compiles and validates all vertex and fragment shaders in {@code bundle} in parallel,
     * deduplicating identical shader sources and consulting {@code cacheDir} (when non-null).
     */
    public static BatchResult compileAll(BszpBundle bundle, Path cacheDir, TargetEnv env) {
        return compileAll(bundle, cacheDir, env, false);
    }

    /**
     * Compiles and validates all vertex and fragment shaders in {@code bundle} in parallel.
     * When {@code compactQuad} is {@code true}, {@code TERRAIN_PULL_264} vertex shaders are
     * compiled with {@code -DMARROW_COMPACT_QUAD=1} (and keyed separately in the disk cache).
     */
    public static BatchResult compileAll(BszpBundle bundle, Path cacheDir, TargetEnv env, boolean compactQuad) {
        Objects.requireNonNull(bundle, "bundle");
        Objects.requireNonNull(env, "env");
        long t0 = System.nanoTime();

        List<BszpBundle.Pass> passes = bundle.passes();
        int passCount = passes.size();
        if (passCount == 0) {
            return new BatchResult(List.of(), 0, 0, 0, System.nanoTime() - t0, List.of());
        }

        // 1. Deduplicate unique (stage, env, glsl) jobs by SHA-256 cache key.
        Map<String, ShaderJob> unique = new LinkedHashMap<>(passCount * 2);
        ShaderJob[] vsJobs = new ShaderJob[passCount];
        ShaderJob[] fsJobs = new ShaderJob[passCount];
        MessageDigest md = newSha256();
        for (int i = 0; i < passCount; i++) {
            BszpBundle.Pass p = passes.get(i);
            boolean vsCq = compactQuad && p.vertexMode() == BszpBundle.VERTEX_MODE_TERRAIN_PULL_264;
            byte[] vsBytes = p.vsGlsl().getBytes(StandardCharsets.UTF_8);
            String vsKey = hashKey(md, env, ShaderType.VERTEX, "main", vsBytes, vsCq);
            ShaderJob vj = unique.get(vsKey);
            if (vj == null) {
                vj = new ShaderJob(vsKey, p.name() + ".vert", ShaderType.VERTEX, vsBytes, vsCq);
                unique.put(vsKey, vj);
            }
            vsJobs[i] = vj;

            byte[] fsBytes = p.fsGlsl().getBytes(StandardCharsets.UTF_8);
            String fsKey = hashKey(md, env, ShaderType.FRAGMENT, "main", fsBytes, false);
            ShaderJob fj = unique.get(fsKey);
            if (fj == null) {
                fj = new ShaderJob(fsKey, p.name() + ".frag", ShaderType.FRAGMENT, fsBytes, false);
                unique.put(fsKey, fj);
            }
            fsJobs[i] = fj;
        }

        // 2. Check disk cache first (parallelized for large packs; skips probe when dir is absent).
        List<ShaderJob> allJobs = new ArrayList<>(unique.values());
        boolean cacheExists = cacheDir != null && Files.isDirectory(cacheDir);
        if (cacheExists) {
            if (allJobs.size() >= 8) {
                int readers = Math.min(allJobs.size(), Math.min(8, Math.max(1, Runtime.getRuntime().availableProcessors())));
                AtomicInteger rc = new AtomicInteger(0);
                runParallel(readers, "marrow-spvcache-", () -> {
                    int n = allJobs.size();
                    while (true) {
                        int idx = rc.getAndIncrement();
                        if (idx >= n) break;
                        ShaderJob job = allJobs.get(idx);
                        byte[] cached = readCache(cacheDir, job.key);
                        if (cached != null) {
                            job.spv = cached;
                            job.fromCache = true;
                        }
                    }
                });
            } else {
                for (ShaderJob job : allJobs) {
                    byte[] cached = readCache(cacheDir, job.key);
                    if (cached != null) {
                        job.spv = cached;
                        job.fromCache = true;
                    }
                }
            }
        }
        List<ShaderJob> misses = new ArrayList<>();
        int hits = 0;
        for (ShaderJob job : allJobs) {
            if (job.fromCache) hits++;
            else misses.add(job);
        }

        // 3. Compile + SPV-validate cache misses across a bounded daemon worker pool.
        if (!misses.isEmpty()) {
            int workers = Math.min(misses.size(), Math.min(MAX_WORKERS, Math.max(1, Runtime.getRuntime().availableProcessors())));
            AtomicInteger cursor = new AtomicInteger(0);
            runParallel(workers, "marrow-shaderc-", () -> runWorker(misses, cursor, cacheDir, env));
        }

        // 4. Assemble per-pass results.
        List<CompiledPass> out = new ArrayList<>(passCount);
        List<String> errors = new ArrayList<>();
        for (int i = 0; i < passCount; i++) {
            String name = passes.get(i).name();
            ShaderJob vj = vsJobs[i];
            ShaderJob fj = fsJobs[i];
            String err = null;
            if (vj.error != null && fj.error != null) {
                err = name + " VS: " + vj.error + " | FS: " + fj.error;
            } else if (vj.error != null) {
                err = name + " VS: " + vj.error;
            } else if (fj.error != null) {
                err = name + " FS: " + fj.error;
            }
            if (err != null) {
                errors.add(err);
                out.add(new CompiledPass(name, null, null, err));
            } else {
                out.add(new CompiledPass(name, vj.spv, fj.spv, null));
            }
        }

        return new BatchResult(out, unique.size(), hits, misses.size(), System.nanoTime() - t0, errors);
    }

    /** Compiles and validates a single GLSL 450 shader stage with optional SHA-256 disk caching. */
    public static byte[] compileSingle(
        String label, ShaderType stage, String glsl, Path cacheDir, TargetEnv env
    ) throws ShaderCompileException {
        return compileSingle(label, stage, glsl, cacheDir, env, false);
    }

    /** Compiles and validates a single GLSL 450 shader stage, optionally defining {@code MARROW_COMPACT_QUAD=1}. */
    public static byte[] compileSingle(
        String label, ShaderType stage, String glsl, Path cacheDir, TargetEnv env, boolean compactQuad
    ) throws ShaderCompileException {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(glsl, "glsl");
        Objects.requireNonNull(env, "env");
        byte[] utf8 = glsl.getBytes(StandardCharsets.UTF_8);
        String key = hashKey(newSha256(), env, stage, "main", utf8, compactQuad);
        if (cacheDir != null) {
            byte[] cached = readCache(cacheDir, key);
            if (cached != null) {
                return cached;
            }
        }
        ShaderJob job = new ShaderJob(key, label, stage, utf8, compactQuad);
        runWorker(List.of(job), new AtomicInteger(0), cacheDir, env);
        if (job.error != null || job.spv == null) {
            throw new ShaderCompileException("Failed to compile " + label + ": " + job.error);
        }
        return job.spv;
    }

    private static final Pattern VS_IN_DECL_PATTERN = Pattern.compile(
        "^[ \\t]*layout[ \\t]*\\([ \\t]*location[ \\t]*=[ \\t]*(\\d+)[ \\t]*\\)[ \\t]*in[ \\t]+"
            + "(?:(?:lowp|mediump|highp)[ \\t]+)?([A-Za-z_][A-Za-z0-9_]*)[ \\t]+([A-Za-z_][A-Za-z0-9_]*)[ \\t]*;",
        Pattern.MULTILINE);

    /**
     * Rewrites vertex-shader {@code layout(location = N) in <type> <name>;} declarations whose
     * location bit is set in {@code missingLocMask} into {@code const <type> <name> = <default>;}.
     * Avoids consuming a spare vertex buffer slot for missing attributes on Vulkan and Metal 3.
     */
    public static String rewriteMissingVertexInputs(String vsGlsl, long missingLocMask) {
        Objects.requireNonNull(vsGlsl, "vsGlsl");
        if (missingLocMask == 0L) {
            return vsGlsl;
        }
        Matcher m = VS_IN_DECL_PATTERN.matcher(vsGlsl);
        StringBuilder sb = null;
        while (m.find()) {
            int loc;
            try {
                loc = Integer.parseInt(m.group(1));
            } catch (NumberFormatException ex) {
                continue;
            }
            if (loc < 0 || loc >= 64 || (missingLocMask & (1L << loc)) == 0L) {
                continue;
            }
            String type = m.group(2);
            String name = m.group(3);
            String expr = defaultVertexInputExpr(type, name);
            if (expr == null) {
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(vsGlsl.length() + 64);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement("const " + type + " " + name + " = " + expr + ";"));
        }
        if (sb == null) {
            return vsGlsl;
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Returns a type-matched GLSL 450 constant initializer for a missing vertex attribute, or {@code null}. */
    public static String defaultVertexInputExpr(String glslType, String name) {
        String n = name != null ? name : "";
        return switch (n) {
            case "aColor", "vaColor", "Color", "marrow_Color" -> switch (glslType) {
                case "float" -> "1.0";
                case "vec2" -> "vec2(1.0)";
                case "vec3" -> "vec3(1.0)";
                case "vec4" -> "vec4(1.0)";
                default -> zeroVertexInputExpr(glslType);
            };
            case "aNormal", "vaNormal", "Normal", "marrow_Normal" -> switch (glslType) {
                case "vec3" -> "vec3(0.0, 1.0, 0.0)";
                case "vec4" -> "vec4(0.0, 1.0, 0.0, 0.0)";
                default -> zeroVertexInputExpr(glslType);
            };
            case "mc_Entity" -> switch (glslType) {
                case "float" -> "-1.0";
                case "vec2" -> "vec2(-1.0, 0.0)";
                case "vec3" -> "vec3(-1.0, 0.0, 0.0)";
                case "vec4" -> "vec4(-1.0, 0.0, 0.0, 0.0)";
                case "int" -> "-1";
                case "ivec2" -> "ivec2(-1, 0)";
                case "ivec3" -> "ivec3(-1, 0, 0)";
                case "ivec4" -> "ivec4(-1, 0, 0, 0)";
                default -> zeroVertexInputExpr(glslType);
            };
            case "blockEntityId", "entityId", "currentRenderedItemId" -> switch (glslType) {
                case "int" -> "-1";
                case "float" -> "-1.0";
                default -> zeroVertexInputExpr(glslType);
            };
            case "at_tangent" -> switch (glslType) {
                case "vec3" -> "vec3(1.0, 0.0, 0.0)";
                case "vec4" -> "vec4(1.0, 0.0, 0.0, 1.0)";
                default -> zeroVertexInputExpr(glslType);
            };
            case "aLightmap", "vaUV2", "UV2", "marrow_MultiTexCoord1" -> switch (glslType) {
                case "ivec2" -> "ivec2(0, 240)";
                case "ivec3" -> "ivec3(0, 240, 0)";
                case "ivec4" -> "ivec4(0, 240, 0, 1)";
                case "uvec2" -> "uvec2(0u, 240u)";
                case "uvec3" -> "uvec3(0u, 240u, 0u)";
                case "uvec4" -> "uvec4(0u, 240u, 0u, 1u)";
                case "vec2" -> "vec2(0.0, 240.0)";
                case "vec3" -> "vec3(0.0, 240.0, 0.0)";
                case "vec4" -> "vec4(0.0, 240.0, 0.0, 1.0)";
                default -> zeroVertexInputExpr(glslType);
            };
            case "aPosition", "vaPosition", "Position", "marrow_Vertex" ->
                "vec4".equals(glslType) ? "vec4(0.0, 0.0, 0.0, 1.0)" : zeroVertexInputExpr(glslType);
            default -> zeroVertexInputExpr(glslType);
        };
    }

    private static String zeroVertexInputExpr(String glslType) {
        return switch (glslType) {
            case "float" -> "0.0";
            case "vec2" -> "vec2(0.0)";
            case "vec3" -> "vec3(0.0)";
            case "vec4" -> "vec4(0.0)";
            case "int" -> "0";
            case "ivec2" -> "ivec2(0)";
            case "ivec3" -> "ivec3(0)";
            case "ivec4" -> "ivec4(0)";
            case "uint" -> "0u";
            case "uvec2" -> "uvec2(0u)";
            case "uvec3" -> "uvec3(0u)";
            case "uvec4" -> "uvec4(0u)";
            case "mat2" -> "mat2(1.0)";
            case "mat3" -> "mat3(1.0)";
            case "mat4" -> "mat4(1.0)";
            default -> null;
        };
    }

    /**
     * Rewrites missing vertex input locations to {@code const} defaults and compiles the vertex
     * stage with SHA-256 disk caching (the rewritten source deterministically keys the mask).
     */
    public static byte[] compileVertexWithMissingInputs(
        String label, String vsGlsl, long missingLocMask, Path cacheDir, TargetEnv env
    ) throws ShaderCompileException {
        String rewritten = rewriteMissingVertexInputs(vsGlsl, missingLocMask);
        return compileSingle(label, ShaderType.VERTEX, rewritten, cacheDir, env, false);
    }

    /** Validates raw SPIR-V bytes (header + {@link SPV#spvValidateBinary}) with full diagnostic text. */
    public static void validateSpirv(String label, byte[] spv, TargetEnv env) throws ShaderCompileException {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(spv, "spv");
        Objects.requireNonNull(env, "env");
        String hdrErr = checkSpirvHeader(spv);
        if (hdrErr != null) {
            throw new ShaderCompileException(label + ": " + hdrErr);
        }
        long ctx = SPV.spvContextCreate(env.spvEnv);
        if (ctx == 0L) {
            throw new ShaderCompileException(label + ": spvContextCreate returned NULL");
        }
        ByteBuffer nativeBuf = null;
        try {
            nativeBuf = MemoryUtil.memAlloc(spv.length);
            nativeBuf.order(ByteOrder.LITTLE_ENDIAN).put(spv).flip();
            String err = validateNative(ctx, nativeBuf.asIntBuffer());
            if (err != null) {
                throw new ShaderCompileException(label + ": SPIR-V validation failed: " + err);
            }
        } finally {
            if (nativeBuf != null) MemoryUtil.memFree(nativeBuf);
            SPV.spvContextDestroy(ctx);
        }
    }

    /** Checks SPIR-V length, 4-byte alignment, magic, version range, bound, and reserved schema word. */
    public static String checkSpirvHeader(byte[] spv) {
        if (spv == null || spv.length < MIN_SPIRV_BYTES || spv.length > MAX_SPIRV_BYTES || (spv.length & 3) != 0) {
            return "invalid SPIR-V byte length: " + (spv == null ? -1 : spv.length);
        }
        int magic = le32(spv, 0);
        if (magic != SPIRV_MAGIC) {
            return "bad SPIR-V magic: 0x" + Integer.toHexString(magic);
        }
        int version = le32(spv, 4);
        if (version < 0x0001_0000 || version > 0x0001_0600) {
            return "unsupported SPIR-V version: 0x" + Integer.toHexString(version);
        }
        int bound = le32(spv, 12);
        int schema = le32(spv, 16);
        if (bound <= 0 || schema != 0) {
            return "invalid SPIR-V header bound=" + bound + " schema=" + schema;
        }
        return null;
    }

    private static void runWorker(List<ShaderJob> jobs, AtomicInteger cursor, Path cacheDir, TargetEnv env) {
        long compiler = 0L;
        long options = 0L;
        long optionsCompact = 0L;
        long spvCtx = 0L;
        ByteBuffer entryBuf = null;
        ShaderJob current = null;
        try {
            compiler = Shaderc.shaderc_compiler_initialize();
            options = createOptions(env, false);
            spvCtx = SPV.spvContextCreate(env.spvEnv);
            if (compiler == 0L || options == 0L || spvCtx == 0L) {
                failRemaining(jobs, cursor, "failed to initialize native shaderc/SPIRV-Tools context");
                return;
            }
            entryBuf = MemoryUtil.memUTF8("main", true);

            int n = jobs.size();
            while (true) {
                int idx = cursor.getAndIncrement();
                if (idx >= n) {
                    break;
                }
                ShaderJob job = jobs.get(idx);
                current = job;
                long useOpts = options;
                if (job.compactQuad) {
                    if (optionsCompact == 0L) {
                        optionsCompact = createOptions(env, true);
                        if (optionsCompact == 0L) {
                            job.error = "failed to initialize compact-quad shaderc options";
                            continue;
                        }
                    }
                    useOpts = optionsCompact;
                }
                compileOne(compiler, useOpts, spvCtx, entryBuf, job, cacheDir);
                current = null;
            }
        } catch (VirtualMachineError err) {
            String msg = err.getClass().getSimpleName() + ": " + err.getMessage();
            if (current != null && current.spv == null && current.error == null) {
                current.error = msg;
            }
            failRemaining(jobs, cursor, msg);
            throw err;
        } catch (RuntimeException | Error ex) {
            String msg = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            if (current != null && current.spv == null && current.error == null) {
                current.error = msg;
            }
            failRemaining(jobs, cursor, msg);
        } finally {
            if (entryBuf != null) MemoryUtil.memFree(entryBuf);
            if (spvCtx != 0L) SPV.spvContextDestroy(spvCtx);
            if (optionsCompact != 0L) Shaderc.shaderc_compile_options_release(optionsCompact);
            if (options != 0L) Shaderc.shaderc_compile_options_release(options);
            if (compiler != 0L) Shaderc.shaderc_compiler_release(compiler);
        }
    }

    private static long createOptions(TargetEnv env, boolean compactQuad) {
        long opts = Shaderc.shaderc_compile_options_initialize();
        if (opts == 0L) {
            return 0L;
        }
        Shaderc.shaderc_compile_options_set_target_env(
            opts, Shaderc.shaderc_target_env_vulkan, env.shadercEnvVersion);
        Shaderc.shaderc_compile_options_set_target_spirv(opts, env.shadercSpirvVersion);
        Shaderc.shaderc_compile_options_set_optimization_level(
            opts, Shaderc.shaderc_optimization_level_performance);
        Shaderc.shaderc_compile_options_set_suppress_warnings(opts);
        if (compactQuad) {
            Shaderc.shaderc_compile_options_add_macro_definition(opts, MACRO_COMPACT_QUAD, "1");
        }
        return opts;
    }

    private static void failRemaining(List<ShaderJob> jobs, AtomicInteger cursor, String msg) {
        int n = jobs.size();
        while (true) {
            int idx = cursor.getAndIncrement();
            if (idx >= n) break;
            jobs.get(idx).error = msg;
        }
    }

    private static void compileOne(
        long compiler, long options, long spvCtx, ByteBuffer entryBuf, ShaderJob job, Path cacheDir
    ) {
        int kind = switch (job.stage) {
            case VERTEX -> Shaderc.shaderc_glsl_vertex_shader;
            case FRAGMENT -> Shaderc.shaderc_glsl_fragment_shader;
        };
        ByteBuffer srcBuf = null;
        ByteBuffer fileBuf = null;
        long result = 0L;
        try {
            srcBuf = MemoryUtil.memAlloc(Math.max(1, job.glslUtf8.length));
            srcBuf.put(job.glslUtf8).flip();
            fileBuf = MemoryUtil.memUTF8(job.label, true);

            result = Shaderc.nshaderc_compile_into_spv(
                compiler,
                MemoryUtil.memAddress(srcBuf),
                job.glslUtf8.length,
                kind,
                MemoryUtil.memAddress(fileBuf),
                MemoryUtil.memAddress(entryBuf),
                options);
            if (result == 0L) {
                job.error = "shaderc_compile_into_spv returned NULL";
                return;
            }
            int status = Shaderc.shaderc_result_get_compilation_status(result);
            if (status != Shaderc.shaderc_compilation_status_success) {
                String msg = Shaderc.shaderc_result_get_error_message(result);
                job.error = (msg != null && !msg.isBlank())
                    ? msg.trim()
                    : ("shaderc status " + status);
                return;
            }
            long len = Shaderc.shaderc_result_get_length(result);
            if (len < MIN_SPIRV_BYTES || len > MAX_SPIRV_BYTES || (len & 3L) != 0L) {
                job.error = "shaderc emitted invalid SPIR-V length: " + len;
                return;
            }
            ByteBuffer outBuf = Shaderc.shaderc_result_get_bytes(result, len);
            if (outBuf == null) {
                job.error = "shaderc_result_get_bytes returned NULL";
                return;
            }
            outBuf.order(ByteOrder.LITTLE_ENDIAN);
            byte[] spv = new byte[(int) len];
            outBuf.get(0, spv);
            String hdrErr = checkSpirvHeader(spv);
            if (hdrErr != null) {
                job.error = hdrErr;
                return;
            }
            String valErr = validateNative(spvCtx, outBuf.asIntBuffer());
            if (valErr != null) {
                job.error = "SPIR-V validation failed: " + valErr;
                return;
            }
            job.spv = spv;
            if (cacheDir != null) {
                writeCacheAtomic(cacheDir, job.key, spv);
            }
        } catch (VirtualMachineError err) {
            job.error = err.getClass().getSimpleName() + ": " + err.getMessage();
            throw err;
        } catch (RuntimeException | Error ex) {
            job.error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
        } finally {
            if (result != 0L) Shaderc.shaderc_result_release(result);
            if (fileBuf != null) MemoryUtil.memFree(fileBuf);
            if (srcBuf != null) MemoryUtil.memFree(srcBuf);
        }
    }

    private static String validateNative(long spvCtx, IntBuffer words) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pDiag = stack.callocPointer(1);
            int rc = SPV.spvValidateBinary(spvCtx, words, pDiag);
            long diagAddr = pDiag.get(0);
            SPVDiagnostic diag = SPVDiagnostic.createSafe(diagAddr);
            try {
                if (rc == SPV.SPV_SUCCESS) {
                    return null;
                }
                if (diag != null) {
                    String msg = diag.errorString();
                    SPVPosition pos = diag.position$();
                    String where = diag.isTextSource()
                        ? ("line " + pos.line() + ":" + pos.column())
                        : ("word " + pos.index());
                    return "rc=" + rc + " (" + where + "): " + (msg != null ? msg : "unknown error");
                }
                return "rc=" + rc;
            } finally {
                if (diag != null) {
                    SPV.spvDiagnosticDestroy(diag);
                }
            }
        }
    }

    private static Path cachePath(Path cacheDir, String hexKey) {
        return cacheDir.resolve(hexKey.substring(0, 2)).resolve(hexKey + ".spv");
    }

    private static void runParallel(int workers, String prefix, Runnable task) {
        if (workers <= 1) {
            task.run();
            return;
        }
        Thread[] threads = new Thread[workers];
        for (int w = 0; w < workers; w++) {
            Thread t = new Thread(task, prefix + THREAD_SEQ.incrementAndGet());
            t.setDaemon(true);
            t.start();
            threads[w] = t;
        }
        boolean interrupted = false;
        for (Thread t : threads) {
            while (true) {
                try {
                    t.join();
                    break;
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static byte[] readCache(Path cacheDir, String hexKey) {
        Path p = cachePath(cacheDir, hexKey);
        try (FileChannel ch = FileChannel.open(p, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long sz = ch.size();
            if (sz < MIN_SPIRV_BYTES || sz > MAX_SPIRV_BYTES || (sz & 3L) != 0L) {
                return null;
            }
            byte[] bytes = new byte[(int) sz];
            ByteBuffer bb = ByteBuffer.wrap(bytes);
            while (bb.hasRemaining()) {
                if (ch.read(bb) < 0) {
                    return null;
                }
            }
            if (checkSpirvHeader(bytes) != null) {
                return null;
            }
            return bytes;
        } catch (IOException ex) {
            return null;
        }
    }

    private static void writeCacheAtomic(Path cacheDir, String hexKey, byte[] spv) {
        Path dst = cachePath(cacheDir, hexKey);
        Path dir = dst.getParent();
        Path tmp = null;
        try {
            if (dir != null) {
                Files.createDirectories(dir);
            }
            String tmpName = hexKey + "." + ProcessHandle.current().pid()
                + "." + Thread.currentThread().threadId()
                + "." + System.nanoTime() + ".tmp";
            tmp = (dir != null ? dir : cacheDir).resolve(tmpName);
            Files.write(tmp, spv);
            try {
                Files.move(tmp, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
        } catch (IOException ex) {
            if (LOGGED_CACHE_WARN.compareAndSet(false, true)) {
                System.err.println("[bloodstream-zip] WARN: could not write SPIR-V cache entry: " + ex.getMessage());
            }
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best-effort cleanup of abandoned temp file.
                }
            }
        }
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable in java.base", ex);
        }
    }

    private static String hashKey(
        MessageDigest md, TargetEnv env, ShaderType stage, String entryPoint, byte[] glslUtf8, boolean compactQuad
    ) {
        md.reset();
        md.update(CACHE_SCHEMA.getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(env.tag.getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(stage.name().getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update((byte) Shaderc.shaderc_optimization_level_performance);
        md.update((byte) 0);
        md.update(compactQuad ? (byte) 1 : (byte) 0);
        md.update((byte) 0);
        md.update(entryPoint.getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(glslUtf8);
        return HEX.formatHex(md.digest());
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }
}