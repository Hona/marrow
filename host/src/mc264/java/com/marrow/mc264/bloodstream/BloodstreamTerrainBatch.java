package com.marrow.mc264.bloodstream;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Reusable, zero-steady-state-allocation terrain draw batcher for {@code CHUNK_DATA_INSTANCED}
 * (24 B/section) and {@code DrawIndexedIndirect} (20 B/section) records.
 *
 * <p>Groups sections by {@code (vertexBuffer, indexBuffer, indexType)} (or preserves strict
 * sequential runs when {@code preserveOrder} is {@code true}, for back-to-front translucent
 * terrain), uploads once into {@link TransientMemory}, and emits {@code drawIndexedIndirect} on
 * MDI-capable devices or a {@code drawIndexed} loop on non-MDI backends (such as Metal 3).
 */
final class BloodstreamTerrainBatch {
    static final int INSTANCE_STRIDE = 24;
    static final int INDIRECT_STRIDE = 20;

    private int entryCount;
    private int[] ox = new int[256];
    private int[] oy = new int[256];
    private int[] oz = new int[256];
    private float[] vis = new float[256];
    private int[] faceOff = new int[256];
    private int[] bakedOff = new int[256];
    private int[] indexCount = new int[256];
    private int[] firstIndex = new int[256];
    private int[] nextInGroup = new int[256];

    private int groupCount;
    private GpuBuffer[] grpVb = new GpuBuffer[8];
    private GpuBuffer[] grpIb = new GpuBuffer[8];
    private IndexType[] grpIdxType = new IndexType[8];
    private int[] grpHead = new int[8];
    private int[] grpTail = new int[8];
    private int[] grpCount = new int[8];
    private int[] grpCmdStart = new int[8];

    // Flattened draw order matching uploaded instance & indirect buffers (used by non-MDI fallback).
    private int[] flatIndexCount = new int[256];
    private int[] flatFirstIndex = new int[256];

    private int maxSeqIndexCount;
    private GpuBufferSlice uploadedInstances;
    private GpuBufferSlice uploadedIndirect;
    private boolean uploadedWithMdi;

    void reset() {
        entryCount = 0;
        for (int i = 0; i < groupCount; i++) {
            grpVb[i] = null;
            grpIb[i] = null;
            grpIdxType[i] = null;
        }
        groupCount = 0;
        maxSeqIndexCount = 0;
        uploadedInstances = null;
        uploadedIndirect = null;
        uploadedWithMdi = false;
    }

    boolean isEmpty() {
        return entryCount == 0;
    }

    int sectionCount() {
        return entryCount;
    }

    int maxSequentialIndexCount() {
        return maxSeqIndexCount;
    }

    void add(
        GpuBuffer vertexBuffer,
        GpuBuffer customIndexBuffer,
        IndexType customIndexType,
        int originX,
        int originY,
        int originZ,
        float visibility,
        int faceStartTexel,
        int bakedStartTexel,
        int idxCount,
        int firstIdx,
        boolean preserveOrder
    ) {
        if (vertexBuffer == null || idxCount <= 0) {
            return;
        }
        int e = entryCount;
        if (e >= ox.length) {
            growEntries(e << 1);
        }
        ox[e] = originX;
        oy[e] = originY;
        oz[e] = originZ;
        vis[e] = visibility;
        faceOff[e] = faceStartTexel;
        bakedOff[e] = bakedStartTexel;
        indexCount[e] = idxCount;
        firstIndex[e] = firstIdx;
        nextInGroup[e] = -1;
        entryCount = e + 1;

        if (customIndexBuffer == null && idxCount > maxSeqIndexCount) {
            maxSeqIndexCount = idxCount;
        }

        int g = findGroup(vertexBuffer, customIndexBuffer, customIndexType, preserveOrder);
        if (g < 0) {
            g = groupCount;
            if (g >= grpVb.length) {
                growGroups(g << 1);
            }
            grpVb[g] = vertexBuffer;
            grpIb[g] = customIndexBuffer;
            grpIdxType[g] = customIndexType;
            grpHead[g] = e;
            grpTail[g] = e;
            grpCount[g] = 1;
            groupCount = g + 1;
        } else {
            nextInGroup[grpTail[g]] = e;
            grpTail[g] = e;
            grpCount[g]++;
        }
    }

