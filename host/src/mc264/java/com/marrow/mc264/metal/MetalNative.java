package com.marrow.mc264.metal;

import com.mojang.renderpearl.api.GpuFormat;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;

/**
 * JDK 25 FFM bindings for {@code libmarrow_metal.dylib} ({@code packages/engine/sys/c/metal_dispatch.h}).
 * Bound with {@link Arena#global()} so the native library stays mapped for the JVM lifetime.
 */
public final class MetalNative {
    public static final int OK = 0;
    public static final int ERR_UNSUPPORTED = -6;
    public static final int ERR_OUT_OF_MEMORY = -11;

    private static final ValueLayout.OfInt I32 = ValueLayout.JAVA_INT;
    private static final ValueLayout.OfLong I64 = ValueLayout.JAVA_LONG;
    private static final ValueLayout.OfFloat F32 = ValueLayout.JAVA_FLOAT;
    private static final ValueLayout.OfDouble F64 = ValueLayout.JAVA_DOUBLE;
    private static final java.lang.foreign.AddressLayout PTR = ValueLayout.ADDRESS;
    private static final int SCRATCH_BYTES = 256;
    private static final ThreadLocal<MemorySegment> SCRATCH =
        ThreadLocal.withInitial(() -> Arena.ofAuto().allocate(SCRATCH_BYTES, 8));

    private final MethodHandle init, shutdown, ready, deviceName, featuresMask, maxTexSize, maxBufLen, minUboAlign, liveCount, lastErr;
    private final MethodHandle createBuf, destroyBuf, writeBuf, readBuf, copyBuf, bufContents;
    private final MethodHandle createTex, destroyTex, createView, destroyView, writeTex, readTex, createSamp, destroySamp;
    private final MethodHandle clearColor, clearDepth, clearStencil, copyTexToBuf, copyBufToTex, copyTexToTex;
    public static final int VBO_SLOT_BASE = 16;
    private final MethodHandle createLib, destroyLib, compilePipe, compilePipeEx, compilePipeMrt, setPipeStencil, destroyPipe;
    private final MethodHandle beginPass, endPass, setPipe, setDepthBias, setUbo, setTexelBuf, setTex, pushConst, setVp, enScissor, disScissor;
    private final MethodHandle setVbo, setIbo, draw, drawIdx, drawInd, drawIdxInd;
    private final MethodHandle submit, createFence, waitFence, destroyFence, cfgLayer, presentLayer, replayMrhi;

