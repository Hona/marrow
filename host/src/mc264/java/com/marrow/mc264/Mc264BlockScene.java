package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.BlockRenderPipelineVariant;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

/**
 * Client-only Renderpearl backend for {@code Gpu.world_block_draw} ({@code 414}), retained
 * {@code Gpu.block_scene_{upsert,draw,free}} ({@code 415..417}), and in-GUI 3D
 * {@code Ui.block_scene} ({@code 418}).
 *
 * <p>Zero OpenGL and zero bytecode hooks: {@code F3+T} invalidation detects {@link BlockStateModelSet}
 * and {@link FluidStateModelSet} identity changes, and {@link #clearSlot(int)} is thread-safe so
 * disabled, reloaded, unloaded, or quarantined mod slots release their scenes cleanly (deferring
 * {@link GpuBuffer#close()} to the render thread).
 */
final class Mc264BlockScene {
    static final int LAYER_SOLID = 0;
    static final int LAYER_CUTOUT = 1;
    static final int LAYER_TRANSLUCENT = 2;
    static final int LAYER_COUNT = 3;

    private static final int DEPTH_DEFAULT = 0;
    private static final int DEPTH_NO_WRITE = 1;
    private static final int DEPTH_BIAS = 2;
    private static final int DEPTH_BIAS_NO_WRITE = 3;
    private static final int DEPTH_NONE = 4;
    private static final int DEPTH_MODE_COUNT = 5;
    private static final int PIPELINE_COUNT = LAYER_COUNT * DEPTH_MODE_COUNT * 2;

    static final int FULLBRIGHT_LIGHT = 0x00F0_00F0;
    private static final int DEFAULT_GRASS_TINT = 0x91BD59;
    private static final int DEFAULT_FOLIAGE_TINT = 0x77AB2F;
    private static final int DEFAULT_WATER_TINT = 0x3F76E4;
    private static final float PIP_FOV_DEG = 45.0f;
    private static final float EPS = 1.0e-5f;

    /** Reverse-Z polygon depth bias matching vanilla {@code RenderPipelines} ({@code +1.0f, +10.0f}). */
    private static final float REVERSE_Z_BIAS_SCALE = 1.0f;
    private static final float REVERSE_Z_BIAS_CONST = 10.0f;

    private static final Object LOCK = new Object();
    private static final HashMap<Long, RetainedScene> SCENES = new HashMap<>();
    private static final HashMap<Long, StagingUpload> STAGING = new HashMap<>();
    private static int totalBlocks;

    private static final ArrayList<WorldBlockCmd> WORLD_BLOCKS = new ArrayList<>();
    private static final ArrayList<SceneDrawCmd> SCENE_DRAWS = new ArrayList<>();
    private static final ArrayList<UiSceneCmd> UI_SCENES = new ArrayList<>();
    private static final ConcurrentLinkedQueue<GpuBuffer> PENDING_CLOSE = new ConcurrentLinkedQueue<>();

    private static final RenderPipeline[] PIPELINES = new RenderPipeline[PIPELINE_COUNT];
    private static boolean warnedWorldFail;
    private static boolean warnedUiFail;
    private static boolean warnedGrayscaleFail;

    private Mc264BlockScene() {}

    record WorldBlockCmd(
        int slot,
        double x, double y, double z,
        int stateId,
        float sx, float sy, float sz,
        int tintRgba,
        float clipYMin, float clipYMax,
        int cullMask, int blockLight, int skyLight, int flags
    ) {}

    record SceneDrawCmd(
        int slot, int sceneId, int flags,
        double ox, double oy, double oz,
        float sx, float sy, float sz,
        float yawDeg, int tintRgba
    ) {}

    record UiSceneCmd(
        int slot, int sceneId, int flags,
        float rx, float ry, float rw, float rh,
        float yawDeg, float pitchDeg, float panX, float panY, float zoom,
        float cx, float cy, float cw, float ch
    ) {}

    private static final class StagingUpload {
        final int flags;
        final int total;
        final short[] xs;
        final short[] ys;
        final short[] zs;
        final int[] stateIds;
        final int[] tints;
        int received;

        StagingUpload(int flags, int total) {
            this.flags = flags;
            this.total = total;
            this.xs = new short[total];
            this.ys = new short[total];
            this.zs = new short[total];
            this.stateIds = new int[total];
            this.tints = new int[total];
        }
    }

    static final class RetainedScene {
        final int slot;
        final int sceneId;
        int flags;
        int count;
        short[] xs;
        short[] ys;
        short[] zs;
        int[] stateIds;
        int[] tints;
        int minX;
        int minY;
        int minZ;
        int maxX;
        int maxY;
        int maxZ;
        boolean hasBounds;

        boolean dirty = true;
        BlockStateModelSet bakedModelSet;
        FluidStateModelSet bakedFluidSet;
        ClientLevel bakedLevel;
        final GpuBuffer[] vbos = new GpuBuffer[LAYER_COUNT];
        final int[] indexCounts = new int[LAYER_COUNT];

        RetainedScene(int slot, int sceneId) {
            this.slot = slot;
            this.sceneId = sceneId;
        }

        void setData(int flags, int count, short[] xs, short[] ys, short[] zs, int[] stateIds, int[] tints) {
            this.flags = flags;
            this.count = count;
            this.xs = xs;
            this.ys = ys;
            this.zs = zs;
            this.stateIds = stateIds;
            this.tints = tints;
            recomputeBounds();
            enqueueGpuClose();
            this.dirty = true;
        }

        void recomputeBounds() {
            boolean any = false;
            int x0 = 0, y0 = 0, z0 = 0, x1 = 0, y1 = 0, z1 = 0;
            for (int i = 0; i < count; i++) {
                if (stateIds[i] == 0 || (tints[i] & 0xFF) == 0) continue;
                int x = xs[i];
                int y = ys[i];
                int z = zs[i];
                if (!any) {
                    x0 = x1 = x;
                    y0 = y1 = y;
                    z0 = z1 = z;
                    any = true;
                } else {
                    if (x < x0) x0 = x;
                    if (y < y0) y0 = y;
                    if (z < z0) z0 = z;
                    if (x > x1) x1 = x;
                    if (y > y1) y1 = y;
                    if (z > z1) z1 = z;
                }
            }
            this.hasBounds = any;
            this.minX = x0;
            this.minY = y0;
            this.minZ = z0;
            this.maxX = x1 + 1;
            this.maxY = y1 + 1;
            this.maxZ = z1 + 1;
        }

        float centerX() { return hasBounds ? (minX + maxX) * 0.5f : 0.0f; }
        float centerY() { return hasBounds ? (minY + maxY) * 0.5f : 0.0f; }
        float centerZ() { return hasBounds ? (minZ + maxZ) * 0.5f : 0.0f; }

        float boundingRadius() {
            if (!hasBounds) return 0.5f;
            float dx = (maxX - minX) * 0.5f;
            float dy = (maxY - minY) * 0.5f;
            float dz = (maxZ - minZ) * 0.5f;
            return Math.max(0.5f, (float) Math.sqrt(dx * dx + dy * dy + dz * dz));
        }

        int maxIndexCount() {
            return Math.max(indexCounts[0], Math.max(indexCounts[1], indexCounts[2]));
        }

        void enqueueGpuClose() {
            for (int i = 0; i < LAYER_COUNT; i++) {
                GpuBuffer b = vbos[i];
                if (b != null) {
                    vbos[i] = null;
                    PENDING_CLOSE.add(b);
                }
                indexCounts[i] = 0;
            }
            bakedModelSet = null;
            bakedFluidSet = null;
            bakedLevel = null;
        }
    }

