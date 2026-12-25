package com.marrow.mc264;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;

/**
 * The pipelines of one group of passes: all read the same uniform block and some textures. They
 * compile on the game's worker threads, so the first frame that needs them does not wait.
 */
final class Passes implements AutoCloseable {
    private final String group;
    private final String ubo;
    private final List<Pass> passes = new ArrayList<>();
    private int ready;
    private boolean failed;

    /**
     * @param group the name of the group in the game's log
     * @param ubo the name of the uniform block
     */
    Passes(String group, String ubo) {
        this.group = group;
        this.ubo = ubo;
    }

    /**
     * Starts to compile one pass. Its pipeline is there once {@link #ready} says so.
     *
     * @param add adds to the target, with one strip of four corners for each instance; else replaces it
     * @param define a number for the shader, such as {@code STEP}, or {@code null}
     */
    Pass compile(
        String name, RenderPassLayout layout, String vertex, String fragment, boolean add, String define, int value, String... textures
    ) {
        Identifier id = Identifier.fromNamespaceAndPath("marrow", group + "/" + name);
        BindGroupLayout.Builder inputs = BindGroupLayout.builder().withUniform(ubo, UniformType.UNIFORM_BUFFER);
        for (String texture : textures) {
            inputs.withUniform(texture, UniformType.COMBINED_IMAGE_SAMPLER);
        }
        RenderPipeline.Builder builder = RenderPipeline.builder()
            .withLocation(id)
            .withVertexShader(id)
            .withFragmentShader(id)
            .withBindGroupLayout(inputs.build())
            .withPrimitiveTopology(add ? PrimitiveTopology.TRIANGLE_STRIP : PrimitiveTopology.TRIANGLES)
            .withCull(false);
        if (define != null) {
            builder.withShaderDefine(define, value);
        }
        for (int i = 0; i < layout.attachmentFormats().size(); i++) {
            builder.withColorTargetState(i, add ? new ColorTargetState(BlendFunction.ADDITIVE) : ColorTargetState.DEFAULT);
        }
        Map<ShaderType, String> code = Map.of(ShaderType.VERTEX, vertex, ShaderType.FRAGMENT, fragment);
        return addPending(name, RenderSystem.getPipelineBuilder()
            .compilePipeline(builder.build(), layout.subpass(0), new Source(code), Util.backgroundExecutor()));
    }

    /** Registers an already-started pipeline compile so {@link #ready} and {@link #close} own it. */
    Pass addPending(String name, CompletableFuture<CompiledRenderPipeline.Pending> pending) {
        Pass pass = new Pass(name, pending);
        passes.add(pass);
        return pass;
    }

    int size() {
        return passes.size();
    }

    /**
     * Returns {@code true} when all pipelines are there. Until then each call finishes at most one.
     *
     * @throws IllegalStateException if a shader does not compile
     */
    boolean ready() {
        if (ready < passes.size()) {
            Pass pass = passes.get(ready);
            if (!pass.pending.isDone()) {
                return false;
            }
            pass.pipeline = pass.pending.join().finishCompile();
            if (pass.pipeline == null) {
                throw new IllegalStateException("Shader " + group + "/" + pass.name + " did not compile; the game's log says why");
            }
            ready++;
        }
        return ready == passes.size();
    }

    /**
     * Same as {@link #ready}, for a group that the others can do without: if one of its shaders does not
     * compile, that is logged once and the group is never ready.
     */
    boolean readyIfItCompiles() {
        if (failed) {
            return false;
        }
        try {
            return ready();
        } catch (RuntimeException e) {
            failed = true;
            System.err.println("[Marrow] WARN: LIGHT_OPTIONS_OFF: lights with options are not drawn: " + e);
            return false;
        }
    }

    static GpuSampler sampler(FilterMode mode) {
        return RenderSystem.getSamplerCache().getClampToEdge(mode);
    }

    @Override
    public void close() {
        for (Pass pass : passes) {
            try {
                if (pass.pipeline != null) {
                    pass.pipeline.close();
                    pass.pipeline = null;
                } else {
                    // Join on the render thread so eagerly built Vulkan/Metal pipelines are closed and
                    // no worker is still compiling after device teardown begins.
                    CompiledRenderPipeline.Pending pending = pass.pending.join();
                    if (pending != null) {
                        CompiledRenderPipeline compiled = pending.finishCompile();
                        if (compiled != null) {
                            compiled.close();
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                // Best-effort teardown when one shader failed to compile.
            }
        }
        passes.clear();
        ready = 0;
        failed = false;
    }

    /** One pass and, once it is compiled, its pipeline. */
    static final class Pass {
        private final String name;
        private final CompletableFuture<CompiledRenderPipeline.Pending> pending;
        CompiledRenderPipeline pipeline;

        private Pass(String name, CompletableFuture<CompiledRenderPipeline.Pending> pending) {
            this.name = name;
            this.pending = pending;
        }
    }

    /** A texture to draw on and to read, and the view of it. */
    static final class Target implements AutoCloseable {
        final GpuTexture texture;
        final GpuTextureView view;
        final int width;
        final int height;

        Target(String name, GpuFormat format, int width, int height) {
            this(name, format, width, height, true);
        }

        Target(String name, GpuFormat format, int width, int height, boolean renderAttachment) {
            GpuDevice device = RenderSystem.getDevice();
            int usage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING
                | (renderAttachment ? GpuTexture.USAGE_RENDER_ATTACHMENT : 0);
            this.width = width;
            this.height = height;
            texture = device.createTexture("Marrow " + name, usage, format, width, height, 1, 1);
            view = device.createTextureView(texture);
        }

        @Override
        public void close() {
            view.close();
            texture.close();
        }
    }

    private record Source(Map<ShaderType, String> code) implements ShaderSource {
        @Override
        public String getShader(Identifier id, ShaderType type) {
            return code.get(type);
        }

        @Override
        public CachedIncludeSource getInclude(Identifier id) {
            return null;
        }

        @Override
        public void close() {}
    }
}
