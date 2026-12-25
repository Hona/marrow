package com.marrow.mc264;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import org.joml.Vector4f;

/**
 * Direct-compiled, zero-reflection replayer for {@code MRHI} v1 binary command streams
 * (produced by {@code packages/engine/rhi/cmd_buf.blood}) onto Minecraft {@code 26.4.1}'s
 * {@link CommandEncoder} and {@link RenderPass} (Vulkan, OpenGL, or native Metal backends).
 *
 * <p>Replays an entire frame from a single off-heap {@link MemorySegment} so Blood avoids
 * one FFM upcall per draw.
 */
public final class RenderpearlMrhiReplayer {
    public static final int MRHI_MAGIC = 0x4948_524D;
    public static final int MRHI_VERSION = 1;
    public static final int HEADER_BYTES = 16;
    public static final int RECORD_HEADER_BYTES = 8;
    public static final int MAX_COLOR_ATTACHMENTS = 8;
    public static final int MAX_PUSH_CONSTANT_BYTES = 128;

    public static final int CMD_WRITE_BUFFER = 1;
    public static final int CMD_COPY_BUFFER = 2;
    public static final int CMD_BEGIN_PASS = 3;
    public static final int CMD_NEXT_SUBPASS = 4;
    public static final int CMD_END_PASS = 5;
    public static final int CMD_SET_PIPELINE = 6;
    public static final int CMD_SET_UNIFORM_BUFFER = 7;
    public static final int CMD_SET_UNIFORM_TEXTURE = 8;
    public static final int CMD_PUSH_CONSTANTS = 9;
    public static final int CMD_SET_VIEWPORT = 10;
    public static final int CMD_ENABLE_SCISSOR = 11;
    public static final int CMD_DISABLE_SCISSOR = 12;
    public static final int CMD_SET_VERTEX_BUFFER = 13;
    public static final int CMD_SET_INDEX_BUFFER = 14;
    public static final int CMD_DRAW = 15;
    public static final int CMD_DRAW_INDEXED = 16;
    public static final int CMD_DRAW_INDIRECT = 17;
    public static final int CMD_DRAW_INDEXED_INDIRECT = 18;
    public static final int CMD_SUBMIT = 19;

    private static final int LOAD_LOAD = 0;
    private static final int LOAD_CLEAR = 1;
    private static final int LOAD_DONT_CARE = 2;
    private static final int STORE_STORE = 0;
    private static final int STORE_DONT_CARE = 1;

    private static final ValueLayout.OfByte U8 = ValueLayout.JAVA_BYTE;
    private static final ValueLayout.OfShort I16_LE = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt I32_LE = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong I64_LE = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    private RenderpearlMrhiReplayer() {}

    private static final ThreadLocal<ByteBuffer> DIRECT_SCRATCH = new ThreadLocal<>();

    /** Ensures LWJGL/Vulkan always receives a direct {@link ByteBuffer} even for heap-backed streams. */
    private static ByteBuffer ensureDirect(ByteBuffer bb) {
        if (bb.isDirect()) return bb;
        int need = bb.remaining();
        ByteBuffer d = DIRECT_SCRATCH.get();
        if (d == null || d.capacity() < need) {
            int cap = Math.max(need, d == null ? 65536 : Math.min(Integer.MAX_VALUE - 8, d.capacity() * 2));
            d = ByteBuffer.allocateDirect(cap).order(ByteOrder.LITTLE_ENDIAN);
            DIRECT_SCRATCH.set(d);
        }
        d.clear();
        d.put(bb.duplicate()).flip();
        return d;
    }

    /** Resolves opaque 64-bit {@code rhi} handles and binding slots to live Renderpearl objects. */
    public interface ResourceTable {
        GpuBuffer buffer(long handle);
        GpuTextureView textureView(long handle);
        GpuSampler sampler(long handle);
        CompiledRenderPipeline pipeline(long handle);
        String uniformName(int slot);
        RenderPassLayout renderPassLayout(GpuTextureView[] colors, int colorCount, GpuTextureView depth);
    }

    /**
     * Lazy scene-color snapshot policy for streams flagged with {@code MRHI_SUBMIT_FLAG_COPY_SCENE_COLOR}.
     *
     * <p>Copies {@code MAIN_COLOR} into {@code SCENE_COLOR_COPY} strictly outside any active
     * {@link RenderPass}, splitting the pass and reopening it with {@code LOAD} only before a draw
     * whose pipeline may statically read {@code u1} while the snapshot is dirty.
     */
    public interface SceneColorCopy {
        /** Handle of the main color attachment whose writes invalidate the scene-color snapshot. */
        long mainColorHandle();

        /** Handle of the sampled scene-color snapshot texture view ({@code u1}). */
        long sceneColorCopyHandle();

        /** Returns {@code true} when {@code pipelineHandle} may statically read {@code u1}. */
        boolean pipelineReadsSceneColor(long pipelineHandle);

        /**
         * Copies {@code MAIN_COLOR} into {@code SCENE_COLOR_COPY}, allocating or resizing as needed.
         * Always called while no {@link RenderPass} is open on {@code encoder}.
         */
        void copySceneColor(CommandEncoder encoder);

        /**
         * Returns a valid, initialized, non-attachment view bound to {@code u1} when the active
         * pipeline does not statically read {@code u1}, avoiding a fullscreen copy while satisfying
         * Renderpearl uniform validation.
         */
        GpuTextureView unusedSceneColorView();

        /**
         * Called when a {@link #CMD_SET_PIPELINE} in a scene-copy stream references a missing or
         * closed pipeline (such as a failed compile). That pass is skipped without copying or
         * aborting later valid passes in the same stream.
         */
        default void onSkippedPipeline(long pipelineHandle) {}
    }

