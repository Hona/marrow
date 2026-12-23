package com.marrow.hostcore;

import com.marrow.hostcore.VanillaChunkEntityAttrib21.Lwjgl3SidecarGl;
import com.marrow.hostcore.VanillaChunkEntityAttrib21.SidecarGl;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure Java 8 standalone test suite for {@link VanillaChunkEntityAttrib21}. */
public final class VanillaChunkEntityAttrib21Test {
    private static int passed;
    private static int failed;

    private VanillaChunkEntityAttrib21Test() {
    }

    /** Runs all verification checks and exits non-zero if any check fails. */
    public static void main(String[] args) {
        testVanillaChunkEntityAttrib21LifecycleRebindAndZeroLeaks();
        testVanillaChunkEntityAttrib21OwnerReuseEvictionAndFailureSafety();
        testVanillaChunkEntityAttrib21LutStagingAndReflection();

        System.out.println(
                "[VanillaChunkEntityAttrib21Test] passed=" + passed + " failed=" + failed);
        if (failed != 0) {
            System.exit(1);
        }
    }

    private static void testVanillaChunkEntityAttrib21LifecycleRebindAndZeroLeaks() {
        FakeSidecarGl gl = new FakeSidecarGl();
        gl.createVao(10);
        gl.createVao(11);
        gl.boundVao = 77;
        gl.boundArrayBuffer = 88;

        VanillaChunkEntityAttrib21 mgr = new VanillaChunkEntityAttrib21(gl);
        check(!mgr.isClosed(), "sidecar initially open");
        checkEq(0, mgr.trackedCount(), "sidecar initially empty");
        checkEq(0, mgr.bufferIdForVao(10), "untracked VAO buffer is 0");
        checkEq(0, mgr.vertexCountForVao(10), "untracked VAO vertexCount is 0");

        // Non-positive VAO IDs are no-ops.
        short[] sample = new short[] { 0, 8, 10008, 20000, 32000, (short) 40000, (short) 65535 };
        check(!mgr.upload(0, sample), "upload vao=0 returns false");
        check(!mgr.upload(-1, sample), "upload vao=-1 returns false");
        checkEq(0, gl.totalCalls, "upload invalid VAO makes 0 GL calls");

        // First upload allocates VBO, binds loc 5, uploads exact u16 bytes, restores bindings.
        check(mgr.upload(10, sample), "upload vao=10 succeeds");
        checkEq(77, gl.boundVao, "saved VAO restored after upload");
        checkEq(88, gl.boundArrayBuffer, "saved ARRAY_BUFFER restored after upload");
        checkEq(1, mgr.trackedCount(), "trackedCount=1");
        checkEq(1L, mgr.totalUploads(), "totalUploads=1");
        int vbo10 = mgr.bufferIdForVao(10);
        check(vbo10 > 0, "sidecar VBO allocated");
        checkEq(sample.length, mgr.vertexCountForVao(10), "vertexCount matches sample");
        assertSidecarAttr(gl, 10, true, vbo10, 0);
        assertSidecarData(gl, vbo10, new int[] { 0, 8, 10008, 20000, 32000, 40000, 65535 });
        checkEq(VanillaChunkEntityAttrib21.GL_STATIC_DRAW, gl.lastUsage, "upload uses GL_STATIC_DRAW");

        // Uploading when VAO 10 is already bound skips redundant bindVertexArray.
        gl.boundVao = 10;
        int bindVaoBefore = gl.bindVaoCalls;
        int genBefore = gl.genBufferCalls;
        check(mgr.upload(10, sample, 2, 3), "re-upload slice on vao=10 succeeds");
        checkEq(bindVaoBefore, gl.bindVaoCalls, "already-bound VAO skips bindVertexArray");
        checkEq(genBefore, gl.genBufferCalls, "re-upload reuses existing VBO");
        checkEq(vbo10, mgr.bufferIdForVao(10), "VBO handle reused on re-upload");
        checkEq(1, gl.buffers.size(), "no leaked buffer on re-upload");
        checkEq(3, mgr.vertexCountForVao(10), "vertexCount updated to slice length");
        checkEq(88, gl.boundArrayBuffer, "saved ARRAY_BUFFER restored on re-upload");
        assertSidecarData(gl, vbo10, new int[] { 10008, 20000, 32000 });

        // Simulate external VAO state reset, then rebind.
        FakeSidecarVao vao10 = gl.vaos.get(Integer.valueOf(10));
        vao10.enabled = false;
        vao10.boundBuffer = 0;
        vao10.stride = 0;
        vao10.divisor = 3;
        gl.boundVao = 77;
        check(mgr.rebind(10), "rebind vao=10 succeeds");
        assertSidecarAttr(gl, 10, true, vbo10, 0);
        checkEq(77, gl.boundVao, "saved VAO restored after rebind");
        checkEq(88, gl.boundArrayBuffer, "saved ARRAY_BUFFER restored after rebind");
        check(!mgr.rebind(999), "rebind untracked VAO returns false");
        check(!mgr.rebind(0), "rebind vao=0 returns false");

        // Empty/null upload detaches live VAO, disables loc 5, deletes VBO.
        check(!mgr.upload(10, null, 0, 0), "null upload detaches vao=10");
        check(!vao10.enabled, "loc 5 disabled after null upload detach");
        checkEq(0, mgr.trackedCount(), "trackedCount=0 after detach");
        checkEq(0, gl.buffers.size(), "0 leaked buffers after detach");
        checkEq(77, gl.boundVao, "saved VAO restored after detach");
        check(!mgr.detach(10), "second detach returns false");

        // release(vaoId) deletes VBO without calling bindVertexArray (safe on already-deleted VAO).
        check(mgr.upload(10, new short[] { 0, 0, 0, 0 }), "all-zero upload tracked");
        assertSidecarData(gl, mgr.bufferIdForVao(10), new int[] { 0, 0, 0, 0 });
        gl.deleteVao(10);
        int bindBeforeRelease = gl.bindVaoCalls;
        check(mgr.release(10), "release deleted vao=10 returns true");
        checkEq(bindBeforeRelease, gl.bindVaoCalls, "release does not bind VAO");
        check(!mgr.release(10), "second release returns false");
        checkEq(0, gl.buffers.size(), "0 leaked buffers after release");

        // releaseAll() disables loc 5 and deletes while each live VAO is bound, skips destroyed VAOs, and restores caller VAO.
        gl.createVao(10);
        gl.createVao(12);
        gl.boundVao = 77;
        check(mgr.upload(10, new short[] { 1 }), "upload 10 before releaseAll");
        check(mgr.upload(11, new short[] { 2 }), "upload 11 before releaseAll");
        check(mgr.upload(12, new short[] { 3 }), "upload 12 before releaseAll");
        int relVbo10 = mgr.bufferIdForVao(10);
        int relVbo11 = mgr.bufferIdForVao(11);
        int relVbo12 = mgr.bufferIdForVao(12);
        gl.deleteVao(12);
        gl.boundVaoHistory.clear();
        gl.retainedByUnboundVao.clear();
        checkEq(3, mgr.releaseAll(), "releaseAll freed 3 VBOs");
        checkEq(0, mgr.trackedCount(), "trackedCount=0 after releaseAll");
        checkEq(0, gl.buffers.size(), "0 leaked buffers after releaseAll");
        checkEq(77, gl.boundVao, "releaseAll restored caller VAO 77");
        check(!gl.vaos.get(Integer.valueOf(10)).enabled, "releaseAll disabled loc 5 on live vao=10");
        check(!gl.vaos.get(Integer.valueOf(11)).enabled, "releaseAll disabled loc 5 on live vao=11");
        checkEq(0, gl.vaos.get(Integer.valueOf(10)).boundBuffer, "releaseAll cleared vao=10 buffer ref");
        checkEq(0, gl.vaos.get(Integer.valueOf(11)).boundBuffer, "releaseAll cleared vao=11 buffer ref");
        checkEq(Integer.valueOf(10), gl.boundVaoAtDelete.get(Integer.valueOf(relVbo10)),
                "releaseAll deleted vbo10 while vao=10 was bound");
        checkEq(Integer.valueOf(11), gl.boundVaoAtDelete.get(Integer.valueOf(relVbo11)),
                "releaseAll deleted vbo11 while vao=11 was bound");
        check(!gl.boundVaoHistory.contains(Integer.valueOf(12)),
                "releaseAll did not bind destroyed vao=12");
        check(gl.boundVaoAtDelete.containsKey(Integer.valueOf(relVbo12)),
                "releaseAll still deleted vbo12 for destroyed vao=12");
        check(gl.retainedByUnboundVao.isEmpty(), "releaseAll left zero buffers retained by live VAOs");
        check(!mgr.isClosed(), "manager remains open after releaseAll");

        // detach() on a live VAO deletes while that VAO is bound; detach() on a destroyed VAO skips binding.
        check(mgr.upload(10, new short[] { 4 }), "upload 10 before detach order check");
        int detVbo10 = mgr.bufferIdForVao(10);
        gl.boundVao = 11;
        gl.retainedByUnboundVao.clear();
        check(mgr.detach(10), "detach live vao=10 succeeds");
        checkEq(Integer.valueOf(10), gl.boundVaoAtDelete.get(Integer.valueOf(detVbo10)),
                "detach deleted vbo10 while vao=10 was bound (before restoring vao=11)");
        checkEq(0, gl.vaos.get(Integer.valueOf(10)).boundBuffer, "detach cleared vao=10 buffer ref");
        check(gl.retainedByUnboundVao.isEmpty(), "detach left zero retained buffers");
        checkEq(11, gl.boundVao, "detach restored caller VAO 11");

        check(mgr.upload(10, new short[] { 4 }), "upload 10 before destroyed detach");
        gl.deleteVao(10);
        int bindBeforeDestroyedDetach = gl.bindVaoCalls;
        check(mgr.detach(10), "detach destroyed vao=10 returns true");
        checkEq(bindBeforeDestroyedDetach, gl.bindVaoCalls, "detach destroyed vao=10 does not bind VAO");
        checkEq(0, gl.buffers.size(), "detach destroyed vao=10 deletes VBO");
        gl.createVao(10);

        // close() frees remaining VBOs, is idempotent, and rejects further upload/rebind.
        check(mgr.upload(10, new short[] { 5 }), "upload after releaseAll");
        check(mgr.upload(11, new short[] { 6 }), "upload 11 after releaseAll");
        mgr.close();
        check(mgr.isClosed(), "manager closed");
        checkEq(0, mgr.trackedCount(), "trackedCount=0 after close");
        checkEq(0, gl.buffers.size(), "0 leaked buffers after close");
        mgr.close(); // idempotent
        checkEq(0, gl.buffers.size(), "second close is no-op");
        check(!mgr.release(10), "release after close returns false");
        expectThrows(IllegalStateException.class, "upload after close throws", new Runnable() {
            @Override public void run() {
                mgr.upload(10, new short[] { 1 });
            }
        });
        expectThrows(IllegalStateException.class, "rebind after close throws", new Runnable() {
            @Override public void run() {
                mgr.rebind(10);
            }
        });
    }

