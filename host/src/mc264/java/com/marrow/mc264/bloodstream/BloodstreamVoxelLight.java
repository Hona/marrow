package com.marrow.mc264.bloodstream;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Maintains the {@code 64x32x64} 1-block-resolution colored blocklight volume packed as
 * {@code 8x4} tiles of {@code 64x64} in a {@code 512x256} {@code RGBA8_UNORM} texture
 * ({@code sqrt(linear)} RGB, {@code A = max(r, g, b)}), plus dynamic handheld light and the
 * top-31 {@code BsLightsUbo} point-light list.
 *
 * <p>Rebuilds and uploads only when dirty (camera shifted {@code >= 4} blocks from the snapped
 * volume center, a chunk/block inside the box changed, or the world changed), using
 * {@link LevelChunkSection#maybeHas} for O(palette) fast skip and preallocated flat arrays for
 * zero-allocation 6-neighbor BFS flood-fill.
 */
final class BloodstreamVoxelLight implements AutoCloseable {
    static final int SIZE_X = 64;
    static final int SIZE_Y = 32;
    static final int SIZE_Z = 64;
    static final int TEX_W = 512;
    static final int TEX_H = 256;
    static final int MAX_LIGHTS = 31;
    static final int LIGHTS_UBO_BYTES = 1024;

    private static final int VOL = SIZE_X * SIZE_Y * SIZE_Z; // 131,072
    private static final int VOL_MASK = VOL - 1;
    private static final int SNAP = 4;
    private static final int MAX_CACHED_SECTIONS = 256;
    private static final int MAX_VOLUME_EMITTERS = 4096;
    private static final int MAX_MOD_LIGHTS = 16;
    private static final int STEP_DECAY = 17; // 255 / 15 exact

    private static final Predicate<BlockState> IS_EMITTER = s -> s.getLightEmission() > 0;
    private static final byte[] SQRT_LUT = new byte[256];

    static {
        for (int i = 0; i < 256; i++) {
            SQRT_LUT[i] = (byte) Math.min(255, Math.round((float) Math.sqrt(i / 255.0) * 255.0f));
        }
    }

    private static final class SectionData {
        final long[] opaqueBits = new long[64]; // 4096 bits: (ly << 8) | (lz << 4) | lx
        boolean allAir;
        int emitterCount;
        // 2 ints per emitter: [localIdx | (emission << 12), rgb24 (0xRRGGBB linear 0..255)]
        int[] emitters;
    }

    private final Long2ObjectLinkedOpenHashMap<SectionData> sectionCache = new Long2ObjectLinkedOpenHashMap<>(128);
    private final Reference2IntOpenHashMap<Block> blockColorCache = new Reference2IntOpenHashMap<>(128);

    // Thread-safe invalidation queue (block/chunk hooks may fire off the render thread).
    private final Object dirtyLock = new Object();
    private volatile boolean anyDirty = true;
    private boolean fullDirty = true;
    private boolean volumeDirty = true;
    private final LongArrayList dirtySections = new LongArrayList(32);
    private final LongArrayList dirtyChunks = new LongArrayList(16);

    // Render-thread-only preallocated BFS & upload buffers (zero steady-state allocation).
    private final byte[] opaque = new byte[VOL];
    private final byte[] lightR = new byte[VOL];
    private final byte[] lightG = new byte[VOL];
    private final byte[] lightB = new byte[VOL];
    private final byte[] inQueue = new byte[VOL];
    private final int[] queue = new int[VOL];
    private final byte[] atlasBytes = new byte[TEX_W * TEX_H * 4];
    private ByteBuffer uploadBuf;

    // Emitters inside the current 64x32x64 volume (world block coordinates).
    private int emitterCount;
    private final int[] emX = new int[MAX_VOLUME_EMITTERS];
    private final int[] emY = new int[MAX_VOLUME_EMITTERS];
    private final int[] emZ = new int[MAX_VOLUME_EMITTERS];
    private final int[] emLvl = new int[MAX_VOLUME_EMITTERS];
    private final int[] emRgb = new int[MAX_VOLUME_EMITTERS];

    // Top-31 selection scratch (world-relative floats).
    private final int[] topIdx = new int[MAX_LIGHTS];
    private final float[] topScore = new float[MAX_LIGHTS];
    private final float[] modLightsScratch = new float[MAX_MOD_LIGHTS * 8];
    private final float[] handScratch = new float[4];

    // Current volume state.
    private ClientLevel lastLevel;
    private volatile boolean hasOrigin;
    private volatile int originX;
    private volatile int originY;
    private volatile int originZ;
    private boolean gpuIsZero;
    private boolean gpuValid;
    private GpuTexture voxelTex;
    private GpuTextureView voxelView;

    // Current frame's handheld light (linear RGB + intensity01).
    private float heldR;
    private float heldG;
    private float heldB;
    private float heldIntensity;

    BloodstreamVoxelLight() {
        blockColorCache.defaultReturnValue(-1);
    }

    void markAllDirty() {
        synchronized (dirtyLock) {
            fullDirty = true;
            volumeDirty = true;
            dirtySections.clear();
            dirtyChunks.clear();
            anyDirty = true;
        }
    }

    void markChunkDirty(int cx, int cz) {
        long key = (((long) cx) << 32) | (cz & 0xFFFF_FFFFL);
        synchronized (dirtyLock) {
            if (dirtyChunks.size() < 256) {
                dirtyChunks.add(key);
            } else {
                fullDirty = true;
            }
            if (hasOrigin) {
                int minX = cx << 4;
                int minZ = cz << 4;
                int ox = originX;
                int oz = originZ;
                if (minX + 16 > ox && minX < ox + SIZE_X && minZ + 16 > oz && minZ < oz + SIZE_Z) {
                    volumeDirty = true;
                }
            }
            anyDirty = true;
        }
    }

    void markBlockDirty(int bx, int by, int bz) {
        long secKey = SectionPos.asLong(bx >> 4, by >> 4, bz >> 4);
        synchronized (dirtyLock) {
            if (dirtySections.size() < 512) {
                dirtySections.add(secKey);
            } else {
                fullDirty = true;
            }
            if (hasOrigin) {
                int ox = originX;
                int oy = originY;
                int oz = originZ;
                if (bx >= ox && bx < ox + SIZE_X
                    && by >= oy && by < oy + SIZE_Y
                    && bz >= oz && bz < oz + SIZE_Z) {
                    volumeDirty = true;
                }
            }
            anyDirty = true;
        }
    }

    /**
     * Updates the handheld light and (when {@code enabled} and dirty) rebuilds and uploads the
     * {@code 512x256} colored blocklight texture. Returns the active {@link GpuTextureView} (or
     * {@code fallbackBlack} if disabled and never allocated).
     */
    GpuTextureView update(
        GpuDevice device,
        CommandEncoder encoder,
        ClientLevel level,
        LocalPlayer player,
        double camX,
        double camY,
        double camZ,
        boolean enabled,
        GpuTextureView fallbackBlack
    ) {
        updateHeldLight(player);

        if (level != lastLevel) {
            lastLevel = level;
            sectionCache.clear();
            hasOrigin = false;
            emitterCount = 0;
            gpuValid = false;
            synchronized (dirtyLock) {
                fullDirty = true;
                volumeDirty = true;
                dirtySections.clear();
                dirtyChunks.clear();
                anyDirty = true;
            }
        }

        if (!enabled || level == null) {
            gpuValid = false;
            return voxelView != null ? voxelView : fallbackBlack;
        }

        boolean needRebuild = drainDirty();

        int cx = (int) Math.floor(camX);
        int cy = (int) Math.floor(camY);
        int cz = (int) Math.floor(camZ);
        if (!hasOrigin
            || Math.abs(cx - (originX + SIZE_X / 2)) >= SNAP
            || Math.abs(cy - (originY + SIZE_Y / 2)) >= SNAP
            || Math.abs(cz - (originZ + SIZE_Z / 2)) >= SNAP) {
            originX = snapDown(cx, SNAP) - SIZE_X / 2;
            originY = snapDown(cy, SNAP) - SIZE_Y / 2;
            originZ = snapDown(cz, SNAP) - SIZE_Z / 2;
            hasOrigin = true;
            needRebuild = true;
        }

        boolean justCreated = false;
        if (voxelTex == null) {
            voxelTex = device.createTexture(
                "bs_voxel_light",
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA8_UNORM, TEX_W, TEX_H, 1, 1);
            voxelView = device.createTextureView(voxelTex);
            gpuIsZero = false;
            justCreated = true;
            needRebuild = true;
        }

        if (needRebuild || !gpuValid) {
            rebuildAndUpload(encoder, level, justCreated);
            gpuValid = true;
        }
        return voxelView;
    }

    private boolean drainDirty() {
        if (!anyDirty) {
            return false;
        }
        boolean rebuild;
        synchronized (dirtyLock) {
            rebuild = volumeDirty || fullDirty;
            if (fullDirty) {
                sectionCache.clear();
                fullDirty = false;
                dirtySections.clear();
                dirtyChunks.clear();
            } else {
                for (int i = 0, n = dirtySections.size(); i < n; i++) {
                    sectionCache.remove(dirtySections.getLong(i));
                }
                dirtySections.clear();
                if (!dirtyChunks.isEmpty()) {
                    if (!sectionCache.isEmpty()) {
                        var it = sectionCache.long2ObjectEntrySet().fastIterator();
                        while (it.hasNext()) {
                            long sk = it.next().getLongKey();
                            int sx = SectionPos.x(sk);
                            int sz = SectionPos.z(sk);
                            long ck = (((long) sx) << 32) | (sz & 0xFFFF_FFFFL);
                            for (int j = 0, m = dirtyChunks.size(); j < m; j++) {
                                if (dirtyChunks.getLong(j) == ck) {
                                    it.remove();
                                    break;
                                }
                            }
                        }
                    }
                    dirtyChunks.clear();
                }
            }
            volumeDirty = false;
            anyDirty = false;
        }
        return rebuild;
    }

    private void rebuildAndUpload(CommandEncoder encoder, ClientLevel level, boolean forceUpload) {
        final int ox = originX;
        final int oy = originY;
        final int oz = originZ;
        final int sx0 = ox >> 4;
        final int sx1 = (ox + SIZE_X - 1) >> 4;
        final int sy0 = Math.max(level.getMinSectionY(), oy >> 4);
        final int sy1 = Math.min(level.getMaxSectionY(), (oy + SIZE_Y - 1) >> 4);
        final int sz0 = oz >> 4;
        final int sz1 = (oz + SIZE_Z - 1) >> 4;

        ClientChunkCache chunkSource = level.getChunkSource();
        emitterCount = 0;

        // Pass 1: gather cached sections and collect emitters in the 64x32x64 box (fast skip if none).
        boolean anyEmitter = false;
        for (int sx = sx0; sx <= sx1; sx++) {
            for (int sz = sz0; sz <= sz1; sz++) {
                LevelChunk chunk = chunkSource.getChunk(sx, sz, ChunkStatus.FULL, false);
                if (chunk == null || chunk.isEmpty()) {
                    continue;
                }
                for (int sy = sy0; sy <= sy1; sy++) {
                    SectionData sd = getOrBuildSection(level, chunk, sx, sy, sz);
                    if (sd == null || sd.emitterCount == 0) {
                        continue;
                    }
                    int baseX = sx << 4;
                    int baseY = sy << 4;
                    int baseZ = sz << 4;
                    int[] em = sd.emitters;
                    for (int i = 0, n = sd.emitterCount; i < n; i++) {
                        int meta = em[i << 1];
                        int local = meta & 0xFFF;
                        int wx = baseX + (local & 15);
                        int wz = baseZ + ((local >>> 4) & 15);
                        int wy = baseY + ((local >>> 8) & 15);
                        if (wx < ox || wx >= ox + SIZE_X
                            || wy < oy || wy >= oy + SIZE_Y
                            || wz < oz || wz >= oz + SIZE_Z) {
                            continue;
                        }
                        anyEmitter = true;
                        if (emitterCount < MAX_VOLUME_EMITTERS) {
                            int e = emitterCount++;
                            emX[e] = wx;
                            emY[e] = wy;
                            emZ[e] = wz;
                            emLvl[e] = (meta >>> 12) & 15;
                            emRgb[e] = em[(i << 1) + 1];
                        }
                    }
                }
            }
        }

        if (!anyEmitter) {
            if (!gpuIsZero || forceUpload) {
                Arrays.fill(atlasBytes, (byte) 0);
                uploadAtlas(encoder);
                gpuIsZero = true;
            }
            return;
        }

        // Pass 2: populate flat opacity grid and clear light arrays.
        Arrays.fill(opaque, (byte) 0);
        Arrays.fill(lightR, (byte) 0);
        Arrays.fill(lightG, (byte) 0);
        Arrays.fill(lightB, (byte) 0);
        Arrays.fill(inQueue, (byte) 0);

        for (int sx = sx0; sx <= sx1; sx++) {
            int baseX = sx << 4;
            int lxStart = Math.max(0, ox - baseX);
            int lxEnd = Math.min(16, ox + SIZE_X - baseX);
            for (int sz = sz0; sz <= sz1; sz++) {
                int baseZ = sz << 4;
                int lzStart = Math.max(0, oz - baseZ);
                int lzEnd = Math.min(16, oz + SIZE_Z - baseZ);
                for (int sy = sy0; sy <= sy1; sy++) {
                    SectionData sd = sectionCache.get(SectionPos.asLong(sx, sy, sz));
                    if (sd == null || sd.allAir) {
                        continue;
                    }
                    int baseY = sy << 4;
                    int lyStart = Math.max(0, oy - baseY);
                    int lyEnd = Math.min(16, oy + SIZE_Y - baseY);
                    long[] bits = sd.opaqueBits;
                    for (int ly = lyStart; ly < lyEnd; ly++) {
                        int vy = (baseY + ly - oy) << 12;
                        int bitY = ly << 8;
                        for (int lz = lzStart; lz < lzEnd; lz++) {
                            int vyz = vy | ((baseZ + lz - oz) << 6);
                            int bitYZ = bitY | (lz << 4);
                            long word = bits[bitYZ >>> 6];
                            int shift = bitYZ & 63;
                            int rowMask = (int) ((word >>> shift) & 0xFFFFL);
                            if (rowMask == 0) {
                                continue;
                            }
                            for (int lx = lxStart; lx < lxEnd; lx++) {
                                if (((rowMask >>> lx) & 1) != 0) {
                                    opaque[vyz | (baseX + lx - ox)] = 1;
                                }
                            }
                        }
                    }
                }
            }
        }

        // Pass 3: seed emitters in descending brightness order (15..1) for minimal BFS re-visits.
        int head = 0;
        int tail = 0;
        int qSize = 0;
        for (int lvl = 15; lvl >= 1; lvl--) {
            for (int i = 0; i < emitterCount; i++) {
                if (emLvl[i] != lvl) {
                    continue;
                }
                int vx = emX[i] - ox;
                int vy = emY[i] - oy;
                int vz = emZ[i] - oz;
                int idx = (vy << 12) | (vz << 6) | vx;
                int rgb = emRgb[i];
                int r = (((rgb >>> 16) & 0xFF) * lvl + 7) / 15;
                int g = (((rgb >>> 8) & 0xFF) * lvl + 7) / 15;
                int b = ((rgb & 0xFF) * lvl + 7) / 15;
                boolean raised = false;
                if (r > (lightR[idx] & 0xFF)) { lightR[idx] = (byte) r; raised = true; }
                if (g > (lightG[idx] & 0xFF)) { lightG[idx] = (byte) g; raised = true; }
                if (b > (lightB[idx] & 0xFF)) { lightB[idx] = (byte) b; raised = true; }
                if (raised && inQueue[idx] == 0) {
                    inQueue[idx] = 1;
                    queue[tail] = idx;
                    tail = (tail + 1) & VOL_MASK;
                    qSize++;
                }
            }
        }

        // Pass 4: hue-preserving 6-neighbor BFS (1/15 decay per step on dominant channel).
        while (qSize > 0) {
            int idx = queue[head];
            head = (head + 1) & VOL_MASK;
            qSize--;
            inQueue[idx] = 0;

            int r = lightR[idx] & 0xFF;
            int g = lightG[idx] & 0xFF;
            int b = lightB[idx] & 0xFF;
            int maxC = r >= g ? (r >= b ? r : b) : (g >= b ? g : b);
            int nextMax = maxC - STEP_DECAY;
            if (nextMax <= 0) {
                continue;
            }
            int scale = (nextMax << 8) / maxC;
            int nr = (r * scale) >>> 8;
            int ng = (g * scale) >>> 8;
            int nb = (b * scale) >>> 8;

            int x = idx & 63;
            int z = (idx >>> 6) & 63;
            int y = idx >>> 12;

            if (x > 0 && tryPropagate(idx - 1, nr, ng, nb)) {
                queue[tail] = idx - 1; tail = (tail + 1) & VOL_MASK; qSize++;
            }
            if (x < SIZE_X - 1 && tryPropagate(idx + 1, nr, ng, nb)) {
                queue[tail] = idx + 1; tail = (tail + 1) & VOL_MASK; qSize++;
            }
            if (z > 0 && tryPropagate(idx - 64, nr, ng, nb)) {
                queue[tail] = idx - 64; tail = (tail + 1) & VOL_MASK; qSize++;
            }
            if (z < SIZE_Z - 1 && tryPropagate(idx + 64, nr, ng, nb)) {
                queue[tail] = idx + 64; tail = (tail + 1) & VOL_MASK; qSize++;
            }
            if (y > 0 && tryPropagate(idx - 4096, nr, ng, nb)) {
                queue[tail] = idx - 4096; tail = (tail + 1) & VOL_MASK; qSize++;
            }
            if (y < SIZE_Y - 1 && tryPropagate(idx + 4096, nr, ng, nb)) {
                queue[tail] = idx + 4096; tail = (tail + 1) & VOL_MASK; qSize++;
            }
        }

        // Pass 5: pack 64x32x64 into 512x256 (8x4 tiles of 64x64) with sqrt(linear) RGB and A=max(r,g,b).
        for (int y = 0; y < SIZE_Y; y++) {
            int tileX = (y & 7) << 6;
            int tileY = (y >>> 3) << 6;
            int yBase = y << 12;
            for (int z = 0; z < SIZE_Z; z++) {
                int src = yBase | (z << 6);
                int dst = ((tileY + z) * TEX_W + tileX) << 2;
                for (int x = 0; x < SIZE_X; x++) {
                    int r = lightR[src] & 0xFF;
                    int g = lightG[src] & 0xFF;
                    int b = lightB[src] & 0xFF;
                    int m = r >= g ? (r >= b ? r : b) : (g >= b ? g : b);
                    atlasBytes[dst] = SQRT_LUT[r];
                    atlasBytes[dst + 1] = SQRT_LUT[g];
                    atlasBytes[dst + 2] = SQRT_LUT[b];
                    atlasBytes[dst + 3] = (byte) m;
                    src++;
                    dst += 4;
                }
            }
        }

        uploadAtlas(encoder);
        gpuIsZero = false;
    }

    private boolean tryPropagate(int nIdx, int nr, int ng, int nb) {
        if (opaque[nIdx] != 0) {
            return false;
        }
        int cr = lightR[nIdx] & 0xFF;
        int cg = lightG[nIdx] & 0xFF;
        int cb = lightB[nIdx] & 0xFF;
        boolean raised = false;
        if (nr > cr + 1) { lightR[nIdx] = (byte) nr; raised = true; }
        if (ng > cg + 1) { lightG[nIdx] = (byte) ng; raised = true; }
        if (nb > cb + 1) { lightB[nIdx] = (byte) nb; raised = true; }
        if (raised && inQueue[nIdx] == 0) {
            inQueue[nIdx] = 1;
            return true;
        }
        return false;
    }

    private void uploadAtlas(CommandEncoder encoder) {
        if (uploadBuf == null) {
            uploadBuf = ByteBuffer.allocateDirect(atlasBytes.length).order(ByteOrder.LITTLE_ENDIAN);
        }
        uploadBuf.clear();
        uploadBuf.put(atlasBytes);
        uploadBuf.flip();
        encoder.writeToTexture(voxelTex, uploadBuf, 0, 0, 0, 0, TEX_W, TEX_H);
    }

    private SectionData getOrBuildSection(ClientLevel level, LevelChunk chunk, int sx, int sy, int sz) {
        long key = SectionPos.asLong(sx, sy, sz);
        SectionData cached = sectionCache.getAndMoveToLast(key);
        if (cached != null) {
            return cached;
        }
        int secIdx = level.getSectionIndexFromSectionY(sy);
        if (secIdx < 0 || secIdx >= chunk.getSectionsCount()) {
            return null;
        }
        LevelChunkSection sec = chunk.getSection(secIdx);
        if (sec == null) {
            return null;
        }
        SectionData sd = sectionCache.size() >= MAX_CACHED_SECTIONS
            ? sectionCache.removeFirst()
            : new SectionData();
        Arrays.fill(sd.opaqueBits, 0L);
        sd.emitterCount = 0;

        if (sec.hasOnlyAir()) {
            sd.allAir = true;
            sectionCache.put(key, sd);
            return sd;
        }
        sd.allAir = false;
        boolean checkEmitters = sec.maybeHas(IS_EMITTER);
        long[] bits = sd.opaqueBits;
        for (int ly = 0; ly < 16; ly++) {
            int bitY = ly << 8;
            for (int lz = 0; lz < 16; lz++) {
                int bitYZ = bitY | (lz << 4);
                for (int lx = 0; lx < 16; lx++) {
                    BlockState st = sec.getBlockState(lx, ly, lz);
                    if (st.isAir()) {
                        continue;
                    }
                    int local = bitYZ | lx;
                    if (st.isSolidRender() || st.getLightDampening() >= 15) {
                        bits[local >>> 6] |= 1L << (local & 63);
                    }
                    if (checkEmitters) {
                        int em = st.getLightEmission();
                        if (em > 0) {
                            int rgb = colorForBlock(st.getBlock());
                            int n = sd.emitterCount;
                            if (sd.emitters == null) {
                                sd.emitters = new int[32];
                            } else if ((n << 1) + 2 > sd.emitters.length) {
                                sd.emitters = Arrays.copyOf(sd.emitters, sd.emitters.length << 1);
                            }
                            sd.emitters[n << 1] = local | (Math.min(15, em) << 12);
                            sd.emitters[(n << 1) + 1] = rgb;
                            sd.emitterCount = n + 1;
                        }
                    }
                }
            }
        }
        sectionCache.put(key, sd);
        return sd;
    }

    /**
     * Writes the 1,024-byte {@code std140} {@code BsLightsUbo} at offset 0 of {@code dst}
     * (little-endian), merging handheld light + up to 16 Marrow mod lights + top nearest/brightest
     * block emitters.
     */
    void writeLightsUbo(
        ByteBuffer dst,
        double camX,
        double camY,
        double camZ,
        int modLightCount,
        float[] modLights8,
        boolean includeBlockEmitters
    ) {
        int count = 0;

        // 1. Dynamic handheld light (placed slightly below camera eye for smooth first-person shading).
        if (heldIntensity > 0.01f && count < MAX_LIGHTS) {
            float radius = 3.0f + heldIntensity * 12.0f;
            putLight(dst, count++, 0.0f, -0.15f, 0.0f, radius, heldR, heldG, heldB, heldIntensity * 1.35f);
        }

        // 2. Up to 16 Marrow mod dynamic lights (already camera-relative).
        int mUse = Math.min(modLightCount, Math.min(MAX_MOD_LIGHTS, MAX_LIGHTS - count));
        for (int i = 0; i < mUse; i++) {
            int o = i << 3;
            float px = modLights8[o];
            float py = modLights8[o + 1];
            float pz = modLights8[o + 2];
            float rad = modLights8[o + 3];
            float cr = modLights8[o + 4];
            float cg = modLights8[o + 5];
            float cb = modLights8[o + 6];
            float inten = modLights8[o + 7];
            if (rad > 0.01f && inten > 0.001f
                && Float.isFinite(px) && Float.isFinite(py) && Float.isFinite(pz)
                && Float.isFinite(rad) && Float.isFinite(cr) && Float.isFinite(cg)
                && Float.isFinite(cb) && Float.isFinite(inten)) {
                putLight(dst, count++, px, py, pz, rad, Math.max(0f, cr), Math.max(0f, cg), Math.max(0f, cb), inten);
            }
        }

        // 3. Nearest/brightest block emitters from the 64x32x64 volume.
        int budget = MAX_LIGHTS - count;
        if (includeBlockEmitters && budget > 0 && emitterCount > 0) {
            int picked = 0;
            for (int i = 0; i < emitterCount; i++) {
                float dx = (float) (emX[i] + 0.5 - camX);
                float dy = (float) (emY[i] + 0.5 - camY);
                float dz = (float) (emZ[i] + 0.5 - camZ);
                float d2 = dx * dx + dy * dy + dz * dz;
                int lvl = emLvl[i];
                float score = (lvl * lvl) / (d2 + 4.0f);
                if (picked == budget && score <= topScore[picked - 1]) {
                    continue;
                }
                int pos = picked < budget ? picked++ : picked - 1;
                while (pos > 0 && score > topScore[pos - 1]) {
                    topScore[pos] = topScore[pos - 1];
                    topIdx[pos] = topIdx[pos - 1];
                    pos--;
                }
                topScore[pos] = score;
                topIdx[pos] = i;
            }
            for (int k = 0; k < picked; k++) {
                int i = topIdx[k];
                float dx = (float) (emX[i] + 0.5 - camX);
                float dy = (float) (emY[i] + 0.5 - camY);
                float dz = (float) (emZ[i] + 0.5 - camZ);
                float lvl = emLvl[i];
                float norm = lvl * (1.0f / 15.0f);
                int rgb = emRgb[i];
                float cr = ((rgb >>> 16) & 0xFF) * (1.0f / 255.0f);
                float cg = ((rgb >>> 8) & 0xFF) * (1.0f / 255.0f);
                float cb = (rgb & 0xFF) * (1.0f / 255.0f);
                putLight(dst, count++, dx, dy, dz, Math.max(2.0f, lvl), cr, cg, cb, norm * 1.25f);
            }
        }

        // Header (0..15).
        dst.putInt(0, count);
        dst.putInt(4, 0);
        dst.putInt(8, 0);
        dst.putInt(12, 0);
        // Zero unused light slots and trailing 16-byte pad (1008..1023).
        int zeroStart = 16 + count * 32;
        for (int off = zeroStart; off < LIGHTS_UBO_BYTES; off += 8) {
            dst.putLong(off, 0L);
        }
    }

    float[] modLightsScratch() {
        return modLightsScratch;
    }

    private static void putLight(
        ByteBuffer dst, int slot,
        float x, float y, float z, float radius,
        float r, float g, float b, float intensity
    ) {
        int off = 16 + slot * 32;
        dst.putFloat(off, x);
        dst.putFloat(off + 4, y);
        dst.putFloat(off + 8, z);
        dst.putFloat(off + 12, radius);
        dst.putFloat(off + 16, r);
        dst.putFloat(off + 20, g);
        dst.putFloat(off + 24, b);
        dst.putFloat(off + 28, intensity);
    }

    private void updateHeldLight(LocalPlayer player) {
        if (player == null) {
            heldR = heldG = heldB = heldIntensity = 0.0f;
            return;
        }
        evalHeldStack(player.getMainHandItem(), handScratch);
        float mr = handScratch[0], mg = handScratch[1], mb = handScratch[2], mi = handScratch[3];
        evalHeldStack(player.getOffhandItem(), handScratch);
        float or = handScratch[0], og = handScratch[1], ob = handScratch[2], oi = handScratch[3];

        if (mi <= 0.0f && oi <= 0.0f) {
            heldR = heldG = heldB = heldIntensity = 0.0f;
        } else if (oi <= 0.0f) {
            heldR = mr; heldG = mg; heldB = mb; heldIntensity = mi;
        } else if (mi <= 0.0f) {
            heldR = or; heldG = og; heldB = ob; heldIntensity = oi;
        } else {
            float sum = mi + oi;
            heldR = (mr * mi + or * oi) / sum;
            heldG = (mg * mi + og * oi) / sum;
            heldB = (mb * mi + ob * oi) / sum;
            heldIntensity = Math.min(1.0f, Math.max(mi, oi));
        }
    }

    private void evalHeldStack(ItemStack stack, float[] out) {
        out[0] = out[1] = out[2] = out[3] = 0.0f;
        if (stack == null || stack.isEmpty()) {
            return;
        }
        Item item = stack.getItem();
        if (item instanceof BlockItem bi) {
            Block block = bi.getBlock();
            int em = block.defaultBlockState().getLightEmission();
            if (em > 0) {
                int rgb = colorForBlock(block);
                out[0] = ((rgb >>> 16) & 0xFF) * (1.0f / 255.0f);
                out[1] = ((rgb >>> 8) & 0xFF) * (1.0f / 255.0f);
                out[2] = (rgb & 0xFF) * (1.0f / 255.0f);
                out[3] = Math.min(1.0f, em / 15.0f);
                return;
            }
        }
        if (item == Items.LAVA_BUCKET) { setHeld(out, 1.00f, 0.34f, 0.06f, 15); }
        else if (item == Items.NETHER_STAR) { setHeld(out, 0.90f, 0.96f, 1.00f, 15); }
        else if (item == Items.BLAZE_ROD) { setHeld(out, 1.00f, 0.52f, 0.12f, 12); }
        else if (item == Items.GLOWSTONE_DUST) { setHeld(out, 1.00f, 0.78f, 0.36f, 10); }
        else if (item == Items.FIRE_CHARGE) { setHeld(out, 1.00f, 0.38f, 0.08f, 10); }
        else if (item == Items.GLOW_BERRIES) { setHeld(out, 1.00f, 0.72f, 0.24f, 10); }
        else if (item == Items.BLAZE_POWDER) { setHeld(out, 1.00f, 0.50f, 0.10f, 8); }
        else if (item == Items.MAGMA_CREAM) { setHeld(out, 1.00f, 0.42f, 0.10f, 8); }
        else if (item == Items.GLOW_INK_SAC) { setHeld(out, 0.25f, 0.92f, 0.88f, 8); }
        else if (item == Items.PRISMARINE_CRYSTALS) { setHeld(out, 0.42f, 0.92f, 0.86f, 8); }
        else if (item == Items.SPECTRAL_ARROW) { setHeld(out, 1.00f, 0.88f, 0.38f, 7); }
    }

    private static void setHeld(float[] out, float r, float g, float b, int level) {
        out[0] = r;
        out[1] = g;
        out[2] = b;
        out[3] = level / 15.0f;
    }

    private int colorForBlock(Block block) {
        int cached = blockColorCache.getInt(block);
        if (cached >= 0) {
            return cached;
        }
        Identifier id = BuiltInRegistries.BLOCK.getKey(block);
        String p = id != null ? id.getPath() : "";
        int rgb = classifyEmitterRgb(p);
        blockColorCache.put(block, rgb);
        return rgb;
    }

    /** Curated linear-space spectral RGB (0xRRGGBB, normalized so max channel is ~255). */
    private static int classifyEmitterRgb(String p) {
        // Cyan soul flame family.
        if (p.contains("soul_")) {
            return rgb(0.14f, 0.82f, 1.00f);
        }
        // Copper green-teal flame (copper torch/lantern).
        if (p.equals("copper_torch") || p.equals("copper_wall_torch") || p.contains("copper_lantern")) {
            return rgb(0.22f, 1.00f, 0.62f);
        }
        // Froglights.
        if (p.equals("verdant_froglight")) {
            return rgb(0.55f, 1.00f, 0.66f);
        }
        if (p.equals("pearlescent_froglight")) {
            return rgb(1.00f, 0.62f, 0.92f);
        }
        if (p.equals("ochre_froglight")) {
            return rgb(1.00f, 0.82f, 0.42f);
        }
        // Aqua / bioluminescent.
        if (p.equals("sea_lantern") || p.equals("conduit")) {
            return rgb(0.45f, 0.95f, 1.00f);
        }
        if (p.equals("glow_lichen")) {
            return rgb(0.48f, 0.92f, 0.84f);
        }
        if (p.startsWith("sculk")) {
            return rgb(0.12f, 0.78f, 0.92f);
        }
        // Violet-magenta arcane / portal family.
        if (p.equals("nether_portal") || p.equals("crying_obsidian") || p.equals("respawn_anchor")) {
            return rgb(0.76f, 0.18f, 1.00f);
        }
        if (p.contains("amethyst")) {
            return rgb(0.78f, 0.42f, 1.00f);
        }
        if (p.equals("enchanting_table") || p.equals("ender_chest") || p.equals("end_gateway")
            || p.equals("end_portal") || p.equals("end_portal_frame") || p.equals("dragon_egg")) {
            return rgb(0.62f, 0.28f, 1.00f);
        }
        // Crimson redstone family (keep redstone_lamp warm gold below!).
        if (p.equals("redstone_lamp")) {
            return rgb(1.00f, 0.74f, 0.34f);
        }
        if (p.contains("redstone")) {
            return rgb(1.00f, 0.12f, 0.08f);
        }
        // Crisp white.
        if (p.equals("end_rod") || p.equals("beacon") || p.equals("sea_pickle") || p.equals("light")) {
            return rgb(0.95f, 0.97f, 1.00f);
        }
        // Blazing orange lava / magma / fire.
        if (p.equals("lava") || p.equals("lava_cauldron") || p.equals("magma_block") || p.equals("fire")) {
            return rgb(1.00f, 0.32f, 0.05f);
        }
        // Warm-gold glowstone / shroomlight / copper bulb / glow berries / firefly bush.
        if (p.equals("glowstone") || p.equals("shroomlight") || p.contains("copper_bulb")
            || p.startsWith("cave_vines") || p.equals("firefly_bush") || p.equals("creaking_heart")) {
            return rgb(1.00f, 0.74f, 0.30f);
        }
        // Amber torch / lantern / campfire / candle / furnace / jack_o_lantern / vault / trial spawner.
        if (p.contains("torch") || p.contains("lantern") || p.contains("campfire")
            || p.contains("candle") || p.contains("furnace") || p.contains("smoker")
            || p.equals("jack_o_lantern") || p.equals("brewing_stand")
            || p.contains("vault") || p.contains("trial_spawner")) {
            return rgb(1.00f, 0.56f, 0.18f);
        }
        if (p.equals("brown_mushroom")) {
            return rgb(0.85f, 0.62f, 0.38f);
        }
        // Modded or unknown emitter -> pleasant warm white.
        return rgb(1.00f, 0.84f, 0.62f);
    }

    private static int rgb(float r, float g, float b) {
        int ri = Math.max(0, Math.min(255, Math.round(r * 255.0f)));
        int gi = Math.max(0, Math.min(255, Math.round(g * 255.0f)));
        int bi = Math.max(0, Math.min(255, Math.round(b * 255.0f)));
        return (ri << 16) | (gi << 8) | bi;
    }

    private static int snapDown(int v, int step) {
        return Math.floorDiv(v, step) * step;
    }

    int originX() { return originX; }
    int originY() { return originY; }
    int originZ() { return originZ; }
    boolean isValid() { return gpuValid; }
    int emitterCount() { return emitterCount; }
    float heldR() { return heldR; }
    float heldG() { return heldG; }
    float heldB() { return heldB; }
    float heldIntensity() { return heldIntensity; }

    @Override
    public void close() {
        if (voxelView != null && !voxelView.isClosed()) {
            voxelView.close();
        }
        voxelView = null;
        if (voxelTex != null && !voxelTex.isClosed()) {
            voxelTex.close();
        }
        voxelTex = null;
        sectionCache.clear();
        lastLevel = null;
        hasOrigin = false;
        gpuValid = false;
        gpuIsZero = false;
        emitterCount = 0;
        uploadBuf = null;
    }
}