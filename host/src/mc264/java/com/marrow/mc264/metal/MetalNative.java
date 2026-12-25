package com.marrow.mc264.metal;

import com.mojang.renderpearl.api.GpuFormat;
import java.lang.foreign.AddressLayout;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import org.lwjgl.system.MemoryUtil;

/**
 * JDK 25 FFM bindings for {@code libmarrow_metal.dylib} ({@code packages/engine/sys/c/metal_dispatch.h}).
 * Bound once into {@link Arena#global()} so the native library stays mapped for the JVM lifetime
 * (never {@code dlclose}d), with {@code static final} {@link MethodHandle}s in a lazy holder so
 * HotSpot C2 constant-folds every downcall and {@link Linker.Option#critical(boolean)} skips
 * thread-state transitions on fast, non-blocking, non-upcalling render-thread calls.
 */
public final class MetalNative {
    public static final int OK = 0;
    public static final int ERR_UNSUPPORTED = -6;
    public static final int ERR_OUT_OF_MEMORY = -11;
    public static final int VBO_SLOT_BASE = 16;

    private static final ValueLayout.OfInt I32 = ValueLayout.JAVA_INT;
    private static final ValueLayout.OfLong I64 = ValueLayout.JAVA_LONG;
    private static final ValueLayout.OfFloat F32 = ValueLayout.JAVA_FLOAT;
    private static final ValueLayout.OfDouble F64 = ValueLayout.JAVA_DOUBLE;
    private static final AddressLayout PTR = ValueLayout.ADDRESS;
    private static final int SCRATCH_BYTES = 256;

    private static final class Scratch {
        final MemorySegment seg = Arena.ofAuto().allocate(SCRATCH_BYTES, 8);
        final MemorySegment out = seg.asSlice(32, 8);
        final ByteBuffer bb = seg.asByteBuffer();
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static volatile Path pendingLibPath;
    private static volatile Path loadedLibPath;
    private static volatile MetalNative instance;

    private static final class Handles {
        private static final Linker LK = Linker.nativeLinker();
        private static final Linker.Option CRIT = Linker.Option.critical(false);
        private static final SymbolLookup SYM = openLibrary();

        // Lifecycle and queries.
        static final MethodHandle INIT = fn("msys_mtl_init", FunctionDescriptor.of(I32));
        static final MethodHandle SHUTDOWN = fn("msys_mtl_shutdown", FunctionDescriptor.ofVoid());
        static final MethodHandle READY = crit("msys_mtl_ready", FunctionDescriptor.of(I32));
        static final MethodHandle DEVICE_NAME = fn("msys_mtl_device_name", FunctionDescriptor.of(I32, PTR, I64));
        static final MethodHandle FEATURES_MASK = crit("msys_mtl_features_mask", FunctionDescriptor.of(I32));
        static final MethodHandle MAX_TEX_SIZE = crit("msys_mtl_max_texture_size", FunctionDescriptor.of(I32));
        static final MethodHandle MAX_BUF_LEN = crit("msys_mtl_max_buffer_length", FunctionDescriptor.of(I64));
        static final MethodHandle MIN_UBO_ALIGN = crit("msys_mtl_min_uniform_alignment", FunctionDescriptor.of(I32));
        static final MethodHandle LIVE_COUNT = crit("msys_mtl_live_handle_count", FunctionDescriptor.of(I64));
        static final MethodHandle MEMORY_INFO = optFn("msys_mtl_memory_info", FunctionDescriptor.of(I32, PTR, PTR, PTR));
        static final MethodHandle LAST_ERR = fn("msys_mtl_last_error", FunctionDescriptor.of(I32, PTR, I64));

        // Buffers.
        static final MethodHandle CREATE_BUF = fn("msys_mtl_create_buffer", FunctionDescriptor.of(I32, I32, I64, PTR));
        static final MethodHandle DESTROY_BUF = fn("msys_mtl_destroy_buffer", FunctionDescriptor.of(I32, I64));
        static final MethodHandle WRITE_BUF = fn("msys_mtl_write_buffer", FunctionDescriptor.of(I32, I64, I64, PTR, I64));
        static final MethodHandle READ_BUF = fn("msys_mtl_read_buffer", FunctionDescriptor.of(I32, I64, I64, PTR, I64));
        static final MethodHandle COPY_BUF = fn("msys_mtl_copy_buffer", FunctionDescriptor.of(I32, I64, I64, I64, I64, I64));
        static final MethodHandle BUF_CONTENTS = crit("msys_mtl_buffer_contents", FunctionDescriptor.of(PTR, I64));