    /** Fail-loud exception raised on malformed {@code MRHI} framing, unknown handles, or bad pass state. */
    public static final class MrhiException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int executedCount;

        public MrhiException(String message, int executedCount) {
            super(message);
            this.executedCount = executedCount;
        }

        public int executedCount() {
            return executedCount;
        }
    }

    /**
     * Validates and replays an {@code MRHI} v1 stream into {@code encoder}.
     *
     * <p>If an error occurs while a {@link RenderPass} is open, the pass is closed before
     * rethrowing so the encoder is never left wedged.
     *
     * @return number of executed command records
     */
    public static int replay(MemorySegment stream, CommandEncoder encoder, ResourceTable resources) {
        return replay(stream, encoder, resources, true, null);
    }

    /**
     * Validates and replays an {@code MRHI} v1 stream into {@code encoder}.
     *
     * <p>When {@code allowSubmit} is {@code false} (live replay inside {@code Minecraft.renderFrame}),
     * {@link #CMD_SUBMIT} is still validated for framing and pass state, but {@link CommandEncoder#submit()}
     * is deferred to the host's single end-of-frame submit to avoid a mid-frame GPU drain.
     *
     * @return number of executed command records
     */
    public static int replay(MemorySegment stream, CommandEncoder encoder, ResourceTable resources, boolean allowSubmit) {
        return replay(stream, encoder, resources, allowSubmit, null);
    }

    /**
     * Validates and replays an {@code MRHI} v1 stream into {@code encoder}, optionally refreshing
     * {@code SCENE_COLOR_COPY} between draws that read {@code u1} via {@code sceneCopy}.
     *
     * <p>When {@code sceneCopy} is {@code null}, commands execute directly with no deferred pass
     * state. When non-null, single-subpass render passes open lazily on the first non-empty draw,
     * end before any required {@link SceneColorCopy#copySceneColor(CommandEncoder)}, and reopen
     * with {@code LOAD} while restoring viewport, scissor, pipeline, uniforms, push constants, and
     * vertex/index bindings.
     *
     * @return number of executed command records
     */
    public static int replay(
        MemorySegment stream, CommandEncoder encoder, ResourceTable resources,
        boolean allowSubmit, SceneColorCopy sceneCopy
    ) {
        Objects.requireNonNull(stream, "stream");
        Objects.requireNonNull(encoder, "encoder");
        Objects.requireNonNull(resources, "resources");

        long cap = stream.byteSize();
        if (cap < HEADER_BYTES) throw new MrhiException("MRHI stream shorter than 16-byte header", 0);
        if (stream.get(I32_LE, 0L) != MRHI_MAGIC) throw new MrhiException("Bad MRHI magic", 0);
        int ver = Short.toUnsignedInt(stream.get(I16_LE, 4L));
        if (ver != MRHI_VERSION) throw new MrhiException("Unsupported MRHI version: " + ver, 0);
        int hdrFlags = Short.toUnsignedInt(stream.get(I16_LE, 6L));
        if (hdrFlags != 0) throw new MrhiException("Non-zero MRHI header flags: " + hdrFlags, 0);
        long wantCount = Integer.toUnsignedLong(stream.get(I32_LE, 8L));
        long total = Integer.toUnsignedLong(stream.get(I32_LE, 12L));
        if (total < HEADER_BYTES || total > cap) throw new MrhiException("Truncated MRHI stream: " + total + " > " + cap, 0);
        if ((total & 7L) != 0L) throw new MrhiException("Unaligned MRHI byte_len: " + total, 0);

        GpuTextureView[] colorViews = new GpuTextureView[MAX_COLOR_ATTACHMENTS];
        DeferredPass dp = sceneCopy != null ? new DeferredPass() : null;
        RenderPass pass = null;
        long cur = HEADER_BYTES;
        int seen = 0;

        try {
            while (cur < total) {
                if (total - cur < RECORD_HEADER_BYTES) throw new MrhiException("Truncated MRHI record header", seen);
                int op = Short.toUnsignedInt(stream.get(I16_LE, cur));
                int fl = Short.toUnsignedInt(stream.get(I16_LE, cur + 2L));
                if (fl != 0) throw new MrhiException("Non-zero MRHI record flags: " + fl, seen);
                long plen = Integer.toUnsignedLong(stream.get(I32_LE, cur + 4L));
                long padded = (plen + 7L) & ~7L;
                long p = cur + RECORD_HEADER_BYTES;
                if (padded > total - p) throw new MrhiException("Truncated MRHI record payload for op " + op, seen);
                if (seen >= wantCount) throw new MrhiException("MRHI record count exceeds header cmd_count", seen);

                switch (op) {
                    case CMD_WRITE_BUFFER -> {
                        requireNoPass(dp != null ? dp.inPass : pass != null, op, seen);
                        if (plen < 24L) throw badLen(op, plen, seen);
                        GpuBuffer buf = reqBuf(resources, stream.get(I64_LE, p), seen);
                        long off = stream.get(I64_LE, p + 8L);
                        long slen = stream.get(I64_LE, p + 16L);
                        long dlen = plen - 24L;
                        long bufLen = buf.size();
                        if (off < 0L || slen < 0L || dlen > slen || off > bufLen || dlen > bufLen - off) {
                            throw new MrhiException("CMD_WRITE_BUFFER out of bounds", seen);
                        }
                        ByteBuffer data = ensureDirect(stream.asSlice(p + 24L, dlen).asByteBuffer());
                        encoder.writeToBuffer(new GpuBufferSlice(buf, off, dlen), data);
                    }
                    case CMD_COPY_BUFFER -> {
                        requireNoPass(dp != null ? dp.inPass : pass != null, op, seen);
                        if (plen != 40L) throw badLen(op, plen, seen);
                        GpuBuffer src = reqBuf(resources, stream.get(I64_LE, p), seen);
                        long srcOff = stream.get(I64_LE, p + 8L);
                        GpuBuffer dst = reqBuf(resources, stream.get(I64_LE, p + 16L), seen);
                        long dstOff = stream.get(I64_LE, p + 24L);
                        long len = stream.get(I64_LE, p + 32L);
                        if (srcOff < 0L || dstOff < 0L || len < 0L) throw new MrhiException("CMD_COPY_BUFFER negative range", seen);
                        if (src == dst && len > 0L && srcOff < dstOff + len && dstOff < srcOff + len) {
                            throw new MrhiException("CMD_COPY_BUFFER overlapping same-buffer range", seen);
                        }
                        if (len > 0L) {
                            encoder.copyToBuffer(new GpuBufferSlice(src, srcOff, len), new GpuBufferSlice(dst, dstOff, len));
                        }
                    }
                    case CMD_BEGIN_PASS -> {
                        requireNoPass(dp != null ? dp.inPass : pass != null, op, seen);
                        if (plen < 40L) throw badLen(op, plen, seen);
                        int cc = Byte.toUnsignedInt(stream.get(U8, p + 27L));
                        if (cc > MAX_COLOR_ATTACHMENTS || plen != 40L + (long) cc * 32L) throw badLen(op, plen, seen);
                        int rx = stream.get(I32_LE, p);
                        int ry = stream.get(I32_LE, p + 4L);
                        int rw = stream.get(I32_LE, p + 8L);
                        int rh = stream.get(I32_LE, p + 12L);
                        if (rw <= 0 || rh <= 0) throw new MrhiException("CMD_BEGIN_PASS invalid render area", seen);
                        long depthH = stream.get(I64_LE, p + 16L);
                        int dLoad = Byte.toUnsignedInt(stream.get(U8, p + 24L));
                        int dStore = Byte.toUnsignedInt(stream.get(U8, p + 25L));
                        byte clearStencil = stream.get(U8, p + 26L);
                        double clearDepth = Double.longBitsToDouble(stream.get(I64_LE, p + 32L));
                        GpuTextureView depthView = depthH != 0L ? reqView(resources, depthH, seen) : null;
                        boolean writesMainColor = false;
                        long mainColorH = sceneCopy != null ? sceneCopy.mainColorHandle() : 0L;
                        for (int i = 0; i < cc; i++) {
                            long co = p + 40L + (long) i * 32L;
                            long ch = stream.get(I64_LE, co);
                            colorViews[i] = reqView(resources, ch, seen);
                            if (dp != null && ch == mainColorH) {
                                writesMainColor = true;
                            }
                        }
                        RenderPassLayout layout = resources.renderPassLayout(colorViews, cc, depthView);
                        if (layout == null) throw new MrhiException("Missing RenderPassLayout for CMD_BEGIN_PASS", seen);
                        boolean canSplit = dp != null && layout.subpasses().size() == 1;
                        boolean forceStore = dp != null && writesMainColor && canSplit;
                        boolean hasClear = false;
                        boolean clearsMainColor = false;
                        RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "marrow:mrhi", layout);
                        for (int i = 0; i < cc; i++) {
                            long co = p + 40L + (long) i * 32L;
                            long ch = stream.get(I64_LE, co);
                            int cLoad = Byte.toUnsignedInt(stream.get(U8, co + 8L));
                            int cStore = Byte.toUnsignedInt(stream.get(U8, co + 9L));
                            if (cStore != STORE_STORE && cStore != STORE_DONT_CARE) {
                                throw new MrhiException("Invalid color StoreOp: " + cStore, seen);
                            }
                            if (cLoad == LOAD_CLEAR) {
                                hasClear = true;
                                if (dp != null && ch == mainColorH) clearsMainColor = true;
                            }
                            float cr = Float.intBitsToFloat(stream.get(I32_LE, co + 16L));
                            float cg = Float.intBitsToFloat(stream.get(I32_LE, co + 20L));
                            float cb = Float.intBitsToFloat(stream.get(I32_LE, co + 24L));
                            float ca = Float.intBitsToFloat(stream.get(I32_LE, co + 28L));
                            int effStore = forceStore ? STORE_STORE : cStore;
                            addColorAttachment(b, colorViews[i], cLoad, effStore, cr, cg, cb, ca, seen);
                            if (dp != null) dp.colorStores[i] = effStore;
                        }
                        int effDepthStore = dStore;
                        if (depthView != null) {
                            if (dStore != STORE_STORE && dStore != STORE_DONT_CARE) {
                                throw new MrhiException("Invalid depth StoreOp: " + dStore, seen);
                            }
                            if (dLoad == LOAD_CLEAR) hasClear = true;
                            effDepthStore = forceStore ? STORE_STORE : dStore;
                            addDepthAttachment(b, depthView, dLoad, effDepthStore, (float) clearDepth, clearStencil, seen);
                        }
                        RenderPass.RenderArea area = new RenderPass.RenderArea(rx, ry, rw, rh);
                        RenderPassDescriptor desc = b.build(area);
                        if (dp != null) {
                            dp.beginPass(
                                desc, layout, area, colorViews, cc, depthView, effDepthStore,
                                writesMainColor, clearsMainColor, hasClear, canSplit);
                            if (!canSplit) {
                                if (dp.sceneCopyDirty) {
                                    sceneCopy.copySceneColor(encoder);
                                    dp.sceneCopyDirty = false;
                                }
                                dp.ensureOpened(encoder, seen);
                            }
                        } else {
                            pass = encoder.createRenderPass(desc);
                        }
                    }
                    case CMD_NEXT_SUBPASS -> {
                        if (plen != 0L) throw badLen(op, plen, seen);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            dp.ensureOpened(encoder, seen).nextSubpass();
                            dp.onNextSubpass();
                        } else {
                            requirePass(pass, op, seen).nextSubpass();
                        }
                    }
                    case CMD_END_PASS -> {
                        if (plen != 0L) throw badLen(op, plen, seen);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            dp.endPass(encoder);
                        } else {
                            requirePass(pass, op, seen).close();
                            pass = null;
                        }
                    }
                    case CMD_SET_PIPELINE -> {
                        if (plen != 8L) throw badLen(op, plen, seen);
                        long pipeH = stream.get(I64_LE, p);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            CompiledRenderPipeline pipe = pipeH != 0L ? resources.pipeline(pipeH) : null;
                            if (pipe == null || pipe.isClosed()) {
                                dp.setSkippedPipeline();
                                sceneCopy.onSkippedPipeline(pipeH);
                            } else {
                                dp.setPipeline(pipe, sceneCopy.pipelineReadsSceneColor(pipeH));
                            }
                        } else {
                            CompiledRenderPipeline pipe = resources.pipeline(pipeH);
                            if (pipe == null) throw new MrhiException("Invalid pipeline handle", seen);
                            requirePass(pass, op, seen).setPipeline(pipe);
                        }
                    }
                    case CMD_SET_UNIFORM_BUFFER -> {
                        if (plen != 32L) throw badLen(op, plen, seen);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            if (dp.skippingInvalidPipe) break;
                        }
                        int slot = stream.get(I32_LE, p);
                        String name = reqUniform(resources, slot, seen);
                        GpuBuffer buf = reqBuf(resources, stream.get(I64_LE, p + 8L), seen);
                        long off = stream.get(I64_LE, p + 16L);
                        long len = stream.get(I64_LE, p + 24L);
                        long bufLen = buf.size();
                        if (buf.isClosed()) throw new MrhiException("CMD_SET_UNIFORM_BUFFER buffer is closed", seen);
                        if ((buf.usage() & GpuBuffer.USAGE_UNIFORM) == 0) {
                            throw new MrhiException("CMD_SET_UNIFORM_BUFFER buffer lacks USAGE_UNIFORM", seen);
                        }
                        if (off < 0L || len <= 0L || off > bufLen || len > bufLen - off) {
                            throw new MrhiException("CMD_SET_UNIFORM_BUFFER out of bounds", seen);
                        }
                        GpuBufferSlice slice = new GpuBufferSlice(buf, off, len);
                        if (dp != null) {
                            dp.setUniformBuffer(slot, name, slice, seen);
                        } else {
                            requirePass(pass, op, seen).setUniform(name, slice);
                        }
                    }
                    case CMD_SET_UNIFORM_TEXTURE -> {
                        if (plen != 24L) throw badLen(op, plen, seen);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            if (dp.skippingInvalidPipe) break;
                        }
                        int slot = stream.get(I32_LE, p);
                        String name = reqUniform(resources, slot, seen);
                        long viewH = stream.get(I64_LE, p + 8L);
                        GpuSampler samp = resources.sampler(stream.get(I64_LE, p + 16L));
                        if (samp == null) throw new MrhiException("Invalid sampler handle", seen);
                        if (dp != null && viewH == sceneCopy.sceneColorCopyHandle()) {
                            if (samp.isClosed()) {
                                throw new MrhiException("CMD_SET_UNIFORM_TEXTURE view or sampler is closed", seen);
                            }
                            dp.setUniformSceneCopy(slot, name, samp, seen);
                        } else {
                            GpuTextureView view = reqView(resources, viewH, seen);
                            if (view.isClosed() || samp.isClosed()) {
                                throw new MrhiException("CMD_SET_UNIFORM_TEXTURE view or sampler is closed", seen);
                            }
                            if (dp != null) {
                                dp.setUniformTexture(slot, name, view, samp, seen);
                            } else {
                                requirePass(pass, op, seen).setUniform(name, view, samp);
                            }
                        }
                    }
                    case CMD_PUSH_CONSTANTS -> {
                        if (plen > MAX_PUSH_CONSTANT_BYTES || (plen & 3L) != 0L) throw badLen(op, plen, seen);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            if (dp.skippingInvalidPipe) break;
                            if (dp.curPipe == null) {
                                throw new MrhiException("CMD_PUSH_CONSTANTS requires a bound pipeline", seen);
                            }
                            dp.setPushConstants(p, plen);
                        } else {
                            requirePass(pass, op, seen).pushConstants(ensureDirect(stream.asSlice(p, plen).asByteBuffer()));
                        }
                    }
                    case CMD_SET_VIEWPORT -> {
                        if (plen != 16L) throw badLen(op, plen, seen);
                        int vx = stream.get(I32_LE, p);
                        int vy = stream.get(I32_LE, p + 4L);
                        int vw = stream.get(I32_LE, p + 8L);
                        int vh = stream.get(I32_LE, p + 12L);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            dp.setViewport(vx, vy, vw, vh);
                        } else {
                            requirePass(pass, op, seen).setViewport(vx, vy, vw, vh);
                        }
                    }
                    case CMD_ENABLE_SCISSOR -> {
                        if (plen != 16L) throw badLen(op, plen, seen);
                        int sx = stream.get(I32_LE, p);
                        int sy = stream.get(I32_LE, p + 4L);
                        int sw = stream.get(I32_LE, p + 8L);
                        int sh = stream.get(I32_LE, p + 12L);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            dp.enableScissor(sx, sy, sw, sh);
                        } else {
                            requirePass(pass, op, seen).enableScissor(sx, sy, sw, sh);
                        }
                    }
                    case CMD_DISABLE_SCISSOR -> {
                        if (plen != 0L) throw badLen(op, plen, seen);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            dp.disableScissor();
                        } else {
                            requirePass(pass, op, seen).disableScissor();
                        }
                    }
                    case CMD_SET_VERTEX_BUFFER -> {
                        if (plen != 32L) throw badLen(op, plen, seen);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            if (dp.skippingInvalidPipe) break;
                        }
                        int slot = stream.get(I32_LE, p);
                        GpuBuffer buf = reqBuf(resources, stream.get(I64_LE, p + 8L), seen);
                        long off = stream.get(I64_LE, p + 16L);
                        long len = stream.get(I64_LE, p + 24L);
                        if (len == 0L && off >= 0L && off < buf.size()) len = buf.size() - off;
                        GpuBufferSlice slice = new GpuBufferSlice(buf, off, len);
                        if (dp != null) {
                            dp.setVertexBuffer(slot, slice, seen);
                        } else {
                            requirePass(pass, op, seen).setVertexBuffer(slot, slice);
                        }
                    }
                    case CMD_SET_INDEX_BUFFER -> {
                        if (plen != 16L) throw badLen(op, plen, seen);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            if (dp.skippingInvalidPipe) break;
                        }
                        GpuBuffer buf = reqBuf(resources, stream.get(I64_LE, p), seen);
                        int rawTy = stream.get(I32_LE, p + 8L);
                        IndexType ty = switch (rawTy) {
                            case 0 -> IndexType.SHORT;
                            case 1 -> IndexType.INT;
                            default -> throw new MrhiException("Invalid IndexType: " + rawTy, seen);
                        };
                        if (dp != null) {
                            dp.setIndexBuffer(buf, ty);
                        } else {
                            requirePass(pass, op, seen).setIndexBuffer(buf, ty);
                        }
                    }
                    case CMD_DRAW -> {
                        if (plen != 16L) throw badLen(op, plen, seen);
                        int vc = stream.get(I32_LE, p);
                        int ic = stream.get(I32_LE, p + 4L);
                        int fv = stream.get(I32_LE, p + 8L);
                        int fi = stream.get(I32_LE, p + 12L);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            if (dp.skippingInvalidPipe || vc == 0 || ic == 0) break;
                            dp.prepareDraw(stream, encoder, resources, sceneCopy, seen).draw(vc, ic, fv, fi);
                            dp.afterDraw();
                        } else {
                            requirePass(pass, op, seen).draw(vc, ic, fv, fi);
                        }
                    }
                    case CMD_DRAW_INDEXED -> {
                        if (plen != 24L) throw badLen(op, plen, seen);
                        int ic = stream.get(I32_LE, p);
                        int inst = stream.get(I32_LE, p + 4L);
                        int fi = stream.get(I32_LE, p + 8L);
                        int vo = stream.get(I32_LE, p + 12L);
                        int fInst = stream.get(I32_LE, p + 16L);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            if (dp.skippingInvalidPipe || ic == 0 || inst == 0) break;
                            dp.prepareDraw(stream, encoder, resources, sceneCopy, seen).drawIndexed(ic, inst, fi, vo, fInst);
                            dp.afterDraw();
                        } else {
                            requirePass(pass, op, seen).drawIndexed(ic, inst, fi, vo, fInst);
                        }
                    }
                    case CMD_DRAW_INDIRECT -> {
                        if (plen != 32L) throw badLen(op, plen, seen);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            if (dp.skippingInvalidPipe) break;
                        }
                        GpuBuffer buf = reqBuf(resources, stream.get(I64_LE, p), seen);
                        long off = stream.get(I64_LE, p + 8L);
                        long len = stream.get(I64_LE, p + 16L);
                        int count = stream.get(I32_LE, p + 24L);
                        if (dp != null) {
                            if (count == 0) break;
                            dp.prepareDraw(stream, encoder, resources, sceneCopy, seen)
                                .drawIndirect(new GpuBufferSlice(buf, off, len), count);
                            dp.afterDraw();
                        } else {
                            requirePass(pass, op, seen).drawIndirect(new GpuBufferSlice(buf, off, len), count);
                        }
                    }
                    case CMD_DRAW_INDEXED_INDIRECT -> {
                        if (plen != 32L) throw badLen(op, plen, seen);
                        if (dp != null) {
                            requireInPass(dp.inPass, op, seen);
                            if (dp.skippingInvalidPipe) break;
                        }
                        GpuBuffer buf = reqBuf(resources, stream.get(I64_LE, p), seen);
                        long off = stream.get(I64_LE, p + 8L);
                        long len = stream.get(I64_LE, p + 16L);
                        int count = stream.get(I32_LE, p + 24L);
                        if (dp != null) {
                            if (count == 0) break;
                            dp.prepareDraw(stream, encoder, resources, sceneCopy, seen)
                                .drawIndexedIndirect(new GpuBufferSlice(buf, off, len), count);
                            dp.afterDraw();
                        } else {
                            requirePass(pass, op, seen).drawIndexedIndirect(new GpuBufferSlice(buf, off, len), count);
                        }
                    }
                    case CMD_SUBMIT -> {
                        requireNoPass(dp != null ? dp.inPass : pass != null, op, seen);
                        if (plen != 0L) throw badLen(op, plen, seen);
                        if (allowSubmit) {
                            encoder.submit();
                        }
                    }
                    default -> throw new MrhiException("Unknown MRHI opcode: " + op, seen);
                }
                seen++;
                cur = p + padded;
            }
            if (seen != wantCount) {
                throw new MrhiException("MRHI cmd_count mismatch: expected " + wantCount + ", saw " + seen, seen);
            }
            if (pass != null || (dp != null && dp.inPass)) {
                throw new MrhiException("MRHI stream ended with an unclosed render pass", seen);
            }
            return seen;
        } finally {
            if (pass != null) {
                pass.close();
            }
            if (dp != null && dp.pass != null) {
                dp.pass.close();
                dp.pass = null;
            }
        }
    }

    /** Tracks pass-scoped state so a scene-copy stream can split a {@link RenderPass} around {@code copySceneColor}. */
    private static final class DeferredPass {
        private static final int MAX_UNIFORMS = 32;
        private static final int MAX_VBOS = 16;
        private static final int SCENE_COLOR_SLOT = 1;
        private static final int SCENE_COLOR_SLOT_BIT = 1 << SCENE_COLOR_SLOT;

        RenderPass pass;
        boolean inPass;
        boolean openedOnce;
        boolean writesMainColor;
        boolean clearsMainColor;
        boolean hasClear;
        boolean canSplit;
        boolean sceneCopyDirty = true;

        RenderPassDescriptor initialDesc;
        RenderPassLayout layout;
        RenderPass.RenderArea renderArea;
        int colorCount;
        final GpuTextureView[] colorViews = new GpuTextureView[MAX_COLOR_ATTACHMENTS];
        final int[] colorStores = new int[MAX_COLOR_ATTACHMENTS];
        GpuTextureView depthView;
        int depthStore;

        boolean skippingInvalidPipe;
        CompiledRenderPipeline curPipe;
        boolean curPipeReadsScene;
        boolean pipeDirty;
        boolean lastFlushedReadsScene;

        int uniBoundMask;
        int uniDirtyMask;
        int uniSceneCopyMask;
        final String[] uniName = new String[MAX_UNIFORMS];
        final GpuBufferSlice[] uniBuf = new GpuBufferSlice[MAX_UNIFORMS];
        final GpuTextureView[] uniView = new GpuTextureView[MAX_UNIFORMS];
        final GpuSampler[] uniSamp = new GpuSampler[MAX_UNIFORMS];

        boolean hasPush;
        boolean pushDirty;
        long pushOff;
        long pushLen;

        boolean hasViewport;
        boolean viewportDirty;
        int vpX, vpY, vpW, vpH;

        boolean scissorEnabled;
        boolean scissorDirty;
        int scX, scY, scW, scH;

        int vboBoundMask;
        int vboDirtyMask;
        final GpuBufferSlice[] vbos = new GpuBufferSlice[MAX_VBOS];
        GpuBuffer ibo;
        IndexType iboType;
        boolean iboDirty;

        void beginPass(
            RenderPassDescriptor desc, RenderPassLayout layout, RenderPass.RenderArea area,
            GpuTextureView[] colors, int cc, GpuTextureView depth, int dStore,
            boolean writesMain, boolean clearsMain, boolean hasClear, boolean canSplit
        ) {
            this.inPass = true;
            this.openedOnce = false;
            this.initialDesc = desc;
            this.layout = layout;
            this.renderArea = area;
            this.colorCount = cc;
            System.arraycopy(colors, 0, this.colorViews, 0, cc);
            this.depthView = depth;
            this.depthStore = dStore;
            this.writesMainColor = writesMain;
            this.clearsMainColor = clearsMain;
            this.hasClear = hasClear;
            this.canSplit = canSplit;
            clearDrawState();
        }

        void onNextSubpass() {
            this.canSplit = false;
            this.skippingInvalidPipe = false;
            this.curPipe = null;
            this.curPipeReadsScene = false;
            this.pipeDirty = false;
            this.hasPush = false;
            this.pushDirty = false;
        }

        void endPass(CommandEncoder encoder) {
            if (pass == null && !openedOnce && hasClear) {
                RenderPass clearPass = encoder.createRenderPass(initialDesc);
                clearPass.close();
                if (clearsMainColor) {
                    sceneCopyDirty = true;
                }
            } else if (pass != null) {
                RenderPass open = pass;
                pass = null;
                open.close();
            }
            for (int i = 0; i < colorCount; i++) colorViews[i] = null;
            colorCount = 0;
            depthView = null;
            initialDesc = null;
            layout = null;
            renderArea = null;
            inPass = false;
            openedOnce = false;
            clearDrawState();
        }

        private void clearDrawState() {
            skippingInvalidPipe = false;
            curPipe = null;
            curPipeReadsScene = false;
            pipeDirty = false;
            lastFlushedReadsScene = false;
            int m = uniBoundMask;
            while (m != 0) {
                int s = Integer.numberOfTrailingZeros(m);
                m &= ~(1 << s);
                uniName[s] = null;
                uniBuf[s] = null;
                uniView[s] = null;
                uniSamp[s] = null;
            }
            uniBoundMask = 0;
            uniDirtyMask = 0;
            uniSceneCopyMask = 0;
            hasPush = false;
            pushDirty = false;
            pushOff = 0L;
            pushLen = 0L;
            hasViewport = false;
            viewportDirty = false;
            scissorEnabled = false;
            scissorDirty = false;
            int vm = vboBoundMask;
            while (vm != 0) {
                int s = Integer.numberOfTrailingZeros(vm);
                vm &= ~(1 << s);
                vbos[s] = null;
            }
            vboBoundMask = 0;
            vboDirtyMask = 0;
            ibo = null;
            iboType = null;
            iboDirty = false;
        }

        void setSkippedPipeline() {
            skippingInvalidPipe = true;
            curPipe = null;
            curPipeReadsScene = false;
            pipeDirty = false;
            hasPush = false;
            pushDirty = false;
        }

        void setPipeline(CompiledRenderPipeline pipe, boolean readsScene) {
            skippingInvalidPipe = false;
            curPipe = pipe;
            curPipeReadsScene = readsScene;
            pipeDirty = true;
            // Matches FrontendRenderPass.setPipeline, which resets constantsPushed.
            hasPush = false;
            pushDirty = false;
        }

        void setUniformBuffer(int slot, String name, GpuBufferSlice slice, int seen) {
            checkUniformSlot(slot, seen);
            int bit = 1 << slot;
            uniName[slot] = name;
            uniBuf[slot] = slice;
            uniView[slot] = null;
            uniSamp[slot] = null;
            uniSceneCopyMask &= ~bit;
            uniBoundMask |= bit;
            uniDirtyMask |= bit;
        }

        void setUniformTexture(int slot, String name, GpuTextureView view, GpuSampler samp, int seen) {
            checkUniformSlot(slot, seen);
            int bit = 1 << slot;
            uniName[slot] = name;
            uniBuf[slot] = null;
            uniView[slot] = view;
            uniSamp[slot] = samp;
            uniSceneCopyMask &= ~bit;
            uniBoundMask |= bit;
            uniDirtyMask |= bit;
        }

        void setUniformSceneCopy(int slot, String name, GpuSampler samp, int seen) {
            checkUniformSlot(slot, seen);
            int bit = 1 << slot;
            uniName[slot] = name;
            uniBuf[slot] = null;
            uniView[slot] = null;
            uniSamp[slot] = samp;
            uniSceneCopyMask |= bit;
            uniBoundMask |= bit;
            uniDirtyMask |= bit;
        }

        private static void checkUniformSlot(int slot, int seen) {
            if (slot < 0 || slot >= MAX_UNIFORMS) {
                throw new MrhiException("Uniform slot out of range: " + slot, seen);
            }
        }

        void setPushConstants(long off, long len) {
            hasPush = true;
            pushDirty = true;
            pushOff = off;
            pushLen = len;
        }

        void setViewport(int x, int y, int w, int h) {
            hasViewport = true;
            viewportDirty = true;
            vpX = x;
            vpY = y;
            vpW = w;
            vpH = h;
        }

        void enableScissor(int x, int y, int w, int h) {
            scissorEnabled = true;
            scissorDirty = true;
            scX = x;
            scY = y;
            scW = w;
            scH = h;
        }

        void disableScissor() {
            scissorEnabled = false;
            scissorDirty = true;
        }

        void setVertexBuffer(int slot, GpuBufferSlice slice, int seen) {
            if (slot < 0 || slot >= MAX_VBOS) {
                throw new MrhiException("Vertex buffer slot out of range: " + slot, seen);
            }
            int bit = 1 << slot;
            vbos[slot] = slice;
            vboBoundMask |= bit;
            vboDirtyMask |= bit;
        }

        void setIndexBuffer(GpuBuffer buf, IndexType type) {
            ibo = buf;
            iboType = type;
            iboDirty = true;
        }

        RenderPass ensureOpened(CommandEncoder encoder, int seen) {
            if (pass == null) {
                RenderPassDescriptor desc = openedOnce ? buildReopenDesc(seen) : initialDesc;
                pass = encoder.createRenderPass(desc);
                if (!openedOnce && clearsMainColor) {
                    sceneCopyDirty = true;
                }
                openedOnce = true;
                viewportDirty = hasViewport;
                scissorDirty = scissorEnabled;
                pipeDirty = curPipe != null;
                uniDirtyMask = uniBoundMask;
                pushDirty = hasPush;
                vboDirtyMask = vboBoundMask;
                iboDirty = ibo != null;
            }
            return pass;
        }

        private RenderPassDescriptor buildReopenDesc(int seen) {
            RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "marrow:mrhi", layout);
            for (int i = 0; i < colorCount; i++) {
                addColorAttachment(b, colorViews[i], LOAD_LOAD, colorStores[i], 0f, 0f, 0f, 1f, seen);
            }
            if (depthView != null) {
                addDepthAttachment(b, depthView, LOAD_LOAD, depthStore, 0f, (byte) 0, seen);
            }
            return b.build(renderArea);
        }

        RenderPass prepareDraw(
            MemorySegment stream, CommandEncoder encoder, ResourceTable resources,
            SceneColorCopy sceneCopy, int seen
        ) {
            if (curPipe == null) {
                throw new MrhiException("MRHI draw requires a bound pipeline", seen);
            }
            boolean needsSceneCopy = (uniSceneCopyMask & ~SCENE_COLOR_SLOT_BIT) != 0
                || (curPipeReadsScene && (uniSceneCopyMask & SCENE_COLOR_SLOT_BIT) != 0);
            if (needsSceneCopy && sceneCopyDirty && canSplit) {
                if (pass != null) {
                    RenderPass open = pass;
                    pass = null;
                    open.close();
                }
                sceneCopy.copySceneColor(encoder);
                sceneCopyDirty = false;
            }
            boolean wasOpen = pass != null;
            RenderPass rp = ensureOpened(encoder, seen);
            if (wasOpen && (uniSceneCopyMask & SCENE_COLOR_SLOT_BIT) != 0
                && curPipeReadsScene != lastFlushedReadsScene) {
                uniDirtyMask |= SCENE_COLOR_SLOT_BIT;
            }
            if (viewportDirty) {
                rp.setViewport(vpX, vpY, vpW, vpH);
                viewportDirty = false;
            }
            if (scissorDirty) {
                if (scissorEnabled) {
                    rp.enableScissor(scX, scY, scW, scH);
                } else {
                    rp.disableScissor();
                }
                scissorDirty = false;
            }
            if (pipeDirty) {
                rp.setPipeline(curPipe);
                pipeDirty = false;
            }
            int m = uniDirtyMask;
            while (m != 0) {
                int s = Integer.numberOfTrailingZeros(m);
                int bit = 1 << s;
                m &= ~bit;
                if (uniBuf[s] != null) {
                    rp.setUniform(uniName[s], uniBuf[s]);
                } else {
                    GpuTextureView view;
                    if ((uniSceneCopyMask & bit) != 0) {
                        if (s == SCENE_COLOR_SLOT && !curPipeReadsScene) {
                            view = sceneCopy.unusedSceneColorView();
                            if (view == null) {
                                view = reqView(resources, sceneCopy.sceneColorCopyHandle(), seen);
                            }
                        } else {
                            view = reqView(resources, sceneCopy.sceneColorCopyHandle(), seen);
                        }
                        if (view.isClosed()) {
                            throw new MrhiException("CMD_SET_UNIFORM_TEXTURE view or sampler is closed", seen);
                        }
                    } else {
                        view = uniView[s];
                    }
                    rp.setUniform(uniName[s], view, uniSamp[s]);
                }
            }
            uniDirtyMask = 0;
            lastFlushedReadsScene = curPipeReadsScene;
            if (pushDirty) {
                rp.pushConstants(ensureDirect(stream.asSlice(pushOff, pushLen).asByteBuffer()));
                pushDirty = false;
            }
            int vm = vboDirtyMask;
            while (vm != 0) {
                int s = Integer.numberOfTrailingZeros(vm);
                vm &= ~(1 << s);
                rp.setVertexBuffer(s, vbos[s]);
            }
            vboDirtyMask = 0;
            if (iboDirty) {
                rp.setIndexBuffer(ibo, iboType);
                iboDirty = false;
            }
            return rp;
        }

        void afterDraw() {
            if (writesMainColor) {
                sceneCopyDirty = true;
            }
        }
    }

    private static void addColorAttachment(
        RenderPassDescriptor.Builder b, GpuTextureView view, int load, int store,
        float r, float g, float bl, float a, int seen
    ) {
        if (store != STORE_STORE && store != STORE_DONT_CARE) throw new MrhiException("Invalid color StoreOp: " + store, seen);
        boolean keep = store == STORE_STORE;
        switch (load) {
            case LOAD_LOAD -> {
                if (keep) b.withAttachment(view);
                else b.withAttachment(new RenderPassDescriptor.Attachment(view, true, false, null));
            }
            case LOAD_CLEAR -> {
                Vector4f col = new Vector4f(r, g, bl, a);
                if (keep) b.withAttachment(view, col);
                else b.withAttachmentDontStore(view, col);
            }
            case LOAD_DONT_CARE -> {
                if (keep) b.withAttachmentDontLoad(view);
                else b.withAttachmentDontLoadDontStore(view);
            }
            default -> throw new MrhiException("Invalid color LoadOp: " + load, seen);
        }
    }

    private static void addDepthAttachment(
        RenderPassDescriptor.Builder b, GpuTextureView view, int load, int store,
        float clearDepth, byte clearStencil, int seen
    ) {
        if (store != STORE_STORE && store != STORE_DONT_CARE) throw new MrhiException("Invalid depth StoreOp: " + store, seen);
        boolean keep = store == STORE_STORE;
        switch (load) {
            case LOAD_LOAD -> {
                if (keep) b.withAttachment(view);
                else b.withAttachment(new RenderPassDescriptor.Attachment(view, true, false, null));
            }
            case LOAD_CLEAR -> {
                if (keep) b.withAttachment(view, clearDepth, clearStencil);
                else b.withAttachmentDontStore(view, clearDepth, clearStencil);
            }
            case LOAD_DONT_CARE -> {
                if (keep) b.withAttachmentDontLoad(view);
                else b.withAttachmentDontLoadDontStore(view);
            }
            default -> throw new MrhiException("Invalid depth LoadOp: " + load, seen);
        }
    }

    private static RenderPass requirePass(RenderPass pass, int op, int seen) {
        if (pass == null) throw new MrhiException("MRHI op " + op + " requires an active render pass", seen);
        return pass;
    }

    private static void requireInPass(boolean inPass, int op, int seen) {
        if (!inPass) throw new MrhiException("MRHI op " + op + " requires an active render pass", seen);
    }

    private static void requireNoPass(boolean inPass, int op, int seen) {
        if (inPass) throw new MrhiException("MRHI op " + op + " is invalid inside an active render pass", seen);
    }

    private static GpuBuffer reqBuf(ResourceTable rt, long h, int seen) {
        GpuBuffer b = h != 0L ? rt.buffer(h) : null;
        if (b == null) throw new MrhiException("Invalid buffer handle: " + h, seen);
        return b;
    }

    private static GpuTextureView reqView(ResourceTable rt, long h, int seen) {
        GpuTextureView v = h != 0L ? rt.textureView(h) : null;
        if (v == null) throw new MrhiException("Invalid texture view handle: " + h, seen);
        return v;
    }

    private static String reqUniform(ResourceTable rt, int slot, int seen) {
        String n = rt.uniformName(slot);
        if (n == null || n.isEmpty()) throw new MrhiException("Unmapped uniform slot: " + slot, seen);
        return n;
    }

    private static MrhiException badLen(int op, long plen, int seen) {
        return new MrhiException("Bad MRHI payload length " + plen + " for op " + op, seen);
    }
}