package com.marrow.mc264;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.OptionalDouble;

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
        private boolean closed;
        int closeCount;

        FakeTexture(String label, int w, int h) { this.label = label; this.w = w; this.h = h; }
        @Override public int getWidth(int mip) { return w; }
        @Override public int getHeight(int mip) { return h; }
        @Override public int getDepthOrLayers() { return 1; }
        @Override public int getMipLevels() { return 1; }
        @Override public GpuFormat getFormat() { return GpuFormat.RGBA8_UNORM; }
        @Override public int usage() { return USAGE_TEXTURE_BINDING | USAGE_COPY_DST; }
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

    public static void main(String[] args) {
        testXrayPipelineReservation();
        testResetUserResourcesAndArenaWatermarks();
        testItemIconBakerReset();
        System.out.println("[RenderpearlWorldBridgeTest] PASS (" + checks + " checks)");
    }
}