    private MetalNative(SymbolLookup sym) {
        Linker lk = Linker.nativeLinker();
        init = fn(lk, sym, "msys_mtl_init", FunctionDescriptor.of(I32));
        shutdown = fn(lk, sym, "msys_mtl_shutdown", FunctionDescriptor.ofVoid());
        ready = fn(lk, sym, "msys_mtl_ready", FunctionDescriptor.of(I32));
        deviceName = fn(lk, sym, "msys_mtl_device_name", FunctionDescriptor.of(I32, PTR, I64));
        featuresMask = fn(lk, sym, "msys_mtl_features_mask", FunctionDescriptor.of(I32));
        maxTexSize = fn(lk, sym, "msys_mtl_max_texture_size", FunctionDescriptor.of(I32));
        maxBufLen = fn(lk, sym, "msys_mtl_max_buffer_length", FunctionDescriptor.of(I64));
        minUboAlign = fn(lk, sym, "msys_mtl_min_uniform_alignment", FunctionDescriptor.of(I32));
        liveCount = fn(lk, sym, "msys_mtl_live_handle_count", FunctionDescriptor.of(I64));
        lastErr = fn(lk, sym, "msys_mtl_last_error", FunctionDescriptor.of(I32, PTR, I64));

        createBuf = fn(lk, sym, "msys_mtl_create_buffer", FunctionDescriptor.of(I32, I32, I64, PTR));
        destroyBuf = fn(lk, sym, "msys_mtl_destroy_buffer", FunctionDescriptor.of(I32, I64));
        writeBuf = fn(lk, sym, "msys_mtl_write_buffer", FunctionDescriptor.of(I32, I64, I64, PTR, I64));
        readBuf = fn(lk, sym, "msys_mtl_read_buffer", FunctionDescriptor.of(I32, I64, I64, PTR, I64));
        copyBuf = fn(lk, sym, "msys_mtl_copy_buffer", FunctionDescriptor.of(I32, I64, I64, I64, I64, I64));
        bufContents = fn(lk, sym, "msys_mtl_buffer_contents", FunctionDescriptor.of(PTR, I64));

        createTex = fn(lk, sym, "msys_mtl_create_texture", FunctionDescriptor.of(I32, PTR, PTR));
        destroyTex = fn(lk, sym, "msys_mtl_destroy_texture", FunctionDescriptor.of(I32, I64));
        createView = fn(lk, sym, "msys_mtl_create_texture_view", FunctionDescriptor.of(I32, I64, I32, I32, PTR));
        destroyView = fn(lk, sym, "msys_mtl_destroy_texture_view", FunctionDescriptor.of(I32, I64));
        writeTex = fn(lk, sym, "msys_mtl_write_texture", FunctionDescriptor.of(I32, I64, I32, I32, I32, I32, I32, I32, PTR, I64));
        readTex = fn(lk, sym, "msys_mtl_read_texture", FunctionDescriptor.of(I32, I64, I32, I32, I32, I32, I32, I32, PTR, I64));
        createSamp = fn(lk, sym, "msys_mtl_create_sampler", FunctionDescriptor.of(I32, PTR, PTR));
        destroySamp = fn(lk, sym, "msys_mtl_destroy_sampler", FunctionDescriptor.of(I32, I64));
        clearColor = fn(lk, sym, "msys_mtl_clear_color_texture", FunctionDescriptor.of(I32, I64, F32, F32, F32, F32));
        clearDepth = fn(lk, sym, "msys_mtl_clear_depth_texture", FunctionDescriptor.of(I32, I64, F64));
        clearStencil = fn(lk, sym, "msys_mtl_clear_stencil_texture", FunctionDescriptor.of(I32, I64, I32));
        copyTexToBuf = fn(lk, sym, "msys_mtl_copy_texture_to_buffer", FunctionDescriptor.of(I32, I64, I64, I64, I32, I32, I32, I32, I32));
        copyBufToTex = fn(lk, sym, "msys_mtl_copy_buffer_to_texture", FunctionDescriptor.of(I32, I64, I64, I32, I64, I32, I32, I32, I32, I32, I32));
        copyTexToTex = fn(lk, sym, "msys_mtl_copy_texture_to_texture", FunctionDescriptor.of(I32, I64, I64, I32, I32, I32, I32, I32, I32, I32));

        createLib = fn(lk, sym, "msys_mtl_create_msl_library", FunctionDescriptor.of(I32, PTR, I64, PTR));
        destroyLib = fn(lk, sym, "msys_mtl_destroy_library", FunctionDescriptor.of(I32, I64));
        compilePipe = fn(lk, sym, "msys_mtl_compile_pipeline", FunctionDescriptor.of(I32, PTR, PTR));
        compilePipeEx = fn(lk, sym, "msys_mtl_compile_pipeline_ex", FunctionDescriptor.of(I32, PTR, PTR, I32, PTR, I32, PTR, PTR));
        compilePipeMrt = fn(lk, sym, "msys_mtl_compile_pipeline_mrt", FunctionDescriptor.of(I32, PTR, PTR, I32, PTR, I32, PTR, I32, PTR));
        setPipeStencil = fn(lk, sym, "msys_mtl_set_pipeline_stencil", FunctionDescriptor.of(I32, I64, PTR, PTR));
        destroyPipe = fn(lk, sym, "msys_mtl_destroy_pipeline", FunctionDescriptor.of(I32, I64));

        beginPass = fn(lk, sym, "msys_mtl_begin_render_pass", FunctionDescriptor.of(I32, PTR, PTR, I32));
        endPass = fn(lk, sym, "msys_mtl_end_render_pass", FunctionDescriptor.of(I32));
        setPipe = fn(lk, sym, "msys_mtl_set_pipeline", FunctionDescriptor.of(I32, I64));
        setDepthBias = fn(lk, sym, "msys_mtl_set_depth_bias", FunctionDescriptor.of(I32, F32, F32, F32));
        setUbo = fn(lk, sym, "msys_mtl_set_uniform_buffer", FunctionDescriptor.of(I32, I32, I64, I64, I64));
        setTexelBuf = fn(lk, sym, "msys_mtl_set_texel_buffer", FunctionDescriptor.of(I32, I32, I64, I64, I64, I32));
        setTex = fn(lk, sym, "msys_mtl_set_uniform_texture", FunctionDescriptor.of(I32, I32, I64, I64));
        pushConst = fn(lk, sym, "msys_mtl_push_constants", FunctionDescriptor.of(I32, PTR, I64));
        setVp = fn(lk, sym, "msys_mtl_set_viewport", FunctionDescriptor.of(I32, I32, I32, I32, I32));
        enScissor = fn(lk, sym, "msys_mtl_enable_scissor", FunctionDescriptor.of(I32, I32, I32, I32, I32));
        disScissor = fn(lk, sym, "msys_mtl_disable_scissor", FunctionDescriptor.of(I32));
        setVbo = fn(lk, sym, "msys_mtl_set_vertex_buffer", FunctionDescriptor.of(I32, I32, I64, I64, I64));
        setIbo = fn(lk, sym, "msys_mtl_set_index_buffer", FunctionDescriptor.of(I32, I64, I32));
        draw = fn(lk, sym, "msys_mtl_draw", FunctionDescriptor.of(I32, I32, I32, I32, I32));
        drawIdx = fn(lk, sym, "msys_mtl_draw_indexed", FunctionDescriptor.of(I32, I32, I32, I32, I32, I32));
        drawInd = fn(lk, sym, "msys_mtl_draw_indirect", FunctionDescriptor.of(I32, I64, I64, I64, I32));
        drawIdxInd = fn(lk, sym, "msys_mtl_draw_indexed_indirect", FunctionDescriptor.of(I32, I64, I64, I64, I32));

        submit = fn(lk, sym, "msys_mtl_submit", FunctionDescriptor.of(I32));
        createFence = fn(lk, sym, "msys_mtl_create_fence", FunctionDescriptor.of(I32, PTR));
        waitFence = fn(lk, sym, "msys_mtl_wait_fence", FunctionDescriptor.of(I32, I64, I64, PTR));
        destroyFence = fn(lk, sym, "msys_mtl_destroy_fence", FunctionDescriptor.of(I32, I64));
        cfgLayer = fn(lk, sym, "msys_mtl_configure_layer", FunctionDescriptor.of(I32, PTR, I32, I32, I32));
        presentLayer = fn(lk, sym, "msys_mtl_present_layer", FunctionDescriptor.of(I32, PTR, I64));
        replayMrhi = fn(lk, sym, "msys_mtl_replay_mrhi", FunctionDescriptor.of(I32, PTR, I64, PTR));
    }

