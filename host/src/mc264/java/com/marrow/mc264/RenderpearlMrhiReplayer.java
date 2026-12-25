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
        return replay(stream, encoder, resources, true);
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
                        requireNoPass(pass, op, seen);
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
                        requireNoPass(pass, op, seen);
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
                        requireNoPass(pass, op, seen);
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
                        for (int i = 0; i < cc; i++) {
                            long co = p + 40L + (long) i * 32L;
                            colorViews[i] = reqView(resources, stream.get(I64_LE, co), seen);
                        }
                        RenderPassLayout layout = resources.renderPassLayout(colorViews, cc, depthView);
                        if (layout == null) throw new MrhiException("Missing RenderPassLayout for CMD_BEGIN_PASS", seen);
                        RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "marrow:mrhi", layout);
                        for (int i = 0; i < cc; i++) {
                            long co = p + 40L + (long) i * 32L;
                            int cLoad = Byte.toUnsignedInt(stream.get(U8, co + 8L));
                            int cStore = Byte.toUnsignedInt(stream.get(U8, co + 9L));
                            float cr = Float.intBitsToFloat(stream.get(I32_LE, co + 16L));
                            float cg = Float.intBitsToFloat(stream.get(I32_LE, co + 20L));
                            float cb = Float.intBitsToFloat(stream.get(I32_LE, co + 24L));
                            float ca = Float.intBitsToFloat(stream.get(I32_LE, co + 28L));
                            addColorAttachment(b, colorViews[i], cLoad, cStore, cr, cg, cb, ca, seen);
                        }
                        if (depthView != null) {
                            addDepthAttachment(b, depthView, dLoad, dStore, (float) clearDepth, clearStencil, seen);
                        }
                        pass = encoder.createRenderPass(b.build(new RenderPass.RenderArea(rx, ry, rw, rh)));
                    }
                    case CMD_NEXT_SUBPASS -> {
                        if (plen != 0L) throw badLen(op, plen, seen);
                        requirePass(pass, op, seen).nextSubpass();
                    }
                    case CMD_END_PASS -> {
                        if (plen != 0L) throw badLen(op, plen, seen);
                        requirePass(pass, op, seen).close();
                        pass = null;
                    }
                    case CMD_SET_PIPELINE -> {
                        if (plen != 8L) throw badLen(op, plen, seen);
                        CompiledRenderPipeline pipe = resources.pipeline(stream.get(I64_LE, p));
                        if (pipe == null) throw new MrhiException("Invalid pipeline handle", seen);
                        requirePass(pass, op, seen).setPipeline(pipe);
                    }
                    case CMD_SET_UNIFORM_BUFFER -> {
                        if (plen != 32L) throw badLen(op, plen, seen);
                        String name = reqUniform(resources, stream.get(I32_LE, p), seen);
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
                        requirePass(pass, op, seen).setUniform(name, new GpuBufferSlice(buf, off, len));
                    }
                    case CMD_SET_UNIFORM_TEXTURE -> {
                        if (plen != 24L) throw badLen(op, plen, seen);
                        String name = reqUniform(resources, stream.get(I32_LE, p), seen);
                        GpuTextureView view = reqView(resources, stream.get(I64_LE, p + 8L), seen);
                        GpuSampler samp = resources.sampler(stream.get(I64_LE, p + 16L));
                        if (samp == null) throw new MrhiException("Invalid sampler handle", seen);
                        if (view.isClosed() || samp.isClosed()) {
                            throw new MrhiException("CMD_SET_UNIFORM_TEXTURE view or sampler is closed", seen);
                        }
                        requirePass(pass, op, seen).setUniform(name, view, samp);
                    }
                    case CMD_PUSH_CONSTANTS -> {
                        if (plen > MAX_PUSH_CONSTANT_BYTES || (plen & 3L) != 0L) throw badLen(op, plen, seen);
                        requirePass(pass, op, seen).pushConstants(ensureDirect(stream.asSlice(p, plen).asByteBuffer()));
                    }
                    case CMD_SET_VIEWPORT -> {
                        if (plen != 16L) throw badLen(op, plen, seen);
                        requirePass(pass, op, seen).setViewport(
                            stream.get(I32_LE, p), stream.get(I32_LE, p + 4L),
                            stream.get(I32_LE, p + 8L), stream.get(I32_LE, p + 12L));
                    }
                    case CMD_ENABLE_SCISSOR -> {
                        if (plen != 16L) throw badLen(op, plen, seen);
                        requirePass(pass, op, seen).enableScissor(
                            stream.get(I32_LE, p), stream.get(I32_LE, p + 4L),
                            stream.get(I32_LE, p + 8L), stream.get(I32_LE, p + 12L));
                    }
                    case CMD_DISABLE_SCISSOR -> {
                        if (plen != 0L) throw badLen(op, plen, seen);
                        requirePass(pass, op, seen).disableScissor();
                    }
                    case CMD_SET_VERTEX_BUFFER -> {
                        if (plen != 32L) throw badLen(op, plen, seen);
                        int slot = stream.get(I32_LE, p);
                        GpuBuffer buf = reqBuf(resources, stream.get(I64_LE, p + 8L), seen);
                        long off = stream.get(I64_LE, p + 16L);
                        long len = stream.get(I64_LE, p + 24L);
                        if (len == 0L && off >= 0L && off < buf.size()) len = buf.size() - off;
                        requirePass(pass, op, seen).setVertexBuffer(slot, new GpuBufferSlice(buf, off, len));
                    }
                    case CMD_SET_INDEX_BUFFER -> {
                        if (plen != 16L) throw badLen(op, plen, seen);
                        GpuBuffer buf = reqBuf(resources, stream.get(I64_LE, p), seen);
                        int rawTy = stream.get(I32_LE, p + 8L);
                        IndexType ty = switch (rawTy) {
                            case 0 -> IndexType.SHORT;
                            case 1 -> IndexType.INT;
                            default -> throw new MrhiException("Invalid IndexType: " + rawTy, seen);
                        };
                        requirePass(pass, op, seen).setIndexBuffer(buf, ty);
                    }
                    case CMD_DRAW -> {
                        if (plen != 16L) throw badLen(op, plen, seen);
                        int vc = stream.get(I32_LE, p);
                        int ic = stream.get(I32_LE, p + 4L);
                        int fv = stream.get(I32_LE, p + 8L);
                        int fi = stream.get(I32_LE, p + 12L);
                        requirePass(pass, op, seen).draw(vc, ic, fv, fi);
                    }
                    case CMD_DRAW_INDEXED -> {
                        if (plen != 24L) throw badLen(op, plen, seen);
                        int ic = stream.get(I32_LE, p);
                        int inst = stream.get(I32_LE, p + 4L);
                        int fi = stream.get(I32_LE, p + 8L);
                        int vo = stream.get(I32_LE, p + 12L);
                        int fInst = stream.get(I32_LE, p + 16L);
                        requirePass(pass, op, seen).drawIndexed(ic, inst, fi, vo, fInst);
                    }
                    case CMD_DRAW_INDIRECT -> {
                        if (plen != 32L) throw badLen(op, plen, seen);
                        GpuBuffer buf = reqBuf(resources, stream.get(I64_LE, p), seen);
                        long off = stream.get(I64_LE, p + 8L);
                        long len = stream.get(I64_LE, p + 16L);
                        int count = stream.get(I32_LE, p + 24L);
                        requirePass(pass, op, seen).drawIndirect(new GpuBufferSlice(buf, off, len), count);
                    }
                    case CMD_DRAW_INDEXED_INDIRECT -> {
                        if (plen != 32L) throw badLen(op, plen, seen);
                        GpuBuffer buf = reqBuf(resources, stream.get(I64_LE, p), seen);
                        long off = stream.get(I64_LE, p + 8L);
                        long len = stream.get(I64_LE, p + 16L);
                        int count = stream.get(I32_LE, p + 24L);
                        requirePass(pass, op, seen).drawIndexedIndirect(new GpuBufferSlice(buf, off, len), count);
                    }
                    case CMD_SUBMIT -> {
                        requireNoPass(pass, op, seen);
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
            if (pass != null) {
                throw new MrhiException("MRHI stream ended with an unclosed render pass", seen);
            }
            return seen;
        } finally {
            if (pass != null) {
                pass.close();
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

    private static void requireNoPass(RenderPass pass, int op, int seen) {
        if (pass != null) throw new MrhiException("MRHI op " + op + " is invalid inside an active render pass", seen);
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