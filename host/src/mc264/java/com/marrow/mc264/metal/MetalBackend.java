package com.marrow.mc264.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.BackendCreationException;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.DeviceLimits;
import com.mojang.renderpearl.api.device.DeviceType;
import com.mojang.renderpearl.api.device.GpuBackend;
import com.mojang.renderpearl.api.device.GpuDebugOptions;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.device.HintsAndWorkarounds;
import com.mojang.renderpearl.api.device.SurfaceException;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.GpuDeviceBackend;
import com.mojang.renderpearl.backend.api.GpuSurfaceBackend;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.backend.common.BaseGpuBuffer;
import com.mojang.renderpearl.backend.common.BaseGpuTexture;
import com.mojang.renderpearl.backend.common.BaseGpuTextureView;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.joml.Vector4fc;
import org.lwjgl.PointerBuffer;
import org.lwjgl.sdl.SDLMetal;
import org.lwjgl.sdl.SDLVideo;

/**
 * Native macOS Metal 3 {@link GpuBackend} for Minecraft {@code 26.4.1}'s Renderpearl SPI.
 *
 * <p>Bypasses OpenGL 4.1 and MoltenVK by delegating to {@code libmarrow_metal.dylib} via
 * {@link MetalNative} (JDK 25 FFM), translating {@link SpvModule} SPIR-V to MSL 3.0 via
 * {@link SpvcMslTranslator} ({@code lwjgl-spvc}), and presenting through SDL3's
 * {@link SDLMetal} / {@code CAMetalLayer}.
 */
public final class MetalBackend implements GpuBackend {
    public static final String LIB_PATH_PROP = "marrow.metal.dylib";

    private final Path dylibPath;
    private MetalNative mtl;

    public MetalBackend() {
        this(Path.of(System.getProperty(LIB_PATH_PROP, "libmarrow_metal.dylib")));
    }

    public MetalBackend(Path dylibPath) {
        this.dylibPath = Objects.requireNonNull(dylibPath, "dylibPath");
    }

    @Override
    public String getName() {
        return "Metal";
    }

    @Override
    public void loadLibrary() throws BackendCreationException {
        if (mtl != null) return;
        if (!Files.isRegularFile(dylibPath)) {
            throw new BackendCreationException(
                "libmarrow_metal.dylib not found at " + dylibPath + " (set -D" + LIB_PATH_PROP + ")",
                BackendCreationException.Reason.PLATFORM_ERROR);
        }
        try {
            mtl = MetalNative.load(dylibPath);
        } catch (Throwable t) {
            throw new BackendCreationException("Failed to load " + dylibPath + ": " + t.getMessage(),
                BackendCreationException.Reason.PLATFORM_ERROR);
        }
    }

    @Override
    public void unloadLibrary() {
        // Intentionally left mapped in Arena.global(); device resources are released in GpuDevice.close().
        if (mtl != null && mtl.isReady()) {
            mtl.shutdown();
        }
    }

    @Override
    public long createWindow(String title, int width, int height, long flags) {
        return SDLVideo.SDL_CreateWindow(title, width, height, flags | SDLVideo.SDL_WINDOW_METAL);
    }

    @Override
    public GpuDevice createDevice(String appName, int appVersion, GpuDebugOptions debugOptions) throws BackendCreationException {
        if (mtl == null) loadLibrary();
        try {
            mtl.init();
        } catch (Throwable t) {
            throw new BackendCreationException("Metal init failed: " + t.getMessage(),
                BackendCreationException.Reason.PLATFORM_ERROR);
        }
        return new FrontendGpuDevice(new MetalDeviceBackend(mtl, debugOptions), debugOptions);
    }

    /** Returns the bound {@link MetalNative} handle after {@link #loadLibrary()}. */
    public MetalNative nativeHandle() {
        return mtl;
    }

    static final class MetalBuffer extends BaseGpuBuffer {
        final MetalNative mtl;
        final long id;
        private boolean closed;

        MetalBuffer(MetalNative mtl, long id, int usage, long size) {
            super(usage, size);
            this.mtl = mtl;
            this.id = id;
        }

