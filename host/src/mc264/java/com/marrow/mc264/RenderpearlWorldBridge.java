package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.RenderFrameSync;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.util.ShaderCompileException;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

/**
 * Canonical, zero-reflection Minecraft {@code 26.4.1} world-render bridge backed by
 * {@code Renderpearl} and {@link RenderpearlMrhiReplayer}.
 *
 * <p>Provides one shared path for Vulkan (Windows/Linux), native Metal 3 (macOS), and OpenGL
 * with zero legacy GL calls. Reserved handles {@code 1..5} expose Minecraft's live main color
 * and depth views, a 128-byte {@code std140} frame UBO, and default nearest/linear samplers
 * without exposing raw Java references or FBO IDs to Blood.
 */
public final class RenderpearlWorldBridge implements RenderpearlMrhiReplayer.ResourceTable, AutoCloseable {
    /** Matches {@code rhi.MRHI_HANDLE_MAIN_COLOR}. */
    public static final long HANDLE_MAIN_COLOR = 1L;
    /** Matches {@code rhi.MRHI_HANDLE_MAIN_DEPTH}. */
    public static final long HANDLE_MAIN_DEPTH = 2L;
    /** Matches {@code rhi.MRHI_HANDLE_FRAME_UBO}. */
    public static final long HANDLE_FRAME_UBO = 3L;
    /** Matches {@code rhi.MRHI_HANDLE_SAMPLER_NEAREST}. */
    public static final long HANDLE_SAMPLER_NEAREST = 4L;
    /** Matches {@code rhi.MRHI_HANDLE_SAMPLER_LINEAR}. */
    public static final long HANDLE_SAMPLER_LINEAR = 5L;
    /** Matches {@code rhi.MRHI_FIRST_USER_HANDLE}. */
    public static final long FIRST_USER_HANDLE = 16L;
    /** Matches {@code rhi.MRHI_FRAME_UBO_BYTES}. */
    public static final int FRAME_UBO_BYTES = 128;
    /** SPIR-V little-endian magic word. */
    public static final int SPIRV_MAGIC = 0x0723_0203;
    private static final int MAX_UNIFORM_SLOTS = 32;

    private final Long2ObjectOpenHashMap<GpuBuffer> buffers = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<GpuTexture> textures = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<GpuTextureView> views = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<GpuSampler> samplers = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<CompiledRenderPipeline> pipelines = new Long2ObjectOpenHashMap<>();
    private final Map<List<GpuFormat>, RenderPassLayout> layoutCache = new HashMap<>();
    private final String[] uniformNames = new String[MAX_UNIFORM_SLOTS];
    private final ConcurrentLinkedQueue<MemorySegment> pendingStreams = new ConcurrentLinkedQueue<>();
    private final AtomicLong nextHandle = new AtomicLong(FIRST_USER_HANDLE);
    private final long startNanos = System.nanoTime();

    // Render-thread-only scratch (zero per-frame heap allocation).
    private final Matrix4f viewScratch = new Matrix4f();
    private final Matrix4f viewProjScratch = new Matrix4f();
    private final float[] mat16Scratch = new float[16];
    private final ByteBuffer frameUboScratch = ByteBuffer.allocateDirect(FRAME_UBO_BYTES).order(ByteOrder.LITTLE_ENDIAN);

    // Host-owned builtins (created lazily on first non-empty flush).
    private GpuBuffer frameUbo;
    private GpuSampler nearestSampler;
    private GpuSampler linearSampler;

    // Borrowed per-frame views from Minecraft's mainRenderTarget (never closed here).
    private GpuTextureView mainColorView;
    private GpuTextureView mainDepthView;

    private long replayedStreams;
    private long replayedCommands;
    private long failedStreams;

    public RenderpearlWorldBridge() {
        for (int i = 0; i < MAX_UNIFORM_SLOTS; i++) {
            uniformNames[i] = "u" + i;
        }
    }

    /** Allocates a fresh non-reserved handle ID ({@code >= 16}). */
    public long allocateHandle() {
        return nextHandle.getAndIncrement();
    }

    /** Returns total successfully replayed {@code MRHI} streams. */
    public long replayedStreams() { return replayedStreams; }

    /** Returns total executed {@code MRHI} command records. */
    public long replayedCommands() { return replayedCommands; }

    /** Returns total quarantined {@code MRHI} streams rejected with {@code MrhiException}. */
    public long failedStreams() { return failedStreams; }