    /** Uploads instance data (and indirect commands when {@code useMdi} is true) before opening a render pass. */
    void upload(TransientMemory tm, boolean useMdi) {
        if (entryCount == 0) {
            uploadedInstances = null;
            uploadedIndirect = null;
            return;
        }
        if (flatIndexCount.length < entryCount) {
            flatIndexCount = new int[entryCount];
            flatFirstIndex = new int[entryCount];
        }
        long instBytes = (long) entryCount * INSTANCE_STRIDE;
        try (GpuBufferSlice.MappedView mv = tm.allocateGpuMapped(instBytes, 16L, GpuBuffer.USAGE_VERTEX)) {
            ByteBuffer ib = mv.data().order(ByteOrder.LITTLE_ENDIAN);
            int cursor = 0;
            for (int g = 0; g < groupCount; g++) {
                grpCmdStart[g] = cursor;
                for (int e = grpHead[g]; e >= 0; e = nextInGroup[e]) {
                    int off = cursor * INSTANCE_STRIDE;
                    ib.putInt(off, ox[e]);
                    ib.putInt(off + 4, oy[e]);
                    ib.putInt(off + 8, oz[e]);
                    ib.putFloat(off + 12, vis[e]);
                    ib.putInt(off + 16, faceOff[e]);
                    ib.putInt(off + 20, bakedOff[e]);
                    flatIndexCount[cursor] = indexCount[e];
                    flatFirstIndex[cursor] = firstIndex[e];
                    cursor++;
                }
            }
            uploadedInstances = mv.slice();
        }

        uploadedWithMdi = useMdi;
        if (useMdi) {
            long cmdBytes = (long) entryCount * INDIRECT_STRIDE;
            try (GpuBufferSlice.MappedView mv = tm.allocateGpuMapped(cmdBytes, 16L, GpuBuffer.USAGE_INDIRECT_PARAMETERS)) {
                ByteBuffer cb = mv.data().order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < entryCount; i++) {
                    int off = i * INDIRECT_STRIDE;
                    cb.putInt(off, flatIndexCount[i]);
                    cb.putInt(off + 4, 1);
                    cb.putInt(off + 8, flatFirstIndex[i]);
                    cb.putInt(off + 12, 0);
                    cb.putInt(off + 16, i);
                }
                uploadedIndirect = mv.slice();
            }
        } else {
            uploadedIndirect = null;
        }
    }

    /**
     * Records all grouped draws onto {@code pass} and returns the number of GPU draw calls issued.
     * Caller must already have bound the pipeline, push constants, and non-VB uniforms.
     */
    int draw(
        RenderPass pass,
        String terrainVbUniformName,
        GpuBuffer seqIndexBuffer,
        IndexType seqIndexType,
        int maxDrawIndirectCount,
        boolean nonZeroFirstInstance
    ) {
        if (entryCount == 0 || uploadedInstances == null) {
            return 0;
        }
        int draws = 0;
        if (uploadedWithMdi || nonZeroFirstInstance) {
            pass.setVertexBuffer(0, uploadedInstances);
        }
        int maxBatch = Math.max(1, maxDrawIndirectCount);
        for (int g = 0; g < groupCount; g++) {
            int count = grpCount[g];
            if (count <= 0) {
                continue;
            }
            GpuBuffer vb = grpVb[g];
            if (vb == null || vb.isClosed()) {
                continue;
            }
            GpuBuffer ib = grpIb[g] != null ? grpIb[g] : seqIndexBuffer;
            IndexType it = grpIdxType[g] != null ? grpIdxType[g] : seqIndexType;
            if (ib == null || it == null || ib.isClosed()) {
                continue;
            }
            pass.setUniform(terrainVbUniformName, vb.slice());
            pass.setIndexBuffer(ib, it);

            int start = grpCmdStart[g];
            if (uploadedWithMdi && uploadedIndirect != null) {
                long relOff = (long) start * INDIRECT_STRIDE;
                int rem = count;
                while (rem > 0) {
                    int chunk = Math.min(rem, maxBatch);
                    long len = (long) chunk * INDIRECT_STRIDE;
                    pass.drawIndexedIndirect(uploadedIndirect.slice(relOff, len), chunk);
                    draws++;
                    rem -= chunk;
                    relOff += len;
                }
            } else if (nonZeroFirstInstance) {
                for (int i = 0; i < count; i++) {
                    int idx = start + i;
                    pass.drawIndexed(flatIndexCount[idx], 1, flatFirstIndex[idx], 0, idx);
                    draws++;
                }
            } else {
                for (int i = 0; i < count; i++) {
                    int idx = start + i;
                    pass.setVertexBuffer(0, uploadedInstances.slice((long) idx * INSTANCE_STRIDE, INSTANCE_STRIDE));
                    pass.drawIndexed(flatIndexCount[idx], 1, flatFirstIndex[idx], 0, 0);
                    draws++;
                }
            }
        }
        return draws;
    }

    private int findGroup(GpuBuffer vb, GpuBuffer ib, IndexType it, boolean preserveOrder) {
        if (groupCount == 0) {
            return -1;
        }
        if (preserveOrder) {
            int last = groupCount - 1;
            return (grpVb[last] == vb && grpIb[last] == ib && grpIdxType[last] == it) ? last : -1;
        }
        for (int i = 0; i < groupCount; i++) {
            if (grpVb[i] == vb && grpIb[i] == ib && grpIdxType[i] == it) {
                return i;
            }
        }
        return -1;
    }

    private void growEntries(int cap) {
        ox = Arrays.copyOf(ox, cap);
        oy = Arrays.copyOf(oy, cap);
        oz = Arrays.copyOf(oz, cap);
        vis = Arrays.copyOf(vis, cap);
        faceOff = Arrays.copyOf(faceOff, cap);
        bakedOff = Arrays.copyOf(bakedOff, cap);
        indexCount = Arrays.copyOf(indexCount, cap);
        firstIndex = Arrays.copyOf(firstIndex, cap);
        nextInGroup = Arrays.copyOf(nextInGroup, cap);
    }

    private void growGroups(int cap) {
        grpVb = Arrays.copyOf(grpVb, cap);
        grpIb = Arrays.copyOf(grpIb, cap);
        grpIdxType = Arrays.copyOf(grpIdxType, cap);
        grpHead = Arrays.copyOf(grpHead, cap);
        grpTail = Arrays.copyOf(grpTail, cap);
        grpCount = Arrays.copyOf(grpCount, cap);
        grpCmdStart = Arrays.copyOf(grpCmdStart, cap);
    }
}