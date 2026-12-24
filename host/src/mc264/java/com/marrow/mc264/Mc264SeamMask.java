package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.LodBridgeCodec;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Util;

/**
 * Zero-lag compiled vanilla chunk-section seam mask (GPU + CPU) for Minecraft {@code 26.4.1}.
 *
 * <p>Tracks compiled, fully faded-in {@link RenderSection}s in {@link ViewArea} into a
 * {@code 128 x 128} {@code u64} column bitmask grid (covering {@code renderDistance <= 63} and up
 * to {@code 64} vertical sections from {@code minSectionY}), driven by
 * {@link RenderpearlTerrainAccel#meshUploadEpoch}. Uploads changes as a {@code 128 x 256}
 * {@code RGBA8_UNORM} ({@code 128 KiB}, 2 rows/column) texture for {@code texelFetch} in
 * {@code lod_v16.frag} and {@code lod_gbuf.frag}, and publishes the identical snapshot to the
 * in-place seqlock {@code MRS2} {@code RetainedRegion} ({@code marrow.rendered_sections_region})
 * plus {@code MGM1} op {@code 3}.
 *
 * <p>All buffers and GPU textures are allocated lazily and remain completely idle (zero overhead)
 * unless a {@code CAP_RENDER} mod has live LOD regions or has called {@code Gpu.rendered_sections}.
 */
public final class Mc264SeamMask implements AutoCloseable {
    private static final int GRID = LodBridgeCodec.MRS2_GRID_SIZE;
    private static final int HALF = LodBridgeCodec.MRS2_GRID_HALF;
    private static final int CELLS = GRID * GRID;

    private boolean cpuRequested;
    private boolean active;
    private long epoch;
    private int dim;
    private int centerCx;
    private int centerCz;
    private int minSectionY;
    private int sectionCount;
    private int radius;

    // Dirty-tracking keys against the last ViewArea scan.
    private ViewArea lastViewArea;
    private long lastMeshEpoch = -1L;
    private long lastFadeInMs = -1L;
    private boolean hasFadingSections;
    private long gpuUploadedEpoch = -1L;
    private long cpuPublishedEpoch = -1L;

    // Lazily allocated CPU/GPU buffers.
    private long[] masks;
    private long[] scanScratch;
    private byte[] mrs2Buf;
    private final byte[] epochBuf = new byte[LodBridgeCodec.MGM1_RENDERED_SECTIONS_EPOCH_BYTES];
    private ByteBuffer texDirect;
    private GpuTexture texture;
    private GpuTextureView textureView;
    private boolean texZeroed;

    /** Sets whether at least one active mod has queried {@code Gpu.rendered_sections}. */
    public void setCpuRequested(boolean requested) {
        this.cpuRequested = requested;
    }

    /** Returns {@code true} when at least one active mod has queried {@code Gpu.rendered_sections}. */
    public boolean isCpuRequested() {
        return cpuRequested;
    }

    /** Returns {@code true} when a valid snapshot is available for the current frame. */
    public boolean isActive() {
        return active && epoch != 0L && sectionCount > 0;
    }

    public long epoch() { return epoch; }
    public int dim() { return dim; }
    public int centerCx() { return centerCx; }
    public int centerCz() { return centerCz; }
    public int originCx() { return centerCx - HALF; }
    public int originCz() { return centerCz - HALF; }
    public int minSectionY() { return minSectionY; }
    public int sectionCount() { return sectionCount; }
    public int radius() { return radius; }

    /**
     * Returns {@code true} when a world-space XZ bounding box {@code [wx0..wx1] x [wz0..wz1]}
     * (in blocks) overlaps the active {@code [center - radius, center + radius]} chunk window.
     */
    public boolean overlapsWorldXz(double wx0, double wz0, double wx1, double wz1) {
        if (!isActive()) {
            return false;
        }
        double minX = ((long) centerCx - radius) * 16.0;
        double maxX = ((long) centerCx + radius + 1L) * 16.0;
        double minZ = ((long) centerCz - radius) * 16.0;
        double maxZ = ((long) centerCz + radius + 1L) * 16.0;
        return wx1 >= minX && wx0 <= maxX && wz1 >= minZ && wz0 <= maxZ;
    }

    /** Returns the GPU memory bytes held by the {@code 128 x 256} {@code RGBA8_UNORM} texture. */
    public long gpuBytes() {
        return (texture != null && !texture.isClosed()) ? LodBridgeCodec.SEAM_TEX_BYTES : 0L;
    }