    private static void testVanillaChunkEntityAttrib21OwnerReuseEvictionAndFailureSafety() {
        FakeSidecarGl gl = new FakeSidecarGl();
        for (int i = 1; i <= 5; i++) {
            gl.createVao(i);
        }
        gl.boundVao = 90;
        gl.boundArrayBuffer = 91;

        VanillaChunkEntityAttrib21 mgr = new VanillaChunkEntityAttrib21(gl, 2, null);
        checkEq(2, mgr.maxEntries(), "maxEntries=2");

        Object vb1 = new Object();
        Object vb2 = new Object();
        Object vb3 = new Object();

        // VAO 1 owned by vb1, then recycled by vb2 without releasing vb1.
        check(mgr.upload(vb1, 1, new short[] { 100 }, 0, 1), "vb1 uploads vao=1");
        int vbo1 = mgr.bufferIdForOwner(vb1);
        check(vbo1 > 0, "vb1 has VBO");
        check(mgr.upload(vb2, 1, new short[] { 200, 201 }, 0, 2), "vb2 reuses vao=1");
        checkEq(vbo1, mgr.bufferIdForOwner(vb2), "vb2 reuses sidecar VBO handle");
        checkEq(0, mgr.bufferIdForOwner(vb1), "vb1 detached on VAO reuse");
        checkEq(1, gl.buffers.size(), "0 leaked buffers on VAO reuse");
        check(!mgr.release(vb1), "late release(vb1) is no-op and protects vb2");
        checkEq(vbo1, mgr.bufferIdForOwner(vb2), "vb2 VBO still alive after late release(vb1)");

        // Owner vb2 moves from VAO 1 to VAO 2: old VBO deleted cleanly.
        check(mgr.upload(vb2, 2, new short[] { 300 }, 0, 1), "vb2 moves to vao=2");
        checkEq(0, mgr.bufferIdForVao(1), "old vao=1 untracked after owner moved");
        int vbo2 = mgr.bufferIdForVao(2);
        check(vbo2 > 0 && vbo2 != vbo1, "fresh VBO allocated for vao=2");
        checkEq(1, gl.buffers.size(), "0 leaked buffers when owner moves VAOs");

        // Owner rebind and detach.
        gl.vaos.get(Integer.valueOf(2)).enabled = false;
        check(mgr.rebind(vb2), "rebind(vb2) succeeds");
        check(gl.vaos.get(Integer.valueOf(2)).enabled, "rebind(vb2) re-enabled loc 5");
        check(mgr.detach(vb2), "detach(vb2) succeeds");
        check(!gl.vaos.get(Integer.valueOf(2)).enabled, "detach(vb2) disabled loc 5");
        checkEq(0, gl.buffers.size(), "0 leaked buffers after detach(vb2)");

        // LRU eviction with maxEntries=2: upload 1, 2; inspect 1 (must NOT bump LRU); upload 3 -> evicts 1.
        check(mgr.upload(1, new short[] { 11 }), "lru upload 1");
        check(mgr.upload(2, new short[] { 22 }), "lru upload 2");
        check(mgr.bufferIdForVao(1) > 0, "read-only bufferIdForVao(1)");
        checkEq(1, mgr.vertexCountForVao(1), "read-only vertexCountForVao(1)");
        int lruVbo1 = mgr.bufferIdForVao(1);
        gl.boundVao = 2;
        gl.retainedByUnboundVao.clear();
        check(mgr.upload(3, new short[] { 33 }), "lru upload 3 evicts 1");
        checkEq(0, mgr.bufferIdForVao(1), "vao=1 evicted despite read-only lookup");
        check(!gl.vaos.get(Integer.valueOf(1)).enabled, "evicted vao=1 had loc 5 disabled");
        checkEq(Integer.valueOf(1), gl.boundVaoAtDelete.get(Integer.valueOf(lruVbo1)),
                "eviction deleted vao=1 VBO while vao=1 was bound");
        checkEq(0, gl.vaos.get(Integer.valueOf(1)).boundBuffer, "eviction cleared vao=1 buffer ref");
        check(gl.retainedByUnboundVao.isEmpty(), "eviction left zero retained buffers");
        checkEq(2, gl.boundVao, "eviction restored caller VAO 2");
        gl.boundVao = 90;
        check(mgr.bufferIdForVao(2) > 0, "vao=2 kept");
        check(mgr.bufferIdForVao(3) > 0, "vao=3 kept");
        checkEq(1L, mgr.totalEvictions(), "totalEvictions=1");
        checkEq(2, mgr.trackedCount(), "trackedCount=2");
        checkEq(2, gl.buffers.size(), "only 2 live VBOs");

        // Touch vao=2 via rebind(2), then upload vao=4 -> evicts vao=3.
        check(mgr.rebind(2), "rebind(2) bumps LRU");
        check(mgr.upload(4, new short[] { 44 }), "lru upload 4 evicts 3");
        checkEq(0, mgr.bufferIdForVao(3), "vao=3 evicted");
        check(mgr.bufferIdForVao(2) > 0, "vao=2 retained after rebind touch");
        check(mgr.bufferIdForVao(4) > 0, "vao=4 retained");
        checkEq(2L, mgr.totalEvictions(), "totalEvictions=2");

        // Updating an already-tracked VAO does not evict its neighbor.
        check(mgr.upload(2, new short[] { 23, 24 }), "update existing vao=2 does not evict");
        checkEq(2L, mgr.totalEvictions(), "totalEvictions stays 2");
        checkEq(2, mgr.trackedCount(), "trackedCount stays 2");
        checkEq(2, gl.buffers.size(), "still 2 live VBOs");

        // Owner release.
        mgr.releaseAll();
        check(mgr.upload(vb3, 5, new short[] { 55 }, 0, 1), "upload vb3");
        check(mgr.release(vb3), "release(vb3) succeeds");
        checkEq(0, gl.buffers.size(), "0 leaked buffers after release(vb3)");

        // Failure safety: genBuffers returns 0.
        gl.returnZeroOnNextGenBuffers = true;
        expectThrows(IllegalStateException.class, "genBuffers=0 throws", new Runnable() {
            @Override public void run() {
                mgr.upload(1, new short[] { 1 });
            }
        });
        checkEq(0, mgr.trackedCount(), "no entry tracked on genBuffers=0");
        checkEq(0, gl.buffers.size(), "0 leaked buffers on genBuffers=0");
        checkEq(90, gl.boundVao, "VAO restored on genBuffers=0");
        checkEq(91, gl.boundArrayBuffer, "ARRAY_BUFFER restored on genBuffers=0");

        // Failure safety: bufferData throws on fresh VBO -> deletes new VBO and restores bindings.
        gl.throwOnNextBufferData = true;
        expectThrows(RuntimeException.class, "bufferData throw on fresh VBO", new Runnable() {
            @Override public void run() {
                mgr.upload(1, new short[] { 1 });
            }
        });
        checkEq(0, mgr.trackedCount(), "fresh entry not tracked on bufferData throw");
        checkEq(0, gl.buffers.size(), "fresh VBO deleted on bufferData throw");
        checkEq(90, gl.boundVao, "VAO restored on bufferData throw");
        checkEq(91, gl.boundArrayBuffer, "ARRAY_BUFFER restored on bufferData throw");

        // Failure safety: bufferData throws on existing VBO -> keeps VBO tracked so close() frees it.
        check(mgr.upload(1, new short[] { 7 }), "seed vao=1 before failure");
        gl.throwOnNextBufferData = true;
        expectThrows(RuntimeException.class, "bufferData throw on existing VBO", new Runnable() {
            @Override public void run() {
                mgr.upload(1, new short[] { 8 });
            }
        });
        checkEq(1, mgr.trackedCount(), "existing entry remains tracked on bufferData throw");
        checkEq(90, gl.boundVao, "VAO restored on existing VBO bufferData throw");
        checkEq(91, gl.boundArrayBuffer, "ARRAY_BUFFER restored on existing VBO bufferData throw");

        // Invalid slice arguments rejected without GL calls.
        int callsBefore = gl.totalCalls;
        expectThrows(IllegalArgumentException.class, "negative offset rejected", new Runnable() {
            @Override public void run() {
                mgr.upload(1, new short[] { 1, 2 }, -1, 1);
            }
        });
        expectThrows(IllegalArgumentException.class, "out-of-range slice rejected", new Runnable() {
            @Override public void run() {
                mgr.upload(1, new short[] { 1, 2 }, 1, 2);
            }
        });
        checkEq(callsBefore, gl.totalCalls, "invalid slices make 0 GL calls");

        // Failure safety: deleteBuffers throws on one VBO during close() -> other VBO still deleted.
        check(mgr.upload(2, new short[] { 9 }), "seed vao=2 before close throw");
        int failVbo = mgr.bufferIdForVao(1);
        gl.throwOnDeleteBufferId = failVbo;
        expectThrows(RuntimeException.class, "close propagates deleteBuffers throw", new Runnable() {
            @Override public void run() {
                mgr.close();
            }
        });
        check(mgr.isClosed(), "manager marked closed even on deleteBuffers throw");
        checkEq(0, mgr.trackedCount(), "all entries cleared on deleteBuffers throw");
        checkEq(0, gl.buffers.size(), "all remaining VBOs deleted despite single deleteBuffers throw");

        // Constructor validation.
        expectThrows(NullPointerException.class, "null gl rejected", new Runnable() {
            @Override public void run() {
                new VanillaChunkEntityAttrib21(null);
            }
        });
        expectThrows(IllegalArgumentException.class, "maxEntries=0 rejected", new Runnable() {
            @Override public void run() {
                new VanillaChunkEntityAttrib21(gl, 0, null);
            }
        });
    }