        // Textures, views, samplers, clears, and copies.
        static final MethodHandle CREATE_TEX = fn("msys_mtl_create_texture", FunctionDescriptor.of(I32, PTR, PTR));
        static final MethodHandle DESTROY_TEX = fn("msys_mtl_destroy_texture", FunctionDescriptor.of(I32, I64));
        static final MethodHandle CREATE_VIEW = fn("msys_mtl_create_texture_view", FunctionDescriptor.of(I32, I64, I32, I32, PTR));
        static final MethodHandle DESTROY_VIEW = fn("msys_mtl_destroy_texture_view", FunctionDescriptor.of(I32, I64));
        static final MethodHandle WRITE_TEX = fn("msys_mtl_write_texture", FunctionDescriptor.of(I32, I64, I32, I32, I32, I32, I32, I32, PTR, I64));
        static final MethodHandle READ_TEX = fn("msys_mtl_read_texture", FunctionDescriptor.of(I32, I64, I32, I32, I32, I32, I32, I32, PTR, I64));
        static final MethodHandle CREATE_SAMP = fn("msys_mtl_create_sampler", FunctionDescriptor.of(I32, PTR, PTR));
        static final MethodHandle DESTROY_SAMP = fn("msys_mtl_destroy_sampler", FunctionDescriptor.of(I32, I64));
        static final MethodHandle CLEAR_COLOR = fn("msys_mtl_clear_color_texture", FunctionDescriptor.of(I32, I64, F32, F32, F32, F32));
        static final MethodHandle CLEAR_DEPTH = fn("msys_mtl_clear_depth_texture", FunctionDescriptor.of(I32, I64, F64));
        static final MethodHandle CLEAR_COLOR_DEPTH = fn("msys_mtl_clear_color_and_depth_textures", FunctionDescriptor.of(I32, I64, F32, F32, F32, F32, I64, F64));
        static final MethodHandle CLEAR_STENCIL = fn("msys_mtl_clear_stencil_texture", FunctionDescriptor.of(I32, I64, I32));
        static final MethodHandle COPY_TEX_TO_BUF = fn("msys_mtl_copy_texture_to_buffer", FunctionDescriptor.of(I32, I64, I64, I64, I32, I32, I32, I32, I32));
        static final MethodHandle COPY_BUF_TO_TEX = fn("msys_mtl_copy_buffer_to_texture", FunctionDescriptor.of(I32, I64, I64, I32, I64, I32, I32, I32, I32, I32, I32));
        static final MethodHandle COPY_TEX_TO_TEX = fn("msys_mtl_copy_texture_to_texture", FunctionDescriptor.of(I32, I64, I64, I32, I32, I32, I32, I32, I32, I32));
        static final MethodHandle GENERATE_MIPMAPS = optFn("msys_mtl_generate_mipmaps", FunctionDescriptor.of(I32, I64));

        // Libraries and pipelines (heavy; never critical).
        static final MethodHandle CREATE_LIB = fn("msys_mtl_create_msl_library", FunctionDescriptor.of(I32, PTR, I64, PTR));
        static final MethodHandle DESTROY_LIB = fn("msys_mtl_destroy_library", FunctionDescriptor.of(I32, I64));
        static final MethodHandle COMPILE_PIPE = fn("msys_mtl_compile_pipeline", FunctionDescriptor.of(I32, PTR, PTR));
        static final MethodHandle COMPILE_PIPE_EX = fn("msys_mtl_compile_pipeline_ex", FunctionDescriptor.of(I32, PTR, PTR, I32, PTR, I32, PTR, PTR));
        static final MethodHandle COMPILE_PIPE_MRT = fn("msys_mtl_compile_pipeline_mrt", FunctionDescriptor.of(I32, PTR, PTR, I32, PTR, I32, PTR, I32, PTR));
        static final MethodHandle SET_PIPE_STENCIL = fn("msys_mtl_set_pipeline_stencil", FunctionDescriptor.of(I32, I64, PTR, PTR));
        static final MethodHandle DESTROY_PIPE = fn("msys_mtl_destroy_pipeline", FunctionDescriptor.of(I32, I64));

        // Render pass recording (hot non-blocking state/draw calls are critical(false)).
        static final MethodHandle BEGIN_PASS = fn("msys_mtl_begin_render_pass", FunctionDescriptor.of(I32, PTR, PTR, I32));
        static final MethodHandle END_PASS = fn("msys_mtl_end_render_pass", FunctionDescriptor.of(I32));
        static final MethodHandle SET_PIPE = crit("msys_mtl_set_pipeline", FunctionDescriptor.of(I32, I64));
        static final MethodHandle SET_DEPTH_BIAS = crit("msys_mtl_set_depth_bias", FunctionDescriptor.of(I32, F32, F32, F32));
        static final MethodHandle SET_UBO = crit("msys_mtl_set_uniform_buffer", FunctionDescriptor.of(I32, I32, I64, I64, I64));
        static final MethodHandle SET_TEXEL_BUF = crit("msys_mtl_set_texel_buffer", FunctionDescriptor.of(I32, I32, I64, I64, I64, I32));
        static final MethodHandle SET_TEX = crit("msys_mtl_set_uniform_texture", FunctionDescriptor.of(I32, I32, I64, I64));
        static final MethodHandle PUSH_CONST = crit("msys_mtl_push_constants", FunctionDescriptor.of(I32, PTR, I64));
        static final MethodHandle SET_VP = crit("msys_mtl_set_viewport", FunctionDescriptor.of(I32, I32, I32, I32, I32));
        static final MethodHandle EN_SCISSOR = crit("msys_mtl_enable_scissor", FunctionDescriptor.of(I32, I32, I32, I32, I32));
        static final MethodHandle DIS_SCISSOR = crit("msys_mtl_disable_scissor", FunctionDescriptor.of(I32));
        static final MethodHandle SET_VBO = crit("msys_mtl_set_vertex_buffer", FunctionDescriptor.of(I32, I32, I64, I64, I64));
        static final MethodHandle SET_IBO = crit("msys_mtl_set_index_buffer", FunctionDescriptor.of(I32, I64, I32));
        static final MethodHandle DRAW = crit("msys_mtl_draw", FunctionDescriptor.of(I32, I32, I32, I32, I32));
        static final MethodHandle DRAW_IDX = crit("msys_mtl_draw_indexed", FunctionDescriptor.of(I32, I32, I32, I32, I32, I32));
        static final MethodHandle MULTI_DRAW = crit("msys_mtl_multi_draw", FunctionDescriptor.of(I32, PTR, I32, I32, I32));
        static final MethodHandle MULTI_DRAW_IDX = crit("msys_mtl_multi_draw_indexed", FunctionDescriptor.of(I32, PTR, I32, I32, I32));
        static final MethodHandle DRAW_IND = crit("msys_mtl_draw_indirect", FunctionDescriptor.of(I32, I64, I64, I64, I32));
        static final MethodHandle DRAW_IDX_IND = crit("msys_mtl_draw_indexed_indirect", FunctionDescriptor.of(I32, I64, I64, I64, I32));

