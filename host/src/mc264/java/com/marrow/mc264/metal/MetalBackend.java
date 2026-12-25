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
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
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
import com.mojang.renderpearl.util.PlatformUtil;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
    private static final String LIB_FILE_NAME = "libmarrow_metal.dylib";
    private static final Runnable NOOP_CLOSE = () -> {};
    private static final int MAX_MULTI_DRAW_COUNT = 65_536;

    private final Path dylibPath;
    private MetalNative mtl;

    public MetalBackend() {
        this(resolveDefaultDylibPath());
    }

    public MetalBackend(Path dylibPath) {
        this.dylibPath = Objects.requireNonNull(dylibPath, "dylibPath");
    }

    /**
     * Generates mipmaps for {@code tex} via Metal's hardware blit encoder when {@code tex} is a
     * live {@link MetalTexture} with a supported format. Returns {@code false} on non-Metal
     * backends, closed textures, older dylibs, or unsupported formats.
     */
    public static boolean tryGenerateMipmaps(GpuTexture tex) {
        if (!(tex instanceof MetalTexture mt) || mt.isClosed()) {
            return false;
        }
        return mt.mtl.tryGenerateMipmaps(mt.id);
    }

    /**
     * Maps a Renderpearl {@link PrimitiveTopology} to {@code MsysMtlPipelineDesc.topology},
     * matching {@code VulkanConst.toVk(PrimitiveTopology)}. Vanilla expands {@code LINES} and
     * {@code QUADS} into indexed triangle lists (via {@code RenderSystem.getSequentialBuffer}
     * and {@code rendertype_lines.vsh}), so only {@code DEBUG_LINES} maps to raw Metal lines.
     */
    public static int mapTopology(PrimitiveTopology topology) {
        return switch (Objects.requireNonNull(topology, "topology")) {
            case TRIANGLES, QUADS, LINES -> 0;
            case TRIANGLE_STRIP -> 1;
            case DEBUG_LINES -> 2;
            case DEBUG_LINE_STRIP -> 3;
            case POINTS -> 4;
            case TRIANGLE_FAN -> 5;
        };
    }

    /**
     * Resolves {@code libmarrow_metal.dylib} from {@code -Dmarrow.metal.dylib}, then as a sibling
     * of {@code -Dmarrow.dll} or {@code marrow-agent-core.jar}, falling back to the working directory.
     */
    public static Path resolveDefaultDylibPath() {
        String explicit = System.getProperty(LIB_PATH_PROP);
        if (explicit != null && !explicit.isBlank()) {
            return Path.of(explicit.trim());
        }
        String dllProp = System.getProperty("marrow.dll");
        if (dllProp != null && !dllProp.isBlank()) {
            Path dllParent = Path.of(dllProp.trim()).toAbsolutePath().getParent();
            if (dllParent != null) {
                Path candidate = dllParent.resolve(LIB_FILE_NAME);
                if (Files.isRegularFile(candidate)) return candidate;
            }
        }
        try {
            CodeSource cs = MetalBackend.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                Path loc = Path.of(cs.getLocation().toURI()).toAbsolutePath();
                Path dir = Files.isDirectory(loc) ? loc : loc.getParent();
                if (dir != null) {
                    Path candidate = dir.resolve(LIB_FILE_NAME);
                    if (Files.isRegularFile(candidate)) return candidate;
                }
            }
        } catch (URISyntaxException | IllegalArgumentException | SecurityException ignored) {
            // Fall through to default relative path.
        }
        return Path.of(LIB_FILE_NAME);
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

    /**
     * Queries the active Metal 3 device's memory into {@code out3 = [budgetBytes, usedBytes, flags]}.
     * Returns {@code false} (and zeroes {@code out3}) when Metal is not loaded or the dylib
     * predates {@code msys_mtl_memory_info}.
     */
    public static boolean queryMemoryInfo(long[] out3) {
        if (out3 != null && out3.length >= 3) {
            out3[0] = 0L;
            out3[1] = 0L;
            out3[2] = 0L;
        }
        MetalNative loaded = MetalNative.loadedInstance();
        return loaded != null && loaded.queryMemoryInfo(out3);
    }

    static final class MetalBuffer extends BaseGpuBuffer {
        final MetalNative mtl;
        final long id;
        final MemorySegment baseSeg;
        final ByteBuffer baseBb; // non-null when size <= Integer.MAX_VALUE
        private boolean closed;

        MetalBuffer(MetalNative mtl, long id, int usage, long size) {
            super(usage, size);
            this.mtl = mtl;
            this.id = id;
            this.baseSeg = mtl.bufferSegment(id, size);
            this.baseBb = size <= Integer.MAX_VALUE ? this.baseSeg.asByteBuffer() : null;
        }

        void copyFrom(long dstOffset, ByteBuffer src, int length) {
            if (length <= 0) return;
            if (baseBb != null) {
                baseBb.put((int) dstOffset, src, src.position(), length);
            } else {
                baseSeg.asSlice(dstOffset, length).asByteBuffer().put(0, src, src.position(), length);
            }
        }

        @Override public boolean isClosed() { return closed; }
        @Override public void close() {
            if (!closed) { closed = true; mtl.destroyBuffer(id); }
        }
        @Override public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
            checkCanBeUsed();
            if (offset < 0L || length < 0L || offset > size() - length) {
                throw new IndexOutOfBoundsException("Map range [" + offset + ", +" + length + ") exceeds buffer size " + size());
            }
            ByteBuffer bb = baseBb != null
                ? baseBb.slice((int) offset, (int) length).order(ByteOrder.nativeOrder())
                : baseSeg.asSlice(offset, length).asByteBuffer().order(ByteOrder.nativeOrder());
            return new GpuBufferSlice.MappedView(new GpuBufferSlice(this, offset, length), bb, NOOP_CLOSE);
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

    /** Coalesced submit-index fence matching {@code VulkanCommandEncoder$1} (1 signal per submit). */
    static final class MetalFence implements GpuFence {
        private final MetalCommandEncoderBackend encoder;
        private final long submitIndex;
        private boolean completed;

        MetalFence(MetalCommandEncoderBackend encoder, long submitIndex) {
            this.encoder = encoder;
            this.submitIndex = submitIndex;
        }

        @Override public boolean awaitCompletion(long timeoutNs) {
            if (!completed) {
                completed = encoder.awaitSubmitCompletion(submitIndex, timeoutNs);
            }
            return completed;
        }
        @Override public void close() {
            completed = true;
        }
    }

    /**
     * Placeholder timestamp query pool. Apple Silicon TBDR lacks
     * {@code MTLCounterSamplingPointAtDrawBoundary}; per-command-buffer GPU timing is exposed
     * via {@code MARROW_MTL_GPU_STATS=1} and {@code msys_mtl_get_gpu_stats}.
     */
    static final class MetalQueryPool implements GpuQueryPool {
        private final int size;
        MetalQueryPool(int size) { this.size = size; }
        @Override public int size() { return size; }
        @Override public OptionalLong getValue(int idx) {
            if (idx < 0 || idx >= size) throw new IndexOutOfBoundsException(idx);
            return OptionalLong.empty();
        }
        @Override public OptionalLong[] getValues(int start, int count) {
            if (start < 0 || count < 0 || start + count > size) {
                throw new IndexOutOfBoundsException("Query range [" + start + ", +" + count + ") exceeds pool size " + size);
            }
            OptionalLong[] out = new OptionalLong[count];
            Arrays.fill(out, OptionalLong.empty());
            return out;
        }
        @Override public void close() {}
    }

    static final class MetalRenderPipeline implements BackendRenderPipeline {
        final MetalNative mtl;
        final long id;
        final int[] texelFmtByBinding;
        final int texelSlotMask;
        final float depthBiasConst;
        final float depthBiasSlope;
        private boolean closed;

        MetalRenderPipeline(MetalNative mtl, long id, int[] texelFmtByBinding, int texelSlotMask, float depthBiasConst, float depthBiasSlope) {
            this.mtl = mtl;
            this.id = id;
            this.texelFmtByBinding = texelFmtByBinding;
            this.texelSlotMask = texelSlotMask;
            this.depthBiasConst = depthBiasConst;
            this.depthBiasSlope = depthBiasSlope;
        }

        @Override public boolean isClosed() { return closed; }
        @Override public void close() {
            if (!closed) {
                closed = true;
                mtl.destroyPipeline(id);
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
     * Submit-index-gated 4 MiB slab bump allocator for per-frame transient GPU memory, plus
     * a pooled 512 KiB direct-buffer bump allocator for {@link #allocateCpu} (reset on submit,
     * matching {@code VulkanTransientMemory}).
     */
    static final class MetalTransientMemory implements TransientMemory {
        private static final long SLAB_BYTES = 4L * 1024L * 1024L;
        private static final int MAX_FREE_SLABS = 4;
        private static final int CPU_SLAB_BYTES = 512 * 1024;
        private static final int CPU_SLAB_ALIGN = 64;
        private static final int MAX_FREE_CPU_SLABS = 4;
        private static final MetalBuffer[] EMPTY_BUFS = new MetalBuffer[0];
        private static final int SLAB_USAGE = GpuBuffer.USAGE_MAP_WRITE
            | GpuBuffer.USAGE_COPY_SRC | GpuBuffer.USAGE_COPY_DST
            | GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_INDEX
            | GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
            | GpuBuffer.USAGE_INDIRECT_PARAMETERS;

        private record InFlight(long submitIndex, MetalBuffer[] slabs, MetalBuffer[] oversized) {}

        private final MetalDeviceBackend dev;
        private final ArrayList<MetalBuffer> freeSlabs = new ArrayList<>();
        private final ArrayList<MetalBuffer> activeSlabs = new ArrayList<>();
        private final ArrayList<MetalBuffer> activeOversized = new ArrayList<>();
        private final ArrayDeque<InFlight> inFlight = new ArrayDeque<>();
        private MetalBuffer curSlab;
        private long curOffset;

        private final ArrayList<ByteBuffer> freeCpuSlabs = new ArrayList<>();
        private final ArrayList<ByteBuffer> activeCpuSlabs = new ArrayList<>();
        private ByteBuffer curCpuSlab;
        private int curCpuOffset;

        MetalTransientMemory(MetalDeviceBackend dev) { this.dev = dev; }

        boolean hasActiveGpu() {
            return !activeSlabs.isEmpty() || !activeOversized.isEmpty();
        }

        void onSubmit(long submitIndex) {
            if (!activeCpuSlabs.isEmpty()) {
                for (int i = 0, n = activeCpuSlabs.size(); i < n; i++) {
                    if (freeCpuSlabs.size() < MAX_FREE_CPU_SLABS) {
                        freeCpuSlabs.add(activeCpuSlabs.get(i));
                    }
                }
                activeCpuSlabs.clear();
                curCpuSlab = null;
                curCpuOffset = 0;
            }
            if (!activeSlabs.isEmpty() || !activeOversized.isEmpty()) {
                MetalBuffer[] slabs = activeSlabs.isEmpty() ? EMPTY_BUFS : activeSlabs.toArray(EMPTY_BUFS);
                MetalBuffer[] over = activeOversized.isEmpty() ? EMPTY_BUFS : activeOversized.toArray(EMPTY_BUFS);
                inFlight.addLast(new InFlight(submitIndex, slabs, over));
                activeSlabs.clear();
                activeOversized.clear();
                curSlab = null;
                curOffset = 0L;
            }
        }

        void reclaimCompleted(long completedSubmitIndex) {
            while (!inFlight.isEmpty()) {
                InFlight inf = inFlight.peekFirst();
                if (inf.submitIndex() > completedSubmitIndex) break;
                inFlight.pollFirst();
                for (MetalBuffer sb : inf.slabs()) {
                    if (freeSlabs.size() < MAX_FREE_SLABS) freeSlabs.add(sb);
                    else sb.close();
                }
                for (MetalBuffer ob : inf.oversized()) ob.close();
            }
        }

        void closeAll() {
            while (!inFlight.isEmpty()) {
                InFlight inf = inFlight.pollFirst();
                for (MetalBuffer b : inf.slabs()) b.close();
                for (MetalBuffer b : inf.oversized()) b.close();
            }
            for (int i = 0; i < activeSlabs.size(); i++) activeSlabs.get(i).close();
            for (int i = 0; i < activeOversized.size(); i++) activeOversized.get(i).close();
            for (int i = 0; i < freeSlabs.size(); i++) freeSlabs.get(i).close();
            activeSlabs.clear();
            activeOversized.clear();
            freeSlabs.clear();
            curSlab = null;
            curOffset = 0L;
            activeCpuSlabs.clear();
            freeCpuSlabs.clear();
            curCpuSlab = null;
            curCpuOffset = 0;
        }

        private static long alignUp(long v, long a) {
            long mask = a - 1L;
            return (v + mask) & ~mask;
        }

        private static long pow2Align(long requested, long minAlign) {
            long eff = Math.max(minAlign, Long.highestOneBit(Math.max(1L, requested)));
            if (eff < requested) eff <<= 1;
            return eff;
        }

        @Override public ByteBuffer allocateCpu(long size, long align, long a, long b) {
            long need = Math.max(1L, size);
            long effAlign = pow2Align(align, 1L);
            if (need > CPU_SLAB_BYTES || effAlign > CPU_SLAB_ALIGN) {
                if (effAlign > 8L) {
                    return Arena.ofAuto().allocate(need, effAlign).asByteBuffer().order(ByteOrder.nativeOrder());
                }
                return ByteBuffer.allocateDirect((int) need).order(ByteOrder.nativeOrder());
            }
            int needI = (int) need;
            if (curCpuSlab != null) {
                int off = (int) alignUp(curCpuOffset, effAlign);
                if (off + needI <= CPU_SLAB_BYTES) {
                    curCpuOffset = off + needI;
                    return curCpuSlab.slice(off, needI).order(ByteOrder.nativeOrder());
                }
            }
            curCpuSlab = freeCpuSlabs.isEmpty()
                ? Arena.ofAuto().allocate(CPU_SLAB_BYTES, CPU_SLAB_ALIGN).asByteBuffer()
                : freeCpuSlabs.remove(freeCpuSlabs.size() - 1);
            activeCpuSlabs.add(curCpuSlab);
            curCpuOffset = needI;
            return curCpuSlab.slice(0, needI).order(ByteOrder.nativeOrder());
        }

        @Override public GpuBufferSlice.MappedView allocateStaging(long size, long align, int usage, long a, long b) {
            return allocateGpuMapped(size, align, usage | GpuBuffer.USAGE_COPY_SRC | GpuBuffer.USAGE_MAP_WRITE, a, b);
        }

        @Override public GpuBufferSlice allocateGpu(long size, long align, int usage, long a, long b) {
            long need = Math.max(1L, size);
            // Metal requires 256 B offset alignment for constant/uniform buffers (and we match 256 B
            // for texel buffers to cover linear texture alignment); 16 B suffices for vertex/index/copy.
            boolean needs256 = (usage & (GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER)) != 0;
            long effAlign = pow2Align(align, needs256 ? 256L : 16L);
            // Reserve 16-byte-padded tail for std140 MSL constant structs at the end of a slab.
            long reserve = (usage & GpuBuffer.USAGE_UNIFORM) != 0 ? alignUp(need, 16L) : need;
            if (reserve > SLAB_BYTES) {
                MetalBuffer ob = (MetalBuffer) dev.createBuffer(null, usage | SLAB_USAGE, need);
                activeOversized.add(ob);
                return ob.slice();
            }
            if (curSlab != null) {
                long off = alignUp(curOffset, effAlign);
                if (off + reserve <= SLAB_BYTES) {
                    curOffset = off + reserve;
                    return new GpuBufferSlice(curSlab, off, need);
                }
            }
            reclaimCompleted(dev.mtl.signaledValue());
            curSlab = freeSlabs.isEmpty()
                ? (MetalBuffer) dev.createBuffer(null, SLAB_USAGE, SLAB_BYTES)
                : freeSlabs.remove(freeSlabs.size() - 1);
            activeSlabs.add(curSlab);
            curOffset = reserve;
            return new GpuBufferSlice(curSlab, 0L, need);
        }

        @Override public GpuBufferSlice.MappedView allocateGpuMapped(long size, long align, int usage, long a, long b) {
            GpuBufferSlice sl = allocateGpu(size, align, usage | GpuBuffer.USAGE_MAP_WRITE, a, b);
            return sl.map(false, true);
        }

        GpuBufferSlice uploadOne(ByteBuffer bb, long align, int usage) {
            int rem = bb.remaining();
            GpuBufferSlice sl = allocateGpu(rem, align, usage | GpuBuffer.USAGE_MAP_WRITE, 0L, 0L);
            if (rem > 0) ((MetalBuffer) sl.buffer()).copyFrom(sl.offset(), bb, rem);
            return sl;
        }

        @Override public GpuBufferSlice uploadStaging(List<ByteBuffer> bufs, long align, int usage, long a, long b) {
            return uploadGpu(bufs, align, usage | GpuBuffer.USAGE_COPY_SRC, a, b);
        }

        @Override public GpuBufferSlice uploadGpu(List<ByteBuffer> bufs, long align, int usage, long a, long b) {
            long total = 0L;
            int n = bufs.size();
            for (int i = 0; i < n; i++) total += bufs.get(i).remaining();
            GpuBufferSlice sl = allocateGpu(total, align, usage | GpuBuffer.USAGE_MAP_WRITE, a, b);
            MetalBuffer mb = (MetalBuffer) sl.buffer();
            long dstOff = sl.offset();
            for (int i = 0; i < n; i++) {
                ByteBuffer bb = bufs.get(i);
                int rem = bb.remaining();
                if (rem > 0) {
                    mb.copyFrom(dstOff, bb, rem);
                    dstOff += rem;
                }
            }
            return sl;
        }

        @Override public List<GpuBufferSlice> multiUploadStaging(List<ByteBuffer> bufs, long align, int usage) {
            return multiUploadGpu(bufs, align, usage | GpuBuffer.USAGE_COPY_SRC);
        }

        @Override public List<GpuBufferSlice> multiUploadGpu(List<ByteBuffer> bufs, long align, int usage) {
            int n = bufs.size();
            List<GpuBufferSlice> out = new ArrayList<>(n);
            for (int i = 0; i < n; i++) out.add(uploadOne(bufs.get(i), align, usage));
            return out;
        }
    }

    /**
     * Defers uniform binding until draw time (matching {@code VulkanRenderPass.pushDescriptors})
     * using a 32-bit {@code dirtyMask} and per-slot deduplication, paired with C-side stage-masked
     * binding and {@code set*BufferOffset:atIndex:} in {@code metal_dispatch.m}.
     */
    static final class MetalRenderPassBackend implements RenderPassBackend {
        private static final int MAX_UNIFORMS = 32;
        private static final int MAX_VBOS = 14; // VBO_SLOT_BASE (16) .. 29 (30 = push constants)
        private static final byte KIND_NONE = 0;
        private static final byte KIND_UBO = 1;
        private static final byte KIND_TEXEL = 2;
        private static final byte KIND_TEX = 3;

        private final MetalNative mtl;
        private final Object[] uniforms = new Object[MAX_UNIFORMS];
        private final byte[] lastKind = new byte[MAX_UNIFORMS];
        private final long[] lastBufId = new long[MAX_UNIFORMS];
        private final long[] lastOff = new long[MAX_UNIFORMS];
        private final long[] lastLen = new long[MAX_UNIFORMS];
        private final int[] lastTexelFmt = new int[MAX_UNIFORMS];
        private final long[] lastViewId = new long[MAX_UNIFORMS];
        private final long[] lastSampId = new long[MAX_UNIFORMS];

        private final long[] lastVboId = new long[MAX_VBOS];
        private final long[] lastVboOff = new long[MAX_VBOS];
        private long lastIboId;
        private int lastIboType = -1;

        private MetalRenderPipeline currentPipe;
        private int dirtyMask;
        private float lastBiasConst;
        private float lastBiasSlope;

        private boolean lastScissorEnabled;
        private int lastScX, lastScY, lastScW, lastScH;
        private boolean hasLastVp;
        private int lastVpX, lastVpY, lastVpW, lastVpH;

        MetalRenderPassBackend(MetalNative mtl) { this.mtl = mtl; }

        void resetForPass() {
            Arrays.fill(uniforms, null);
            Arrays.fill(lastKind, KIND_NONE);
            Arrays.fill(lastVboId, 0L);
            lastIboId = 0L;
            lastIboType = -1;
            currentPipe = null;
            dirtyMask = 0;
            lastBiasConst = 0.0f;
            lastBiasSlope = 0.0f;
            lastScissorEnabled = false;
            hasLastVp = false;
        }

        private void bindBufferSlot(int slot, MetalBuffer mb, long off, long len, int tf) {
            long id = mb.id;
            if (tf != 0) {
                if (lastKind[slot] == KIND_TEXEL && lastBufId[slot] == id && lastOff[slot] == off
                    && lastLen[slot] == len && lastTexelFmt[slot] == tf) {
                    return;
                }
                mtl.setTexelBuffer(slot, id, off, len, tf);
                lastKind[slot] = KIND_TEXEL;
                lastBufId[slot] = id;
                lastOff[slot] = off;
                lastLen[slot] = len;
                lastTexelFmt[slot] = tf;
            } else if ((mb.usage() & GpuBuffer.USAGE_UNIFORM) != 0) {
                if (lastKind[slot] == KIND_UBO && lastBufId[slot] == id && lastOff[slot] == off) {
                    return;
                }
                mtl.setUniformBuffer(slot, id, off, len);
                lastKind[slot] = KIND_UBO;
                lastBufId[slot] = id;
                lastOff[slot] = off;
            }
        }

        private void flushUniforms() {
            int mask = dirtyMask;
            if (mask == 0 || currentPipe == null) return;
            dirtyMask = 0;
            int[] tfMap = currentPipe.texelFmtByBinding;
            int tfLen = tfMap.length;
            while (mask != 0) {
                int slot = Integer.numberOfTrailingZeros(mask);
                mask &= mask - 1;
                Object value = uniforms[slot];
                if (value == null) {
                    lastKind[slot] = KIND_NONE;
                    continue;
                }
                if (value instanceof GpuBufferSlice sl) {
                    int tf = slot < tfLen ? tfMap[slot] : 0;
                    bindBufferSlot(slot, (MetalBuffer) sl.buffer(), sl.offset(), sl.length(), tf);
                } else if (value instanceof MetalBuffer mb) {
                    int tf = slot < tfLen ? tfMap[slot] : 0;
                    bindBufferSlot(slot, mb, 0L, mb.size(), tf);
                } else if (value instanceof TextureViewAndSampler tvs) {
                    long vid = ((MetalTextureView) tvs.view()).id;
                    long sid = ((MetalSampler) tvs.sampler()).id;
                    if (lastKind[slot] == KIND_TEX && lastViewId[slot] == vid && lastSampId[slot] == sid) {
                        continue;
                    }
                    mtl.setUniformTexture(slot, vid, sid);
                    lastKind[slot] = KIND_TEX;
                    lastViewId[slot] = vid;
                    lastSampId[slot] = sid;
                } else {
                    throw new UnsupportedOperationException("Unsupported Metal uniform value: " + value.getClass().getName());
                }
            }
        }

        @Override public void nextSubpass() { throw new UnsupportedOperationException("Metal backend does not support multi-subpass"); }
        @Override public void pushDebugGroup(Supplier<String> label) {}
        @Override public void popDebugGroup() {}
        @Override public void setPipeline(BackendRenderPipeline pipe) {
            MetalRenderPipeline mp = (MetalRenderPipeline) pipe;
            MetalRenderPipeline prev = currentPipe;
            if (mp == prev) return;
            currentPipe = mp;
            // C-side set_pipeline replays any already-sent uniform bindings onto newly-used stages.
            mtl.setPipeline(mp.id);
            if (mp.depthBiasConst != lastBiasConst || mp.depthBiasSlope != lastBiasSlope) {
                lastBiasConst = mp.depthBiasConst;
                lastBiasSlope = mp.depthBiasSlope;
                mtl.setDepthBias(lastBiasConst, lastBiasSlope, 0.0f);
            }
            // Re-check only slots whose TEXEL_BUFFER vs UNIFORM interpretation or format may change.
            dirtyMask |= (prev != null ? prev.texelSlotMask : 0) | mp.texelSlotMask;
        }
        @Override public void setUniform(int slot, Object value) {
            if (slot < 0 || slot >= MAX_UNIFORMS) {
                throw new IllegalArgumentException("Metal uniform slot out of range: " + slot);
            }
            if (uniforms[slot] == value) return;
            uniforms[slot] = value;
            dirtyMask |= (1 << slot);
        }
        @Override public void pushConstants(ByteBuffer data) { mtl.pushConstants(data); }
        @Override public void setViewport(int x, int y, int w, int h) {
            if (hasLastVp && lastVpX == x && lastVpY == y && lastVpW == w && lastVpH == h) return;
            mtl.setViewport(x, y, w, h);
            hasLastVp = true;
            lastVpX = x; lastVpY = y; lastVpW = w; lastVpH = h;
        }
        @Override public void enableScissor(int x, int y, int w, int h) {
            if (lastScissorEnabled && lastScX == x && lastScY == y && lastScW == w && lastScH == h) return;
            mtl.enableScissor(x, y, w, h);
            lastScissorEnabled = true;
            lastScX = x; lastScY = y; lastScW = w; lastScH = h;
        }
        @Override public void disableScissor() {
            if (!lastScissorEnabled) return;
            mtl.disableScissor();
            lastScissorEnabled = false;
        }
        @Override public void setVertexBuffer(int slot, GpuBufferSlice sl) {
            if (sl == null) return; // Matches VulkanRenderPass (e.g. CloudRenderer.render passes null).
            long id = ((MetalBuffer) sl.buffer()).id;
            long off = sl.offset();
            if (slot >= 0 && slot < MAX_VBOS) {
                if (lastVboId[slot] == id && lastVboOff[slot] == off) return;
                mtl.setVertexBuffer(MetalNative.VBO_SLOT_BASE + slot, id, off, sl.length());
                lastVboId[slot] = id;
                lastVboOff[slot] = off;
            } else {
                mtl.setVertexBuffer(MetalNative.VBO_SLOT_BASE + slot, id, off, sl.length());
            }
        }
        @Override public void setIndexBuffer(GpuBuffer buf, IndexType ty) {
            if (buf == null) return;
            long id = ((MetalBuffer) buf).id;
            int t = ty == IndexType.SHORT ? 0 : 1;
            if (lastIboId == id && lastIboType == t) return;
            mtl.setIndexBuffer(id, t);
            lastIboId = id;
            lastIboType = t;
        }
        @Override public void drawIndexed(int ic, int inst, int fi, int vo, int fInst) {
            flushUniforms();
            mtl.drawIndexed(ic, inst, fi, vo, fInst);
        }
        @Override public void multiDrawIndexed(IntBuffer cmds, int instanceCount, int firstInstance, int drawCount) {
            flushUniforms();
            mtl.multiDrawIndexed(cmds, instanceCount, firstInstance, drawCount);
        }
        @Override public void multiDrawIndexed(PointerBuffer offsets, IntBuffer counts, IntBuffer baseVerts, int count) {
            throw new UnsupportedOperationException("multiDrawDirectSeparate is disabled on Metal");
        }
        @Override public void drawIndexedIndirect(GpuBufferSlice args, int count) {
            flushUniforms();
            mtl.drawIndexedIndirect(((MetalBuffer) args.buffer()).id, args.offset(), args.length(), count);
        }
        @Override public void draw(int vc, int ic, int fv, int fi) {
            flushUniforms();
            mtl.draw(vc, ic, fv, fi);
        }
        @Override public void multiDraw(IntBuffer cmds, int instanceCount, int firstInstance, int drawCount) {
            flushUniforms();
            mtl.multiDraw(cmds, instanceCount, firstInstance, drawCount);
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
        private long lastCompletedSubmitIndex;

        MetalCommandEncoderBackend(MetalDeviceBackend dev) {
            this.mtl = dev.mtl;
            this.transientMem = dev.transientMem;
            this.pass = new MetalRenderPassBackend(dev.mtl);
        }

        private long refreshCompletedSubmitIndex() {
            long sig = mtl.signaledValue();
            if (sig > lastCompletedSubmitIndex) lastCompletedSubmitIndex = sig;
            return lastCompletedSubmitIndex;
        }

        boolean awaitSubmitCompletion(long submitIndex, long timeoutNs) {
            if (submitIndex <= lastCompletedSubmitIndex) return true;
            if (submitIndex <= refreshCompletedSubmitIndex()) return true;
            if (timeoutNs == 0L) return false;
            if (submitIndex == mtl.currentSubmitIndex()) {
                // Auto-commit uncommitted work (retiring transient slabs with it); fails loud if a pass is active.
                submit();
            }
            long eff = timeoutNs < 0L ? Long.MAX_VALUE : timeoutNs;
            boolean ok = mtl.waitFence(submitIndex, eff);
            if (ok && submitIndex > lastCompletedSubmitIndex) {
                lastCompletedSubmitIndex = submitIndex;
            }
            return ok;
        }

        @Override public void submit() {
            long subIdx = transientMem.hasActiveGpu() ? mtl.acquireFence() : 0L;
            mtl.submit();
            transientMem.onSubmit(subIdx);
            transientMem.reclaimCompleted(refreshCompletedSubmitIndex());
        }
        @Override public TransientMemory transientMemory() { return transientMem; }

        @Override public RenderPassBackend createRenderPass(RenderPassDescriptor desc) {
            List<RenderPassDescriptor.Attachment> atts = desc.attachments();
            RenderPassDescriptor.Attachment depth = null;
            MemorySegment cs = colorAttScratch;
            int colorCount = 0;
            for (int i = 0, n = atts.size(); i < n; i++) {
                RenderPassDescriptor.Attachment a = atts.get(i);
                GpuFormat fmt = a.textureView().texture().getFormat();
                if (fmt.hasDepthAspect() || fmt.hasStencilAspect()) {
                    depth = a;
                } else {
                    if (colorCount >= 8) {
                        throw new UnsupportedOperationException("Metal supports at most 8 color attachments");
                    }
                    // MsysMtlColorAtt (32 B each): u64 view(0), u32 load(8), u32 store(12), 4*f32 clear(16..32)
                    long o = 32L * colorCount++;
                    var clearVal = a.clearValue();
                    cs.set(ValueLayout.JAVA_LONG, o, ((MetalTextureView) a.textureView()).id);
                    cs.set(ValueLayout.JAVA_INT, o + 8, clearVal != null ? 1 : (a.load() ? 0 : 2));
                    cs.set(ValueLayout.JAVA_INT, o + 12, a.store() ? 0 : 1);
                    Vector4fc cv = clearVal != null ? clearVal.color() : null;
                    cs.set(ValueLayout.JAVA_FLOAT, o + 16, cv != null ? cv.x() : 0f);
                    cs.set(ValueLayout.JAVA_FLOAT, o + 20, cv != null ? cv.y() : 0f);
                    cs.set(ValueLayout.JAVA_FLOAT, o + 24, cv != null ? cv.z() : 0f);
                    cs.set(ValueLayout.JAVA_FLOAT, o + 28, cv != null ? cv.w() : 1f);
                }
            }
            // MsysMtlRenderPassDesc (48 B): 4*u32(0..16), u64 depthView(16), u32 dLoad(24), u32 dStore(28), f64 clearDepth(32), u32 clearStencil(40), pad(44)
            MemorySegment rd = rpDescScratch;
            var ra = desc.renderArea();
            rd.set(ValueLayout.JAVA_INT, 0, ra.x());
            rd.set(ValueLayout.JAVA_INT, 4, ra.y());
            rd.set(ValueLayout.JAVA_INT, 8, ra.width());
            rd.set(ValueLayout.JAVA_INT, 12, ra.height());
            if (depth != null) {
                var dcv = depth.clearValue();
                rd.set(ValueLayout.JAVA_LONG, 16, ((MetalTextureView) depth.textureView()).id);
                rd.set(ValueLayout.JAVA_INT, 24, dcv != null ? 1 : (depth.load() ? 0 : 2));
                rd.set(ValueLayout.JAVA_INT, 28, depth.store() ? 0 : 1);
                rd.set(ValueLayout.JAVA_DOUBLE, 32, dcv != null ? dcv.depth() : 1.0);
                rd.set(ValueLayout.JAVA_INT, 40, dcv != null ? Byte.toUnsignedInt(dcv.stencil()) : 0);
            } else {
                rd.set(ValueLayout.JAVA_LONG, 16, 0L);
                rd.set(ValueLayout.JAVA_INT, 24, 2);
                rd.set(ValueLayout.JAVA_INT, 28, 1);
                rd.set(ValueLayout.JAVA_DOUBLE, 32, 1.0);
                rd.set(ValueLayout.JAVA_INT, 40, 0);
            }
            rd.set(ValueLayout.JAVA_INT, 44, 0);
            mtl.beginRenderPass(rd, colorCount == 0 ? MemorySegment.NULL : cs, colorCount);
            pass.resetForPass();
            return pass;
        }

        @Override public void submitRenderPass() { mtl.endRenderPass(); }
        @Override public void clearColorTexture(GpuTexture tex, Vector4fc c) {
            mtl.clearColorTexture(((MetalTexture) tex).id, c.x(), c.y(), c.z(), c.w());
        }
        @Override public void clearColorAndDepthTextures(GpuTexture col, Vector4fc c, GpuTexture dep, double d) {
            mtl.clearColorAndDepthTextures(((MetalTexture) col).id, c.x(), c.y(), c.z(), c.w(), ((MetalTexture) dep).id, d);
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
            // Stage 4-byte-aligned writes through the submit-gated transient slab ring and copy on
            // the coalesced GPU blit encoder so in-flight frames never suffer WAR tearing.
            if ((rem & 3) == 0 && (dstOff & 3L) == 0L) {
                GpuBufferSlice st = transientMem.allocateGpu(rem, 16L, GpuBuffer.USAGE_COPY_SRC | GpuBuffer.USAGE_MAP_WRITE, 0L, 0L);
                MetalBuffer sb = (MetalBuffer) st.buffer();
                sb.copyFrom(st.offset(), data, rem);
                mtl.copyBuffer(sb.id, st.offset(), dstId, dstOff, rem);
                return;
            }
            mtl.writeBuffer(dstId, dstOff, data);
        }
        @Override public void copyToBuffer(GpuBufferSlice src, GpuBufferSlice dst) {
            mtl.copyBuffer(((MetalBuffer) src.buffer()).id, src.offset(), ((MetalBuffer) dst.buffer()).id, dst.offset(), src.length());
        }
        @Override public void writeToTexture(GpuTexture tex, ByteBuffer data, int mip, int layer, int x, int y, int w, int h) {
            if (w <= 0 || h <= 0) return;
            int bpp = tex.getFormat().blockSize();
            int rowBytes = w * bpp;
            long need = (long) rowBytes * h;
            if (data.remaining() < need) {
                throw new IllegalArgumentException("writeToTexture needs " + need + " bytes, got " + data.remaining());
            }
            // Stage into transient memory and blit into the MTLStorageModePrivate texture
            // on the coalesced GPU blit encoder (eliminates CPU/GPU WAR hazards).
            GpuBufferSlice st = transientMem.allocateGpu(need, 16L, GpuBuffer.USAGE_COPY_SRC | GpuBuffer.USAGE_MAP_WRITE, 0L, 0L);
            MetalBuffer sb = (MetalBuffer) st.buffer();
            sb.copyFrom(st.offset(), data, (int) need);
            mtl.copyBufferToTexture(sb.id, st.offset(), rowBytes, ((MetalTexture) tex).id, mip, layer, x, y, w, h);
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
        @Override public GpuFence createFence() {
            return new MetalFence(this, mtl.acquireFence());
        }
        @Override public void writeTimestamp(GpuQueryPool pool, int idx) {}
    }

    private static final class ShaderKey {
        private final ShaderType stage;
        private final String entryPoint;
        private final byte[] sha256;
        private final int hash;

        ShaderKey(ShaderType stage, String entryPoint, byte[] sha256) {
            this.stage = stage;
            this.entryPoint = entryPoint;
            this.sha256 = sha256;
            this.hash = 31 * (31 * stage.hashCode() + entryPoint.hashCode()) + Arrays.hashCode(sha256);
        }

        static ShaderKey of(SpvModule mod) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                md.update(mod.spv().duplicate());
                return new ShaderKey(mod.type(), mod.entryPoint(), md.digest());
            } catch (NoSuchAlgorithmException e) {
                throw new AssertionError("SHA-256 unavailable", e);
            }
        }

        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ShaderKey other)) return false;
            return stage == other.stage && entryPoint.equals(other.entryPoint) && Arrays.equals(sha256, other.sha256);
        }
    }

    private record CachedLibrary(long libId, String entryPoint) {}

    static final class MetalDeviceBackend implements GpuDeviceBackend {
        final MetalNative mtl;
        final MetalTransientMemory transientMem;
        private final ConcurrentHashMap<ShaderKey, CachedLibrary> libCache = new ConcurrentHashMap<>();
        private final boolean debug;
        private final DeviceInfo info;

        MetalDeviceBackend(MetalNative mtl, GpuDebugOptions debugOpts) {
            this.mtl = mtl;
            this.transientMem = new MetalTransientMemory(this);
            this.debug = debugOpts != null && debugOpts.useValidationLayers();
            int fm = mtl.featuresMask();
            boolean multiDrawDirect = (fm & (1 << 3)) != 0;
            boolean multiDrawIndirect = (fm & (1 << 5)) != 0;
            DeviceFeatures feats = new DeviceFeatures(
                false,
                (fm & (1 << 1)) != 0,
                (fm & (1 << 2)) != 0,
                multiDrawDirect,
                false,
                multiDrawIndirect,
                (fm & (1 << 6)) != 0,
                (fm & (1 << 7)) != 0,
                (fm & (1 << 8)) != 0
            );
            DeviceLimits limits = new DeviceLimits(
                16, mtl.minUniformAlignment(), mtl.maxTextureSize(),
                mtl.maxBufferLength(),
                multiDrawDirect ? MAX_MULTI_DRAW_COUNT : 0,
                multiDrawIndirect ? MAX_MULTI_DRAW_COUNT : 1,
                67_108_864
            );
            String devName = mtl.deviceName();
            // Match VulkanDevice's HintsAndWorkarounds: (writeToBufferIsSlow=false,
            // anisotropyHasKnownIssues=false, isExplicitDepthRequired=isAppleSiliconMac,
            // multiDrawIndirectHasKnownIssues=false).
            HintsAndWorkarounds hints = new HintsAndWorkarounds(
                false, false, PlatformUtil.isAppleSiliconMac(devName), false);
            this.info = new DeviceInfo(
                devName, "Apple", "Metal 3 (Marrow native)", true, "Metal",
                1.0f, limits, feats, Set.of(), hints, DeviceType.INTEGRATED
            );
        }

        private CachedLibrary getOrCompileLibrary(SpvModule mod) {
            ShaderKey key = ShaderKey.of(mod);
            CachedLibrary cached = libCache.get(key);
            if (cached != null) return cached;
            SpvcMslTranslator.TranslatedMsl tm = SpvcMslTranslator.translate(mod);
            long libId = mtl.createMslLibrary(tm.source());
            CachedLibrary created = new CachedLibrary(libId, tm.entryPoint());
            CachedLibrary prev = libCache.putIfAbsent(key, created);
            if (prev != null) {
                mtl.destroyLibrary(libId);
                return prev;
            }
            return created;
        }

        @Override public GpuSurfaceBackend createSurface(long window, BooleanSupplier a, boolean b) {
            return new MetalSurfaceBackend(mtl, window);
        }
        @Override public CommandEncoderBackend createCommandEncoder() { return new MetalCommandEncoderBackend(this); }
        @Override public GpuSampler createSampler(AddressMode u, AddressMode v, FilterMode min, FilterMode mag, int aniso, OptionalDouble maxLod) {
            // Match VulkanGpuSampler: empty maxLod defaults to 1000.0f.
            float lod = maxLod.isPresent() ? (float) maxLod.getAsDouble() : 1000.0f;
            long id = mtl.createSampler(
                u == AddressMode.REPEAT ? 0 : 1, v == AddressMode.REPEAT ? 0 : 1,
                min == FilterMode.NEAREST ? 0 : 1, mag == FilterMode.NEAREST ? 0 : 1,
                Math.max(1, Math.min(16, aniso)), maxLod.isPresent(), lod);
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
            int rem = data.remaining();
            long size = Math.max(1L, rem);
            MetalBuffer b = new MetalBuffer(mtl, mtl.createBuffer(usage | GpuBuffer.USAGE_COPY_DST, size), usage, size);
            if (rem > 0) b.copyFrom(0L, data, rem);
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
            CachedLibrary vlib = getOrCompileLibrary(vs);
            CachedLibrary flib = getOrCompileLibrary(fs);
            long pid = 0L;
            MetalRenderPipeline pipe;
            try {
                RenderPassLayout.Subpass sp = ci.subpass();
                List<GpuFormat> fmts = sp.renderPassLayout().attachmentFormats();
                int colorCount = sp.colorAttachments().size();
                if (colorCount > 8) throw new UnsupportedOperationException("Metal supports at most 8 color attachments, got " + colorCount);
                int dIdx = sp.depthStencilAttachment();
                GpuFormat dFmt = (dIdx >= 0 && dIdx < fmts.size() && dIdx != RenderPassLayout.ATTACHMENT_UNUSED) ? fmts.get(dIdx) : null;

                DepthStencilState ds = ci.depthStencilState();
                int topo = mapTopology(ci.primitiveTopology());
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
                        vlib.libId(), flib.libId(), vlib.entryPoint(), flib.entryPoint(),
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
                int tfMask = 0;
                for (var u : ci.uniforms()) {
                    if (u.type() == UniformType.TEXEL_BUFFER) {
                        int mf = MetalNative.mapFormat(u.gpuFormat());
                        if (mf == 0) throw new UnsupportedOperationException("Unsupported Metal texel buffer format " + u.gpuFormat() + " in " + ci.name());
                        int b = u.binding();
                        tfMap[b] = mf;
                        if (b >= 0 && b < 32) tfMask |= (1 << b);
                    }
                }
                float biasC = (dFmt != null && ds != null) ? ds.depthBiasConstant() : 0.0f;
                float biasS = (dFmt != null && ds != null) ? ds.depthBiasScaleFactor() : 0.0f;
                pipe = new MetalRenderPipeline(mtl, pid, tfMap, tfMask, biasC, biasS);
            } catch (RuntimeException | Error ex) {
                if (pid != 0L) mtl.destroyPipeline(pid);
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

        @Override public void close() {
            transientMem.closeAll();
            for (CachedLibrary cl : libCache.values()) {
                mtl.destroyLibrary(cl.libId());
            }
            libCache.clear();
            mtl.shutdown();
        }
        @Override public GpuQueryPool createTimestampQueryPool(int size) { return new MetalQueryPool(size); }
        @Override public long getTimestampCalibrationOffset() { return 0L; }
        @Override public DeviceInfo getDeviceInfo() { return info; }
    }
}