    /**
     * Updates the seam-mask snapshot when {@code hasLiveLod || cpuRequested}.
     * Must be called on the render thread outside any open {@code RenderPass}.
     */
    public void update(
        Minecraft mc,
        HostCoreRuntime runtime,
        GpuDevice device,
        CommandEncoder encoder,
        int activeDim,
        boolean hasLiveLod
    ) {
        if (mc == null || mc.levelRenderer == null || runtime == null || !runtime.isRenderCapActive()) {
            return;
        }
        if (!hasLiveLod && !cpuRequested) {
            return;
        }
        ViewArea viewArea = mc.levelRenderer.viewArea();
        RotatingSectionStorage<RenderSection> storage = viewArea != null ? viewArea.getSections() : null;
        SectionPos camSec = viewArea != null ? viewArea.getCameraSectionPos() : null;
        if (viewArea == null || storage == null || camSec == null) {
            if (active) {
                clearSnapshot(runtime, device, encoder, hasLiveLod);
            }
            return;
        }

        int ccx = camSec.x();
        int ccz = camSec.z();
        int rad = Math.max(0, Math.min(LodBridgeCodec.MRS2_MAX_RADIUS, viewArea.getViewDistance()));
        int minSy = viewArea.minSectionY();
        int secCnt = Math.max(0, Math.min(LodBridgeCodec.MRS2_MAX_SECTIONS, viewArea.sectionCount()));
        long fadeInMs = 0L;
        if (mc.gameRenderer != null) {
            GameRenderState grs = mc.gameRenderer.gameRenderState();
            OptionsRenderState opts = grs != null ? grs.optionsRenderState : null;
            if (opts != null && opts.chunkSectionFadeInTime > 0.0) {
                fadeInMs = Math.max(0L, Util.toMillis(opts.chunkSectionFadeInTime));
            }
        }
        long meshEpoch = RenderpearlTerrainAccel.meshUploadEpoch;
        boolean metaChanged = !active
            || viewArea != lastViewArea
            || activeDim != dim
            || ccx != centerCx
            || ccz != centerCz
            || minSy != minSectionY
            || secCnt != sectionCount
            || rad != radius;
        boolean needScan = metaChanged
            || meshEpoch != lastMeshEpoch
            || fadeInMs != lastFadeInMs
            || hasFadingSections;

        if (needScan) {
            if (masks == null) {
                masks = new long[CELLS];
                scanScratch = new long[CELLS];
            } else {
                Arrays.fill(scanScratch, 0L);
            }
            long nowMs = fadeInMs > 0L ? Util.getMillis() : 0L;
            boolean anyFading = false;
            for (int dz = -rad; dz <= rad; dz++) {
                int cz = ccz + dz;
                int rowBase = (dz + HALF) * GRID;
                for (int dx = -rad; dx <= rad; dx++) {
                    int cx = ccx + dx;
                    long colMask = 0L;
                    for (int b = 0; b < secCnt; b++) {
                        RenderSection sec = storage.getValue(cx, minSy + b, cz);
                        if (sec == null) {
                            continue;
                        }
                        SectionMesh mesh = sec.sectionMesh.get();
                        if (mesh == null || mesh == CompiledSectionMesh.UNCOMPILED) {
                            continue;
                        }
                        if (fadeInMs > 0L && sec.getVisibility(nowMs, fadeInMs) < 1.0f) {
                            anyFading = true;
                            continue;
                        }
                        colMask |= (1L << b);
                    }
                    scanScratch[rowBase + dx + HALF] = colMask;
                }
            }
            boolean dataChanged = metaChanged || !Arrays.equals(masks, scanScratch);
            lastViewArea = viewArea;
            lastMeshEpoch = meshEpoch;
            lastFadeInMs = fadeInMs;
            hasFadingSections = anyFading;
            if (dataChanged) {
                long[] tmp = masks;
                masks = scanScratch;
                scanScratch = tmp;
                dim = activeDim;
                centerCx = ccx;
                centerCz = ccz;
                minSectionY = minSy;
                sectionCount = secCnt;
                radius = rad;
                active = true;
                epoch++;
                if (epoch == 0L) {
                    epoch = 1L;
                }
            }
        }

        if (active && cpuPublishedEpoch != epoch) {
            publishCpu(runtime);
        }
        if (hasLiveLod && active && gpuUploadedEpoch != epoch && device != null && encoder != null) {
            uploadGpu(device, encoder);
        }
    }

    /**
     * Ensures the {@code 128 x 256} {@code RGBA8_UNORM} texture exists (zero-filled if no snapshot
     * has been uploaded yet) so {@code LOD_SEAM} pipelines always have a valid binding 2 view.
     */
    public GpuTextureView ensureTextureView(GpuDevice device, CommandEncoder encoder) {
        if (device == null) {
            return null;
        }
        if (texture == null || texture.isClosed() || textureView == null || textureView.isClosed()) {
            closeGpu();
            texture = device.createTexture(
                "marrow_lod_seam_mask",
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA8_UNORM,
                LodBridgeCodec.SEAM_TEX_WIDTH,
                LodBridgeCodec.SEAM_TEX_HEIGHT,
                1,
                1
            );
            textureView = device.createTextureView(texture);
            texZeroed = false;
            gpuUploadedEpoch = -1L;
        }
        if (encoder != null && !texZeroed && gpuUploadedEpoch < 0L) {
            ByteBuffer buf = ensureTexDirect();
            buf.clear();
            for (int i = 0; i < LodBridgeCodec.SEAM_TEX_BYTES; i += 8) {
                buf.putLong(0L);
            }
            buf.flip();
            encoder.writeToTexture(
                texture, buf, 0, 0, 0, 0,
                LodBridgeCodec.SEAM_TEX_WIDTH, LodBridgeCodec.SEAM_TEX_HEIGHT
            );
            texZeroed = true;
        }
        return textureView;
    }

