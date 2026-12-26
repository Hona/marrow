package com.marrow.mc264;

import com.marrow.hostcore.RenderFrameSync;
import com.marrow.mc264.bloodstream.BloodstreamMaterialAtlas;
import com.marrow.mc264.bloodstream.BloodstreamSpirv;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Proxy;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;
import org.joml.Matrix4f;

/**
 * Standalone, zero-reflection unit tests for {@link RenderpearlWorldBridge} built-in X-Ray
 * pipeline reservation, {@link RenderpearlWorldBridge#resetUserResources()}, shared {@code MRHI}
 * arena watermark draining, and {@link RenderpearlItemIconBaker#reset()}.
 */
public final class RenderpearlWorldBridgeTest {
    private static final ValueLayout.OfLong I64_LE =
        ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static int checks;

    private RenderpearlWorldBridgeTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static final class FakeBuffer implements GpuBuffer {
        private final long size;
        private boolean closed;
        int closeCount;

        FakeBuffer(long size) { this.size = size; }
        @Override public long size() { return size; }
        @Override public int usage() { return USAGE_VERTEX | USAGE_COPY_DST; }
        @Override public boolean isClosed() { return closed; }
        @Override public GpuBufferSlice.MappedView map(long off, long len, boolean r, boolean w) {
            throw new UnsupportedOperationException();
        }
        @Override public void close() { closed = true; closeCount++; }
    }

    private static final class FakeTexture implements GpuTexture {
        private final String label;
        private final int w;
        private final int h;
        private final GpuFormat fmt;
        private final int usage;
        private boolean closed;
        int closeCount;

        FakeTexture(String label, int w, int h) {
            this(label, w, h, GpuFormat.RGBA8_UNORM, USAGE_TEXTURE_BINDING | USAGE_COPY_DST);
        }
        FakeTexture(String label, int w, int h, GpuFormat fmt, int usage) {
            this.label = label; this.w = w; this.h = h; this.fmt = fmt; this.usage = usage;
        }
        @Override public int getWidth(int mip) { return w; }
        @Override public int getHeight(int mip) { return h; }
        @Override public int getDepthOrLayers() { return 1; }
        @Override public int getMipLevels() { return 1; }
        @Override public GpuFormat getFormat() { return fmt; }
        @Override public int usage() { return usage; }
        @Override public String getLabel() { return label; }
        @Override public boolean isClosed() { return closed; }
        @Override public void close() { closed = true; closeCount++; }
    }

    private static final class FakeTextureView implements GpuTextureView {
        private final GpuTexture tex;
        private boolean closed;
        int closeCount;

        FakeTextureView(GpuTexture tex) { this.tex = tex; }
        @Override public boolean isClosed() { return closed; }
        @Override public GpuTexture texture() { return tex; }
        @Override public int baseMipLevel() { return 0; }
        @Override public int mipLevels() { return 1; }
        @Override public int getWidth(int mip) { return tex.getWidth(mip); }
        @Override public int getHeight(int mip) { return tex.getHeight(mip); }
        @Override public void close() { closed = true; closeCount++; }
    }

    private static final class FakeSampler implements GpuSampler {
        private boolean closed;
        int closeCount;

        @Override public AddressMode getAddressModeU() { return AddressMode.CLAMP_TO_EDGE; }
        @Override public AddressMode getAddressModeV() { return AddressMode.CLAMP_TO_EDGE; }
        @Override public FilterMode getMinFilter() { return FilterMode.NEAREST; }
        @Override public FilterMode getMagFilter() { return FilterMode.NEAREST; }
        @Override public int getMaxAnisotropy() { return 1; }
        @Override public OptionalDouble getMaxLod() { return OptionalDouble.empty(); }
        @Override public boolean isClosed() { return closed; }
        @Override public void close() { closed = true; closeCount++; }
    }

    private static final class FakePipeline implements CompiledRenderPipeline {
        private boolean closed;
        int closeCount;

        @Override public boolean isClosed() { return closed; }
        @Override public void close() { closed = true; closeCount++; }
    }

    /** Replays one buffer write of {@code len} bytes into a 64-byte buffer and returns how many writes reached the encoder. */
    private static int replayWrite(long offset, int len) {
        ByteBuffer bb = ByteBuffer.allocate(48 + ((len + 7) & ~7)).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(RenderpearlMrhiReplayer.MRHI_MAGIC).putShort((short) RenderpearlMrhiReplayer.MRHI_VERSION).putShort((short) 0);
        bb.putInt(1).putInt(bb.capacity());
        bb.putShort((short) RenderpearlMrhiReplayer.CMD_WRITE_BUFFER).putShort((short) 0).putInt(24 + len);
        bb.putLong(7L).putLong(offset).putLong(len);
        FakeBuffer target = new FakeBuffer(64L);
        int[] writes = {0};
        ClassLoader cl = RenderpearlWorldBridgeTest.class.getClassLoader();
        CommandEncoder encoder = (CommandEncoder) Proxy.newProxyInstance(cl, new Class<?>[] {CommandEncoder.class},
            (p, m, a) -> { if (m.getName().equals("writeToBuffer")) writes[0]++; return null; });
        var resources = (RenderpearlMrhiReplayer.ResourceTable) Proxy.newProxyInstance(cl,
            new Class<?>[] {RenderpearlMrhiReplayer.ResourceTable.class},
            (p, m, a) -> m.getName().equals("buffer") ? target : null);
        try {
            RenderpearlMrhiReplayer.replay(MemorySegment.ofArray(bb.array()), encoder, resources);
        } catch (RenderpearlMrhiReplayer.MrhiException refused) {
            check(writes[0] == 0, "a refused write must not reach the encoder");
        }
        return writes[0];
    }

    private static void testBufferWritesStayInsideTheBuffer() {
        check(replayWrite(16L, 48) == 1, "a write that ends at the end of the buffer is replayed");
        check(replayWrite(16L, 49) == 0, "a write one byte past the end is refused");
        check(replayWrite(60L, 8) == 0, "a write starting near the end and running past the buffer is refused");
        check(replayWrite(Long.MAX_VALUE - 3L, 8) == 0, "an offset that overflows with the length is refused");
        check(RenderpearlWorldBridge.DYN_IBO_BYTES >= 66_000 * 4, "a draw with 66,000 indices fits");
    }

    private static byte[] arenaDesc(int slot, int offset, int len) {
        return ByteBuffer.allocate(RenderpearlWorldBridge.ARENA_DESC_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(slot).putInt(offset).putInt(len).putInt(0)
            .array();
    }

    private static void testXrayPipelineReservation() {
        check(RenderpearlWorldBridge.HANDLE_PIPE_VFX_XRAY == 0x4000_000BL, "HANDLE_PIPE_VFX_XRAY value");
        check(CompareOp.ALWAYS_PASS.ordinal() == 0, "CompareOp.ALWAYS_PASS ordinal matches Metal");

        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            FakePipeline fp = new FakePipeline();
            boolean rejected = false;
            try {
                bridge.registerPipeline(RenderpearlWorldBridge.HANDLE_PIPE_VFX_XRAY, fp);
            } catch (IllegalArgumentException expected) {
                rejected = true;
            }
            check(rejected, "registerPipeline rejects HANDLE_PIPE_VFX_XRAY");
            check(!bridge.destroyPipeline(RenderpearlWorldBridge.HANDLE_PIPE_VFX_XRAY),
                "destroyPipeline ignores HANDLE_PIPE_VFX_XRAY");
            check(bridge.pipeline(RenderpearlWorldBridge.HANDLE_PIPE_VFX_XRAY) == null,
                "pipeline returns null without active device");
            check(!fp.isClosed(), "rejected pipeline is not closed by bridge");
        }
    }

    @SuppressWarnings("restricted")
    private static void testResetUserResourcesAndArenaWatermarks() {
        FakeBuffer userBuf = new FakeBuffer(256L);
        FakeTexture userTex = new FakeTexture("mod_tex", 16, 16);
        FakeTextureView userView = new FakeTextureView(userTex);
        FakeTexture spriteTex = new FakeTexture("ui_sprite", 64, 64);
        FakeTextureView spriteView = new FakeTextureView(spriteTex);
        FakeTexture itemTex = new FakeTexture("ui_item", 64, 64);
        FakeTextureView itemView = new FakeTextureView(itemTex);
        FakeTexture fontTex = new FakeTexture("ui_font", 32, 32);
        FakeTextureView fontView = new FakeTextureView(fontTex);
        FakeTexture kitTex = new FakeTexture("ui_kit", 32, 32);
        FakeTextureView kitView = new FakeTextureView(kitTex);
        FakeSampler userSampler = new FakeSampler();
        FakePipeline userPipe = new FakePipeline();

        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            bridge.registerBuffer(0x1000_0001L, userBuf);
            bridge.registerTexture(0x3000_0001L, userTex, userView);
            bridge.registerTexture(RenderpearlWorldBridge.HANDLE_TEX_UI_SPRITE, spriteTex, spriteView);
            bridge.registerTexture(RenderpearlWorldBridge.HANDLE_TEX_UI_ITEM, itemTex, itemView);
            bridge.registerTexture(RenderpearlWorldBridge.HANDLE_TEX_UI_FONT, fontTex, fontView);
            bridge.registerTexture(RenderpearlWorldBridge.HANDLE_TEX_UI_KIT, kitTex, kitView);
            bridge.registerSampler(100L, userSampler);
            bridge.registerPipeline(200L, userPipe);
            bridge.setCameraOffset(new RenderpearlWorldBridge.CameraOffset(
                true, false, 5f, -2f, 1f, 1.1f, 0.2f, 0f, 0f));

            String cfg = bridge.ensureSharedArenaConfig();
            int colon = cfg.indexOf(':');
            long addr = Long.parseUnsignedLong(cfg.substring(0, colon));
            long totalLen = Long.parseLong(cfg.substring(colon + 1));
            MemorySegment arena = MemorySegment.ofAddress(addr).reinterpret(totalLen);

            MemorySegment s0 = bridge.resolveArenaSlice(arenaDesc(0, 0, 32), 0, 16, 16);
            MemorySegment s1 = bridge.resolveArenaSlice(arenaDesc(1, 0, 32), 0, 16, 16);
            MemorySegment s2 = bridge.resolveArenaSlice(arenaDesc(2, 0, 24), 0, 16, 16);
            MemorySegment s2b = bridge.resolveArenaSlice(arenaDesc(2, 32, 24), 0, 16, 16);
            check(s0 != null && s1 != null && s2 != null && s2b != null, "arena slices resolved");

            // Use RES_CREATE_BUFFER so enqueueResourceSegment queues into pendingResources.
            s2.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0, RenderpearlWorldBridge.RES_CREATE_BUFFER).putInt(4, 0x1000_0002);
            s2b.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0, RenderpearlWorldBridge.RES_CREATE_BUFFER).putInt(4, 0x1000_0003);

            bridge.enqueueStream(s0, false, false);
            bridge.enqueueStream(s1, false, true);
            bridge.enqueueResourceSegment(s2);
            bridge.enqueueResourceSegment(s2b);
            // Heap-backed record must not bump any arena watermark.
            byte[] heapRec = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(RenderpearlWorldBridge.RES_CREATE_BUFFER).putInt(0x1000_0004).array();
            bridge.enqueueResourceCommand(heapRec);

            bridge.resetUserResources();

            // Mod-owned resources plus sprite and item-icon atlases are closed and removed.
            check(userBuf.isClosed() && userBuf.closeCount == 1 && bridge.buffer(0x1000_0001L) == null,
                "user buffer closed and removed");
            check(userTex.isClosed() && userView.isClosed() && bridge.textureView(0x3000_0001L) == null,
                "user texture closed and removed");
            check(spriteTex.isClosed() && spriteView.isClosed()
                && bridge.textureView(RenderpearlWorldBridge.HANDLE_TEX_UI_SPRITE) == null,
                "ui sprite atlas closed and removed");
            check(itemTex.isClosed() && itemView.isClosed()
                && bridge.textureView(RenderpearlWorldBridge.HANDLE_TEX_UI_ITEM) == null,
                "ui item atlas closed and removed");
            check(userSampler.isClosed() && bridge.sampler(100L) == null,
                "user sampler closed and removed");
            check(userPipe.isClosed() && bridge.pipeline(200L) == null,
                "user pipeline closed and removed");

            // Shared ui48 font and kit atlases are preserved across pack swap.
            check(!fontTex.isClosed() && !fontView.isClosed()
                && bridge.textureView(RenderpearlWorldBridge.HANDLE_TEX_UI_FONT) == fontView,
                "ui font atlas preserved");
            check(!kitTex.isClosed() && !kitView.isClosed()
                && bridge.textureView(RenderpearlWorldBridge.HANDLE_TEX_UI_KIT) == kitView,
                "ui kit atlas preserved");

            // Camera offset and mod lights reset cleanly.
            check(bridge.cameraOffset().equals(RenderpearlWorldBridge.CameraOffset.NEUTRAL),
                "camera offset reset to NEUTRAL");
            check(bridge.copyModLights(0.0, 0.0, 0.0, new float[128]) == 0,
                "mod lights cleared");

            // Shared arena watermarks advanced for every discarded arena-backed record.
            check(arena.get(I64_LE, 0L) == 1L, "slab 0 drained count == 1");
            check(arena.get(I64_LE, 8L) == 1L, "slab 1 drained count == 1");
            check(arena.get(I64_LE, 16L) == 2L, "slab 2 drained count == 2");

            // Arena binding stays usable after reset, and a second reset is idempotent.
            MemorySegment after = bridge.resolveArenaSlice(arenaDesc(0, 64, 16), 0, 16, 16);
            check(after != null, "shared arena remains bound after reset");
            bridge.resetUserResources();
            check(arena.get(I64_LE, 0L) == 1L && arena.get(I64_LE, 8L) == 1L && arena.get(I64_LE, 16L) == 2L,
                "repeated reset does not double-count arena watermarks");
            check(userBuf.closeCount == 1 && userTex.closeCount == 1 && userView.closeCount == 1,
                "repeated reset does not double-close resources");

            // Re-uploading preserved ui48 font closes the old texture cleanly.
            FakeTexture fontTex2 = new FakeTexture("ui_font_2", 32, 32);
            FakeTextureView fontView2 = new FakeTextureView(fontTex2);
            bridge.registerTexture(RenderpearlWorldBridge.HANDLE_TEX_UI_FONT, fontTex2, fontView2);
            check(fontTex.isClosed() && fontView.isClosed(), "replaced ui font closed");
            check(!fontTex2.isClosed() && !fontView2.isClosed(), "new ui font stays open");
        }
        // Full close() releases preserved kit atlas too.
        check(kitTex.isClosed() && kitView.isClosed(), "close releases preserved ui kit atlas");
    }

    private static void testItemIconBakerReset() {
        try (RenderpearlItemIconBaker baker = new RenderpearlItemIconBaker()) {
            // Safe before atlas allocation and when empty.
            baker.reset();
            check(!baker.hasPending(), "empty baker stays empty after reset");

            baker.enqueue(0, 0x1111L);
            baker.enqueue(42, 0x2222L);
            check(baker.hasPending(), "baker has pending items after enqueue");

            baker.reset();
            check(!baker.hasPending(), "baker reset clears pending queue without allocated atlas");

            baker.enqueue(0, 0x3333L);
            check(baker.hasPending(), "baker accepts new requests after reset");
        }
    }

    private static String stripLineComments(String glsl) {
        StringBuilder sb = new StringBuilder(glsl.length());
        for (String line : glsl.split("\n", -1)) {
            int c = line.indexOf("//");
            sb.append(c >= 0 ? line.substring(0, c) : line).append('\n');
        }
        return sb.toString();
    }

    private static int countOccurrences(String text, String needle) {
        String code = stripLineComments(text);
        int count = 0;
        int idx = 0;
        while ((idx = code.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static void putLightTag(ByteBuffer buf, int index, float tag) {
        buf.putFloat((index + 1) * LightPass.LIGHT_BYTES - 4, tag);
    }

    private static int getLightTag(ByteBuffer buf, int index) {
        return (int) buf.getFloat((index + 1) * LightPass.LIGHT_BYTES - 4);
    }

    private static void testLightPassFlagsAndJoinSanitization() {
        int[] flags = {
            LightPass.FLAG_PIXEL,
            LightPass.FLAG_NO_SHADOW,
            LightPass.FLAG_EVEN_FADE,
            LightPass.FLAG_CALM,
            LightPass.FLAG_SOFT_EDGE,
            LightPass.FLAG_CONTACT,
            LightPass.FLAG_JOIN,
        };
        int seen = 0;
        for (int f : flags) {
            check(Integer.bitCount(f) == 1, "light flag is a single bit: " + f);
            check((f & 0xFF) == 0, "light flag avoids shape byte: " + f);
            check((f & LightPass.TAPER_MASK) == 0, "light flag avoids taper byte: " + f);
            check((seen & f) == 0, "light flags are disjoint: " + f);
            seen |= f;
        }
        check(LightPass.FLAG_EVEN_FADE == (1 << 10), "FLAG_EVEN_FADE bit 10");
        check(LightPass.FLAG_CALM == (1 << 11), "FLAG_CALM bit 11");
        check(LightPass.FLAG_SOFT_EDGE == (1 << 12), "FLAG_SOFT_EDGE bit 12");
        check(LightPass.FLAG_CONTACT == (1 << 13), "FLAG_CONTACT bit 13");
        check(LightPass.FLAG_JOIN == (1 << 14), "FLAG_JOIN bit 14");
        check(LightPass.FLAG_NATURAL
            == (LightPass.FLAG_EVEN_FADE | LightPass.FLAG_CALM | LightPass.FLAG_CONTACT),
            "FLAG_NATURAL matches EVEN_FADE | CALM | CONTACT");
        check(LightPass.TAPER_SHIFT == 16 && LightPass.TAPER_MASK == 0x00FF_0000, "taper bits 16..23");

        // Every 8-bit taper value combined with all flags and shape fits in float with zero loss.
        for (int q = 0; q <= 255; q++) {
            int packed = 3 | seen | (q << LightPass.TAPER_SHIFT);
            check(packed <= LightPass.PACKED_BITS_MASK, "packed tag fits in 24 bits");
            check((int) (float) packed == packed, "packed tag exact in float for taper=" + q);
        }

        ByteBuffer buf = ByteBuffer.allocate(9 * LightPass.LIGHT_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        int style = LightPass.FLAG_PIXEL | LightPass.FLAG_NATURAL | LightPass.FLAG_SOFT_EDGE;
        // 0: beam with JOIN at index 0 -> stripped (run 1)
        putLightTag(buf, 0, 1 | style | LightPass.FLAG_JOIN | (128 << LightPass.TAPER_SHIFT));
        // 1: beam with JOIN -> kept (run 1)
        putLightTag(buf, 1, 1 | style | LightPass.FLAG_JOIN | (255 << LightPass.TAPER_SHIFT));
        // 2: stroke without JOIN (e.g. second mod after runtime strips JOIN) -> run 2
        putLightTag(buf, 2, 2 | LightPass.FLAG_CALM);
        // 3: ring with JOIN -> kept (run 2)
        putLightTag(buf, 3, 3 | LightPass.FLAG_CALM | LightPass.FLAG_JOIN);
        // 4: lens with JOIN -> stripped, not a run
        putLightTag(buf, 4, LightPass.LENS | LightPass.FLAG_JOIN);
        // 5: orb with JOIN after lens -> stripped (run 3)
        putLightTag(buf, 5, 0 | LightPass.FLAG_JOIN | LightPass.FLAG_CONTACT);
        // 6: NaN tag -> zeroed to inert orb (does not consume a lens slot)
        buf.putFloat(6 * LightPass.LIGHT_BYTES + 12, 2.0f);
        buf.putFloat(6 * LightPass.LIGHT_BYTES + 28, 8.0f);
        buf.putFloat(6 * LightPass.LIGHT_BYTES + 76, 4.0f);
        buf.putFloat(6 * LightPass.LIGHT_BYTES + 80, 5.0f);
        putLightTag(buf, 6, Float.NaN);
        // 7: beam with JOIN after NaN tag -> stripped (run 4)
        putLightTag(buf, 7, 1 | LightPass.FLAG_JOIN);
        // 8: out-of-range tag (> 0x00FFFFFF) -> zeroed to inert orb
        buf.putFloat(8 * LightPass.LIGHT_BYTES + 80, 3.0f);
        putLightTag(buf, 8, (float) (1 << 24));

        int runs = LightPass.sanitizeJoinFlags(buf, 9);
        check(runs == 4, "sanitizeJoinFlags counts 4 joined runs (got " + runs + ")");
        check(getLightTag(buf, 0) == (1 | style | (128 << LightPass.TAPER_SHIFT)), "index 0 JOIN stripped, taper kept");
        check(getLightTag(buf, 1) == (1 | style | LightPass.FLAG_JOIN | (255 << LightPass.TAPER_SHIFT)), "index 1 JOIN + taper 255 kept");
        check(getLightTag(buf, 2) == (2 | LightPass.FLAG_CALM), "index 2 unchanged");
        check(getLightTag(buf, 3) == (3 | LightPass.FLAG_CALM | LightPass.FLAG_JOIN), "index 3 JOIN kept");
        check(getLightTag(buf, 4) == LightPass.LENS, "lens JOIN stripped");
        check(getLightTag(buf, 5) == LightPass.FLAG_CONTACT, "post-lens JOIN stripped");
        check(getLightTag(buf, 6) == 0
            && buf.getFloat(6 * LightPass.LIGHT_BYTES + 12) == 0.0f
            && buf.getFloat(6 * LightPass.LIGHT_BYTES + 28) == 0.0f
            && buf.getFloat(6 * LightPass.LIGHT_BYTES + 76) == 0.0f
            && buf.getFloat(6 * LightPass.LIGHT_BYTES + 80) == 0.0f,
            "NaN tag zeroed to inert non-lens record");
        check(getLightTag(buf, 7) == 1, "post-NaN JOIN stripped");
        check(getLightTag(buf, 8) == 0 && buf.getFloat(8 * LightPass.LIGHT_BYTES + 80) == 0.0f,
            "out-of-range tag zeroed to inert non-lens record");

        // Safe on empty / oversized count and keeps valid tags unchanged on re-run.
        byte[] snap = buf.array().clone();
        check(LightPass.sanitizeJoinFlags(buf, 0) == 0, "sanitizeJoinFlags handles count 0");
        LightPass.sanitizeJoinFlags(buf, 999);
        check(java.util.Arrays.equals(snap, buf.array()), "sanitizeJoinFlags is idempotent on buffer bytes");
    }

    private static float lightPower(ByteBuffer buf, int index) {
        return buf.getFloat(index * LightPass.LIGHT_BYTES + 76);
    }

    /** A plain light, a run of two that starts with a plain light, a plain light, a calm light, a lens. */
    private static ByteBuffer mixedLights() {
        ByteBuffer buf = ByteBuffer.allocate(6 * LightPass.LIGHT_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (int at = 0; at < buf.capacity(); at += 4) {
            buf.putFloat(at, 1.0f + at);
        }
        int[] tags = {1, 1, 1 | LightPass.FLAG_JOIN, 0, LightPass.FLAG_CALM, LightPass.LENS};
        for (int i = 0; i < tags.length; i++) {
            putLightTag(buf, i, tags[i] | LightPass.FLAG_PIXEL);
        }
        return buf;
    }

    /** Only the lights with options, and the start of a joined run, are left out: they lose their power, nothing else changes. */
    private static void checkOnlyExtendedLeftOut(Passes ext, String when) {
        ByteBuffer before = mixedLights();
        ByteBuffer buf = mixedLights();
        check(LightPass.drawableBatches(buf, 6, ext) == LightPass.BATCH_FAST, when + ": lights without options are drawn");
        for (int i : new int[] {1, 2, 4}) {
            check(lightPower(buf, i) == 0.0f, when + ": light " + i + " is left out");
            before.putFloat(i * LightPass.LIGHT_BYTES + 76, 0.0f);
        }
        check(java.util.Arrays.equals(before.array(), buf.array()), when + ": all other numbers stay the same");
    }

    /** #561: a light with options must not take the others away while its shader compiles, nor if it never does. */
    private static void testLightsWithoutOptionsDoNotWait() throws IOException {
        int both = LightPass.BATCH_FAST | LightPass.BATCH_EXT;
        CompiledRenderPipeline pipe = fakeLightPipeline(new boolean[] {false}, false);
        CompletableFuture<CompiledRenderPipeline.Pending> pending = new CompletableFuture<>();
        Passes ext = new Passes("light", "LightUbo");
        ext.addPending("draw_ext", pending);
        checkOnlyExtendedLeftOut(ext, "still compiling");
        checkOnlyExtendedLeftOut(ext, "still compiling, next frame");
        ByteBuffer only = ByteBuffer.allocate(LightPass.LIGHT_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        putLightTag(only, 0, LightPass.FLAG_CALM);
        check(LightPass.drawableBatches(only, 1, ext) == 0, "only a light with options: nothing to draw yet");
        pending.complete(() -> pipe);
        ByteBuffer buf = mixedLights();
        check(LightPass.drawableBatches(buf, 6, ext) == both, "compiled: all lights are drawn");
        check(java.util.Arrays.equals(mixedLights().array(), buf.array()), "compiled: no light is changed");
        ext.close();

        java.io.PrintStream err = System.err;
        java.io.ByteArrayOutputStream log = new java.io.ByteArrayOutputStream();
        int[] finished = {0};
        try {
            System.setErr(new java.io.PrintStream(log, true, StandardCharsets.UTF_8));
            CompletableFuture<CompiledRenderPipeline.Pending> noPipeline = CompletableFuture.completedFuture(() -> {
                finished[0]++;
                return null;
            });
            CompletableFuture<CompiledRenderPipeline.Pending> threw =
                CompletableFuture.failedFuture(new IllegalStateException("simulated compile failure"));
            for (var bad : List.of(noPipeline, threw)) {
                log.reset();
                Passes broken = new Passes("light", "LightUbo");
                broken.addPending("draw_ext", bad);
                putLightTag(only, 0, 0);
                check(LightPass.drawableBatches(only, 1, broken) == LightPass.BATCH_FAST, "no option in the frame");
                check(log.size() == 0, "a failure that nobody needs is not logged");
                for (int frame = 0; frame < 3; frame++) {
                    checkOnlyExtendedLeftOut(broken, "does not compile, frame " + frame);
                }
                check(countOccurrences(log.toString(StandardCharsets.UTF_8), "LIGHT_OPTIONS_OFF") == 1, "the failure is logged once");
            }
        } finally {
            System.setErr(err);
        }
        check(finished[0] == 1, "a failed pipeline is not finished again in each frame");
    }

    private static CompiledRenderPipeline fakeLightPipeline(boolean[] closed, boolean throwOnClose) {
        return new CompiledRenderPipeline() {
            @Override
            public boolean isClosed() {
                return closed[0];
            }

            @Override
            public void close() {
                closed[0] = true;
                if (throwOnClose) {
                    throw new IllegalStateException("simulated close failure");
                }
            }
        };
    }

    private static void testLightPassVariantSelectionAndLifecycle() throws IOException {
        check(LightPass.EXT_MASK == 0x00FF_7C00, "EXT_MASK equals 0x00FF7C00 (got 0x"
            + Integer.toHexString(LightPass.EXT_MASK) + ")");
        check(LightShaders.LIGHT_VERTEX.contains("0x00FF7C00"),
            "LIGHT_VERTEX filter mask matches LightPass.EXT_MASK");
        check("LIGHT_EXT".equals(LightShaders.EXT_DEFINE), "EXT_DEFINE is LIGHT_EXT");

        ByteBuffer one = ByteBuffer.allocate(LightPass.LIGHT_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        check(!LightPass.needsExtendedShader(one, 0), "empty frame uses fast path");
        check(LightPass.classifyDrawBatches(one, 0) == 0, "empty frame emits no draw batch");

        // Default lights (all non-lens shapes, PIXEL / NO_SHADOW, taper 0, unused bit 15) stay fast.
        int[] plainFlags = {
            0,
            LightPass.FLAG_PIXEL,
            LightPass.FLAG_NO_SHADOW,
            LightPass.FLAG_PIXEL | LightPass.FLAG_NO_SHADOW,
            1 << 15,
        };
        for (int shape = 0; shape < LightPass.LENS; shape++) {
            for (int fl : plainFlags) {
                int tag = shape | fl;
                check(!LightPass.usesExtendedOptions(tag), "plain tag is fast: 0x" + Integer.toHexString(tag));
                putLightTag(one, 0, tag);
                check(!LightPass.needsExtendedShader(one, 1),
                    "needsExtendedShader false for plain tag 0x" + Integer.toHexString(tag));
                check(LightPass.classifyDrawBatches(one, 1) == LightPass.BATCH_FAST,
                    "classifyDrawBatches is BATCH_FAST for plain tag 0x" + Integer.toHexString(tag));
            }
        }

        // Every #415 flag selects the extended variant on every non-lens shape.
        int[] extFlags = {
            LightPass.FLAG_EVEN_FADE,
            LightPass.FLAG_CALM,
            LightPass.FLAG_SOFT_EDGE,
            LightPass.FLAG_CONTACT,
            LightPass.FLAG_JOIN,
            LightPass.FLAG_NATURAL,
        };
        for (int shape = 0; shape < LightPass.LENS; shape++) {
            for (int fl : extFlags) {
                int tag = shape | LightPass.FLAG_PIXEL | fl;
                check(LightPass.usesExtendedOptions(tag), "ext flag detected: 0x" + Integer.toHexString(tag));
                putLightTag(one, 0, tag);
                check(LightPass.needsExtendedShader(one, 1),
                    "needsExtendedShader true for ext tag 0x" + Integer.toHexString(tag));
                check(LightPass.classifyDrawBatches(one, 1) == LightPass.BATCH_EXT,
                    "classifyDrawBatches is BATCH_EXT for ext tag 0x" + Integer.toHexString(tag));
            }
        }

        // Every non-default 8-bit taper value (1..255) selects the extended variant.
        for (int q = 1; q <= 255; q++) {
            int tag = 1 | LightPass.FLAG_PIXEL | (q << LightPass.TAPER_SHIFT);
            check(LightPass.usesExtendedOptions(tag), "taper detected: " + q);
            putLightTag(one, 0, tag);
            check(LightPass.needsExtendedShader(one, 1), "needsExtendedShader true for taper=" + q);
            check(LightPass.classifyDrawBatches(one, 1) == LightPass.BATCH_EXT,
                "classifyDrawBatches is BATCH_EXT for taper=" + q);
        }

        // Lenses and invalid tags are never drawn by DRAW and do not trigger either batch.
        for (float bad : new float[] {
            LightPass.LENS,
            LightPass.LENS | LightPass.FLAG_CALM | (128 << LightPass.TAPER_SHIFT),
            Float.NaN,
            Float.POSITIVE_INFINITY,
            -1.0f,
            (float) (1 << 24),
            (float) (5 | LightPass.FLAG_CALM),
        }) {
            putLightTag(one, 0, bad);
            check(!LightPass.needsExtendedShader(one, 1), "lens/invalid tag skips ext: " + bad);
            check(LightPass.classifyDrawBatches(one, 1) == 0, "lens/invalid tag emits no batch: " + bad);
        }

        // A plain light immediately before a LIGHT_JOIN light joins BATCH_EXT (rounded ends).
        ByteBuffer seq = ByteBuffer.allocate(4 * LightPass.LIGHT_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        putLightTag(seq, 0, 1 | LightPass.FLAG_PIXEL);
        putLightTag(seq, 1, 1 | LightPass.FLAG_PIXEL | LightPass.FLAG_JOIN);
        check(LightPass.classifyDrawBatches(seq, 2) == LightPass.BATCH_EXT,
            "plain head + joined tail stays entirely in BATCH_EXT");
        check(LightPass.needsExtendedShader(seq, 2), "joined pair needs extended shader");

        // Mixed frame: unrelated plain light stays in BATCH_FAST alongside a joined or calm light.
        putLightTag(seq, 0, 0 | LightPass.FLAG_PIXEL);
        putLightTag(seq, 1, 1 | LightPass.FLAG_PIXEL);
        putLightTag(seq, 2, 1 | LightPass.FLAG_PIXEL | LightPass.FLAG_JOIN);
        check(LightPass.classifyDrawBatches(seq, 3) == (LightPass.BATCH_FAST | LightPass.BATCH_EXT),
            "plain orb + joined beam pair splits across BATCH_FAST | BATCH_EXT");

        putLightTag(seq, 0, 0 | LightPass.FLAG_PIXEL);
        putLightTag(seq, 1, 1 | LightPass.FLAG_PIXEL | LightPass.FLAG_CALM);
        check(LightPass.classifyDrawBatches(seq, 2) == (LightPass.BATCH_FAST | LightPass.BATCH_EXT),
            "plain orb + calm beam splits across BATCH_FAST | BATCH_EXT");

        // A lens with FLAG_JOIN does not pull the preceding plain beam into BATCH_EXT.
        putLightTag(seq, 0, 1 | LightPass.FLAG_PIXEL);
        putLightTag(seq, 1, LightPass.LENS | LightPass.FLAG_JOIN);
        putLightTag(seq, 2, 1 | LightPass.FLAG_PIXEL | LightPass.FLAG_JOIN);
        check(LightPass.classifyDrawBatches(seq, 2) == LightPass.BATCH_FAST,
            "lens with JOIN does not promote preceding plain beam");
        LightPass.sanitizeJoinFlags(seq, 3);
        check(LightPass.classifyDrawBatches(seq, 3) == LightPass.BATCH_FAST,
            "sanitized post-lens JOIN stays on BATCH_FAST");
        check(!LightPass.needsExtendedShader(seq, 3), "sanitized post-lens JOIN needs no ext shader");

        // Oversized count is clamped to buffer capacity without throwing.
        putLightTag(seq, 3, 0 | LightPass.FLAG_PIXEL);
        check(LightPass.classifyDrawBatches(seq, 999) == LightPass.BATCH_FAST,
            "classifyDrawBatches clamps oversized count");

        // Pipeline lifecycle: ext compile never blocks base.ready(), and closePipelines closes both.
        boolean[] fastClosed = {false};
        boolean[] extClosed = {false};
        CompiledRenderPipeline fastPipe = fakeLightPipeline(fastClosed, false);
        CompiledRenderPipeline extPipe = fakeLightPipeline(extClosed, false);
        Passes base = new Passes("light", "LightUbo");
        Passes ext = new Passes("light", "LightUbo");
        base.addPending("draw", CompletableFuture.completedFuture(() -> fastPipe));
        CompletableFuture<CompiledRenderPipeline.Pending> extFuture = new CompletableFuture<>();
        ext.addPending("draw_ext", extFuture);
        check(base.ready(), "base passes ready while draw_ext is still compiling");
        check(!ext.ready(), "ext passes not ready before draw_ext finishes");
        extFuture.complete(() -> extPipe);
        check(ext.ready(), "ext passes ready once draw_ext completes");
        LightPass.closePipelines(base, ext);
        check(fastClosed[0] && fastPipe.isClosed(), "fast draw pipeline closed");
        check(extClosed[0] && extPipe.isClosed(), "extended draw_ext pipeline closed");
        check(base.size() == 0 && ext.size() == 0, "both Passes groups cleared on close");
        check(base.ready() && ext.ready(), "both Passes groups reset cleanly after close");

        // Pending (never-polled) and throwing extended pipelines still close cleanly and close base.
        boolean[] fastClosed2 = {false};
        boolean[] extClosed2 = {false};
        CompiledRenderPipeline fastPipe2 = fakeLightPipeline(fastClosed2, false);
        CompiledRenderPipeline extPipe2 = fakeLightPipeline(extClosed2, true);
        base.addPending("draw", CompletableFuture.completedFuture(() -> fastPipe2));
        ext.addPending("draw_ext", CompletableFuture.completedFuture(() -> extPipe2));
        check(base.ready(), "reused base passes becomes ready");
        LightPass.closePipelines(base, ext);
        check(extClosed2[0], "unpolled pending draw_ext pipeline finalized and closed");
        check(fastClosed2[0], "fast draw pipeline still closed when draw_ext close throws");
        check(base.size() == 0 && ext.size() == 0, "both Passes groups cleared after error close");

        testLightsWithoutOptionsDoNotWait();

        // Verify LightPass wires closePipelines in both constructor teardown and close().
        String lpSrc = Files.readString(
            Path.of("host/src/mc264/java/com/marrow/mc264/LightPass.java"), StandardCharsets.UTF_8);
        check(countOccurrences(lpSrc, "closePipelines(passes, extPasses);") == 2,
            "LightPass calls closePipelines(passes, extPasses) in constructor catch and close()");
        check(lpSrc.contains("drawableBatches(lightData, count, extPasses)"),
            "LightPass draws what drawableBatches says");
        check(lpSrc.contains("extPasses.compile(\"draw_ext\""),
            "LightPass compiles draw_ext in extPasses");
    }

    private static Path findShaderTool(String name) {
        boolean win = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
        String exe = win ? name + ".exe" : name;
        String sdk = System.getenv("VULKAN_SDK");
        if (sdk != null && !sdk.isBlank()) {
            Path p = Path.of(sdk, win ? "Bin" : "bin", exe);
            if (Files.isExecutable(p)) {
                return p;
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
                if (dir.isBlank()) continue;
                Path p = Path.of(dir, exe);
                if (Files.isExecutable(p)) {
                    return p;
                }
            }
        }
        return null;
    }

    private static void runTool(List<String> cmd, String label) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        String out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rc = proc.waitFor();
        check(rc == 0, label + " exited " + rc + (out.isBlank() ? "" : ": " + out.trim()));
    }

    private static void testLightShadersInvariantsAndCompile() throws IOException, InterruptedException {
        // Zero new descriptor bindings, textures, implicit-LOD samples, or depth reads in DRAW.
        check(countOccurrences(LightShaders.UBO, "uniform ") == 1, "UBO has 1 uniform block");
        check(countOccurrences(LightShaders.SCENE, "uniform ") == 1, "SCENE has only uDepth");
        check(countOccurrences(LightShaders.LAMP, "uniform ") == 0, "LAMP adds no uniforms");
        check(countOccurrences(LightShaders.GLARE, "uniform ") == 0, "GLARE adds no uniforms");
        check(countOccurrences(LightShaders.DRAW, "uniform ") == 0, "DRAW adds no uniforms");
        check(countOccurrences(LightShaders.DRAW, "depthAt(") == 1, "DRAW keeps single depthAt call");
        check(countOccurrences(LightShaders.DRAW, "placeAt(") == 1, "DRAW keeps single placeAt call");
        check(countOccurrences(LightShaders.DRAW, "faceAt(") == 1, "DRAW keeps single faceAt call");
        check(countOccurrences(LightShaders.DRAW, "texelFetch(") == 0, "DRAW adds no direct texelFetch");
        check(countOccurrences(LightShaders.DRAW, "texture(") == 0, "DRAW adds no implicit-LOD texture()");
        check(countOccurrences(LightShaders.LAMP, "depthAt(") == 0, "LAMP adds no depthAt");

        // Flag bit decoding matches SDK constants, and default-off paths remain guarded.
        check(LightShaders.LAMP.contains("bits & 1024"), "LAMP decodes LIGHT_EVEN_FADE");
        check(LightShaders.LAMP.contains("bits & 2048"), "LAMP decodes LIGHT_CALM");
        check(LightShaders.LAMP.contains("bits & 4096"), "LAMP decodes LIGHT_SOFT_EDGE");
        check(LightShaders.LAMP.contains("bits & 8192"), "LAMP decodes LIGHT_CONTACT");
        check(LightShaders.LAMP.contains("bits & 16384"), "LAMP decodes LIGHT_JOIN");
        check(LightShaders.LAMP.contains("(bits >> 16) & 255"), "LAMP decodes taper bits 16..23");
        check(LightShaders.DRAW.contains("l.evenFade"), "DRAW checks l.evenFade");
        check(LightShaders.DRAW.contains("l.calm"), "DRAW checks l.calm");
        check(LightShaders.DRAW.contains("l.softEdge"), "DRAW checks l.softEdge");
        check(LightShaders.DRAW.contains("l.contact"), "DRAW checks l.contact");
        check(LightShaders.DRAW.contains("l.join"), "DRAW checks l.join");
        check(LightShaders.DRAW.contains("l.taper"), "DRAW checks l.taper");
        // Default 3-band falloff, pixel dissolve, and #333 orb guard stay intact when flags are off.
        check(LightShaders.DRAW.contains("x < 0.45 ? 1.0 : (x < 0.8 ? 0.5 : 0.22)"), "default bands preserved");
        check(LightShaders.DRAW.contains("dot(q, q) > 2.0 * edge * edge"), "#333 orb guard preserved");

        Path glslc = findShaderTool("glslc");
        Path spirvVal = findShaderTool("spirv-val");
        Path spirvCross = findShaderTool("spirv-cross");
        boolean require = "1".equals(System.getenv("MARROW_REQUIRE_GLSLC"));
        if (glslc == null || spirvVal == null || spirvCross == null) {
            if (require) {
                throw new AssertionError("FAIL: MARROW_REQUIRE_GLSLC=1 but glslc/spirv-val/spirv-cross missing");
            }
            System.out.println("[RenderpearlWorldBridgeTest] NOTE: glslc/spirv-val/spirv-cross not found; skipped SPIR-V/MSL compile");
            return;
        }

        String lamp = LightShaders.UBO + LightShaders.SCENE + LightShaders.LAMP;
        String scene = LightShaders.UBO + LightShaders.SCENE;
        String lightVertex = LightShaders.GLARE + LightShaders.LIGHT_VERTEX;
        String screenVertex = LightShaders.UBO + LightShaders.SCREEN_VERTEX;
        String drawVertex = LightShaders.UBO + "const bool ONLY_LIT = false;\n" + lightVertex;
        String drawFragment = lamp + LightShaders.GLARE + LightShaders.DRAW;
        String extDef = LightShaders.EXT_DEFINE + "=1";
        String[][] variants = {
            {"trace_v", "vert", LightShaders.UBO + "const bool ONLY_LIT = true;\n" + lightVertex, ""},
            {"draw_v", "vert", drawVertex, ""},
            {"draw_ext_v", "vert", drawVertex, extDef},
            {"screen_v", "vert", screenVertex, ""},
            {"trace_f", "frag", lamp + LightShaders.TRACE, ""},
            {"draw_f", "frag", drawFragment, ""},
            {"draw_ext_f", "frag", drawFragment, extDef},
            {"history_f", "frag", scene + LightShaders.HISTORY, ""},
            {"smooth1_f", "frag", scene + LightShaders.SMOOTH, "STEP=1"},
            {"smooth2_f", "frag", scene + LightShaders.SMOOTH, "STEP=2"},
            {"blend_f", "frag", scene + LightShaders.BLEND, ""},
        };

        Path tmp = Files.createTempDirectory("marrow-light-shaders-");
        try {
            String[][] modes = {
                {"vk10", "vulkan1.0", "-O", ""},
                {"vk10_z01", "vulkan1.0", "-O", "RENDERPEARL_DEPTH_IS_ZERO_TO_ONE=1"},
                {"vk12_dbg", "vulkan1.2", "-O0", "RENDERPEARL_DEPTH_IS_ZERO_TO_ONE=1"},
            };
            for (String[] v : variants) {
                String name = v[0];
                String stage = v[1];
                String src = v[2];
                String def = v[3];
                Path srcFile = tmp.resolve(name + "." + stage);
                Files.writeString(srcFile, src, StandardCharsets.UTF_8);
                for (String[] m : modes) {
                    Path spv = tmp.resolve(name + "." + m[0] + ".spv");
                    List<String> cmd = new ArrayList<>();
                    cmd.add(glslc.toString());
                    cmd.add("--target-env=" + m[1]);
                    cmd.add("-fauto-bind-uniforms");
                    cmd.add("-fauto-map-locations");
                    cmd.add(m[2]);
                    if ("-O0".equals(m[2])) cmd.add("-g");
                    cmd.add("-Werror");
                    if (!def.isEmpty()) cmd.add("-D" + def);
                    if (!m[3].isEmpty()) cmd.add("-D" + m[3]);
                    cmd.add(srcFile.toString());
                    cmd.add("-o");
                    cmd.add(spv.toString());
                    runTool(cmd, "glslc " + name + " " + m[0]);

                    runTool(List.of(spirvVal.toString(), "--target-env", m[1], spv.toString()),
                        "spirv-val " + name + " " + m[0]);

                    if ("vk10_z01".equals(m[0])) {
                        Path msl = tmp.resolve(name + ".metal");
                        List<String> mslCmd = new ArrayList<>();
                        mslCmd.add(spirvCross.toString());
                        mslCmd.add("--msl");
                        mslCmd.add("--msl-version");
                        mslCmd.add("30000");
                        mslCmd.add("--msl-decoration-binding");
                        mslCmd.add("--msl-texture-buffer-native");
                        if ("vert".equals(stage)) mslCmd.add("--flip-vert-y");
                        mslCmd.add(spv.toString());
                        mslCmd.add("--output");
                        mslCmd.add(msl.toString());
                        runTool(mslCmd, "spirv-cross MSL 3.0 " + name);
                        check(Files.size(msl) > 0L, "MSL output non-empty for " + name);
                    }
                }
            }
            // Fast draw variant stays close to pre-#415 (~34 KB) and strictly smaller than LIGHT_EXT.
            for (String mode : new String[] {"vk10", "vk10_z01"}) {
                long fastBytes = Files.size(tmp.resolve("draw_f." + mode + ".spv"));
                long extBytes = Files.size(tmp.resolve("draw_ext_f." + mode + ".spv"));
                check(fastBytes < extBytes,
                    "draw_f (" + fastBytes + " B) < draw_ext_f (" + extBytes + " B) in " + mode);
                check(fastBytes <= 40_000L,
                    "draw_f stays near pre-#415 size in " + mode + " (got " + fastBytes + " B)");
                check(fastBytes * 10L < extBytes * 7L,
                    "draw_f is at least 30% smaller than draw_ext_f in " + mode
                        + " (" + fastBytes + " vs " + extBytes + " B)");
            }
            long fastDbg = Files.size(tmp.resolve("draw_f.vk12_dbg.spv"));
            long extDbg = Files.size(tmp.resolve("draw_ext_f.vk12_dbg.spv"));
            check(fastDbg < extDbg,
                "draw_f (" + fastDbg + " B) < draw_ext_f (" + extDbg + " B) in vk12_dbg");
            String fastMsl = Files.readString(tmp.resolve("draw_f.metal"), StandardCharsets.UTF_8);
            String extMsl = Files.readString(tmp.resolve("draw_ext_f.metal"), StandardCharsets.UTF_8);
            check(!fastMsl.contains("dfdx") && !fastMsl.contains("dfdy"),
                "fast draw_f compiles out dFdx/dFdy screen-space derivatives");
            check(extMsl.contains("dfdx") && extMsl.contains("dfdy"),
                "extended draw_ext_f retains dFdx/dFdy for planar LIGHT_CONTACT");
        } finally {
            try (var stream = Files.list(tmp)) {
                for (Path p : stream.toList()) {
                    Files.deleteIfExists(p);
                }
            }
            Files.deleteIfExists(tmp);
        }
    }

    private static void checkSpirvHeader(byte[] spv, String label) {
        check(spv != null && spv.length >= 20 && (spv.length & 3) == 0,
            label + " has valid 4-byte-aligned SPIR-V length");
        int magic = ByteBuffer.wrap(spv, 0, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        check(magic == 0x0723_0203, label + " has SPIR-V magic 0x07230203");
    }

    private static void testBloodstreamWaterAndGlassClassificationAndSpirv()
        throws IOException, InterruptedException {
        // #418: water_still, water_flow, and water_overlay must classify distinctly so only
        // vertical water_flow faces get scrolling waterfall normals and white foam streaks.
        int still = BloodstreamMaterialAtlas.classifySprite("block/water_still");
        int flow = BloodstreamMaterialAtlas.classifySprite("block/water_flow");
        int overlay = BloodstreamMaterialAtlas.classifySprite("block/water_overlay");
        int glass = BloodstreamMaterialAtlas.classifySprite("block/glass");
        int glassPane = BloodstreamMaterialAtlas.classifySprite("block/glass_pane_top");
        int tinted = BloodstreamMaterialAtlas.classifySprite("block/tinted_glass");
        int stained = BloodstreamMaterialAtlas.classifySprite("block/white_stained_glass");
        int stainedPane = BloodstreamMaterialAtlas.classifySprite("block/blue_stained_glass_pane_top");
        int ice = BloodstreamMaterialAtlas.classifySprite("block/ice");
        int frostedIce = BloodstreamMaterialAtlas.classifySprite("block/frosted_ice_0");
        int slime = BloodstreamMaterialAtlas.classifySprite("block/slime_block");
        int honey = BloodstreamMaterialAtlas.classifySprite("block/honey_block_side");
        int portal = BloodstreamMaterialAtlas.classifySprite("block/nether_portal");
        int lava = BloodstreamMaterialAtlas.classifySprite("block/lava_still");

        check((still & 0xFF) == BloodstreamMaterialAtlas.MAT_WATER, "water_still -> MAT_WATER");
        check((flow & 0xFF) == BloodstreamMaterialAtlas.MAT_WATER_FLOW, "water_flow -> MAT_WATER_FLOW");
        check((overlay & 0xFF) == BloodstreamMaterialAtlas.MAT_WATER_OVERLAY, "water_overlay -> MAT_WATER_OVERLAY");
        check(BloodstreamMaterialAtlas.classifySprite("water_still") == still, "bare water_still matches");
        check(BloodstreamMaterialAtlas.classifySprite("water_flow") == flow, "bare water_flow matches");
        check(BloodstreamMaterialAtlas.classifySprite("water_overlay") == overlay, "bare water_overlay matches");

        // All three water variants preserve identical roughness/metallic/emissive bytes.
        int waterProps = still & ~0xFF;
        check((flow & ~0xFF) == waterProps, "water_flow keeps water PBR channels");
        check((overlay & ~0xFF) == waterProps, "water_overlay keeps water PBR channels");
        check(((still >>> 8) & 0xFF) == Math.round(0.04f * 255.0f), "water roughness is 0.04");
        check(((still >>> 16) & 0xFFFF) == 0, "water metallic and emissive are 0");

        int[] distinctIds = {
            still & 0xFF, flow & 0xFF, overlay & 0xFF,
            glass & 0xFF, stained & 0xFF, ice & 0xFF, slime & 0xFF, portal & 0xFF,
        };
        for (int i = 0; i < distinctIds.length; i++) {
            for (int j = i + 1; j < distinctIds.length; j++) {
                check(distinctIds[i] != distinctIds[j],
                    "translucent material IDs must be distinct: " + distinctIds[i] + " vs " + distinctIds[j]);
            }
        }
        check((glass & 0xFF) == BloodstreamMaterialAtlas.MAT_GLASS_CLEAR, "glass -> MAT_GLASS_CLEAR");
        check((glassPane & 0xFF) == BloodstreamMaterialAtlas.MAT_GLASS_CLEAR, "glass_pane_top -> MAT_GLASS_CLEAR");
        check((tinted & 0xFF) == BloodstreamMaterialAtlas.MAT_GLASS_CLEAR, "tinted_glass -> MAT_GLASS_CLEAR");
        check((stained & 0xFF) == BloodstreamMaterialAtlas.MAT_GLASS_STAINED, "stained_glass -> MAT_GLASS_STAINED");
        check((stainedPane & 0xFF) == BloodstreamMaterialAtlas.MAT_GLASS_STAINED, "stained_glass_pane_top -> MAT_GLASS_STAINED");
        check((ice & 0xFF) == BloodstreamMaterialAtlas.MAT_ICE, "ice -> MAT_ICE");
        check((frostedIce & 0xFF) == BloodstreamMaterialAtlas.MAT_ICE, "frosted_ice_0 -> MAT_ICE");
        check((slime & 0xFF) == BloodstreamMaterialAtlas.MAT_SLIME_HONEY, "slime_block -> MAT_SLIME_HONEY");
        check((honey & 0xFF) == BloodstreamMaterialAtlas.MAT_SLIME_HONEY, "honey_block_side -> MAT_SLIME_HONEY");
        check((portal & 0xFF) == BloodstreamMaterialAtlas.MAT_PORTAL, "nether_portal -> MAT_PORTAL");
        int lavaId = lava & 0xFF;
        check(lavaId != BloodstreamMaterialAtlas.MAT_WATER
            && lavaId != BloodstreamMaterialAtlas.MAT_WATER_FLOW
            && lavaId != BloodstreamMaterialAtlas.MAT_WATER_OVERLAY, "lava_still is not water");
        check((BloodstreamMaterialAtlas.classifySprite(null) & 0xFF) == 0, "null sprite -> MAT_DEFAULT");
        check((BloodstreamMaterialAtlas.classifySprite("") & 0xFF) == 0, "empty sprite -> MAT_DEFAULT");

        // Embedded Bloodstream SPIR-V headers decode cleanly.
        byte[] waterVertSpv = BloodstreamSpirv.waterVert();
        byte[] waterFragSpv = BloodstreamSpirv.waterFrag();
        byte[] waterDepthFragSpv = BloodstreamSpirv.waterDepthFrag();
        byte[] shadowColorSpv = BloodstreamSpirv.shadowColorFrag();
        checkSpirvHeader(waterVertSpv, "BloodstreamSpirv.waterVert");
        checkSpirvHeader(waterFragSpv, "BloodstreamSpirv.waterFrag");
        checkSpirvHeader(waterDepthFragSpv, "BloodstreamSpirv.waterDepthFrag");
        check(waterDepthFragSpv.length < 4096 && waterDepthFragSpv.length < waterFragSpv.length / 10,
            "BloodstreamSpirv.waterDepthFrag stays minimal (got " + waterDepthFragSpv.length + " B)");
        checkSpirvHeader(shadowColorSpv, "BloodstreamSpirv.shadowColorFrag");
        checkSpirvHeader(BloodstreamSpirv.terrainGbufVert(), "BloodstreamSpirv.terrainGbufVert");
        checkSpirvHeader(BloodstreamSpirv.shadowTerrainVert(), "BloodstreamSpirv.shadowTerrainVert");
        checkSpirvHeader(BloodstreamSpirv.lodGbufVert(), "BloodstreamSpirv.lodGbufVert");
        checkSpirvHeader(BloodstreamSpirv.lodGbufFrag(), "BloodstreamSpirv.lodGbufFrag");

        // Verify GLSL source invariants stay synced with BloodstreamMaterialAtlas and split pass modes.
        Path bsDir = Path.of("host", "src", "mc264", "shaders", "bs");
        boolean hasSources = Files.isDirectory(bsDir);
        if (hasSources) {
            String common = Files.readString(bsDir.resolve("bs_common.glsl"), StandardCharsets.UTF_8);
            String terrain = Files.readString(bsDir.resolve("bs_terrain.glsl"), StandardCharsets.UTF_8);
            String shadowCol = Files.readString(bsDir.resolve("shadow_color.frag"), StandardCharsets.UTF_8);
            String waterVert = Files.readString(bsDir.resolve("water.vert"), StandardCharsets.UTF_8);
            String waterFrag = Files.readString(bsDir.resolve("water.frag"), StandardCharsets.UTF_8);

            check(common.contains("MAT_WATER           = " + BloodstreamMaterialAtlas.MAT_WATER + "u;"),
                "bs_common MAT_WATER matches Java");
            check(common.contains("MAT_WATER_FLOW      = " + BloodstreamMaterialAtlas.MAT_WATER_FLOW + "u;"),
                "bs_common MAT_WATER_FLOW matches Java");
            check(common.contains("MAT_WATER_OVERLAY   = " + BloodstreamMaterialAtlas.MAT_WATER_OVERLAY + "u;"),
                "bs_common MAT_WATER_OVERLAY matches Java");
            check(common.contains("bool isWaterMat(uint m)"), "bs_common defines isWaterMat");
            java.util.regex.Pattern rawWaterMat = java.util.regex.Pattern.compile("\\bv?[Mm]atId\\s*[!=]=\\s*MAT_WATER\\b");
            check(terrain.contains("isWaterMat(matId)") && !rawWaterMat.matcher(terrain).find(),
                "bs_terrain handles all water variants via isWaterMat");
            check(shadowCol.contains("isWaterMat(vMatId)") && !rawWaterMat.matcher(shadowCol).find(),
                "shadow_color discards all water variants via isWaterMat");
            check(waterVert.contains("layout(push_constant) uniform WaterPc")
                && waterVert.contains("BS_TRANS_PASS_WATER_DEPTH")
                && waterVert.contains("BS_TRANS_PASS_BEHIND_WATER")
                && waterVert.contains("BS_TRANS_PASS_FRONT_OTHER"),
                "water.vert filters quads by WaterPc.passMode");
            check(waterFrag.contains("isWaterMat(vMatId)") && !rawWaterMat.matcher(waterFrag).find(),
                "water.frag handles all water variants via isWaterMat");
            check(waterFrag.contains("if (!isHoriz && isWaterFlow)") && !waterFrag.contains("if (!isHoriz) {"),
                "water.frag gates waterfall foam streaks on isWaterFlow");
            check(waterFrag.contains("} else if (isWaterFlow) {"),
                "water.frag gates scrolling vertical normal on isWaterFlow");
            int sampleIdx = waterFrag.indexOf("bsSampleAtlasCrisp(u4, vUv, atlasPx)");
            int behindIdx = waterFrag.indexOf("vPassMode == BS_TRANS_PASS_BEHIND_WATER");
            check(sampleIdx > 0 && behindIdx > sampleIdx,
                "water.frag samples atlas in uniform control flow before BEHIND_WATER discard");

            // #418 regression: bs:water_depth must use minimal water_depth.frag (never full water.frag
            // with color writes off, which crashes NVIDIA nvgpucomp64.dll on the bsLights loop).
            String waterDepthFrag = Files.readString(bsDir.resolve("water_depth.frag"), StandardCharsets.UTF_8);
            String waterDepthCode = waterDepthFrag.replaceAll("(?m)//.*$", "");
            check(!waterDepthCode.contains("bsLights")
                && !waterDepthCode.contains("BsLights")
                && !waterDepthCode.contains("BS_LIGHTS_BINDING")
                && !waterDepthCode.contains("BsFrame")
                && !waterDepthCode.contains("#include")
                && !waterDepthCode.contains("out vec4")
                && !waterDepthCode.contains("early_fragment_tests"),
                "water_depth.frag has no BsLights, BsFrame, includes, color output, or early_fragment_tests");
            check(countOccurrences(waterDepthCode, "uniform ") == 1
                && waterDepthCode.contains("binding = 13")
                && waterDepthCode.contains("gl_FragCoord.z <= wmDepth")
                && waterDepthCode.contains("discard;"),
                "water_depth.frag binds only u13 waterMask and mirrors water.frag reversed-Z discard");
            check(!waterFrag.contains("vPassMode == BS_TRANS_PASS_WATER_DEPTH"),
                "water.frag no longer carries dead BS_TRANS_PASS_WATER_DEPTH branch");

            Path pipeFile = Path.of("host", "src", "mc264", "java", "com", "marrow", "mc264",
                "bloodstream", "BloodstreamPipelines.java");
            if (Files.isRegularFile(pipeFile)) {
                String pipeSrc = Files.readString(pipeFile, StandardCharsets.UTF_8);
                int wdStart = pipeSrc.indexOf("waterDepthOnly = compile(");
                int wdEnd = wdStart >= 0 ? pipeSrc.indexOf(");", wdStart) : -1;
                check(wdStart >= 0 && wdEnd > wdStart, "BloodstreamPipelines defines waterDepthOnly");
                String wdCall = pipeSrc.substring(wdStart, wdEnd);
                check(wdCall.contains("BloodstreamSpirv.waterDepthFrag()")
                    && !wdCall.contains("waterFragSpv")
                    && !wdCall.contains("waterFrag()")
                    && !wdCall.contains("waterUnis")
                    && !wdCall.contains("\"u1\"")
                    && wdCall.contains("CT_EMPTY")
                    && wdCall.contains("targets.waterDepthSubpass"),
                    "bs:water_depth compiles waterDepthFrag with CT_EMPTY and no u1/BsLights");
                // No other pipeline may pair water.frag or deferred.frag with color writes disabled.
                check(countOccurrences(pipeSrc, "waterFragSpv") == 2,
                    "waterFragSpv is only assigned once and passed to bs:water");
                check(countOccurrences(pipeSrc, "deferredFrag()") == 1,
                    "deferredFrag() is only passed to bs:deferred");
            }
        }

        Path glslc = findShaderTool("glslc");
        Path spirvVal = findShaderTool("spirv-val");
        Path spirvCross = findShaderTool("spirv-cross");
        if (glslc == null || spirvVal == null || spirvCross == null) {
            if ("1".equals(System.getenv("MARROW_REQUIRE_GLSLC"))) {
                throw new AssertionError("FAIL: MARROW_REQUIRE_GLSLC=1 but glslc/spirv-val/spirv-cross missing");
            }
            return;
        }

        Path tmp = Files.createTempDirectory("marrow-bs-water-");
        try {
            Object[][] embedded = {
                {"waterVert", "vert", waterVertSpv},
                {"waterFrag", "frag", waterFragSpv},
                {"waterDepthFrag", "frag", waterDepthFragSpv},
                {"shadowColorFrag", "frag", shadowColorSpv},
            };
            for (Object[] entry : embedded) {
                String name = (String) entry[0];
                String stage = (String) entry[1];
                byte[] bytes = (byte[]) entry[2];
                Path spv = tmp.resolve(name + ".embedded.spv");
                Files.write(spv, bytes);
                runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.0", spv.toString()),
                    "spirv-val embedded " + name);

                Path msl = tmp.resolve(name + ".embedded.metal");
                List<String> mslCmd = new ArrayList<>(List.of(
                    spirvCross.toString(), "--msl", "--msl-version", "30000",
                    "--msl-decoration-binding", "--msl-texture-buffer-native"));
                if ("vert".equals(stage)) mslCmd.add("--flip-vert-y");
                mslCmd.add(spv.toString());
                mslCmd.add("--output");
                mslCmd.add(msl.toString());
                runTool(mslCmd, "spirv-cross MSL 3.0 embedded " + name);
                check(Files.size(msl) > 0L, "embedded MSL non-empty for " + name);

                if ("waterVert".equals(name) || "waterFrag".equals(name) || "waterDepthFrag".equals(name)) {
                    Path refl = tmp.resolve(name + ".reflect.json");
                    runTool(List.of(spirvCross.toString(), spv.toString(), "--reflect", "--output", refl.toString()),
                        "spirv-cross reflect embedded " + name);
                    String json = Files.readString(refl, StandardCharsets.UTF_8);
                    if ("waterDepthFrag".equals(name)) {
                        check(!json.contains("\"ubos\""),
                            "embedded waterDepthFrag has zero UBO bindings (no BsFrame/BsLights)");
                        check(!json.contains("\"outputs\""),
                            "embedded waterDepthFrag has zero color outputs");
                        check(!json.contains("\"push_constants\""),
                            "embedded waterDepthFrag has no push constants");
                        check(countOccurrences(json, "\"binding\"") == 1
                            && (json.contains("\"binding\" : 13") || json.contains("\"binding\": 13")
                                || json.contains("\"binding\":13")),
                            "embedded waterDepthFrag binds only u13 (waterMask)");
                    } else {
                        check(json.contains("\"location\" : 6") || json.contains("\"location\": 6")
                            || json.contains("\"location\":6"),
                            "embedded " + name + " exposes vPassMode at location 6");
                        if ("waterVert".equals(name)) {
                            check(json.contains("\"push_constants\""),
                                "embedded waterVert exposes WaterPc push constant");
                        }
                    }
                }
            }

            if (hasSources) {
                for (String file : List.of("water.vert", "water.frag", "water_depth.frag", "shadow_color.frag")) {
                    Path spv = tmp.resolve(file + ".spv");
                    runTool(List.of(
                        glslc.toString(), "--target-env=vulkan1.0", "-O", "-Werror",
                        "-I", bsDir.toString(), bsDir.resolve(file).toString(), "-o", spv.toString()),
                        "glslc " + file);
                    runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.0", spv.toString()),
                        "spirv-val " + file);
                }
            }
        } finally {
            try (var stream = Files.list(tmp)) {
                for (Path p : stream.toList()) {
                    Files.deleteIfExists(p);
                }
            }
            Files.deleteIfExists(tmp);
        }
    }

    private static final class RecordingBuffer implements GpuBuffer {
        final String label;
        final int usage;
        final byte[] bytes;
        boolean closed;
        int closeCount;
        int writeCount;
        long lastWriteOff = -1L;
        int lastWriteLen = -1;

        RecordingBuffer(String label, int usage, int size) {
            this.label = label;
            this.usage = usage;
            this.bytes = new byte[size];
        }

        @Override public long size() { return bytes.length; }
        @Override public int usage() { return usage; }
        @Override public boolean isClosed() { return closed; }
        @Override public GpuBufferSlice.MappedView map(long off, long len, boolean r, boolean w) {
            throw new UnsupportedOperationException();
        }
        @Override public void close() { closed = true; closeCount++; }
    }

    private static byte[] resCreateBuf(int handle, int usage, int size) {
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(RenderpearlWorldBridge.RES_CREATE_BUFFER).putInt(handle).putInt(usage).putInt(size).array();
    }

    private static byte[] resWriteBuf(int handle, int off, byte[] data) {
        return ByteBuffer.allocate(16 + data.length).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(RenderpearlWorldBridge.RES_WRITE_BUFFER).putInt(handle).putInt(off).putInt(data.length)
            .put(data).array();
    }

    private static byte[] resDestroyBuf(int handle) {
        return ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(RenderpearlWorldBridge.RES_DESTROY_BUFFER).putInt(handle).putInt(0).putInt(0).array();
    }

    private static com.mojang.renderpearl.api.device.GpuDevice makeRecordingDevice(
        List<RecordingBuffer> createdBufs, int[] submits, int[] texWrites, int[] bufWrites
    ) {
        ClassLoader cl = RenderpearlWorldBridgeTest.class.getClassLoader();
        CommandEncoder enc = (CommandEncoder) Proxy.newProxyInstance(cl, new Class<?>[] {CommandEncoder.class}, (p, m, a) -> {
            String mn = m.getName();
            if ("writeToBuffer".equals(mn)) {
                GpuBufferSlice sl = (GpuBufferSlice) a[0];
                ByteBuffer src = (ByteBuffer) a[1];
                int rem = src.remaining();
                if (sl.buffer() instanceof RecordingBuffer rb) {
                    check(!rb.closed, "writeToBuffer must not target closed buffer " + rb.label);
                    check(sl.offset() >= 0 && sl.offset() + rem <= rb.bytes.length, "writeToBuffer in bounds");
                    src.duplicate().get(rb.bytes, (int) sl.offset(), rem);
                    rb.writeCount++;
                    rb.lastWriteOff = sl.offset();
                    rb.lastWriteLen = rem;
                }
                bufWrites[0]++;
            } else if ("writeToTexture".equals(mn)) {
                texWrites[0]++;
            } else if ("submit".equals(mn)) {
                submits[0]++;
            }
            return null;
        });
        return (com.mojang.renderpearl.api.device.GpuDevice) Proxy.newProxyInstance(
            cl, new Class<?>[] {com.mojang.renderpearl.api.device.GpuDevice.class}, (p, m, a) -> {
                String mn = m.getName();
                if ("createCommandEncoder".equals(mn)) return enc;
                if ("createBuffer".equals(mn)) {
                    String label = a[0] instanceof java.util.function.Supplier<?> sup ? String.valueOf(sup.get()) : String.valueOf(a[0]);
                    int usage = (Integer) a[1];
                    int sz = ((Long) a[2]).intValue();
                    RecordingBuffer rb = new RecordingBuffer(label, usage, sz);
                    createdBufs.add(rb);
                    return rb;
                }
                if ("createTexture".equals(mn)) {
                    String label = a[0] instanceof java.util.function.Supplier<?> sup ? String.valueOf(sup.get()) : String.valueOf(a[0]);
                    return new FakeTexture(label, (Integer) a[3], (Integer) a[4]);
                }
                if ("createTextureView".equals(mn)) {
                    return new FakeTextureView((GpuTexture) a[0]);
                }
                if ("createSampler".equals(mn)) {
                    return new FakeSampler();
                }
                return null;
            });
    }

    private static void testRingedUboLifecycleAndPreRenderDrain() {
        List<RecordingBuffer> created = new ArrayList<>();
        int[] submits = {0};
        int[] texWrites = {0};
        int[] bufWrites = {0};
        var dev = makeRecordingDevice(created, submits, texWrites, bufWrites);
        FakeTextureView color = new FakeTextureView(new FakeTexture("main_color", 64, 64));
        int h = (int) (RenderpearlWorldBridge.NS_UBO | 1L);

        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            // Invalid NS_UBO creates are rejected cleanly (id 0, missing USAGE_UNIFORM, > 64 KiB, size 0).
            bridge.enqueueResourceCommand(resCreateBuf((int) RenderpearlWorldBridge.NS_UBO, GpuBuffer.USAGE_UNIFORM, 16));
            bridge.enqueueResourceCommand(resCreateBuf(h, GpuBuffer.USAGE_VERTEX, 16));
            bridge.enqueueResourceCommand(resCreateBuf(h, GpuBuffer.USAGE_UNIFORM, 0));
            bridge.enqueueResourceCommand(resCreateBuf(h, GpuBuffer.USAGE_UNIFORM, RenderpearlWorldBridge.MAX_USER_UBO_BYTES + 1));
            bridge.beginFrame();
            check(!bridge.flushPendingResources(dev, color, null, null), "invalid UBO creates encode nothing");
            check(bridge.ringedUboCount() == 0, "invalid UBO creates do not register");

            // Create + destroy in the same drain writes nothing and closes the buffer.
            int hTmp = (int) (RenderpearlWorldBridge.NS_UBO | 99L);
            bridge.enqueueResourceCommand(resCreateBuf(hTmp, GpuBuffer.USAGE_UNIFORM, 16));
            bridge.enqueueResourceCommand(resWriteBuf(hTmp, 0, new byte[] {1, 2, 3, 4}));
            bridge.enqueueResourceCommand(resDestroyBuf(hTmp));
            check(!bridge.flushPendingResources(dev, color, null, null), "create+destroy in same drain skips upload");
            check(bridge.ringedUboCount() == 0 && created.get(0).closed, "create+destroy closes ring[0]");
            created.clear();

            // Frame 1: create 20 B UBO (aligned to 32 B) + 2 partial writes + 1 texture subrect -> coalesced, no submit.
            int th = 0x3000_0001;
            bridge.enqueueResourceCommand(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(RenderpearlWorldBridge.RES_CREATE_TEXTURE_RGBA8).putInt(th).putInt(4).putInt(4).array());
            bridge.enqueueResourceCommand(ByteBuffer.allocate(24 + 16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(RenderpearlWorldBridge.RES_WRITE_TEXTURE_SUBRECT).putInt(th)
                .putInt(1).putInt(1).putInt(2).putInt(2).put(new byte[16]).array());
            bridge.enqueueResourceCommand(resCreateBuf(h, GpuBuffer.USAGE_UNIFORM, 20));
            bridge.enqueueResourceCommand(resWriteBuf(h, 0, new byte[] {10, 11, 12, 13}));
            bridge.enqueueResourceCommand(resWriteBuf(h, 8, new byte[] {20, 21, 22, 23}));
            // Out-of-bounds write ignored.
            bridge.enqueueResourceCommand(resWriteBuf(h, 30, new byte[] {9, 9, 9, 9}));
            bridge.beginFrame();
            check(bridge.flushPendingResources(dev, color, null, null), "pre-render drain encodes transfers");
            check(submits[0] == 0, "flushPendingResources defers encoder.submit()");
            check(texWrites[0] == 1, "RES_WRITE_TEXTURE_SUBRECT drained before LevelRenderer.render");
            check(bufWrites[0] == 1, "create + 2 partial writes coalesce into 1 writeToBuffer");
            RecordingBuffer s0 = (RecordingBuffer) bridge.buffer(h);
            check(s0 != null && s0.size() == 32L && (s0.usage() & GpuBuffer.USAGE_UNIFORM) != 0, "UBO aligned to 32 B with USAGE_UNIFORM");
            check(s0.bytes[0] == 10 && s0.bytes[4] == 0 && s0.bytes[8] == 20 && s0.bytes[31] == 0, "slot 0 bytes + zero pad");

            // Same frame second drain (unaligned 1-byte write at offset 5) stays on slot 0 with 4-byte-aligned range [4, 8).
            bridge.enqueueResourceCommand(resWriteBuf(h, 5, new byte[] {77}));
            check(bridge.flushPendingResources(dev, color, null, null), "same-frame second drain writes");
            check(bridge.buffer(h) == s0, "same-frame write keeps slot 0");
            check(s0.lastWriteOff == 4L && s0.lastWriteLen == 4 && s0.bytes[5] == 77, "same-frame partial write 4-byte aligned");

            // Frame 2: partial write rotates to slot 1 and preserves untouched bytes from slot 0.
            bridge.beginFrame();
            bridge.enqueueResourceCommand(resWriteBuf(h, 16, new byte[] {30, 31, 32, 33}));
            check(bridge.flushPendingResources(dev, color, null, null), "frame 2 drain writes");
            RecordingBuffer s1 = (RecordingBuffer) bridge.buffer(h);
            check(s1 != s0 && s1.bytes[0] == 10 && s1.bytes[5] == 77 && s1.bytes[16] == 30, "slot 1 preserves prior bytes");
            check(s0.bytes[16] == 0, "slot 0 untouched (no WAR hazard)");

            // Frame 3: no write -> keeps slot 1 without rotating.
            bridge.beginFrame();
            check(!bridge.flushPendingResources(dev, color, null, null), "idle frame encodes nothing");
            check(bridge.buffer(h) == s1, "idle frame keeps slot 1");

            // Frame 4: rotates to slot 2; Frame 5: wraps back to slot 0.
            bridge.beginFrame();
            bridge.enqueueResourceCommand(resWriteBuf(h, 0, new byte[] {40}));
            bridge.flushPendingResources(dev, color, null, null);
            RecordingBuffer s2 = (RecordingBuffer) bridge.buffer(h);
            check(s2 != s0 && s2 != s1 && s2.bytes[0] == 40 && s2.bytes[16] == 30, "frame 4 uses slot 2");

            bridge.beginFrame();
            bridge.enqueueResourceCommand(resWriteBuf(h, 0, new byte[] {50}));
            bridge.flushPendingResources(dev, color, null, null);
            check(bridge.buffer(h) == s0 && s0.bytes[0] == 50 && s0.bytes[16] == 30, "frame 5 wraps to slot 0");

            // resetUserResources closes all 3 ring slots.
            bridge.resetUserResources();
            check(bridge.ringedUboCount() == 0 && bridge.buffer(h) == null, "resetUserResources clears ringed UBOs");
            check(s0.closed && s1.closed && s2.closed, "all 3 ring slots closed on resetUserResources");
        }
    }

    private static com.mojang.renderpearl.api.pipeline.SpvModule.Reflection.Descriptor fakeDesc(
        int set, int binding, int resType, int dim, int arrayDims
    ) {
        var ty = new com.mojang.renderpearl.api.pipeline.SpvModule.Reflection.Type() {
            @Override public int baseType() { return 0; }
            @Override public int dimensions() { return dim; }
            @Override public int vectorSize() { return 0; }
            @Override public int arrayDimensions() { return arrayDims; }
            @Override public int arrayLength(int i) { return 0; }
        };
        return new com.mojang.renderpearl.api.pipeline.SpvModule.Reflection.Descriptor() {
            @Override public String name() { return "u" + binding; }
            @Override public com.mojang.renderpearl.api.pipeline.SpvModule.Reflection.Type type() { return ty; }
            @Override public int resourceType() { return resType; }
            @Override public int descriptorSetIndex() { return set; }
            @Override public void descriptorSetIndex(int i) {}
            @Override public int binding() { return binding; }
            @Override public void binding(int i) {}
            @Override public int inputAttachmentIndex() { return 0; }
        };
    }

    private static com.mojang.renderpearl.api.pipeline.SpvModule.Reflection fakeRefl(
        List<com.mojang.renderpearl.api.pipeline.SpvModule.Reflection.Descriptor> descs, int pushSize
    ) {
        List<com.mojang.renderpearl.api.pipeline.SpvModule.Reflection.PushConstant> pcs =
            pushSize > 0 ? List.of(() -> pushSize) : List.of();
        return new com.mojang.renderpearl.api.pipeline.SpvModule.Reflection() {
            @Override public List<InterfaceVariable> inputs() { return List.of(); }
            @Override public List<InterfaceVariable> outputs() { return List.of(); }
            @Override public List<Descriptor> descriptors(int set) { return descs; }
            @Override public List<Descriptor> descriptors() { return descs; }
            @Override public List<PushConstant> pushConstants() { return pcs; }
        };
    }

    private static boolean postUniformsAccepted(
        boolean readsDepth, int layout, int pushBytes,
        com.mojang.renderpearl.api.pipeline.SpvModule.Reflection refl
    ) {
        try {
            RenderpearlBuiltinPipelines.buildAndValidatePostPassUniforms("test", readsDepth, layout, pushBytes, refl);
            return true;
        } catch (com.mojang.renderpearl.util.ShaderCompileException ex) {
            return false;
        }
    }

    private static void testPostPassReflectionValidation() throws Exception {
        int uboRt = org.lwjgl.util.spvc.Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER;
        int imgRt = org.lwjgl.util.spvc.Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE;
        int dim2d = org.lwjgl.util.spvc.Spv.SpvDim2D;
        int dim3d = org.lwjgl.util.spvc.Spv.SpvDim3D;

        check(RenderpearlBuiltinPipelines.POST_BIND_OPAQUE_DEPTH == 3, "POST_BIND_OPAQUE_DEPTH == 3");
        check(RenderpearlBuiltinPipelines.isValidPostBindingLayout(0), "layout 0 valid");
        check(RenderpearlBuiltinPipelines.isValidPostBindingLayout(0x12), "layout u3=UBO, u5=TEX valid");
        check(RenderpearlBuiltinPipelines.isValidPostBindingLayout(0x03), "layout u3=OPAQUE_DEPTH valid");
        check(RenderpearlBuiltinPipelines.isValidPostBindingLayout(0xC0), "layout u6=OPAQUE_DEPTH valid");
        check(RenderpearlBuiltinPipelines.isValidPostBindingLayout(0xFF), "layout all OPAQUE_DEPTH valid");
        check(!RenderpearlBuiltinPipelines.isValidPostBindingLayout(0x100), "layout > 8 bits rejected");
        check(!RenderpearlBuiltinPipelines.isValidPostBindingLayout(-1), "negative layout rejected");

        // Valid sparse u3=UBO, u5=sampler2D with depth.
        var okRefl = fakeRefl(List.of(
            fakeDesc(0, 0, uboRt, 0, 0),
            fakeDesc(0, 1, imgRt, dim2d, 0),
            fakeDesc(0, 2, imgRt, dim2d, 0),
            fakeDesc(0, 3, uboRt, 0, 0),
            fakeDesc(0, 5, imgRt, dim2d, 0)
        ), 32);
        var unis = RenderpearlBuiltinPipelines.buildAndValidatePostPassUniforms("ok", true, 0x12, 32, okRefl);
        check(unis.size() == 5 && "u3".equals(unis.get(3).name()) && "u5".equals(unis.get(4).name()),
            "sparse u3+u5 uniforms built cleanly");

        // Rejections.
        check(!postUniformsAccepted(true, 0x12, 32, null), "null reflection rejected when extra bindings present");
        check(!postUniformsAccepted(false, 0x12, 32, okRefl), "u2 rejected when readsDepth=false");
        check(!postUniformsAccepted(true, 0x00, 32, okRefl), "undeclared u3/u5 rejected");
        check(!postUniformsAccepted(true, 0x21, 32, okRefl), "swapped UBO/sampler2D kinds rejected");
        check(!postUniformsAccepted(true, 0x12, 16, okRefl), "push constant overflow rejected");
        check(!postUniformsAccepted(true, 0x12, 30, okRefl), "unaligned push constant rejected");
        check(!postUniformsAccepted(true, 0x12, 32, fakeRefl(List.of(fakeDesc(0, 3, uboRt, 0, 0)), 0)),
            "requested extra binding u5 missing from shader rejected");
        check(!postUniformsAccepted(false, 0x01, 0, fakeRefl(List.of(fakeDesc(1, 3, imgRt, dim2d, 0)), 0)),
            "descriptor set 1 rejected");
        check(!postUniformsAccepted(false, 0x01, 0, fakeRefl(List.of(fakeDesc(0, 3, imgRt, dim3d, 0)), 0)),
            "sampler3D rejected");
        check(!postUniformsAccepted(false, 0x01, 0, fakeRefl(List.of(fakeDesc(0, 3, imgRt, dim2d, 1)), 0)),
            "descriptor array rejected");
        check(!postUniformsAccepted(false, 0x00, 0, fakeRefl(List.of(fakeDesc(0, 7, uboRt, 0, 0)), 0)),
            "binding u7 rejected");

        // OPAQUE_DEPTH (kind 3) accepts 2D sampler2D on u3..u6 with or without readsDepth (u2).
        var odRefl = fakeRefl(List.of(
            fakeDesc(0, 0, uboRt, 0, 0),
            fakeDesc(0, 1, imgRt, dim2d, 0),
            fakeDesc(0, 2, imgRt, dim2d, 0),
            fakeDesc(0, 3, imgRt, dim2d, 0),
            fakeDesc(0, 4, uboRt, 0, 0)
        ), 0);
        var odUnis = RenderpearlBuiltinPipelines.buildAndValidatePostPassUniforms("od", true, 0x0B, 0, odRefl);
        check(odUnis.size() == 5
            && "u3".equals(odUnis.get(3).name())
            && odUnis.get(3).type() == com.mojang.renderpearl.api.pipeline.UniformType.COMBINED_IMAGE_SAMPLER
            && odUnis.get(4).type() == com.mojang.renderpearl.api.pipeline.UniformType.UNIFORM_BUFFER,
            "u3=OPAQUE_DEPTH + u4=UBO uniforms built cleanly");
        check(postUniformsAccepted(false, 0xC0, 0, fakeRefl(List.of(fakeDesc(0, 6, imgRt, dim2d, 0)), 0)),
            "u6=OPAQUE_DEPTH accepted when readsDepth=false");
        check(!postUniformsAccepted(true, 0x03, 0, null), "OPAQUE_DEPTH rejects null reflection");
        check(!postUniformsAccepted(false, 0x03, 0, fakeRefl(List.of(), 0)), "OPAQUE_DEPTH missing from shader rejected");
        check(!postUniformsAccepted(false, 0x03, 0, fakeRefl(List.of(fakeDesc(0, 3, uboRt, 0, 0)), 0)),
            "OPAQUE_DEPTH rejects UBO descriptor");
        check(!postUniformsAccepted(false, 0x03, 0, fakeRefl(List.of(fakeDesc(0, 3, imgRt, dim3d, 0)), 0)),
            "OPAQUE_DEPTH rejects sampler3D");
        check(!postUniformsAccepted(false, 0x03, 0, fakeRefl(List.of(fakeDesc(0, 3, imgRt, dim2d, 1)), 0)),
            "OPAQUE_DEPTH rejects descriptor array");
        check(!postUniformsAccepted(false, 0x03, 0, fakeRefl(List.of(fakeDesc(1, 3, imgRt, dim2d, 0)), 0)),
            "OPAQUE_DEPTH rejects descriptor set 1");
    }

    /** Mod meshes, lines, and particles share the FrameUbo, so it must hold the bobbed matrix the world used. */
    private static void testFrameUboUsesWorldViewProjInsideWorldPost() {
        var dev = makeRecordingDevice(new ArrayList<>(), new int[1], new int[1], new int[1]);
        FakeTextureView color = new FakeTextureView(new FakeTexture("main_color", 320, 200));
        Matrix4f plain = new Matrix4f().perspective(1.2f, 1.6f, 0.05f, 512f);
        Matrix4f view = new Matrix4f().rotationY(0.7f);
        Matrix4f bobbed = new Matrix4f(plain).rotateZ(0.05f).translate(0.03f, -0.04f, 0f);
        RenderFrameSync rfs = new RenderFrameSync();
        rfs.setViewProj(new Matrix4f(plain).mul(view).get(new float[16]));
        // A stale zoom or camera offset must not be added to a projection that already has it.
        rfs.applyFovScale(0.5f);

        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            bridge.setCameraOffset(new RenderpearlWorldBridge.CameraOffset(
                true, false, 5f, -2f, 8f, 1.4f, 0f, 0f, 0f));
            Matrix4f unbobbed = new Matrix4f(plain).mul(view);
            check(frameUboViewProj(bridge, dev, color, rfs).equals(unbobbed, 1e-6f), "outside world post: RenderFrameSync");
            bridge.beginWorldPostFrame(bobbed, view);
            check(frameUboViewProj(bridge, dev, color, rfs).equals(new Matrix4f(bobbed).mul(view), 1e-6f),
                "inside world post: the projection of the world, once");
            // Detached camera roll + CameraOffset already baked into viewRotationMatrix stay applied once.
            org.joml.Quaternionf rolledQ = new org.joml.Quaternionf().rotationYXZ(0.4f, -0.2f, 0f);
            check(Mc264DetachedCamera.applyRollToBasis(rolledQ, null, null, null, 20f), "detached roll applied");
            rolledQ.rotateYXZ((float) Math.toRadians(-5.0), (float) Math.toRadians(2.0), (float) Math.toRadians(8.0));
            Matrix4f rolledView = new Matrix4f().rotation(new org.joml.Quaternionf(rolledQ).conjugate());
            bridge.beginWorldPostFrame(bobbed, rolledView);
            check(frameUboViewProj(bridge, dev, color, rfs).equals(new Matrix4f(bobbed).mul(rolledView), 1e-6f),
                "inside world post: rolled view + CameraOffset applied once");
            bridge.endWorldPostFrame();
            check(frameUboViewProj(bridge, dev, color, rfs).equals(unbobbed, 1e-6f), "endWorldPostFrame drops the matrix");
            bridge.beginWorldPostFrame(null, view);
            check(frameUboViewProj(bridge, dev, color, rfs).equals(unbobbed, 1e-6f), "no projection: RenderFrameSync");
            bridge.beginWorldPostFrame(new Matrix4f().m00(Float.NaN), view);
            check(frameUboViewProj(bridge, dev, color, rfs).equals(unbobbed, 1e-6f), "non-finite projection is refused");
        }
    }

    private static Matrix4f frameUboViewProj(
        RenderpearlWorldBridge bridge, GpuDevice dev, FakeTextureView color, RenderFrameSync rfs
    ) {
        bridge.enqueueStream(MemorySegment.ofArray(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(RenderpearlMrhiReplayer.MRHI_MAGIC).putShort((short) 1).putShort((short) 0)
            .putInt(0).putInt(16).array()));
        bridge.flushQueued(dev, color, null, 320, 200, rfs, null, false);
        RecordingBuffer ubo = (RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FRAME_UBO);
        float[] m = new float[16];
        ByteBuffer.wrap(ubo.bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(m);
        return new Matrix4f().set(m);
    }

    private static void testFrameUboAtmosphereLayoutAndReplayerGuards() throws IOException, InterruptedException {
        check(RenderpearlWorldBridge.FRAME_UBO_BASE_BYTES == 128, "FRAME_UBO_BASE_BYTES == 128");
        check(RenderpearlWorldBridge.FRAME_UBO_BYTES == 256, "FRAME_UBO_BYTES == 256");

        List<RecordingBuffer> created = new ArrayList<>();
        int[] submits = {0};
        int[] texWrites = {0};
        int[] bufWrites = {0};
        var dev = makeRecordingDevice(created, submits, texWrites, bufWrites);
        FakeTextureView color = new FakeTextureView(new FakeTexture("main_color", 320, 200));

        // Minimal 0-command MRHI stream triggers ensureBuiltins + writeFrameUbo.
        byte[] emptyStream = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(RenderpearlMrhiReplayer.MRHI_MAGIC).putShort((short) 1).putShort((short) 0)
            .putInt(0).putInt(16).array();

        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            float halfPi = (float) (Math.PI * 0.5);
            bridge.setAtmosphereSnapshot(
                0.7f, 0.8f, 0.9f, 1.0f,
                0.3f, 0.5f, 0.95f, halfPi,
                1.0f, 0.4f, 0.2f, 0.6f,
                16f, 128f, 160f, 192f,
                256f, 512f, 192f, 0.25f,
                768f, 4096f, 0.5f, Float.NaN, 3.14f,
                0xAABBCCDD, 12, 32, 4, 5
            );
            bridge.enqueueStream(MemorySegment.ofArray(emptyStream));
            bridge.flushQueued(dev, color, null, 320, 200, null, null, false);
            RecordingBuffer fubo = (RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FRAME_UBO);
            check(fubo != null && fubo.size() == 256L, "FRAME_UBO allocated at 256 B");
            ByteBuffer bb = ByteBuffer.wrap(fubo.bytes).order(ByteOrder.LITTLE_ENDIAN);
            // Base prefix preserved: viewport at 80..88.
            check(bb.getFloat(80) == 320f && bb.getFloat(84) == 200f, "FrameUbo base viewport offset unchanged");
            // Atmosphere block at 128..256.
            check(bb.getFloat(128) == 0.7f && bb.getFloat(140) == 1.0f, "fogColor@128");
            check(bb.getFloat(144) == 0.3f && bb.getFloat(156) == halfPi, "skyColorSun@144");
            check(bb.getFloat(160) == 1.0f && bb.getFloat(172) == 0.6f, "sunriseColor@160");
            check(bb.getFloat(176) == 16f && bb.getFloat(188) == 192f, "fogRanges@176");
            check(bb.getFloat(192) == 256f && bb.getFloat(204) == 0.25f, "skyCloudRain@192");
            check(bb.getFloat(208) == 768f && bb.getFloat(212) == 4096f && bb.getFloat(216) == 0.5f, "depthFarTime@208");
            check(bb.getFloat(220) == 0.0f, "non-finite starBrightness sanitized to 0");
            check(Math.abs(bb.getFloat(224) - (-1.0f)) < 1e-5f && Math.abs(bb.getFloat(228)) < 1e-5f
                && bb.getFloat(232) == 0.0f && bb.getFloat(236) == 3.14f, "sunDirMoon@224");
            check(bb.getInt(240) == 0xAABBCCDD, "atmoMeta.x cloudColorArgb@240");
            check(bb.getInt(244) == (12 | (32 << 16)), "atmoMeta.y packed rd/cloudRange@244");
            check(bb.getInt(248) == 4 && bb.getInt(252) == 5, "atmoMeta.zw fogType/flags@248");

            // clearAtmosphereSnapshot zeroes 128..256 on next frame.
            bridge.clearAtmosphereSnapshot();
            bridge.enqueueStream(MemorySegment.ofArray(emptyStream));
            bridge.flushQueued(dev, color, null, 320, 200, null, null, false);
            RecordingBuffer fubo2 = (RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FRAME_UBO);
            boolean allZero = true;
            for (int i = 128; i < 256; i++) {
                if (fubo2.bytes[i] != 0) { allZero = false; break; }
            }
            check(allZero, "clearAtmosphereSnapshot zeroes bytes 128..256");
        }

        // Replayer CMD_SET_UNIFORM_BUFFER guards (closed, missing USAGE_UNIFORM, OOB, overflow).
        RecordingBuffer vbo = new RecordingBuffer("vbo", GpuBuffer.USAGE_VERTEX, 64);
        RecordingBuffer ubo = new RecordingBuffer("ubo", GpuBuffer.USAGE_UNIFORM, 64);
        RecordingBuffer closedUbo = new RecordingBuffer("closed", GpuBuffer.USAGE_UNIFORM, 64);
        closedUbo.close();
        check(replaySetUbo(ubo, 0L, 64L), "valid CMD_SET_UNIFORM_BUFFER accepted");
        check(!replaySetUbo(vbo, 0L, 64L), "CMD_SET_UNIFORM_BUFFER rejects missing USAGE_UNIFORM");
        check(!replaySetUbo(closedUbo, 0L, 64L), "CMD_SET_UNIFORM_BUFFER rejects closed buffer");
        check(!replaySetUbo(ubo, 0L, 0L), "CMD_SET_UNIFORM_BUFFER rejects zero length");
        check(!replaySetUbo(ubo, 0L, 65L), "CMD_SET_UNIFORM_BUFFER rejects out-of-bounds length");
        check(!replaySetUbo(ubo, Long.MAX_VALUE - 3L, 8L), "CMD_SET_UNIFORM_BUFFER rejects overflow");

        // Compile & validate a real GLSL 450 post-pass shader declaring the 256 B FrameUbo + u3 (UBO) + u5 (sampler2D).
        Path glslc = findShaderTool("glslc");
        Path spirvVal = findShaderTool("spirv-val");
        Path spirvCross = findShaderTool("spirv-cross");
        if (glslc != null && spirvVal != null) {
            Path tmp = Files.createTempDirectory("marrow-post-ex-spv-");
            try {
                Path frag = tmp.resolve("post_ex.frag");
                Path spv = tmp.resolve("post_ex.spv");
                String src = """
                    #version 450
                    layout(set = 0, binding = 0, std140) uniform FrameUbo {
                        mat4 viewProj;
                        vec4 camPosFov;
                        vec4 viewportTimePt;
                        vec4 camRotRd;
                        vec4 lightEnv;
                        vec4 fogColor;
                        vec4 skyColorSun;
                        vec4 sunriseColor;
                        vec4 fogRanges;
                        vec4 skyCloudRain;
                        vec4 depthFarTime;
                        vec4 sunDirMoon;
                        uvec4 atmoMeta;
                    } u0;
                    layout(set = 0, binding = 1) uniform sampler2D u1;
                    layout(set = 0, binding = 3, std140) uniform FogZones { vec4 zones[16]; } u3;
                    layout(set = 0, binding = 5) uniform sampler2D u5;
                    layout(location = 0) in vec2 vUv;
                    layout(location = 0) out vec4 outColor;
                    void main() {
                        vec4 c = texture(u1, vUv);
                        vec4 w = texture(u5, vUv);
                        outColor = c + u0.fogColor * u3.zones[0] * w + vec4(u0.sunDirMoon.xyz, float(u0.atmoMeta.z));
                    }
                    """;
                Files.writeString(frag, src, StandardCharsets.UTF_8);
                runTool(List.of(glslc.toString(), "--target-env=vulkan1.0", "-O", "-Werror",
                    frag.toString(), "-o", spv.toString()), "glslc post_ex.frag");
                runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.0", spv.toString()),
                    "spirv-val post_ex.frag");
                if (spirvCross != null) {
                    Path refl = tmp.resolve("post_ex.json");
                    runTool(List.of(spirvCross.toString(), spv.toString(), "--reflect", "--output", refl.toString()),
                        "spirv-cross reflect post_ex.frag");
                    String json = Files.readString(refl, StandardCharsets.UTF_8);
                    check(json.contains("\"block_size\" : 256") || json.contains("\"block_size\": 256"),
                        "extended FrameUbo std140 block_size is 256 B");
                    Path msl = tmp.resolve("post_ex.metal");
                    runTool(List.of(spirvCross.toString(), spv.toString(), "--msl", "--msl-version", "30000",
                        "--msl-decoration-binding", "--output", msl.toString()),
                        "spirv-cross MSL 3.0 post_ex.frag");
                }
            } finally {
                try (var stream = Files.list(tmp)) {
                    for (Path fp : stream.toList()) Files.deleteIfExists(fp);
                }
                Files.deleteIfExists(tmp);
            }
        }
    }

    private static boolean replaySetUbo(GpuBuffer target, long off, long len) {
        // BEGIN_PASS (1 color: 40+32=72 B) + SET_UNIFORM_BUFFER (32 B) + END_PASS (0 B)
        int total = 16 + (8 + 72) + (8 + 32) + 8;
        ByteBuffer bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(RenderpearlMrhiReplayer.MRHI_MAGIC).putShort((short) 1).putShort((short) 0).putInt(3).putInt(total);
        bb.putShort((short) RenderpearlMrhiReplayer.CMD_BEGIN_PASS).putShort((short) 0).putInt(72);
        bb.putInt(0).putInt(0).putInt(16).putInt(16).putLong(0L).put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 1).putInt(0).putLong(0L);
        bb.putLong(1L).put((byte) 0).put((byte) 0).putShort((short) 0).putInt(0).putFloat(0).putFloat(0).putFloat(0).putFloat(1);
        bb.putShort((short) RenderpearlMrhiReplayer.CMD_SET_UNIFORM_BUFFER).putShort((short) 0).putInt(32);
        bb.putInt(3).putInt(0).putLong(0x5000_0001L).putLong(off).putLong(len);
        bb.putShort((short) RenderpearlMrhiReplayer.CMD_END_PASS).putShort((short) 0).putInt(0);

        int[] passClosed = {0};
        ClassLoader cl = RenderpearlWorldBridgeTest.class.getClassLoader();
        var rp = (com.mojang.renderpearl.api.commands.RenderPass) Proxy.newProxyInstance(
            cl, new Class<?>[] {com.mojang.renderpearl.api.commands.RenderPass.class},
            (p, m, a) -> { if ("close".equals(m.getName())) passClosed[0]++; return null; });
        var enc = (CommandEncoder) Proxy.newProxyInstance(
            cl, new Class<?>[] {CommandEncoder.class},
            (p, m, a) -> "createRenderPass".equals(m.getName()) ? rp : null);
        FakeTextureView cv = new FakeTextureView(new FakeTexture("c", 16, 16));
        var layout = com.mojang.renderpearl.api.pipeline.RenderPassLayout.simple("t", GpuFormat.RGBA8_UNORM);
        var rt = new RenderpearlMrhiReplayer.ResourceTable() {
            @Override public GpuBuffer buffer(long h) { return target; }
            @Override public GpuTextureView textureView(long h) { return cv; }
            @Override public GpuSampler sampler(long h) { return new FakeSampler(); }
            @Override public CompiledRenderPipeline pipeline(long h) { return null; }
            @Override public String uniformName(int slot) { return "u" + slot; }
            @Override public com.mojang.renderpearl.api.pipeline.RenderPassLayout renderPassLayout(GpuTextureView[] c, int n, GpuTextureView d) { return layout; }
        };
        try {
            RenderpearlMrhiReplayer.replay(MemorySegment.ofArray(bb.array()), enc, rt);
            check(passClosed[0] == 1, "render pass closed on success");
            return true;
        } catch (RenderpearlMrhiReplayer.MrhiException ex) {
            check(passClosed[0] == 1, "render pass closed on MrhiException");
            return false;
        }
    }

    private static byte[] resTerrainBindings(int flags, long modKey, int[] kinds, int[] texFlags, int[] handles) {
        ByteBuffer bb = ByteBuffer.allocate(RenderpearlWorldBridge.TERRAIN_BINDINGS_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(RenderpearlWorldBridge.RES_TERRAIN_BINDINGS);
        bb.putInt(flags);
        bb.putLong(modKey);
        for (int i = 0; i < 4; i++) {
            bb.put((byte) (kinds != null ? kinds[i] : 0));
            bb.put((byte) (texFlags != null ? texFlags[i] : 0));
            bb.putShort((short) 0);
            bb.putInt(handles != null ? handles[i] : 0);
        }
        return bb.array();
    }

    private static void testTerrainBindingsBridgeAndDummies() {
        String vsh = """
            // @marrow bind 0 ubo
            layout(std140) uniform Params { vec4 wind; } p;
            // @marrow bind 2 sampler2D
            uniform sampler2D uWind;
            void marrow_terrain_vertex(inout MarrowTerrainVertex v) {
                v.localPos.xy += p.wind.xy + textureLod(uWind, vec2(0.5), 0.0).xy;
            }
            """;
        TerrainShaderHooks.Plan plan = TerrainShaderHooks.buildPlan(
            List.of(new TerrainShaderHooks.RawHook("vento", vsh, null)),
            List.of("vento"), TerrainShaderHooks.MAX_GLOBAL_BINDINGS, null, null);
        check(plan.bindings().size() == 2, "vento plan has 2 bindings");
        long ventoKey = com.marrow.hostcore.Xxh64.hash("vento", 0L);

        List<RecordingBuffer> created = new ArrayList<>();
        int[] submits = {0};
        int[] texWrites = {0};
        int[] bufWrites = {0};
        var dev = makeRecordingDevice(created, submits, texWrites, bufWrites);
        FakeTextureView color = new FakeTextureView(new FakeTexture("main_color", 32, 32));

        java.util.Map<String, Object> bound = new java.util.HashMap<>();
        java.util.Map<String, Object> boundSamp = new java.util.HashMap<>();
        ClassLoader cl = RenderpearlWorldBridgeTest.class.getClassLoader();
        var pass = (com.mojang.renderpearl.api.commands.RenderPass) Proxy.newProxyInstance(
            cl, new Class<?>[] {com.mojang.renderpearl.api.commands.RenderPass.class},
            (pr, m, a) -> {
                if ("setUniform".equals(m.getName())) {
                    bound.put((String) a[0], a[1]);
                    if (a.length == 3) boundSamp.put((String) a[0], a[2]);
                }
                return null;
            });

        GpuBuffer savedDummyUbo;
        GpuTextureView savedDummyTex;
        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            // 0-binding fast path allocates nothing and binds nothing.
            TerrainShaderHooks.installPlanForTest(TerrainShaderHooks.Plan.EMPTY);
            check(!bridge.flushPendingResources(dev, color, null, null), "empty plan allocates no dummies");
            bridge.bindTerrainUniforms(pass, TerrainShaderHooks.Plan.EMPTY);
            check(bound.isEmpty() && bridge.dummyTerrainUboForTest() == null && bridge.dummyTerrainTexViewForTest() == null,
                "empty plan binds nothing and allocates no dummies");

            // Installing a plan with bindings lazily creates zeroed 64 KiB UBO + 1x1 RGBA8 tex in flushPendingResources.
            TerrainShaderHooks.installPlanForTest(plan);
            check(bridge.flushPendingResources(dev, color, null, null), "active plan allocates zeroed dummies");
            check(submits[0] == 0, "dummy creation defers encoder.submit()");
            savedDummyUbo = bridge.dummyTerrainUboForTest();
            savedDummyTex = bridge.dummyTerrainTexViewForTest();
            check(savedDummyUbo != null && savedDummyUbo.size() == RenderpearlWorldBridge.MAX_USER_UBO_BYTES
                && (savedDummyUbo.usage() & GpuBuffer.USAGE_UNIFORM) != 0, "dummy UBO is 64 KiB USAGE_UNIFORM");
            check(savedDummyTex != null && savedDummyTex.texture().getWidth(0) == 1, "dummy tex is 1x1");
            check(!bridge.flushPendingResources(dev, color, null, null), "second idle flush does not re-create dummies");

            // Unbound slots bind zeroed dummies.
            bridge.bindTerrainUniforms(pass, plan);
            check(bound.get("MarrowTerrainB0") == savedDummyUbo, "unbound UBO slot binds dummy UBO");
            check(bound.get("MarrowTerrainB1") == savedDummyTex, "unbound tex slot binds dummy tex");
            Object nearestSamp = boundSamp.get("MarrowTerrainB1");
            check(nearestSamp != null, "dummy tex uses nearest sampler");

            // Malformed RES_TERRAIN_BINDINGS packets are ignored.
            int uh = (int) (RenderpearlWorldBridge.NS_UBO | 7L);
            int th = (int) (RenderpearlWorldBridge.NS_TEXTURE | 9L);
            bridge.enqueueResourceCommand(ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(RenderpearlWorldBridge.RES_TERRAIN_BINDINGS).array());
            bridge.enqueueResourceCommand(resTerrainBindings(2, ventoKey, null, null, null));
            bridge.enqueueResourceCommand(resTerrainBindings(0, 0L, new int[] {2, 0, 0, 0}, null, new int[] {uh, 0, 0, 0}));
            bridge.enqueueResourceCommand(resTerrainBindings(0, ventoKey, new int[] {2, 0, 0, 0}, null, new int[] {th, 0, 0, 0}));
            bridge.enqueueResourceCommand(resTerrainBindings(0, ventoKey, new int[] {1, 0, 0, 0}, new int[] {4, 0, 0, 0}, new int[] {th, 0, 0, 0}));
            bridge.enqueueResourceCommand(resTerrainBindings(0, ventoKey, new int[] {3, 0, 0, 0}, null, new int[] {uh, 0, 0, 0}));
            bridge.enqueueResourceCommand(resTerrainBindings(0, ventoKey, new int[] {3, 0, 0, 0}, null, new int[] {0, 0, 0, 0}));
            byte[] badRes = resTerrainBindings(0, ventoKey, new int[] {2, 0, 0, 0}, null, new int[] {uh, 0, 0, 0});
            badRes[18] = 1;
            bridge.enqueueResourceCommand(badRes);
            bridge.flushPendingResources(dev, color, null, null);
            check(bridge.terrainBindingModCount() == 0, "malformed RES_TERRAIN_BINDINGS ignored");

            // Binding before resources exist safely falls back to dummies, then resolves once created.
            bridge.enqueueResourceCommand(resTerrainBindings(
                0, ventoKey, new int[] {2, 0, 1, 0}, new int[] {0, 0, 3, 0}, new int[] {uh, 0, th, 0}));
            bridge.flushPendingResources(dev, color, null, null);
            check(bridge.terrainBindingModCount() == 1, "valid RES_TERRAIN_BINDINGS stored");
            bound.clear();
            bridge.bindTerrainUniforms(pass, plan);
            check(bound.get("MarrowTerrainB0") == savedDummyUbo && bound.get("MarrowTerrainB1") == savedDummyTex,
                "unready handles fall back to dummies");

            bridge.enqueueResourceCommand(resCreateBuf(uh, GpuBuffer.USAGE_UNIFORM, 64));
            bridge.enqueueResourceCommand(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(RenderpearlWorldBridge.RES_CREATE_TEXTURE_RGBA8).putInt(th).putInt(4).putInt(4).array());
            bridge.beginFrame();
            bridge.flushPendingResources(dev, color, null, null);
            bound.clear();
            boundSamp.clear();
            bridge.bindTerrainUniforms(pass, plan);
            check(bound.get("MarrowTerrainB0") == bridge.buffer(uh), "live UBO bound to MarrowTerrainB0");
            check(bound.get("MarrowTerrainB1") == bridge.textureView(th), "live texture bound to MarrowTerrainB1");
            check(boundSamp.get("MarrowTerrainB1") != null && boundSamp.get("MarrowTerrainB1") != nearestSamp,
                "LINEAR|REPEAT texture selects distinct built-in sampler");

            // Kind mismatch (texture supplied for UBO slot 0) falls back to dummy UBO.
            bridge.enqueueResourceCommand(resTerrainBindings(
                0, ventoKey, new int[] {1, 0, 1, 0}, new int[] {0, 0, 0, 0}, new int[] {th, 0, th, 0}));
            bridge.flushPendingResources(dev, color, null, null);
            bound.clear();
            bridge.bindTerrainUniforms(pass, plan);
            check(bound.get("MarrowTerrainB0") == savedDummyUbo, "kind-mismatched UBO slot falls back to dummy");

            // Destroying texture prunes it and falls back to dummy; CLEAR_ALL and resetUserResources clear map.
            bridge.enqueueResourceCommand(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(RenderpearlWorldBridge.RES_DESTROY_TEXTURE).putInt(th).putInt(0).putInt(0).array());
            bridge.flushPendingResources(dev, color, null, null);
            check(bridge.terrainBindingModCount() == 0, "destroying last bound texture prunes mod entry");
            bound.clear();
            bridge.bindTerrainUniforms(pass, plan);
            check(bound.get("MarrowTerrainB1") == savedDummyTex, "destroyed texture falls back to dummy");

            bridge.enqueueResourceCommand(resTerrainBindings(
                0, ventoKey, new int[] {2, 0, 0, 0}, null, new int[] {uh, 0, 0, 0}));
            bridge.flushPendingResources(dev, color, null, null);
            check(bridge.terrainBindingModCount() == 1, "re-bound UBO recorded");
            bridge.enqueueResourceCommand(resTerrainBindings(
                RenderpearlWorldBridge.TERRAIN_BIND_FLAG_CLEAR_ALL, 0L, null, null, null));
            bridge.flushPendingResources(dev, color, null, null);
            check(bridge.terrainBindingModCount() == 0, "CLEAR_ALL clears terrain bindings");

            bridge.enqueueResourceCommand(resTerrainBindings(
                0, ventoKey, new int[] {2, 0, 0, 0}, null, new int[] {uh, 0, 0, 0}));
            bridge.flushPendingResources(dev, color, null, null);
            bridge.resetUserResources();
            check(bridge.terrainBindingModCount() == 0, "resetUserResources clears terrain bindings");
        } finally {
            TerrainShaderHooks.installPlanForTest(TerrainShaderHooks.Plan.EMPTY);
        }
        check(savedDummyUbo.isClosed() && savedDummyTex.isClosed(), "bridge.close() closes terrain dummies");
    }

    private static String readClasspathUtf8(String path) throws IOException {
        try (var in = RenderpearlWorldBridgeTest.class.getResourceAsStream(path)) {
            if (in == null) return null;
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    private static String inlineMinecraftIncludes(String src, java.util.Map<String, String> overrides) throws IOException {
        String out = src;
        java.util.regex.Pattern pat = java.util.regex.Pattern.compile("^[ \\t]*#include\\s+<minecraft:([^>]+)>", java.util.regex.Pattern.MULTILINE);
        for (int depth = 0; depth < 8; depth++) {
            var m = pat.matcher(out);
            if (!m.find()) break;
            StringBuilder sb = new StringBuilder(out.length() + 512);
            do {
                String name = m.group(1);
                String inc = overrides.get(name);
                if (inc == null) {
                    inc = readClasspathUtf8("/assets/minecraft/shaders/include/" + name);
                }
                if (inc == null) {
                    throw new IOException("Missing vanilla shader include: minecraft:" + name);
                }
                m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(inc));
            } while (m.find());
            m.appendTail(sb);
            out = sb.toString();
        }
        return out;
    }

    private static void testTerrainShaderHooksCompositionAndCompile() throws Exception {
        // 1. Bundled Bloodstream v2 GLSL sources exist in marrow-agent-core.jar.
        java.util.Map<String, String> bsSrc = TerrainShaderHooks.loadBundledBloodstreamSources();
        check(bsSrc.size() == 8 && bsSrc.containsKey("shadow_cutout.frag"),
            "all 8 bundled Bloodstream terrain shaders loaded (including shadow_cutout.frag)");

        // 2. Zero-mod fast path is byte-identical (same reference).
        String sampleVsh = "void main() {\n    VertexData vertexData = decodeVertex(TerrainVertexBuffer, BufferStartOffsets, gl_VertexIndex);\n}\n";
        String sampleFsh = "void main() {\n    vec4 color = vec4(1.0);\n    #ifdef ALPHA_CUTOUT\n    if (color.a < 0.5) discard;\n    #endif\n}\n";
        TerrainShaderHooks.Plan empty = TerrainShaderHooks.buildPlan(List.of(), List.of(), 8, null, null);
        check(empty == TerrainShaderHooks.Plan.EMPTY && empty.generation() == 0L && empty.isEmpty(), "0 hooks -> Plan.EMPTY");
        check(TerrainShaderHooks.composeVanillaVertex(sampleVsh, empty) == sampleVsh, "0 hooks vsh same ref");
        check(TerrainShaderHooks.composeVanillaFragment(sampleFsh, empty) == sampleFsh, "0 hooks fsh same ref");
        check(!TerrainShaderHooks.compileBloodstreamShaders(empty, bsSrc, (l, s, g) -> {
            throw new AssertionError("must not compile on empty plan");
        }).hasOverrides(), "0 hooks skips Bloodstream compile");

        // 3. Vertex-only 1-mod plan leaves fragment shader untouched and skips normal helper when unused.
        String simpleVsh = """
            void marrow_terrain_vertex(inout MarrowTerrainVertex v) {
                if ((v.matBits & 0x80000000u) != 0u && !v.isShadow) {
                    v.localPos.y += 0.01 * sin(v.gameTime);
                }
            }
            """;
        TerrainShaderHooks.Plan vOnly = TerrainShaderHooks.buildPlan(
            List.of(new TerrainShaderHooks.RawHook("breeze", simpleVsh, null)), List.of("breeze"), 8, null, null);
        check(vOnly.hasVertexHooks() && !vOnly.hasFragmentHooks() && !vOnly.needsNormal() && vOnly.bindGroupLayout() == null,
            "vertex-only plan metadata");
        String vOnlyOut = TerrainShaderHooks.composeVanillaVertex(sampleVsh, vOnly);
        check(!vOnlyOut.contains("marrowThLocalPos") && !vOnlyOut.contains("marrowThComputeNormal"),
            "vertex-only omits extra varyings and normal helper");
        check(TerrainShaderHooks.composeVanillaFragment(sampleFsh, vOnly) == sampleFsh,
            "vertex-only leaves fsh byte-identical");

        // 4. Multi-mod deterministic topological order, symbol isolation, shared VS/FS slot, and macro #undef.
        String ventoVsh = """
            #define SCALE 2.0
            const uint MAT_LEAVES = 7u;
            const int N_TAPS = 2;
            struct Sample { vec4 val; };
            // @marrow bind 0 ubo
            layout(std140) uniform Params {
                vec4 windDirSpeed;
                Sample taps[N_TAPS];
            } params;
            // @marrow bind 1 sampler2D
            uniform sampler2D uWind;
            // @marrow bind 2 sampler2D
            uniform sampler2D uBend;
            float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
            #define CALL_HASH(q) hash(q)
            void marrow_terrain_vertex(inout MarrowTerrainVertex v) {
                if ((v.matBits & 0x80000000u) == 0u) return;
                uint cls = v.matBits & 0x1Fu;
                vec3 baked = v.localPos - v.blockOffsetPos;
                vec3 rel = v.localPos + vec3(v.chunkPos - v.cameraBlockPos) + v.cameraOffset;
                vec2 w = textureLod(uWind, rel.xz * 0.0625 + 0.5, 0.0).xy;
                vec2 b = textureLod(uBend, baked.xz, 0.0).xy;
                float h = CALL_HASH(vec2(float(v.cornerId), float(v.auxBits & 0xFFu)));
                float amp = (cls == MAT_LEAVES ? 0.05 : 0.1) * SCALE * params.windDirSpeed.w;
                v.localPos.xz += (w + b + params.taps[0].val.xy) * amp * (0.5 + 0.5 * h);
                v.normal = normalize(v.normal + vec3(w.x * 0.1, 0.0, w.y * 0.1));
                v.replaceWave = true;
            }
            """;
        String ventoFsh = """
            #define SCALE 0.9
            const uint MAT_LEAVES = 7u;
            // @marrow bind 0 ubo
            layout(std140) uniform Params {
                vec4 windDirSpeed;
                vec4 taps[2];
            } params;
            float hash(vec2 p) { return fract(p.x * 0.31 + p.y * 0.17); }
            void marrow_terrain_fragment(inout MarrowTerrainFrag f) {
                if ((f.matBits & 0x1Fu) == MAT_LEAVES) {
                    f.color.rgb *= mix(1.0, SCALE, clamp(params.windDirSpeed.w * hash(f.uv0), 0.0, 1.0));
                }
            }
            """;
        String frostVsh = """
            #define SCALE 0.5
            const uint MAT_LEAVES = 7u;
            struct Sample { vec4 val; };
            // @marrow bind 0 ubo
            layout(std140) uniform Params { vec4 snow; } params;
            float hash(vec2 p) { return fract(p.x + p.y); }
            void marrow_terrain_vertex(inout MarrowTerrainVertex v) {
                if ((v.matBits & 0x1Fu) == MAT_LEAVES) {
                    v.localPos.y -= params.snow.x * SCALE * 0.02 * hash(v.localPos.xz);
                }
            }
            """;
        String frostFsh = """
            // @marrow bind 0 ubo
            layout(std140) uniform Params { vec4 snow; } params;
            // @marrow bind 1 sampler2D
            uniform sampler2D uMask;
            float hash(vec2 p) { return fract(p.x * 1.7 + p.y); }
            void marrow_terrain_fragment(inout MarrowTerrainFrag f) {
                float m = texture(uMask, f.localPos.xz * 0.0625).r * params.snow.x;
                if (f.normal.y > 0.5 && m > 0.01) {
                    f.color.rgb = mix(f.color.rgb, vec3(0.95), clamp(m + hash(f.blockOffsetPos.xz) * 0.05, 0.0, 1.0));
                }
                if (f.isCutout && f.auxBits == 0xFFFFu && m > 0.99) {
                    f.discardFrag = true;
                }
            }
            """;
        String zetaVsh = """
            void marrow_terrain_vertex(inout MarrowTerrainVertex v) {
                v.color.rgb *= 1.0;
            }
            """;

        // 5. Parser fail-closed rejections (each bad snippet dropped, valid ones kept).
        String[] badSnippets = {
            "#version 450\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "#extension GL_ARB_gpu_shader5 : enable\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "#include <minecraft:globals.glsl>\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "uniform sampler2D stray;\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "layout(location = 9) in vec3 bad;\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "void main() {}\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "void helper() {}",
            "void marrow_terrain_fragment(inout MarrowTerrainFrag f) {}",
            "void marrow_terrain_uv(inout MarrowTerrainUv u) {}",
            "// @marrow bind 4 ubo\nlayout(std140) uniform P { vec4 a; } p;\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "// @marrow bind 0 sampler3D\nuniform sampler2D s;\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "// @marrow bind 0 ubo\nlayout(std140) uniform P { vec4 a; };\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "// @marrow bind 0 sampler2D\nuniform sampler2D a;\n// @marrow bind 0 sampler2D\nuniform sampler2D b;\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "#ifdef FOO\n// @marrow bind 0 sampler2D\nuniform sampler2D a;\n#endif\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "#ifdef FOO\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "#define ALPHA_CUTOUT 0.1\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "#undef ALPHA_CUTOUT\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "void marrow_terrain_vertex(inout MarrowTerrainVertex v) { gl_Position = vec4(0.0); }",
            "void marrow_terrain_vertex(inout MarrowTerrainVertex v) { discard; }",
        };
        for (int i = 0; i < badSnippets.length; i++) {
            List<TerrainShaderHooks.Diagnostic> ds = new ArrayList<>();
            TerrainShaderHooks.Plan bp = TerrainShaderHooks.buildPlan(
                List.of(new TerrainShaderHooks.RawHook("bad" + i, badSnippets[i], null)),
                List.of(), 8, null, ds::add);
            check(bp.isEmpty() && ds.size() == 1 && ds.get(0).modId().equals("bad" + i)
                && ds.get(0).path().contains("terrain_hook.vsh"), "rejected bad snippet #" + i);
        }

        // Cross-stage binding kind mismatch drops only the conflicting .fsh.
        List<TerrainShaderHooks.Diagnostic> mmDiags = new ArrayList<>();
        TerrainShaderHooks.Plan mmPlan = TerrainShaderHooks.buildPlan(
            List.of(new TerrainShaderHooks.RawHook(
                "mismatch",
                "// @marrow bind 0 ubo\nlayout(std140) uniform P { vec4 a; } p;\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) { v.localPos += p.a.xyz; }",
                "// @marrow bind 0 sampler2D\nuniform sampler2D s;\nvoid marrow_terrain_fragment(inout MarrowTerrainFrag f) { f.color *= texture(s, f.uv0); }"
            )), List.of(), 8, null, mmDiags::add);
        check(mmPlan.hasVertexHooks() && !mmPlan.hasFragmentHooks() && mmPlan.bindings().size() == 1 && mmDiags.size() == 1,
            "cross-stage kind mismatch drops only conflicting fsh");

        // Metal budget (4 slots): vento (3) + frost.vsh (1) = 4 accepted, frost.fsh (+1 = 5) dropped, zeta (0) kept!
        List<TerrainShaderHooks.Diagnostic> metalDiags = new ArrayList<>();
        TerrainShaderHooks.Plan metalPlan = TerrainShaderHooks.buildPlan(
            List.of(
                new TerrainShaderHooks.RawHook("zeta", zetaVsh, null),
                new TerrainShaderHooks.RawHook("frost", frostVsh, frostFsh),
                new TerrainShaderHooks.RawHook("vento", ventoVsh, ventoFsh)
            ),
            List.of("vento", "frost"), TerrainShaderHooks.MAX_METAL_GLOBAL_BINDINGS, null, metalDiags::add);
        check(metalPlan.bindings().size() == 4, "Metal plan caps at 4 global bindings");
        check(metalPlan.vertexHooks().size() == 3 && metalPlan.fragmentHooks().size() == 1,
            "Metal plan keeps vento(v+f), frost(v), zeta(v) and drops over-budget frost(f)");
        check(metalDiags.size() == 1 && "frost".equals(metalDiags.get(0).modId())
            && metalDiags.get(0).message().contains("4"), "Metal budget diagnostic names frost and 4");

        // Non-discarding fragment hook preserves early_fragment_tests on Bloodstream solid and vanilla.
        check(!metalPlan.fragMayDiscard(), "vento fsh does not discard");
        check(TerrainShaderHooks.composeBloodstreamGbufFragment(bsSrc, metalPlan, false)
            .contains("layout(early_fragment_tests) in;"), "non-discarding fsh keeps BS early-Z");

        // Full 8-slot plan (with real glslc validator when available, plus 2 intentionally broken snippets).
        Path glslc = findShaderTool("glslc");
        Path spirvVal = findShaderTool("spirv-val");
        Path spirvCross = findShaderTool("spirv-cross");
        Path tmp = Files.createTempDirectory("marrow-th-test-");
        try {
            TerrainShaderHooks.SnippetValidator validator = null;
            if (glslc != null && spirvVal != null) {
                int[] seq = {0};
                validator = (label, stage, glsl, is450) -> {
                    int id = seq[0]++;
                    String ext = stage == com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX ? ".vert" : ".frag";
                    Path sf = tmp.resolve("val_" + id + ext);
                    Path spv = tmp.resolve("val_" + id + ".spv");
                    try {
                        Files.writeString(sf, glsl, StandardCharsets.UTF_8);
                        List<String> cmd = new ArrayList<>();
                        cmd.add(glslc.toString());
                        cmd.add(is450 ? "--target-env=vulkan1.0" : "--target-env=vulkan1.2");
                        if (!is450) cmd.add("-fauto-bind-uniforms");
                        cmd.add(is450 ? "-O" : "-O0");
                        cmd.add(sf.toString());
                        cmd.add("-o");
                        cmd.add(spv.toString());
                        Process pr = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                        String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                        if (pr.waitFor() != 0) {
                            throw new com.mojang.renderpearl.util.ShaderCompileException(out.trim());
                        }
                        Process vp = new ProcessBuilder(spirvVal.toString(), "--target-env",
                            is450 ? "vulkan1.0" : "vulkan1.2", spv.toString()).redirectErrorStream(true).start();
                        String vout = new String(vp.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                        if (vp.waitFor() != 0) {
                            throw new com.mojang.renderpearl.util.ShaderCompileException(vout.trim());
                        }
                    } catch (IOException | InterruptedException ex) {
                        throw new com.mojang.renderpearl.util.ShaderCompileException(ex.getMessage());
                    }
                };
            }

            List<TerrainShaderHooks.RawHook> raw = new ArrayList<>(List.of(
                new TerrainShaderHooks.RawHook("zeta", zetaVsh, null),
                new TerrainShaderHooks.RawHook("frost", frostVsh, frostFsh),
                new TerrainShaderHooks.RawHook("vento", ventoVsh, ventoFsh)
            ));
            if (validator != null) {
                // Broken syntax + tentative binding slot (must NOT leak slot!) and vanilla-only global reference.
                raw.add(new TerrainShaderHooks.RawHook("broken",
                    "// @marrow bind 0 ubo\nlayout(std140) uniform B { vec4 x; } b;\nvoid marrow_terrain_vertex(inout MarrowTerrainVertex v) { v.localPos += undefinedSymbol; }",
                    null));
                raw.add(new TerrainShaderHooks.RawHook("leaky",
                    "void marrow_terrain_vertex(inout MarrowTerrainVertex v) { v.localPos.x += GameTime; }",
                    null));
            }
            List<TerrainShaderHooks.Diagnostic> diags = new ArrayList<>();
            TerrainShaderHooks.Plan plan = TerrainShaderHooks.buildPlan(
                raw, List.of("vento", "broken", "frost", "leaky"), TerrainShaderHooks.MAX_GLOBAL_BINDINGS, validator, diags::add);
            check(plan.vertexHooks().size() == 3, "3 valid vertex hooks kept");
            check(plan.vertexHooks().get(0).modId().equals("vento")
                && plan.vertexHooks().get(1).modId().equals("frost")
                && plan.vertexHooks().get(2).modId().equals("zeta"),
                "deterministic topological order vento -> frost -> zeta");
            check(plan.fragmentHooks().size() == 2
                && plan.fragmentHooks().get(0).modId().equals("vento")
                && plan.fragmentHooks().get(1).modId().equals("frost"),
                "fragment hooks ordered vento -> frost");
            check(plan.bindings().size() == 5, "5 global bindings (vento 0..2 shared, frost 3..4; broken slot not leaked)");
            check(plan.bindings().get(0).bloodstreamBinding() == 4
                && plan.bindings().get(4).bloodstreamBinding() == 8, "Bloodstream bindings assigned 4..8");
            check(plan.needsNormal() && plan.fragMayDiscard(), "plan detects normal + discardFrag");
            if (validator != null) {
                check(diags.size() == 2
                    && diags.stream().anyMatch(d -> "broken".equals(d.modId()))
                    && diags.stream().anyMatch(d -> "leaky".equals(d.modId())),
                    "broken and vanilla-global-leaking snippets rejected with diagnostics");
            }

            // Verify extendBindGroupLayouts and fallbackShaderSource (non-recursive).
            plan.baseVsh = sampleVsh;
            plan.baseFsh = sampleFsh;
            String composedSampleVsh = TerrainShaderHooks.composeVanillaVertex(sampleVsh, plan);
            String composedSampleFsh = TerrainShaderHooks.composeVanillaFragment(sampleFsh, plan);
            check(composedSampleFsh.contains(TerrainShaderHooks.NO_EARLY_Z_MARKER), "discarding fsh marks NO_EARLY_Z");
            check(TerrainShaderHooks.extractGeneration(composedSampleVsh) == plan.generation(), "generation marker extracted");
            ClassLoader rcl = RenderpearlWorldBridgeTest.class.getClassLoader();
            boolean hasNettyCodec = rcl.getResource("io/netty/handler/codec/EncoderException.class") != null
                && rcl.getResource("com/mojang/util/UndashedUuid.class") != null;
            if (hasNettyCodec) {
            var terrainPipe = com.mojang.blaze3d.pipeline.RenderPipeline.builder()
                .withLocation("pipeline/test_terrain")
                .withVertexShader("core/terrain")
                .withFragmentShader("core/terrain")
                .withPrimitiveTopology(com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS)
                .build();
            var otherPipe = com.mojang.blaze3d.pipeline.RenderPipeline.builder()
                .withLocation("pipeline/test_other")
                .withVertexShader("core/position")
                .withFragmentShader("core/position")
                .withPrimitiveTopology(com.mojang.renderpearl.api.pipeline.PrimitiveTopology.TRIANGLES)
                .build();
            var ss = new com.mojang.blaze3d.pipeline.ShaderSource() {
                @Override public String getShader(net.minecraft.resources.Identifier id, com.mojang.renderpearl.api.pipeline.ShaderType t) {
                    if ("core/terrain".equals(id.getPath())) {
                        return t == com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX ? composedSampleVsh : composedSampleFsh;
                    }
                    return null;
                }
                @Override public CachedIncludeSource getInclude(net.minecraft.resources.Identifier id) { return null; }
                @Override public void close() {}
            };
            try {
                TerrainShaderHooks.installPlanForTest(plan);
                List<com.mojang.renderpearl.api.pipeline.BindGroupLayout> baseLayouts = List.of();
                check(TerrainShaderHooks.extendBindGroupLayouts(baseLayouts, otherPipe, ss) == baseLayouts,
                    "non-terrain pipeline layouts untouched");
                var ext = TerrainShaderHooks.extendBindGroupLayouts(baseLayouts, terrainPipe, ss);
                check(ext.size() == 1 && ext.get(0).uniforms().size() == 5,
                    "terrain pipeline receives 5-uniform BindGroupLayout");
                var fb = TerrainShaderHooks.fallbackShaderSource(terrainPipe, ss);
                check(fb != null
                    && sampleVsh.equals(fb.getShader(net.minecraft.resources.Identifier.withDefaultNamespace("core/terrain"),
                        com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX))
                    && sampleFsh.equals(fb.getShader(net.minecraft.resources.Identifier.withDefaultNamespace("core/terrain"),
                        com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT)),
                    "fallbackShaderSource serves unhooked base vsh/fsh");
                check(TerrainShaderHooks.fallbackShaderSource(terrainPipe, fb) == null,
                    "fallbackShaderSource does not recurse");
                check(TerrainShaderHooks.extendBindGroupLayouts(baseLayouts, terrainPipe, fb) == baseLayouts,
                    "fallbackShaderSource does not extend BindGroupLayouts");
            } finally {
                TerrainShaderHooks.installPlanForTest(TerrainShaderHooks.Plan.EMPTY);
            }
            } else {
                System.out.println("[RenderpearlWorldBridgeTest] NOTE: skipped RenderPipeline/Identifier sub-check (compile-only MARROW_MC264_CP)");
            }

            // Verify Bloodstream per-snippet fail-closed fallback.
            String frostEntry = plan.vertexHooks().get(1).entryFn();
            byte[] dummySpv = new byte[20];
            var bcPartial = TerrainShaderHooks.compileBloodstreamShaders(plan, bsSrc, (label, stage, glsl) -> {
                if (glsl.contains(frostEntry)) {
                    throw new com.mojang.renderpearl.util.ShaderCompileException("simulated frost failure");
                }
                return dummySpv;
            });
            check(bcPartial.hasOverrides() && bcPartial.effectivePlan().vertexHooks().size() == 2
                && bcPartial.effectivePlan().fragmentHooks().size() == 2
                && bcPartial.diagnostics().size() == 1
                && "frost".equals(bcPartial.diagnostics().get(0).modId()),
                "Bloodstream fallback drops only failing frost vertex snippet");
            var bcNone = TerrainShaderHooks.compileBloodstreamShaders(plan, bsSrc, (label, stage, glsl) -> {
                throw new com.mojang.renderpearl.util.ShaderCompileException("all fail");
            });
            check(!bcNone.hasOverrides() && !bcNone.diagnostics().isEmpty(),
                "Bloodstream fallback returns empty when all snippets fail");

            // 5b. Exercise real lwjgl-shaderc defaultValidator() and BloodstreamShaderc when natives are on the classpath.
            if ("1".equals(System.getenv("MARROW_TEST_SHADERC_NATIVE"))) {
                List<TerrainShaderHooks.Diagnostic> natDiags = new ArrayList<>();
                TerrainShaderHooks.Plan natPlan = TerrainShaderHooks.buildPlan(
                    raw, List.of("vento", "broken", "frost", "leaky"),
                    TerrainShaderHooks.MAX_GLOBAL_BINDINGS, TerrainShaderHooks.defaultValidator(), natDiags::add);
                check(natPlan.vertexHooks().size() == 3 && natPlan.fragmentHooks().size() == 2 && natPlan.bindings().size() == 5,
                    "lwjgl-shaderc defaultValidator accepts 3 vert + 2 frag hooks and rejects broken/leaky");
                Path spvCache = tmp.resolve("bs-cache");
                var natBc = TerrainShaderHooks.compileBloodstreamShaders(natPlan, spvCache);
                check(natBc.hasOverrides() && natBc.diagnostics().isEmpty()
                    && natBc.gbufVertSpv() != null && natBc.gbufSolidFragSpv() != null
                    && natBc.gbufCutoutFragSpv() != null && natBc.shadowSolidVertSpv() != null
                    && natBc.shadowCutoutVertSpv() != null && natBc.shadowCutoutFragSpv() == null,
                    "lwjgl-shaderc BloodstreamShaderc compiles + SPV-validates all 5 hooked BS shaders (no UV -> no shadow frag): " + natBc.diagnostics());
                checkSpirvHeader(natBc.gbufVertSpv(), "natBc.gbufVertSpv");
                checkSpirvHeader(natBc.gbufSolidFragSpv(), "natBc.gbufSolidFragSpv");
                checkSpirvHeader(natBc.gbufCutoutFragSpv(), "natBc.gbufCutoutFragSpv");
                checkSpirvHeader(natBc.shadowSolidVertSpv(), "natBc.shadowSolidVertSpv");
                checkSpirvHeader(natBc.shadowCutoutVertSpv(), "natBc.shadowCutoutVertSpv");
                // Second call hits SHA-256 disk cache cleanly.
                var natBc2 = TerrainShaderHooks.compileBloodstreamShaders(natPlan, spvCache);
                check(natBc2.hasOverrides() && natBc2.gbufVertSpv().length == natBc.gbufVertSpv().length,
                    "BloodstreamShaderc disk cache hit returns matching SPIR-V");
                System.out.println("[RenderpearlWorldBridgeTest] lwjgl-shaderc native defaultValidator + 5 BS shaders OK");
            }

            // 6. Real glslc + spirv-val + spirv-cross MSL 3.0 + reflection for vanilla, TerrainShaderAccel, and Bloodstream v2.
            if (glslc == null || spirvVal == null || spirvCross == null) {
                if ("1".equals(System.getenv("MARROW_REQUIRE_GLSLC"))) {
                    throw new AssertionError("FAIL: MARROW_REQUIRE_GLSLC=1 but glslc/spirv-val/spirv-cross missing");
                }
                System.out.println("[RenderpearlWorldBridgeTest] NOTE: glslc/spirv-val/spirv-cross not found; skipped terrain hook SPIR-V/MSL compile");
                return;
            }

            // 6a. All 5 Bloodstream v2 composed shaders (Vulkan 1.0 + MSL 3.0 + reflection).
            String bsGv = TerrainShaderHooks.composeBloodstreamGbufVertex(bsSrc, plan);
            String bsGs = TerrainShaderHooks.composeBloodstreamGbufFragment(bsSrc, plan, false);
            String bsGc = TerrainShaderHooks.composeBloodstreamGbufFragment(bsSrc, plan, true);
            String bsSs = TerrainShaderHooks.composeBloodstreamShadowSolidVertex(bsSrc, plan);
            String bsSc = TerrainShaderHooks.composeBloodstreamShadowCutoutVertex(bsSrc, plan);
            check(!bsGs.contains("layout(early_fragment_tests) in;"), "discarding fsh strips BS solid early-Z");
            String[][] bsCases = {
                {"bs_gbuf", ".vert", bsGv},
                {"bs_gbuf_solid", ".frag", bsGs},
                {"bs_gbuf_cutout", ".frag", bsGc},
                {"bs_shadow_solid", ".vert", bsSs},
                {"bs_shadow_cutout", ".vert", bsSc},
            };
            for (String[] c : bsCases) {
                Path sf = tmp.resolve(c[0] + c[1]);
                Path spv = tmp.resolve(c[0] + ".spv");
                Path msl = tmp.resolve(c[0] + ".metal");
                Path json = tmp.resolve(c[0] + ".json");
                Files.writeString(sf, c[2], StandardCharsets.UTF_8);
                runTool(List.of(glslc.toString(), "--target-env=vulkan1.0", "-O", "-Werror", sf.toString(), "-o", spv.toString()),
                    "glslc " + c[0]);
                runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.0", spv.toString()),
                    "spirv-val " + c[0]);
                List<String> mslCmd = new ArrayList<>(List.of(
                    spirvCross.toString(), spv.toString(), "--msl", "--msl-version", "30000",
                    "--msl-decoration-binding", "--msl-texture-buffer-native"));
                if (".vert".equals(c[1])) mslCmd.add("--flip-vert-y");
                mslCmd.add("--output");
                mslCmd.add(msl.toString());
                runTool(mslCmd, "spirv-cross MSL 3.0 " + c[0]);
                runTool(List.of(spirvCross.toString(), spv.toString(), "--reflect", "--output", json.toString()),
                    "spirv-cross reflect " + c[0]);
                var root = com.google.gson.JsonParser.parseString(Files.readString(json, StandardCharsets.UTF_8)).getAsJsonObject();
                for (String cat : new String[] {"ubos", "textures"}) {
                    if (!root.has(cat)) continue;
                    for (var el : root.getAsJsonArray(cat)) {
                        var obj = el.getAsJsonObject();
                        int set = obj.get("set").getAsInt();
                        int b = obj.get("binding").getAsInt();
                        check(set == 0 && b >= 0 && b <= 15, c[0] + " descriptor set=" + set + " binding=" + b + " in 0..15");
                    }
                }
            }

            // 6b. Real vanilla 26.4.1 core/terrain.{vsh,fsh} (raw AND TerrainShaderAccel compact+MVP+fast-sampling).
            String rawVsh = readClasspathUtf8("/assets/minecraft/shaders/core/terrain.vsh");
            String rawFsh = readClasspathUtf8("/assets/minecraft/shaders/core/terrain.fsh");
            String rawSamp = readClasspathUtf8("/assets/minecraft/shaders/include/texture_sampling.glsl");
            if (rawVsh != null && rawFsh != null && rawSamp != null) {
                String accelVsh = TerrainShaderAccel.rewriteTerrainVertex(rawVsh, true, true);
                String accelFsh = TerrainShaderAccel.rewriteTerrainFragment(rawFsh);
                String accelSamp = TerrainShaderAccel.rewriteTextureSampling(rawSamp);
                check(accelVsh.contains(TerrainShaderAccel.COMPACT_QUAD_MARKER)
                    && accelVsh.contains(TerrainShaderAccel.TERRAIN_MVP_MARKER), "TerrainShaderAccel markers active");

                String compRawV = TerrainShaderHooks.composeVanillaVertex(rawVsh, plan);
                String compRawF = TerrainShaderHooks.composeVanillaFragment(rawFsh, plan);
                String compAccV = TerrainShaderHooks.composeVanillaVertex(accelVsh, plan);
                String compAccF = TerrainShaderHooks.composeVanillaFragment(accelFsh, plan);
                check(compAccV.contains(TerrainShaderAccel.COMPACT_QUAD_MARKER)
                    && compAccV.contains(TerrainShaderAccel.TERRAIN_MVP_MARKER)
                    && compAccV.contains("gl_Position = ModelViewMat * vec4(pos, 1.0);"),
                    "composed accel vsh preserves compact quad and pre-multiplied MVP");

                // Early-Z skipped on discarding fragment hook, injected on non-discarding fragment hook.
                var vkInfo = new com.mojang.renderpearl.api.device.DeviceInfo(
                    "test", "test", "test", true, "Vulkan", 1f, null, null, java.util.Set.of(), null, null);
                String noEz = TerrainShaderAccel.transformBeforeCompile(
                    compAccF, com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT,
                    net.minecraft.client.renderer.ShaderDefines.EMPTY, vkInfo);
                check(!noEz.contains("early_fragment_tests"), "NO_EARLY_Z suppresses early_fragment_tests");
                String compMetalAccF = TerrainShaderHooks.composeVanillaFragment(accelFsh, metalPlan);
                String yesEz = TerrainShaderAccel.transformBeforeCompile(
                    compMetalAccF, com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT,
                    net.minecraft.client.renderer.ShaderDefines.EMPTY, vkInfo);
                check(yesEz.contains("early_fragment_tests"), "non-discarding fsh keeps early_fragment_tests");

                String[][] variants = {
                    {"raw_md_solid", "raw", "-DMULTIDRAW_TERRAIN"},
                    {"raw_sep_cutout_fog", "raw", "-DALPHA_CUTOUT=0.5", "-DIMPROVED_FOG", "-DCLOUDS_IN_FOG", "-DCHECK_WATER_MASK"},
                    {"acc_md_solid", "acc", "-DMULTIDRAW_TERRAIN"},
                    {"acc_md_cutout", "acc", "-DMULTIDRAW_TERRAIN", "-DALPHA_CUTOUT=0.5", "-DIMPROVED_FOG"},
                    {"acc_md_oit_alpha", "acc", "-DMULTIDRAW_TERRAIN", "-DOIT_ALPHA_ONLY"},
                    {"metal_worst_case", "metal", "-DALPHA_CUTOUT=0.5", "-DIMPROVED_FOG", "-DCLOUDS_IN_FOG", "-DCHECK_WATER_MASK"},
                };
                for (String[] vr : variants) {
                    String tag = vr[0];
                    String mode = vr[1];
                    java.util.Map<String, String> incOv = "acc".equals(mode)
                        ? java.util.Map.of("texture_sampling.glsl", accelSamp) : java.util.Map.of();
                    String vsText = inlineMinecraftIncludes(
                        "acc".equals(mode) ? compAccV
                            : ("metal".equals(mode) ? TerrainShaderHooks.composeVanillaVertex(rawVsh, metalPlan) : compRawV),
                        incOv);
                    String fsText = inlineMinecraftIncludes(
                        "acc".equals(mode) ? compAccF
                            : ("metal".equals(mode) ? TerrainShaderHooks.composeVanillaFragment(rawFsh, metalPlan) : compRawF),
                        incOv);
                    java.util.Set<String> uniqueDesc = new java.util.HashSet<>();
                    for (int st = 0; st < 2; st++) {
                        String ext = st == 0 ? ".vert" : ".frag";
                        Path sf = tmp.resolve(tag + ext);
                        Path spv = tmp.resolve(tag + ext + ".spv");
                        Path msl = tmp.resolve(tag + ext + ".metal");
                        Path json = tmp.resolve(tag + ext + ".json");
                        Files.writeString(sf, st == 0 ? vsText : fsText, StandardCharsets.UTF_8);
                        List<String> cmd = new ArrayList<>(List.of(
                            glslc.toString(), "--target-env=vulkan1.2", "-fauto-bind-uniforms", "-g", "-O0",
                            "-DPER_FACE_INCREMENT=2", "-DPER_BAKED_FACE_INCREMENT=8", "-DPER_BAKED_FACE_VERTEX_INCREMENT=2"));
                        for (int di = 2; di < vr.length; di++) cmd.add(vr[di]);
                        cmd.add(sf.toString());
                        cmd.add("-o");
                        cmd.add(spv.toString());
                        runTool(cmd, "glslc " + tag + ext);
                        runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.2", spv.toString()),
                            "spirv-val " + tag + ext);
                        List<String> mslCmd = new ArrayList<>(List.of(
                            spirvCross.toString(), spv.toString(), "--msl", "--msl-version", "30000",
                            "--msl-decoration-binding", "--msl-texture-buffer-native"));
                        if (st == 0) mslCmd.add("--flip-vert-y");
                        mslCmd.add("--output");
                        mslCmd.add(msl.toString());
                        runTool(mslCmd, "spirv-cross MSL 3.0 " + tag + ext);
                        runTool(List.of(spirvCross.toString(), spv.toString(), "--reflect", "--output", json.toString()),
                            "spirv-cross reflect " + tag + ext);
                        var root = com.google.gson.JsonParser.parseString(Files.readString(json, StandardCharsets.UTF_8)).getAsJsonObject();
                        for (String cat : new String[] {"ubos", "textures"}) {
                            if (!root.has(cat)) continue;
                            for (var el : root.getAsJsonArray(cat)) {
                                uniqueDesc.add(el.getAsJsonObject().get("name").getAsString());
                            }
                        }
                    }
                    check(uniqueDesc.contains("MarrowTerrainB0") && uniqueDesc.contains("MarrowTerrainB1"),
                        tag + " reflects MarrowTerrainB0/B1 by block/sampler name");
                    if ("metal".equals(mode)) {
                        check(uniqueDesc.size() <= 16,
                            "Metal worst-case vanilla terrain stays <= 16 descriptors (got " + uniqueDesc.size() + ": " + uniqueDesc + ")");
                    }
                }
            }
        } finally {
            try (var walk = Files.walk(tmp)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> {
                    try { Files.deleteIfExists(f); } catch (IOException ignored) {}
                });
            }
        }
    }

    private static byte[] spvWords(int... words) {
        ByteBuffer bb = ByteBuffer.allocate(words.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int w : words) bb.putInt(w);
        return bb.array();
    }

    private static int spvOp(int op, int wc) {
        return (wc << 16) | (op & 0xFFFF);
    }

    private static void testPostPassReadsSceneColor() throws IOException, InterruptedException {
        int uboRt = org.lwjgl.util.spvc.Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER;
        int imgRt = org.lwjgl.util.spvc.Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE;
        int dim2d = org.lwjgl.util.spvc.Spv.SpvDim2D;
        int magic = org.lwjgl.util.spvc.Spv.SpvMagicNumber;
        int opDec = org.lwjgl.util.spvc.Spv.SpvOpDecorate;
        int opGrp = org.lwjgl.util.spvc.Spv.SpvOpGroupDecorate;
        int opFn = org.lwjgl.util.spvc.Spv.SpvOpFunction;
        int opFnEnd = org.lwjgl.util.spvc.Spv.SpvOpFunctionEnd;
        int opLabel = org.lwjgl.util.spvc.Spv.SpvOpLabel;
        int opRet = org.lwjgl.util.spvc.Spv.SpvOpReturn;
        int opLoad = org.lwjgl.util.spvc.Spv.SpvOpLoad;
        int opLine = org.lwjgl.util.spvc.Spv.SpvOpLine;
        int decBind = org.lwjgl.util.spvc.Spv.SpvDecorationBinding;
        int decSet = org.lwjgl.util.spvc.Spv.SpvDecorationDescriptorSet;

        var u1Refl = fakeRefl(List.of(fakeDesc(0, 0, uboRt, 0, 0), fakeDesc(0, 1, imgRt, dim2d, 0)), 0);
        var noU1Refl = fakeRefl(List.of(
            fakeDesc(0, 0, uboRt, 0, 0),
            fakeDesc(0, 2, imgRt, dim2d, 0),
            fakeDesc(0, 3, uboRt, 0, 0)
        ), 0);
        var set1Refl = fakeRefl(List.of(fakeDesc(1, 1, imgRt, dim2d, 0)), 0);
        var nullDescRefl = fakeRefl(null, 0);

        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(null), "null reflection is conservative true");
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(nullDescRefl), "null descriptors is conservative true");
        check(!RenderpearlBuiltinPipelines.postPassReadsSceneColor(fakeRefl(List.of(), 0)), "empty descriptors -> false");
        check(!RenderpearlBuiltinPipelines.postPassReadsSceneColor(noU1Refl), "u0+u2+u3 without u1 -> false");
        check(!RenderpearlBuiltinPipelines.postPassReadsSceneColor(set1Refl), "set 1 binding 1 -> false");
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl), "u1 reflected without spv bytes -> true");

        // Header-only and malformed SPIR-V remain conservative when reflection reports u1.
        byte[] hdrOnly = spvWords(magic, 0x0001_0000, 0, 16, 0);
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl, hdrOnly), "header-only spv -> true");
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl, new byte[12]), "short spv -> true");
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl,
            spvWords(magic, 0x0001_0000, 0, 16, 0, 0)), "zero word-count spv -> true");
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl,
            spvWords(magic, 0x0001_0000, 0, 16, 0,
                spvOp(opDec, 4), 10, decSet, 0,
                spvOp(opDec, 4), 10, decBind, 1,
                spvOp(opFn, 5), 2, 4, 0, 3)), "unterminated OpFunction -> true");
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl,
            spvWords(magic, 0x0001_0000, 0, 16, 0,
                spvOp(opGrp, 3), 9, 10,
                spvOp(opFn, 5), 2, 4, 0, 3,
                spvOp(opFnEnd, 1))), "OpGroupDecorate -> conservative true");
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl,
            spvWords(magic, 0x0001_0000, 0, 16, 0,
                spvOp(opDec, 4), 10, decBind, 1,
                spvOp(opDec, 4), 11, decBind, 1,
                spvOp(opFn, 5), 2, 4, 0, 3,
                spvOp(opFnEnd, 1))), "aliased binding 1 IDs -> conservative true");
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl,
            spvWords(magic, 0x0001_0000, 0, 16, 0,
                spvOp(opDec, 4), 10, decSet, 1,
                spvOp(opDec, 4), 10, decBind, 1,
                spvOp(opFn, 5), 2, 4, 0, 3,
                spvOp(opFnEnd, 1))), "only set 1 binding 1 found when refl reports (0,1) -> conservative true");

        // Declared u1 never referenced in any function body (ignoring OpLine literals).
        byte[] unusedSpv = spvWords(
            magic, 0x0001_0000, 0, 16, 0,
            spvOp(opDec, 4), 10, decSet, 0,
            spvOp(opDec, 4), 10, decBind, 1,
            spvOp(opFn, 5), 2, 4, 0, 3,
            spvOp(opLabel, 2), 5,
            spvOp(opLine, 4), 1, 10, 10,
            spvOp(opRet, 1),
            spvOp(opFnEnd, 1));
        check(!RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl, unusedSpv),
            "declared-but-unused u1 (with matching OpLine literal) -> false");

        // Declared u1 loaded in a function body.
        byte[] usedSpv = spvWords(
            magic, 0x0001_0000, 0, 16, 0,
            spvOp(opDec, 4), 10, decSet, 0,
            spvOp(opDec, 4), 10, decBind, 1,
            spvOp(opFn, 5), 2, 4, 0, 3,
            spvOp(opLabel, 2), 5,
            spvOp(opLoad, 4), 6, 7, 10,
            spvOp(opRet, 1),
            spvOp(opFnEnd, 1));
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl, usedSpv),
            "u1 referenced by OpLoad -> true");

        // Real built-in look_grade.frag reads u1.
        check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(
            u1Refl, RenderpearlBuiltinPipelines.lookGradeFragSpv()), "look_grade.frag reads u1");

        // Real glslc -O0 / -O checks when Vulkan SDK is installed.
        Path glslc = findShaderTool("glslc");
        if (glslc != null) {
            Path tmp = Files.createTempDirectory("marrow-post-u1-");
            try {
                byte[] unusedO0 = compileFragSpv(glslc, tmp, "unused_o0", false, """
                    #version 450
                    layout(set = 0, binding = 1) uniform sampler2D u1;
                    layout(location = 0) out vec4 o;
                    void main() { o = vec4(1.0, 0.0, 0.0, 0.5); }
                    """);
                byte[] unusedO = compileFragSpv(glslc, tmp, "unused_o", true, """
                    #version 450
                    layout(set = 0, binding = 1) uniform sampler2D u1;
                    layout(location = 0) out vec4 o;
                    void main() { o = vec4(1.0, 0.0, 0.0, 0.5); }
                    """);
                byte[] fetchO0 = compileFragSpv(glslc, tmp, "fetch_o0", false, """
                    #version 450
                    layout(set = 0, binding = 1) uniform sampler2D scene;
                    layout(location = 0) out vec4 o;
                    void main() { o = vec4(1.0 - texelFetch(scene, ivec2(gl_FragCoord.xy), 0).rgb, 1.0); }
                    """);
                byte[] sizeO0 = compileFragSpv(glslc, tmp, "size_o0", false, """
                    #version 450
                    layout(set = 0, binding = 1) uniform sampler2D scene;
                    layout(location = 0) out vec4 o;
                    void main() { o = vec4(vec2(textureSize(scene, 0)), 0.0, 1.0); }
                    """);
                byte[] helperO0 = compileFragSpv(glslc, tmp, "helper_o0", false, """
                    #version 450
                    layout(set = 0, binding = 1) uniform sampler2D scene;
                    layout(location = 0) in vec2 vUv;
                    layout(location = 0) out vec4 o;
                    vec4 sampleScene(vec2 uv) { return texture(scene, uv); }
                    void main() { o = sampleScene(vUv); }
                    """);
                check(!RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl, unusedO0),
                    "glslc -O0 unused u1 -> false");
                check(!RenderpearlBuiltinPipelines.postPassReadsSceneColor(noU1Refl, unusedO),
                    "glslc -O stripped u1 -> false");
                check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl, fetchO0),
                    "glslc -O0 texelFetch(u1) -> true");
                check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl, sizeO0),
                    "glslc -O0 textureSize(u1) -> true");
                check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(u1Refl, helperO0),
                    "glslc -O0 helper function sampling u1 -> true");
            } finally {
                try (var stream = Files.list(tmp)) {
                    for (Path fp : stream.toList()) Files.deleteIfExists(fp);
                }
                Files.deleteIfExists(tmp);
            }
        }
    }

    private static byte[] compileFragSpv(Path glslc, Path dir, String name, boolean opt, String src)
        throws IOException, InterruptedException {
        Path frag = dir.resolve(name + ".frag");
        Path spv = dir.resolve(name + ".spv");
        Files.writeString(frag, src, StandardCharsets.UTF_8);
        List<String> cmd = new ArrayList<>();
        cmd.add(glslc.toString());
        cmd.add("--target-env=vulkan1.0");
        if (opt) cmd.add("-O");
        cmd.add("-Werror");
        cmd.add(frag.toString());
        cmd.add("-o");
        cmd.add(spv.toString());
        runTool(cmd, "glslc " + name);
        return Files.readAllBytes(spv);
    }

    /** Minimal MRHI v1 stream builder for post-pass replay tests. */
    private static final class MrhiBuilder {
        private final ByteBuffer bb = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        private int count;

        MrhiBuilder() {
            bb.position(RenderpearlMrhiReplayer.HEADER_BYTES);
        }

        private void rec(int op, int plen) {
            bb.putShort((short) op).putShort((short) 0).putInt(plen);
            count++;
        }

        private void pad(int plen) {
            int rem = ((plen + 7) & ~7) - plen;
            for (int i = 0; i < rem; i++) bb.put((byte) 0);
        }

        MrhiBuilder beginColorPass(int w, int h, int loadOp, float clearR) {
            rec(RenderpearlMrhiReplayer.CMD_BEGIN_PASS, 72);
            bb.putInt(0).putInt(0).putInt(w).putInt(h);
            bb.putLong(0L).put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 1).putInt(0).putLong(0L);
            bb.putLong(RenderpearlWorldBridge.HANDLE_MAIN_COLOR)
                .put((byte) loadOp).put((byte) 0).putShort((short) 0).putInt(0)
                .putFloat(clearR).putFloat(0f).putFloat(0f).putFloat(1f);
            return this;
        }

        MrhiBuilder endPass() {
            rec(RenderpearlMrhiReplayer.CMD_END_PASS, 0);
            return this;
        }

        MrhiBuilder setPipeline(long handle) {
            rec(RenderpearlMrhiReplayer.CMD_SET_PIPELINE, 8);
            bb.putLong(handle);
            return this;
        }

        MrhiBuilder setUbo(int slot, long handle, long off, long len) {
            rec(RenderpearlMrhiReplayer.CMD_SET_UNIFORM_BUFFER, 32);
            bb.putInt(slot).putInt(0).putLong(handle).putLong(off).putLong(len);
            return this;
        }

        MrhiBuilder setTex(int slot, long viewHandle, long sampHandle) {
            rec(RenderpearlMrhiReplayer.CMD_SET_UNIFORM_TEXTURE, 24);
            bb.putInt(slot).putInt(0).putLong(viewHandle).putLong(sampHandle);
            return this;
        }

        MrhiBuilder push(byte[] bytes) {
            rec(RenderpearlMrhiReplayer.CMD_PUSH_CONSTANTS, bytes.length);
            bb.put(bytes);
            pad(bytes.length);
            return this;
        }

        MrhiBuilder viewport(int x, int y, int w, int h) {
            rec(RenderpearlMrhiReplayer.CMD_SET_VIEWPORT, 16);
            bb.putInt(x).putInt(y).putInt(w).putInt(h);
            return this;
        }

        MrhiBuilder enableScissor(int x, int y, int w, int h) {
            rec(RenderpearlMrhiReplayer.CMD_ENABLE_SCISSOR, 16);
            bb.putInt(x).putInt(y).putInt(w).putInt(h);
            return this;
        }

        MrhiBuilder disableScissor() {
            rec(RenderpearlMrhiReplayer.CMD_DISABLE_SCISSOR, 0);
            return this;
        }

        MrhiBuilder draw(int vc, int ic) {
            rec(RenderpearlMrhiReplayer.CMD_DRAW, 16);
            bb.putInt(vc).putInt(ic).putInt(0).putInt(0);
            return this;
        }

        MrhiBuilder setVbo(int slot, long handle, long off, long len) {
            rec(RenderpearlMrhiReplayer.CMD_SET_VERTEX_BUFFER, 32);
            bb.putInt(slot).putInt(0).putLong(handle).putLong(off).putLong(len);
            return this;
        }

        MrhiBuilder setIbo(long handle, int indexType) {
            rec(RenderpearlMrhiReplayer.CMD_SET_INDEX_BUFFER, 16);
            bb.putLong(handle).putInt(indexType).putInt(0);
            return this;
        }

        MrhiBuilder drawIndexed(int ic, int instCount, int firstIdx, int vertOff, int firstInst) {
            rec(RenderpearlMrhiReplayer.CMD_DRAW_INDEXED, 24);
            bb.putInt(ic).putInt(instCount).putInt(firstIdx).putInt(vertOff).putInt(firstInst).putInt(0);
            return this;
        }

        MrhiBuilder writeBuf(long handle, byte[] data) {
            return writeBufAt(handle, 0L, data);
        }

        MrhiBuilder writeBufAt(long handle, long off, byte[] data) {
            rec(RenderpearlMrhiReplayer.CMD_WRITE_BUFFER, 24 + data.length);
            bb.putLong(handle).putLong(off).putLong(data.length).put(data);
            pad(24 + data.length);
            return this;
        }

        MrhiBuilder postPass(long pipeHandle, boolean readsDepth) {
            setPipeline(pipeHandle);
            setUbo(0, RenderpearlWorldBridge.HANDLE_FRAME_UBO, 0L, RenderpearlWorldBridge.FRAME_UBO_BYTES);
            setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR);
            if (readsDepth) {
                setTex(2, RenderpearlWorldBridge.HANDLE_MAIN_DEPTH, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST);
            }
            return draw(3, 1);
        }

        MemorySegment build() {
            int total = bb.position();
            bb.putInt(0, RenderpearlMrhiReplayer.MRHI_MAGIC);
            bb.putShort(4, (short) RenderpearlMrhiReplayer.MRHI_VERSION);
            bb.putShort(6, (short) 0);
            bb.putInt(8, count);
            bb.putInt(12, total);
            byte[] out = new byte[total];
            System.arraycopy(bb.array(), 0, out, 0, total);
            return MemorySegment.ofArray(out);
        }
    }

    @FunctionalInterface
    private interface PixelOp {
        float apply(float dst, float sampledU1);
    }

    private static final class SimPipeline implements CompiledRenderPipeline {
        final String name;
        final boolean readsU1;
        final PixelOp op;
        boolean closed;

        SimPipeline(String name, boolean readsU1, PixelOp op) {
            this.name = name;
            this.readsU1 = readsU1;
            this.op = op;
        }

        @Override public boolean isClosed() { return closed; }
        @Override public void close() { closed = true; }
    }

    private static final class RecordedDraw {
        final int passIndex;
        final String pipeName;
        final java.util.Map<String, Object> uniforms;
        final java.util.Map<String, GpuSampler> samplers;
        final byte[] push;
        final String viewport;
        final String scissor;

        RecordedDraw(int passIndex, String pipeName, java.util.Map<String, Object> uniforms,
                     java.util.Map<String, GpuSampler> samplers,
                     byte[] push, String viewport, String scissor) {
            this.passIndex = passIndex;
            this.pipeName = pipeName;
            this.uniforms = uniforms;
            this.samplers = samplers;
            this.push = push;
            this.viewport = viewport;
            this.scissor = scissor;
        }
    }

    /**
     * Stateful fake GPU enforcing Vulkan/Metal 3 render-pass invariants and simulating a single
     * scalar pixel across {@code MAIN_COLOR}, {@code SCENE_COLOR_COPY}, and {@code OPAQUE_DEPTH_COPY}.
     */
    private static final class PostPassSimGpu {
        static final int RT_ALL_USAGE = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC
            | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;
        final List<String> events = new ArrayList<>();
        final List<RecordedDraw> draws = new ArrayList<>();
        final List<FakeTexture> sceneCopyTextures = new ArrayList<>();
        final List<FakeTexture> opaqueDepthCopyTextures = new ArrayList<>();
        final List<FakeTexture> allCreatedTextures = new ArrayList<>();
        final List<com.mojang.renderpearl.api.commands.RenderPassDescriptor> passDescs = new ArrayList<>();
        final java.util.Map<String, Object> lastPassUniforms = new java.util.HashMap<>();
        final java.util.Map<String, GpuSampler> lastPassSamplers = new java.util.HashMap<>();
        FakeTexture mainColorTex;
        FakeTextureView mainColorView;
        FakeTexture mainDepthTex;
        FakeTextureView mainDepthView;
        FakeTexture whiteTex;
        float mainPixel;
        float sceneCopyPixel = Float.NaN;
        float depthPixel = 0.75f;
        float opaqueDepthCopyPixel = Float.NaN;
        int copyCount;
        int depthCopyCount;
        int passCount;
        boolean inPass;
        boolean failNextDepthCopy;
        final CommandEncoder encoder;
        final com.mojang.renderpearl.api.device.GpuDevice device;

        PostPassSimGpu(int w, int h) {
            setTarget(w, h);
            ClassLoader cl = RenderpearlWorldBridgeTest.class.getClassLoader();
            CommandEncoder enc = (CommandEncoder) Proxy.newProxyInstance(
                cl, new Class<?>[] {CommandEncoder.class}, (p, m, a) -> {
                    String mn = m.getName();
                    if ("copyTextureToTexture".equals(mn)) {
                        check(!inPass, "copyTextureToTexture must never run inside an active RenderPass");
                        GpuTexture src = (GpuTexture) a[0];
                        GpuTexture dst = (GpuTexture) a[1];
                        check(!src.isClosed() && !dst.isClosed(), "copy src/dst must not be closed");
                        check((src.usage() & GpuTexture.USAGE_COPY_SRC) != 0, "copy src needs USAGE_COPY_SRC");
                        check((dst.usage() & GpuTexture.USAGE_COPY_DST) != 0, "copy dst needs USAGE_COPY_DST");
                        int cw = (Integer) a[7];
                        int ch = (Integer) a[8];
                        if ("marrow_opaque_depth_copy".equals(dst.getLabel())) {
                            check(src == mainDepthTex, "depth copy src must be MAIN_DEPTH, got " + src.getLabel());
                            check(dst.getFormat() == src.getFormat(), "depth copy format matches MAIN_DEPTH");
                            check((dst.usage() & GpuTexture.USAGE_TEXTURE_BINDING) != 0, "depth copy needs USAGE_TEXTURE_BINDING");
                            check(cw == mainDepthTex.getWidth(0) && ch == mainDepthTex.getHeight(0),
                                "depth copy extent matches MAIN_DEPTH");
                            if (failNextDepthCopy) {
                                failNextDepthCopy = false;
                                throw new IllegalStateException("simulated depth copy failure");
                            }
                            opaqueDepthCopyPixel = depthPixel;
                            depthCopyCount++;
                            events.add("copyDepth");
                        } else {
                            check(src == mainColorTex, "copy src must be MAIN_COLOR, got " + src.getLabel());
                            check(dst != mainColorTex && dst != mainDepthTex, "copy dst must be SCENE_COLOR_COPY");
                            check("marrow_scene_color_copy".equals(dst.getLabel()), "copy dst label: " + dst.getLabel());
                            check(cw == mainColorTex.getWidth(0) && ch == mainColorTex.getHeight(0),
                                "copy extent matches target");
                            sceneCopyPixel = mainPixel;
                            copyCount++;
                            events.add("copy");
                        }
                    } else if ("createRenderPass".equals(mn)) {
                        check(!inPass, "createRenderPass must not nest inside an active RenderPass");
                        lastPassUniforms.clear();
                        lastPassSamplers.clear();
                        if (a.length == 6) {
                            java.util.Optional<?> cc = (java.util.Optional<?>) a[3];
                            OptionalDouble cd = (OptionalDouble) a[5];
                            check(a[2] == mainColorView, "main pass color attachment is MAIN_COLOR");
                            check(a[4] == mainDepthView, "main pass depth attachment is MAIN_DEPTH");
                            inPass = true;
                            int idx = passCount++;
                            events.add("beginMain(" + (cc.isPresent() ? "CLEAR" : "LOAD")
                                + "," + (cd.isPresent() ? "CLEAR" : "LOAD") + ")");
                            return makePassProxy(cl, idx);
                        }
                        var desc = (com.mojang.renderpearl.api.commands.RenderPassDescriptor) a[0];
                        check(desc.attachments().size() == 1, "post pass must be color-only (no depth attachment)");
                        var att = desc.attachments().get(0);
                        check(att.textureView() == mainColorView, "post pass color attachment is MAIN_COLOR");
                        check(att.store(), "post pass color attachment must store");
                        if (att.clearValue() != null && att.clearValue().color() != null) {
                            mainPixel = att.clearValue().color().x();
                        }
                        inPass = true;
                        int idx = passCount++;
                        passDescs.add(desc);
                        events.add(att.clearValue() != null ? "begin(CLEAR)" : (att.load() ? "begin(LOAD)" : "begin(DONT_CARE)"));
                        return makePassProxy(cl, idx);
                    }
                    return null;
                });
            this.encoder = enc;
            this.device = (com.mojang.renderpearl.api.device.GpuDevice) Proxy.newProxyInstance(
                cl, new Class<?>[] {com.mojang.renderpearl.api.device.GpuDevice.class}, (p, m, a) -> {
                    String mn = m.getName();
                    if ("createCommandEncoder".equals(mn)) return enc;
                    if ("createBuffer".equals(mn)) {
                        String label = a[0] instanceof java.util.function.Supplier<?> sup ? String.valueOf(sup.get()) : String.valueOf(a[0]);
                        return new RecordingBuffer(label, (Integer) a[1], ((Long) a[2]).intValue());
                    }
                    if ("createTexture".equals(mn)) {
                        String label = a[0] instanceof java.util.function.Supplier<?> sup ? String.valueOf(sup.get()) : String.valueOf(a[0]);
                        int usage = (Integer) a[1];
                        GpuFormat fmt = (GpuFormat) a[2];
                        FakeTexture t = new FakeTexture(label, (Integer) a[3], (Integer) a[4], fmt, usage);
                        allCreatedTextures.add(t);
                        if ("marrow_scene_color_copy".equals(label)) sceneCopyTextures.add(t);
                        if ("marrow_opaque_depth_copy".equals(label)) opaqueDepthCopyTextures.add(t);
                        if ("marrow_white_1x1".equals(label)) whiteTex = t;
                        return t;
                    }
                    if ("createTextureView".equals(mn)) return new FakeTextureView((GpuTexture) a[0]);
                    if ("createSampler".equals(mn)) return new FakeSampler();
                    return null;
                });
        }

        private com.mojang.renderpearl.api.commands.RenderPass makePassProxy(ClassLoader cl, int idx) {
            final SimPipeline[] bound = {null};
            final java.util.Map<String, Object> unis = new java.util.HashMap<>();
            final java.util.Map<String, GpuSampler> samps = new java.util.HashMap<>();
            final byte[][] push = {null};
            final String[] vp = {null};
            final String[] sc = {null};
            final boolean[] closed = {false};
            return (com.mojang.renderpearl.api.commands.RenderPass) Proxy.newProxyInstance(
                cl, new Class<?>[] {com.mojang.renderpearl.api.commands.RenderPass.class}, (p, m, a) -> {
                    String mn = m.getName();
                    if ("close".equals(mn)) {
                        check(!closed[0], "RenderPass must not be double-closed");
                        check(inPass, "close called while inPass");
                        closed[0] = true;
                        inPass = false;
                        events.add("end");
                        return null;
                    }
                    check(!closed[0] && inPass, mn + " called on closed RenderPass");
                    if ("setPipeline".equals(mn)) {
                        bound[0] = (SimPipeline) a[0];
                        check(!bound[0].isClosed(), "setPipeline on closed pipeline");
                        push[0] = null;
                    } else if ("setUniform".equals(mn)) {
                        String name = (String) a[0];
                        if (a.length == 3) {
                            GpuTextureView v = (GpuTextureView) a[1];
                            GpuSampler s = (GpuSampler) a[2];
                            check(v != null && !v.isClosed(), "setUniform " + name + " view live");
                            check(s != null && !s.isClosed(), "setUniform " + name + " sampler live");
                            check(v.texture() != mainColorTex, "cannot sample active MAIN_COLOR attachment");
                            unis.put(name, v);
                            samps.put(name, s);
                            lastPassUniforms.put(name, v);
                            lastPassSamplers.put(name, s);
                        } else {
                            GpuBufferSlice sl = (GpuBufferSlice) a[1];
                            check(sl != null && !sl.buffer().isClosed(), "setUniform " + name + " buffer live");
                            unis.put(name, sl);
                            samps.remove(name);
                            lastPassUniforms.put(name, sl);
                            lastPassSamplers.remove(name);
                        }
                    } else if ("pushConstants".equals(mn)) {
                        check(bound[0] != null, "pushConstants requires bound pipeline");
                        ByteBuffer bb = ((ByteBuffer) a[0]).duplicate();
                        byte[] copy = new byte[bb.remaining()];
                        bb.get(copy);
                        push[0] = copy;
                    } else if ("setViewport".equals(mn)) {
                        vp[0] = a[0] + "," + a[1] + "," + a[2] + "," + a[3];
                    } else if ("enableScissor".equals(mn)) {
                        sc[0] = a[0] + "," + a[1] + "," + a[2] + "," + a[3];
                    } else if ("disableScissor".equals(mn)) {
                        sc[0] = null;
                    } else if ("draw".equals(mn)) {
                        SimPipeline sp = bound[0];
                        check(sp != null, "draw requires bound pipeline");
                        Object u1Obj = unis.get("u1");
                        check(u1Obj instanceof GpuTextureView, "u1 must be bound for Renderpearl validation");
                        GpuTextureView u1 = (GpuTextureView) u1Obj;
                        float sampled = Float.NaN;
                        if (sp.readsU1) {
                            check("marrow_scene_color_copy".equals(u1.texture().getLabel()),
                                "pass " + sp.name + " reading u1 must bind SCENE_COLOR_COPY, got " + u1.texture().getLabel());
                            check(!Float.isNaN(sceneCopyPixel), "SCENE_COLOR_COPY populated before read");
                            sampled = sceneCopyPixel;
                        } else {
                            check(u1.texture() == whiteTex,
                                "pass " + sp.name + " not reading u1 should bind whiteTexView, got " + u1.texture().getLabel());
                        }
                        mainPixel = sp.op.apply(mainPixel, sampled);
                        draws.add(new RecordedDraw(idx, sp.name, new java.util.HashMap<>(unis),
                            new java.util.HashMap<>(samps), push[0], vp[0], sc[0]));
                        events.add("draw(" + sp.name + ")");
                    }
                    return null;
                });
        }

        void setTarget(int w, int h) {
            mainColorTex = new FakeTexture("main_color", w, h, GpuFormat.RGBA8_UNORM, RT_ALL_USAGE);
            mainColorView = new FakeTextureView(mainColorTex);
            mainDepthTex = new FakeTexture("main_depth", w, h, GpuFormat.D32_FLOAT, RT_ALL_USAGE);
            mainDepthView = new FakeTextureView(mainDepthTex);
        }

        void resetFrame(float initialPixel) {
            events.clear();
            draws.clear();
            passDescs.clear();
            lastPassUniforms.clear();
            lastPassSamplers.clear();
            copyCount = 0;
            depthCopyCount = 0;
            passCount = 0;
            mainPixel = initialPixel;
            sceneCopyPixel = Float.NaN;
            depthPixel = 0.75f;
            opaqueDepthCopyPixel = Float.NaN;
        }
    }

    private static boolean approx(float a, float b) {
        return Math.abs(a - b) < 1e-5f;
    }

    private static void testPostPassSceneColorCopySplitting() {
        final int W = 320, H = 200;
        final long H_INV = 20L;    // A: 1.0 - u1 (reads u1)
        final long H_HALF = 21L;   // B: 0.5 * u1 (reads u1)
        final long H_ADD = 22L;    // overlay: dst + 0.1 (no u1)
        final long H_ADD2 = 23L;   // overlay: dst + 0.3 (no u1)
        final long H_CLOSED = 24L; // closed pipeline (reads u1)
        final long H_MISSING = 999L;

        // 1. Fresh bridge: 0 passes (empty stream and empty BEGIN/END) and A(no u1)->B(no u1) allocate 0 copies.
        PostPassSimGpu gpu0 = new PostPassSimGpu(W, H);
        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            bridge.registerPipeline(H_ADD, new SimPipeline("add1", false, (d, s) -> d + 0.1f), false);
            bridge.registerPipeline(H_ADD2, new SimPipeline("add3", false, (d, s) -> d + 0.3f), false);
            bridge.registerPipeline(H_INV, new SimPipeline("inv", true, (d, s) -> 1.0f - s), true);

            // 0-command stream.
            gpu0.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().build(), true);
            bridge.flushQueued(gpu0.device, gpu0.mainColorView, gpu0.mainDepthView, W, H, null, null, false);
            check(gpu0.copyCount == 0 && gpu0.passCount == 0 && !gpu0.inPass, "empty stream: 0 copies, 0 passes");
            check(gpu0.sceneCopyTextures.isEmpty(), "empty stream does not allocate SCENE_COLOR_COPY");

            // BEGIN_PASS(LOAD) + END_PASS with 0 draws.
            gpu0.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f).endPass().build(), true);
            bridge.flushQueued(gpu0.device, gpu0.mainColorView, gpu0.mainDepthView, W, H, null, null, false);
            check(gpu0.copyCount == 0 && gpu0.passCount == 0 && !gpu0.inPass, "0-draw LOAD pass: 0 copies, 0 passes");

            // BEGIN_PASS(CLEAR) + END_PASS with 0 draws still honors the clear without copying.
            gpu0.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 1, 0.6f).endPass().build(), true);
            bridge.flushQueued(gpu0.device, gpu0.mainColorView, gpu0.mainDepthView, W, H, null, null, false);
            check(gpu0.copyCount == 0 && gpu0.passCount == 1 && approx(gpu0.mainPixel, 0.6f) && !gpu0.inPass,
                "0-draw CLEAR pass: 0 copies, clear honored");

            // Only missing/failed-compile pass: 0 copies, 0 passes, 0 draws.
            gpu0.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f).postPass(H_MISSING, false).endPass().build(), true);
            bridge.flushQueued(gpu0.device, gpu0.mainColorView, gpu0.mainDepthView, W, H, null, null, false);
            check(gpu0.copyCount == 0 && gpu0.passCount == 0 && gpu0.draws.isEmpty() && !gpu0.inPass,
                "single missing pass: 0 copies, 0 passes, 0 draws");

            // A(no u1) -> B(no u1): 0 copies, 1 shared pass, no SCENE_COLOR_COPY allocated.
            gpu0.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f)
                .postPass(H_ADD, false).postPass(H_ADD2, false).endPass().build(), true);
            bridge.flushQueued(gpu0.device, gpu0.mainColorView, gpu0.mainDepthView, W, H, null, null, false);
            check(gpu0.events.equals(List.of("begin(LOAD)", "draw(add1)", "draw(add3)", "end")),
                "A(no u1)->B(no u1) events: " + gpu0.events);
            check(gpu0.copyCount == 0 && gpu0.sceneCopyTextures.isEmpty(), "A(no u1)->B(no u1): 0 copies, no alloc");
            check(approx(gpu0.mainPixel, 0.6f), "A(no u1)->B(no u1) pixel: " + gpu0.mainPixel);

            // A(no u1) -> B(reads u1): 1 copy only between A and B; B sees A's output.
            gpu0.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f)
                .postPass(H_ADD2, false).postPass(H_INV, false).endPass().build(), true);
            bridge.flushQueued(gpu0.device, gpu0.mainColorView, gpu0.mainDepthView, W, H, null, null, false);
            check(gpu0.events.equals(List.of("begin(LOAD)", "draw(add3)", "end", "copy", "begin(LOAD)", "draw(inv)", "end")),
                "A(no u1)->B(u1) events: " + gpu0.events);
            check(gpu0.copyCount == 1 && approx(gpu0.mainPixel, 0.5f), "A(no u1)->B(u1) pixel: " + gpu0.mainPixel);
        }

        // 2. Main multi-pass chaining, skipping, post_pass_ex state preservation, resize, and lifecycle.
        PostPassSimGpu gpu = new PostPassSimGpu(W, H);
        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            bridge.registerPipeline(H_INV, new SimPipeline("inv", true, (d, s) -> 1.0f - s), true);
            bridge.registerPipeline(H_HALF, new SimPipeline("half", true, (d, s) -> 0.5f * s), true);
            bridge.registerPipeline(H_ADD, new SimPipeline("add1", false, (d, s) -> d + 0.1f), false);
            SimPipeline closedPipe = new SimPipeline("closed", true, (d, s) -> 0.0f);
            bridge.registerPipeline(H_CLOSED, closedPipe, true);
            closedPipe.close();

            // 1 pass reading u1: 1 copy (no empty pass before it), 1 RenderPass.
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f)
                .postPass(H_INV, false).endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.events.equals(List.of("copy", "begin(LOAD)", "draw(inv)", "end")),
                "single u1 pass events: " + gpu.events);
            check(approx(gpu.mainPixel, 0.8f) && approx(gpu.depthPixel, 0.75f), "single u1 pass pixel");

            // 2 passes both reading u1 (#750): A = 1 - scene, B = 0.5 * scene -> 0.5 * (1 - 0.2) = 0.4 (not 0.1).
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f)
                .postPass(H_INV, false).postPass(H_HALF, false).endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.events.equals(List.of(
                "copy", "begin(LOAD)", "draw(inv)", "end",
                "copy", "begin(LOAD)", "draw(half)", "end")),
                "two u1 passes events: " + gpu.events);
            check(gpu.copyCount == 2 && gpu.passCount == 2 && !gpu.inPass, "two u1 passes: 2 copies, 2 passes");
            check(gpu.passDescs.get(1).attachments().get(0).load()
                && gpu.passDescs.get(1).attachments().get(0).clearValue() == null,
                "reopened pass 2 uses LOAD");
            check(approx(gpu.mainPixel, 0.4f), "pass B sees pass A output (expected 0.4, got " + gpu.mainPixel + ")");

            // Same pipeline drawn twice without a second SET_PIPELINE still splits and re-copies.
            gpu.resetFrame(0.8f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f)
                .setPipeline(H_HALF)
                .setUbo(0, RenderpearlWorldBridge.HANDLE_FRAME_UBO, 0L, RenderpearlWorldBridge.FRAME_UBO_BYTES)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .draw(3, 1)
                .draw(3, 1)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.copyCount == 2 && gpu.passCount == 2 && approx(gpu.mainPixel, 0.2f),
                "repeated draw on same u1 pipeline splits and re-copies: " + gpu.mainPixel);

            // A(reads u1) -> B(no u1) -> C(reads u1): 2 copies, B shares pass 1 with A, C sees A + B.
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f)
                .postPass(H_INV, false).postPass(H_ADD, false).postPass(H_HALF, false).endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.events.equals(List.of(
                "copy", "begin(LOAD)", "draw(inv)", "draw(add1)", "end",
                "copy", "begin(LOAD)", "draw(half)", "end")),
                "A(u1)->B(no u1)->C(u1) events: " + gpu.events);
            check(gpu.draws.get(0).passIndex == 0 && gpu.draws.get(1).passIndex == 0 && gpu.draws.get(2).passIndex == 1,
                "B shares pass 0 with A; C runs in pass 1");
            check(approx(gpu.mainPixel, 0.45f), "C sees A and B (expected 0.45, got " + gpu.mainPixel + ")");

            // Middle pass missing (failed compile): A(u1) -> missing -> C(u1) -> 2 copies (not 3), C still runs.
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f)
                .postPass(H_INV, false).postPass(H_MISSING, false).postPass(H_HALF, false).endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.events.equals(List.of(
                "copy", "begin(LOAD)", "draw(inv)", "end",
                "copy", "begin(LOAD)", "draw(half)", "end")),
                "A(u1)->missing->C(u1) events: " + gpu.events);
            check(gpu.copyCount == 2 && approx(gpu.mainPixel, 0.4f), "C sees A after skipped missing middle pass");

            // Middle pass closed: A(u1) -> closed -> C(no u1) -> 1 copy (not 2), C shares pass with A.
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f)
                .postPass(H_INV, false).postPass(H_CLOSED, false).postPass(H_ADD, false).endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.events.equals(List.of("copy", "begin(LOAD)", "draw(inv)", "draw(add1)", "end")),
                "A(u1)->closed->C(no u1) events: " + gpu.events);
            check(gpu.copyCount == 1 && approx(gpu.mainPixel, 0.9f), "closed middle pass triggers no copy");

            // Zero-vertex draw on a u1 pipeline does not trigger a copy or split.
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f)
                .postPass(H_INV, false)
                .setPipeline(H_HALF)
                .setUbo(0, RenderpearlWorldBridge.HANDLE_FRAME_UBO, 0L, RenderpearlWorldBridge.FRAME_UBO_BYTES)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .draw(0, 1)
                .postPass(H_ADD, false)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.copyCount == 1 && gpu.passCount == 1 && approx(gpu.mainPixel, 0.9f),
                "0-vertex draw triggers no copy or split");

            // Invalid/closed UBO on pass B throws MrhiException BEFORE copying for B and closes pass 1 cleanly.
            long hBadUbo = 300L;
            RecordingBuffer badUbo = new RecordingBuffer("bad_ubo", GpuBuffer.USAGE_UNIFORM, 64);
            bridge.registerBuffer(hBadUbo, badUbo);
            badUbo.close();
            long failedBefore = bridge.failedStreams();
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f)
                .postPass(H_INV, false)
                .setPipeline(H_HALF)
                .setUbo(0, RenderpearlWorldBridge.HANDLE_FRAME_UBO, 0L, RenderpearlWorldBridge.FRAME_UBO_BYTES)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .setUbo(3, hBadUbo, 0L, 64L)
                .draw(3, 1)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.copyCount == 1 && !gpu.inPass && bridge.failedStreams() == failedBefore + 1,
                "invalid UBO on pass B skips copy 2 and closes pass 1 cleanly");

            // post_pass_ex bindings (u0, u1, u2 depth, u3..u6), push constants, viewport, scissor, and CLEAR->LOAD.
            long hUboA = 301L, hUboB = 302L;
            long hTexA = RenderpearlWorldBridge.NS_TEXTURE | 11L;
            long hTexB = RenderpearlWorldBridge.NS_TEXTURE | 12L;
            long hTexB2 = RenderpearlWorldBridge.NS_TEXTURE | 13L;
            RecordingBuffer uboA = new RecordingBuffer("uboA", GpuBuffer.USAGE_UNIFORM, 64);
            RecordingBuffer uboB = new RecordingBuffer("uboB", GpuBuffer.USAGE_UNIFORM, 128);
            FakeTexture texA = new FakeTexture("texA", 8, 8);
            FakeTextureView viewA = new FakeTextureView(texA);
            FakeTexture texB = new FakeTexture("texB", 8, 8);
            FakeTextureView viewB = new FakeTextureView(texB);
            FakeTexture texB2 = new FakeTexture("texB2", 8, 8);
            FakeTextureView viewB2 = new FakeTextureView(texB2);
            bridge.registerBuffer(hUboA, uboA);
            bridge.registerBuffer(hUboB, uboB);
            bridge.registerTexture(hTexA, texA, viewA);
            bridge.registerTexture(hTexB, texB, viewB);
            bridge.registerTexture(hTexB2, texB2, viewB2);
            byte[] pcA = new byte[] {1, 2, 3, 4, 5, 6, 7, 8};
            byte[] pcB = new byte[] {9, 10, 11, 12};

            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder()
                .beginColorPass(W, H, 1, 0.0f) // CLEAR on pass 1 must reopen as LOAD on pass 2
                .viewport(4, 8, 300, 180)
                .enableScissor(10, 12, 100, 80)
                .setPipeline(H_INV)
                .setUbo(0, RenderpearlWorldBridge.HANDLE_FRAME_UBO, 0L, RenderpearlWorldBridge.FRAME_UBO_BYTES)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .setUbo(3, hUboA, 0L, 64L)
                .setTex(5, hTexA, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .push(pcA)
                .draw(3, 1)
                // Pass B omits u0 re-bind to also verify inherited FrameUbo across split; replaces u3 with texture.
                .setPipeline(H_HALF)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .setTex(2, RenderpearlWorldBridge.HANDLE_MAIN_DEPTH, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .setTex(3, hTexB, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .setUbo(4, hUboB, 16L, 64L)
                .setTex(6, hTexB2, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .push(pcB)
                .draw(3, 1)
                // Pass C disables scissor before another split; pass 3 must not re-enable scissor.
                .disableScissor()
                .postPass(H_HALF, false)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.events.equals(List.of(
                "copy", "begin(CLEAR)", "draw(inv)", "end",
                "copy", "begin(LOAD)", "draw(half)", "end",
                "copy", "begin(LOAD)", "draw(half)", "end")),
                "post_pass_ex CLEAR->LOAD->LOAD events: " + gpu.events);
            RecordedDraw dA = gpu.draws.get(0);
            RecordedDraw dB = gpu.draws.get(1);
            RecordedDraw dC = gpu.draws.get(2);
            GpuBuffer frameUbo = bridge.buffer(RenderpearlWorldBridge.HANDLE_FRAME_UBO);
            check(java.util.Arrays.equals(dA.push, pcA), "pass A push constants");
            check(((GpuBufferSlice) dA.uniforms.get("u3")).buffer() == uboA, "pass A u3=uboA");
            check(dA.uniforms.get("u5") == viewA, "pass A u5=texA");
            check("4,8,300,180".equals(dB.viewport), "pass B preserves viewport across split: " + dB.viewport);
            check("10,12,100,80".equals(dB.scissor), "pass B preserves scissor across split: " + dB.scissor);
            check(((GpuBufferSlice) dB.uniforms.get("u0")).buffer() == frameUbo, "pass B preserves FrameUbo u0");
            check(dB.uniforms.get("u2") == gpu.mainDepthView, "pass B binds MAIN_DEPTH at u2");
            check(dB.uniforms.get("u3") == viewB, "pass B overwrites u3 with texB");
            GpuBufferSlice u4 = (GpuBufferSlice) dB.uniforms.get("u4");
            check(u4.buffer() == uboB && u4.offset() == 16L && u4.length() == 64L, "pass B u4=uboB[16..80]");
            check(dB.uniforms.get("u5") == viewA, "pass B retains prior u5=texA");
            check(dB.uniforms.get("u6") == viewB2, "pass B u6=texB2");
            check(java.util.Arrays.equals(dB.push, pcB), "pass B push constants");
            check("4,8,300,180".equals(dC.viewport) && dC.scissor == null, "pass C keeps viewport, drops scissor");
            check(dC.push == null, "pass C does not inherit pass B push constants after setPipeline");
            check(approx(gpu.mainPixel, 0.2f), "CLEAR->inv(0.2)=0.8->half=0.4->half=0.2: " + gpu.mainPixel);
            check(gpu.sceneCopyTextures.size() == 1, "SCENE_COLOR_COPY texture reused across all same-size copies");

            // Two queued copySceneColor streams in one flush (e.g. post_passes followed by look_grade).
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f).postPass(H_INV, false).endPass().build(), true);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(W, H, 0, 0f).postPass(H_HALF, false).endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.copyCount == 2 && approx(gpu.mainPixel, 0.4f), "second queued copySceneColor stream sees first");

            // Resize between frames: A(no u1) uses whiteTexView, B(u1) reallocates SCENE_COLOR_COPY to 640x400.
            FakeTexture oldCopy = gpu.sceneCopyTextures.get(0);
            gpu.setTarget(640, 400);
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(640, 400, 0, 0f)
                .postPass(H_ADD, false).postPass(H_INV, false).endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, 640, 400, null, null, false);
            check(oldCopy.isClosed() && gpu.sceneCopyTextures.size() == 2, "resize replaces SCENE_COLOR_COPY");
            FakeTexture newCopy = gpu.sceneCopyTextures.get(1);
            check(newCopy.getWidth(0) == 640 && newCopy.getHeight(0) == 400, "resized SCENE_COLOR_COPY is 640x400");
            check(((GpuTextureView) gpu.draws.get(0).uniforms.get("u1")).texture() == gpu.whiteTex,
                "pre-resize A(no u1) did not bind old SCENE_COLOR_COPY");
            check(((GpuTextureView) gpu.draws.get(1).uniforms.get("u1")).texture() == newCopy,
                "B(u1) bound new 640x400 SCENE_COLOR_COPY");
            check(approx(gpu.mainPixel, 0.7f), "resized A(no u1)->B(u1) pixel: " + gpu.mainPixel);

            // Deferred pass state still rejects unclosed BEGIN_PASS and CMD_WRITE_BUFFER inside BEGIN_PASS.
            long f0 = bridge.failedStreams();
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(640, 400, 0, 0f).build(), true);
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(640, 400, 0, 0f)
                .writeBuf(RenderpearlWorldBridge.HANDLE_FRAME_UBO, new byte[8]).endPass().build(), true);
            // Non-copySceneColor stream still rejects missing pipeline handle with MrhiException.
            bridge.enqueueStream(new MrhiBuilder().beginColorPass(640, 400, 0, 0f)
                .setPipeline(H_MISSING).endPass().build(), false);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, 640, 400, null, null, false);
            check(bridge.failedStreams() == f0 + 3 && !gpu.inPass && gpu.copyCount == 0,
                "unclosed pass, write-in-pass, and non-post missing pipeline all fail cleanly");

            // Pipeline readsSceneColor metadata lifecycle.
            check(bridge.pipelineReadsSceneColor(RenderpearlWorldBridge.HANDLE_PIPE_LOOK_GRADE),
                "HANDLE_PIPE_LOOK_GRADE always reads scene color");
            boolean reservedRejected = false;
            try {
                bridge.registerPipeline(RenderpearlWorldBridge.HANDLE_PIPE_LOOK_GRADE, new FakePipeline(), false);
            } catch (IllegalArgumentException expected) {
                reservedRejected = true;
            }
            check(reservedRejected, "3-arg registerPipeline rejects reserved HANDLE_PIPE_LOOK_GRADE");
            check(!bridge.pipelineReadsSceneColor(H_ADD), "H_ADD registered with readsSceneColor=false");
            bridge.registerPipeline(H_ADD, new FakePipeline());
            check(bridge.pipelineReadsSceneColor(H_ADD), "2-arg registerPipeline resets readsSceneColor=true");
            bridge.registerPipeline(H_ADD, new FakePipeline(), false);
            check(bridge.destroyPipeline(H_ADD) && bridge.pipelineReadsSceneColor(H_ADD),
                "destroyPipeline clears readsSceneColor=false");
            bridge.registerPipeline(H_ADD, new FakePipeline(), false);
            bridge.resetUserResources();
            check(bridge.pipelineReadsSceneColor(H_ADD), "resetUserResources clears readsSceneColor=false");
        }

        // 3. Direct replayer callback check: onSkippedPipeline receives missing and closed handles, 0 copies.
        List<Long> skipped = new ArrayList<>();
        int[] directCopies = {0};
        ClassLoader cl = RenderpearlWorldBridgeTest.class.getClassLoader();
        CommandEncoder noopEnc = (CommandEncoder) Proxy.newProxyInstance(
            cl, new Class<?>[] {CommandEncoder.class}, (p, m, a) -> null);
        FakeTextureView cv = new FakeTextureView(new FakeTexture("c", 16, 16));
        FakeTextureView wv = new FakeTextureView(new FakeTexture("w", 1, 1));
        var layout = com.mojang.renderpearl.api.pipeline.RenderPassLayout.simple("t", GpuFormat.RGBA8_UNORM);
        FakePipeline dead = new FakePipeline();
        dead.close();
        var rt = new RenderpearlMrhiReplayer.ResourceTable() {
            @Override public GpuBuffer buffer(long h) { return null; }
            @Override public GpuTextureView textureView(long h) { return cv; }
            @Override public GpuSampler sampler(long h) { return new FakeSampler(); }
            @Override public CompiledRenderPipeline pipeline(long h) { return h == 55L ? dead : null; }
            @Override public String uniformName(int slot) { return "u" + slot; }
            @Override public com.mojang.renderpearl.api.pipeline.RenderPassLayout renderPassLayout(GpuTextureView[] c, int n, GpuTextureView d) { return layout; }
        };
        var policy = new RenderpearlMrhiReplayer.SceneColorCopy() {
            @Override public long mainColorHandle() { return 1L; }
            @Override public long sceneColorCopyHandle() { return 15L; }
            @Override public boolean pipelineReadsSceneColor(long h) { return true; }
            @Override public void copySceneColor(CommandEncoder e) { directCopies[0]++; }
            @Override public GpuTextureView unusedSceneColorView() { return wv; }
            @Override public void onSkippedPipeline(long h) { skipped.add(h); }
        };
        MemorySegment skipStream = new MrhiBuilder().beginColorPass(16, 16, 0, 0f)
            .postPass(0L, false).postPass(55L, false).postPass(77L, false).endPass().build();
        RenderpearlMrhiReplayer.replay(skipStream, noopEnc, rt, false, policy);
        check(skipped.equals(List.of(0L, 55L, 77L)) && directCopies[0] == 0,
            "onSkippedPipeline notified for 0, closed, and missing handles with 0 copies: " + skipped);
    }

    private static void testTerrainUvHookCompositionAndCompile() throws Exception {
        java.util.Map<String, String> bsSrc = TerrainShaderHooks.loadBundledBloodstreamSources();
        String rawVsh = readClasspathUtf8("/assets/minecraft/shaders/core/terrain.vsh");
        String rawFsh = readClasspathUtf8("/assets/minecraft/shaders/core/terrain.fsh");
        String rawSamp = readClasspathUtf8("/assets/minecraft/shaders/include/texture_sampling.glsl");
        String sampleVsh = "void main() {\n    VertexData vertexData = decodeVertex(TerrainVertexBuffer, BufferStartOffsets, gl_VertexIndex);\n}\n";
        String sampleFshNoSample = "void main() {\n    vec4 color = vec4(1.0);\n    #ifdef ALPHA_CUTOUT\n    if (color.a < 0.5) discard;\n    #endif\n}\n";
        String sampleFshNoCutout = "void main() {\n    " + TerrainShaderAccel.VANILLA_FSH_SAMPLE + "\n}\n";

        // 1. Zero UV hooks -> byte-identical fast path (empty plan and post-sample fragment-only plan).
        TerrainShaderHooks.Plan empty = TerrainShaderHooks.buildPlan(List.of(), List.of(), 8, null, null);
        check(!empty.hasUvHooks() && !empty.hasPostFragmentHooks() && empty.uvHooks().isEmpty(), "empty plan has no UV hooks");
        check(TerrainShaderHooks.composeBloodstreamShadowCutoutFragment(bsSrc, empty).equals(bsSrc.get("shadow_cutout.frag")),
            "0 hooks leaves shadow_cutout.frag byte-identical");
        if (rawVsh != null && rawFsh != null) {
            check(TerrainShaderHooks.composeVanillaVertex(rawVsh, empty) == rawVsh, "0 hooks raw terrain.vsh same ref");
            check(TerrainShaderHooks.composeVanillaFragment(rawFsh, empty) == rawFsh, "0 hooks raw terrain.fsh same ref");
        }

        String tintOnlyFsh = """
            // @marrow bind 0 ubo
            layout(std140) uniform TintParams { vec4 tint; } tp;
            void marrow_terrain_fragment(inout MarrowTerrainFrag f) {
                f.color.rgb *= mix(vec3(1.0), tp.tint.rgb, 0.25);
            }
            """;
        TerrainShaderHooks.Plan fragOnly = TerrainShaderHooks.buildPlan(
            List.of(new TerrainShaderHooks.RawHook("tint", null, tintOnlyFsh)), List.of("tint"), 8, null, null);
        check(fragOnly.hasFragmentHooks() && fragOnly.hasPostFragmentHooks() && !fragOnly.hasUvHooks()
            && fragOnly.uvHooks().isEmpty(), "post-fragment-only plan metadata");
        String foV = TerrainShaderHooks.composeVanillaVertex(sampleVsh, fragOnly);
        String foF = TerrainShaderHooks.composeVanillaFragment(sampleFshNoSample, fragOnly);
        check(!foV.contains("marrowThUvBounds") && !foV.contains("marrowThComputeUvBounds") && !foV.contains("location = 11"),
            "0 UV hooks omits location 11 and UV bounds helper from vanilla vsh");
        check(!foF.contains("MarrowTerrainUv") && !foF.contains("marrowThClampUv") && !foF.contains("marrow_run_terrain_uv")
            && foF.contains("color, texCoord0, marrowThUv2"),
            "0 UV hooks omits UV struct/helpers and keeps texCoord0 in vanilla fsh");
        check(TerrainShaderHooks.composeBloodstreamShadowCutoutFragment(bsSrc, fragOnly).equals(bsSrc.get("shadow_cutout.frag")),
            "post-fragment-only leaves shadow_cutout.frag byte-identical");
        check(TerrainShaderHooks.composeBloodstreamShadowCutoutVertex(bsSrc, fragOnly)
            .equals(TerrainShaderHooks.inlineBloodstreamIncludes(bsSrc.get("shadow_terrain.vert"), bsSrc)),
            "post-fragment-only leaves shadow_terrain.vert byte-identical");
        String foBsGs = TerrainShaderHooks.composeBloodstreamGbufFragment(bsSrc, fragOnly, false);
        check(!foBsGs.contains("MarrowTerrainUv") && !foBsGs.contains("marrowThSampleAtlasCrisp")
            && foBsGs.contains("bsSampleAtlasCrisp(u3, vUv, px)"),
            "0 UV hooks leaves BS G-buffer sampling untouched");
        byte[] dummySpv = new byte[20];
        var foBc = TerrainShaderHooks.compileBloodstreamShaders(fragOnly, bsSrc, (l, s, g) -> dummySpv);
        check(foBc.hasOverrides() && foBc.shadowSolidVertSpv() == null
            && foBc.shadowCutoutVertSpv() == null && foBc.shadowCutoutFragSpv() == null,
            "post-fragment-only keeps all precompiled BS shadow shaders");

        // 2. Parser fail-closed rejections for terrain_hook.fsh (TERRAIN_HOOK_REJECTED).
        String[] badFsh = {
            "void helper() {}",
            "void marrow_terrain_uv(inout MarrowTerrainUv u);",
            "void marrow_terrain_vertex(inout MarrowTerrainVertex v) {}",
            "struct MarrowTerrainUv { vec2 x; };\nvoid marrow_terrain_uv(inout MarrowTerrainUv u) {}",
            "#version 450\nvoid marrow_terrain_uv(inout MarrowTerrainUv u) {}",
            "uniform sampler2D Sampler0;\nvoid marrow_terrain_uv(inout MarrowTerrainUv u) {}",
            "void marrow_terrain_uv(inout MarrowTerrainUv u) { gl_FragDepth = 0.0; }",
            "#define MARROW_CUSTOM 1\nvoid marrow_terrain_uv(inout MarrowTerrainUv u) {}",
            "#undef ALPHA_CUTOUT\nvoid marrow_terrain_uv(inout MarrowTerrainUv u) {}",
        };
        for (int i = 0; i < badFsh.length; i++) {
            List<TerrainShaderHooks.Diagnostic> ds = new ArrayList<>();
            TerrainShaderHooks.Plan bp = TerrainShaderHooks.buildPlan(
                List.of(new TerrainShaderHooks.RawHook("baduv" + i, null, badFsh[i])),
                List.of(), 8, null, ds::add);
            check(bp.isEmpty() && ds.size() == 1
                && "TERRAIN_HOOK_REJECTED".equals(ds.get(0).code())
                && ds.get(0).path().contains("terrain_hook.fsh"),
                "rejected bad UV fsh #" + i + " with TERRAIN_HOOK_REJECTED");
        }

        // 3. Anchor probing for UV-only, frag-only, and combined UV+frag plans.
        check(TerrainShaderHooks.hasVanillaFragmentAnchors(sampleFshNoSample, false, true)
            && !TerrainShaderHooks.hasVanillaFragmentAnchors(sampleFshNoSample, true, false)
            && !TerrainShaderHooks.hasVanillaFragmentAnchors(sampleFshNoSample, true, true),
            "anchor probe rejects custom fsh without sample line for UV hooks");
        check(TerrainShaderHooks.hasVanillaFragmentAnchors(sampleFshNoCutout, true, false)
            && !TerrainShaderHooks.hasVanillaFragmentAnchors(sampleFshNoCutout, true, true)
            && !TerrainShaderHooks.hasVanillaFragmentAnchors(sampleFshNoCutout, false, true),
            "anchor probe accepts sample-only fsh for UV-only and rejects for post-fragment");

        // 4. Snippets: UV-only (ripple, touching all 10 MarrowTerrainUv fields + colliding symbols/macros),
        //    combined UV+fragment (shimmer, colliding symbols/macros + discardFrag), and shared-slot ripple.vsh.
        String rippleVsh = """
            // @marrow bind 0 ubo
            layout(std140) uniform Params { vec4 wind; } params;
            void marrow_terrain_vertex(inout MarrowTerrainVertex v) {
                if ((v.matBits & 0x80000000u) != 0u) {
                    v.localPos.x += params.wind.x * 0.01 * sin(v.gameTime);
                }
            }
            """;
        String rippleUvOnlyFsh = """
            #define STEP_PX 1.0
            const uint MAT_LEAVES = 7u;
            struct Sample { float phase; };
            // @marrow bind 0 ubo
            layout(std140) uniform Params { vec4 wind; } params;
            float hash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
            #define SHIFT_FN(p) hash(p)
            void marrow_terrain_uv(inout MarrowTerrainUv u) {
                if (!u.isCutout || (u.matBits & 0x80000000u) == 0u) return;
                uint cls = u.matBits & 0x1Fu;
                vec2 px = 1.0 / u.atlasSize;
                float row = floor((u.uv0.y - u.uvBounds.y) * u.atlasSize.y);
                vec3 baked = u.localPos - u.blockOffsetPos;
                float seed = SHIFT_FN(vec2(float(u.chunkPos.x + u.chunkPos.z), row + float(u.auxBits & 0xFFu)));
                Sample s = Sample(u.gameTime * 3.0 + seed * 6.2831 + baked.y);
                float dir = (cls == MAT_LEAVES ? 0.5 : 1.0) * floor(sin(s.phase) * 1.5 + 0.5);
                u.uv0.x += dir * STEP_PX * px.x * params.wind.w;
                // Attempt to mutate read-only fields; host must restore them before the next mod and ignore them on clamp.
                u.uvBounds = vec4(-10.0, -10.0, 10.0, 10.0);
                u.atlasSize = vec2(99999.0);
            }
            """;
        String shimmerBothFsh = """
            #define STEP_PX 2.0
            const uint MAT_LEAVES = 7u;
            struct Sample { float amp; };
            // @marrow bind 0 sampler2D
            uniform sampler2D uNoise;
            float hash(vec2 p) { return fract(p.x * 0.37 + p.y * 0.73); }
            void marrow_terrain_uv(inout MarrowTerrainUv u) {
                vec2 px = 1.0 / u.atlasSize;
                float n = textureLod(uNoise, u.localPos.xz * 0.0625, 0.0).r - 0.5;
                Sample s = Sample(STEP_PX * 0.5);
                if ((u.matBits & 0x1Fu) == MAT_LEAVES && (u.uvBounds.z > u.uvBounds.x)) {
                    u.uv0.y += floor(n * 2.0) * s.amp * px.y;
                }
            }
            void marrow_terrain_fragment(inout MarrowTerrainFrag f) {
                float h = hash(f.uv0 * 16.0);
                f.color.rgb *= 0.95 + 0.05 * h;
                if (f.isCutout && f.auxBits == 0xFFFFu && h > 0.999) {
                    f.discardFrag = true;
                }
            }
            """;

        // 4a. UV-only plan invariants (no post-fragment, no normal helper, early-Z preserved, solid shadow untouched).
        TerrainShaderHooks.Plan uvOnly = TerrainShaderHooks.buildPlan(
            List.of(new TerrainShaderHooks.RawHook("ripple", null, rippleUvOnlyFsh)),
            List.of("ripple"), 8, null, null);
        check(!uvOnly.hasVertexHooks() && uvOnly.hasFragmentHooks() && uvOnly.hasUvHooks()
            && !uvOnly.hasPostFragmentHooks() && !uvOnly.needsNormal() && !uvOnly.fragMayDiscard(),
            "UV-only plan metadata");
        check(uvOnly.uvHooks().size() == 1 && uvOnly.uvHooks().get(0).entryFn() == null
            && uvOnly.uvHooks().get(0).uvEntryFn() != null
            && !uvOnly.uvHooks().get(0).hasPrimaryEntry() && uvOnly.uvHooks().get(0).hasUvEntry(),
            "UV-only ResolvedSnippet has uvEntryFn only");
        check(TerrainShaderHooks.composeVanillaFragment(sampleFshNoSample, uvOnly) == sampleFshNoSample,
            "UV-only composeVanillaFragment leaves custom fsh without sample anchor untouched");
        String uvOnlyV = TerrainShaderHooks.composeVanillaVertex(sampleVsh, uvOnly);
        check(uvOnlyV.contains("layout(location = 11) flat out vec4 marrowThUvBounds;")
            && uvOnlyV.contains("marrowThComputeUvBounds(")
            && !uvOnlyV.contains("marrowThComputeNormal"),
            "UV-only vanilla vsh emits location 11 UV bounds and skips normal helper");
        String uvOnlyBsGs = TerrainShaderHooks.composeBloodstreamGbufFragment(bsSrc, uvOnly, false);
        String uvOnlyBsGc = TerrainShaderHooks.composeBloodstreamGbufFragment(bsSrc, uvOnly, true);
        check(uvOnlyBsGs.contains("layout(early_fragment_tests) in;")
            && !uvOnlyBsGs.contains("marrow_run_terrain_fragment")
            && uvOnlyBsGs.contains("u3, tex, marrowThUv, px, vTintAo, vLight, vWorldRel,")
            && uvOnlyBsGs.contains("marrowThSampleAtlasCrisp(u3, marrowThUv, px, marrowThDu, marrowThDv)"),
            "UV-only BS solid keeps early-Z, untinted tex/vTintAo, and passes marrowThUv + untouched grads");
        check(uvOnlyBsGc.contains("if (tex.a < 0.5)") && !uvOnlyBsGc.contains("marrow_run_terrain_fragment"),
            "UV-only BS cutout preserves alpha test without MarrowTerrainFrag wrapper");
        String uvOnlyBsScf = TerrainShaderHooks.composeBloodstreamShadowCutoutFragment(bsSrc, uvOnly);
        int scDu = uvOnlyBsScf.indexOf("vec2 marrowThDu = dFdx(vUv);");
        int scRun = uvOnlyBsScf.indexOf("marrow_run_terrain_uv(marrowThU);");
        check(scDu >= 0 && scRun > scDu
            && uvOnlyBsScf.contains("textureSize(u3, 0)")
            && uvOnlyBsScf.contains("marrowThClampUv(marrowThU.uv0, vUv, marrowThUvBounds, marrowThAtlasSize)")
            && uvOnlyBsScf.contains("textureGrad(u3, marrowThUv, marrowThDu, marrowThDv).a < 0.5")
            && !uvOnlyBsScf.contains("dFdx(marrowThUv)"),
            "BS shadow_cutout.frag computes dFdx/dFdy from untouched vUv, clamps, and samples via textureGrad");
        var uvOnlyBc = TerrainShaderHooks.compileBloodstreamShaders(uvOnly, bsSrc, (l, s, g) -> dummySpv);
        check(uvOnlyBc.hasOverrides() && uvOnlyBc.gbufVertSpv() != null
            && uvOnlyBc.gbufSolidFragSpv() != null && uvOnlyBc.gbufCutoutFragSpv() != null
            && uvOnlyBc.shadowSolidVertSpv() == null
            && uvOnlyBc.shadowCutoutVertSpv() != null && uvOnlyBc.shadowCutoutFragSpv() != null,
            "UV-only BS compile overrides gbuf + shadow_terrain_cutout (vert+frag) and keeps precompiled shadow_solid");

        // 4b. Bloodstream per-snippet fallback when the sole UV snippet fails in a UV + frag-only plan.
        TerrainShaderHooks.Plan uvPlusTint = TerrainShaderHooks.buildPlan(
            List.of(
                new TerrainShaderHooks.RawHook("ripple", null, rippleUvOnlyFsh),
                new TerrainShaderHooks.RawHook("tint", null, tintOnlyFsh)
            ),
            List.of("ripple", "tint"), 8, null, null);
        String rippleUvFn = uvPlusTint.uvHooks().get(0).uvEntryFn();
        var fbBc = TerrainShaderHooks.compileBloodstreamShaders(uvPlusTint, bsSrc, (l, s, g) -> {
            if (g.contains(rippleUvFn)) {
                throw new com.mojang.renderpearl.util.ShaderCompileException("simulated ripple UV failure");
            }
            return dummySpv;
        });
        check(fbBc.hasOverrides() && !fbBc.effectivePlan().hasUvHooks()
            && fbBc.effectivePlan().hasPostFragmentHooks()
            && fbBc.effectivePlan().fragmentHooks().size() == 1
            && "tint".equals(fbBc.effectivePlan().fragmentHooks().get(0).modId())
            && fbBc.shadowCutoutVertSpv() == null && fbBc.shadowCutoutFragSpv() == null
            && fbBc.diagnostics().size() == 1
            && "BS_TERRAIN_HOOK_REJECTED".equals(fbBc.diagnostics().get(0).code()),
            "BS fallback drops failing UV snippet and reverts shadow_terrain_cutout to precompiled");

        // 5. 2-mod UV composition + combined UV+frag + frag-only 3rd mod + failing UV snippets (with validator).
        Path glslc = findShaderTool("glslc");
        Path spirvVal = findShaderTool("spirv-val");
        Path spirvCross = findShaderTool("spirv-cross");
        Path tmp = Files.createTempDirectory("marrow-th-uv-test-");
        try {
            TerrainShaderHooks.SnippetValidator validator = null;
            if (glslc != null && spirvVal != null) {
                int[] seq = {0};
                validator = (label, stage, glsl, is450) -> {
                    int id = seq[0]++;
                    String ext = stage == com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX ? ".vert" : ".frag";
                    Path sf = tmp.resolve("uvval_" + id + ext);
                    Path spv = tmp.resolve("uvval_" + id + ".spv");
                    try {
                        Files.writeString(sf, glsl, StandardCharsets.UTF_8);
                        List<String> cmd = new ArrayList<>();
                        cmd.add(glslc.toString());
                        cmd.add(is450 ? "--target-env=vulkan1.0" : "--target-env=vulkan1.2");
                        if (!is450) cmd.add("-fauto-bind-uniforms");
                        cmd.add(is450 ? "-O" : "-O0");
                        cmd.add(sf.toString());
                        cmd.add("-o");
                        cmd.add(spv.toString());
                        Process pr = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                        String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                        if (pr.waitFor() != 0) {
                            throw new com.mojang.renderpearl.util.ShaderCompileException(out.trim());
                        }
                        Process vp = new ProcessBuilder(spirvVal.toString(), "--target-env",
                            is450 ? "vulkan1.0" : "vulkan1.2", spv.toString()).redirectErrorStream(true).start();
                        String vout = new String(vp.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                        if (vp.waitFor() != 0) {
                            throw new com.mojang.renderpearl.util.ShaderCompileException(vout.trim());
                        }
                    } catch (IOException | InterruptedException ex) {
                        throw new com.mojang.renderpearl.util.ShaderCompileException(ex.getMessage());
                    }
                };
            }

            List<TerrainShaderHooks.RawHook> raw = new ArrayList<>(List.of(
                new TerrainShaderHooks.RawHook("tint", null, tintOnlyFsh),
                new TerrainShaderHooks.RawHook("shimmer", null, shimmerBothFsh),
                new TerrainShaderHooks.RawHook("ripple", rippleVsh, rippleUvOnlyFsh)
            ));
            List<TerrainShaderHooks.RawHook> badCompile = List.of(
                new TerrainShaderHooks.RawHook("bad_uv_syntax", null,
                    "// @marrow bind 0 ubo\nlayout(std140) uniform B { vec4 x; } b;\nvoid marrow_terrain_uv(inout MarrowTerrainUv u) { u.uv0 += nope; }"),
                new TerrainShaderHooks.RawHook("bad_uv_sampler0", null,
                    "void marrow_terrain_uv(inout MarrowTerrainUv u) { u.uv0 += texture(Sampler0, u.uv0).xy; }"),
                new TerrainShaderHooks.RawHook("bad_uv_sig", null,
                    "void marrow_terrain_uv(int x) {}")
            );
            if (validator != null) {
                raw.addAll(badCompile);
            }
            List<String> order = List.of("ripple", "bad_uv_syntax", "shimmer", "bad_uv_sampler0", "bad_uv_sig", "tint");
            List<TerrainShaderHooks.Diagnostic> diags = new ArrayList<>();
            TerrainShaderHooks.Plan combo = TerrainShaderHooks.buildPlan(
                raw, order, TerrainShaderHooks.MAX_GLOBAL_BINDINGS, validator, diags::add);
            check(combo.hasVertexHooks() && combo.hasUvHooks() && combo.hasPostFragmentHooks() && combo.fragMayDiscard(),
                "combined plan metadata");
            check(combo.uvHooks().size() == 2
                && "ripple".equals(combo.uvHooks().get(0).modId())
                && "shimmer".equals(combo.uvHooks().get(1).modId()),
                "UV hooks ordered topologically ripple -> shimmer");
            check(combo.fragmentHooks().size() == 3
                && "ripple".equals(combo.fragmentHooks().get(0).modId())
                && "shimmer".equals(combo.fragmentHooks().get(1).modId())
                && "tint".equals(combo.fragmentHooks().get(2).modId()),
                "fragment snippets ordered ripple -> shimmer -> tint");
            check(combo.bindings().size() == 3
                && "ripple".equals(combo.bindings().get(0).modId())
                && "shimmer".equals(combo.bindings().get(1).modId())
                && "tint".equals(combo.bindings().get(2).modId()),
                "3 global bindings (ripple shared VS/FS=0, shimmer=1, tint=2; bad_uv_syntax slot not leaked)");
            if (validator != null) {
                check(diags.size() == 3
                    && diags.stream().allMatch(d -> "TERRAIN_HOOK_REJECTED".equals(d.code()))
                    && diags.stream().anyMatch(d -> "bad_uv_syntax".equals(d.modId()))
                    && diags.stream().anyMatch(d -> "bad_uv_sampler0".equals(d.modId()))
                    && diags.stream().anyMatch(d -> "bad_uv_sig".equals(d.modId())),
                    "all 3 failing UV snippets dropped with TERRAIN_HOOK_REJECTED: " + diags);
            }

            // Verify 2-mod UV call order, read-only field restoration, macro #undef, and shadow_cutout filtering.
            String rFn = combo.uvHooks().get(0).uvEntryFn();
            String sFn = combo.uvHooks().get(1).uvEntryFn();
            String comboScf = TerrainShaderHooks.composeBloodstreamShadowCutoutFragment(bsSrc, combo);
            int runDef = comboScf.indexOf("void marrow_run_terrain_uv(");
            int rCall = comboScf.indexOf(rFn + "(u);", runDef);
            int restoreIdx = comboScf.indexOf("u = marrowThBase;", runDef);
            int sCall = comboScf.indexOf(sFn + "(u);", runDef);
            check(runDef >= 0 && rCall > runDef && restoreIdx > rCall && sCall > restoreIdx,
                "marrow_run_terrain_uv calls ripple, restores read-only fields, then calls shimmer");
            check(comboScf.contains("#undef STEP_PX") && comboScf.contains("#undef SHIFT_FN"),
                "UV snippet local macros are #undef'd");
            check(!comboScf.contains("marrow terrain hook: tint") && !comboScf.contains("marrow_run_terrain_fragment"),
                "shadow_cutout.frag omits fragment-only tint snippet and marrow_run_terrain_fragment");
            String comboBsGs = TerrainShaderHooks.composeBloodstreamGbufFragment(bsSrc, combo, false);
            check(!comboBsGs.contains("layout(early_fragment_tests) in;")
                && comboBsGs.contains("vec4(tex.rgb * vTintAo.rgb, tex.a), marrowThUv,")
                && comboBsGs.contains("u3, marrowThF.color, marrowThUv, px,"),
                "combined BS G-buffer passes clamped marrowThUv to MarrowTerrainFrag and bsEncodeTerrainGbuf");

            // 5b. Native lwjgl-shaderc defaultValidator() + BloodstreamShaderc (all 6 BS shaders + UV-only 5).
            if ("1".equals(System.getenv("MARROW_TEST_SHADERC_NATIVE"))) {
                List<TerrainShaderHooks.RawHook> natRaw = new ArrayList<>(List.of(
                    new TerrainShaderHooks.RawHook("tint", null, tintOnlyFsh),
                    new TerrainShaderHooks.RawHook("shimmer", null, shimmerBothFsh),
                    new TerrainShaderHooks.RawHook("ripple", rippleVsh, rippleUvOnlyFsh)
                ));
                natRaw.addAll(badCompile);
                List<TerrainShaderHooks.Diagnostic> natDiags = new ArrayList<>();
                TerrainShaderHooks.Plan natCombo = TerrainShaderHooks.buildPlan(
                    natRaw, order, TerrainShaderHooks.MAX_GLOBAL_BINDINGS,
                    TerrainShaderHooks.defaultValidator(), natDiags::add);
                check(natCombo.uvHooks().size() == 2 && natCombo.fragmentHooks().size() == 3
                    && natCombo.bindings().size() == 3 && natDiags.size() == 3
                    && natDiags.stream().allMatch(d -> "TERRAIN_HOOK_REJECTED".equals(d.code())),
                    "lwjgl-shaderc defaultValidator accepts valid UV hooks and rejects 3 bad UV hooks: " + natDiags);
                Path spvCache = tmp.resolve("bs-uv-cache");
                var natBc = TerrainShaderHooks.compileBloodstreamShaders(natCombo, spvCache);
                check(natBc.hasOverrides() && natBc.diagnostics().isEmpty()
                    && natBc.gbufVertSpv() != null && natBc.gbufSolidFragSpv() != null
                    && natBc.gbufCutoutFragSpv() != null && natBc.shadowSolidVertSpv() != null
                    && natBc.shadowCutoutVertSpv() != null && natBc.shadowCutoutFragSpv() != null,
                    "lwjgl-shaderc BloodstreamShaderc compiles + SPV-validates all 6 UV-hooked BS shaders: " + natBc.diagnostics());
                checkSpirvHeader(natBc.gbufVertSpv(), "natUv.gbufVertSpv");
                checkSpirvHeader(natBc.gbufSolidFragSpv(), "natUv.gbufSolidFragSpv");
                checkSpirvHeader(natBc.gbufCutoutFragSpv(), "natUv.gbufCutoutFragSpv");
                checkSpirvHeader(natBc.shadowSolidVertSpv(), "natUv.shadowSolidVertSpv");
                checkSpirvHeader(natBc.shadowCutoutVertSpv(), "natUv.shadowCutoutVertSpv");
                checkSpirvHeader(natBc.shadowCutoutFragSpv(), "natUv.shadowCutoutFragSpv");
                var natBc2 = TerrainShaderHooks.compileBloodstreamShaders(natCombo, spvCache);
                check(natBc2.shadowCutoutFragSpv() != null
                    && natBc2.shadowCutoutFragSpv().length == natBc.shadowCutoutFragSpv().length,
                    "BloodstreamShaderc disk cache hit returns matching shadow_cutout.frag SPIR-V");

                TerrainShaderHooks.Plan natUvOnly = TerrainShaderHooks.buildPlan(
                    List.of(new TerrainShaderHooks.RawHook("ripple", null, rippleUvOnlyFsh)),
                    List.of("ripple"), 8, TerrainShaderHooks.defaultValidator(), null);
                var natUvBc = TerrainShaderHooks.compileBloodstreamShaders(natUvOnly, spvCache);
                check(natUvBc.hasOverrides() && natUvBc.diagnostics().isEmpty()
                    && natUvBc.shadowSolidVertSpv() == null
                    && natUvBc.shadowCutoutVertSpv() != null && natUvBc.shadowCutoutFragSpv() != null,
                    "lwjgl-shaderc compiles UV-only BS plan (5 shaders, shadow_solid kept precompiled): " + natUvBc.diagnostics());
                System.out.println("[RenderpearlWorldBridgeTest] lwjgl-shaderc native UV hook + 6 BS shaders OK");
            }

            // 6. Real vanilla 26.4.1 + TerrainShaderAccel text invariants (run even without glslc).
            String accelVsh = null;
            String accelFsh = null;
            String accelSamp = null;
            if (rawVsh != null && rawFsh != null && rawSamp != null) {
                accelVsh = TerrainShaderAccel.rewriteTerrainVertex(rawVsh, true, true);
                accelFsh = TerrainShaderAccel.rewriteTerrainFragment(rawFsh);
                accelSamp = TerrainShaderAccel.rewriteTextureSampling(rawSamp);
                check(TerrainShaderHooks.hasVanillaFragmentAnchors(rawFsh, true, true)
                    && TerrainShaderHooks.hasVanillaFragmentAnchors(accelFsh, true, true),
                    "real 26.4.1 raw and accel core/terrain.fsh match UV+frag anchors");

                // 0 UV hooks preserves raw and accel sample expressions verbatim.
                check(TerrainShaderHooks.composeVanillaFragment(rawFsh, fragOnly).contains(TerrainShaderAccel.VANILLA_FSH_SAMPLE)
                    && TerrainShaderHooks.composeVanillaFragment(accelFsh, fragOnly).contains(TerrainShaderAccel.FAST_FSH_SAMPLE),
                    "0 UV hooks leaves raw and accel core/terrain.fsh sampling untouched");

                String uvOnlyAccV = TerrainShaderHooks.composeVanillaVertex(accelVsh, uvOnly);
                String uvOnlyAccF = TerrainShaderHooks.composeVanillaFragment(accelFsh, uvOnly);
                String uvOnlyRawF = TerrainShaderHooks.composeVanillaFragment(rawFsh, uvOnly);
                check(uvOnlyAccV.contains(TerrainShaderAccel.COMPACT_QUAD_MARKER)
                    && uvOnlyAccV.contains(TerrainShaderAccel.TERRAIN_MVP_MARKER)
                    && uvOnlyAccV.contains("texelFetch(vb, bBase + 3).zw")
                    && uvOnlyAccV.contains("shortIdx != 0xFFFFu"),
                    "UV-hooked accel vsh keeps compact 64 B quads + MVP + compact UV bounds helper");
                int duPos = uvOnlyAccF.indexOf("vec2 marrowThDu = dFdx(texCoord0);");
                int runPos = uvOnlyAccF.indexOf("marrow_run_terrain_uv(marrowThU);");
                int sampPos = uvOnlyAccF.indexOf("marrowThSampleRGSSFast(Sampler0, marrowThUv,");
                check(duPos >= 0 && runPos > duPos && sampPos > runPos
                    && uvOnlyAccF.contains("marrowThSampleNearestFast(Sampler0, marrowThUv,")
                    && uvOnlyAccF.contains("marrowSampleNearestInv(")
                    && uvOnlyAccF.contains("textureSize(Sampler0, 0)")
                    && uvOnlyAccF.contains("marrowThClampUv(marrowThU.uv0, texCoord0, marrowThUvBounds, marrowThAtlasSize)")
                    && !uvOnlyAccF.contains("dFdx(marrowThUv)")
                    && !uvOnlyAccF.contains("marrow_run_terrain_fragment"),
                    "UV-only accel fsh keeps fast sampling, untouched texCoord0 grads, and host clamp");
                check(uvOnlyRawF.contains("marrowThSampleRGSSStd(Sampler0, marrowThUv,")
                    && uvOnlyRawF.contains("marrowThSampleNearestStd(Sampler0, marrowThUv,")
                    && !uvOnlyRawF.contains("marrowThSampleRGSSFast"),
                    "UV-only raw fsh uses std derivative-preserving sampleNearest/RGSS helpers");

                String comboRawF = TerrainShaderHooks.composeVanillaFragment(rawFsh, combo);
                check(comboRawF.contains("color, marrowThUv, marrowThUv2,")
                    && comboRawF.indexOf("bool marrowThIsCutout = true;")
                        == comboRawF.lastIndexOf("bool marrowThIsCutout = true;"),
                    "combined vanilla fsh passes clamped marrowThUv to MarrowTerrainFrag without redeclaring marrowThIsCutout");

                var vkInfo = new com.mojang.renderpearl.api.device.DeviceInfo(
                    "test", "test", "test", true, "Vulkan", 1f, null, null, java.util.Set.of(), null, null);
                String uvOnlyEz = TerrainShaderAccel.transformBeforeCompile(
                    uvOnlyAccF, com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT,
                    net.minecraft.client.renderer.ShaderDefines.EMPTY, vkInfo);
                check(uvOnlyEz.contains("early_fragment_tests"), "non-discarding UV-only fsh keeps early_fragment_tests");
                String comboAccF = TerrainShaderHooks.composeVanillaFragment(accelFsh, combo);
                String comboEz = TerrainShaderAccel.transformBeforeCompile(
                    comboAccF, com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT,
                    net.minecraft.client.renderer.ShaderDefines.EMPTY, vkInfo);
                check(!comboEz.contains("early_fragment_tests"), "discarding combined UV+frag fsh suppresses early_fragment_tests");
            }

            if (glslc == null || spirvVal == null || spirvCross == null) {
                if ("1".equals(System.getenv("MARROW_REQUIRE_GLSLC"))) {
                    throw new AssertionError("FAIL: MARROW_REQUIRE_GLSLC=1 but glslc/spirv-val/spirv-cross missing");
                }
                return;
            }

            // 7a. Compile + spirv-val + MSL 3.0 + reflect all Bloodstream v2 shaders for UV-only and combined plans.
            String[][] bsCases = {
                {"uvo_gbuf_v", ".vert", TerrainShaderHooks.composeBloodstreamGbufVertex(bsSrc, uvOnly)},
                {"uvo_gbuf_s", ".frag", uvOnlyBsGs},
                {"uvo_gbuf_c", ".frag", uvOnlyBsGc},
                {"uvo_sh_c_v", ".vert", TerrainShaderHooks.composeBloodstreamShadowCutoutVertex(bsSrc, uvOnly)},
                {"uvo_sh_c_f", ".frag", uvOnlyBsScf},
                {"cmb_gbuf_v", ".vert", TerrainShaderHooks.composeBloodstreamGbufVertex(bsSrc, combo)},
                {"cmb_gbuf_s", ".frag", comboBsGs},
                {"cmb_gbuf_c", ".frag", TerrainShaderHooks.composeBloodstreamGbufFragment(bsSrc, combo, true)},
                {"cmb_sh_s_v", ".vert", TerrainShaderHooks.composeBloodstreamShadowSolidVertex(bsSrc, combo)},
                {"cmb_sh_c_v", ".vert", TerrainShaderHooks.composeBloodstreamShadowCutoutVertex(bsSrc, combo)},
                {"cmb_sh_c_f", ".frag", comboScf},
            };
            java.util.Map<String, com.google.gson.JsonObject> bsRefl = new java.util.HashMap<>();
            for (String[] c : bsCases) {
                Path sf = tmp.resolve(c[0] + c[1]);
                Path spv = tmp.resolve(c[0] + ".spv");
                Path msl = tmp.resolve(c[0] + ".metal");
                Path json = tmp.resolve(c[0] + ".json");
                Files.writeString(sf, c[2], StandardCharsets.UTF_8);
                runTool(List.of(glslc.toString(), "--target-env=vulkan1.0", "-O", "-Werror", sf.toString(), "-o", spv.toString()),
                    "glslc " + c[0]);
                runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.0", spv.toString()),
                    "spirv-val " + c[0]);
                List<String> mslCmd = new ArrayList<>(List.of(
                    spirvCross.toString(), spv.toString(), "--msl", "--msl-version", "30000",
                    "--msl-decoration-binding", "--msl-texture-buffer-native"));
                if (".vert".equals(c[1])) mslCmd.add("--flip-vert-y");
                mslCmd.add("--output");
                mslCmd.add(msl.toString());
                runTool(mslCmd, "spirv-cross MSL 3.0 " + c[0]);
                runTool(List.of(spirvCross.toString(), spv.toString(), "--reflect", "--output", json.toString()),
                    "spirv-cross reflect " + c[0]);
                var root = com.google.gson.JsonParser.parseString(Files.readString(json, StandardCharsets.UTF_8)).getAsJsonObject();
                bsRefl.put(c[0], root);
                for (String cat : new String[] {"ubos", "textures"}) {
                    if (!root.has(cat)) continue;
                    for (var el : root.getAsJsonArray(cat)) {
                        var obj = el.getAsJsonObject();
                        int set = obj.get("set").getAsInt();
                        int b = obj.get("binding").getAsInt();
                        check(set == 0 && b >= 0 && b <= 15, c[0] + " descriptor set=" + set + " binding=" + b + " in 0..15");
                        if ("cmb_sh_c_f".equals(c[0])) {
                            check(b != 6, "shadow_cutout.frag does not reflect fragment-only tint binding (6)");
                        }
                    }
                }
            }
            // Verify VS->FS varying interface matching for UV-hooked BS shadow_terrain_cutout and G-buffer.
            checkVaryingsCovered(bsRefl.get("uvo_sh_c_v"), bsRefl.get("uvo_sh_c_f"), "uvo_shadow_cutout");
            checkVaryingsCovered(bsRefl.get("cmb_sh_c_v"), bsRefl.get("cmb_sh_c_f"), "cmb_shadow_cutout");
            checkVaryingsCovered(bsRefl.get("uvo_gbuf_v"), bsRefl.get("uvo_gbuf_c"), "uvo_gbuf_cutout");
            checkVaryingsCovered(bsRefl.get("cmb_gbuf_v"), bsRefl.get("cmb_gbuf_s"), "cmb_gbuf_solid");

            // 7b. Compile + spirv-val + MSL 3.0 + reflect real 26.4.1 vanilla and TerrainShaderAccel variants.
            if (rawVsh != null && rawFsh != null && rawSamp != null) {
                String[][] variants = {
                    {"uvo_raw_solid", "uvo", "raw", "-DMULTIDRAW_TERRAIN"},
                    {"uvo_raw_cutout", "uvo", "raw", "-DALPHA_CUTOUT=0.5", "-DIMPROVED_FOG", "-DCLOUDS_IN_FOG", "-DCHECK_WATER_MASK"},
                    {"uvo_acc_solid", "uvo", "acc", "-DMULTIDRAW_TERRAIN"},
                    {"uvo_acc_cutout", "uvo", "acc", "-DMULTIDRAW_TERRAIN", "-DALPHA_CUTOUT=0.5"},
                    {"uvo_acc_stdsamp", "uvo", "acc_std", "-DMULTIDRAW_TERRAIN", "-DALPHA_CUTOUT=0.5"},
                    {"uvo_acc_oit", "uvo", "acc", "-DMULTIDRAW_TERRAIN", "-DOIT_ALPHA_ONLY"},
                    {"cmb_raw_cutout", "cmb", "raw", "-DALPHA_CUTOUT=0.5", "-DIMPROVED_FOG"},
                    {"cmb_acc_solid", "cmb", "acc", "-DMULTIDRAW_TERRAIN"},
                    {"cmb_acc_cutout", "cmb", "acc", "-DMULTIDRAW_TERRAIN", "-DALPHA_CUTOUT=0.5", "-DIMPROVED_FOG"},
                    {"cmb_acc_stdsamp", "cmb", "acc_std", "-DMULTIDRAW_TERRAIN"},
                    {"cmb_acc_oit", "cmb", "acc", "-DMULTIDRAW_TERRAIN", "-DOIT_ALPHA_ONLY"},
                };
                for (String[] vr : variants) {
                    String tag = vr[0];
                    TerrainShaderHooks.Plan p = "uvo".equals(vr[1]) ? uvOnly : combo;
                    String mode = vr[2];
                    boolean useAcc = !"raw".equals(mode);
                    java.util.Map<String, String> incOv = "acc".equals(mode)
                        ? java.util.Map.of("texture_sampling.glsl", accelSamp) : java.util.Map.of();
                    String vsText = inlineMinecraftIncludes(
                        TerrainShaderHooks.composeVanillaVertex(useAcc ? accelVsh : rawVsh, p), incOv);
                    String fsText = inlineMinecraftIncludes(
                        TerrainShaderHooks.composeVanillaFragment(useAcc ? accelFsh : rawFsh, p), incOv);
                    com.google.gson.JsonObject[] refl = new com.google.gson.JsonObject[2];
                    for (int st = 0; st < 2; st++) {
                        String ext = st == 0 ? ".vert" : ".frag";
                        Path sf = tmp.resolve(tag + ext);
                        Path spv = tmp.resolve(tag + ext + ".spv");
                        Path msl = tmp.resolve(tag + ext + ".metal");
                        Path json = tmp.resolve(tag + ext + ".json");
                        Files.writeString(sf, st == 0 ? vsText : fsText, StandardCharsets.UTF_8);
                        List<String> cmd = new ArrayList<>(List.of(
                            glslc.toString(), "--target-env=vulkan1.2", "-fauto-bind-uniforms", "-g", "-O0",
                            "-DPER_FACE_INCREMENT=2", "-DPER_BAKED_FACE_INCREMENT=8", "-DPER_BAKED_FACE_VERTEX_INCREMENT=2"));
                        for (int di = 3; di < vr.length; di++) cmd.add(vr[di]);
                        cmd.add(sf.toString());
                        cmd.add("-o");
                        cmd.add(spv.toString());
                        runTool(cmd, "glslc " + tag + ext);
                        runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.2", spv.toString()),
                            "spirv-val " + tag + ext);
                        List<String> mslCmd = new ArrayList<>(List.of(
                            spirvCross.toString(), spv.toString(), "--msl", "--msl-version", "30000",
                            "--msl-decoration-binding", "--msl-texture-buffer-native"));
                        if (st == 0) mslCmd.add("--flip-vert-y");
                        mslCmd.add("--output");
                        mslCmd.add(msl.toString());
                        runTool(mslCmd, "spirv-cross MSL 3.0 " + tag + ext);
                        runTool(List.of(spirvCross.toString(), spv.toString(), "--reflect", "--output", json.toString()),
                            "spirv-cross reflect " + tag + ext);
                        refl[st] = com.google.gson.JsonParser.parseString(Files.readString(json, StandardCharsets.UTF_8)).getAsJsonObject();
                    }
                    checkVaryingsCovered(refl[0], refl[1], tag);
                }
            }
        } finally {
            try (var walk = Files.walk(tmp)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> {
                    try { Files.deleteIfExists(f); } catch (IOException ignored) {}
                });
            }
        }
    }

    private static void checkVaryingsCovered(
        com.google.gson.JsonObject vsRefl,
        com.google.gson.JsonObject fsRefl,
        String label
    ) {
        java.util.Set<Integer> vsOut = new java.util.HashSet<>();
        if (vsRefl != null && vsRefl.has("outputs")) {
            for (var el : vsRefl.getAsJsonArray("outputs")) {
                var obj = el.getAsJsonObject();
                if (obj.has("location")) vsOut.add(obj.get("location").getAsInt());
            }
        }
        if (fsRefl != null && fsRefl.has("inputs")) {
            for (var el : fsRefl.getAsJsonArray("inputs")) {
                var obj = el.getAsJsonObject();
                if (obj.has("location")) {
                    int loc = obj.get("location").getAsInt();
                    check(vsOut.contains(loc), label + " FS input location " + loc + " provided by VS outputs " + vsOut);
                }
            }
        }
    }

    private static void testV32InstancedPipelineAndRingedBuffer() throws IOException, InterruptedException {
        // 1. Constants, CreateInfo layout, Renderpearl limits, and Metal 3 slot/format compatibility.
        check(RenderpearlWorldBridge.HANDLE_DYN_INST_VBO == 0x4000_000EL, "HANDLE_DYN_INST_VBO == 0x4000_000E");
        check(RenderpearlWorldBridge.DYN_INST_VBO_BYTES == 1024 * 1024, "DYN_INST_VBO_BYTES == 1 MiB");
        check(RenderpearlBuiltinPipelines.V32_PUSH_BYTES == 0, "V32_PUSH_BYTES == 0");
        check(RenderpearlBuiltinPipelines.V32_INSTANCE_STRIDE == 112, "V32_INSTANCE_STRIDE == 112");
        check((RenderpearlBuiltinPipelines.V32_INSTANCE_STRIDE & 15) == 0, "V32_INSTANCE_STRIDE is 16-byte aligned");

        ClassLoader cl = RenderpearlWorldBridgeTest.class.getClassLoader();
        var dummySpv = (com.mojang.renderpearl.api.pipeline.SpvModule) Proxy.newProxyInstance(
            cl, new Class<?>[] {com.mojang.renderpearl.api.pipeline.SpvModule.class}, (p, m, a) -> null);
        var layout = com.mojang.renderpearl.api.pipeline.RenderPassLayout.simple("v32_t", GpuFormat.RGBA8_UNORM);
        var ciOpaque = RenderpearlBuiltinPipelines.v32CreateInfo("marrow:v32_opaque", dummySpv, dummySpv, layout, true, null);
        var ciTrans = RenderpearlBuiltinPipelines.v32CreateInfo(
            "marrow:v32_translucent", dummySpv, dummySpv, layout, false,
            com.mojang.renderpearl.api.pipeline.BlendFunction.TRANSLUCENT);
        check(ciOpaque.pushConstantsSize() == 0, "v32 opaque declares 0 push constants");
        check(ciOpaque.depthStencilState().writeDepth(), "v32 opaque enables writeDepth");
        check(ciOpaque.colorTargetStates().get(0).blendFunction().isEmpty(), "v32 opaque has no blend");
        check(!ciTrans.depthStencilState().writeDepth(), "v32 translucent disables writeDepth");
        check(ciTrans.colorTargetStates().get(0).blendFunction().isPresent(), "v32 translucent enables blend");

        var vbs = ciOpaque.vertexBuffers();
        check(vbs.size() == 2 && vbs.size() <= CompiledRenderPipeline.CreateInfo.MAX_VERTEX_BUFFERS,
            "v32 uses 2 vertex buffers within MAX_VERTEX_BUFFERS");
        check(vbs.get(0).bufferSlot() == 0 && vbs.get(0).stride() == 32 && vbs.get(0).stepRate() == 0,
            "v32 slot 0 is per-vertex 32 B");
        check(vbs.get(1).bufferSlot() == 1 && vbs.get(1).stride() == 112 && vbs.get(1).stepRate() == 1,
            "v32 slot 1 is per-instance 112 B (stepRate=1)");
        for (var vb : vbs) {
            check(vb.stride() % CompiledRenderPipeline.CreateInfo.MIN_VERTEX_STRIDE_ALIGNMENT == 0,
                "v32 vb stride aligned");
            int mtlSlot = com.marrow.mc264.metal.MetalNative.VBO_SLOT_BASE + vb.bufferSlot();
            check(mtlSlot >= 16 && mtlSlot < 30, "v32 Metal VBO slot below push-constant slot 30: " + mtlSlot);
        }
        var vas = ciOpaque.attribBindings();
        check(vas.size() == 12 && vas.size() <= CompiledRenderPipeline.CreateInfo.MAX_VERTEX_ATTRIBS,
            "v32 uses 12 vertex attributes within MAX_VERTEX_ATTRIBS");
        for (int i = 0; i < vas.size(); i++) {
            var va = vas.get(i);
            check(va.location() == i, "v32 attrib location contiguous: " + i);
            check(com.marrow.mc264.metal.MetalNative.mapVertexFormat(va.format()) != 0,
                "v32 attrib format supported by MetalNative: " + va.format());
            if (i >= 5) {
                int expOff = (i - 5) * 16;
                GpuFormat expFmt = i == 11 ? GpuFormat.RGBA32_UINT : GpuFormat.RGBA32_FLOAT;
                check(va.bufferSlot() == 1 && va.offset() == expOff && va.format() == expFmt,
                    "v32 instance attrib loc=" + i + " slot/off/fmt");
                check(va.offset() % va.format().byteAlignment() == 0
                    && va.offset() + va.format().blockSize() <= RenderpearlBuiltinPipelines.V32_INSTANCE_STRIDE,
                    "v32 instance attrib loc=" + i + " aligned and inside 112 B stride");
            }
        }
        check(ciOpaque.uniforms().size() == 5, "v32 declares 5 uniforms (u0..u4)");
        var u4 = ciOpaque.uniforms().get(4);
        check("u4".equals(u4.name()) && u4.binding() == 4
            && u4.type() == com.mojang.renderpearl.api.pipeline.UniformType.UNIFORM_BUFFER,
            "v32 u4 is FogUbo UNIFORM_BUFFER at binding 4");
        for (var u : ciOpaque.uniforms()) {
            check(u.binding() >= 0 && u.binding() < com.marrow.mc264.metal.MetalNative.VBO_SLOT_BASE,
                "v32 uniform binding below Metal VBO_SLOT_BASE: " + u.binding());
        }

        // 2. Built-in buffer reservation, lazy 0-instance allocation, 3-frame ring WAR safety,
        //    per-batch slot-1 offset slicing (firstInstance=0), non-zero firstInstance forwarding,
        //    OOB write quarantine, resetUserResources preservation, and close() cleanup.
        List<RecordingBuffer> instBufs = new ArrayList<>();
        List<RecordingBuffer> allBufs = new ArrayList<>();
        List<GpuBuffer> frameWrittenInstBuf = new ArrayList<>();
        List<GpuBufferSlice> slot1Slices = new ArrayList<>();
        List<int[]> drawIndexedCalls = new ArrayList<>();
        boolean[] inPass = {false};
        var passProxy = (com.mojang.renderpearl.api.commands.RenderPass) Proxy.newProxyInstance(
            cl, new Class<?>[] {com.mojang.renderpearl.api.commands.RenderPass.class}, (p, m, a) -> {
                String mn = m.getName();
                if ("setVertexBuffer".equals(mn)) {
                    int slot = (Integer) a[0];
                    GpuBufferSlice sl = (GpuBufferSlice) a[1];
                    if (slot == 1) slot1Slices.add(sl);
                } else if ("drawIndexed".equals(mn)) {
                    drawIndexedCalls.add(new int[] {
                        (Integer) a[0], (Integer) a[1], (Integer) a[2], (Integer) a[3], (Integer) a[4]
                    });
                } else if ("close".equals(mn)) {
                    inPass[0] = false;
                }
                return null;
            });
        CommandEncoder enc = (CommandEncoder) Proxy.newProxyInstance(
            cl, new Class<?>[] {CommandEncoder.class}, (p, m, a) -> {
                String mn = m.getName();
                if ("writeToBuffer".equals(mn)) {
                    check(!inPass[0], "writeToBuffer must occur outside RenderPass");
                    GpuBufferSlice sl = (GpuBufferSlice) a[0];
                    ByteBuffer src = (ByteBuffer) a[1];
                    int rem = src.remaining();
                    if (sl.buffer() instanceof RecordingBuffer rb) {
                        check(!rb.closed, "writeToBuffer targets live buffer " + rb.label);
                        src.duplicate().get(rb.bytes, (int) sl.offset(), rem);
                        rb.writeCount++;
                        if (rb.label.startsWith("marrow_dyn_inst_vbo_")) {
                            frameWrittenInstBuf.add(rb);
                        }
                    }
                } else if ("createRenderPass".equals(mn)) {
                    check(!inPass[0], "no nested RenderPass");
                    inPass[0] = true;
                    return passProxy;
                }
                return null;
            });
        var dev = (com.mojang.renderpearl.api.device.GpuDevice) Proxy.newProxyInstance(
            cl, new Class<?>[] {com.mojang.renderpearl.api.device.GpuDevice.class}, (p, m, a) -> {
                String mn = m.getName();
                if ("createCommandEncoder".equals(mn)) return enc;
                if ("createBuffer".equals(mn)) {
                    String label = a[0] instanceof java.util.function.Supplier<?> sup ? String.valueOf(sup.get()) : String.valueOf(a[0]);
                    RecordingBuffer rb = new RecordingBuffer(label, (Integer) a[1], ((Long) a[2]).intValue());
                    allBufs.add(rb);
                    if (label.startsWith("marrow_dyn_inst_vbo_")) instBufs.add(rb);
                    return rb;
                }
                if ("createTexture".equals(mn)) {
                    String label = a[0] instanceof java.util.function.Supplier<?> sup ? String.valueOf(sup.get()) : String.valueOf(a[0]);
                    return new FakeTexture(label, (Integer) a[3], (Integer) a[4]);
                }
                if ("createTextureView".equals(mn)) return new FakeTextureView((GpuTexture) a[0]);
                if ("createSampler".equals(mn)) return new FakeSampler();
                return null;
            });

        FakeTextureView colorView = new FakeTextureView(new FakeTexture("main", 64, 64));
        var rfs = new com.marrow.hostcore.RenderFrameSync();
        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            boolean regRejected = false;
            try {
                bridge.registerBuffer(RenderpearlWorldBridge.HANDLE_DYN_INST_VBO, new FakeBuffer(64L));
            } catch (IllegalArgumentException expected) {
                regRejected = true;
            }
            check(regRejected, "registerBuffer rejects HANDLE_DYN_INST_VBO");
            check(!bridge.destroyBuffer(RenderpearlWorldBridge.HANDLE_DYN_INST_VBO),
                "destroyBuffer ignores HANDLE_DYN_INST_VBO");
            check(bridge.buffer(RenderpearlWorldBridge.HANDLE_DYN_INST_VBO) == null,
                "HANDLE_DYN_INST_VBO is null before first active flush");

            // RES_CREATE_BUFFER targeting HANDLE_DYN_INST_VBO must not allocate or leak a GpuBuffer.
            bridge.enqueueResourceCommand(resCreateBuf(
                (int) RenderpearlWorldBridge.HANDLE_DYN_INST_VBO, GpuBuffer.USAGE_VERTEX, 256));
            bridge.flushQueued(dev, colorView, null, 64, 64, rfs, null, false);
            check(allBufs.isEmpty(), "RES_CREATE_BUFFER ignores HANDLE_DYN_INST_VBO without allocating");

            // 0-instance frame (no DYN_INST_VBO touch) never allocates dynInstVboRing.
            long pipeH = 100L;
            long vboH = 101L;
            long iboH = 102L;
            bridge.registerPipeline(pipeH, new FakePipeline());
            bridge.registerBuffer(vboH, new FakeBuffer(1024L));
            bridge.registerBuffer(iboH, new FakeBuffer(256L));
            MemorySegment zeroInst = new MrhiBuilder()
                .beginColorPass(64, 64, 0, 0f)
                .setPipeline(pipeH)
                .draw(3, 1)
                .endPass()
                .build();
            bridge.enqueueStream(zeroInst);
            bridge.flushQueued(dev, colorView, null, 64, 64, rfs, null, false);
            check(instBufs.isEmpty(), "0-instance frame does not allocate dynInstVboRing");

            // 4 consecutive instanced frames: 3 distinct ring slots, then slot 0 reused on frame 3.
            int stride = RenderpearlBuiltinPipelines.V32_INSTANCE_STRIDE;
            for (int f = 0; f < 4; f++) {
                byte[] payload = new byte[8 * stride];
                java.util.Arrays.fill(payload, (byte) (0x10 + f));
                MemorySegment st = new MrhiBuilder()
                    .writeBuf(RenderpearlWorldBridge.HANDLE_DYN_INST_VBO, payload)
                    .beginColorPass(64, 64, 0, 0f)
                    .setPipeline(pipeH)
                    .setVbo(0, vboH, 0L, 0L)
                    .setIbo(iboH, 1)
                    .setVbo(1, RenderpearlWorldBridge.HANDLE_DYN_INST_VBO, 0L, 3L * stride)
                    .drawIndexed(36, 3, 0, 0, 0)
                    .setVbo(1, RenderpearlWorldBridge.HANDLE_DYN_INST_VBO, 3L * stride, 5L * stride)
                    .drawIndexed(12, 5, 0, 0, 0)
                    .endPass()
                    .build();
                bridge.enqueueStream(st);
                bridge.flushQueued(dev, colorView, null, 64, 64, rfs, null, false);
            }
            check(bridge.failedStreams() == 0L, "all 4 instanced frames replayed cleanly");
            check(instBufs.size() == 3, "dynInstVboRing allocates exactly 3 slots (got " + instBufs.size() + ")");
            for (RecordingBuffer rb : instBufs) {
                check(rb.size() == RenderpearlWorldBridge.DYN_INST_VBO_BYTES, "ring slot is 1 MiB");
                check(rb.usage() == (GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST),
                    "ring slot has USAGE_VERTEX | USAGE_COPY_DST");
            }
            check(frameWrittenInstBuf.size() == 4, "4 instance buffer writes recorded");
            check(frameWrittenInstBuf.get(0) != frameWrittenInstBuf.get(1)
                && frameWrittenInstBuf.get(1) != frameWrittenInstBuf.get(2)
                && frameWrittenInstBuf.get(0) != frameWrittenInstBuf.get(2),
                "frames 0..2 use 3 distinct ring buffers (no WAR hazard)");
            check(frameWrittenInstBuf.get(3) == frameWrittenInstBuf.get(0),
                "frame 3 wraps cleanly back to frame 0's ring buffer");
            // Frames 1 and 2 must still retain their own bytes after frame 3 overwrote frame 0's slot.
            check(((RecordingBuffer) frameWrittenInstBuf.get(1)).bytes[0] == 0x11
                && ((RecordingBuffer) frameWrittenInstBuf.get(2)).bytes[0] == 0x12
                && ((RecordingBuffer) frameWrittenInstBuf.get(3)).bytes[0] == 0x13,
                "in-flight ring slots are not clobbered by later frames");
            check(slot1Slices.size() == 8 && drawIndexedCalls.size() == 8, "2 batches per frame recorded");
            for (int f = 0; f < 4; f++) {
                GpuBufferSlice s0 = slot1Slices.get(f * 2);
                GpuBufferSlice s1 = slot1Slices.get(f * 2 + 1);
                check(s0.buffer() == frameWrittenInstBuf.get(f) && s0.offset() == 0L && s0.length() == 3L * stride,
                    "frame " + f + " batch 0 slot-1 slice matches");
                check(s1.buffer() == frameWrittenInstBuf.get(f) && s1.offset() == 3L * stride && s1.length() == 5L * stride,
                    "frame " + f + " batch 1 slot-1 slice matches");
                check((s1.offset() & 15L) == 0L, "batch 1 slot-1 offset is 16-byte aligned");
                int[] d0 = drawIndexedCalls.get(f * 2);
                int[] d1 = drawIndexedCalls.get(f * 2 + 1);
                check(d0[0] == 36 && d0[1] == 3 && d0[4] == 0, "batch 0 drawIndexed(36, 3, 0, 0, 0)");
                check(d1[0] == 12 && d1[1] == 5 && d1[4] == 0, "batch 1 drawIndexed(12, 5, 0, 0, 0)");
            }

            // Replayer still forwards explicit non-zero firstInstance when a stream requests it.
            drawIndexedCalls.clear();
            MemorySegment fInstStream = new MrhiBuilder()
                .beginColorPass(64, 64, 0, 0f)
                .setPipeline(pipeH)
                .setVbo(0, vboH, 0L, 0L)
                .setIbo(iboH, 1)
                .setVbo(1, RenderpearlWorldBridge.HANDLE_DYN_INST_VBO, 0L, 10L * stride)
                .drawIndexed(6, 2, 0, 0, 7)
                .endPass()
                .build();
            bridge.enqueueStream(fInstStream);
            bridge.flushQueued(dev, colorView, null, 64, 64, rfs, null, false);
            check(drawIndexedCalls.size() == 1 && drawIndexedCalls.get(0)[1] == 2 && drawIndexedCalls.get(0)[4] == 7,
                "replayer forwards explicit firstInstance=7");

            // Out-of-bounds CMD_WRITE_BUFFER into HANDLE_DYN_INST_VBO is quarantined cleanly.
            int writesBefore = frameWrittenInstBuf.size();
            MemorySegment oob = new MrhiBuilder()
                .writeBufAt(RenderpearlWorldBridge.HANDLE_DYN_INST_VBO,
                    RenderpearlWorldBridge.DYN_INST_VBO_BYTES - 16L, new byte[32])
                .build();
            bridge.enqueueStream(oob);
            bridge.flushQueued(dev, colorView, null, 64, 64, rfs, null, false);
            check(bridge.failedStreams() == 1L && frameWrittenInstBuf.size() == writesBefore,
                "OOB DYN_INST_VBO write is quarantined before reaching encoder");

            // resetUserResources preserves host-owned dynInstVboRing.
            bridge.resetUserResources();
            for (RecordingBuffer rb : instBufs) {
                check(!rb.closed, "resetUserResources preserves " + rb.label);
            }
        }
        for (RecordingBuffer rb : instBufs) {
            check(rb.closed && rb.closeCount == 1, "close() closes " + rb.label + " once");
        }

        // 3. Embedded v32.vert / v32.frag SPIR-V + shader source validation (Vulkan 1.0 + MSL 3.0 + reflection).
        byte[] embeddedV32 = RenderpearlBuiltinPipelines.v32VertSpv();
        check(embeddedV32.length >= 20 && (embeddedV32.length & 3) == 0, "embedded v32.vert SPIR-V aligned");
        int magic = ByteBuffer.wrap(embeddedV32, 0, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        check(magic == RenderpearlWorldBridge.SPIRV_MAGIC, "embedded v32.vert SPIR-V magic");
        byte[] embeddedV32Frag = RenderpearlBuiltinPipelines.v32FragSpv();
        byte[] embeddedV32CutoutFrag = RenderpearlBuiltinPipelines.v32CutoutFragSpv();
        checkSpirvHeader(embeddedV32Frag, "embedded v32.frag");
        checkSpirvHeader(embeddedV32CutoutFrag, "embedded v32.cutout.frag");

        Path glslc = findShaderTool("glslc");
        Path spirvVal = findShaderTool("spirv-val");
        Path spirvCross = findShaderTool("spirv-cross");
        if (glslc == null || spirvVal == null || spirvCross == null) {
            if ("1".equals(System.getenv("MARROW_REQUIRE_GLSLC"))) {
                throw new AssertionError("FAIL: MARROW_REQUIRE_GLSLC=1 but glslc/spirv-val/spirv-cross missing");
            }
            System.out.println("[RenderpearlWorldBridgeTest] NOTE: glslc/spirv-val/spirv-cross not found; skipped v32 SPIR-V/MSL compile");
            return;
        }
        Path tmp = Files.createTempDirectory("marrow-v32-inst-");
        try {
            List<Path> vertSpvs = new ArrayList<>();
            Path embSpv = tmp.resolve("v32.embedded.vert.spv");
            Files.write(embSpv, embeddedV32);
            vertSpvs.add(embSpv);

            Path shDir = Path.of("host", "src", "mc264", "shaders");
            if (Files.isRegularFile(shDir.resolve("v32.vert"))) {
                Path srcSpv = tmp.resolve("v32.src.vert.spv");
                runTool(List.of(glslc.toString(), "--target-env=vulkan1.0", "-O", "-Werror",
                    shDir.resolve("v32.vert").toString(), "-o", srcSpv.toString()), "glslc v32.vert");
                vertSpvs.add(srcSpv);
            }
            List<Path> fragSpvs = new ArrayList<>();
            Path embFrag = tmp.resolve("v32.embedded.frag.spv");
            Path embCutFrag = tmp.resolve("v32.embedded.cutout.frag.spv");
            Files.write(embFrag, embeddedV32Frag);
            Files.write(embCutFrag, embeddedV32CutoutFrag);
            fragSpvs.add(embFrag);
            fragSpvs.add(embCutFrag);
            if (Files.isRegularFile(shDir.resolve("v32.frag"))) {
                Path fSpv = tmp.resolve("v32.src.frag.spv");
                runTool(List.of(glslc.toString(), "--target-env=vulkan1.0", "-O", "-Werror",
                    shDir.resolve("v32.frag").toString(), "-o", fSpv.toString()), "glslc v32.frag");
                fragSpvs.add(fSpv);
                Path fcSpv = tmp.resolve("v32.src.cutout.frag.spv");
                runTool(List.of(glslc.toString(), "--target-env=vulkan1.0", "-O", "-Werror", "-DV32_CUTOUT",
                    shDir.resolve("v32.frag").toString(), "-o", fcSpv.toString()), "glslc v32.frag -DV32_CUTOUT");
                fragSpvs.add(fcSpv);
            }
            for (Path spv : fragSpvs) {
                String tag = spv.getFileName().toString();
                boolean isCutout = tag.contains("cutout");
                runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.0", spv.toString()), "spirv-val " + tag);
                Path refl = tmp.resolve(tag + ".json");
                runTool(List.of(spirvCross.toString(), spv.toString(), "--reflect", "--output", refl.toString()),
                    "spirv-cross reflect " + tag);
                String json = Files.readString(refl, StandardCharsets.UTF_8);
                check(!json.contains("\"push_constants\""), tag + " has zero push constants");
                check(json.contains("\"block_size\" : 528") || json.contains("\"block_size\": 528"),
                    tag + " reflects LightsUbo (528 B)");
                check(json.contains("\"block_size\" : 32") || json.contains("\"block_size\": 32"),
                    tag + " reflects FogUbo (32 B)");
                check(json.contains("\"binding\" : 4") || json.contains("\"binding\": 4"),
                    tag + " reflects FogUbo at binding 4");
                Path msl = tmp.resolve(tag + ".metal");
                runTool(List.of(spirvCross.toString(), "--msl", "--msl-version", "30000",
                    "--msl-decoration-binding", "--msl-texture-buffer-native",
                    spv.toString(), "--output", msl.toString()), "spirv-cross MSL 3.0 " + tag);
                String mslSrc = Files.readString(msl, StandardCharsets.UTF_8);
                check(mslSrc.contains("[[buffer(3)]]") && mslSrc.contains("[[buffer(4)]]"),
                    tag + " MSL binds u3 and u4");
                check(!mslSrc.contains("[[buffer(16)]]") && !mslSrc.contains("[[buffer(17)]]")
                    && !mslSrc.contains("[[buffer(30)]]"),
                    tag + " MSL does not collide with VBO slots 16/17 or push-constant slot 30");
                int fogFlagIdx = mslSrc.indexOf("256u");
                check(fogFlagIdx >= 0 && mslSrc.indexOf("mix(", fogFlagIdx) > fogFlagIdx,
                    tag + " MSL gates fog mix on MESH_FLAG_FOG (256u)");
                int discardIdx = mslSrc.indexOf("discard_fragment()");
                if (isCutout) {
                    check(discardIdx >= 0 && discardIdx < fogFlagIdx,
                        tag + " MSL discards cutout alpha before fog blend");
                } else {
                    check(discardIdx < 0, tag + " MSL has zero discard for opaque TBDR HSR");
                }
            }
            for (Path spv : vertSpvs) {
                String tag = spv.getFileName().toString();
                runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.0", spv.toString()), "spirv-val " + tag);
                Path refl = tmp.resolve(tag + ".json");
                runTool(List.of(spirvCross.toString(), spv.toString(), "--reflect", "--output", refl.toString()),
                    "spirv-cross reflect " + tag);
                String json = Files.readString(refl, StandardCharsets.UTF_8);
                check(!json.contains("\"push_constants\""), tag + " has zero push constants");
                for (int loc = 0; loc <= 11; loc++) {
                    check(json.contains("\"location\" : " + loc) || json.contains("\"location\": " + loc)
                        || json.contains("\"location\":" + loc),
                        tag + " exposes input location " + loc);
                }
                Path msl = tmp.resolve(tag + ".metal");
                runTool(List.of(spirvCross.toString(), "--msl", "--msl-version", "30000",
                    "--msl-decoration-binding", "--msl-texture-buffer-native", "--flip-vert-y",
                    spv.toString(), "--output", msl.toString()), "spirv-cross MSL 3.0 " + tag);
                String mslSrc = Files.readString(msl, StandardCharsets.UTF_8);
                for (int loc = 0; loc <= 11; loc++) {
                    check(mslSrc.contains("[[attribute(" + loc + ")]]"), tag + " MSL has [[attribute(" + loc + ")]]");
                }
                check(mslSrc.contains("[[buffer(0)]]") && mslSrc.contains("[[buffer(2)]]"),
                    tag + " MSL binds u0 and u2");
                check(!mslSrc.contains("[[buffer(16)]]") && !mslSrc.contains("[[buffer(17)]]")
                    && !mslSrc.contains("[[buffer(30)]]"),
                    tag + " MSL does not collide with VBO slots 16/17 or push-constant slot 30");
            }
        } finally {
            try (var stream = Files.list(tmp)) {
                for (Path p : stream.toList()) Files.deleteIfExists(p);
            }
            Files.deleteIfExists(tmp);
        }
    }

    private static void checkNoFogBytes(RecordingBuffer fogBuf, String label) {
        check(fogBuf != null && fogBuf.size() == RenderpearlWorldBridge.FOG_UBO_BYTES, label + " size == 32 B");
        check((fogBuf.usage() & GpuBuffer.USAGE_UNIFORM) != 0, label + " has USAGE_UNIFORM");
        ByteBuffer bb = ByteBuffer.wrap(fogBuf.bytes).order(ByteOrder.LITTLE_ENDIAN);
        check(bb.getFloat(0) == 0.0f && bb.getFloat(4) == 0.0f
            && bb.getFloat(8) == 0.0f && bb.getFloat(12) == 0.0f, label + " color is (0,0,0,0)");
        check(bb.getFloat(16) == Float.MAX_VALUE && bb.getFloat(20) == Float.MAX_VALUE
            && bb.getFloat(24) == Float.MAX_VALUE && bb.getFloat(28) == Float.MAX_VALUE,
            label + " ranges are Float.MAX_VALUE");
    }

    private static void testV32FogUboLifecycleAndSanitization() {
        check(RenderpearlWorldBridge.HANDLE_FOG_UBO == 0x4000_0010L, "HANDLE_FOG_UBO == 0x4000_0010");
        check(RenderpearlWorldBridge.FOG_UBO_BYTES == 32, "FOG_UBO_BYTES == 32");

        ClassLoader cl = RenderpearlWorldBridgeTest.class.getClassLoader();
        List<RecordingBuffer> allBufs = new ArrayList<>();
        List<RecordingBuffer> fogBufs = new ArrayList<>();
        List<GpuBufferSlice> boundU4 = new ArrayList<>();
        var passProxy = (com.mojang.renderpearl.api.commands.RenderPass) Proxy.newProxyInstance(
            cl, new Class<?>[] {com.mojang.renderpearl.api.commands.RenderPass.class}, (p, m, a) -> {
                if ("setUniform".equals(m.getName()) && a.length == 2
                    && "u4".equals(a[0]) && a[1] instanceof GpuBufferSlice sl) {
                    boundU4.add(sl);
                }
                return null;
            });
        CommandEncoder enc = (CommandEncoder) Proxy.newProxyInstance(
            cl, new Class<?>[] {CommandEncoder.class}, (p, m, a) -> {
                String mn = m.getName();
                if ("writeToBuffer".equals(mn)) {
                    GpuBufferSlice sl = (GpuBufferSlice) a[0];
                    ByteBuffer src = (ByteBuffer) a[1];
                    int rem = src.remaining();
                    if (sl.buffer() instanceof RecordingBuffer rb) {
                        check(!rb.closed, "fog writeToBuffer targets live " + rb.label);
                        check(sl.offset() >= 0 && sl.offset() + rem <= rb.bytes.length, "fog writeToBuffer in bounds");
                        src.duplicate().get(rb.bytes, (int) sl.offset(), rem);
                        rb.writeCount++;
                    }
                } else if ("createRenderPass".equals(mn)) {
                    return passProxy;
                }
                return null;
            });
        GpuDevice dev = (GpuDevice) Proxy.newProxyInstance(
            cl, new Class<?>[] {GpuDevice.class}, (p, m, a) -> {
                String mn = m.getName();
                if ("createCommandEncoder".equals(mn)) return enc;
                if ("createBuffer".equals(mn)) {
                    String label = a[0] instanceof java.util.function.Supplier<?> sup
                        ? String.valueOf(sup.get()) : String.valueOf(a[0]);
                    RecordingBuffer rb = new RecordingBuffer(label, (Integer) a[1], ((Long) a[2]).intValue());
                    allBufs.add(rb);
                    if (label.startsWith("marrow_fog_ubo_")) fogBufs.add(rb);
                    return rb;
                }
                if ("createTexture".equals(mn)) {
                    String label = a[0] instanceof java.util.function.Supplier<?> sup
                        ? String.valueOf(sup.get()) : String.valueOf(a[0]);
                    return new FakeTexture(label, (Integer) a[3], (Integer) a[4]);
                }
                if ("createTextureView".equals(mn)) return new FakeTextureView((GpuTexture) a[0]);
                if ("createSampler".equals(mn)) return new FakeSampler();
                return null;
            });

        FakeTextureView color = new FakeTextureView(new FakeTexture("main_color", 64, 64));
        byte[] emptyStream = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(RenderpearlMrhiReplayer.MRHI_MAGIC).putShort((short) 1).putShort((short) 0)
            .putInt(0).putInt(16).array();

        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            // 1. Built-in buffer handle reservation guards.
            boolean regRejected = false;
            try {
                bridge.registerBuffer(RenderpearlWorldBridge.HANDLE_FOG_UBO, new FakeBuffer(32L));
            } catch (IllegalArgumentException expected) {
                regRejected = true;
            }
            check(regRejected, "registerBuffer rejects HANDLE_FOG_UBO");
            check(!bridge.destroyBuffer(RenderpearlWorldBridge.HANDLE_FOG_UBO),
                "destroyBuffer ignores HANDLE_FOG_UBO");
            bridge.enqueueResourceCommand(resCreateBuf(
                (int) RenderpearlWorldBridge.HANDLE_FOG_UBO, GpuBuffer.USAGE_UNIFORM, 32));
            bridge.enqueueResourceCommand(resWriteBuf(
                (int) RenderpearlWorldBridge.HANDLE_FOG_UBO, 0, new byte[16]));
            bridge.enqueueResourceCommand(resDestroyBuf((int) RenderpearlWorldBridge.HANDLE_FOG_UBO));
            bridge.flushQueued(dev, color, null, 64, 64, null, null, false);
            check(allBufs.isEmpty(), "RES_*_BUFFER ignores HANDLE_FOG_UBO without allocating");

            // 2. Default state writes safe no-fog (alpha 0, MAX_VALUE ranges).
            bridge.enqueueStream(MemorySegment.ofArray(emptyStream));
            bridge.flushQueued(dev, color, null, 64, 64, null, null, false);
            RecordingBuffer slotA = (RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FOG_UBO);
            checkNoFogBytes(slotA, "default FOG_UBO");

            // 3. Post-override FogData (including negative underwater envStart) populates FOG_UBO
            //    while FrameUbo@128..256 retains the unmodified vanilla atmosphere snapshot.
            bridge.setAtmosphereSnapshot(
                0.7f, 0.8f, 0.9f, 1.0f,
                0.3f, 0.5f, 0.95f, 0.0f,
                0.0f, 0.0f, 0.0f, 0.0f,
                16f, 128f, 80f, 96f,
                96f, 192f, 192f, 0.0f,
                384f, 384f, 0.25f, 0.0f, 0.0f,
                0, 6, 12, 0, 0
            );
            var fd = new net.minecraft.client.renderer.fog.FogData();
            fd.color.set(0.7f, 0.8f, 0.9f, 1.0f);
            fd.environmentalStart = -8.0f;
            fd.environmentalEnd = 96.0f;
            fd.renderDistanceStart = 80.0f;
            fd.renderDistanceEnd = 96.0f;
            var ov = new com.marrow.hostcore.LodBridgeCodec.FogOverrideSpec(
                com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_RD_RANGE
                    | com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_COLOR,
                0, 120.0f, 240.0f, 0f, 0f, 0f, 0f, 0.2f, 0.4f, 0.6f, 0.75f, 1.0f);
            check(Mc264Atmosphere.applyFogOverride(
                fd, ov, net.minecraft.world.level.material.FogType.NONE, false, false),
                "applyFogOverride mutates FogData");
            bridge.setWorldFog(fd);
            long pipeH = 200L;
            bridge.registerPipeline(pipeH, new FakePipeline());
            MemorySegment bindU4 = new MrhiBuilder()
                .beginColorPass(64, 64, 0, 0f)
                .setPipeline(pipeH)
                .setUbo(4, RenderpearlWorldBridge.HANDLE_FOG_UBO, 0L, RenderpearlWorldBridge.FOG_UBO_BYTES)
                .draw(3, 1)
                .endPass()
                .build();
            bridge.enqueueStream(bindU4);
            bridge.flushQueued(dev, color, null, 64, 64, null, null, false);
            RecordingBuffer slotB = (RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FOG_UBO);
            ByteBuffer bb = ByteBuffer.wrap(slotB.bytes).order(ByteOrder.LITTLE_ENDIAN);
            check(Math.abs(bb.getFloat(0) - 0.2f) < 1e-6f && Math.abs(bb.getFloat(4) - 0.4f) < 1e-6f
                && Math.abs(bb.getFloat(8) - 0.6f) < 1e-6f && Math.abs(bb.getFloat(12) - 0.75f) < 1e-6f,
                "FOG_UBO holds post-override fogColor");
            check(bb.getFloat(16) == -8.0f && bb.getFloat(20) == 96.0f
                && bb.getFloat(24) == 120.0f && bb.getFloat(28) == 240.0f,
                "FOG_UBO preserves negative envStart and post-override rd range");
            check(boundU4.size() == 1 && boundU4.get(0).buffer() == slotB
                && boundU4.get(0).offset() == 0L && boundU4.get(0).length() == 32L,
                "replayer binds HANDLE_FOG_UBO (0, 32) to u4");
            RecordingBuffer fubo = (RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FRAME_UBO);
            ByteBuffer fbb = ByteBuffer.wrap(fubo.bytes).order(ByteOrder.LITTLE_ENDIAN);
            check(fbb.getFloat(128) == 0.7f && fbb.getFloat(184) == 80.0f && fbb.getFloat(188) == 96.0f,
                "FrameUbo@128..256 stays unmodified vanilla atmosphere");

            // 4. Non-finite range endpoint disables only that range pair; alpha clamps to [0, 1].
            bridge.setWorldFog(0.1f, 0.2f, 0.3f, 2.5f, Float.NaN, 64.0f, 40.0f, 96.0f);
            bridge.enqueueStream(MemorySegment.ofArray(emptyStream));
            bridge.flushQueued(dev, color, null, 64, 64, null, null, false);
            RecordingBuffer slotC = (RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FOG_UBO);
            check(slotA != slotB && slotB != slotC && slotA != slotC && fogBufs.size() == 3,
                "FOG_UBO uses 3 distinct ring slots");
            ByteBuffer bc = ByteBuffer.wrap(slotC.bytes).order(ByteOrder.LITTLE_ENDIAN);
            check(bc.getFloat(12) == 1.0f, "FOG_UBO clamps alpha > 1 to 1");
            check(bc.getFloat(16) == Float.MAX_VALUE && bc.getFloat(20) == Float.MAX_VALUE,
                "non-finite envStart disables env range pair");
            check(bc.getFloat(24) == 40.0f && bc.getFloat(28) == 96.0f,
                "valid rd range preserved when env range is non-finite");

            bridge.setWorldFog(0.1f, 0.2f, 0.3f, -0.5f, 4.0f, 32.0f, 40.0f, Float.POSITIVE_INFINITY);
            bridge.enqueueStream(MemorySegment.ofArray(emptyStream));
            bridge.flushQueued(dev, color, null, 64, 64, null, null, false);
            RecordingBuffer slotD = (RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FOG_UBO);
            check(slotD == slotA && fogBufs.size() == 3, "FOG_UBO ring wraps cleanly on frame 4");
            ByteBuffer bd = ByteBuffer.wrap(slotD.bytes).order(ByteOrder.LITTLE_ENDIAN);
            check(bd.getFloat(12) == 0.0f, "FOG_UBO clamps alpha < 0 to 0");
            check(bd.getFloat(16) == 4.0f && bd.getFloat(20) == 32.0f,
                "valid env range preserved when rd range is non-finite");
            check(bd.getFloat(24) == Float.MAX_VALUE && bd.getFloat(28) == Float.MAX_VALUE,
                "non-finite rdEnd disables rd range pair");

            // 5. Non-finite color channel, null FogData, null FogData.color, and clearWorldFog -> no fog.
            float[][] badColors = {
                {Float.NaN, 0.5f, 0.5f, 1.0f},
                {0.5f, Float.POSITIVE_INFINITY, 0.5f, 1.0f},
                {0.5f, 0.5f, Float.NEGATIVE_INFINITY, 1.0f},
                {0.5f, 0.5f, 0.5f, Float.NaN},
            };
            for (int i = 0; i < badColors.length; i++) {
                bridge.setWorldFog(0.5f, 0.5f, 0.5f, 1.0f, 10f, 20f, 30f, 40f);
                bridge.setWorldFog(badColors[i][0], badColors[i][1], badColors[i][2], badColors[i][3],
                    10f, 20f, 30f, 40f);
                bridge.enqueueStream(MemorySegment.ofArray(emptyStream));
                bridge.flushQueued(dev, color, null, 64, 64, null, null, false);
                checkNoFogBytes((RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FOG_UBO),
                    "non-finite color[" + i + "]");
            }
            bridge.setWorldFog(0.5f, 0.5f, 0.5f, 1.0f, 10f, 20f, 30f, 40f);
            bridge.setWorldFog((net.minecraft.client.renderer.fog.FogData) null);
            bridge.enqueueStream(MemorySegment.ofArray(emptyStream));
            bridge.flushQueued(dev, color, null, 64, 64, null, null, false);
            checkNoFogBytes((RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FOG_UBO), "null FogData");

            var nullColorFd = new net.minecraft.client.renderer.fog.FogData();
            nullColorFd.color = null;
            bridge.setWorldFog(0.5f, 0.5f, 0.5f, 1.0f, 10f, 20f, 30f, 40f);
            bridge.setWorldFog(nullColorFd);
            bridge.enqueueStream(MemorySegment.ofArray(emptyStream));
            bridge.flushQueued(dev, color, null, 64, 64, null, null, false);
            checkNoFogBytes((RecordingBuffer) bridge.buffer(RenderpearlWorldBridge.HANDLE_FOG_UBO), "null FogData.color");

            // 6. OOB u4 bind is quarantined cleanly.
            long failedBefore = bridge.failedStreams();
            MemorySegment oobU4 = new MrhiBuilder()
                .beginColorPass(64, 64, 0, 0f)
                .setPipeline(pipeH)
                .setUbo(4, RenderpearlWorldBridge.HANDLE_FOG_UBO, 0L, 48L)
                .endPass()
                .build();
            bridge.enqueueStream(oobU4);
            bridge.flushQueued(dev, color, null, 64, 64, null, null, false);
            check(bridge.failedStreams() == failedBefore + 1L, "OOB HANDLE_FOG_UBO bind is quarantined");

            // 7. resetUserResources preserves host-owned fogUboRing.
            bridge.resetUserResources();
            for (RecordingBuffer rb : fogBufs) {
                check(!rb.closed, "resetUserResources preserves " + rb.label);
            }
        }
        for (RecordingBuffer rb : fogBufs) {
            check(rb.closed && rb.closeCount == 1, "close() closes " + rb.label + " once");
        }
    }

    private static MemorySegment buildUiTestStream(long pipeHandle, int instCount, byte tag) {
        byte[] payload = new byte[instCount * RenderpearlBuiltinPipelines.UI48_INSTANCE_STRIDE];
        java.util.Arrays.fill(payload, tag);
        return new MrhiBuilder()
            .writeBuf(RenderpearlWorldBridge.HANDLE_DYN_VBO, payload)
            .beginColorPass(64, 64, 0, 0f)
            .setPipeline(pipeHandle)
            .setVbo(0, RenderpearlWorldBridge.HANDLE_DYN_VBO, 0L, payload.length)
            .draw(4, instCount)
            .endPass()
            .build();
    }

    @SuppressWarnings("restricted")
    private static void testPostGuiOverlayOrderingAndVboRing() throws Exception {
        check(RenderpearlWorldBridge.SUBMIT_FLAG_POST_GUI_OVERLAY == 8, "SUBMIT_FLAG_POST_GUI_OVERLAY == 8");
        int priorFlags = RenderpearlWorldBridge.SUBMIT_FLAG_COPY_SCENE_COLOR
            | RenderpearlWorldBridge.SUBMIT_FLAG_POST_GUI
            | RenderpearlWorldBridge.SUBMIT_FLAG_ARENA;
        check((RenderpearlWorldBridge.SUBMIT_FLAG_POST_GUI_OVERLAY & priorFlags) == 0,
            "SUBMIT_FLAG_POST_GUI_OVERLAY is disjoint from existing submit flags");

        ClassLoader cl = RenderpearlWorldBridgeTest.class.getClassLoader();
        List<String> events = new ArrayList<>();
        List<RecordingBuffer> baseBufs = new ArrayList<>();
        List<RecordingBuffer> overlayBufs = new ArrayList<>();
        List<GpuBuffer> baseWrites = new ArrayList<>();
        List<GpuBuffer> overlayWrites = new ArrayList<>();
        boolean[] inPass = {false};
        boolean[] overlayPending = {false};

        var passProxy = (com.mojang.renderpearl.api.commands.RenderPass) Proxy.newProxyInstance(
            cl, new Class<?>[] {com.mojang.renderpearl.api.commands.RenderPass.class}, (p, m, a) -> {
                String mn = m.getName();
                if ("draw".equals(mn)) {
                    events.add("draw:" + a[1]);
                } else if ("close".equals(mn)) {
                    inPass[0] = false;
                    events.add("pass:end");
                }
                return null;
            });
        CommandEncoder enc = (CommandEncoder) Proxy.newProxyInstance(
            cl, new Class<?>[] {CommandEncoder.class}, (p, m, a) -> {
                String mn = m.getName();
                if ("writeToBuffer".equals(mn)) {
                    check(!inPass[0], "UI writeToBuffer must occur outside RenderPass");
                    GpuBufferSlice sl = (GpuBufferSlice) a[0];
                    ByteBuffer src = (ByteBuffer) a[1];
                    int rem = src.remaining();
                    if (sl.buffer() instanceof RecordingBuffer rb) {
                        check(!rb.closed, "UI writeToBuffer targets live buffer " + rb.label);
                        src.duplicate().get(rb.bytes, (int) sl.offset(), rem);
                        rb.writeCount++;
                        if (rb.label.startsWith("marrow_ui_overlay_dyn_vbo_")) {
                            overlayWrites.add(rb);
                            events.add("write:overlay:" + (rb.bytes[0] & 0xFF));
                        } else if (rb.label.startsWith("marrow_ui_dyn_vbo_")) {
                            baseWrites.add(rb);
                            events.add("write:base:" + (rb.bytes[0] & 0xFF));
                        }
                    }
                } else if ("createRenderPass".equals(mn)) {
                    check(!inPass[0], "no nested UI RenderPass");
                    inPass[0] = true;
                    events.add("pass:begin");
                    return passProxy;
                }
                return null;
            });
        var dev = (com.mojang.renderpearl.api.device.GpuDevice) Proxy.newProxyInstance(
            cl, new Class<?>[] {com.mojang.renderpearl.api.device.GpuDevice.class}, (p, m, a) -> {
                String mn = m.getName();
                if ("createCommandEncoder".equals(mn)) return enc;
                if ("createBuffer".equals(mn)) {
                    String label = a[0] instanceof java.util.function.Supplier<?> sup ? String.valueOf(sup.get()) : String.valueOf(a[0]);
                    RecordingBuffer rb = new RecordingBuffer(label, (Integer) a[1], ((Long) a[2]).intValue());
                    if (label.startsWith("marrow_ui_overlay_dyn_vbo_")) {
                        overlayBufs.add(rb);
                    } else if (label.startsWith("marrow_ui_dyn_vbo_")) {
                        baseBufs.add(rb);
                    }
                    return rb;
                }
                if ("createTexture".equals(mn)) {
                    String label = a[0] instanceof java.util.function.Supplier<?> sup ? String.valueOf(sup.get()) : String.valueOf(a[0]);
                    return new FakeTexture(label, (Integer) a[3], (Integer) a[4]);
                }
                if ("createTextureView".equals(mn)) return new FakeTextureView((GpuTexture) a[0]);
                if ("createSampler".equals(mn)) return new FakeSampler();
                return null;
            });

        FakeTextureView colorView = new FakeTextureView(new FakeTexture("main", 64, 64));
        var rfs = new com.marrow.hostcore.RenderFrameSync();
        long pipeH = 300L;
        MemorySegment arena;
        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            bridge.registerPipeline(pipeH, new FakePipeline());
            bridge.setPostGuiOverlay(() -> overlayPending[0], (mc, rt) -> {
                check(!inPass[0], "postGuiOverlay runs outside ui48 RenderPass");
                if (overlayPending[0]) {
                    events.add("pip:3d");
                }
            });

            // 1. No preview / no overlay stream: single UI pass and zero overlay VBO allocation.
            bridge.enqueueStream(buildUiTestStream(pipeH, 3, (byte) 0x11), false, true, false);
            int c1 = bridge.flushPostGuiQueues(null, dev, colorView, null, 64, 64, rfs, null);
            check(c1 == 6, "base-only UI frame executes 6 MRHI commands (got " + c1 + ")");
            check(events.equals(List.of("write:base:17", "pass:begin", "draw:3", "pass:end")),
                "base-only UI frame opens exactly one pass: " + events);
            check(overlayBufs.isEmpty(), "base-only UI frame does not allocate uiOverlayDynVboRing");

            // 2. 4 consecutive split frames: base -> 3D PiP preview -> overlay, disjoint 3-frame VBO rings.
            overlayPending[0] = true;
            baseWrites.clear();
            overlayWrites.clear();
            for (int f = 0; f < 4; f++) {
                events.clear();
                byte bTag = (byte) (0x20 + f);
                byte oTag = (byte) (0x40 + f);
                bridge.enqueueStream(buildUiTestStream(pipeH, 5, bTag), false, true, false);
                bridge.enqueueStream(buildUiTestStream(pipeH, 2, oTag), false, true, true);
                int cf = bridge.flushPostGuiQueues(null, dev, colorView, null, 64, 64, rfs, null);
                check(cf == 12, "split UI frame " + f + " executes 12 MRHI commands (got " + cf + ")");
                check(events.equals(List.of(
                    "write:base:" + (bTag & 0xFF), "pass:begin", "draw:5", "pass:end",
                    "pip:3d",
                    "write:overlay:" + (oTag & 0xFF), "pass:begin", "draw:2", "pass:end"
                )), "split UI frame " + f + " orders base -> pip -> overlay: " + events);
                check(baseWrites.get(f) != overlayWrites.get(f),
                    "split UI frame " + f + " writes base and overlay to disjoint VBOs (no WAR hazard)");
            }
            check(baseBufs.size() == 3, "uiDynVboRing keeps 3 slots (got " + baseBufs.size() + ")");
            check(overlayBufs.size() == 3, "uiOverlayDynVboRing allocates 3 slots (got " + overlayBufs.size() + ")");
            check(baseWrites.get(0) != baseWrites.get(1) && baseWrites.get(1) != baseWrites.get(2)
                && baseWrites.get(0) != baseWrites.get(2) && baseWrites.get(0) == baseWrites.get(3),
                "uiDynVboRing keeps full 3-frame depth across split frames");
            check(overlayWrites.get(0) != overlayWrites.get(1) && overlayWrites.get(1) != overlayWrites.get(2)
                && overlayWrites.get(0) != overlayWrites.get(2) && overlayWrites.get(0) == overlayWrites.get(3),
                "uiOverlayDynVboRing keeps full 3-frame depth across split frames");
            check(bridge.failedStreams() == 0L, "all split UI streams replayed cleanly");

            // 3. Overlay-only frame (no base quads): 3D PiP preview runs first, then 1 overlay pass.
            events.clear();
            int baseWritesBefore = baseWrites.size();
            bridge.enqueueStream(buildUiTestStream(pipeH, 1, (byte) 0x77), false, true, true);
            bridge.flushPostGuiQueues(null, dev, colorView, null, 64, 64, rfs, null);
            check(events.equals(List.of("pip:3d", "write:overlay:119", "pass:begin", "draw:1", "pass:end")),
                "overlay-only UI frame renders after pip without base pass: " + events);
            check(baseWrites.size() == baseWritesBefore, "overlay-only frame does not touch uiDynVboRing");

            // 4. postGui=false ignores postGuiOverlay=true (routes to world queue, not UI overlay).
            events.clear();
            overlayPending[0] = false;
            bridge.enqueueStream(buildUiTestStream(pipeH, 1, (byte) 0x55), false, false, true);
            check(bridge.flushPostGuiQueues(null, dev, colorView, null, 64, 64, rfs, null) == 0,
                "postGui=false stream is not flushed by flushPostGuiQueues");
            check(bridge.flushQueued(dev, colorView, null, 64, 64, rfs, null, false) == 6,
                "postGui=false stream routes to world pendingStreams");

            // 5. resetUserResources discards arena-backed overlay streams (advancing watermark) and keeps ring buffers.
            String cfg = bridge.ensureSharedArenaConfig();
            int colon = cfg.indexOf(':');
            arena = MemorySegment.ofAddress(Long.parseLong(cfg.substring(0, colon)))
                .reinterpret(Long.parseLong(cfg.substring(colon + 1)));
            MemorySegment ovSlice = bridge.resolveArenaSlice(arenaDesc(1, 0, 32), 0, 16, 16);
            check(ovSlice != null, "overlay arena slice resolved");
            bridge.enqueueStream(ovSlice, false, true, true);
            bridge.resetUserResources();
            check(arena.get(I64_LE, 8L) == 1L, "resetUserResources drains queued overlay UI arena slice");
            for (RecordingBuffer rb : overlayBufs) {
                check(!rb.closed, "resetUserResources preserves " + rb.label);
            }

            // 6. close() also drains any remaining queued overlay UI arena slice.
            MemorySegment ovSlice2 = bridge.resolveArenaSlice(arenaDesc(1, 64, 32), 0, 16, 16);
            check(ovSlice2 != null, "second overlay arena slice resolved");
            bridge.enqueueStream(ovSlice2, false, true, true);
        }
        check(arena.get(I64_LE, 8L) == 2L, "close() drains queued overlay UI arena slice");
        for (RecordingBuffer rb : overlayBufs) {
            check(rb.closed && rb.closeCount == 1, "close() closes " + rb.label + " once");
        }

        // 7. Bytecode contract: Mc264Adapter's onClientCommand forwards 4-arg enqueueStream for arena + inline paths.
        int fourArgCalls = 0;
        int threeArgCalls = 0;
        for (int i = 1; i <= 16; i++) {
            try (var in = cl.getResourceAsStream("com/marrow/mc264/Mc264Adapter$" + i + ".class")) {
                if (in == null) continue;
                var cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
                for (var mm : cm.methods()) {
                    if (!"onClientCommand".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) continue;
                    for (var ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                            && "com/marrow/mc264/RenderpearlWorldBridge".equals(ii.owner().asInternalName())
                            && "enqueueStream".equals(ii.name().stringValue())) {
                            String desc = ii.typeSymbol().descriptorString();
                            if ("(Ljava/lang/foreign/MemorySegment;ZZZ)V".equals(desc)) fourArgCalls++;
                            if ("(Ljava/lang/foreign/MemorySegment;ZZ)V".equals(desc)) threeArgCalls++;
                        }
                    }
                }
            }
        }
        check(fourArgCalls == 2 && threeArgCalls == 0,
            "Mc264Adapter.onClientCommand uses 4-arg enqueueStream for arena and inline (4-arg="
                + fourArgCalls + ", 3-arg=" + threeArgCalls + ")");
    }

    private static byte[] resRequestOpaqueDepth(int len, int handle, int flags, int reserved) {
        ByteBuffer bb = ByteBuffer.allocate(len).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(RenderpearlWorldBridge.RES_REQUEST_OPAQUE_DEPTH);
        if (len >= 8) bb.putInt(handle);
        if (len >= 12) bb.putInt(flags);
        if (len >= 16) bb.putInt(reserved);
        return bb.array();
    }

    private static void testOpaqueDepthCaptureAndLifecycle() throws IOException, InterruptedException {
        final long H_OD = RenderpearlWorldBridge.HANDLE_OPAQUE_DEPTH_COPY;
        final int H_OD_I = (int) H_OD;
        check(H_OD == 0x4000_000FL, "HANDLE_OPAQUE_DEPTH_COPY == 0x4000_000F");
        check(RenderpearlWorldBridge.RES_REQUEST_OPAQUE_DEPTH == 15, "RES_REQUEST_OPAQUE_DEPTH == 15");

        final int W = 320, H = 200;
        final long H_INV = 501L, H_HALF = 502L, H_MISSING = 599L;
        final var colorDepthLayout = com.mojang.renderpearl.api.pipeline.RenderPassLayout.simple(
            "test_color_depth", GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        final FakeTextureView waterMaskView = new FakeTextureView(
            new FakeTexture("water_mask", W, H, GpuFormat.R32_FLOAT, PostPassSimGpu.RT_ALL_USAGE));
        final FakeSampler wmSampler = new FakeSampler();
        final RecordingBuffer defaultUbo = new RecordingBuffer("default_ubo", GpuBuffer.USAGE_UNIFORM, 16);

        PostPassSimGpu gpu = new PostPassSimGpu(W, H);
        FakeTexture bsTex = new FakeTexture("bs_opaque_depth", W, H, GpuFormat.D32_FLOAT,
            GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_SRC);
        FakeTextureView bsView = new FakeTextureView(bsTex);

        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            bridge.registerPipeline(H_INV, new SimPipeline("inv", true, (m, s) -> 1.0f - s), true);
            bridge.registerPipeline(H_HALF, new SimPipeline("half", true, (m, s) -> 0.5f * s), true);

            // 1. Built-in handle reservation (registerTexture, destroyTexture, RES_CREATE_TEXTURE_RGBA8).
            boolean regRejected = false;
            try {
                FakeTexture tmp = new FakeTexture("bad", 4, 4);
                bridge.registerTexture(H_OD, tmp, new FakeTextureView(tmp));
            } catch (IllegalArgumentException expected) {
                regRejected = true;
            }
            check(regRejected, "registerTexture rejects HANDLE_OPAQUE_DEPTH_COPY");
            check(!bridge.destroyTexture(H_OD), "destroyTexture ignores HANDLE_OPAQUE_DEPTH_COPY");
            check(bridge.textureView(H_OD) == null && !bridge.shouldCaptureOpaqueDepth(),
                "textureView(HANDLE_OPAQUE_DEPTH_COPY) outside flush is null and does not arm");
            int createdBefore = gpu.allCreatedTextures.size();
            bridge.enqueueResourceCommand(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(RenderpearlWorldBridge.RES_CREATE_TEXTURE_RGBA8).putInt(H_OD_I).putInt(4).putInt(4).array());
            bridge.flushPendingResources(gpu.device, gpu.mainColorView, gpu.mainDepthView, null);
            check(gpu.allCreatedTextures.size() == createdBefore,
                "RES_CREATE_TEXTURE_RGBA8 ignores HANDLE_OPAQUE_DEPTH_COPY without allocating");

            // 2. Malformed RES_REQUEST_OPAQUE_DEPTH packets do not arm capture.
            bridge.beginFrame();
            bridge.enqueueResourceCommand(resRequestOpaqueDepth(20, H_OD_I, 1, 0));
            bridge.enqueueResourceCommand(resRequestOpaqueDepth(16, 0x4000_000E, 1, 0));
            bridge.enqueueResourceCommand(resRequestOpaqueDepth(16, H_OD_I, 0, 0));
            bridge.enqueueResourceCommand(resRequestOpaqueDepth(16, H_OD_I, 2, 0));
            bridge.enqueueResourceCommand(resRequestOpaqueDepth(16, H_OD_I, 1, 1));
            check(!bridge.shouldCaptureOpaqueDepth() && !RenderAccelState.opaqueDepthCaptureArmed,
                "malformed RES_REQUEST_OPAQUE_DEPTH packets ignored");

            // 3. Unused frame: 0 allocation, 0 copy, classic pass is NOT split.
            gpu.resetFrame(0.2f);
            check(!bridge.captureOpaqueDepth(gpu.device, gpu.encoder, gpu.mainDepthView, null),
                "idle OIT capture is a no-op");
            var openIdle = gpu.encoder.createRenderPass(
                () -> "main", colorDepthLayout,
                gpu.mainColorView, java.util.Optional.of(new org.joml.Vector4f(0, 0, 0, 1)),
                gpu.mainDepthView, OptionalDouble.of(0.0));
            var afterIdle = bridge.captureOpaqueDepthSplittingPass(
                gpu.device, openIdle, colorDepthLayout, gpu.mainColorView, gpu.mainDepthView,
                waterMaskView, wmSampler, rp -> rp.setUniform("Globals", defaultUbo.slice()), null);
            check(afterIdle == openIdle && gpu.inPass && gpu.depthCopyCount == 0,
                "idle classic capture returns original open RenderPass untouched");
            afterIdle.close();
            check(gpu.opaqueDepthCopyTextures.isEmpty() && bridge.opaqueDepthCopyTexForTest() == null,
                "zero VRAM allocated when opaque depth is unused");
            bridge.endWorldPostFrame();

            // 4. Same-frame on_frame_begin request + classic-transparency split pass + #767 split-pass preservation.
            bridge.beginFrame();
            gpu.resetFrame(0.2f);
            gpu.depthPixel = 0.35f; // solid depth behind glass
            bridge.enqueueResourceCommand(resRequestOpaqueDepth(16, H_OD_I, 1, 0));
            check(bridge.shouldCaptureOpaqueDepth() && RenderAccelState.opaqueDepthCaptureArmed,
                "valid RES_REQUEST_OPAQUE_DEPTH arms same-frame capture and accel store guard");
            var mainPass = gpu.encoder.createRenderPass(
                () -> "main", colorDepthLayout,
                gpu.mainColorView, java.util.Optional.of(new org.joml.Vector4f(0, 0, 0, 1)),
                gpu.mainDepthView, OptionalDouble.of(0.0));
            int[] defaultsBound = {0};
            var reopened = bridge.captureOpaqueDepthSplittingPass(
                gpu.device, mainPass, colorDepthLayout, gpu.mainColorView, gpu.mainDepthView,
                waterMaskView, wmSampler, rp -> {
                    defaultsBound[0]++;
                    rp.setUniform("Globals", defaultUbo.slice());
                }, null);
            check(reopened != mainPass && gpu.inPass, "classic capture reopened a new RenderPass");
            check(defaultsBound[0] == 1 && gpu.lastPassUniforms.get("Globals") != null,
                "reopened pass re-bound default uniforms");
            check(gpu.lastPassUniforms.get("WaterMaskSampler") == waterMaskView
                && gpu.lastPassSamplers.get("WaterMaskSampler") == wmSampler,
                "reopened pass re-bound WaterMaskSampler with nearest sampler");
            check(gpu.events.equals(List.of(
                "beginMain(CLEAR,CLEAR)", "end", "copyDepth", "beginMain(LOAD,LOAD)")),
                "classic split sequence copies outside RenderPass: " + gpu.events);
            // Simulate translucent glass writing closer reverse-Z depth inside reopened pass.
            gpu.depthPixel = 0.90f;
            reopened.close();
            check(approx(gpu.opaqueDepthCopyPixel, 0.35f), "opaque depth snapshot captured pre-translucent depth");
            check(gpu.opaqueDepthCopyTextures.size() == 1, "one opaqueDepthCopy allocated");
            FakeTexture odCopy1 = gpu.opaqueDepthCopyTextures.get(0);
            check(odCopy1.getFormat() == GpuFormat.D32_FLOAT
                && odCopy1.usage() == (GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST),
                "opaqueDepthCopy matches D32_FLOAT and TEXTURE_BINDING | COPY_DST");

            // Two chained u1-reading post_pass_ex draws (#767): A binds u3=OPAQUE_DEPTH, B inherits u3 and binds u6=OPAQUE_DEPTH.
            gpu.events.clear();
            bridge.enqueueStream(new MrhiBuilder()
                .beginColorPass(W, H, 0, 0f)
                .setPipeline(H_INV)
                .setUbo(0, RenderpearlWorldBridge.HANDLE_FRAME_UBO, 0L, RenderpearlWorldBridge.FRAME_UBO_BYTES)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .setTex(2, RenderpearlWorldBridge.HANDLE_MAIN_DEPTH, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .setTex(3, H_OD, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .draw(3, 1)
                .setPipeline(H_HALF)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .setTex(6, H_OD, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .draw(3, 1)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.events.equals(List.of(
                "copy", "begin(LOAD)", "draw(inv)", "end",
                "copy", "begin(LOAD)", "draw(half)", "end")),
                "post_pass_ex #767 split runs with zero extra depth copies: " + gpu.events);
            check(gpu.depthCopyCount == 1 && approx(gpu.mainPixel, 0.4f), "chained post pass pixel + single depth copy");
            GpuSampler nearest = bridge.sampler(RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST);
            RecordedDraw d0 = gpu.draws.get(0);
            RecordedDraw d1 = gpu.draws.get(1);
            check(d0.uniforms.get("u2") == gpu.mainDepthView
                && ((GpuTextureView) d0.uniforms.get("u3")).texture() == odCopy1
                && d0.samplers.get("u3") == nearest,
                "pass A binds u2=MAIN_DEPTH and u3=opaqueDepthCopy (nearest)");
            check(((GpuTextureView) d1.uniforms.get("u3")).texture() == odCopy1
                && d1.samplers.get("u3") == nearest
                && ((GpuTextureView) d1.uniforms.get("u6")).texture() == odCopy1
                && d1.samplers.get("u6") == nearest,
                "pass B preserves u3 and binds u6=opaqueDepthCopy across #767 split");
            bridge.endWorldPostFrame();

            // 5. Reset (disconnect/world-change/resize) clears, disarms, and closes copy.
            bridge.resetOpaqueDepth();
            check(odCopy1.isClosed() && bridge.opaqueDepthCopyTexForTest() == null
                && !bridge.shouldCaptureOpaqueDepth() && !RenderAccelState.opaqueDepthCaptureArmed,
                "resetOpaqueDepth closes texture and disarms capture");

            // 6. Missing/skipped pipeline binding HANDLE_OPAQUE_DEPTH_COPY does not arm capture.
            bridge.beginFrame();
            gpu.resetFrame(0.2f);
            bridge.enqueueStream(new MrhiBuilder()
                .beginColorPass(W, H, 0, 0f)
                .setPipeline(H_MISSING)
                .setTex(3, H_OD, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .draw(3, 1)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            bridge.endWorldPostFrame();
            check(!bridge.shouldCaptureOpaqueDepth() && gpu.opaqueDepthCopyTextures.size() == 1,
                "skipped missing post-pass pipeline does not arm opaque depth capture");

            // 7. Late on_world_render_instanced request: frame 1 falls back to MAIN_DEPTH & latches;
            //    frame 2 captures (OIT path) and binds copy; frame 3 (idle) disarms & frees; frame 4 does 0 copies.
            bridge.beginFrame();
            gpu.resetFrame(0.2f);
            check(!bridge.captureOpaqueDepth(gpu.device, gpu.encoder, gpu.mainDepthView, null),
                "late frame 1 does not capture before first request");
            bridge.enqueueStream(new MrhiBuilder()
                .beginColorPass(W, H, 0, 0f)
                .setPipeline(H_INV)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .setTex(3, H_OD, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .draw(3, 1)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.draws.get(0).uniforms.get("u3") == gpu.mainDepthView && gpu.depthCopyCount == 0,
                "late frame 1 falls back cleanly to MAIN_DEPTH");
            bridge.endWorldPostFrame();
            check(bridge.shouldCaptureOpaqueDepth() && RenderAccelState.opaqueDepthCaptureArmed,
                "late frame 1 latches capture for frame 2");

            bridge.beginFrame();
            gpu.resetFrame(0.2f);
            check(bridge.captureOpaqueDepth(gpu.device, gpu.encoder, gpu.mainDepthView, null),
                "late frame 2 captures via OIT path outside RenderPass");
            FakeTexture odCopy2 = gpu.opaqueDepthCopyTextures.get(1);
            bridge.enqueueStream(new MrhiBuilder()
                .beginColorPass(W, H, 0, 0f)
                .setPipeline(H_INV)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .setTex(3, H_OD, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .draw(3, 1)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(((GpuTextureView) gpu.draws.get(0).uniforms.get("u3")).texture() == odCopy2,
                "late frame 2 binds captured opaqueDepthCopy");
            bridge.endWorldPostFrame();

            // Frame 3: mod stops requesting -> disarms and frees copy at endWorldPostFrame.
            bridge.beginFrame();
            gpu.resetFrame(0.2f);
            check(bridge.captureOpaqueDepth(gpu.device, gpu.encoder, gpu.mainDepthView, null),
                "frame 3 runs trailing latched capture before knowing on_world_render_instanced is idle");
            check(gpu.opaqueDepthCopyTextures.size() == 2, "frame 3 reuses existing opaqueDepthCopy");
            bridge.endWorldPostFrame();
            check(!bridge.shouldCaptureOpaqueDepth() && !RenderAccelState.opaqueDepthCaptureArmed
                && odCopy2.isClosed() && bridge.opaqueDepthCopyTexForTest() == null,
                "frame 3 with no use disarms and releases opaqueDepthCopy");

            // Frame 4: completely idle again.
            bridge.beginFrame();
            gpu.resetFrame(0.2f);
            check(!bridge.captureOpaqueDepth(gpu.device, gpu.encoder, gpu.mainDepthView, null)
                && gpu.depthCopyCount == 0 && gpu.opaqueDepthCopyTextures.size() == 2,
                "frame 4 performs zero copies and zero allocations");
            bridge.endWorldPostFrame();

            // 8. Bloodstream v2 opaqueDepthTex reuse (0 extra alloc/copy, frees prior vanilla copy, never closes borrowed).
            bridge.beginFrame();
            gpu.resetFrame(0.2f);
            bridge.requestOpaqueDepthCapture();
            check(bridge.captureOpaqueDepth(gpu.device, gpu.encoder, gpu.mainDepthView, null), "seed vanilla copy");
            FakeTexture odCopy3 = gpu.opaqueDepthCopyTextures.get(2);
            bridge.setBorrowedOpaqueDepthView(bsView);
            check(odCopy3.isClosed() && bridge.opaqueDepthCopyTexForTest() == null,
                "switching to Bloodstream Look releases vanilla opaqueDepthCopy");
            int countBeforeBs = gpu.opaqueDepthCopyTextures.size();
            check(!bridge.captureOpaqueDepth(gpu.device, gpu.encoder, gpu.mainDepthView, null)
                && gpu.opaqueDepthCopyTextures.size() == countBeforeBs,
                "matching borrowed Bloodstream view skips extra copy/allocation");
            bridge.enqueueStream(new MrhiBuilder()
                .beginColorPass(W, H, 0, 0f)
                .setPipeline(H_INV)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .setTex(3, H_OD, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .draw(3, 1)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.draws.get(0).uniforms.get("u3") == bsView, "post pass binds Bloodstream opaqueDepthView directly");
            bridge.endWorldPostFrame();
            check(!bsView.isClosed() && !bsTex.isClosed(), "endWorldPostFrame never closes borrowed Bloodstream view");

            // Mismatched size, mismatched format, missing TEXTURE_BINDING, and closed borrowed views fall back to MAIN_DEPTH.
            FakeTextureView wrongSize = new FakeTextureView(new FakeTexture("bs_ws", W / 2, H, GpuFormat.D32_FLOAT, PostPassSimGpu.RT_ALL_USAGE));
            FakeTextureView wrongFmt = new FakeTextureView(new FakeTexture("bs_wf", W, H, GpuFormat.RGBA8_UNORM, PostPassSimGpu.RT_ALL_USAGE));
            FakeTextureView noBind = new FakeTextureView(new FakeTexture("bs_nb", W, H, GpuFormat.D32_FLOAT, GpuTexture.USAGE_RENDER_ATTACHMENT));
            FakeTextureView closedBs = new FakeTextureView(new FakeTexture("bs_cl", W, H, GpuFormat.D32_FLOAT, PostPassSimGpu.RT_ALL_USAGE));
            closedBs.close();
            for (FakeTextureView bad : List.of(wrongSize, wrongFmt, noBind, closedBs)) {
                bridge.beginFrame();
                gpu.resetFrame(0.2f);
                bridge.setBorrowedOpaqueDepthView(bad);
                bridge.enqueueStream(new MrhiBuilder()
                    .beginColorPass(W, H, 0, 0f)
                    .setPipeline(H_INV)
                    .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                    .setTex(3, H_OD, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                    .draw(3, 1)
                    .endPass().build(), true);
                bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
                check(gpu.draws.get(0).uniforms.get("u3") == gpu.mainDepthView,
                    "invalid borrowed view " + bad.texture().getLabel() + " falls back to MAIN_DEPTH");
                bridge.endWorldPostFrame();
            }

            // 9. Unavailable/unsupported depth sources & copy failure fallback (classic pass still reopened!).
            bridge.beginFrame();
            gpu.resetFrame(0.2f);
            bridge.requestOpaqueDepthCapture();
            FakeTextureView noCopySrc = new FakeTextureView(new FakeTexture("d_nosrc", W, H, GpuFormat.D32_FLOAT,
                GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING));
            FakeTextureView stencilDepth = new FakeTextureView(new FakeTexture("d_s8", W, H, GpuFormat.D32_FLOAT_S8_UINT,
                PostPassSimGpu.RT_ALL_USAGE));
            FakeTextureView colorAsDepth = new FakeTextureView(new FakeTexture("d_col", W, H, GpuFormat.RGBA8_UNORM,
                PostPassSimGpu.RT_ALL_USAGE));
            FakeTextureView closedDepth = new FakeTextureView(new FakeTexture("d_cl", W, H, GpuFormat.D32_FLOAT,
                PostPassSimGpu.RT_ALL_USAGE));
            closedDepth.close();
            check(!bridge.captureOpaqueDepth(gpu.device, gpu.encoder, noCopySrc, null), "missing USAGE_COPY_SRC skipped");
            check(!bridge.captureOpaqueDepth(gpu.device, gpu.encoder, stencilDepth, null), "stencil depth skipped");
            check(!bridge.captureOpaqueDepth(gpu.device, gpu.encoder, colorAsDepth, null), "non-depth format skipped");
            check(!bridge.captureOpaqueDepth(gpu.device, gpu.encoder, closedDepth, null), "closed depth skipped");
            check(!bridge.captureOpaqueDepth(gpu.device, gpu.encoder, null, null), "null depth skipped");

            var noSplitPass = gpu.encoder.createRenderPass(
                () -> "main", colorDepthLayout,
                gpu.mainColorView, java.util.Optional.empty(),
                gpu.mainDepthView, OptionalDouble.empty());
            check(bridge.captureOpaqueDepthSplittingPass(
                gpu.device, noSplitPass, colorDepthLayout, gpu.mainColorView, noCopySrc,
                waterMaskView, wmSampler, null, null) == noSplitPass && gpu.inPass,
                "unsupported depth source does not close active classic RenderPass");
            // Simulated copy failure inside split pass still reopens the pass and falls back to MAIN_DEPTH.
            gpu.failNextDepthCopy = true;
            var reopenedAfterFail = bridge.captureOpaqueDepthSplittingPass(
                gpu.device, noSplitPass, colorDepthLayout, gpu.mainColorView, gpu.mainDepthView,
                waterMaskView, wmSampler, null, null);
            check(reopenedAfterFail != noSplitPass && gpu.inPass, "classic pass reopened after depth copy failure");
            reopenedAfterFail.close();
            check(bridge.opaqueDepthCopyTexForTest() == null
                && gpu.opaqueDepthCopyTextures.get(gpu.opaqueDepthCopyTextures.size() - 1).isClosed(),
                "failed depth copy releases uninitialized texture");
            bridge.enqueueStream(new MrhiBuilder()
                .beginColorPass(W, H, 0, 0f)
                .setPipeline(H_INV)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .setTex(3, H_OD, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .draw(3, 1)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, W, H, null, null, false);
            check(gpu.draws.get(0).uniforms.get("u3") == gpu.mainDepthView,
                "failed depth copy falls back to MAIN_DEPTH");
            bridge.endWorldPostFrame();

            // 10. Direct resize reallocation + mid-frame size mismatch fallback + resetUserResources + close.
            bridge.beginFrame();
            gpu.resetFrame(0.2f);
            check(bridge.captureOpaqueDepth(gpu.device, gpu.encoder, gpu.mainDepthView, null), "capture 320x200");
            FakeTexture od320 = (FakeTexture) bridge.opaqueDepthCopyTexForTest();
            gpu.setTarget(640, 400);
            // Mid-frame mismatch before recapture must fall back to MAIN_DEPTH, never bind stale 320x200.
            bridge.enqueueStream(new MrhiBuilder()
                .beginColorPass(640, 400, 0, 0f)
                .setPipeline(H_INV)
                .setTex(1, RenderpearlWorldBridge.HANDLE_SCENE_COLOR_COPY, RenderpearlWorldBridge.HANDLE_SAMPLER_LINEAR)
                .setTex(3, H_OD, RenderpearlWorldBridge.HANDLE_SAMPLER_NEAREST)
                .draw(3, 1)
                .endPass().build(), true);
            bridge.flushQueued(gpu.device, gpu.mainColorView, gpu.mainDepthView, 640, 400, null, null, false);
            check(gpu.draws.get(0).uniforms.get("u3") == gpu.mainDepthView,
                "mid-frame resize mismatch falls back to MAIN_DEPTH");
            bridge.endWorldPostFrame();

            bridge.beginFrame();
            gpu.resetFrame(0.2f);
            check(bridge.captureOpaqueDepth(gpu.device, gpu.encoder, gpu.mainDepthView, null), "recapture 640x400");
            FakeTexture od640 = (FakeTexture) bridge.opaqueDepthCopyTexForTest();
            check(od320.isClosed() && od640 != od320 && od640.getWidth(0) == 640 && od640.getHeight(0) == 400,
                "resize closes old opaqueDepthCopy and allocates 640x400");
            bridge.resetUserResources();
            check(od640.isClosed() && bridge.opaqueDepthCopyTexForTest() == null && !bridge.shouldCaptureOpaqueDepth(),
                "resetUserResources closes and disarms opaqueDepthCopy");

            // Seed one more copy + borrowed view check for close().
            bridge.beginFrame();
            bridge.requestOpaqueDepthCapture();
            check(bridge.captureOpaqueDepth(gpu.device, gpu.encoder, gpu.mainDepthView, null), "seed copy for close");
            check(bridge.opaqueDepthCopyTexForTest() != null, "copy live before close");
        }
        check(gpu.opaqueDepthCopyTextures.get(gpu.opaqueDepthCopyTextures.size() - 1).isClosed()
            && !RenderAccelState.opaqueDepthCaptureArmed,
            "close() releases opaqueDepthCopy and clears RenderAccelState.opaqueDepthCaptureArmed");
        check(!bsView.isClosed() && !bsTex.isClosed(), "close() never closes borrowed Bloodstream view");

        // 11. Real glslc + spirv-val + spirv-cross MSL 3.0 check for a fog-behind-glass post pass (u2 + u3/u6).
        Path glslc = findShaderTool("glslc");
        Path spirvVal = findShaderTool("spirv-val");
        Path spirvCross = findShaderTool("spirv-cross");
        if (glslc != null && spirvVal != null && spirvCross != null) {
            Path tmp = Files.createTempDirectory("marrow-opaque-depth-");
            try {
                byte[] fogSpv = compileFragSpv(glslc, tmp, "fog_glass", true, """
                    #version 450
                    layout(set = 0, binding = 0, std140) uniform FrameUbo {
                        mat4 viewProj;
                        vec4 camPosFov;
                        vec4 viewportTimePt;
                        vec4 camRotRd;
                        vec4 lightEnv;
                    } u0;
                    layout(set = 0, binding = 1) uniform sampler2D u1; // SCENE_COLOR_COPY
                    layout(set = 0, binding = 2) uniform sampler2D u2; // MAIN_DEPTH (reverse-Z)
                    layout(set = 0, binding = 3) uniform sampler2D u3; // OPAQUE_DEPTH_COPY (reverse-Z)
                    layout(location = 0) in vec2 vUv;
                    layout(location = 0) out vec4 oColor;
                    void main() {
                        vec3 col = texture(u1, vUv).rgb;
                        float dFront = texture(u2, vUv).r;
                        float dBehind = texelFetch(u3, ivec2(gl_FragCoord.xy), 0).r;
                        float behindSpan = max(dFront - dBehind, 0.0);
                        float fog = clamp(behindSpan + u0.viewportTimePt.z * 0.0, 0.0, 1.0);
                        oColor = vec4(mix(col, vec3(0.7, 0.8, 0.9), fog), 1.0);
                    }
                    """);
                Path fogPath = tmp.resolve("fog_glass.spv");
                runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.0", fogPath.toString()), "spirv-val fog_glass");
                Path fogMsl = tmp.resolve("fog_glass.metal");
                runTool(List.of(spirvCross.toString(), "--msl", "--msl-version", "30000",
                    "--msl-decoration-binding", "--msl-texture-buffer-native",
                    fogPath.toString(), "--output", fogMsl.toString()), "spirv-cross MSL 3.0 fog_glass");
                String mslSrc = Files.readString(fogMsl, StandardCharsets.UTF_8);
                check(mslSrc.contains("[[texture(2)]]") && mslSrc.contains("[[sampler(2)]]")
                    && mslSrc.contains("[[texture(3)]]"),
                    "fog_glass MSL 3.0 binds u2 and u3 textures cleanly");
                int uboRt = org.lwjgl.util.spvc.Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER;
                int imgRt = org.lwjgl.util.spvc.Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE;
                int dim2d = org.lwjgl.util.spvc.Spv.SpvDim2D;
                var fogRefl = fakeRefl(List.of(
                    fakeDesc(0, 0, uboRt, 0, 0),
                    fakeDesc(0, 1, imgRt, dim2d, 0),
                    fakeDesc(0, 2, imgRt, dim2d, 0),
                    fakeDesc(0, 3, imgRt, dim2d, 0)
                ), 0);
                check(RenderpearlBuiltinPipelines.postPassReadsSceneColor(fogRefl, fogSpv), "fog_glass reads u1");
                check(postUniformsAccepted(true, 0x03, 0, fogRefl), "fog_glass reflection accepted with u3=OPAQUE_DEPTH");

                byte[] overlaySpv = compileFragSpv(glslc, tmp, "fog_u6_only", true, """
                    #version 450
                    layout(set = 0, binding = 6) uniform sampler2D u6;
                    layout(location = 0) in vec2 vUv;
                    layout(location = 0) out vec4 oColor;
                    void main() {
                        float d = texture(u6, vUv).r;
                        oColor = vec4(vec3(0.8), clamp(1.0 - d, 0.0, 1.0));
                    }
                    """);
                Path ovPath = tmp.resolve("fog_u6_only.spv");
                runTool(List.of(spirvVal.toString(), "--target-env", "vulkan1.0", ovPath.toString()), "spirv-val fog_u6_only");
                Path ovMsl = tmp.resolve("fog_u6_only.metal");
                runTool(List.of(spirvCross.toString(), "--msl", "--msl-version", "30000",
                    "--msl-decoration-binding", "--msl-texture-buffer-native",
                    ovPath.toString(), "--output", ovMsl.toString()), "spirv-cross MSL 3.0 fog_u6_only");
                String ovMslSrc = Files.readString(ovMsl, StandardCharsets.UTF_8);
                check(ovMslSrc.contains("[[texture(6)]]") && ovMslSrc.contains("[[sampler(6)]]"),
                    "fog_u6_only MSL 3.0 binds u6 texture and sampler");
                var ovRefl = fakeRefl(List.of(fakeDesc(0, 6, imgRt, dim2d, 0)), 0);
                check(!RenderpearlBuiltinPipelines.postPassReadsSceneColor(ovRefl, overlaySpv),
                    "fog_u6_only does not read u1");
                check(postUniformsAccepted(false, 0xC0, 0, ovRefl), "fog_u6_only accepted with readsDepth=false");
            } finally {
                try (var stream = Files.list(tmp)) {
                    for (Path fp : stream.toList()) Files.deleteIfExists(fp);
                }
                Files.deleteIfExists(tmp);
            }
        } else {
            System.out.println("[RenderpearlWorldBridgeTest] NOTE: glslc/spirv-val/spirv-cross not found; skipped opaque-depth SPIR-V/MSL compile");
        }
    }

    public static void main(String[] args) throws Exception {
        testPostGuiOverlayOrderingAndVboRing();
        testV32InstancedPipelineAndRingedBuffer();
        testV32FogUboLifecycleAndSanitization();
        testBufferWritesStayInsideTheBuffer();
        testRingedUboLifecycleAndPreRenderDrain();
        testPostPassReflectionValidation();
        testPostPassReadsSceneColor();
        testPostPassSceneColorCopySplitting();
        testOpaqueDepthCaptureAndLifecycle();
        testFrameUboAtmosphereLayoutAndReplayerGuards();
        testFrameUboUsesWorldViewProjInsideWorldPost();
        testXrayPipelineReservation();
        testResetUserResourcesAndArenaWatermarks();
        testItemIconBakerReset();
        testLightPassFlagsAndJoinSanitization();
        testLightPassVariantSelectionAndLifecycle();
        testLightShadersInvariantsAndCompile();
        testBloodstreamWaterAndGlassClassificationAndSpirv();
        testTerrainBindingsBridgeAndDummies();
        testTerrainShaderHooksCompositionAndCompile();
        testTerrainUvHookCompositionAndCompile();
        System.out.println("[RenderpearlWorldBridgeTest] PASS (" + checks + " checks)");
    }
}