        @Override public boolean isClosed() { return closed; }
        @Override public void close() {
            if (!closed) { closed = true; mtl.destroyBuffer(id); }
        }
        @Override public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
            checkCanBeUsed();
            ByteBuffer bb = mtl.mapBuffer(id, offset, length);
            return new GpuBufferSlice.MappedView(new GpuBufferSlice(this, offset, length), bb, () -> {});
        }
    }

    static final class MetalTexture extends BaseGpuTexture {
        final MetalNative mtl;
        final long id;
        private boolean closed;

        MetalTexture(MetalNative mtl, long id, int usage, String label, GpuFormat fmt, int w, int h, int layers, int mips) {
            super(usage, label, fmt, w, h, layers, mips);
            this.mtl = mtl;
            this.id = id;
        }

        @Override public boolean isClosed() { return closed; }
        @Override public void close() {
            if (!closed) { closed = true; mtl.destroyTexture(id); }
        }
    }

    static final class MetalTextureView extends BaseGpuTextureView {
        final MetalNative mtl;
        final long id;
        private boolean closed;

        MetalTextureView(MetalNative mtl, long id, MetalTexture tex, int baseMip, int mipLevels) {
            super(tex, baseMip, mipLevels);
            this.mtl = mtl;
            this.id = id;
        }

        @Override public boolean isClosed() { return closed; }
        @Override public void close() {
            if (!closed) { closed = true; mtl.destroyTextureView(id); }
        }
    }

    static final class MetalSampler implements GpuSampler {
        final MetalNative mtl;
        final long id;
        private final AddressMode u, v;
        private final FilterMode min, mag;
        private final int aniso;
        private final OptionalDouble maxLod;
        private boolean closed;

        MetalSampler(MetalNative mtl, long id, AddressMode u, AddressMode v, FilterMode min, FilterMode mag, int aniso, OptionalDouble maxLod) {
            this.mtl = mtl; this.id = id; this.u = u; this.v = v; this.min = min; this.mag = mag; this.aniso = aniso; this.maxLod = maxLod;
        }

        @Override public AddressMode getAddressModeU() { return u; }
        @Override public AddressMode getAddressModeV() { return v; }
        @Override public FilterMode getMinFilter() { return min; }
        @Override public FilterMode getMagFilter() { return mag; }
        @Override public int getMaxAnisotropy() { return aniso; }
        @Override public OptionalDouble getMaxLod() { return maxLod; }
        @Override public boolean isClosed() { return closed; }
        @Override public void close() { if (!closed) { closed = true; mtl.destroySampler(id); } }
    }

    static final class MetalFence implements GpuFence {
        private final MetalNative mtl;
        private final long id;
        private boolean closed;

        MetalFence(MetalNative mtl, long id) { this.mtl = mtl; this.id = id; }

        @Override public boolean awaitCompletion(long timeoutNs) {
            long eff = timeoutNs < 0L ? Long.MAX_VALUE : timeoutNs;
            return mtl.waitFence(id, eff);
        }
        @Override public void close() { if (!closed) { closed = true; mtl.destroyFence(id); } }
    }

    static final class MetalQueryPool implements GpuQueryPool {
        private final int size;
        MetalQueryPool(int size) { this.size = size; }
        @Override public int size() { return size; }
        @Override public OptionalLong getValue(int idx) { return OptionalLong.empty(); }
        @Override public OptionalLong[] getValues(int start, int count) {
            OptionalLong[] out = new OptionalLong[count];
            for (int i = 0; i < count; i++) out[i] = OptionalLong.empty();
            return out;
        }
        @Override public void close() {}
    }

    static final class MetalRenderPipeline implements BackendRenderPipeline {
        final MetalNative mtl;
        final long id;
        final int[] texelFmtByBinding;
        final float depthBiasConst;
        final float depthBiasSlope;
        private final long vertLib;
        private final long fragLib;
        private boolean closed;

        MetalRenderPipeline(MetalNative mtl, long id, long vertLib, long fragLib, int[] texelFmtByBinding, float depthBiasConst, float depthBiasSlope) {
            this.mtl = mtl; this.id = id; this.vertLib = vertLib; this.fragLib = fragLib;
            this.texelFmtByBinding = texelFmtByBinding;
            this.depthBiasConst = depthBiasConst;
            this.depthBiasSlope = depthBiasSlope;
        }

        @Override public boolean isClosed() { return closed; }
        @Override public void close() {
            if (!closed) {
                closed = true;
                mtl.destroyPipeline(id);
                mtl.destroyLibrary(vertLib);
                if (fragLib != vertLib) mtl.destroyLibrary(fragLib);
            }
        }
    }

    static final class MetalSurfaceBackend implements GpuSurfaceBackend {
        private final MetalNative mtl;
        private final long metalView;
        private final long layerPtr;
        private long lastBlitTexId;
        private boolean closed;

        MetalSurfaceBackend(MetalNative mtl, long sdlWindow) {
            this.mtl = mtl;
            this.metalView = SDLMetal.SDL_Metal_CreateView(sdlWindow);
            if (this.metalView == 0L) throw new IllegalStateException("SDL_Metal_CreateView returned NULL");
            this.layerPtr = SDLMetal.SDL_Metal_GetLayer(this.metalView);
            if (this.layerPtr == 0L) {
                SDLMetal.SDL_Metal_DestroyView(this.metalView);
                throw new IllegalStateException("SDL_Metal_GetLayer returned NULL");
            }
        }

        @Override public boolean isDXGI() { return false; }
        @Override public void configure(GpuSurface.Configuration cfg) throws SurfaceException {
            boolean vsync = cfg.presentMode() == GpuSurface.PresentMode.FIFO
                || cfg.presentMode() == GpuSurface.PresentMode.FIFO_RELAXED;
            mtl.configureLayer(layerPtr, cfg.width(), cfg.height(), vsync);
        }
        @Override public boolean isSuboptimal() { return false; }
        @Override public void acquireNextTexture() throws SurfaceException { lastBlitTexId = 0L; }
        @Override public void blitFromTexture(CommandEncoderBackend enc, GpuTextureView view) {
            lastBlitTexId = ((MetalTexture) view.texture()).id;
        }
        @Override public void present() {
            if (lastBlitTexId != 0L) {
                mtl.presentLayer(layerPtr, lastBlitTexId);
                lastBlitTexId = 0L;
            }
        }
        @Override public Collection<GpuSurface.PresentMode> supportedPresentModes() {
            return List.of(GpuSurface.PresentMode.IMMEDIATE, GpuSurface.PresentMode.FIFO);
        }
        @Override public void close() {
            if (!closed) { closed = true; SDLMetal.SDL_Metal_DestroyView(metalView); }
        }
    }

    /**
     * Fence-gated 4 MiB slab bump allocator for per-frame transient GPU memory.
     * Eliminates per-upload {@code MTLBuffer} creation and guarantees slabs are only
     * recycled after their {@link MetalFence} has signaled on the GPU.
     */
    static final class MetalTransientMemory implements TransientMemory {
        private static final long SLAB_BYTES = 4L * 1024L * 1024L;
        private static final int SLAB_USAGE = GpuBuffer.USAGE_MAP_WRITE
            | GpuBuffer.USAGE_COPY_SRC | GpuBuffer.USAGE_COPY_DST
            | GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_INDEX
            | GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
            | GpuBuffer.USAGE_INDIRECT_PARAMETERS;

        private record InFlight(MetalFence fence, List<MetalBuffer> slabs, List<MetalBuffer> oversized) {}

        private final MetalDeviceBackend dev;
        private final List<MetalBuffer> freeSlabs = new ArrayList<>();
        private final List<MetalBuffer> activeSlabs = new ArrayList<>();
        private final List<MetalBuffer> activeOversized = new ArrayList<>();
        private final List<InFlight> inFlight = new ArrayList<>();
        private MetalBuffer curSlab;
        private long curOffset;

        MetalTransientMemory(MetalDeviceBackend dev) { this.dev = dev; }

        void onSubmit(MetalNative mtl) {
            if (!activeSlabs.isEmpty() || !activeOversized.isEmpty()) {
                MetalFence f = new MetalFence(mtl, mtl.createFence());
                inFlight.add(new InFlight(f, new ArrayList<>(activeSlabs), new ArrayList<>(activeOversized)));
                activeSlabs.clear();
                activeOversized.clear();
                curSlab = null;
                curOffset = 0L;
            }
        }

        void reclaimCompleted() {
            int i = 0;
            while (i < inFlight.size()) {
                InFlight inf = inFlight.get(i);
                if (inf.fence().awaitCompletion(0L)) {
                    inf.fence().close();
                    freeSlabs.addAll(inf.slabs());
                    for (MetalBuffer ob : inf.oversized()) ob.close();
                    inFlight.remove(i);
                } else {
                    i++;
                }
            }
        }

        void closeAll() {
            for (InFlight inf : inFlight) {
                inf.fence().close();
                for (MetalBuffer b : inf.slabs()) b.close();
                for (MetalBuffer b : inf.oversized()) b.close();
            }
            inFlight.clear();
            for (MetalBuffer b : activeSlabs) b.close();
            for (MetalBuffer b : activeOversized) b.close();
            for (MetalBuffer b : freeSlabs) b.close();
            activeSlabs.clear(); activeOversized.clear(); freeSlabs.clear();
            curSlab = null; curOffset = 0L;
        }

        private static long alignUp(long v, long a) {
            long mask = a - 1L;
            return (v + mask) & ~mask;
        }

        @Override public ByteBuffer allocateCpu(long size, long align, long a, long b) {
            return ByteBuffer.allocateDirect((int) Math.max(1L, size)).order(ByteOrder.nativeOrder());
        }
        @Override public GpuBufferSlice.MappedView allocateStaging(long size, long align, int usage, long a, long b) {
            return allocateGpuMapped(size, align, usage | GpuBuffer.USAGE_COPY_SRC | GpuBuffer.USAGE_MAP_WRITE, a, b);
        }
        @Override public GpuBufferSlice allocateGpu(long size, long align, int usage, long a, long b) {
            long need = Math.max(1L, size);
            long effAlign = Math.max(256L, Long.highestOneBit(Math.max(1L, align)));
            if (effAlign < align) effAlign <<= 1;
            if (need > SLAB_BYTES) {
                MetalBuffer ob = (MetalBuffer) dev.createBuffer(null, usage | SLAB_USAGE, need);
                activeOversized.add(ob);
                return ob.slice();
            }
            if (curSlab != null) {
                long off = alignUp(curOffset, effAlign);
                if (off + need <= SLAB_BYTES) {
                    curOffset = off + need;
                    return new GpuBufferSlice(curSlab, off, need);
                }
            }
            reclaimCompleted();
            curSlab = freeSlabs.isEmpty()
                ? (MetalBuffer) dev.createBuffer(null, SLAB_USAGE, SLAB_BYTES)
                : freeSlabs.remove(freeSlabs.size() - 1);
            activeSlabs.add(curSlab);
            curOffset = need;
            return new GpuBufferSlice(curSlab, 0L, need);
        }
        @Override public GpuBufferSlice.MappedView allocateGpuMapped(long size, long align, int usage, long a, long b) {
            GpuBufferSlice sl = allocateGpu(size, align, usage | GpuBuffer.USAGE_MAP_WRITE, a, b);
            return sl.map(false, true);
        }
        @Override public GpuBufferSlice uploadStaging(List<ByteBuffer> bufs, long align, int usage, long a, long b) {
            return uploadGpu(bufs, align, usage | GpuBuffer.USAGE_COPY_SRC, a, b);
        }
        @Override public GpuBufferSlice uploadGpu(List<ByteBuffer> bufs, long align, int usage, long a, long b) {
            long total = 0L;
            for (ByteBuffer bb : bufs) total += bb.remaining();
            GpuBufferSlice.MappedView mv = allocateGpuMapped(total, align, usage, a, b);
            ByteBuffer dst = mv.data();
            for (ByteBuffer bb : bufs) dst.put(bb.duplicate());
            mv.close();
            return mv.slice();
        }
        @Override public List<GpuBufferSlice> multiUploadStaging(List<ByteBuffer> bufs, long align, int usage) {
            return multiUploadGpu(bufs, align, usage | GpuBuffer.USAGE_COPY_SRC);
        }
        @Override public List<GpuBufferSlice> multiUploadGpu(List<ByteBuffer> bufs, long align, int usage) {
            List<GpuBufferSlice> out = new ArrayList<>(bufs.size());
            for (ByteBuffer bb : bufs) out.add(uploadGpu(List.of(bb), align, usage, 0L, 0L));
            return out;
        }
    }

    /**
     * Defers uniform binding until draw time (matching {@code VulkanRenderPass.pushDescriptors})
     * so {@code setUniform} may be called before or after {@code setPipeline} and every
     * {@code TEXEL_BUFFER} always binds with its exact pipeline-declared {@link GpuFormat}.
     */
    static final class MetalRenderPassBackend implements RenderPassBackend {
        private final MetalNative mtl;
        private final Object[] uniforms = new Object[32];
        private MetalRenderPipeline currentPipe;
        private boolean uniformsDirty;
        private float lastBiasConst;
        private float lastBiasSlope;

        MetalRenderPassBackend(MetalNative mtl) { this.mtl = mtl; }

        void resetForPass() {
            java.util.Arrays.fill(uniforms, null);
            currentPipe = null;
            uniformsDirty = false;
            lastBiasConst = 0.0f;
            lastBiasSlope = 0.0f;
        }

        private void flushUniforms() {
            if (!uniformsDirty || currentPipe == null) return;
            uniformsDirty = false;
            int[] tfMap = currentPipe.texelFmtByBinding;
            for (int slot = 0; slot < uniforms.length; slot++) {
                Object value = uniforms[slot];
                if (value == null) continue;
                if (value instanceof GpuBufferSlice sl) {
                    MetalBuffer mb = (MetalBuffer) sl.buffer();
                    int tf = slot < tfMap.length ? tfMap[slot] : 0;
                    if (tf != 0) mtl.setTexelBuffer(slot, mb.id, sl.offset(), sl.length(), tf);
                    else if ((mb.usage() & GpuBuffer.USAGE_UNIFORM) != 0) mtl.setUniformBuffer(slot, mb.id, sl.offset(), sl.length());
                } else if (value instanceof MetalBuffer mb) {
                    int tf = slot < tfMap.length ? tfMap[slot] : 0;
                    if (tf != 0) mtl.setTexelBuffer(slot, mb.id, 0L, mb.size(), tf);
                    else if ((mb.usage() & GpuBuffer.USAGE_UNIFORM) != 0) mtl.setUniformBuffer(slot, mb.id, 0L, mb.size());
                } else if (value instanceof TextureViewAndSampler tvs) {
                    mtl.setUniformTexture(slot, ((MetalTextureView) tvs.view()).id, ((MetalSampler) tvs.sampler()).id);
                } else {
                    throw new UnsupportedOperationException("Unsupported Metal uniform value: " + value.getClass().getName());
                }
            }
        }

        @Override public void nextSubpass() { throw new UnsupportedOperationException("Metal backend does not support multi-subpass"); }
        @Override public void pushDebugGroup(Supplier<String> label) {}
        @Override public void popDebugGroup() {}
        @Override public void setPipeline(BackendRenderPipeline pipe) {
            currentPipe = (MetalRenderPipeline) pipe;
            mtl.setPipeline(currentPipe.id);
            if (currentPipe.depthBiasConst != lastBiasConst || currentPipe.depthBiasSlope != lastBiasSlope) {
                lastBiasConst = currentPipe.depthBiasConst;
                lastBiasSlope = currentPipe.depthBiasSlope;
                mtl.setDepthBias(lastBiasConst, lastBiasSlope, 0.0f);
            }
            uniformsDirty = true;
        }
        @Override public void setUniform(int slot, Object value) {
            if (slot < 0 || slot >= uniforms.length) {
                throw new IllegalArgumentException("Metal uniform slot out of range: " + slot);
            }
            uniforms[slot] = value;
            uniformsDirty = true;
        }
        @Override public void pushConstants(ByteBuffer data) { mtl.pushConstants(data); }
        @Override public void setViewport(int x, int y, int w, int h) { mtl.setViewport(x, y, w, h); }
        @Override public void enableScissor(int x, int y, int w, int h) { mtl.enableScissor(x, y, w, h); }
        @Override public void disableScissor() { mtl.disableScissor(); }
        @Override public void setVertexBuffer(int slot, GpuBufferSlice sl) {
            mtl.setVertexBuffer(MetalNative.VBO_SLOT_BASE + slot, ((MetalBuffer) sl.buffer()).id, sl.offset(), sl.length());
        }
        @Override public void setIndexBuffer(GpuBuffer buf, IndexType ty) {
            mtl.setIndexBuffer(((MetalBuffer) buf).id, ty == IndexType.SHORT ? 0 : 1);
        }
        @Override public void drawIndexed(int ic, int inst, int fi, int vo, int fInst) { flushUniforms(); mtl.drawIndexed(ic, inst, fi, vo, fInst); }
        @Override public void multiDrawIndexed(IntBuffer cmds, int a, int b, int c) {
            throw new UnsupportedOperationException("multiDrawDirectInterleaved is disabled on Metal");
        }
        @Override public void multiDrawIndexed(PointerBuffer offsets, IntBuffer counts, IntBuffer baseVerts, int count) {
            throw new UnsupportedOperationException("multiDrawDirectSeparate is disabled on Metal");
        }
        @Override public void drawIndexedIndirect(GpuBufferSlice args, int count) {
            flushUniforms();
            mtl.drawIndexedIndirect(((MetalBuffer) args.buffer()).id, args.offset(), args.length(), count);
        }
        @Override public void draw(int vc, int ic, int fv, int fi) { flushUniforms(); mtl.draw(vc, ic, fv, fi); }
        @Override public void multiDraw(IntBuffer cmds, int a, int b, int c) {
            throw new UnsupportedOperationException("multiDrawDirectInterleaved is disabled on Metal");
        }
        @Override public void multiDraw(IntBuffer firsts, IntBuffer counts, int count) {
            throw new UnsupportedOperationException("multiDrawDirectSeparate is disabled on Metal");
        }
        @Override public void drawIndirect(GpuBufferSlice args, int count) {
            flushUniforms();
            mtl.drawIndirect(((MetalBuffer) args.buffer()).id, args.offset(), args.length(), count);
        }
        @Override public void writeTimestamp(GpuQueryPool pool, int idx) {}
    }

    static final class MetalCommandEncoderBackend implements CommandEncoderBackend {
        private final MetalNative mtl;
        private final MetalTransientMemory transientMem;
        private final MetalRenderPassBackend pass;
        private final Arena scratchArena = Arena.ofAuto();
        private final MemorySegment rpDescScratch = scratchArena.allocate(48, 8);
        private final MemorySegment colorAttScratch = scratchArena.allocate(32L * 8L, 8);

        MetalCommandEncoderBackend(MetalDeviceBackend dev) {
            this.mtl = dev.mtl;
            this.transientMem = dev.transientMem;
            this.pass = new MetalRenderPassBackend(dev.mtl);
        }

        @Override public void submit() { transientMem.onSubmit(mtl); mtl.submit(); transientMem.reclaimCompleted(); }
        @Override public TransientMemory transientMemory() { return transientMem; }

        @Override public RenderPassBackend createRenderPass(RenderPassDescriptor desc) {
            List<RenderPassDescriptor.Attachment> atts = desc.attachments();
            List<RenderPassDescriptor.Attachment> colors = new ArrayList<>();
            RenderPassDescriptor.Attachment depth = null;
            for (RenderPassDescriptor.Attachment a : atts) {
                GpuFormat fmt = a.textureView().texture().getFormat();
                if (fmt.hasDepthAspect() || fmt.hasStencilAspect()) depth = a;
                else colors.add(a);
            }
            {
                // MsysMtlRenderPassDesc (48 B): 4*u32(0..16), u64 depthView(16), u32 dLoad(24), u32 dStore(28), f64 clearDepth(32), u32 clearStencil(40), pad(44)
                MemorySegment rd = rpDescScratch;
                rd.fill((byte) 0);
                var ra = desc.renderArea();
                rd.set(ValueLayout.JAVA_INT, 0, ra.x());
                rd.set(ValueLayout.JAVA_INT, 4, ra.y());
                rd.set(ValueLayout.JAVA_INT, 8, ra.width());
                rd.set(ValueLayout.JAVA_INT, 12, ra.height());
                if (depth != null) {
                    rd.set(ValueLayout.JAVA_LONG, 16, ((MetalTextureView) depth.textureView()).id);
                    rd.set(ValueLayout.JAVA_INT, 24, depth.clearValue() != null ? 1 : (depth.load() ? 0 : 2));
                    rd.set(ValueLayout.JAVA_INT, 28, depth.store() ? 0 : 1);
                    rd.set(ValueLayout.JAVA_DOUBLE, 32, depth.clearValue() != null ? depth.clearValue().depth() : 1.0);
                    rd.set(ValueLayout.JAVA_INT, 40, depth.clearValue() != null ? Byte.toUnsignedInt(depth.clearValue().stencil()) : 0);
                }
                // MsysMtlColorAtt (32 B each): u64 view(0), u32 load(8), u32 store(12), 4*f32 clear(16..32)
                MemorySegment cs = colors.isEmpty() ? MemorySegment.NULL : colorAttScratch;
                for (int i = 0; i < colors.size(); i++) {
                    var ca = colors.get(i);
                    long o = 32L * i;
                    cs.set(ValueLayout.JAVA_LONG, o, ((MetalTextureView) ca.textureView()).id);
                    cs.set(ValueLayout.JAVA_INT, o + 8, ca.clearValue() != null ? 1 : (ca.load() ? 0 : 2));
                    cs.set(ValueLayout.JAVA_INT, o + 12, ca.store() ? 0 : 1);
                    Vector4fc cv = ca.clearValue() != null ? ca.clearValue().color() : null;
                    cs.set(ValueLayout.JAVA_FLOAT, o + 16, cv != null ? cv.x() : 0f);
                    cs.set(ValueLayout.JAVA_FLOAT, o + 20, cv != null ? cv.y() : 0f);
                    cs.set(ValueLayout.JAVA_FLOAT, o + 24, cv != null ? cv.z() : 0f);
                    cs.set(ValueLayout.JAVA_FLOAT, o + 28, cv != null ? cv.w() : 1f);
                }
                mtl.beginRenderPass(rd, cs, colors.size());
            }
            pass.resetForPass();
            return pass;
        }

        @Override public void submitRenderPass() { mtl.endRenderPass(); }
        @Override public void clearColorTexture(GpuTexture tex, Vector4fc c) {
            mtl.clearColorTexture(((MetalTexture) tex).id, c.x(), c.y(), c.z(), c.w());
        }
        @Override public void clearColorAndDepthTextures(GpuTexture col, Vector4fc c, GpuTexture dep, double d) {
            clearColorTexture(col, c);
            clearDepthTexture(dep, d);
        }
        @Override public void clearDepthTexture(GpuTexture tex, double d) {
            mtl.clearDepthTexture(((MetalTexture) tex).id, d);
        }
        @Override public void clearStencilTexture(GpuTexture tex, byte s) {
            mtl.clearStencilTexture(((MetalTexture) tex).id, Byte.toUnsignedInt(s));
        }
        @Override public void writeToBuffer(GpuBufferSlice dst, ByteBuffer data) {
            int rem = data.remaining();
            if (rem == 0) return;
            long dstOff = dst.offset();
            long dstId = ((MetalBuffer) dst.buffer()).id;
            // Stage 4-byte-aligned writes through the fence-gated transient slab ring and copy on
            // the GPU timeline so in-flight frames never suffer CPU/GPU write-after-read tearing.
            if ((rem & 3) == 0 && (dstOff & 3L) == 0L) {
                GpuBufferSlice.MappedView mv = transientMem.allocateStaging(rem, 16L, GpuBuffer.USAGE_COPY_SRC, 0L, 0L);
                mv.data().put(data.duplicate());
                mv.close();
                GpuBufferSlice st = mv.slice();
                mtl.copyBuffer(((MetalBuffer) st.buffer()).id, st.offset(), dstId, dstOff, rem);
                return;
            }
            mtl.writeBuffer(dstId, dstOff, data);
        }
        @Override public void copyToBuffer(GpuBufferSlice src, GpuBufferSlice dst) {
            mtl.copyBuffer(((MetalBuffer) src.buffer()).id, src.offset(), ((MetalBuffer) dst.buffer()).id, dst.offset(), src.length());
        }
        @Override public void writeToTexture(GpuTexture tex, ByteBuffer data, int mip, int layer, int x, int y, int w, int h) {
            mtl.writeTexture(((MetalTexture) tex).id, mip, layer, x, y, w, h, data);
        }
        @Override public void copyBufferToTexture(GpuBufferSlice src, int skipPx, int skipRows, int rowLen, int imgH, GpuTexture dst, int x, int y, int w, int h, int mip, int layer) {
            int bpp = dst.getFormat().blockSize();
            int rowBytes = (rowLen > 0 ? rowLen : w) * bpp;
            long off = src.offset() + (long) skipRows * rowBytes + (long) skipPx * bpp;
            mtl.copyBufferToTexture(((MetalBuffer) src.buffer()).id, off, rowBytes, ((MetalTexture) dst).id, mip, layer, x, y, w, h);
        }
        @Override public void copyTextureToBuffer(GpuTexture src, GpuBuffer dst, long off, int mip, int x, int y, int w, int h) {
            mtl.copyTextureToBuffer(((MetalTexture) src).id, ((MetalBuffer) dst).id, off, mip, x, y, w, h);
        }
        @Override public void copyTextureToTexture(GpuTexture src, GpuTexture dst, int mip, int dx, int dy, int sx, int sy, int w, int h) {
            mtl.copyTextureToTexture(((MetalTexture) src).id, ((MetalTexture) dst).id, mip, sx, sy, dx, dy, w, h);
        }
        @Override public GpuFence createFence() { return new MetalFence(mtl, mtl.createFence()); }
        @Override public void writeTimestamp(GpuQueryPool pool, int idx) {}
    }

    static final class MetalDeviceBackend implements GpuDeviceBackend {
        final MetalNative mtl;
        final MetalTransientMemory transientMem;
        private final boolean debug;
        private final DeviceInfo info;

        MetalDeviceBackend(MetalNative mtl, GpuDebugOptions debugOpts) {
            this.mtl = mtl;
            this.transientMem = new MetalTransientMemory(this);
            this.debug = debugOpts != null && debugOpts.useValidationLayers();
            int fm = mtl.featuresMask();
            DeviceFeatures feats = new DeviceFeatures(
                false,
                (fm & (1 << 1)) != 0,
                (fm & (1 << 2)) != 0,
                false,
                false,
                false,
                (fm & (1 << 6)) != 0,
                (fm & (1 << 7)) != 0,
                (fm & (1 << 8)) != 0
            );
            DeviceLimits limits = new DeviceLimits(
                16, mtl.minUniformAlignment(), mtl.maxTextureSize(),
                mtl.maxBufferLength(), 0, 1, 67_108_864
            );
            this.info = new DeviceInfo(
                mtl.deviceName(), "Apple", "Metal 3 (Marrow native)", true, "Metal",
                1.0f, limits, feats, Set.of(), new HintsAndWorkarounds(false, false, false, false),
                DeviceType.INTEGRATED
            );
        }

        @Override public GpuSurfaceBackend createSurface(long window, BooleanSupplier a, boolean b) {
            return new MetalSurfaceBackend(mtl, window);
        }
        @Override public CommandEncoderBackend createCommandEncoder() { return new MetalCommandEncoderBackend(this); }
        @Override public GpuSampler createSampler(AddressMode u, AddressMode v, FilterMode min, FilterMode mag, int aniso, OptionalDouble maxLod) {
            long id = mtl.createSampler(
                u == AddressMode.REPEAT ? 0 : 1, v == AddressMode.REPEAT ? 0 : 1,
                min == FilterMode.NEAREST ? 0 : 1, mag == FilterMode.NEAREST ? 0 : 1,
                Math.max(1, Math.min(16, aniso)), maxLod.isPresent(), maxLod.isPresent() ? (float) maxLod.getAsDouble() : 0f);
            return new MetalSampler(mtl, id, u, v, min, mag, aniso, maxLod);
        }
        @Override public GpuTexture createTexture(String label, int usage, GpuFormat fmt, int w, int h, int layers, int mips) {
            int mf = MetalNative.mapFormat(fmt);
            if (mf == 0) throw new UnsupportedOperationException("Unsupported Metal GpuFormat: " + fmt);
            long id = mtl.createTexture(usage, mf, w, h, layers, mips);
            return new MetalTexture(mtl, id, usage, label, fmt, w, h, layers, mips);
        }
        @Override public GpuTextureView createTextureView(GpuTexture tex, int baseMip, int mipLevels) {
            MetalTexture mt = (MetalTexture) tex;
            return new MetalTextureView(mtl, mtl.createTextureView(mt.id, baseMip, mipLevels), mt, baseMip, mipLevels);
        }
        @Override public GpuBuffer createBuffer(Supplier<String> label, int usage, long size) {
            return new MetalBuffer(mtl, mtl.createBuffer(usage, size), usage, size);
        }
        @Override public GpuBuffer createBuffer(Supplier<String> label, int usage, ByteBuffer data) {
            long size = Math.max(1L, data.remaining());
            MetalBuffer b = new MetalBuffer(mtl, mtl.createBuffer(usage | GpuBuffer.USAGE_COPY_DST, size), usage, size);
            if (data.hasRemaining()) mtl.writeBuffer(b.id, 0L, data);
            return b;
        }
        @Override public List<String> getLastDebugMessages() {
            String e = mtl.lastError();
            return e.isEmpty() ? List.of() : List.of(e);
        }
        @Override public boolean isDebuggingEnabled() { return debug; }

        @Override public BackendRenderPipeline.Pending compilePipeline(CompiledRenderPipeline.CreateInfo ci) {
            SpvModule vs = null, fs = null;
            for (SpvModule m : ci.shaders()) {
                if (m.type() == ShaderType.VERTEX) vs = m;
                else if (m.type() == ShaderType.FRAGMENT) fs = m;
            }
            if (vs == null || fs == null) {
                throw new IllegalArgumentException("Pipeline " + ci.name() + " requires both VERTEX and FRAGMENT SpvModule");
            }
            SpvcMslTranslator.TranslatedMsl vm = SpvcMslTranslator.translate(vs);
            SpvcMslTranslator.TranslatedMsl fm = SpvcMslTranslator.translate(fs);
            long vlib = mtl.createMslLibrary(vm.source());
            long flib = 0L;
            long pid = 0L;
            MetalRenderPipeline pipe;
            try {
                flib = mtl.createMslLibrary(fm.source());
                RenderPassLayout.Subpass sp = ci.subpass();
                List<GpuFormat> fmts = sp.renderPassLayout().attachmentFormats();
                int colorCount = sp.colorAttachments().size();
                if (colorCount > 8) throw new UnsupportedOperationException("Metal supports at most 8 color attachments, got " + colorCount);
                int dIdx = sp.depthStencilAttachment();
                GpuFormat dFmt = (dIdx >= 0 && dIdx < fmts.size() && dIdx != RenderPassLayout.ATTACHMENT_UNUSED) ? fmts.get(dIdx) : null;

                DepthStencilState ds = ci.depthStencilState();
                int topo = switch (ci.primitiveTopology()) {
                    case TRIANGLES, QUADS -> 0;
                    case TRIANGLE_FAN -> 5;
                    case TRIANGLE_STRIP -> 1;
                    case LINES, DEBUG_LINES -> 2;
                    case DEBUG_LINE_STRIP -> 3;
                    case POINTS -> 4;
                };
                try (Arena arena = Arena.ofConfined()) {
                    var vbList = ci.vertexBuffers();
                    var vaList = ci.attribBindings();
                    MemorySegment vbs = vbList.isEmpty() ? MemorySegment.NULL : arena.allocate(12L * vbList.size(), 4);
                    for (int i = 0; i < vbList.size(); i++) {
                        var vb = vbList.get(i);
                        long o = 12L * i;
                        vbs.set(ValueLayout.JAVA_INT, o, MetalNative.VBO_SLOT_BASE + vb.bufferSlot());
                        vbs.set(ValueLayout.JAVA_INT, o + 4, vb.stride());
                        vbs.set(ValueLayout.JAVA_INT, o + 8, vb.stepRate());
                    }
                    MemorySegment vas = vaList.isEmpty() ? MemorySegment.NULL : arena.allocate(16L * vaList.size(), 4);
                    for (int i = 0; i < vaList.size(); i++) {
                        var va = vaList.get(i);
                        int vf = MetalNative.mapVertexFormat(va.format());
                        if (vf == 0) throw new UnsupportedOperationException("Unsupported Metal vertex format " + va.format() + " in " + ci.name());
                        long o = 16L * i;
                        vas.set(ValueLayout.JAVA_INT, o, va.location());
                        vas.set(ValueLayout.JAVA_INT, o + 4, MetalNative.VBO_SLOT_BASE + va.bufferSlot());
                        vas.set(ValueLayout.JAVA_INT, o + 8, va.offset());
                        vas.set(ValueLayout.JAVA_INT, o + 12, vf);
                    }
                    // MsysMtlColorTargetDesc (36 B): u32 format(0) + MsysMtlBlendDesc(4..36)
                    MemorySegment cts = colorCount == 0 ? MemorySegment.NULL : arena.allocate(36L * colorCount, 4);
                    if (colorCount > 0) cts.fill((byte) 0);
                    List<ColorTargetState> ctStates = ci.colorTargetStates();
                    for (int i = 0; i < colorCount; i++) {
                        GpuFormat cFmt = fmts.get(sp.colorAttachments().getByte(i));
                        int mf = MetalNative.mapFormat(cFmt);
                        if (mf == 0) throw new UnsupportedOperationException("Unsupported Metal color target format " + cFmt + " in " + ci.name());
                        ColorTargetState ct = i < ctStates.size() ? ctStates.get(i) : ColorTargetState.DEFAULT;
                        long o = 36L * i;
                        cts.set(ValueLayout.JAVA_INT, o, mf);
                        cts.set(ValueLayout.JAVA_INT, o + 32, ct.writeMask());
                        if (ct.blendFunction().isPresent()) {
                            var bf = ct.blendFunction().get();
                            cts.set(ValueLayout.JAVA_INT, o + 4, 1);
                            cts.set(ValueLayout.JAVA_INT, o + 8, bf.color().sourceFactor().ordinal());
                            cts.set(ValueLayout.JAVA_INT, o + 12, bf.color().destFactor().ordinal());
                            cts.set(ValueLayout.JAVA_INT, o + 16, bf.color().op().ordinal());
                            cts.set(ValueLayout.JAVA_INT, o + 20, bf.alpha().sourceFactor().ordinal());
                            cts.set(ValueLayout.JAVA_INT, o + 24, bf.alpha().destFactor().ordinal());
                            cts.set(ValueLayout.JAVA_INT, o + 28, bf.alpha().op().ordinal());
                        }
                    }
                    pid = mtl.compilePipelineMrt(
                        vlib, flib, vm.entryPoint(), fm.entryPoint(),
                        MetalNative.mapFormat(dFmt),
                        topo, ci.polygonMode() == PolygonMode.WIREFRAME, ci.cull(),
                        dFmt != null && dFmt.hasDepthAspect() && ds != null,
                        dFmt != null && dFmt.hasDepthAspect() && ds != null && ds.writeDepth(),
                        (dFmt != null && dFmt.hasDepthAspect() && ds != null) ? ds.depthTest().ordinal() : 0,
                        ci.pushConstantsSize(), vbs, vbList.size(), vas, vaList.size(), cts, colorCount
                    );
                    if (dFmt != null && dFmt.hasStencilAspect() && ds != null && ds.stencilTest() != null) {
                        var st = ds.stencilTest();
                        MemorySegment sf = arena.allocate(28, 4);
                        MemorySegment sb = arena.allocate(28, 4);
                        writeStencilFace(sf, st.front());
                        writeStencilFace(sb, st.back());
                        mtl.setPipelineStencil(pid, sf, sb);
                    }
                }
                int maxB = -1;
                for (var u : ci.uniforms()) {
                    if (u.type() == UniformType.TEXEL_BUFFER && u.binding() > maxB) maxB = u.binding();
                }
                int[] tfMap = maxB >= 0 ? new int[maxB + 1] : new int[0];
                for (var u : ci.uniforms()) {
                    if (u.type() == UniformType.TEXEL_BUFFER) {
                        int mf = MetalNative.mapFormat(u.gpuFormat());
                        if (mf == 0) throw new UnsupportedOperationException("Unsupported Metal texel buffer format " + u.gpuFormat() + " in " + ci.name());
                        tfMap[u.binding()] = mf;
                    }
                }
                float biasC = (dFmt != null && ds != null) ? ds.depthBiasConstant() : 0.0f;
                float biasS = (dFmt != null && ds != null) ? ds.depthBiasScaleFactor() : 0.0f;
                pipe = new MetalRenderPipeline(mtl, pid, vlib, flib, tfMap, biasC, biasS);
            } catch (RuntimeException | Error ex) {
                if (pid != 0L) mtl.destroyPipeline(pid);
                if (flib != 0L) mtl.destroyLibrary(flib);
                mtl.destroyLibrary(vlib);
                throw ex;
            }
            return () -> pipe;
        }

        private static void writeStencilFace(MemorySegment seg, com.mojang.renderpearl.api.pipeline.StencilTest.PerFace f) {
            seg.set(ValueLayout.JAVA_INT, 0, f.fail().ordinal());
            seg.set(ValueLayout.JAVA_INT, 4, f.pass().ordinal());
            seg.set(ValueLayout.JAVA_INT, 8, f.depthFail().ordinal());
            seg.set(ValueLayout.JAVA_INT, 12, f.compare().ordinal());
            seg.set(ValueLayout.JAVA_INT, 16, Byte.toUnsignedInt(f.compareMask()));
            seg.set(ValueLayout.JAVA_INT, 20, Byte.toUnsignedInt(f.writeMask()));
            seg.set(ValueLayout.JAVA_INT, 24, Byte.toUnsignedInt(f.reference()));
        }

        @Override public void close() { transientMem.closeAll(); mtl.shutdown(); }
        @Override public GpuQueryPool createTimestampQueryPool(int size) { return new MetalQueryPool(size); }
        @Override public long getTimestampCalibrationOffset() { return 0L; }
        @Override public DeviceInfo getDeviceInfo() { return info; }
    }
}