        // Submission, coalesced fences, GPU stats, and presentation.
        // submit, waitFence, configureLayer, and presentLayer may block; never critical.
        static final MethodHandle SUBMIT = fn("msys_mtl_submit", FunctionDescriptor.of(I32));
        static final MethodHandle CUR_SUBMIT_IDX = crit("msys_mtl_current_submit_index", FunctionDescriptor.of(I64));
        static final MethodHandle ACQUIRE_FENCE = crit("msys_mtl_acquire_fence", FunctionDescriptor.of(I64));
        static final MethodHandle SIGNALED_VALUE = crit("msys_mtl_signaled_value", FunctionDescriptor.of(I64));
        static final MethodHandle CREATE_FENCE = crit("msys_mtl_create_fence", FunctionDescriptor.of(I32, PTR));
        static final MethodHandle WAIT_FENCE = fn("msys_mtl_wait_fence", FunctionDescriptor.of(I32, I64, I64, PTR));
        static final MethodHandle DESTROY_FENCE = crit("msys_mtl_destroy_fence", FunctionDescriptor.of(I32, I64));
        static final MethodHandle RESET_GPU_STATS = fn("msys_mtl_reset_gpu_stats", FunctionDescriptor.ofVoid());
        static final MethodHandle CFG_LAYER = fn("msys_mtl_configure_layer", FunctionDescriptor.of(I32, PTR, I32, I32, I32));
        static final MethodHandle PRESENT_LAYER = fn("msys_mtl_present_layer", FunctionDescriptor.of(I32, PTR, I64));
        static final MethodHandle REPLAY_MRHI = fn("msys_mtl_replay_mrhi", FunctionDescriptor.of(I32, PTR, I64, PTR));

        @SuppressWarnings("restricted")
        private static SymbolLookup openLibrary() {
            Path p = pendingLibPath;
            if (p == null) {
                throw new IllegalStateException("MetalNative.load(Path) must be called before invoking native handles");
            }
            return SymbolLookup.libraryLookup(p, Arena.global());
        }

        @SuppressWarnings("restricted")
        private static MethodHandle fn(String name, FunctionDescriptor fd) {
            MemorySegment addr = SYM.find(name).orElseThrow(() -> new UnsatisfiedLinkError("Missing symbol: " + name));
            return LK.downcallHandle(addr, fd);
        }

        @SuppressWarnings("restricted")
        private static MethodHandle optFn(String name, FunctionDescriptor fd) {
            return SYM.find(name).map(addr -> LK.downcallHandle(addr, fd)).orElse(null);
        }

        @SuppressWarnings("restricted")
        private static MethodHandle crit(String name, FunctionDescriptor fd) {
            MemorySegment addr = SYM.find(name).orElseThrow(() -> new UnsatisfiedLinkError("Missing symbol: " + name));
            return LK.downcallHandle(addr, fd, CRIT);
        }
    }

    private MetalNative() {}

    /** Loads {@code libmarrow_metal.dylib} once from {@code path} into {@link Arena#global()}. */
    public static synchronized MetalNative load(Path path) {
        Objects.requireNonNull(path, "path");
        Path abs = path.toAbsolutePath().normalize();
        MetalNative existing = instance;
        if (existing != null) {
            if (!abs.equals(loadedLibPath)) {
                throw new IllegalStateException(
                    "libmarrow_metal.dylib already loaded from " + loadedLibPath + "; cannot reload from " + abs);
            }
            return existing;
        }
        pendingLibPath = abs;
        Objects.requireNonNull(Handles.INIT, "msys_mtl_init");
        loadedLibPath = abs;
        MetalNative created = new MetalNative();
        instance = created;
        return created;
    }

    /** Returns the already-loaded {@link MetalNative} instance, or {@code null} if not loaded. */
    public static MetalNative loadedInstance() {
        return instance;
    }

    /** Maps a Renderpearl {@link GpuFormat} to {@code MsysMtlFormat} (0 when unsupported). */
    public static int mapFormat(GpuFormat fmt) {
        if (fmt == null) return 0;
        return switch (fmt) {
            case R8_UNORM -> 1;
            case RG8_UNORM -> 2;
            case RGBA8_UNORM -> 3;
            case R16_FLOAT -> 5;
            case RG16_FLOAT -> 6;
            case RGBA16_FLOAT -> 7;
            case R32_FLOAT -> 8;
            case RG32_FLOAT -> 9;
            case RGBA32_FLOAT -> 10;
            case R32_UINT -> 11;
            case RGBA32_UINT -> 12;
            case RGB10A2_UNORM -> 13;
            case RG11B10_FLOAT -> 14;
            case D16_UNORM -> 15;
            case D32_FLOAT -> 16;
            case D32_FLOAT_S8_UINT -> 17;
            case D24_UNORM_S8_UINT -> 18;
            case S8_UINT -> 19;
            case R32_SINT -> 20;
            case RG32_UINT -> 21;
            case RG32_SINT -> 22;
            case RGBA32_SINT -> 23;
            case RGBA16_UINT -> 24;
            case RGBA16_SINT -> 25;
            case RGBA8_UINT -> 26;
            case RGBA8_SINT -> 27;
            case R16_UINT -> 28;
            case R16_SINT -> 29;
            case RG16_UINT -> 30;
            case RG16_SINT -> 31;
            case R8_UINT -> 32;
            case R8_SINT -> 33;
            case R8_SNORM -> 34;
            case RG8_SNORM -> 35;
            case RGBA8_SNORM -> 36;
            case R16_UNORM -> 37;
            case R16_SNORM -> 38;
            case RG16_UNORM -> 39;
            case RG16_SNORM -> 40;
            case RGBA16_UNORM -> 41;
            case RGBA16_SNORM -> 42;
            case RG8_UINT -> 43;
            case RG8_SINT -> 44;
            case RGB10A2_UINT -> 45;
            default -> 0;
        };
    }