    /** Overrides the Renderpearl uniform name mapped to {@code slot} ({@code 0..31}). */
    public void setUniformName(int slot, String name) {
        if (slot < 0 || slot >= MAX_UNIFORM_SLOTS) {
            throw new IllegalArgumentException("Uniform slot out of range: " + slot);
        }
        uniformNames[slot] = Objects.requireNonNull(name, "name");
    }

    /**
     * Validates a SPIR-V module header and copies {@code spvBytes} into a {@link MemoryUtil#memAlloc}
     * buffer before calling {@link GpuDevice#createSpvModule}, because {@code FrontendGpuDevice}
     * frees the buffer with {@link MemoryUtil#memFree}.
     */
    public static SpvModule createSpvModule(
        GpuDevice device, String name, byte[] spvBytes, ShaderType type, String entryPoint
    ) throws ShaderCompileException {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(spvBytes, "spvBytes");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(entryPoint, "entryPoint");
        if (spvBytes.length < 20 || (spvBytes.length & 3) != 0) {
            throw new IllegalArgumentException("Invalid SPIR-V byte length: " + spvBytes.length);
        }
        int magic = (spvBytes[0] & 0xFF)
            | ((spvBytes[1] & 0xFF) << 8)
            | ((spvBytes[2] & 0xFF) << 16)
            | ((spvBytes[3] & 0xFF) << 24);
        if (magic != SPIRV_MAGIC) {
            throw new IllegalArgumentException("Bad SPIR-V magic: 0x" + Integer.toHexString(magic));
        }
        ByteBuffer nativeBuf = MemoryUtil.memAlloc(spvBytes.length);
        boolean transferred = false;
        try {
            nativeBuf.put(spvBytes).flip();
            SpvModule mod = device.createSpvModule(name, nativeBuf, type, entryPoint);
            transferred = true;
            return mod;
        } finally {
            if (!transferred) {
                MemoryUtil.memFree(nativeBuf);
            }
        }
    }

    private static void requireUserHandle(long handle) {
        if (Long.compareUnsigned(handle, FIRST_USER_HANDLE) < 0) {
            throw new IllegalArgumentException("Handle is in reserved MRHI range (0..15): " + handle);
        }
    }

    public void registerBuffer(long handle, GpuBuffer buf) {
        requireUserHandle(handle);
        GpuBuffer prev = buffers.put(handle, Objects.requireNonNull(buf, "buf"));
        if (prev != null && prev != buf) prev.close();
    }

    public boolean destroyBuffer(long handle) {
        if (Long.compareUnsigned(handle, FIRST_USER_HANDLE) < 0) return false;
        GpuBuffer prev = buffers.remove(handle);
        if (prev == null) return false;
        prev.close();
        return true;
    }

    public void registerTexture(long handle, GpuTexture tex, GpuTextureView view) {
        requireUserHandle(handle);
        GpuTextureView prevV = views.put(handle, Objects.requireNonNull(view, "view"));
        GpuTexture prevT = textures.put(handle, Objects.requireNonNull(tex, "tex"));
        if (prevV != null && prevV != view) prevV.close();
        if (prevT != null && prevT != tex) prevT.close();
    }

    public boolean destroyTexture(long handle) {
        if (Long.compareUnsigned(handle, FIRST_USER_HANDLE) < 0) return false;
        GpuTextureView prevV = views.remove(handle);
        GpuTexture prevT = textures.remove(handle);
        if (prevV != null) prevV.close();
        if (prevT != null) prevT.close();
        return prevV != null || prevT != null;
    }

    public void registerSampler(long handle, GpuSampler sampler) {
        requireUserHandle(handle);
        GpuSampler prev = samplers.put(handle, Objects.requireNonNull(sampler, "sampler"));
        if (prev != null && prev != sampler) prev.close();
    }

    public boolean destroySampler(long handle) {
        if (Long.compareUnsigned(handle, FIRST_USER_HANDLE) < 0) return false;
        GpuSampler prev = samplers.remove(handle);
        if (prev == null) return false;
        prev.close();
        return true;
    }

    public void registerPipeline(long handle, CompiledRenderPipeline pipeline) {
        requireUserHandle(handle);
        CompiledRenderPipeline prev = pipelines.put(handle, Objects.requireNonNull(pipeline, "pipeline"));
        if (prev != null && prev != pipeline) prev.close();
    }

    public boolean destroyPipeline(long handle) {
        if (Long.compareUnsigned(handle, FIRST_USER_HANDLE) < 0) return false;
        CompiledRenderPipeline prev = pipelines.remove(handle);
        if (prev == null) return false;
        prev.close();
        return true;
    }