    /** Returns the already-created texture view without allocating, or {@code null}. */
    public GpuTextureView textureView() {
        return (textureView != null && !textureView.isClosed()) ? textureView : null;
    }

    private void uploadGpu(GpuDevice device, CommandEncoder encoder) {
        if (masks == null) {
            return;
        }
        GpuTextureView view = ensureTextureView(device, null);
        if (view == null || texture == null || texture.isClosed()) {
            return;
        }
        ByteBuffer buf = ensureTexDirect();
        LodBridgeCodec.packSeamMaskRgba8(masks, buf);
        encoder.writeToTexture(
            texture, buf, 0, 0, 0, 0,
            LodBridgeCodec.SEAM_TEX_WIDTH, LodBridgeCodec.SEAM_TEX_HEIGHT
        );
        texZeroed = true;
        gpuUploadedEpoch = epoch;
    }

    private void publishCpu(HostCoreRuntime runtime) {
        if (masks == null) {
            return;
        }
        if (mrs2Buf == null) {
            mrs2Buf = new byte[LodBridgeCodec.MRS2_TOTAL_BYTES];
        }
        LodBridgeCodec.encodeMrs2Snapshot(
            mrs2Buf, 2L, epoch, dim, centerCx, centerCz, minSectionY, sectionCount, radius, masks);
        if (runtime.publishRenderedSectionsRegion(mrs2Buf)) {
            int len = LodBridgeCodec.encodeRenderedSectionsEpoch(
                epochBuf, 0, epoch, dim, centerCx, centerCz, minSectionY, sectionCount, radius);
            if (len == LodBridgeCodec.MGM1_RENDERED_SECTIONS_EPOCH_BYTES) {
                runtime.gpuMetaRing();
                runtime.publishGpuMetaRecord(epochBuf, 0, len);
            }
            cpuPublishedEpoch = epoch;
        }
    }

    private void clearSnapshot(
        HostCoreRuntime runtime, GpuDevice device, CommandEncoder encoder, boolean hasLiveLod
    ) {
        active = false;
        sectionCount = 0;
        radius = 0;
        lastViewArea = null;
        lastMeshEpoch = -1L;
        hasFadingSections = false;
        gpuUploadedEpoch = -1L;
        cpuPublishedEpoch = -1L;
        if (masks != null) {
            Arrays.fill(masks, 0L);
        }
        if (runtime != null) {
            runtime.clearRenderedSectionsRegion();
        }
        if (hasLiveLod && texture != null && !texture.isClosed() && device != null && encoder != null) {
            texZeroed = false;
            ensureTextureView(device, encoder);
        }
    }

    private ByteBuffer ensureTexDirect() {
        if (texDirect == null) {
            texDirect = ByteBuffer.allocateDirect(LodBridgeCodec.SEAM_TEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        }
        return texDirect;
    }

    /** Resets snapshot and CPU subscription on world change or disconnect (keeps GPU texture reusable). */
    public void onWorldChanged(HostCoreRuntime runtime) {
        cpuRequested = false;
        active = false;
        sectionCount = 0;
        radius = 0;
        lastViewArea = null;
        lastMeshEpoch = -1L;
        lastFadeInMs = -1L;
        hasFadingSections = false;
        gpuUploadedEpoch = -1L;
        cpuPublishedEpoch = -1L;
        texZeroed = false;
        if (masks != null) {
            Arrays.fill(masks, 0L);
        }
        if (runtime != null) {
            runtime.clearRenderedSectionsRegion();
        }
    }

    /** Releases the GPU texture and view without dropping CPU subscription flags. */
    public void closeGpu() {
        if (textureView != null && !textureView.isClosed()) {
            textureView.close();
        }
        textureView = null;
        if (texture != null && !texture.isClosed()) {
            texture.close();
        }
        texture = null;
        texZeroed = false;
        gpuUploadedEpoch = -1L;
    }

    @Override
    public void close() {
        closeGpu();
        cpuRequested = false;
        active = false;
        lastViewArea = null;
        lastMeshEpoch = -1L;
        hasFadingSections = false;
        cpuPublishedEpoch = -1L;
    }

    /** Test helper to populate seam-window bounds without a live {@link ViewArea}. */
    void setWindowForTest(long epoch, int dim, int centerCx, int centerCz, int minSecY, int secCount, int radius) {
        this.epoch = epoch;
        this.dim = dim;
        this.centerCx = centerCx;
        this.centerCz = centerCz;
        this.minSectionY = minSecY;
        this.sectionCount = secCount;
        this.radius = radius;
        this.active = epoch != 0L && secCount > 0;
    }
}