    public void init() { try { check((int) Handles.INIT.invokeExact(), "msys_mtl_init"); } catch (Throwable t) { throw wrap(t); } }
    public void shutdown() { try { Handles.SHUTDOWN.invokeExact(); } catch (Throwable t) { throw wrap(t); } }
    public boolean isReady() { try { return (int) Handles.READY.invokeExact() != 0; } catch (Throwable t) { throw wrap(t); } }
    public int featuresMask() { try { return (int) Handles.FEATURES_MASK.invokeExact(); } catch (Throwable t) { throw wrap(t); } }
    public int maxTextureSize() { try { return (int) Handles.MAX_TEX_SIZE.invokeExact(); } catch (Throwable t) { throw wrap(t); } }
    public long maxBufferLength() { try { return (long) Handles.MAX_BUF_LEN.invokeExact(); } catch (Throwable t) { throw wrap(t); } }
    public int minUniformAlignment() { try { return (int) Handles.MIN_UBO_ALIGN.invokeExact(); } catch (Throwable t) { throw wrap(t); } }
    public long liveHandleCount() { try { return (long) Handles.LIVE_COUNT.invokeExact(); } catch (Throwable t) { throw wrap(t); } }

    /**
     * Queries Metal device memory into {@code out3 = [budgetBytes, usedBytes, flags]}.
     * Returns {@code false} (and zeroes {@code out3}) on older dylibs without
     * {@code msys_mtl_memory_info} or when the device is not ready.
     */
    public boolean queryMemoryInfo(long[] out3) {
        if (out3 == null || out3.length < 3) {
            return false;
        }
        out3[0] = 0L;
        out3[1] = 0L;
        out3[2] = 0L;
        MethodHandle mh = Handles.MEMORY_INFO;
        if (mh == null) {
            return false;
        }
        try {
            MemorySegment seg = SCRATCH.get().seg;
            MemorySegment pBudget = seg.asSlice(0, 8);
            MemorySegment pUsed = seg.asSlice(8, 8);
            MemorySegment pFlags = seg.asSlice(16, 4);
            int rc = (int) mh.invokeExact(pBudget, pUsed, pFlags);
            if (rc != OK) {
                return false;
            }
            out3[0] = seg.get(I64, 0);
            out3[1] = seg.get(I64, 8);
            out3[2] = seg.get(I32, 16) & 0xFFFF_FFFFL;
            return true;
        } catch (Throwable t) {
            throw wrap(t);
        }
    }

    public String deviceName() { return readStr(Handles.DEVICE_NAME, 256); }
    public String lastError() { return readStr(Handles.LAST_ERR, 512); }