    static long sceneKey(int slot, int sceneId) {
        return (((long) slot) << 32) | (sceneId & 0xFFFF_FFFFL);
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (out == null || outCap < 1) return -1;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static int replyU32(byte[] out, int outCap, int val) {
        if (out == null || outCap < 4) return -1;
        HostCallCodec.putLe32(out, 0, val);
        return 4;
    }

    static int handleSyncCall(Minecraft mc, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (mc == null || !mc.isSameThread()) {
            return op == ClientVfxCodec.SYNC_OP_WORLD_BLOCK_DRAW
                ? replyU32(out, outCap, 0)
                : replyBool(out, outCap, false);
        }
        return handleSyncCallUncheckedThread(op, in, inLen, out, outCap);
    }

    /** Thread-check-free entry point shared with {@code Mc264BlockSceneTest} (no MC bootstrap needed). */
    static int handleSyncCallUncheckedThread(int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case ClientVfxCodec.SYNC_OP_WORLD_BLOCK_DRAW -> syncWorldBlockDraw(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_UPSERT -> syncBlockSceneUpsert(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW -> syncBlockSceneDraw(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_FREE -> syncBlockSceneFree(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE -> syncUiBlockScene(in, inLen, out, outCap);
            default -> -1;
        };
    }

    // in: slot:u32@0, count:u32@4, instances[count]*60@8
    private static int syncWorldBlockDraw(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 8 || out == null || outCap < 4) return -1;
        int slot = HostCallCodec.getLe32(in, 0);
        int count = HostCallCodec.getLe32(in, 4);
        if (slot < 0 || count < 0 || count > ClientVfxCodec.WORLD_BLOCK_MAX_PER_FRAME
            || inLen != 8 + count * ClientVfxCodec.WORLD_BLOCK_INSTANCE_BYTES) {
            return -1;
        }
        int added = 0;
        synchronized (LOCK) {
            for (int i = 0; i < count && WORLD_BLOCKS.size() < ClientVfxCodec.WORLD_BLOCK_MAX_PER_FRAME; i++) {
                int o = 8 + i * ClientVfxCodec.WORLD_BLOCK_INSTANCE_BYTES;
                if (in[o + 55] != 0 || (in[o + 58] | in[o + 59]) != 0) continue;
                double x = Double.longBitsToDouble(HostCallCodec.getLe64(in, o));
                double y = Double.longBitsToDouble(HostCallCodec.getLe64(in, o + 8));
                double z = Double.longBitsToDouble(HostCallCodec.getLe64(in, o + 16));
                int stateId = HostCallCodec.getLe32(in, o + 24);
                float sx = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 28));
                float sy = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 32));
                float sz = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 36));
                int tint = HostCallCodec.getLe32(in, o + 40);
                float cmin = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 44));
                float cmax = Float.intBitsToFloat(HostCallCodec.getLe32(in, o + 48));
                int cull = in[o + 52] & 0xFF;
                int bl = in[o + 53] & 0xFF;
                int sl = in[o + 54] & 0xFF;
                int flags = (in[o + 56] & 0xFF) | ((in[o + 57] & 0xFF) << 8);
                if (stateId <= 0 || (tint & 0xFF) == 0) continue;
                if (!ClientVfxCodec.isValidWorldBlockFlags(flags)
                    || (cull & ~ClientVfxCodec.WORLD_BLOCK_CULL_MASK_ALL) != 0
                    || bl > 15 || sl > 15
                    || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !ClientVfxCodec.isValidBlockSceneScale(sx, sy, sz)
                    || !Float.isFinite(cmin) || !Float.isFinite(cmax)
                    || cmin < 0.0f || cmax > 1.0f || cmin > cmax) {
                    continue;
                }
                if (sx == 0.0f || sy == 0.0f || sz == 0.0f || cmax - cmin <= EPS) continue;
                WORLD_BLOCKS.add(new WorldBlockCmd(slot, x, y, z, stateId, sx, sy, sz, tint, cmin, cmax, cull, bl, sl, flags));
                added++;
            }
        }
        return replyU32(out, outCap, added);
    }

    // in: slot:u32@0, scene_id:u32@4, flags:u32@8, total:u32@12, offset:u32@16, chunk:u32@20, blocks[chunk]*16@24
    private static int syncBlockSceneUpsert(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        int flags = HostCallCodec.getLe32(in, 8);
        int total = HostCallCodec.getLe32(in, 12);
        int offset = HostCallCodec.getLe32(in, 16);
        int chunk = HostCallCodec.getLe32(in, 20);
        if (slot < 0 || sceneId == 0 || (flags & ~ClientVfxCodec.SCENE_UPSERT_FLAGS_MASK) != 0
            || total < 0 || total > ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS
            || offset < 0 || chunk < 0 || chunk > total - offset
            || inLen != ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES + chunk * ClientVfxCodec.SCENE_BLOCK_BYTES) {
            return replyBool(out, outCap, false);
        }
        long key = sceneKey(slot, sceneId);
        boolean append = (flags & ClientVfxCodec.SCENE_APPEND) != 0;
        int keepFlags = flags & ~ClientVfxCodec.SCENE_APPEND;
        synchronized (LOCK) {
            if (total == 0) {
                STAGING.remove(key);
                if (!canFitSceneLocked(slot, key, 0, append)) return replyBool(out, outCap, false);
                if (!append) {
                    commitSceneLocked(slot, sceneId, key, keepFlags, 0,
                        new short[0], new short[0], new short[0], new int[0], new int[0], false);
                }
                return replyBool(out, outCap, true);
            }
            StagingUpload st;
            if (offset == 0) {
                STAGING.remove(key);
                if (!canFitSceneLocked(slot, key, total, append)) return replyBool(out, outCap, false);
                st = new StagingUpload(flags, total);
                if (chunk < total) STAGING.put(key, st);
            } else {
                st = STAGING.get(key);
                if (st == null || st.flags != flags || st.total != total || st.received != offset) {
                    STAGING.remove(key);
                    return replyBool(out, outCap, false);
                }
            }
            for (int i = 0; i < chunk; i++) {
                int o = ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES + i * ClientVfxCodec.SCENE_BLOCK_BYTES;
                if ((in[o + 6] | in[o + 7]) != 0) {
                    STAGING.remove(key);
                    return replyBool(out, outCap, false);
                }
                int dst = offset + i;
                st.xs[dst] = (short) ((in[o] & 0xFF) | ((in[o + 1] & 0xFF) << 8));
                st.ys[dst] = (short) ((in[o + 2] & 0xFF) | ((in[o + 3] & 0xFF) << 8));
                st.zs[dst] = (short) ((in[o + 4] & 0xFF) | ((in[o + 5] & 0xFF) << 8));
                st.stateIds[dst] = HostCallCodec.getLe32(in, o + 8);
                st.tints[dst] = HostCallCodec.getLe32(in, o + 12);
            }
            st.received = offset + chunk;
            if (st.received == total) {
                STAGING.remove(key);
                if (!canFitSceneLocked(slot, key, total, append)) return replyBool(out, outCap, false);
                commitSceneLocked(slot, sceneId, key, keepFlags, total,
                    st.xs, st.ys, st.zs, st.stateIds, st.tints, append);
            }
            return replyBool(out, outCap, true);
        }
    }

    private static boolean canFitSceneLocked(int slot, long key, int addCount, boolean append) {
        RetainedScene existing = SCENES.get(key);
        if (existing != null) {
            int newCount = append ? existing.count + addCount : addCount;
            if (newCount < 0 || newCount > ClientVfxCodec.BLOCK_SCENE_MAX_BLOCKS) return false;
            return (long) (totalBlocks - existing.count) + newCount <= ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_BLOCKS;
        }
        int slotScenes = 0;
        for (RetainedScene s : SCENES.values()) {
            if (s.slot == slot) slotScenes++;
        }
        return slotScenes < ClientVfxCodec.BLOCK_SCENE_MAX_PER_SLOT
            && (long) totalBlocks + addCount <= ClientVfxCodec.BLOCK_SCENE_MAX_TOTAL_BLOCKS;
    }

    private static void commitSceneLocked(
        int slot, int sceneId, long key, int keepFlags, int count,
        short[] xs, short[] ys, short[] zs, int[] stateIds, int[] tints, boolean append
    ) {
        RetainedScene sc = SCENES.get(key);
        if (sc == null) {
            sc = new RetainedScene(slot, sceneId);
            SCENES.put(key, sc);
            sc.setData(keepFlags, count, xs, ys, zs, stateIds, tints);
            totalBlocks += count;
            return;
        }
        int oldCount = sc.count;
        if (append && oldCount > 0) {
            int nc = oldCount + count;
            short[] nxs = Arrays.copyOf(sc.xs, nc);
            short[] nys = Arrays.copyOf(sc.ys, nc);
            short[] nzs = Arrays.copyOf(sc.zs, nc);
            int[] nst = Arrays.copyOf(sc.stateIds, nc);
            int[] nti = Arrays.copyOf(sc.tints, nc);
            System.arraycopy(xs, 0, nxs, oldCount, count);
            System.arraycopy(ys, 0, nys, oldCount, count);
            System.arraycopy(zs, 0, nzs, oldCount, count);
            System.arraycopy(stateIds, 0, nst, oldCount, count);
            System.arraycopy(tints, 0, nti, oldCount, count);
            sc.setData(keepFlags, nc, nxs, nys, nzs, nst, nti);
            totalBlocks += count;
        } else {
            sc.setData(keepFlags, count, xs, ys, zs, stateIds, tints);
            totalBlocks = totalBlocks - oldCount + count;
        }
    }

    // in: slot:u32@0, scene_id:u32@4, flags:u32@8, origin:3*f64@12, scale:3*f32@36, yaw:f32@48, tint:u32@52 (56 B)
    private static int syncBlockSceneDraw(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.BLOCK_SCENE_DRAW_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        int flags = HostCallCodec.getLe32(in, 8);
        double ox = Double.longBitsToDouble(HostCallCodec.getLe64(in, 12));
        double oy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 20));
        double oz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 28));
        float sx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 36));
        float sy = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        float sz = Float.intBitsToFloat(HostCallCodec.getLe32(in, 44));
        float yaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 48));
        int tint = HostCallCodec.getLe32(in, 52);
        if (slot < 0 || sceneId == 0 || (flags & ~ClientVfxCodec.SCENE_DRAW_FLAGS_MASK) != 0
            || !Double.isFinite(ox) || !Double.isFinite(oy) || !Double.isFinite(oz)
            || !ClientVfxCodec.isValidBlockSceneScale(sx, sy, sz)
            || !Float.isFinite(yaw)) {
            return replyBool(out, outCap, false);
        }
        synchronized (LOCK) {
            if (!SCENES.containsKey(sceneKey(slot, sceneId))) return replyBool(out, outCap, false);
            if ((tint & 0xFF) == 0 || sx == 0.0f || sy == 0.0f || sz == 0.0f) return replyBool(out, outCap, true);
            if (SCENE_DRAWS.size() >= ClientVfxCodec.BLOCK_SCENE_MAX_DRAWS_PER_FRAME) {
                return replyBool(out, outCap, false);
            }
            SCENE_DRAWS.add(new SceneDrawCmd(slot, sceneId, flags, ox, oy, oz, sx, sy, sz, yaw, tint));
            return replyBool(out, outCap, true);
        }
    }

    // in: slot:u32@0, scene_id:u32@4 (8 B)
    private static int syncBlockSceneFree(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.BLOCK_SCENE_FREE_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        if (slot < 0) return replyBool(out, outCap, false);
        if (sceneId == 0) {
            return replyBool(out, outCap, clearSlot(slot) > 0);
        }
        long key = sceneKey(slot, sceneId);
        synchronized (LOCK) {
            STAGING.remove(key);
            RetainedScene removed = SCENES.remove(key);
            if (removed == null) return replyBool(out, outCap, false);
            totalBlocks = Math.max(0, totalBlocks - removed.count);
            removed.enqueueGpuClose();
            return replyBool(out, outCap, true);
        }
    }

    // in: slot@0, scene_id@4, flags@8, rect(4*f32)@12, yaw@28, pitch@32, panX@36, panY@40, zoom@44, clip(4*f32)@48 (64 B)
    private static int syncUiBlockScene(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.UI_BLOCK_SCENE_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int sceneId = HostCallCodec.getLe32(in, 4);
        int flags = HostCallCodec.getLe32(in, 8);
        float rx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 12));
        float ry = Float.intBitsToFloat(HostCallCodec.getLe32(in, 16));
        float rw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 20));
        float rh = Float.intBitsToFloat(HostCallCodec.getLe32(in, 24));
        float yaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 28));
        float pitch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 32));
        float panX = Float.intBitsToFloat(HostCallCodec.getLe32(in, 36));
        float panY = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        float zoom = Float.intBitsToFloat(HostCallCodec.getLe32(in, 44));
        float cx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 48));
        float cy = Float.intBitsToFloat(HostCallCodec.getLe32(in, 52));
        float cw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 56));
        float ch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 60));
        if (slot < 0 || sceneId == 0 || (flags & ~ClientVfxCodec.UI_SCENE_FLAGS_MASK) != 0
            || !Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rw) || !Float.isFinite(rh)
            || rw <= 0.0f || rh <= 0.0f
            || rw > ClientVfxCodec.UI_BLOCK_SCENE_MAX_DIM || rh > ClientVfxCodec.UI_BLOCK_SCENE_MAX_DIM
            || !Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(panX) || !Float.isFinite(panY)
            || !Float.isFinite(zoom)
            || zoom < ClientVfxCodec.UI_BLOCK_SCENE_MIN_ZOOM || zoom > ClientVfxCodec.UI_BLOCK_SCENE_MAX_ZOOM
            || !Float.isFinite(cx) || !Float.isFinite(cy) || !Float.isFinite(cw) || !Float.isFinite(ch)) {
            return replyBool(out, outCap, false);
        }
        synchronized (LOCK) {
            if (!SCENES.containsKey(sceneKey(slot, sceneId))) return replyBool(out, outCap, false);
            if (UI_SCENES.size() >= ClientVfxCodec.UI_BLOCK_SCENE_MAX_PER_FRAME) {
                return replyBool(out, outCap, false);
            }
            UI_SCENES.add(new UiSceneCmd(slot, sceneId, flags, rx, ry, rw, rh, yaw, pitch, panX, panY, zoom, cx, cy, cw, ch));
            return replyBool(out, outCap, true);
        }
    }

    /** Thread-safely removes all retained scenes, staged uploads, and queued draws owned by {@code slot}. */
    static int clearSlot(int slot) {
        int removed = 0;
        synchronized (LOCK) {
            Iterator<Map.Entry<Long, RetainedScene>> it = SCENES.entrySet().iterator();
            while (it.hasNext()) {
                RetainedScene sc = it.next().getValue();
                if (sc.slot == slot) {
                    totalBlocks = Math.max(0, totalBlocks - sc.count);
                    sc.enqueueGpuClose();
                    it.remove();
                    removed++;
                }
            }
            STAGING.keySet().removeIf(k -> (int) (k >>> 32) == slot);
            WORLD_BLOCKS.removeIf(c -> c.slot() == slot);
            SCENE_DRAWS.removeIf(c -> c.slot() == slot);
            UI_SCENES.removeIf(c -> c.slot() == slot);
        }
        return removed;
    }

    static boolean hasPendingWorldDraws() {
        synchronized (LOCK) {
            return !WORLD_BLOCKS.isEmpty() || !SCENE_DRAWS.isEmpty();
        }
    }

    static boolean hasPendingUiScenes() {
        synchronized (LOCK) {
            return !UI_SCENES.isEmpty();
        }
    }

    static int retainedSceneCount() {
        synchronized (LOCK) {
            return SCENES.size();
        }
    }

    static int retainedTotalBlocks() {
        synchronized (LOCK) {
            return totalBlocks;
        }
    }

    static void drainPendingClose() {
        GpuBuffer b;
        while ((b = PENDING_CLOSE.poll()) != null) {
            if (!b.isClosed()) {
                b.close();
            }
        }
    }

    static void endFrame() {
        synchronized (LOCK) {
            WORLD_BLOCKS.clear();
            SCENE_DRAWS.clear();
            UI_SCENES.clear();
        }
        drainPendingClose();
    }

    static void reset() {
        synchronized (LOCK) {
            for (RetainedScene sc : SCENES.values()) {
                sc.enqueueGpuClose();
            }
            SCENES.clear();
            STAGING.clear();
            totalBlocks = 0;
            WORLD_BLOCKS.clear();
            SCENE_DRAWS.clear();
            UI_SCENES.clear();
            warnedWorldFail = false;
            warnedUiFail = false;
            warnedGrayscaleFail = false;
        }
        drainPendingClose();
    }

    static void close() {
        reset();
    }

    // ---- Pure color / math / UV-preserving vertical clip helpers (unit-tested without MC bootstrap) ----

    /** Multiplies ARGB {@code baseArgb}, 8-bit {@code brightness} ({@code 0..255}), and {@code 0xRRGGBBAA} {@code tintRgba}; returns {@code 0xAARRGGBB}. */
    static int multiplyColor(int baseArgb, int brightness, int tintRgba) {
        int br = Math.clamp(brightness, 0, 255);
        int ba = (baseArgb >>> 24) & 0xFF;
        int br0 = (baseArgb >>> 16) & 0xFF;
        int bg0 = (baseArgb >>> 8) & 0xFF;
        int bb0 = baseArgb & 0xFF;
        int tr = (tintRgba >>> 24) & 0xFF;
        int tg = (tintRgba >>> 16) & 0xFF;
        int tb = (tintRgba >>> 8) & 0xFF;
        int ta = tintRgba & 0xFF;
        int r = (br0 * br * tr + 32512) / 65025;
        int g = (bg0 * br * tg + 32512) / 65025;
        int b = (bb0 * br * tb + 32512) / 65025;
        int a = (ba * ta + 127) / 255;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /** Computes perspective camera distance so a sphere of {@code radius} fits inside {@code width x height} at {@code zoom = 1.0}. */
    static float computeFitDistance(float radius, int width, int height, float zoom) {
        float aspect = Math.max(0.1f, (float) width / Math.max(1, height));
        double halfV = Math.toRadians(PIP_FOV_DEG * 0.5);
        double sinV = Math.sin(halfV);
        double sinH = Math.sin(Math.atan(Math.tan(halfV) * aspect));
        double minSin = Math.max(0.05, Math.min(sinV, sinH));
        float base = (float) (Math.max(0.5f, radius) / minSin) * 1.15f;
        return Math.max(0.25f, base / Math.max(ClientVfxCodec.UI_BLOCK_SCENE_MIN_ZOOM, zoom));
    }

    /**
     * Clips a 4-vertex quad (packed as 9 floats/vertex: {@code x, y, z, u, v, r, g, b, a} in {@code in}, length >= 36)
     * against local vertical range {@code [clipMin, clipMax]}.
     *
     * @param mode {@code 0} = plain clamp (no UV change), {@code 1} = {@code GROWUP} ({@code CLIP_UV_ADJUST}),
     *     {@code 2} = {@code RISEUP} ({@code CLIP_UV_BOTTOM_UP})
     * @param isUpFace {@code true} when the quad faces {@code +Y} (capped at {@code clipMax} in {@code GROWUP})
     * @param out destination buffer of at least {@code 72} floats (up to 2 output quads = 8 vertices * 9 floats)
     * @return number of output quads ({@code 0}, {@code 1}, or {@code 2})
     */
    static int clipQuadY(float[] in, float clipMin, float clipMax, int mode, boolean isUpFace, float[] out) {
        if (clipMax - clipMin <= EPS) return 0;
        if (clipMin <= EPS && clipMax >= 1.0f - EPS) {
            System.arraycopy(in, 0, out, 0, 36);
            return 1;
        }
        float qMin = in[1], qMax = in[1];
        for (int i = 1; i < 4; i++) {
            float y = in[i * 9 + 1];
            if (y < qMin) qMin = y;
            if (y > qMax) qMax = y;
        }
        if (mode == 0) {
            if (qMax < clipMin - EPS || qMin > clipMax + EPS) return 0;
            System.arraycopy(in, 0, out, 0, 36);
            for (int i = 0; i < 4; i++) {
                out[i * 9 + 1] = Math.clamp(out[i * 9 + 1], clipMin, clipMax);
            }
            return 1;
        }
        float srcMin;
        float srcMax;
        float yShift;
        if (mode == 2) {
            float span = clipMax - clipMin;
            srcMin = 1.0f - span;
            srcMax = 1.0f;
            yShift = clipMax - 1.0f;
        } else {
            srcMin = clipMin;
            srcMax = clipMax;
            yShift = 0.0f;
            if (isUpFace && (qMax - qMin) <= EPS && qMin > srcMax + EPS) {
                System.arraycopy(in, 0, out, 0, 36);
                for (int i = 0; i < 4; i++) {
                    out[i * 9 + 1] = srcMax;
                }
                return 1;
            }
        }
        if (qMax < srcMin - EPS || qMin > srcMax + EPS) return 0;
        if (qMin >= srcMin - EPS && qMax <= srcMax + EPS) {
            System.arraycopy(in, 0, out, 0, 36);
            for (int i = 0; i < 4; i++) {
                out[i * 9 + 1] = Math.clamp(out[i * 9 + 1], srcMin, srcMax) + yShift;
            }
            return 1;
        }
        float[] tmpA = new float[6 * 9];
        float[] tmpB = new float[6 * 9];
        int nA = clipHalfPlaneY(in, 4, srcMin, true, tmpA);
        if (nA < 3) return 0;
        int nB = clipHalfPlaneY(tmpA, nA, srcMax, false, tmpB);
        if (nB < 3) return 0;
        for (int i = 0; i < nB; i++) {
            tmpB[i * 9 + 1] += yShift;
        }
        if (nB == 3) {
            System.arraycopy(tmpB, 0, out, 0, 27);
            System.arraycopy(tmpB, 18, out, 27, 9);
            return 1;
        }
        if (nB == 4) {
            System.arraycopy(tmpB, 0, out, 0, 36);
            return 1;
        }
        System.arraycopy(tmpB, 0, out, 0, 36);
        System.arraycopy(tmpB, 0, out, 36, 9);
        System.arraycopy(tmpB, 27, out, 45, 9);
        System.arraycopy(tmpB, 36, out, 54, 9);
        System.arraycopy(tmpB, (nB >= 6 ? 45 : 36), out, 63, 9);
        return 2;
    }

    private static int clipHalfPlaneY(float[] poly, int n, float planeY, boolean keepAbove, float[] out) {
        int outN = 0;
        for (int i = 0; i < n; i++) {
            int pIdx = ((i + n - 1) % n) * 9;
            int cIdx = i * 9;
            float py = poly[pIdx + 1];
            float cy = poly[cIdx + 1];
            boolean pIn = keepAbove ? py >= planeY - EPS : py <= planeY + EPS;
            boolean cIn = keepAbove ? cy >= planeY - EPS : cy <= planeY + EPS;
            if (pIn != cIn && outN < 6) {
                float dy = cy - py;
                float t = Math.abs(dy) > 1.0e-7f ? Math.clamp((planeY - py) / dy, 0.0f, 1.0f) : 0.0f;
                int o = outN * 9;
                for (int k = 0; k < 9; k++) {
                    out[o + k] = poly[pIdx + k] + (poly[cIdx + k] - poly[pIdx + k]) * t;
                }
                out[o + 1] = planeY;
                outN++;
            }
            if (cIn && outN < 6) {
                System.arraycopy(poly, cIdx, out, outN * 9, 9);
                outN++;
            }
        }
        return outN;
    }

    // ---- Lightweight BlockAndTintGetter ----

    private static int defaultBiomeTint(ColorResolver resolver) {
        if (resolver == BiomeColors.WATER_COLOR_RESOLVER) return DEFAULT_WATER_TINT;
        if (resolver == BiomeColors.FOLIAGE_COLOR_RESOLVER) return DEFAULT_FOLIAGE_TINT;
        return DEFAULT_GRASS_TINT;
    }

    private static final class SceneBlockGetter implements BlockAndTintGetter {
        private final Long2ObjectOpenHashMap<BlockState> map;
        private final ClientLevel level;
        private final boolean biomeTint;
        private final int anchorX;
        private final int anchorY;
        private final int anchorZ;
        private final int minY;
        private final int height;
        private final BlockPos.MutableBlockPos samplePos = new BlockPos.MutableBlockPos();

        SceneBlockGetter(
            Long2ObjectOpenHashMap<BlockState> map,
            ClientLevel level, boolean biomeTint,
            int anchorX, int anchorY, int anchorZ,
            int minY, int height
        ) {
            this.map = map;
            this.level = level;
            this.biomeTint = biomeTint;
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            this.anchorZ = anchorZ;
            this.minY = minY;
            this.height = Math.max(16, height);
        }

        @Override public CardinalLighting cardinalLighting() { return CardinalLighting.DEFAULT; }

        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            if (biomeTint && level != null) {
                int wx = anchorX + pos.getX();
                int wy = anchorY + pos.getY();
                int wz = anchorZ + pos.getZ();
                if (level.hasChunk(wx >> 4, wz >> 4)) {
                    samplePos.set(wx, wy, wz);
                    return level.getBlockTint(samplePos, resolver);
                }
            }
            return defaultBiomeTint(resolver);
        }

        @Override public LevelLightEngine getLightEngine() { return LevelLightEngine.EMPTY; }
        @Override public int getBrightness(LightLayer layer, BlockPos pos) { return 15; }
        @Override public int getRawBrightness(BlockPos pos, int subtract) { return Math.max(0, 15 - subtract); }
        @Override public boolean canSeeSky(BlockPos pos) { return true; }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }

        static long packLocal(int x, int y, int z) {
            return ((x & 0x1FFFFFL) << 42) | ((y & 0x1FFFFFL) << 21) | (z & 0x1FFFFFL);
        }

        @Override public BlockState getBlockState(BlockPos pos) {
            BlockState st = map.get(packLocal(pos.getX(), pos.getY(), pos.getZ()));
            return st != null ? st : Blocks.AIR.defaultBlockState();
        }

        @Override public FluidState getFluidState(BlockPos pos) {
            BlockState st = map.get(packLocal(pos.getX(), pos.getY(), pos.getZ()));
            return st != null ? st.getFluidState() : Fluids.EMPTY.defaultFluidState();
        }

        @Override public int getHeight() { return height; }
        @Override public int getMinY() { return minY; }
    }

    private static final class SingleBlockGetter implements BlockAndTintGetter {
        ClientLevel level;
        boolean biomeTint;
        BlockState state = Blocks.AIR.defaultBlockState();
        int wx;
        int wy;
        int wz;
        private final BlockPos.MutableBlockPos samplePos = new BlockPos.MutableBlockPos();

        @Override public CardinalLighting cardinalLighting() { return CardinalLighting.DEFAULT; }

        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
            if (biomeTint && level != null && level.hasChunk(wx >> 4, wz >> 4)) {
                samplePos.set(wx, wy, wz);
                return level.getBlockTint(samplePos, resolver);
            }
            return defaultBiomeTint(resolver);
        }

        @Override public LevelLightEngine getLightEngine() { return LevelLightEngine.EMPTY; }
        @Override public int getBrightness(LightLayer layer, BlockPos pos) { return 15; }
        @Override public int getRawBrightness(BlockPos pos, int subtract) { return Math.max(0, 15 - subtract); }
        @Override public boolean canSeeSky(BlockPos pos) { return true; }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) {
            return (pos.getX() == 0 && pos.getY() == 0 && pos.getZ() == 0) ? state : Blocks.AIR.defaultBlockState();
        }
        @Override public FluidState getFluidState(BlockPos pos) {
            return (pos.getX() == 0 && pos.getY() == 0 && pos.getZ() == 0)
                ? state.getFluidState() : Fluids.EMPTY.defaultFluidState();
        }
        @Override public int getHeight() { return 384; }
        @Override public int getMinY() { return -64; }
    }

    // ---- Pipeline selection ----

    private static int pipelineIndex(int layer, int depthMode, boolean grayscale) {
        return (layer * DEPTH_MODE_COUNT + depthMode) * 2 + (grayscale ? 1 : 0);
    }

    private static int depthModeFor(boolean depthBias, boolean noDepth, boolean noDepthWrite) {
        if (noDepth) return DEPTH_NONE;
        if (depthBias) return noDepthWrite ? DEPTH_BIAS_NO_WRITE : DEPTH_BIAS;
        return noDepthWrite ? DEPTH_NO_WRITE : DEPTH_DEFAULT;
    }

    private static int layerIndex(ChunkSectionLayer layer) {
        if (layer == ChunkSectionLayer.CUTOUT) return LAYER_CUTOUT;
        if (layer == ChunkSectionLayer.TRANSLUCENT) return LAYER_TRANSLUCENT;
        return LAYER_SOLID;
    }

    private static BlockRenderPipelineVariant variantFor(int layer) {
        return switch (layer) {
            case LAYER_CUTOUT -> BlockRenderPipelineVariant.CUTOUT;
            case LAYER_TRANSLUCENT -> BlockRenderPipelineVariant.TRANSLUCENT;
            default -> BlockRenderPipelineVariant.SOLID;
        };
    }

    private static RenderPipeline getPipeline(int layer, int depthMode, boolean grayscale) {
        int idx = pipelineIndex(layer, depthMode, grayscale);
        RenderPipeline cached = PIPELINES[idx];
        if (cached != null) return cached;
        BlockRenderPipelineVariant variant = variantFor(layer);
        if (depthMode == DEPTH_DEFAULT && !grayscale) {
            cached = RenderPipelines.block(new RenderPipelines.BlockParameters(variant, null));
            PIPELINES[idx] = cached;
            return cached;
        }
        DepthStencilState dss = switch (depthMode) {
            case DEPTH_NO_WRITE -> new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false);
            case DEPTH_BIAS -> new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true, REVERSE_Z_BIAS_SCALE, REVERSE_Z_BIAS_CONST);
            case DEPTH_BIAS_NO_WRITE -> new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false, REVERSE_Z_BIAS_SCALE, REVERSE_Z_BIAS_CONST);
            case DEPTH_NONE -> new DepthStencilState(CompareOp.ALWAYS_PASS, false);
            default -> DepthStencilState.DEFAULT;
        };
        RenderPipeline.Builder b = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath("marrow", "pipeline/block_scene_" + layer + "_" + depthMode + (grayscale ? "_gray" : "")))
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.FOG)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER2)
            .withVertexBinding(0, DefaultVertexFormat.BLOCK)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withVertexShader("core/block")
            .withColorTargetState(variant.nonOitColorTargetState())
            .withDepthStencilState(dss);
        if (grayscale) {
            b.withFragmentShader(Identifier.fromNamespaceAndPath("marrow", "core/block_grayscale"));
        } else {
            b.withFragmentShader("core/block");
        }
        if (variant.hasAlphaCutout()) {
            b.withShaderDefine("ALPHA_CUTOUT", variant.alphaCutoutThreshold());
        }
        cached = b.build();
        PIPELINES[idx] = cached;
        return cached;
    }

    private static CompiledRenderPipeline compilePipeline(
        RenderPass pass, int layer, int depthMode, boolean grayscale, HostCoreRuntime runtime
    ) {
        RenderPipeline rp = getPipeline(layer, depthMode, grayscale);
        try {
            return RenderSystem.getCompiledPipeline(rp, pass.activeSubpass());
        } catch (RuntimeException ex) {
            if (grayscale) {
                if (!warnedGrayscaleFail && runtime != null) {
                    warnedGrayscaleFail = true;
                    runtime.diagnostics().warn(
                        "BLOCK_SCENE_GRAYSCALE_FAIL",
                        "Failed compiling marrow:core/block_grayscale: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                }
                return null;
            }
            throw ex;
        }
    }

    // ---- Scene baking ----

    private static void ensureBaked(
        Mc264WorldItemText wit, Minecraft mc, GpuDevice device,
        RetainedScene scene, int anchorX, int anchorY, int anchorZ
    ) {
        ModelManager mm = mc.getModelManager();
        if (mm == null) return;
        BlockStateModelSet modelSet = mm.getBlockStateModelSet();
        FluidStateModelSet fluidSet = mm.getFluidStateModelSet();
        if (modelSet == null) return;
        boolean biomeTint = (scene.flags & ClientVfxCodec.SCENE_BIOME_TINT) != 0;
        ClientLevel level = mc.level;
        if (!scene.dirty
            && scene.bakedModelSet == modelSet
            && scene.bakedFluidSet == fluidSet
            && (!biomeTint || scene.bakedLevel == level)) {
            return;
        }
        scene.enqueueGpuClose();
        drainPendingClose();
        scene.dirty = false;
        scene.bakedModelSet = modelSet;
        scene.bakedFluidSet = fluidSet;
        scene.bakedLevel = level;
        if (scene.count == 0 || !scene.hasBounds) return;

        int n = scene.count;
        Long2ObjectOpenHashMap<BlockState> stateMap = new Long2ObjectOpenHashMap<>(Math.max(16, n));
        BlockState[] resolved = new BlockState[n];
        for (int i = 0; i < n; i++) {
            int sid = scene.stateIds[i];
            if (sid <= 0 || (scene.tints[i] & 0xFF) == 0) continue;
            BlockState st = wit.resolveBlockState(0L, sid);
            if (st == null) continue;
            resolved[i] = st;
            stateMap.put(SceneBlockGetter.packLocal(scene.xs[i], scene.ys[i], scene.zs[i]), st);
        }
        if (stateMap.isEmpty()) return;

        boolean cull = (scene.flags & ClientVfxCodec.SCENE_CULL_NEIGHBORS) != 0;
        boolean ao = (scene.flags & ClientVfxCodec.SCENE_AMBIENT_OCCLUSION) != 0;
        boolean includeFluid = (scene.flags & ClientVfxCodec.SCENE_NO_FLUID) == 0 && fluidSet != null;

        SceneBlockGetter getter = new SceneBlockGetter(
            stateMap, level, biomeTint, anchorX, anchorY, anchorZ,
            scene.minY - 1, (scene.maxY - scene.minY) + 2);
        ModelBlockRenderer mbr = new ModelBlockRenderer(ao, cull, mc.getBlockColors());
        FluidRenderer fr = includeFluid ? new FluidRenderer(fluidSet) : null;

        ByteBufferBuilder[] allocs = new ByteBufferBuilder[LAYER_COUNT];
        BufferBuilder[] builders = new BufferBuilder[LAYER_COUNT];
        final int[] curTint = { 0xFFFF_FFFF };
        final int[] curPos = { 0, 0, 0 };

        try {
            BlockQuadOutput blockOut = (ox, oy, oz, quad, qi) -> {
                int tint = curTint[0];
                int li = (tint & 0xFF) < 255 ? LAYER_TRANSLUCENT : layerIndex(quad.materialInfo().layer());
                BufferBuilder bb = getOrCreateBuilder(allocs, builders, li, 65_536);
                emitBakedQuad(bb, ox, oy, oz, quad, qi, tint, FULLBRIGHT_LIGHT);
            };
            FluidRenderer.Output fluidOut = (layer, fx, fy, fz, quad, color, brightness, light) -> {
                int tint = curTint[0];
                int li = (tint & 0xFF) < 255 ? LAYER_TRANSLUCENT : layerIndex(layer);
                BufferBuilder bb = getOrCreateBuilder(allocs, builders, li, 16_384);
                float ox = curPos[0] + (fx - (curPos[0] & 15));
                float oy = curPos[1] + (fy - (curPos[1] & 15));
                float oz = curPos[2] + (fz - (curPos[2] & 15));
                int argb = multiplyColor(color, brightness & 0xFF, tint);
                emitUniformQuad(bb, ox, oy, oz, quad, argb, FULLBRIGHT_LIGHT);
            };

            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < n; i++) {
                BlockState st = resolved[i];
                if (st == null) continue;
                int bx = scene.xs[i];
                int by = scene.ys[i];
                int bz = scene.zs[i];
                mpos.set(bx, by, bz);
                curTint[0] = scene.tints[i];
                curPos[0] = bx;
                curPos[1] = by;
                curPos[2] = bz;
                if (fr != null) {
                    FluidState fs = st.getFluidState();
                    if (!fs.isEmpty()) {
                        fr.tesselate(getter, mpos, fluidOut, st, fs);
                    }
                }
                if (st.getRenderShape() == RenderShape.MODEL) {
                    BlockStateModel model = modelSet.get(st);
                    if (model != null) {
                        BlockStateModel radiusModel = Mc264ConnectedRadiusModel.resolveModel(getter, mpos, st, model);
                        mbr.tesselateBlock(Mc264ConnectedModels.wrapOutput(blockOut, getter, mpos, st), bx, by, bz, getter, mpos, st, radiusModel, st.getSeed(mpos));
                    }
                }
            }

            for (int li = 0; li < LAYER_COUNT; li++) {
                BufferBuilder bb = builders[li];
                if (bb == null) continue;
                try (MeshData md = bb.build()) {
                    if (md == null) continue;
                    int ic = md.drawState().indexCount();
                    ByteBuffer vb = md.vertexBuffer();
                    if (ic > 0 && vb.remaining() > 0) {
                        final int layerNum = li;
                        scene.vbos[li] = device.createBuffer(
                            () -> "marrow_block_scene_" + scene.slot + "_" + scene.sceneId + "_l" + layerNum,
                            GpuBuffer.USAGE_VERTEX, vb);
                        scene.indexCounts[li] = ic;
                    }
                }
            }
        } finally {
            for (int li = 0; li < LAYER_COUNT; li++) {
                if (allocs[li] != null) allocs[li].close();
            }
        }
    }

    private static BufferBuilder getOrCreateBuilder(
        ByteBufferBuilder[] allocs, BufferBuilder[] builders, int idx, int initBytes
    ) {
        BufferBuilder bb = builders[idx];
        if (bb == null) {
            ByteBufferBuilder a = new ByteBufferBuilder(initBytes);
            allocs[idx] = a;
            bb = new BufferBuilder(a, PrimitiveTopology.QUADS, DefaultVertexFormat.BLOCK);
            builders[idx] = bb;
        }
        return bb;
    }

    private static void emitBakedQuad(
        BufferBuilder bb, float ox, float oy, float oz,
        BakedQuad quad, QuadInstance qi, int tintRgba, int light
    ) {
        int baseColor = qi.getColor();
        for (int v = 0; v < 4; v++) {
            Vector3fc p = quad.position(v);
            long uv = quad.packedUV(v);
            int argb = multiplyColor(baseColor, qi.getBrightness(v), tintRgba);
            bb.addVertex(ox + p.x(), oy + p.y(), oz + p.z())
                .setColor((argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, (argb >>> 24) & 0xFF)
                .setUv(UVPair.unpackU(uv), UVPair.unpackV(uv))
                .setLight(light);
        }
    }

    private static void emitUniformQuad(
        BufferBuilder bb, float ox, float oy, float oz,
        BakedQuad quad, int argb, int light
    ) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        int a = (argb >>> 24) & 0xFF;
        for (int v = 0; v < 4; v++) {
            Vector3fc p = quad.position(v);
            long uv = quad.packedUV(v);
            bb.addVertex(ox + p.x(), oy + p.y(), oz + p.z())
                .setColor(r, g, b, a)
                .setUv(UVPair.unpackU(uv), UVPair.unpackV(uv))
                .setLight(light);
        }
    }

    private static void emitClippedQuad(
        BufferBuilder bb,
        float wx, float wy, float wz,
        float sx, float sy, float sz,
        float ox, float oy, float oz,
        BakedQuad quad, int baseArgb, short b0, short b1, short b2, short b3,
        int tintRgba, int light,
        float clipMin, float clipMax, int clipMode,
        float[] inBuf, float[] outBuf
    ) {
        short[] brs = { b0, b1, b2, b3 };
        for (int v = 0; v < 4; v++) {
            Vector3fc p = quad.position(v);
            long uv = quad.packedUV(v);
            int argb = multiplyColor(baseArgb, brs[v], tintRgba);
            int o = v * 9;
            inBuf[o] = ox + p.x();
            inBuf[o + 1] = oy + p.y();
            inBuf[o + 2] = oz + p.z();
            inBuf[o + 3] = UVPair.unpackU(uv);
            inBuf[o + 4] = UVPair.unpackV(uv);
            inBuf[o + 5] = (argb >>> 16) & 0xFF;
            inBuf[o + 6] = (argb >>> 8) & 0xFF;
            inBuf[o + 7] = argb & 0xFF;
            inBuf[o + 8] = (argb >>> 24) & 0xFF;
        }
        boolean isUp = quad.direction() == Direction.UP;
        int nq = clipQuadY(inBuf, clipMin, clipMax, clipMode, isUp, outBuf);
        for (int q = 0; q < nq; q++) {
            for (int v = 0; v < 4; v++) {
                int o = (q * 4 + v) * 9;
                bb.addVertex(wx + outBuf[o] * sx, wy + outBuf[o + 1] * sy, wz + outBuf[o + 2] * sz)
                    .setColor(
                        Math.clamp(Math.round(outBuf[o + 5]), 0, 255),
                        Math.clamp(Math.round(outBuf[o + 6]), 0, 255),
                        Math.clamp(Math.round(outBuf[o + 7]), 0, 255),
                        Math.clamp(Math.round(outBuf[o + 8]), 0, 255))
                    .setUv(outBuf[o + 3], outBuf[o + 4])
                    .setLight(light);
            }
        }
    }

    // ---- World-space flush (called from Mc264WorldItemText.flushWorldPost) ----

    private record PreparedSceneDraw(
        RetainedScene scene,
        GpuBufferSlice transform,
        boolean forceTranslucent,
        int depthMode,
        boolean grayscale
    ) {}

    @SuppressWarnings("deprecation")
    private static GpuTextureView blockAtlasView(Minecraft mc) {
        TextureHandle atlas = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        return atlas != null ? atlas.textureView() : null;
    }

    private static GpuSampler blockAtlasSampler() {
        return RenderSystem.getSamplerCache().getSampler(
            AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
            FilterMode.LINEAR, FilterMode.NEAREST, true);
    }

    private static GpuSampler lightmapSampler() {
        return RenderSystem.getSamplerCache().getSampler(
            AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
            FilterMode.LINEAR, FilterMode.LINEAR, false);
    }

    static void flushWorldPost(
        Mc264WorldItemText wit, Minecraft mc, HostCoreRuntime runtime,
        GpuDevice device, GpuTextureView color, GpuTextureView depth,
        CameraRenderState camera, Matrix4f projection, ProjectionMatrixBuffer projBuf
    ) {
        drainPendingClose();
        ArrayList<WorldBlockCmd> wbList;
        ArrayList<SceneDrawCmd> sdList;
        synchronized (LOCK) {
            if (WORLD_BLOCKS.isEmpty() && SCENE_DRAWS.isEmpty()) return;
            wbList = WORLD_BLOCKS.isEmpty() ? null : new ArrayList<>(WORLD_BLOCKS);
            sdList = SCENE_DRAWS.isEmpty() ? null : new ArrayList<>(SCENE_DRAWS);
            WORLD_BLOCKS.clear();
            SCENE_DRAWS.clear();
        }
        GpuBuffer[] immVbos = null;
        int[] immIndexCounts = null;
        try {
            GpuTextureView atlasView = blockAtlasView(mc);
            GpuTextureView lightView = mc.gameRenderer.levelLightmap();
            if (atlasView == null || lightView == null) return;
            GpuSampler atlasSamp = blockAtlasSampler();
            GpuSampler lightSamp = lightmapSampler();

            Vec3 camPos = camera.pos;
            Matrix4f baseView = new Matrix4f(RenderSystem.getModelViewStack());
            if (camera.viewRotationMatrix != null) {
                baseView.mul(camera.viewRotationMatrix);
            }

            int maxIndexCount = 0;

            GpuBufferSlice immTransform = null;
            if (wbList != null) {
                ModelManager mm = mc.getModelManager();
                BlockStateModelSet modelSet = mm != null ? mm.getBlockStateModelSet() : null;
                FluidStateModelSet fluidSet = mm != null ? mm.getFluidStateModelSet() : null;
                if (modelSet != null) {
                    immVbos = new GpuBuffer[PIPELINE_COUNT];
                    immIndexCounts = new int[PIPELINE_COUNT];
                    maxIndexCount = Math.max(maxIndexCount,
                        buildImmediateBuffers(wit, mc, device, modelSet, fluidSet, camPos, wbList, immVbos, immIndexCounts));
                    if (maxIndexCount > 0) {
                        immTransform = RenderSystem.getDynamicUniforms().writeTransform(baseView);
                    }
                }
            }

            ArrayList<PreparedSceneDraw> prepScenes = null;
            if (sdList != null) {
                prepScenes = new ArrayList<>(sdList.size());
                for (int i = 0; i < sdList.size(); i++) {
                    SceneDrawCmd cmd = sdList.get(i);
                    RetainedScene sc;
                    synchronized (LOCK) {
                        sc = SCENES.get(sceneKey(cmd.slot(), cmd.sceneId()));
                    }
                    if (sc == null) continue;
                    ensureBaked(wit, mc, device, sc,
                        (int) Math.floor(cmd.ox()), (int) Math.floor(cmd.oy()), (int) Math.floor(cmd.oz()));
                    int mic = sc.maxIndexCount();
                    if (mic <= 0) continue;
                    if (mic > maxIndexCount) maxIndexCount = mic;

                    // Fresh Matrix4f/Vector4f per call: DynamicGpuDataStorageMapped caches lastData without copying.
                    Matrix4f mv = new Matrix4f(baseView);
                    mv.translate((float) (cmd.ox() - camPos.x), (float) (cmd.oy() - camPos.y), (float) (cmd.oz() - camPos.z));
                    if (cmd.yawDeg() != 0.0f) {
                        float rad = (float) Math.toRadians(cmd.yawDeg());
                        if ((cmd.flags() & ClientVfxCodec.SCENE_DRAW_ROTATE_CENTER) != 0) {
                            float cx = sc.centerX() * cmd.sx();
                            float cy = sc.centerY() * cmd.sy();
                            float cz = sc.centerZ() * cmd.sz();
                            mv.translate(cx, cy, cz).rotateY(rad).translate(-cx, -cy, -cz);
                        } else {
                            mv.rotateY(rad);
                        }
                    }
                    mv.scale(cmd.sx(), cmd.sy(), cmd.sz());

                    int t = cmd.tintRgba();
                    Vector4f colMod = new Vector4f(
                        ((t >>> 24) & 0xFF) / 255.0f,
                        ((t >>> 16) & 0xFF) / 255.0f,
                        ((t >>> 8) & 0xFF) / 255.0f,
                        (t & 0xFF) / 255.0f);
                    GpuBufferSlice slice = RenderSystem.getDynamicUniforms().writeTransform(mv, colMod);
                    boolean forceTrans = (t & 0xFF) < 255;
                    int dm = depthModeFor(
                        (cmd.flags() & ClientVfxCodec.SCENE_DRAW_DEPTH_BIAS) != 0,
                        (cmd.flags() & ClientVfxCodec.SCENE_DRAW_NO_DEPTH) != 0,
                        (cmd.flags() & ClientVfxCodec.SCENE_DRAW_NO_DEPTH_WRITE) != 0);
                    boolean gray = (cmd.flags() & ClientVfxCodec.SCENE_DRAW_GRAYSCALE) != 0;
                    prepScenes.add(new PreparedSceneDraw(sc, slice, forceTrans, dm, gray));
                }
            }

            if (maxIndexCount <= 0) return;

            RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            GpuBuffer indexBuf = seq.getBuffer(maxIndexCount);

            RenderSystem.backupProjectionMatrix();
            try {
                RenderSystem.setProjectionMatrix(projBuf.getBuffer(projection), ProjectionType.PERSPECTIVE);
                CommandEncoder encoder = device.createCommandEncoder();
                try (RenderPass pass = encoder.createRenderPass(
                    () -> "marrow_block_scenes",
                    RenderPassLayouts.COLOR_DEPTH,
                    color, Optional.empty(),
                    depth, OptionalDouble.empty())) {
                    for (int noDepthPass = 0; noDepthPass <= 1; noDepthPass++) {
                        boolean wantNoDepth = noDepthPass == 1;
                        for (int layer = 0; layer < LAYER_COUNT; layer++) {
                            if (prepScenes != null) {
                                for (int i = 0; i < prepScenes.size(); i++) {
                                    PreparedSceneDraw ps = prepScenes.get(i);
                                    if ((ps.depthMode() == DEPTH_NONE) != wantNoDepth) continue;
                                    for (int srcLayer = 0; srcLayer < LAYER_COUNT; srcLayer++) {
                                        int effLayer = ps.forceTranslucent() ? LAYER_TRANSLUCENT : srcLayer;
                                        if (effLayer != layer) continue;
                                        GpuBuffer vbo = ps.scene().vbos[srcLayer];
                                        int ic = ps.scene().indexCounts[srcLayer];
                                        if (vbo == null || ic <= 0) continue;
                                        drawVbo(pass, effLayer, ps.depthMode(), ps.grayscale(),
                                            ps.transform(), vbo, ic, indexBuf, seq, atlasView, atlasSamp, lightView, lightSamp, runtime);
                                    }
                                }
                            }
                            if (immVbos != null && immTransform != null) {
                                for (int dm = 0; dm < DEPTH_MODE_COUNT; dm++) {
                                    if ((dm == DEPTH_NONE) != wantNoDepth) continue;
                                    for (int g = 0; g <= 1; g++) {
                                        int pi = pipelineIndex(layer, dm, g == 1);
                                        GpuBuffer vbo = immVbos[pi];
                                        int ic = immIndexCounts[pi];
                                        if (vbo == null || ic <= 0) continue;
                                        drawVbo(pass, layer, dm, g == 1,
                                            immTransform, vbo, ic, indexBuf, seq, atlasView, atlasSamp, lightView, lightSamp, runtime);
                                    }
                                }
                            }
                        }
                    }
                }
            } finally {
                RenderSystem.restoreProjectionMatrix();
            }
        } catch (RuntimeException ex) {
            if (!warnedWorldFail && runtime != null) {
                warnedWorldFail = true;
                runtime.diagnostics().warn(
                    "BLOCK_SCENE_WORLD_FAIL",
                    "Failed rendering world blocks/scenes: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        } finally {
            if (immVbos != null) {
                for (GpuBuffer b : immVbos) {
                    if (b != null && !b.isClosed()) b.close();
                }
            }
        }
    }

    private static int buildImmediateBuffers(
        Mc264WorldItemText wit, Minecraft mc, GpuDevice device,
        BlockStateModelSet modelSet, FluidStateModelSet fluidSet,
        Vec3 camPos, ArrayList<WorldBlockCmd> wbList,
        GpuBuffer[] outVbos, int[] outIndexCounts
    ) {
        ClientLevel level = mc.level;
        SingleBlockGetter getter = new SingleBlockGetter();
        getter.level = level;
        ModelBlockRenderer mbr = new ModelBlockRenderer(false, false, mc.getBlockColors());
        FluidRenderer fr = fluidSet != null ? new FluidRenderer(fluidSet) : null;
        ByteBufferBuilder[] allocs = new ByteBufferBuilder[PIPELINE_COUNT];
        BufferBuilder[] builders = new BufferBuilder[PIPELINE_COUNT];
        float[] inBuf = new float[36];
        float[] outBuf = new float[72];
        BlockPos.MutableBlockPos lightPos = new BlockPos.MutableBlockPos();
        final WorldBlockCmd[] cur = new WorldBlockCmd[1];
        final int[] curLight = { FULLBRIGHT_LIGHT };
        final int[] curDm = { DEPTH_DEFAULT };
        final int[] curClipMode = { 0 };
        final float[] curRel = new float[3];

        try {
            BlockQuadOutput blockOut = (ox, oy, oz, quad, qi) -> {
                WorldBlockCmd c = cur[0];
                Direction dir = quad.direction();
                if (dir != null && (c.cullMask() & (1 << dir.get3DDataValue())) != 0) return;
                int li = (c.tintRgba() & 0xFF) < 255 ? LAYER_TRANSLUCENT : layerIndex(quad.materialInfo().layer());
                boolean gray = (c.flags() & ClientVfxCodec.WORLD_BLOCK_GRAYSCALE) != 0;
                int pi = pipelineIndex(li, curDm[0], gray);
                BufferBuilder bb = getOrCreateBuilder(allocs, builders, pi, 16_384);
                emitClippedQuad(bb, curRel[0], curRel[1], curRel[2], c.sx(), c.sy(), c.sz(),
                    ox, oy, oz, quad, qi.getColor(),
                    qi.getBrightness(0), qi.getBrightness(1), qi.getBrightness(2), qi.getBrightness(3),
                    c.tintRgba(), curLight[0], c.clipYMin(), c.clipYMax(), curClipMode[0], inBuf, outBuf);
            };
            FluidRenderer.Output fluidOut = (layer, fx, fy, fz, quad, color, brightness, light) -> {
                WorldBlockCmd c = cur[0];
                Direction dir = quad.direction();
                if (dir != null && (c.cullMask() & (1 << dir.get3DDataValue())) != 0) return;
                int li = (c.tintRgba() & 0xFF) < 255 ? LAYER_TRANSLUCENT : layerIndex(layer);
                boolean gray = (c.flags() & ClientVfxCodec.WORLD_BLOCK_GRAYSCALE) != 0;
                int pi = pipelineIndex(li, curDm[0], gray);
                BufferBuilder bb = getOrCreateBuilder(allocs, builders, pi, 8_192);
                short br = (short) (brightness & 0xFF);
                emitClippedQuad(bb, curRel[0], curRel[1], curRel[2], c.sx(), c.sy(), c.sz(),
                    fx, fy, fz, quad, color, br, br, br, br,
                    c.tintRgba(), curLight[0], c.clipYMin(), c.clipYMax(), curClipMode[0], inBuf, outBuf);
            };

            for (int i = 0; i < wbList.size(); i++) {
                WorldBlockCmd c = wbList.get(i);
                BlockState st = wit.resolveBlockState(0L, c.stateId());
                if (st == null) continue;
                int wx = (int) Math.floor(c.x());
                int wy = (int) Math.floor(c.y());
                int wz = (int) Math.floor(c.z());
                int fl = c.flags();
                int light;
                if ((fl & ClientVfxCodec.WORLD_BLOCK_FULLBRIGHT) != 0) {
                    light = FULLBRIGHT_LIGHT;
                } else if ((fl & ClientVfxCodec.WORLD_BLOCK_AUTO_LIGHT) != 0 && level != null && level.hasChunk(wx >> 4, wz >> 4)) {
                    lightPos.set(wx, wy, wz);
                    int bl = level.getBrightness(LightLayer.BLOCK, lightPos);
                    int sl = level.getBrightness(LightLayer.SKY, lightPos);
                    light = (sl << 20) | (bl << 4);
                } else {
                    light = (c.skyLight() << 20) | (c.blockLight() << 4);
                }
                getter.state = st;
                getter.biomeTint = (fl & ClientVfxCodec.WORLD_BLOCK_BIOME_TINT) != 0;
                getter.wx = wx;
                getter.wy = wy;
                getter.wz = wz;
                cur[0] = c;
                curLight[0] = light;
                curDm[0] = depthModeFor(
                    (fl & ClientVfxCodec.WORLD_BLOCK_DEPTH_BIAS) != 0,
                    (fl & ClientVfxCodec.WORLD_BLOCK_NO_DEPTH) != 0,
                    false);
                curClipMode[0] = (fl & ClientVfxCodec.WORLD_BLOCK_CLIP_UV_BOTTOM_UP) != 0 ? 2
                    : ((fl & ClientVfxCodec.WORLD_BLOCK_CLIP_UV_ADJUST) != 0 ? 1 : 0);
                curRel[0] = (float) (c.x() - camPos.x);
                curRel[1] = (float) (c.y() - camPos.y);
                curRel[2] = (float) (c.z() - camPos.z);

                if (fr != null && (fl & ClientVfxCodec.WORLD_BLOCK_INCLUDE_FLUID) != 0) {
                    FluidState fs = st.getFluidState();
                    if (!fs.isEmpty()) {
                        fr.tesselate(getter, BlockPos.ZERO, fluidOut, st, fs);
                    }
                }
                if (st.getRenderShape() == RenderShape.MODEL) {
                    BlockStateModel model = modelSet.get(st);
                    if (model != null) {
                        lightPos.set(wx, wy, wz);
                        mbr.tesselateBlock(blockOut, 0.0f, 0.0f, 0.0f, getter, BlockPos.ZERO, st, model, st.getSeed(lightPos));
                    }
                }
            }

            int maxIc = 0;
            for (int pi = 0; pi < PIPELINE_COUNT; pi++) {
                BufferBuilder bb = builders[pi];
                if (bb == null) continue;
                try (MeshData md = bb.build()) {
                    if (md == null) continue;
                    int ic = md.drawState().indexCount();
                    ByteBuffer vb = md.vertexBuffer();
                    if (ic > 0 && vb.remaining() > 0) {
                        final int pIdx = pi;
                        outVbos[pi] = device.createBuffer(() -> "marrow_world_blocks_" + pIdx, GpuBuffer.USAGE_VERTEX, vb);
                        outIndexCounts[pi] = ic;
                        if (ic > maxIc) maxIc = ic;
                    }
                }
            }
            return maxIc;
        } finally {
            for (int pi = 0; pi < PIPELINE_COUNT; pi++) {
                if (allocs[pi] != null) allocs[pi].close();
            }
        }
    }

    private static void drawVbo(
        RenderPass pass, int layer, int depthMode, boolean grayscale,
        GpuBufferSlice transform, GpuBuffer vbo, int indexCount,
        GpuBuffer indexBuf, RenderSystem.AutoStorageIndexBuffer seq,
        GpuTextureView atlasView, GpuSampler atlasSamp,
        GpuTextureView lightView, GpuSampler lightSamp,
        HostCoreRuntime runtime
    ) {
        CompiledRenderPipeline cp = compilePipeline(pass, layer, depthMode, grayscale, runtime);
        if (cp == null) return;
        pass.setPipeline(cp);
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform("DynamicTransforms", transform);
        pass.setUniform("Sampler0", atlasView, atlasSamp);
        pass.setUniform("Sampler2", lightView, lightSamp);
        pass.setVertexBuffer(0, vbo.slice());
        pass.setIndexBuffer(indexBuf, seq.type());
        pass.drawIndexed(indexCount, 1, 0, 0, 0);
    }

    // ---- In-GUI 3D PictureInPictureRenderer (called from Mc264WorldItemText.flushUiEntities) ----

    record BlockScenePipState(
        RetainedScene scene,
        Minecraft mc,
        HostCoreRuntime runtime,
        int x0, int y0, int x1, int y1,
        float yawDeg, float pitchDeg, float panX, float panY, float zoom,
        int flags,
        ScreenRectangle scissorArea,
        ScreenRectangle bounds
    ) implements PictureInPictureRenderState {
        @Override public float scale() { return 1.0f; }
    }

    static final class BlockScenePipRenderer extends PictureInPictureRenderer<BlockScenePipState> {
        private GpuTexture colorTex;
        private GpuTextureView colorView;
        private GpuTexture depthTex;
        private GpuTextureView depthView;
        private final Projection proj = new Projection();
        private final ProjectionMatrixBuffer projBuf = new ProjectionMatrixBuffer("marrow_ui_block_scene");

        @Override public Class<BlockScenePipState> getRenderStateClass() { return BlockScenePipState.class; }
        @Override protected String getTextureLabel() { return "marrow_ui_block_scene"; }

        @Override
        protected void renderToTexture(BlockScenePipState state, PoseStack poseStack, SubmitNodeCollector collector) {
            // Unused: prepare() draws the retained scene's cached GpuBuffers directly with perspective/ortho projection.
        }

        private void ensureTargets(GpuDevice device, int pw, int ph) {
            if (colorTex != null && (colorTex.getWidth(0) != pw || colorTex.getHeight(0) != ph)) {
                releaseTargets();
            }
            if (colorTex == null) {
                int colorUsage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;
                int depthUsage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_RENDER_ATTACHMENT;
                colorTex = device.createTexture(() -> "marrow_ui_block_scene_color", colorUsage, GpuFormat.RGBA8_UNORM, pw, ph, 1, 1);
                colorView = device.createTextureView(colorTex);
                depthTex = device.createTexture(() -> "marrow_ui_block_scene_depth", depthUsage, GpuFormat.D32_FLOAT, pw, ph, 1, 1);
                depthView = device.createTextureView(depthTex);
            }
        }

        private void releaseTargets() {
            if (colorView != null) { colorView.close(); colorView = null; }
            if (colorTex != null) { colorTex.close(); colorTex = null; }
            if (depthView != null) { depthView.close(); depthView = null; }
            if (depthTex != null) { depthTex.close(); depthTex = null; }
        }

        @Override
        public void prepare(BlockScenePipState state, GuiRenderState guiState, FeatureRenderDispatcher frd, int guiScale) {
            int pw = (state.x1() - state.x0()) * Math.max(1, guiScale);
            int ph = (state.y1() - state.y0()) * Math.max(1, guiScale);
            if (pw <= 0 || ph <= 0) return;
            RetainedScene sc = state.scene();
            int maxIc = sc.maxIndexCount();
            if (maxIc <= 0) return;
            Minecraft mc = state.mc();
            GpuDevice device = RenderSystem.tryGetDevice();
            if (device == null || mc == null || mc.gameRenderer == null) return;
            GpuTextureView atlasView = blockAtlasView(mc);
            GpuTextureView lightView = mc.gameRenderer.lightmap();
            if (lightView == null) lightView = mc.gameRenderer.levelLightmap();
            if (atlasView == null || lightView == null) return;

            ensureTargets(device, pw, ph);
            CommandEncoder encoder = device.createCommandEncoder();
            encoder.clearColorAndDepthTextures(colorTex, GuiRenderer.CLEAR_COLOR, depthTex, 0.0d);

            float radius = sc.boundingRadius();
            boolean ortho = (state.flags() & ClientVfxCodec.UI_SCENE_ORTHO) != 0;
            boolean gray = (state.flags() & ClientVfxCodec.UI_SCENE_GRAYSCALE) != 0;
            Matrix4f mv = new Matrix4f();
            if (ortho) {
                float span = Math.max(1.0f, radius * 2.3f / state.zoom());
                float aspect = (float) pw / (float) ph;
                float ow = aspect >= 1.0f ? span * aspect : span;
                float oh = aspect >= 1.0f ? span : span / aspect;
                float zRange = Math.max(100.0f, radius * 8.0f);
                proj.setupOrtho(-zRange, zRange, ow, oh, false);
                RenderSystem.setProjectionMatrix(projBuf.getBuffer(proj), ProjectionType.ORTHOGRAPHIC);
                mv.translate(ow * 0.5f + state.panX(), oh * 0.5f + state.panY(), 0.0f);
            } else {
                float dist = computeFitDistance(radius, pw, ph, state.zoom());
                float zNear = Math.max(0.05f, Math.min(0.25f, dist * 0.05f));
                float zFar = Math.max(256.0f, dist + radius * 8.0f);
                proj.setupPerspective(zNear, zFar, PIP_FOV_DEG, pw, ph);
                RenderSystem.setProjectionMatrix(projBuf.getBuffer(proj), ProjectionType.PERSPECTIVE);
                mv.translate(state.panX(), state.panY(), -dist);
            }
            mv.rotateX((float) Math.toRadians(state.pitchDeg()));
            mv.rotateY((float) Math.toRadians(state.yawDeg()));
            mv.translate(-sc.centerX(), -sc.centerY(), -sc.centerZ());

            GpuBufferSlice transform = RenderSystem.getDynamicUniforms().writeTransform(mv);
            RenderSystem.AutoStorageIndexBuffer seq = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            GpuBuffer indexBuf = seq.getBuffer(maxIc);
            GpuSampler atlasSamp = blockAtlasSampler();
            GpuSampler lightSamp = lightmapSampler();

            try (RenderPass pass = encoder.createRenderPass(
                () -> "marrow_ui_block_scene",
                RenderPassLayouts.COLOR_DEPTH,
                colorView, Optional.empty(),
                depthView, OptionalDouble.empty())) {
                for (int li = 0; li < LAYER_COUNT; li++) {
                    GpuBuffer vbo = sc.vbos[li];
                    int ic = sc.indexCounts[li];
                    if (vbo == null || ic <= 0) continue;
                    int dm = li == LAYER_TRANSLUCENT ? DEPTH_NO_WRITE : DEPTH_DEFAULT;
                    drawVbo(pass, li, dm, gray, transform, vbo, ic, indexBuf, seq,
                        atlasView, atlasSamp, lightView, lightSamp, state.runtime());
                }
            }

            GpuSampler blitSamp = RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST);
            guiState.addBlitToCurrentLayer(new BlitRenderState(
                GuiPipeline.TEXTURED_PREMULTIPLIED_ALPHA,
                TextureSetup.singleTexture(colorView, blitSamp),
                state.pose(),
                state.x0(), state.y0(), state.x1(), state.y1(),
                0.0f, 1.0f, 1.0f, 0.0f,
                -1,
                state.scissorArea(),
                null));
        }

        @Override
        public void close() {
            releaseTargets();
            projBuf.close();
            super.close();
        }
    }

    static void flushUiScenes(
        Mc264WorldItemText wit, Minecraft mc, HostCoreRuntime runtime,
        GuiRenderer gr, GuiRenderState guiState
    ) {
        drainPendingClose();
        ArrayList<UiSceneCmd> list;
        synchronized (LOCK) {
            if (UI_SCENES.isEmpty()) return;
            list = new ArrayList<>(UI_SCENES);
            UI_SCENES.clear();
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return;
        int ax = mc.player != null ? mc.player.getBlockX() : 0;
        int ay = mc.player != null ? mc.player.getBlockY() : 64;
        int az = mc.player != null ? mc.player.getBlockZ() : 0;
        for (int i = 0; i < list.size(); i++) {
            UiSceneCmd cmd = list.get(i);
            int x0 = Math.round(cmd.rx());
            int y0 = Math.round(cmd.ry());
            int x1 = Math.round(cmd.rx() + cmd.rw());
            int y1 = Math.round(cmd.ry() + cmd.rh());
            int bw = x1 - x0;
            int bh = y1 - y0;
            if (bw <= 0 || bh <= 0
                || bw > ClientVfxCodec.UI_BLOCK_SCENE_MAX_DIM
                || bh > ClientVfxCodec.UI_BLOCK_SCENE_MAX_DIM) {
                continue;
            }
            int sx0 = Math.max(x0, (int) Math.floor(cmd.cx()));
            int sy0 = Math.max(y0, (int) Math.floor(cmd.cy()));
            int sx1 = Math.min(x1, (int) Math.ceil(cmd.cx() + cmd.cw()));
            int sy1 = Math.min(y1, (int) Math.ceil(cmd.cy() + cmd.ch()));
            if (sx1 <= sx0 || sy1 <= sy0) continue;

            RetainedScene sc;
            synchronized (LOCK) {
                sc = SCENES.get(sceneKey(cmd.slot(), cmd.sceneId()));
            }
            if (sc == null) continue;
            try {
                ensureBaked(wit, mc, device, sc, ax, ay, az);
                if (sc.maxIndexCount() <= 0) continue;
                ScreenRectangle scissor = new ScreenRectangle(sx0, sy0, sx1 - sx0, sy1 - sy0);
                ScreenRectangle bounds = PictureInPictureRenderState.getBounds(x0, y0, x1, y1, scissor);
                guiState.reset();
                guiState.addPicturesInPictureState(new BlockScenePipState(
                    sc, mc, runtime, x0, y0, x1, y1,
                    cmd.yawDeg(), cmd.pitchDeg(), cmd.panX(), cmd.panY(), cmd.zoom(),
                    cmd.flags(), scissor, bounds));
                gr.render();
            } catch (RuntimeException ex) {
                guiState.reset();
                if (!warnedUiFail && runtime != null) {
                    warnedUiFail = true;
                    runtime.diagnostics().warn(
                        "UI_BLOCK_SCENE_FAIL",
                        "Failed rendering Ui.block_scene preview: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                }
            }
        }
    }
}