    private static void testVanillaChunkEntityAttrib21LutStagingAndReflection() {
        FakeSidecarGl gl = new FakeSidecarGl();
        gl.createVao(21);
        gl.createVao(22);

        HostDiagRing diag = new HostDiagRing();
        VanillaChunkEntityAttrib21 mgr = new VanillaChunkEntityAttrib21(gl, diag);

        // Empty LUT defaults every state to 0 and skips recording (0 GL work when shaders are off).
        check(!mgr.hasActiveLut(), "LUT initially inactive");
        checkEq(0, mgr.lutEpoch(), "initial LUT epoch 0");
        checkEq(0, mgr.lookupEntityId(0), "empty LUT state 0 -> 0");
        checkEq(0, mgr.lookupEntityId(42), "empty LUT state 42 -> 0");
        checkEq(0, mgr.lookupEntityId(-1), "negative state -> 0");

        Object builder0 = new Object();
        Object mesh0 = new Object();
        mgr.recordVertices(builder0, 1, 4);
        checkEq(0, mgr.finishBuilder(builder0, mesh0), "empty LUT stages 0 vertices");
        checkEq(0, mgr.pendingMeshCount(), "no pending mesh when LUT empty");

        // clampEntityId bounds.
        checkEq(0, VanillaChunkEntityAttrib21.clampEntityId(-10), "clamp -10 -> 0");
        checkEq(0, VanillaChunkEntityAttrib21.clampEntityId(0), "clamp 0 -> 0");
        checkEq(32000, VanillaChunkEntityAttrib21.clampEntityId(32000), "clamp 32000 -> 32000");
        checkEq(65535, VanillaChunkEntityAttrib21.clampEntityId(70000), "clamp 70000 -> 65535");

        // Install LUT (defensive copy).
        short[] lut = new short[] { 0, (short) 32000, (short) 40000, 0, 8 };
        mgr.setStateEntityLut(7, lut);
        lut[1] = 123; // mutate caller array
        check(mgr.hasActiveLut(), "LUT active");
        checkEq(7, mgr.lutEpoch(), "LUT epoch 7");
        checkEq(5, mgr.lutLength(), "LUT length 5");
        checkEq(32000, mgr.lookupEntityId(1), "state 1 -> 32000 (defensive copy intact)");
        checkEq(40000, mgr.lookupEntityId(2), "state 2 -> 40000 unsigned");
        checkEq(0, mgr.lookupEntityId(3), "state 3 -> 0 unmapped");
        checkEq(0, mgr.lookupEntityId(99), "out-of-range state -> 0");

        // Accumulate spans including gap zero-fill, truncation on reused builder, and trailing zero-pad.
        Object builder = new Object();
        Object mesh = new Object();
        mgr.recordVertices(builder, 1, 2);        // [32000, 32000]
        mgr.recordVertexSpan(builder, 2, 4, 6);   // gap [2,4) -> 0: [32000, 32000, 0, 0, 40000, 40000]
        mgr.recordVertexSpan(builder, 4, 5, 7);   // truncate back to 5, then [8, 8]
        checkEq(8, mgr.finishBuilder(builder, mesh, 8), "finishBuilder pads to expectedVertexCount 8");
        checkEq(1, mgr.pendingMeshCount(), "1 pending mesh");

        // Bind private arrayObjectId getter via SymbolTable (identity mode).
        SymbolTable identity = SymbolTable.identity(SymbolTable.MC_26_1_2);
        String fakeVbName = FakeVertexBufferObj.class.getName().replace('.', '/');
        String fakeBbName = FakeBufferBuilderObj.class.getName().replace('.', '/');
        MethodHandle vaoGetter = VanillaChunkEntityAttrib21.bindIntFieldGetter(
                identity, FakeVertexBufferObj.class.getClassLoader(), fakeVbName, "arrayObjectId", diag);
        MethodHandle vertsGetter = VanillaChunkEntityAttrib21.bindIntFieldGetter(
                identity, FakeBufferBuilderObj.class.getClassLoader(), fakeBbName, "vertices", diag);
        check(vaoGetter != null, "bindIntFieldGetter resolves private arrayObjectId");
        check(vertsGetter != null, "bindIntFieldGetter resolves private vertices");
        mgr.setArrayObjectIdGetter(vaoGetter);

        FakeVertexBufferObj vb = new FakeVertexBufferObj(21);
        FakeVertexBufferObj otherVb = new FakeVertexBufferObj(22);
        checkEq(21, mgr.readVaoId(vb), "readVaoId reads private field");
        try {
            FakeBufferBuilderObj bb = new FakeBufferBuilderObj(64);
            checkEq(64, (int) vertsGetter.invokeExact((Object) bb), "vertsGetter reads private field");
        } catch (Throwable t) {
            throw new AssertionError(t);
        }

        // beginUpload / mismatched endUpload / matching endUpload.
        check(mgr.beginUpload(vb, mesh), "beginUpload returns true for staged mesh");
        checkEq(0, mgr.pendingMeshCount(), "pending mesh consumed by beginUpload");
        check(!mgr.endUpload(otherVb), "mismatched endUpload does not consume vb latch");
        check(mgr.endUpload(vb), "matching endUpload uploads via readVaoId");
        int vbo21 = mgr.bufferIdForVao(21);
        assertSidecarData(gl, vbo21, new int[] { 32000, 32000, 0, 0, 40000, 8, 8, 0 });

        // Reusing vb for an un-staged mesh detaches stale sidecar VBO and disables loc 5.
        Object unstagedMesh = new Object();
        check(!mgr.beginUpload(vb, unstagedMesh), "beginUpload returns false for unstaged mesh");
        check(!mgr.endUpload(vb, 21), "endUpload detaches stale sidecar VBO");
        checkEq(0, mgr.bufferIdForVao(21), "stale sidecar VBO removed");
        check(!gl.vaos.get(Integer.valueOf(21)).enabled, "loc 5 disabled for unstaged mesh");
        checkEq(0, gl.buffers.size(), "0 leaked buffers");

        // discardBuilder and clearPending.
        mgr.recordVertices(builder, 1, 4);
        mgr.discardBuilder(builder);
        checkEq(0, mgr.finishBuilder(builder, new Object()), "discarded builder stages 0");
        mgr.recordVertices(builder, 1, 4);
        Object droppedMesh = new Object();
        checkEq(4, mgr.finishBuilder(builder, droppedMesh), "staged dropped mesh");
        mgr.clearPending();
        checkEq(0, mgr.pendingMeshCount(), "clearPending empties pending meshes");

        // Reflective missing bindings return null cleanly.
        check(VanillaChunkEntityAttrib21.bindArrayObjectIdGetter(null, null, diag) == null,
                "null SymbolTable returns null getter");
        check(VanillaChunkEntityAttrib21.bindArrayObjectIdGetter(identity, null, diag) == null,
                "missing VertexBuffer class returns null getter");
        check(VanillaChunkEntityAttrib21.bindBufferBuilderVerticesGetter(identity, null, diag) == null,
                "missing BufferBuilder class returns null getter");

        // Owner verification: closed/reassigned VertexBuffer VAO is never bound on releaseAll or detach.
        FakeVertexBufferObj ownedVb = new FakeVertexBufferObj(21);
        FakeVertexBufferObj staleVb = new FakeVertexBufferObj(22);
        check(mgr.upload(ownedVb, 21, new short[] { 7 }, 0, 1), "upload ownedVb on vao=21");
        check(mgr.upload(staleVb, 22, new short[] { 8 }, 0, 1), "upload staleVb on vao=22");
        staleVb.arrayObjectId = -1; // Simulate VertexBuffer.close() before releaseAll().
        gl.boundVao = 0;
        gl.boundVaoHistory.clear();
        checkEq(2, mgr.releaseAll(), "releaseAll deletes both owned and stale owner VBOs");
        check(!gl.vaos.get(Integer.valueOf(21)).enabled, "still-owned vao=21 had loc 5 disabled");
        check(gl.vaos.get(Integer.valueOf(22)).enabled, "no-longer-owned vao=22 was not touched");
        check(!gl.boundVaoHistory.contains(Integer.valueOf(22)), "releaseAll did not bind unowned vao=22");

        // disableVertexAttribArray failure during detach still deletes VBO while VAO is bound and restores caller VAO.
        gl.vaos.get(Integer.valueOf(21)).enabled = true;
        check(mgr.upload(21, new short[] { 9 }), "upload 21 before disable throw");
        int failDisVbo = mgr.bufferIdForVao(21);
        gl.boundVao = 22;
        gl.throwOnNextDisableAttrib = true;
        expectThrows(RuntimeException.class, "detach propagates disableVertexAttribArray failure", new Runnable() {
            @Override public void run() {
                mgr.detach(21);
            }
        });
        checkEq(Integer.valueOf(21), gl.boundVaoAtDelete.get(Integer.valueOf(failDisVbo)),
                "VBO deleted while vao=21 bound despite disable failure");
        checkEq(22, gl.boundVao, "caller VAO 22 restored after disable failure");
        checkEq(0, gl.buffers.size(), "no leaked VBO after disable failure");

        // Reflective Lwjgl3SidecarGl binding with capability-gated divisor selection.
        StubSidecarGlStatic.reset();
        StubSidecarGlStatic.currentCaps = new StubSidecarCaps(true, true);
        Lwjgl3SidecarGl bound = Lwjgl3SidecarGl.bindFromClasses(
                StubSidecarGlStatic.class, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                StubSidecarGlStatic.class, null, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                StubSidecarGlStatic.class, diag);
        check(bound != null, "Lwjgl3SidecarGl binds complete stub");
        check(bound.hasVertexAttribDivisor(), "OpenGL33=true enables divisor");
        VanillaChunkEntityAttrib21 reflMgr = new VanillaChunkEntityAttrib21(bound, diag);
        check(reflMgr.upload(30, new short[] { 10, 20 }), "Lwjgl3SidecarGl upload succeeds");
        checkEq(1, StubSidecarGlStatic.genCalls, "Lwjgl3SidecarGl called glGenBuffers");
        checkEq(1, StubSidecarGlStatic.bufferDataCalls, "Lwjgl3SidecarGl called glBufferData");
        checkEq(1, StubSidecarGlStatic.enableCalls, "Lwjgl3SidecarGl called glEnableVertexAttribArray");
        checkEq(1, StubSidecarGlStatic.ptrCalls, "Lwjgl3SidecarGl called glVertexAttribPointer");
        checkEq(1, StubSidecarGlStatic.divisorCalls, "OpenGL33=true called core glVertexAttribDivisor");
        checkEq(0, StubSidecarGlStatic.arbDivisorCalls, "OpenGL33=true did not call ARB divisor");
        check(reflMgr.detach(30), "Lwjgl3SidecarGl detach succeeds");
        checkEq(1, StubSidecarGlStatic.disableCalls, "Lwjgl3SidecarGl called glDisableVertexAttribArray");
        checkEq(1, StubSidecarGlStatic.deleteCalls, "Lwjgl3SidecarGl called glDeleteBuffers");
        bound.deleteBuffers(0);
        checkEq(1, StubSidecarGlStatic.deleteCalls, "Lwjgl3SidecarGl ignores deleteBuffers(0)");
        check(!bound.isVertexArray(0), "Lwjgl3SidecarGl.isVertexArray(0) is false");
        reflMgr.close();

        // OpenGL 3.2 with GL_ARB_instanced_arrays (GL33 class still present on classpath) selects ARB.
        StubSidecarGlStatic.reset();
        StubSidecarGlStatic.currentCaps = new StubSidecarCaps(false, true);
        Lwjgl3SidecarGl arbOnly = Lwjgl3SidecarGl.bindFromClasses(
                StubSidecarGlStatic.class, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                StubSidecarGlStatic.class, null, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                StubSidecarGlStatic.class, diag);
        check(arbOnly != null && arbOnly.hasVertexAttribDivisor(), "ARB_instanced_arrays enables ARB divisor");
        arbOnly.vertexAttribDivisor(5, 0);
        checkEq(0, StubSidecarGlStatic.divisorCalls, "GL33 core divisor skipped on OpenGL 3.2");
        checkEq(1, StubSidecarGlStatic.arbDivisorCalls, "ARB divisor invoked when OpenGL33=false");

        // OpenGL 3.2 without GL_ARB_instanced_arrays leaves divisor handle null even when GL33/ARB classes exist.
        StubSidecarGlStatic.reset();
        StubSidecarGlStatic.currentCaps = new StubSidecarCaps(false, false);
        Lwjgl3SidecarGl gl32NoInst = Lwjgl3SidecarGl.bindFromClasses(
                StubSidecarGlStatic.class, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                StubSidecarGlStatic.class, null, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                StubSidecarGlStatic.class, diag);
        check(gl32NoInst != null && !gl32NoInst.hasVertexAttribDivisor(),
                "OpenGL 3.2 without instanced arrays leaves divisor null");
        gl32NoInst.vertexAttribDivisor(5, 0);
        checkEq(0, StubSidecarGlStatic.divisorCalls, "core divisor skipped on plain OpenGL 3.2");
        checkEq(0, StubSidecarGlStatic.arbDivisorCalls, "ARB divisor skipped on plain OpenGL 3.2");

        // Switching to a 3.3 context re-selects core; switching back to 3.2 skips again.
        StubSidecarGlStatic.currentCaps = new StubSidecarCaps(true, false);
        gl32NoInst.vertexAttribDivisor(5, 0);
        checkEq(1, StubSidecarGlStatic.divisorCalls, "context upgrade to 3.3 enables core divisor");
        StubSidecarGlStatic.currentCaps = new StubSidecarCaps(false, false);
        gl32NoInst.vertexAttribDivisor(5, 0);
        checkEq(1, StubSidecarGlStatic.divisorCalls, "context downgrade to 3.2 skips core divisor");
        StubSidecarGlStatic.currentCaps.OpenGL33 = true;
        gl32NoInst.invalidateCapabilities();
        gl32NoInst.vertexAttribDivisor(5, 0);
        checkEq(2, StubSidecarGlStatic.divisorCalls, "invalidateCapabilities re-probes mutated caps");

        // Binding with no current context (IllegalStateException) defers probing until a context is current.
        StubSidecarGlStatic.reset();
        StubSidecarGlStatic.throwNoContextOnCaps = true;
        Lwjgl3SidecarGl deferred = Lwjgl3SidecarGl.bindFromClasses(
                StubSidecarGlStatic.class, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                StubSidecarGlStatic.class, null, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                StubSidecarGlStatic.class, diag);
        check(deferred != null && !deferred.hasVertexAttribDivisor(), "no-context bind leaves divisor null");
        deferred.vertexAttribDivisor(5, 0);
        checkEq(0, StubSidecarGlStatic.divisorCalls + StubSidecarGlStatic.arbDivisorCalls,
                "no-context divisor call is safe no-op");
        StubSidecarGlStatic.throwNoContextOnCaps = false;
        StubSidecarGlStatic.currentCaps = new StubSidecarCaps(false, true);
        deferred.vertexAttribDivisor(5, 0);
        checkEq(1, StubSidecarGlStatic.arbDivisorCalls, "deferred probe selects ARB once context is current");

        // Without GL capabilities class (8-arg bindFromClasses), divisor is left null (never assumed supported).
        StubSidecarGlStatic.reset();
        Lwjgl3SidecarGl noCaps = Lwjgl3SidecarGl.bindFromClasses(
                StubSidecarGlStatic.class, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                StubSidecarGlStatic.class, null, StubSidecarGlStatic.class, StubSidecarGlStatic.class, diag);
        check(noCaps != null && !noCaps.hasVertexAttribDivisor(), "missing GL class leaves divisor null");
        noCaps.vertexAttribDivisor(5, 0);
        checkEq(0, StubSidecarGlStatic.divisorCalls + StubSidecarGlStatic.arbDivisorCalls,
                "missing GL class never calls divisor");

        // Optional GL33 divisor absent still binds cleanly via ARBVertexArrayObject.
        Lwjgl3SidecarGl noDivisor = Lwjgl3SidecarGl.bindFromClasses(
                StubSidecarGlStatic.class, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                null, StubSidecarGlStatic.class, null, null, StubSidecarGlStatic.class, diag);
        check(noDivisor != null && !noDivisor.hasVertexAttribDivisor(),
                "Lwjgl3SidecarGl binds via ARBVertexArrayObject without GL33");
        noDivisor.vertexAttribDivisor(5, 0);
        checkEq(0, StubSidecarGlStatic.divisorCalls, "no-op divisor when GL33 absent");

        // Missing required methods return null.
        check(Lwjgl3SidecarGl.bindFromClasses(
                Object.class, Object.class, Object.class, Object.class, null, null, null, diag) == null,
                "Lwjgl3SidecarGl returns null when required methods missing");
        check(Lwjgl3SidecarGl.bindFromClasses(
                null, StubSidecarGlStatic.class, StubSidecarGlStatic.class,
                StubSidecarGlStatic.class, null, null, null, diag) == null,
                "Lwjgl3SidecarGl returns null when gl11 is null");

        // Resetting LUT to empty clears active flag and preserves default 0 lookup.
        mgr.setStateEntityLut(8, null);
        check(!mgr.hasActiveLut(), "null LUT disables active flag");
        checkEq(8, mgr.lutEpoch(), "LUT epoch updated to 8");
        checkEq(0, mgr.lookupEntityId(1), "cleared LUT returns 0");
        mgr.clearThreadBuilders();
        mgr.close();
        checkEq(0, gl.buffers.size(), "0 leaked buffers at end of LUT/staging test");
    }