    public long createBuffer(int usage, long size) {
        try {
            MemorySegment out = SCRATCH.get().seg;
            check((int) Handles.CREATE_BUF.invokeExact(usage, size, out), "create_buffer");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyBuffer(long id) { try { check((int) Handles.DESTROY_BUF.invokeExact(id), "destroy_buffer"); } catch (Throwable t) { throw wrap(t); } }
    public void writeBuffer(long id, long off, ByteBuffer data) {
        int rem = data.remaining();
        if (rem == 0) return;
        try {
            if (rem <= SCRATCH_BYTES) {
                Scratch sc = SCRATCH.get();
                sc.bb.put(0, data, data.position(), rem);
                check((int) Handles.WRITE_BUF.invokeExact(id, off, sc.seg, (long) rem), "write_buffer");
            } else if (data.isDirect()) {
                check((int) Handles.WRITE_BUF.invokeExact(id, off, MemorySegment.ofBuffer(data), (long) rem), "write_buffer");
            } else {
                try (Arena a = Arena.ofConfined()) {
                    check((int) Handles.WRITE_BUF.invokeExact(id, off, toNative(a, data), (long) rem), "write_buffer");
                }
            }
        } catch (Throwable t) { throw wrap(t); }
    }
    public void readBuffer(long id, long off, MemorySegment dst, long len) {
        try { check((int) Handles.READ_BUF.invokeExact(id, off, dst, len), "read_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void copyBuffer(long src, long srcOff, long dst, long dstOff, long len) {
        try { check((int) Handles.COPY_BUF.invokeExact(src, srcOff, dst, dstOff, len), "copy_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    /** Returns the cached shared-memory {@link MemorySegment} spanning {@code [0, size)} for buffer {@code id}. */
    @SuppressWarnings("restricted")
    public MemorySegment bufferSegment(long id, long size) {
        try {
            MemorySegment base = (MemorySegment) Handles.BUF_CONTENTS.invokeExact(id);
            if (base.address() == 0L) throw new IllegalStateException("msys_mtl_buffer_contents returned NULL for " + id);
            return base.reinterpret(size);
        } catch (Throwable t) { throw wrap(t); }
    }
    public ByteBuffer mapBuffer(long id, long off, long len) {
        return bufferSegment(id, off + len).asSlice(off, len).asByteBuffer().order(ByteOrder.nativeOrder());
    }

    public long createTexture(int usage, int fmt, int w, int h, int layers, int mips) {
        try {
            Scratch sc = SCRATCH.get();
            MemorySegment d = sc.seg;
            d.set(I32, 0, usage); d.set(I32, 4, fmt); d.set(I32, 8, w);
            d.set(I32, 12, h); d.set(I32, 16, layers); d.set(I32, 20, mips);
            check((int) Handles.CREATE_TEX.invokeExact(d, sc.out), "create_texture");
            return sc.out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyTexture(long id) { try { check((int) Handles.DESTROY_TEX.invokeExact(id), "destroy_texture"); } catch (Throwable t) { throw wrap(t); } }
    public long createTextureView(long texId, int baseMip, int mipLevels) {
        try {
            MemorySegment out = SCRATCH.get().seg;
            check((int) Handles.CREATE_VIEW.invokeExact(texId, baseMip, mipLevels, out), "create_texture_view");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyTextureView(long id) { try { check((int) Handles.DESTROY_VIEW.invokeExact(id), "destroy_texture_view"); } catch (Throwable t) { throw wrap(t); } }
    public void writeTexture(long texId, int mip, int layer, int x, int y, int w, int h, ByteBuffer data) {
        int rem = data.remaining();
        try {
            if (data.isDirect()) {
                check((int) Handles.WRITE_TEX.invokeExact(texId, mip, layer, x, y, w, h, MemorySegment.ofBuffer(data), (long) rem), "write_texture");
            } else {
                try (Arena a = Arena.ofConfined()) {
                    check((int) Handles.WRITE_TEX.invokeExact(texId, mip, layer, x, y, w, h, toNative(a, data), (long) rem), "write_texture");
                }
            }
        } catch (Throwable t) { throw wrap(t); }
    }
    public void readTexture(long texId, int mip, int layer, int x, int y, int w, int h, MemorySegment out, long cap) {
        try { check((int) Handles.READ_TEX.invokeExact(texId, mip, layer, x, y, w, h, out, cap), "read_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void clearColorTexture(long texId, float r, float g, float b, float a) {
        try { check((int) Handles.CLEAR_COLOR.invokeExact(texId, r, g, b, a), "clear_color_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void clearDepthTexture(long texId, double depth) {
        try { check((int) Handles.CLEAR_DEPTH.invokeExact(texId, depth), "clear_depth_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void clearColorAndDepthTextures(long colorTexId, float r, float g, float b, float a, long depthTexId, double depth) {
        try {
            check((int) Handles.CLEAR_COLOR_DEPTH.invokeExact(colorTexId, r, g, b, a, depthTexId, depth), "clear_color_and_depth_textures");
        } catch (Throwable t) { throw wrap(t); }
    }
    public void clearStencilTexture(long texId, int stencil) {
        try { check((int) Handles.CLEAR_STENCIL.invokeExact(texId, stencil), "clear_stencil_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void copyTextureToBuffer(long texId, long bufId, long bufOff, int mip, int x, int y, int w, int h) {
        try { check((int) Handles.COPY_TEX_TO_BUF.invokeExact(texId, bufId, bufOff, mip, x, y, w, h), "copy_texture_to_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void copyBufferToTexture(long bufId, long bufOff, int rowBytes, long texId, int mip, int layer, int x, int y, int w, int h) {
        try { check((int) Handles.COPY_BUF_TO_TEX.invokeExact(bufId, bufOff, rowBytes, texId, mip, layer, x, y, w, h), "copy_buffer_to_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void copyTextureToTexture(long srcId, long dstId, int mip, int sx, int sy, int dx, int dy, int w, int h) {
        try { check((int) Handles.COPY_TEX_TO_TEX.invokeExact(srcId, dstId, mip, sx, sy, dx, dy, w, h), "copy_texture_to_texture"); } catch (Throwable t) { throw wrap(t); }
    }

    /**
     * Generates the full mip chain of {@code texId} on the Metal blit encoder.
     * Returns {@code false} on older dylibs without {@code msys_mtl_generate_mipmaps} or when the
     * pixel format does not support hardware mipmap generation. Throws on real errors such as an
     * active render pass or invalid handle.
     */
    public boolean tryGenerateMipmaps(long texId) {
        MethodHandle mh = Handles.GENERATE_MIPMAPS;
        if (mh == null) {
            return false;
        }
        try {
            int rc = (int) mh.invokeExact(texId);
            if (rc == ERR_UNSUPPORTED) {
                return false;
            }
            check(rc, "generate_mipmaps");
            return true;
        } catch (Throwable t) {
            throw wrap(t);
        }
    }

    public long createSampler(int addrU, int addrV, int minF, int magF, int maxAniso, boolean hasMaxLod, float maxLod) {
        try {
            Scratch sc = SCRATCH.get();
            MemorySegment d = sc.seg;
            d.set(I32, 0, addrU); d.set(I32, 4, addrV); d.set(I32, 8, minF); d.set(I32, 12, magF);
            d.set(I32, 16, maxAniso); d.set(I32, 20, hasMaxLod ? 1 : 0); d.set(F32, 24, maxLod);
            check((int) Handles.CREATE_SAMP.invokeExact(d, sc.out), "create_sampler");
            return sc.out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroySampler(long id) { try { check((int) Handles.DESTROY_SAMP.invokeExact(id), "destroy_sampler"); } catch (Throwable t) { throw wrap(t); } }

    public long createMslLibrary(String msl) {
        byte[] bytes = msl.getBytes(StandardCharsets.UTF_8);
        try (Arena a = Arena.ofConfined()) {
            MemorySegment src = a.allocateFrom(ValueLayout.JAVA_BYTE, bytes);
            MemorySegment out = a.allocate(I64);
            check((int) Handles.CREATE_LIB.invokeExact(src, (long) bytes.length, out), "create_msl_library");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyLibrary(long id) { try { check((int) Handles.DESTROY_LIB.invokeExact(id), "destroy_library"); } catch (Throwable t) { throw wrap(t); } }

    /** Compiles a pipeline (matches 64-bit arm64 {@code MsysMtlPipelineDesc} layout: 80 bytes). */
    public long compilePipeline(
        long vertLib, long fragLib, String vertEntry, String fragEntry,
        int colorFmt, int depthFmt, int topo, boolean wireframe, boolean cullBack,
        boolean depthTest, boolean depthWrite, int depthCmp, boolean blend, int writeMask, int pushConstBytes
    ) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment ve = a.allocateFrom(vertEntry);
            MemorySegment fe = a.allocateFrom(fragEntry);
            // Layout: u64(0), ptr(8), ptr(16), 11*u32(24..68), 4B pad(68..72), u64 frag_lib(72..80)
            MemorySegment d = a.allocate(80, 8);
            d.fill((byte) 0);
            d.set(I64, 0, vertLib);
            d.set(PTR, 8, ve);
            d.set(PTR, 16, fe);
            d.set(I32, 24, colorFmt);
            d.set(I32, 28, depthFmt);
            d.set(I32, 32, topo);
            d.set(I32, 36, wireframe ? 1 : 0);
            d.set(I32, 40, cullBack ? 1 : 0);
            d.set(I32, 44, depthTest ? 1 : 0);
            d.set(I32, 48, depthWrite ? 1 : 0);
            d.set(I32, 52, depthCmp);
            d.set(I32, 56, blend ? 1 : 0);
            d.set(I32, 60, writeMask);
            d.set(I32, 64, pushConstBytes);
            d.set(I64, 72, fragLib);
            MemorySegment out = a.allocate(I64);
            check((int) Handles.COMPILE_PIPE.invokeExact(d, out), "compile_pipeline");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }

    /** Maps a Renderpearl {@link GpuFormat} to {@code MsysMtlVertexFormat} (0 when unsupported). */
    public static int mapVertexFormat(GpuFormat fmt) {
        if (fmt == null) return 0;
        return switch (fmt) {
            case R32_FLOAT -> 1;
            case RG32_FLOAT -> 2;
            case RGB32_FLOAT -> 3;
            case RGBA32_FLOAT -> 4;
            case RG8_UNORM -> 5;
            case RGBA8_UNORM -> 6;
            case RGBA8_SNORM -> 7;
            case RG8_UINT -> 8;
            case RGBA8_UINT -> 9;
            case RGBA8_SINT -> 10;
            case RG16_SINT -> 11;
            case RG16_UINT -> 12;
            case RG16_SNORM -> 13;
            case RG16_UNORM -> 14;
            case RGBA16_SINT -> 15;
            case RGBA16_UINT -> 16;
            case R32_SINT -> 17;
            case R32_UINT -> 18;
            case RG32_SINT -> 19;
            case RG32_UINT -> 20;
            case RGBA32_SINT -> 21;
            case RGBA32_UINT -> 22;
            case RG16_FLOAT -> 23;
            case RGBA16_FLOAT -> 24;
            case RGB8_SNORM -> 25;
            case RGB8_UNORM -> 26;
            case R8_UINT -> 27;
            case R8_UNORM -> 28;
            case R8_SNORM -> 29;
            case R16_UINT -> 30;
            case R16_SINT -> 31;
            case RGB32_SINT -> 32;
            case RGB32_UINT -> 33;
            case RGB16_SINT -> 34;
            case RGB16_UINT -> 35;
            case RGB16_SNORM -> 36;
            case RGB16_UNORM -> 37;
            case RGBA16_SNORM -> 38;
            case RGBA16_UNORM -> 39;
            case R8_SINT -> 40;
            case RG8_SINT -> 41;
            case RG8_SNORM -> 42;
            case RGB8_SINT -> 43;
            case RGB8_UINT -> 44;
            case R16_FLOAT -> 45;
            case RGB16_FLOAT -> 46;
            case RGB10A2_UNORM -> 47;
            case R16_SNORM -> 48;
            case R16_UNORM -> 49;
            default -> 0;
        };
    }

    public long compilePipelineEx(
        long vertLib, long fragLib, String vertEntry, String fragEntry,
        int colorFmt, int depthFmt, int topo, boolean wireframe, boolean cullBack,
        boolean depthTest, boolean depthWrite, int depthCmp, int pushConstBytes,
        MemorySegment vbs, int vbCount, MemorySegment vas, int vaCount, MemorySegment blend
    ) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment ve = a.allocateFrom(vertEntry);
            MemorySegment fe = a.allocateFrom(fragEntry);
            MemorySegment d = a.allocate(80, 8);
            d.fill((byte) 0);
            d.set(I64, 0, vertLib); d.set(PTR, 8, ve); d.set(PTR, 16, fe);
            d.set(I32, 24, colorFmt); d.set(I32, 28, depthFmt); d.set(I32, 32, topo);
            d.set(I32, 36, wireframe ? 1 : 0); d.set(I32, 40, cullBack ? 1 : 0);
            d.set(I32, 44, depthTest ? 1 : 0); d.set(I32, 48, depthWrite ? 1 : 0);
            d.set(I32, 52, depthCmp); d.set(I32, 56, 0); d.set(I32, 60, 0xF);
            d.set(I32, 64, pushConstBytes); d.set(I64, 72, fragLib);
            MemorySegment out = a.allocate(I64);
            check((int) Handles.COMPILE_PIPE_EX.invokeExact(d, vbs, vbCount, vas, vaCount, blend, out), "compile_pipeline_ex");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public long compilePipelineMrt(
        long vertLib, long fragLib, String vertEntry, String fragEntry,
        int depthFmt, int topo, boolean wireframe, boolean cullBack,
        boolean depthTest, boolean depthWrite, int depthCmp, int pushConstBytes,
        MemorySegment vbs, int vbCount, MemorySegment vas, int vaCount,
        MemorySegment targets, int targetCount
    ) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment ve = a.allocateFrom(vertEntry);
            MemorySegment fe = a.allocateFrom(fragEntry);
            MemorySegment d = a.allocate(80, 8);
            d.fill((byte) 0);
            d.set(I64, 0, vertLib); d.set(PTR, 8, ve); d.set(PTR, 16, fe);
            d.set(I32, 24, 0); d.set(I32, 28, depthFmt); d.set(I32, 32, topo);
            d.set(I32, 36, wireframe ? 1 : 0); d.set(I32, 40, cullBack ? 1 : 0);
            d.set(I32, 44, depthTest ? 1 : 0); d.set(I32, 48, depthWrite ? 1 : 0);
            d.set(I32, 52, depthCmp); d.set(I32, 56, 0); d.set(I32, 60, 0xF);
            d.set(I32, 64, pushConstBytes); d.set(I64, 72, fragLib);
            MemorySegment out = a.allocate(I64);
            check((int) Handles.COMPILE_PIPE_MRT.invokeExact(d, vbs, vbCount, vas, vaCount, targets, targetCount, out), "compile_pipeline_mrt");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void setPipelineStencil(long pipeId, MemorySegment front, MemorySegment back) {
        try { check((int) Handles.SET_PIPE_STENCIL.invokeExact(pipeId, front, back), "set_pipeline_stencil"); } catch (Throwable t) { throw wrap(t); }
    }
    public void setDepthBias(float constant, float slope, float clamp) {
        try { check((int) Handles.SET_DEPTH_BIAS.invokeExact(constant, slope, clamp), "set_depth_bias"); } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyPipeline(long id) { try { check((int) Handles.DESTROY_PIPE.invokeExact(id), "destroy_pipeline"); } catch (Throwable t) { throw wrap(t); } }

    public void beginRenderPass(MemorySegment descSeg, MemorySegment colorsSeg, int colorCount) {
        try { check((int) Handles.BEGIN_PASS.invokeExact(descSeg, colorsSeg, colorCount), "begin_render_pass"); } catch (Throwable t) { throw wrap(t); }
    }
    public void endRenderPass() { try { check((int) Handles.END_PASS.invokeExact(), "end_render_pass"); } catch (Throwable t) { throw wrap(t); } }
    public void setPipeline(long id) { try { check((int) Handles.SET_PIPE.invokeExact(id), "set_pipeline"); } catch (Throwable t) { throw wrap(t); } }
    public void setUniformBuffer(int slot, long buf, long off, long len) {
        try { check((int) Handles.SET_UBO.invokeExact(slot, buf, off, len), "set_uniform_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void setTexelBuffer(int slot, long buf, long off, long len, int fmt) {
        try { check((int) Handles.SET_TEXEL_BUF.invokeExact(slot, buf, off, len, fmt), "set_texel_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void setUniformTexture(int slot, long view, long samp) {
        try { check((int) Handles.SET_TEX.invokeExact(slot, view, samp), "set_uniform_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    /** Uploads push constants (up to 128 bytes) with zero per-call allocation. */
    public void pushConstants(ByteBuffer data) {
        int rem = data.remaining();
        if (rem > SCRATCH_BYTES) {
            throw new IllegalArgumentException("Push constants exceed max size: " + rem);
        }
        try {
            Scratch sc = SCRATCH.get();
            if (rem > 0) sc.bb.put(0, data, data.position(), rem);
            check((int) Handles.PUSH_CONST.invokeExact(sc.seg, (long) rem), "push_constants");
        } catch (Throwable t) { throw wrap(t); }
    }
    public void setViewport(int x, int y, int w, int h) { try { check((int) Handles.SET_VP.invokeExact(x, y, w, h), "set_viewport"); } catch (Throwable t) { throw wrap(t); } }
    public void enableScissor(int x, int y, int w, int h) { try { check((int) Handles.EN_SCISSOR.invokeExact(x, y, w, h), "enable_scissor"); } catch (Throwable t) { throw wrap(t); } }
    public void disableScissor() { try { check((int) Handles.DIS_SCISSOR.invokeExact(), "disable_scissor"); } catch (Throwable t) { throw wrap(t); } }
    public void setVertexBuffer(int slot, long buf, long off, long len) {
        try { check((int) Handles.SET_VBO.invokeExact(slot, buf, off, len), "set_vertex_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void setIndexBuffer(long buf, int idxType) { try { check((int) Handles.SET_IBO.invokeExact(buf, idxType), "set_index_buffer"); } catch (Throwable t) { throw wrap(t); } }
    public void draw(int vc, int ic, int fv, int fi) { try { check((int) Handles.DRAW.invokeExact(vc, ic, fv, fi), "draw"); } catch (Throwable t) { throw wrap(t); } }
    public void drawIndexed(int ic, int inst, int fi, int vo, int fInst) {
        try { check((int) Handles.DRAW_IDX.invokeExact(ic, inst, fi, vo, fInst), "draw_indexed"); } catch (Throwable t) { throw wrap(t); }
    }
    public void multiDraw(IntBuffer cmds, int instanceCount, int firstInstance, int drawCount) {
        if (drawCount <= 0 || instanceCount <= 0) return;
        if (cmds.isDirect()) {
            try {
                check((int) Handles.MULTI_DRAW.invokeExact(
                    MemorySegment.ofAddress(MemoryUtil.memAddress(cmds)), instanceCount, firstInstance, drawCount), "multi_draw");
            } catch (Throwable t) { throw wrap(t); }
        } else {
            int pos = cmds.position();
            for (int i = 0; i < drawCount; i++) {
                int fv = cmds.get(pos + i * 2);
                int vc = cmds.get(pos + i * 2 + 1);
                if (vc > 0) draw(vc, instanceCount, fv, firstInstance);
            }
        }
    }
    public void multiDrawIndexed(IntBuffer cmds, int instanceCount, int firstInstance, int drawCount) {
        if (drawCount <= 0 || instanceCount <= 0) return;
        if (cmds.isDirect()) {
            try {
                check((int) Handles.MULTI_DRAW_IDX.invokeExact(
                    MemorySegment.ofAddress(MemoryUtil.memAddress(cmds)), instanceCount, firstInstance, drawCount), "multi_draw_indexed");
            } catch (Throwable t) { throw wrap(t); }
        } else {
            int pos = cmds.position();
            for (int i = 0; i < drawCount; i++) {
                int fi = cmds.get(pos + i * 3);
                int ic = cmds.get(pos + i * 3 + 1);
                int vo = cmds.get(pos + i * 3 + 2);
                if (ic > 0) drawIndexed(ic, instanceCount, fi, vo, firstInstance);
            }
        }
    }
    public void drawIndirect(long buf, long off, long len, int count) {
        try { check((int) Handles.DRAW_IND.invokeExact(buf, off, len, count), "draw_indirect"); } catch (Throwable t) { throw wrap(t); }
    }
    public void drawIndexedIndirect(long buf, long off, long len, int count) {
        try { check((int) Handles.DRAW_IDX_IND.invokeExact(buf, off, len, count), "draw_indexed_indirect"); } catch (Throwable t) { throw wrap(t); }
    }

    public void submit() { try { check((int) Handles.SUBMIT.invokeExact(), "submit"); } catch (Throwable t) { throw wrap(t); } }
    public long currentSubmitIndex() { try { return (long) Handles.CUR_SUBMIT_IDX.invokeExact(); } catch (Throwable t) { throw wrap(t); } }
    public long acquireFence() {
        try {
            long idx = (long) Handles.ACQUIRE_FENCE.invokeExact();
            if (idx == 0L) throw new IllegalStateException("Metal acquire_fence failed (device not ready or render pass active)");
            return idx;
        } catch (Throwable t) { throw wrap(t); }
    }
    public long signaledValue() { try { return (long) Handles.SIGNALED_VALUE.invokeExact(); } catch (Throwable t) { throw wrap(t); } }
    public long createFence() {
        try {
            MemorySegment out = SCRATCH.get().seg;
            check((int) Handles.CREATE_FENCE.invokeExact(out), "create_fence");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public boolean waitFence(long id, long timeoutNs) {
        try {
            MemorySegment out = SCRATCH.get().seg;
            check((int) Handles.WAIT_FENCE.invokeExact(id, timeoutNs, out), "wait_fence");
            return out.get(I32, 0) != 0;
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyFence(long id) { try { check((int) Handles.DESTROY_FENCE.invokeExact(id), "destroy_fence"); } catch (Throwable t) { throw wrap(t); } }
    public void resetGpuStats() { try { Handles.RESET_GPU_STATS.invokeExact(); } catch (Throwable t) { throw wrap(t); } }
    public void configureLayer(long layerPtr, int w, int h, boolean vsync) {
        try { check((int) Handles.CFG_LAYER.invokeExact(MemorySegment.ofAddress(layerPtr), w, h, vsync ? 1 : 0), "configure_layer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void presentLayer(long layerPtr, long srcTexId) {
        try { check((int) Handles.PRESENT_LAYER.invokeExact(MemorySegment.ofAddress(layerPtr), srcTexId), "present_layer"); } catch (Throwable t) { throw wrap(t); }
    }
    public int replayMrhi(MemorySegment stream) {
        try {
            MemorySegment out = SCRATCH.get().seg;
            check((int) Handles.REPLAY_MRHI.invokeExact(stream, stream.byteSize(), out), "replay_mrhi");
            return out.get(I32, 0);
        } catch (Throwable t) { throw wrap(t); }
    }

    private static MemorySegment toNative(Arena a, ByteBuffer bb) {
        if (bb.isDirect()) return MemorySegment.ofBuffer(bb);
        int rem = bb.remaining();
        MemorySegment seg = a.allocate(rem);
        seg.asByteBuffer().put(0, bb, bb.position(), rem);
        return seg;
    }

    private static String readStr(MethodHandle mh, int cap) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(cap);
            int n = (int) mh.invokeExact(buf, (long) cap);
            if (n <= 0) return "";
            return buf.getString(0);
        } catch (Throwable t) { throw wrap(t); }
    }

    private static void check(int rc, String op) {
        if (rc != OK) throwError(rc, op);
    }

    private static void throwError(int rc, String op) {
        String detail = readStr(Handles.LAST_ERR, 512);
        throw new IllegalStateException("Metal " + op + " failed (rc=" + rc + ")"
            + (detail.isEmpty() ? "" : ": " + detail));
    }

    private static RuntimeException wrap(Throwable t) {
        if (t instanceof RuntimeException re) return re;
        if (t instanceof Error e) throw e;
        return new RuntimeException(t);
    }
}
