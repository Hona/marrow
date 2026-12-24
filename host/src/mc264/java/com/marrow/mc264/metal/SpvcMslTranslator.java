package com.marrow.mc264.metal;

import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Objects;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.spvc.Spv;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcMslResourceBinding;

/**
 * Translates Renderpearl {@link SpvModule} SPIR-V bytecode into Metal Shading Language (MSL 3.0)
 * using Mojang's bundled {@code lwjgl-spvc} (SPIRV-Cross) library.
 */
public final class SpvcMslTranslator {
    /** Packed MSL 3.0.0 version: {@code (major * 10000) + (minor * 100) + patch}. */
    public static final int MSL_VERSION_3_0 = 30_000;

    /** Translated MSL source and its SPIRV-Cross cleansed entry-point symbol name. */
    public record TranslatedMsl(String source, String entryPoint) {}

    private SpvcMslTranslator() {}

    /** Translates {@code module} to macOS MSL 3.0, throwing {@link IllegalStateException} on failure. */
    public static TranslatedMsl translate(SpvModule module) {
        Objects.requireNonNull(module, "module");
        return translate(module.spv(), module.type(), module.entryPoint(), module.name());
    }

    /** Translates raw little-endian SPIR-V bytes to macOS MSL 3.0. */
    public static TranslatedMsl translate(ByteBuffer spvBytes, ShaderType stage, String entryPoint, String label) {
        Objects.requireNonNull(spvBytes, "spvBytes");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(entryPoint, "entryPoint");
        int rem = spvBytes.remaining();
        if (rem < 20 || (rem & 3) != 0) {
            throw new IllegalArgumentException("Invalid SPIR-V byte length " + rem + " for " + label);
        }
        int wordCount = rem >>> 2;
        IntBuffer words = MemoryUtil.memAllocInt(wordCount);
        long ctx = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer dup = spvBytes.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < wordCount; i++) {
                words.put(i, dup.getInt());
            }
            PointerBuffer pCtx = stack.mallocPointer(1);
            check(0L, Spvc.spvc_context_create(pCtx), "spvc_context_create", label);
            ctx = pCtx.get(0);

            PointerBuffer pIr = stack.mallocPointer(1);
            check(ctx, Spvc.spvc_context_parse_spirv(ctx, words, wordCount, pIr), "spvc_context_parse_spirv", label);

            PointerBuffer pComp = stack.mallocPointer(1);
            check(ctx, Spvc.spvc_context_create_compiler(
                ctx, Spvc.SPVC_BACKEND_MSL, pIr.get(0), Spvc.SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, pComp),
                "spvc_context_create_compiler", label);
            long comp = pComp.get(0);

            PointerBuffer pOpts = stack.mallocPointer(1);
            check(ctx, Spvc.spvc_compiler_create_compiler_options(comp, pOpts), "spvc_compiler_create_compiler_options", label);
            long opts = pOpts.get(0);
            check(ctx, Spvc.spvc_compiler_options_set_uint(opts, Spvc.SPVC_COMPILER_OPTION_MSL_PLATFORM, Spvc.SPVC_MSL_PLATFORM_MACOS),
                "set MSL platform", label);
            check(ctx, Spvc.spvc_compiler_options_set_uint(opts, Spvc.SPVC_COMPILER_OPTION_MSL_VERSION, MSL_VERSION_3_0),
                "set MSL version", label);
            check(ctx, Spvc.spvc_compiler_options_set_bool(opts, Spvc.SPVC_COMPILER_OPTION_MSL_ENABLE_DECORATION_BINDING, true),
                "set MSL decoration binding", label);
            check(ctx, Spvc.spvc_compiler_options_set_bool(opts, Spvc.SPVC_COMPILER_OPTION_MSL_TEXTURE_BUFFER_NATIVE, true),
                "set MSL native texture buffer", label);
            if (stage == ShaderType.VERTEX) {
                check(ctx, Spvc.spvc_compiler_options_set_bool(opts, Spvc.SPVC_COMPILER_OPTION_FLIP_VERTEX_Y, true),
                    "set flip vertex Y", label);
            }
            check(ctx, Spvc.spvc_compiler_install_compiler_options(comp, opts), "install compiler options", label);

            int execModel = stage == ShaderType.VERTEX ? Spv.SpvExecutionModelVertex : Spv.SpvExecutionModelFragment;
            SpvcMslResourceBinding pcBind = SpvcMslResourceBinding.calloc(stack);
            Spvc.spvc_msl_resource_binding_init(pcBind);
            pcBind.stage(execModel)
                .desc_set(Spvc.SPVC_MSL_PUSH_CONSTANT_DESC_SET)
                .binding(Spvc.SPVC_MSL_PUSH_CONSTANT_BINDING)
                .msl_buffer(30);
            check(ctx, Spvc.spvc_compiler_msl_add_resource_binding(comp, pcBind), "bind push constants to slot 30", label);

            PointerBuffer pMsl = stack.mallocPointer(1);
            check(ctx, Spvc.spvc_compiler_compile(comp, pMsl), "spvc_compiler_compile", label);
            String msl = pMsl.getStringUTF8(0);
            String cleansed = Spvc.spvc_compiler_get_cleansed_entry_point_name(comp, entryPoint, execModel);
            if (cleansed == null || cleansed.isEmpty()) {
                cleansed = "main".equals(entryPoint) ? "main0" : entryPoint;
            }
            return new TranslatedMsl(msl, cleansed);
        } finally {
            if (ctx != 0L) {
                Spvc.spvc_context_destroy(ctx);
            }
            MemoryUtil.memFree(words);
        }
    }

    private static void check(long ctx, int rc, String step, String label) {
        if (rc == Spvc.SPVC_SUCCESS) return;
        String detail = ctx != 0L ? Spvc.spvc_context_get_last_error_string(ctx) : "";
        throw new IllegalStateException("SPIRV-Cross " + step + " failed (" + rc + ") for " + label
            + (detail != null && !detail.isEmpty() ? ": " + detail : ""));
    }
}