    private static void assertSidecarAttr(
            FakeSidecarGl gl, int vaoId, boolean enabled, int expectedVbo, int expectedDivisor) {
        FakeSidecarVao v = gl.vaos.get(Integer.valueOf(vaoId));
        check(v != null, "sidecar VAO " + vaoId + " exists");
        checkEq(Boolean.valueOf(enabled), Boolean.valueOf(v.enabled), "sidecar loc5 enabled");
        checkEq(VanillaChunkEntityAttrib21.ATTR_LOC_MC_ENTITY, v.attrIndex, "sidecar attr index 5");
        checkEq(1, v.size, "sidecar attr size 1");
        checkEq(VanillaChunkEntityAttrib21.GL_UNSIGNED_SHORT, v.type, "sidecar attr GL_UNSIGNED_SHORT");
        checkEq(Boolean.FALSE, Boolean.valueOf(v.normalized), "sidecar attr non-normalized");
        checkEq(2, v.stride, "sidecar attr stride 2");
        checkEq(0L, v.offset, "sidecar attr offset 0");
        checkEq(expectedVbo, v.boundBuffer, "sidecar attr bound VBO");
        checkEq(expectedDivisor, v.divisor, "sidecar attr divisor");
    }

    private static void assertSidecarData(FakeSidecarGl gl, int vboId, int[] expectedUnsigned) {
        byte[] raw = gl.buffers.get(Integer.valueOf(vboId));
        check(raw != null && raw.length == expectedUnsigned.length * 2,
                "sidecar VBO " + vboId + " byte len");
        ByteBuffer view = ByteBuffer.wrap(raw).order(ByteOrder.nativeOrder());
        for (int i = 0; i < expectedUnsigned.length; i++) {
            checkEq(expectedUnsigned[i], view.getShort(i * 2) & 0xFFFF,
                    "sidecar VBO " + vboId + " elem " + i);
        }
    }