    @SuppressWarnings("restricted")
    private static MethodHandle fn(Linker lk, SymbolLookup sym, String name, FunctionDescriptor fd) {
        MemorySegment addr = sym.find(name).orElseThrow(() -> new UnsatisfiedLinkError("Missing symbol: " + name));
        return lk.downcallHandle(addr, fd);
    }

    /** Loads {@code libmarrow_metal.dylib} from {@code path} into {@link Arena#global()}. */
    @SuppressWarnings("restricted")
    public static MetalNative load(Path path) {
        Objects.requireNonNull(path, "path");
        return new MetalNative(SymbolLookup.libraryLookup(path.toAbsolutePath(), Arena.global()));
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
            default -> 0;
        };
    }

    public void init() { check(callI(init), "msys_mtl_init"); }
    public void shutdown() { try { shutdown.invokeExact(); } catch (Throwable t) { throw wrap(t); } }
    public boolean isReady() { return callI(ready) != 0; }
    public int featuresMask() { return callI(featuresMask); }
    public int maxTextureSize() { return callI(maxTexSize); }
    public long maxBufferLength() { try { return (long) maxBufLen.invokeExact(); } catch (Throwable t) { throw wrap(t); } }
    public int minUniformAlignment() { return callI(minUboAlign); }
    public long liveHandleCount() { try { return (long) liveCount.invokeExact(); } catch (Throwable t) { throw wrap(t); } }

    public String deviceName() { return readStr(deviceName, 256); }
    public String lastError() { return readStr(lastErr, 512); }

    public long createBuffer(int usage, long size) {
        try {
            MemorySegment out = SCRATCH.get();
            check((int) createBuf.invokeExact(usage, size, out), "create_buffer");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyBuffer(long id) { try { check((int) destroyBuf.invokeExact(id), "destroy_buffer"); } catch (Throwable t) { throw wrap(t); } }
    public void writeBuffer(long id, long off, ByteBuffer data) {
        int rem = data.remaining();
        if (rem == 0) return;
        try {
            if (data.isDirect()) {
                check((int) writeBuf.invokeExact(id, off, MemorySegment.ofBuffer(data), (long) rem), "write_buffer");
            } else if (rem <= SCRATCH_BYTES) {
                MemorySegment sc = SCRATCH.get();
                sc.asByteBuffer().put(data.duplicate());
                check((int) writeBuf.invokeExact(id, off, sc, (long) rem), "write_buffer");
            } else {
                try (Arena a = Arena.ofConfined()) {
                    check((int) writeBuf.invokeExact(id, off, toNative(a, data), (long) rem), "write_buffer");
                }
            }
        } catch (Throwable t) { throw wrap(t); }
    }
    public void readBuffer(long id, long off, MemorySegment dst, long len) {
        try { check((int) readBuf.invokeExact(id, off, dst, len), "read_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void copyBuffer(long src, long srcOff, long dst, long dstOff, long len) {
        try { check((int) copyBuf.invokeExact(src, srcOff, dst, dstOff, len), "copy_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    @SuppressWarnings("restricted")
    public ByteBuffer mapBuffer(long id, long off, long len) {
        try {
            MemorySegment base = (MemorySegment) bufContents.invokeExact(id);
            if (base.address() == 0L) throw new IllegalStateException("msys_mtl_buffer_contents returned NULL for " + id);
            return base.reinterpret(off + len).asSlice(off, len).asByteBuffer().order(ByteOrder.nativeOrder());
        } catch (Throwable t) { throw wrap(t); }
    }

    public long createTexture(int usage, int fmt, int w, int h, int layers, int mips) {
        try {
            MemorySegment d = SCRATCH.get();
            d.set(I32, 0, usage); d.set(I32, 4, fmt); d.set(I32, 8, w);
            d.set(I32, 12, h); d.set(I32, 16, layers); d.set(I32, 20, mips);
            MemorySegment out = d.asSlice(32, 8);
            check((int) createTex.invokeExact(d, out), "create_texture");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyTexture(long id) { try { check((int) destroyTex.invokeExact(id), "destroy_texture"); } catch (Throwable t) { throw wrap(t); } }
    public long createTextureView(long texId, int baseMip, int mipLevels) {
        try {
            MemorySegment out = SCRATCH.get();
            check((int) createView.invokeExact(texId, baseMip, mipLevels, out), "create_texture_view");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyTextureView(long id) { try { check((int) destroyView.invokeExact(id), "destroy_texture_view"); } catch (Throwable t) { throw wrap(t); } }
    public void writeTexture(long texId, int mip, int layer, int x, int y, int w, int h, ByteBuffer data) {
        int rem = data.remaining();
        try {
            if (data.isDirect()) {
                check((int) writeTex.invokeExact(texId, mip, layer, x, y, w, h, MemorySegment.ofBuffer(data), (long) rem), "write_texture");
            } else {
                try (Arena a = Arena.ofConfined()) {
                    check((int) writeTex.invokeExact(texId, mip, layer, x, y, w, h, toNative(a, data), (long) rem), "write_texture");
                }
            }
        } catch (Throwable t) { throw wrap(t); }
    }
    public void readTexture(long texId, int mip, int layer, int x, int y, int w, int h, MemorySegment out, long cap) {
        try { check((int) readTex.invokeExact(texId, mip, layer, x, y, w, h, out, cap), "read_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void clearColorTexture(long texId, float r, float g, float b, float a) {
        try { check((int) clearColor.invokeExact(texId, r, g, b, a), "clear_color_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void clearStencilTexture(long texId, int stencil) {
        try { check((int) clearStencil.invokeExact(texId, stencil), "clear_stencil_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void clearDepthTexture(long texId, double depth) {
        try { check((int) clearDepth.invokeExact(texId, depth), "clear_depth_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void copyTextureToBuffer(long texId, long bufId, long bufOff, int mip, int x, int y, int w, int h) {
        try { check((int) copyTexToBuf.invokeExact(texId, bufId, bufOff, mip, x, y, w, h), "copy_texture_to_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void copyBufferToTexture(long bufId, long bufOff, int rowBytes, long texId, int mip, int layer, int x, int y, int w, int h) {
        try { check((int) copyBufToTex.invokeExact(bufId, bufOff, rowBytes, texId, mip, layer, x, y, w, h), "copy_buffer_to_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void copyTextureToTexture(long srcId, long dstId, int mip, int sx, int sy, int dx, int dy, int w, int h) {
        try { check((int) copyTexToTex.invokeExact(srcId, dstId, mip, sx, sy, dx, dy, w, h), "copy_texture_to_texture"); } catch (Throwable t) { throw wrap(t); }
    }

    public long createSampler(int addrU, int addrV, int minF, int magF, int maxAniso, boolean hasMaxLod, float maxLod) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment d = a.allocate(28, 4);
            d.set(I32, 0, addrU); d.set(I32, 4, addrV); d.set(I32, 8, minF); d.set(I32, 12, magF);
            d.set(I32, 16, maxAniso); d.set(I32, 20, hasMaxLod ? 1 : 0); d.set(F32, 24, maxLod);
            MemorySegment out = a.allocate(I64);
            check((int) createSamp.invokeExact(d, out), "create_sampler");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroySampler(long id) { try { check((int) destroySamp.invokeExact(id), "destroy_sampler"); } catch (Throwable t) { throw wrap(t); } }

    public long createMslLibrary(String msl) {
        byte[] bytes = msl.getBytes(StandardCharsets.UTF_8);
        try (Arena a = Arena.ofConfined()) {
            MemorySegment src = a.allocateFrom(ValueLayout.JAVA_BYTE, bytes);
            MemorySegment out = a.allocate(I64);
            check((int) createLib.invokeExact(src, (long) bytes.length, out), "create_msl_library");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyLibrary(long id) { try { check((int) destroyLib.invokeExact(id), "destroy_library"); } catch (Throwable t) { throw wrap(t); } }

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
            check((int) compilePipe.invokeExact(d, out), "compile_pipeline");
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
            check((int) compilePipeEx.invokeExact(d, vbs, vbCount, vas, vaCount, blend, out), "compile_pipeline_ex");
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
            check((int) compilePipeMrt.invokeExact(d, vbs, vbCount, vas, vaCount, targets, targetCount, out), "compile_pipeline_mrt");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public void setPipelineStencil(long pipeId, MemorySegment front, MemorySegment back) {
        try { check((int) setPipeStencil.invokeExact(pipeId, front, back), "set_pipeline_stencil"); } catch (Throwable t) { throw wrap(t); }
    }
    public void setDepthBias(float constant, float slope, float clamp) {
        try { check((int) setDepthBias.invokeExact(constant, slope, clamp), "set_depth_bias"); } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyPipeline(long id) { try { check((int) destroyPipe.invokeExact(id), "destroy_pipeline"); } catch (Throwable t) { throw wrap(t); } }

    public void beginRenderPass(MemorySegment descSeg, MemorySegment colorsSeg, int colorCount) {
        try { check((int) beginPass.invokeExact(descSeg, colorsSeg, colorCount), "begin_render_pass"); } catch (Throwable t) { throw wrap(t); }
    }
    public void endRenderPass() { check(callI(endPass), "end_render_pass"); }
    public void setPipeline(long id) { try { check((int) setPipe.invokeExact(id), "set_pipeline"); } catch (Throwable t) { throw wrap(t); } }
    public void setUniformBuffer(int slot, long buf, long off, long len) {
        try { check((int) setUbo.invokeExact(slot, buf, off, len), "set_uniform_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void setTexelBuffer(int slot, long buf, long off, long len, int fmt) {
        try { check((int) setTexelBuf.invokeExact(slot, buf, off, len, fmt), "set_texel_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void setUniformTexture(int slot, long view, long samp) {
        try { check((int) setTex.invokeExact(slot, view, samp), "set_uniform_texture"); } catch (Throwable t) { throw wrap(t); }
    }
    public void pushConstants(ByteBuffer data) {
        int rem = data.remaining();
        try {
            if (data.isDirect()) {
                check((int) pushConst.invokeExact(MemorySegment.ofBuffer(data), (long) rem), "push_constants");
            } else if (rem <= SCRATCH_BYTES) {
                MemorySegment sc = SCRATCH.get();
                sc.asByteBuffer().put(data.duplicate());
                check((int) pushConst.invokeExact(sc, (long) rem), "push_constants");
            } else {
                try (Arena a = Arena.ofConfined()) {
                    check((int) pushConst.invokeExact(toNative(a, data), (long) rem), "push_constants");
                }
            }
        } catch (Throwable t) { throw wrap(t); }
    }
    public void setViewport(int x, int y, int w, int h) { try { check((int) setVp.invokeExact(x, y, w, h), "set_viewport"); } catch (Throwable t) { throw wrap(t); } }
    public void enableScissor(int x, int y, int w, int h) { try { check((int) enScissor.invokeExact(x, y, w, h), "enable_scissor"); } catch (Throwable t) { throw wrap(t); } }
    public void disableScissor() { check(callI(disScissor), "disable_scissor"); }
    public void setVertexBuffer(int slot, long buf, long off, long len) {
        try { check((int) setVbo.invokeExact(slot, buf, off, len), "set_vertex_buffer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void setIndexBuffer(long buf, int idxType) { try { check((int) setIbo.invokeExact(buf, idxType), "set_index_buffer"); } catch (Throwable t) { throw wrap(t); } }
    public void draw(int vc, int ic, int fv, int fi) { try { check((int) draw.invokeExact(vc, ic, fv, fi), "draw"); } catch (Throwable t) { throw wrap(t); } }
    public void drawIndexed(int ic, int inst, int fi, int vo, int fInst) {
        try { check((int) drawIdx.invokeExact(ic, inst, fi, vo, fInst), "draw_indexed"); } catch (Throwable t) { throw wrap(t); }
    }
    public void drawIndirect(long buf, long off, long len, int count) {
        try { check((int) drawInd.invokeExact(buf, off, len, count), "draw_indirect"); } catch (Throwable t) { throw wrap(t); }
    }
    public void drawIndexedIndirect(long buf, long off, long len, int count) {
        try { check((int) drawIdxInd.invokeExact(buf, off, len, count), "draw_indexed_indirect"); } catch (Throwable t) { throw wrap(t); }
    }

    public void submit() { check(callI(submit), "submit"); }
    public long createFence() {
        try {
            MemorySegment out = SCRATCH.get();
            check((int) createFence.invokeExact(out), "create_fence");
            return out.get(I64, 0);
        } catch (Throwable t) { throw wrap(t); }
    }
    public boolean waitFence(long id, long timeoutNs) {
        try {
            MemorySegment out = SCRATCH.get();
            check((int) waitFence.invokeExact(id, timeoutNs, out), "wait_fence");
            return out.get(I32, 0) != 0;
        } catch (Throwable t) { throw wrap(t); }
    }
    public void destroyFence(long id) { try { check((int) destroyFence.invokeExact(id), "destroy_fence"); } catch (Throwable t) { throw wrap(t); } }
    public void configureLayer(long layerPtr, int w, int h, boolean vsync) {
        try { check((int) cfgLayer.invokeExact(MemorySegment.ofAddress(layerPtr), w, h, vsync ? 1 : 0), "configure_layer"); } catch (Throwable t) { throw wrap(t); }
    }
    public void presentLayer(long layerPtr, long srcTexId) {
        try { check((int) presentLayer.invokeExact(MemorySegment.ofAddress(layerPtr), srcTexId), "present_layer"); } catch (Throwable t) { throw wrap(t); }
    }
    public int replayMrhi(MemorySegment stream) {
        try {
            MemorySegment out = SCRATCH.get();
            check((int) replayMrhi.invokeExact(stream, stream.byteSize(), out), "replay_mrhi");
            return out.get(I32, 0);
        } catch (Throwable t) { throw wrap(t); }
    }

    private static MemorySegment toNative(Arena a, ByteBuffer bb) {
        if (bb.isDirect()) return MemorySegment.ofBuffer(bb);
        int rem = bb.remaining();
        MemorySegment seg = a.allocate(rem);
        seg.asByteBuffer().put(bb.duplicate());
        return seg;
    }

    private String readStr(MethodHandle mh, int cap) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(cap);
            int n = (int) mh.invokeExact(buf, (long) cap);
            if (n <= 0) return "";
            return buf.getString(0);
        } catch (Throwable t) { throw wrap(t); }
    }

    private int callI(MethodHandle mh) {
        try { return (int) mh.invokeExact(); } catch (Throwable t) { throw wrap(t); }
    }

    private void check(int rc, String op) {
        if (rc == OK) return;
        String detail = lastError();
        throw new IllegalStateException("Metal " + op + " failed (rc=" + rc + ")"
            + (detail.isEmpty() ? "" : ": " + detail));
    }

    private static RuntimeException wrap(Throwable t) {
        if (t instanceof RuntimeException re) return re;
        if (t instanceof Error e) throw e;
        return new RuntimeException(t);
    }
}