    /** Queues an {@code MRHI} v1 command stream to replay at the next {@link #flushWorldPost}. */
    public void enqueueStream(MemorySegment stream) {
        Objects.requireNonNull(stream, "stream");
        pendingStreams.add(stream);
    }

    /**
     * Copies Minecraft's live {@link Camera} pose, FOV, view/view-projection matrices,
     * {@code partialTick}, and render distance into {@code rfs} with zero heap allocations.
     */
    public float syncCamera(Minecraft mc, RenderFrameSync rfs) {
        if (mc == null || rfs == null) return 0.0f;
        float pt = mc.getDeltaTracker() != null ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false) : 0.0f;
        rfs.setPartialTick(pt);
        if (mc.options != null) {
            rfs.setRenderDistanceBlocks(mc.options.getEffectiveRenderDistance() * 16.0f);
        }
        if (mc.gameRenderer != null) {
            Camera cam = mc.gameRenderer.mainCamera();
            if (cam != null && cam.isInitialized()) {
                Vec3 pos = cam.position();
                rfs.setCamera(pos.x, pos.y, pos.z, cam.yRot(), cam.xRot());
                rfs.setFovDeg(cam.getFov());
                cam.getViewRotationMatrix(viewScratch).get(mat16Scratch);
                rfs.setModelView(mat16Scratch);
                cam.getViewRotationProjectionMatrix(viewProjScratch).get(mat16Scratch);
                rfs.setViewProj(mat16Scratch);
            }
        }
        return pt;
    }

    /**
     * Replays all queued {@code MRHI} v1 streams against Minecraft's live {@code mainRenderTarget()}.
     * Performs zero GPU work when the queue is empty. Malformed streams are quarantined and logged
     * to {@code runtime.diagnostics()} without crashing the render loop.
     */
    public int flushWorldPost(Minecraft mc, HostCoreRuntime runtime) {
        if (pendingStreams.isEmpty() || mc == null) return 0;
        GpuDevice device = RenderSystem.tryGetDevice();
        RenderTarget rt = mc.gameRenderer != null ? mc.gameRenderer.mainRenderTarget() : null;
        if (device == null || rt == null) {
            pendingStreams.clear();
            return 0;
        }
        GpuTextureView color = rt.getColorTextureView();
        if (color == null) {
            pendingStreams.clear();
            return 0;
        }
        RenderFrameSync rfs = runtime != null ? runtime.renderFrameSync() : null;
        return flushQueued(device, color, rt.getDepthTextureView(), rt.width, rt.height, rfs, runtime);
    }

    /**
     * Replays all queued {@code MRHI} v1 streams against explicit {@code color}/{@code depth} views.
     * Package-visible for headless {@link GpuDevice} verification without booting a full client.
     */
    public int flushQueued(
        GpuDevice device,
        GpuTextureView color,
        GpuTextureView depth,
        int width,
        int height,
        RenderFrameSync rfs,
        HostCoreRuntime runtime
    ) {
        if (pendingStreams.isEmpty()) return 0;
        ensureBuiltins(device);
        mainColorView = color;
        mainDepthView = depth;
        int totalCmds = 0;
        try {
            CommandEncoder encoder = device.createCommandEncoder();
            writeFrameUbo(encoder, width, height, rfs);
            MemorySegment stream;
            while ((stream = pendingStreams.poll()) != null) {
                try {
                    int n = RenderpearlMrhiReplayer.replay(stream, encoder, this);
                    replayedStreams++;
                    replayedCommands += n;
                    totalCmds += n;
                } catch (RenderpearlMrhiReplayer.MrhiException ex) {
                    failedStreams++;
                    if (runtime != null) {
                        runtime.diagnostics().warn(
                            "MRHI_REPLAY_FAIL",
                            "Quarantined MRHI stream after " + ex.executedCount() + " cmds: " + ex.getMessage()
                        );
                    }
                }
            }
            encoder.submit();
        } finally {
            mainColorView = null;
            mainDepthView = null;
        }
        return totalCmds;
    }

    private void ensureBuiltins(GpuDevice device) {
        if (frameUbo == null) {
            frameUbo = device.createBuffer(
                () -> "marrow_frame_ubo",
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                FRAME_UBO_BYTES
            );
        }
        if (nearestSampler == null) {
            nearestSampler = device.createSampler(
                AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.empty()
            );
        }
        if (linearSampler == null) {
            linearSampler = device.createSampler(
                AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty()
            );
        }
    }

    private void writeFrameUbo(CommandEncoder encoder, int width, int height, RenderFrameSync rfs) {
        frameUboScratch.clear();
        if (rfs != null) {
            rfs.copyViewProj(mat16Scratch, 0);
            for (int i = 0; i < 16; i++) frameUboScratch.putFloat(mat16Scratch[i]);
            frameUboScratch.putFloat((float) rfs.getCamX());
            frameUboScratch.putFloat((float) rfs.getCamY());
            frameUboScratch.putFloat((float) rfs.getCamZ());
            frameUboScratch.putFloat(rfs.getEffectiveFovDeg());
            frameUboScratch.putFloat((float) width);
            frameUboScratch.putFloat((float) height);
            frameUboScratch.putFloat((float) ((System.nanoTime() - startNanos) * 1.0e-9));
            frameUboScratch.putFloat(rfs.getPartialTick());
            frameUboScratch.putFloat(rfs.getYaw());
            frameUboScratch.putFloat(rfs.getPitch());
            frameUboScratch.putFloat(rfs.getRenderDistanceBlocks());
            frameUboScratch.putFloat(0.0f);
        } else {
            viewProjScratch.identity().get(mat16Scratch);
            for (int i = 0; i < 16; i++) frameUboScratch.putFloat(mat16Scratch[i]);
            for (int i = 0; i < 4; i++) frameUboScratch.putFloat(0.0f);
            frameUboScratch.putFloat((float) width);
            frameUboScratch.putFloat((float) height);
            frameUboScratch.putFloat((float) ((System.nanoTime() - startNanos) * 1.0e-9));
            frameUboScratch.putFloat(0.0f);
            for (int i = 0; i < 4; i++) frameUboScratch.putFloat(0.0f);
        }
        // Final 16-byte pad (bytes 112..128).
        frameUboScratch.putLong(0L).putLong(0L);
        frameUboScratch.flip();
        encoder.writeToBuffer(frameUbo.slice(), frameUboScratch);
    }

    @Override
    public GpuBuffer buffer(long handle) {
        if (handle == HANDLE_FRAME_UBO) return frameUbo;
        return buffers.get(handle);
    }

    @Override
    public GpuTextureView textureView(long handle) {
        if (handle == HANDLE_MAIN_COLOR) return mainColorView;
        if (handle == HANDLE_MAIN_DEPTH) return mainDepthView;
        return views.get(handle);
    }

    @Override
    public GpuSampler sampler(long handle) {
        if (handle == HANDLE_SAMPLER_NEAREST) return nearestSampler;
        if (handle == HANDLE_SAMPLER_LINEAR) return linearSampler;
        return samplers.get(handle);
    }

    @Override
    public CompiledRenderPipeline pipeline(long handle) {
        return pipelines.get(handle);
    }

    @Override
    public String uniformName(int slot) {
        if (slot < 0 || slot >= MAX_UNIFORM_SLOTS) return null;
        return uniformNames[slot];
    }

    @Override
    public RenderPassLayout renderPassLayout(GpuTextureView[] colors, int colorCount, GpuTextureView depth) {
        int total = colorCount + (depth != null ? 1 : 0);
        if (total == 0) {
            throw new IllegalArgumentException("RenderPassLayout requires at least one attachment");
        }
        List<GpuFormat> key = new ArrayList<>(total);
        for (int i = 0; i < colorCount; i++) {
            key.add(colors[i].texture().getFormat());
        }
        if (depth != null) {
            key.add(depth.texture().getFormat());
        }
        RenderPassLayout cached = layoutCache.get(key);
        if (cached != null) return cached;
        GpuFormat first = key.get(0);
        GpuFormat[] rest = new GpuFormat[total - 1];
        for (int i = 1; i < total; i++) rest[i - 1] = key.get(i);
        RenderPassLayout created = RenderPassLayout.simple("marrow_mrhi_" + layoutCache.size(), first, rest);
        layoutCache.put(List.copyOf(key), created);
        return created;
    }

    @Override
    public void close() {
        pendingStreams.clear();
        mainColorView = null;
        mainDepthView = null;
        for (CompiledRenderPipeline p : pipelines.values()) p.close();
        pipelines.clear();
        for (GpuTextureView v : views.values()) v.close();
        views.clear();
        for (GpuTexture t : textures.values()) t.close();
        textures.clear();
        for (GpuSampler s : samplers.values()) s.close();
        samplers.clear();
        for (GpuBuffer b : buffers.values()) b.close();
        buffers.clear();
        if (frameUbo != null) { frameUbo.close(); frameUbo = null; }
        if (nearestSampler != null) { nearestSampler.close(); nearestSampler = null; }
        if (linearSampler != null) { linearSampler.close(); linearSampler = null; }
        layoutCache.clear();
    }
}