    private static void check(boolean cond, String label) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.err.println("[FAIL] " + label);
        }
    }

    private static void checkEq(int expected, int actual, String label) {
        if (expected == actual) {
            passed++;
        } else {
            failed++;
            System.err.println("[FAIL] " + label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkEq(long expected, long actual, String label) {
        if (expected == actual) {
            passed++;
        } else {
            failed++;
            System.err.println("[FAIL] " + label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkEq(Object expected, Object actual, String label) {
        if (expected == null ? actual == null : expected.equals(actual)) {
            passed++;
        } else {
            failed++;
            System.err.println("[FAIL] " + label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void expectThrows(Class<? extends Throwable> expected, String label, Runnable r) {
        try {
            r.run();
            failed++;
            System.err.println("[FAIL] " + label + ": expected " + expected.getSimpleName());
        } catch (Throwable t) {
            if (expected.isInstance(t)) {
                passed++;
            } else {
                failed++;
                System.err.println("[FAIL] " + label + ": expected " + expected.getSimpleName() + ", got " + t);
            }
        }
    }

    private static final class FakeVertexBufferObj {
        private int arrayObjectId;

        FakeVertexBufferObj(int arrayObjectId) {
            this.arrayObjectId = arrayObjectId;
        }
    }

    private static final class FakeBufferBuilderObj {
        private final int vertices;

        FakeBufferBuilderObj(int vertices) {
            this.vertices = vertices;
        }
    }

    private static final class FakeSidecarVao {
        boolean enabled;
        int attrIndex = -1;
        int size;
        int type;
        boolean normalized = true;
        int stride = -1;
        long offset = -1L;
        int boundBuffer;
        int divisor = -1;
    }

    private static final class FakeSidecarGl implements SidecarGl {
        final Map<Integer, byte[]> buffers = new HashMap<Integer, byte[]>();
        final Map<Integer, FakeSidecarVao> vaos = new HashMap<Integer, FakeSidecarVao>();
        final Map<Integer, Integer> boundVaoAtDelete = new HashMap<Integer, Integer>();
        final List<Integer> boundVaoHistory = new ArrayList<Integer>();
        final Set<Integer> retainedByUnboundVao = new HashSet<Integer>();
        int nextBuf = 1;
        int boundVao;
        int boundArrayBuffer;
        int totalCalls;
        int genBufferCalls;
        int bindVaoCalls;
        int lastUsage;
        boolean returnZeroOnNextGenBuffers;
        boolean throwOnNextBufferData;
        boolean throwOnNextDisableAttrib;
        int throwOnDeleteBufferId;

        void createVao(int vaoId) {
            vaos.put(Integer.valueOf(vaoId), new FakeSidecarVao());
        }

        void deleteVao(int vaoId) {
            vaos.remove(Integer.valueOf(vaoId));
        }

        @Override public int genBuffers() {
            totalCalls++;
            genBufferCalls++;
            if (returnZeroOnNextGenBuffers) {
                returnZeroOnNextGenBuffers = false;
                return 0;
            }
            int id = nextBuf++;
            buffers.put(Integer.valueOf(id), new byte[0]);
            return id;
        }

        @Override public void deleteBuffers(int buffer) {
            totalCalls++;
            boundVaoAtDelete.put(Integer.valueOf(buffer), Integer.valueOf(boundVao));
            if (buffers.remove(Integer.valueOf(buffer)) == null) {
                throw new IllegalStateException("Double/unknown sidecar deleteBuffers(" + buffer + ")");
            }
            FakeSidecarVao bound = vaos.get(Integer.valueOf(boundVao));
            if (bound != null && bound.boundBuffer == buffer) {
                bound.boundBuffer = 0;
            }
            for (Map.Entry<Integer, FakeSidecarVao> e : vaos.entrySet()) {
                if (e.getKey().intValue() != boundVao && e.getValue().boundBuffer == buffer) {
                    retainedByUnboundVao.add(Integer.valueOf(buffer));
                }
            }
            if (throwOnDeleteBufferId != 0 && buffer == throwOnDeleteBufferId) {
                throwOnDeleteBufferId = 0;
                throw new RuntimeException("simulated sidecar deleteBuffers failure " + buffer);
            }
        }

        @Override public void bindBuffer(int target, int buffer) {
            totalCalls++;
            if (target != VanillaChunkEntityAttrib21.GL_ARRAY_BUFFER) {
                throw new IllegalArgumentException("Unexpected target " + target);
            }
            boundArrayBuffer = buffer;
        }

        @Override public void bufferData(int target, ByteBuffer data, int usage) {
            totalCalls++;
            if (!data.isDirect()) {
                throw new IllegalArgumentException("sidecar bufferData requires direct ByteBuffer");
            }
            if (throwOnNextBufferData) {
                throwOnNextBufferData = false;
                throw new RuntimeException("simulated sidecar bufferData failure");
            }
            if (target != VanillaChunkEntityAttrib21.GL_ARRAY_BUFFER) {
                throw new IllegalArgumentException("Unexpected target " + target);
            }
            lastUsage = usage;
            byte[] copy = new byte[data.remaining()];
            int pos = data.position();
            data.get(copy);
            data.position(pos);
            buffers.put(Integer.valueOf(boundArrayBuffer), copy);
        }

        @Override public void bindVertexArray(int vao) {
            totalCalls++;
            bindVaoCalls++;
            boundVao = vao;
            boundVaoHistory.add(Integer.valueOf(vao));
        }

        @Override public boolean isVertexArray(int vao) {
            totalCalls++;
            return vaos.containsKey(Integer.valueOf(vao));
        }

        private FakeSidecarVao currentVao() {
            FakeSidecarVao v = vaos.get(Integer.valueOf(boundVao));
            if (v == null) {
                throw new IllegalStateException("Bound VAO " + boundVao + " does not exist");
            }
            return v;
        }

        @Override public void enableVertexAttribArray(int index) {
            totalCalls++;
            FakeSidecarVao v = currentVao();
            v.enabled = true;
            v.attrIndex = index;
        }

        @Override public void disableVertexAttribArray(int index) {
            totalCalls++;
            if (throwOnNextDisableAttrib) {
                throwOnNextDisableAttrib = false;
                throw new RuntimeException("simulated sidecar disableVertexAttribArray failure");
            }
            FakeSidecarVao v = currentVao();
            v.enabled = false;
            v.attrIndex = index;
        }

        @Override public void vertexAttribPointer(
                int index, int size, int type, boolean normalized, int stride, long pointerOffset) {
            totalCalls++;
            FakeSidecarVao v = currentVao();
            v.attrIndex = index;
            v.size = size;
            v.type = type;
            v.normalized = normalized;
            v.stride = stride;
            v.offset = pointerOffset;
            v.boundBuffer = boundArrayBuffer;
        }

        @Override public void vertexAttribDivisor(int index, int divisor) {
            totalCalls++;
            FakeSidecarVao v = currentVao();
            v.attrIndex = index;
            v.divisor = divisor;
        }

        @Override public int getInteger(int pname) {
            totalCalls++;
            if (pname == VanillaChunkEntityAttrib21.GL_VERTEX_ARRAY_BINDING) {
                return boundVao;
            }
            if (pname == VanillaChunkEntityAttrib21.GL_ARRAY_BUFFER_BINDING) {
                return boundArrayBuffer;
            }
            throw new IllegalArgumentException("Unexpected pname " + pname);
        }
    }

    /** Public stub mimicking LWJGL 3 {@code GLCapabilities} fields for {@link Lwjgl3SidecarGl}. */
    public static final class StubSidecarCaps {
        /** Simulated OpenGL 3.3 capability flag. */
        public boolean OpenGL33;
        /** Simulated {@code GL_ARB_instanced_arrays} capability flag. */
        public boolean GL_ARB_instanced_arrays;

        StubSidecarCaps(boolean openGl33, boolean arbInstanced) {
            this.OpenGL33 = openGl33;
            this.GL_ARB_instanced_arrays = arbInstanced;
        }
    }

    /** Public static stub mimicking LWJGL 3 entry points for {@link Lwjgl3SidecarGl}. */
    public static final class StubSidecarGlStatic {
        static int nextId = 1;
        static int genCalls;
        static int deleteCalls;
        static int bufferDataCalls;
        static int enableCalls;
        static int disableCalls;
        static int ptrCalls;
        static int divisorCalls;
        static int arbDivisorCalls;
        static boolean throwNoContextOnCaps;
        static StubSidecarCaps currentCaps = new StubSidecarCaps(true, true);

        static void reset() {
            nextId = 1;
            genCalls = 0;
            deleteCalls = 0;
            bufferDataCalls = 0;
            enableCalls = 0;
            disableCalls = 0;
            ptrCalls = 0;
            divisorCalls = 0;
            arbDivisorCalls = 0;
            throwNoContextOnCaps = false;
            currentCaps = new StubSidecarCaps(true, true);
        }

        /** Stub capability query. */
        public static StubSidecarCaps getCapabilities() {
            if (throwNoContextOnCaps) {
                throw new IllegalStateException("No OpenGL context is current");
            }
            return currentCaps;
        }
        /** Stub glGenBuffers. */
        public static int glGenBuffers() { genCalls++; return nextId++; }
        /** Stub glDeleteBuffers. */
        public static void glDeleteBuffers(int id) { deleteCalls++; }
        /** Stub glBindBuffer. */
        public static void glBindBuffer(int t, int id) { }
        /** Stub glBufferData. */
        public static void glBufferData(int t, ByteBuffer b, int u) { bufferDataCalls++; }
        /** Stub glBindVertexArray. */
        public static void glBindVertexArray(int vao) { }
        /** Stub glIsVertexArray. */
        public static boolean glIsVertexArray(int vao) { return vao > 0; }
        /** Stub glEnableVertexAttribArray. */
        public static void glEnableVertexAttribArray(int i) { enableCalls++; }
        /** Stub glDisableVertexAttribArray. */
        public static void glDisableVertexAttribArray(int i) { disableCalls++; }
        /** Stub glVertexAttribPointer. */
        public static void glVertexAttribPointer(int i, int s, int t, boolean n, int st, long p) { ptrCalls++; }
        /** Stub glVertexAttribDivisor. */
        public static void glVertexAttribDivisor(int i, int d) { divisorCalls++; }
        /** Stub glVertexAttribDivisorARB. */
        public static void glVertexAttribDivisorARB(int i, int d) { arbDivisorCalls++; }
        /** Stub glGetInteger. */
        public static int glGetInteger(int p) { return 0; }
    }
}
