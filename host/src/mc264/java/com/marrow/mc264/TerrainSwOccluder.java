package com.marrow.mc264;

import java.util.Arrays;
import org.joml.Matrix4d;
import org.joml.Matrix4fc;

/**
 * Strictly conservative, zero-allocation CPU software occlusion culler for reverse-Z terrain.
 *
 * <p>Collects per-section {@code 4x4}-block opaque column spans into a camera-centered
 * {@code 64x64} grid ({@code 256x256} blocks), merges adjacent spans into overlapping
 * seam-free 3D terrace boxes, and inner-conservatively rasterizes each box's near-clipped
 * 2D convex hull into a {@code 128x72} reverse-Z depth buffer backed by a {@code 16x9}
 * ({@code 8x8}-cell) coarse Hi-Z {@code tileMin} array using exact affine entry-plane depth
 * equations derived from {@code MVP^-1}. Candidate section AABBs are tested
 * outer-conservatively, so a visible pixel can never be culled.
 */
final class TerrainSwOccluder {
    static final int W = 128;
    static final int H = 72;
    private static final int W_SHIFT = 7;
    private static final float HALF_W = W * 0.5f;
    private static final float HALF_H = H * 0.5f;

    private static final int TILE_SHIFT = 3;
    private static final int TW = W >>> TILE_SHIFT; // 16
    private static final int TH = H >>> TILE_SHIFT; // 9
    private static final int TW_SHIFT = 4;
    private static final int TILES = TW * TH; // 144

    private static final int GRID = 64;
    private static final int GRID_SHIFT = 6;
    private static final int GRID_HALF = 32;
    private static final int CELL_BLOCKS = 4;

    private static final float NEAR_W = 0.25f;
    private static final float TEST_NEAR_W = 0.1f;
    static final float MAX_CLIPPED_Z = 0.90f;
    private static final float EDGE_EPS = 2.0e-3f;
    private static final float Z_REL_EPS = 2.0e-3f;
    private static final float Z_ABS_EPS = 2.0e-7f;
    // Conservative upper bound (>4x worst-case IEEE 754 drift) for <= 7 float steps per 8-cell chunk.
    private static final double CHUNK_FLOAT_ERR = 2.0e-6;
    private static final double MAX_PLANE_COEFF = 1.0e6;
    private static final float MIN_TEST_DIST_SQ = 16.0f * 16.0f;
    private static final double MIN_PLANE_EYE_DIST = 0.02;
    private static final int MAX_OCC_BOXES = 256;
    private static final int MAX_OCC_ATTEMPTS = 640;
    private static final int MAX_EMIT_ATTEMPTS = 1536;
    private static final int REFRESH_BOX_INTERVAL = 16;
    private static final int SEEN_MASK = 511;

    static final long ALL_OPAQUE_PACKED = 0xF0F0F0F0F0F0F0F0L;

    // 12 edges of an axis-aligned box with corner index (xBit | (yBit << 1) | (zBit << 2)).
    private static final byte[] EDGE_A = { 0, 2, 4, 6, 0, 1, 4, 5, 0, 1, 2, 3 };
    private static final byte[] EDGE_B = { 1, 3, 5, 7, 2, 3, 6, 7, 4, 5, 6, 7 };

    private final float[] zbuf = new float[W * H];
    // Invariant: tileMin[(ty << 4) | tx] <= min_{(x,y) in tile} zbuf[(y << 7) | x] (exact when clean).
    private final float[] tileMin = new float[TILES];
    private final int[] rowTileDirty = new int[TH];

    private final short[] cellBot = new short[GRID * GRID];
    private final short[] cellTop = new short[GRID * GRID];
    private final short[] rowMinBot = new short[GRID];
    private final short[] rowMaxTop = new short[GRID];
    private final long[] cellValid = new long[GRID];
    private final long[] origMask = new long[GRID];
    private final long[] prevMask = new long[GRID];
    private final long[] remMask = new long[GRID];
    // Direct-mapped 25-bit (xl, xr, z0, z1) dedup table (bBot/bTop are pure functions of the rect).
    private final int[] seenBoxes = new int[SEEN_MASK + 1];

    private final Matrix4d mvpD = new Matrix4d();
    private final Matrix4d invD = new Matrix4d();

    // Cached column-major MVP entries for fast corner projection.
    private float m00, m01, m02, m03;
    private float m10, m11, m12, m13;
    private float m20, m21, m22, m23;
    private float m30, m31, m32, m33;

    // Pinhole camera origin in camera-relative coordinates (non-zero only under bob/warp).
    private double eyeX, eyeY, eyeZ;
    private double camX, camY, camZ;
    private int baseGx, baseGz;
    private int minGz, maxGz;
    private int minWorldY, maxWorldY;
    private int boxCount;
    private int attemptCount;
    private int emitCount;
    private int lastRefreshBoxCount;
    private int planeCount;
    private float lastBoxMaxNz;
    private boolean active;
    private boolean hasZ;

    // Per-box scratch arrays (zero allocation, render-thread only).
    private final float[] cx = new float[8];
    private final float[] cy = new float[8];
    private final float[] cw = new float[8];
    private final double[] px = new double[20];
    private final double[] py = new double[20];
    private final double[] hx = new double[24];
    private final double[] hy = new double[24];
    private final double[] hSlope = new double[24];
    private final double[] pA = new double[3];
    private final double[] pAbsA = new double[3];
    private final float[] pAF = new float[3];
    private final double[] pB = new double[3];
    private final double[] pCMin = new double[3];
    private final double[] pSpan = new double[3];
    private final double[] scanOut = new double[2];

    /**
     * Initializes a new occlusion frame for a reverse-Z {@code [0, 1]} perspective {@code mvp}.
     * Returns {@code false} when {@code mvp} is singular, orthographic, or not reverse-Z.
     */
    boolean begin(Matrix4fc mvp, double camX, double camY, double camZ) {
        active = false;
        hasZ = false;
        boxCount = 0;
        attemptCount = 0;
        emitCount = 0;
        lastRefreshBoxCount = 0;
        if (mvp == null || !loadAndInvert(mvp)) {
            return false;
        }
        this.camX = camX;
        this.camY = camY;
        this.camZ = camZ;
        this.baseGx = ((int) Math.floor(camX) >> 2) - GRID_HALF;
        this.baseGz = ((int) Math.floor(camZ) >> 2) - GRID_HALF;
        this.minGz = GRID;
        this.maxGz = -1;
        this.minWorldY = Short.MAX_VALUE;
        this.maxWorldY = Short.MIN_VALUE;
        Arrays.fill(cellValid, 0L);
        active = true;
        return true;
    }

    private boolean loadAndInvert(Matrix4fc m) {
        m00 = m.m00(); m01 = m.m01(); m02 = m.m02(); m03 = m.m03();
        m10 = m.m10(); m11 = m.m11(); m12 = m.m12(); m13 = m.m13();
        m20 = m.m20(); m21 = m.m21(); m22 = m.m22(); m23 = m.m23();
        m30 = m.m30(); m31 = m.m31(); m32 = m.m32(); m33 = m.m33();
        mvpD.set(m);
        double det = mvpD.determinant();
        if (!Double.isFinite(det) || Math.abs(det) < 1.0e-18) {
            return false;
        }
        mvpD.invert(invD);
        double i23 = invD.m23();
        if (!Double.isFinite(i23) || i23 <= 1.0e-6) {
            return false;
        }
        // In reverse-Z, w_clip = 1 / q.w decreases as ndcZ increases (q.w increases with ndcZ).
        double qwNear = 0.5 * i23 + invD.m33();
        double qwFar = 0.1 * i23 + invD.m33();
        if (!(qwNear > qwFar && qwFar > 0.0)) {
            return false;
        }
        eyeX = invD.m20() / i23;
        eyeY = invD.m21() / i23;
        eyeZ = invD.m22() / i23;
        return Double.isFinite(eyeX) && Double.isFinite(eyeY) && Double.isFinite(eyeZ);
    }

    /** Inserts a fully opaque {@code 16x16x16} section at block origin {@code (ox, oy, oz)}. */
    void addFullSection(int ox, int oy, int oz) {
        addSection(ox, oy, oz, (short) 0xFFFF, ALL_OPAQUE_PACKED, ALL_OPAQUE_PACKED, 0);
    }

    /**
     * Inserts a section's packed {@code 4x4} opaque column spans. Each set bit {@code col}
     * encodes {@code y0 = b & 15} and {@code y1 = ((b >>> 4) & 15) + 1} in section-local Y.
     * Columns with {@code y0 == 0} may extend downward by {@code extendDown} verified opaque blocks.
     */
    void addSection(int ox, int oy, int oz, short occMask, long occLo, long occHi, int extendDown) {
        int mask = occMask & 0xFFFF;
        if (!active || mask == 0) {
            return;
        }
        int sgx = (ox >> 2) - baseGx;
        int sgz = (oz >> 2) - baseGz;
        if (sgx + 4 <= 0 || sgx >= GRID || sgz + 4 <= 0 || sgz >= GRID) {
            return;
        }
        while (mask != 0) {
            int col = Integer.numberOfTrailingZeros(mask);
            mask &= mask - 1;
            int gx = sgx + (col & 3);
            int gz = sgz + (col >>> 2);
            if ((gx | gz) < 0 || gx >= GRID || gz >= GRID) {
                continue;
            }
            long word = col < 8 ? occLo : occHi;
            int packed = (int) (word >>> ((col & 7) << 3)) & 0xFF;
            int ly0 = packed & 15;
            int y0 = oy + ly0 - (ly0 == 0 ? extendDown : 0);
            int y1 = oy + (packed >>> 4) + 1;
            mergeCell(gx, gz, y0, y1);
        }
    }

    private void mergeCell(int gx, int gz, int y0, int y1) {
        if (y0 < Short.MIN_VALUE + 1 || y1 > Short.MAX_VALUE - 1 || y1 <= y0) {
            return;
        }
        int idx = (gz << GRID_SHIFT) | gx;
        long rowValid = cellValid[gz];
        long bit = 1L << gx;
        if ((rowValid & bit) == 0L) {
            cellValid[gz] = rowValid | bit;
            cellBot[idx] = (short) y0;
            cellTop[idx] = (short) y1;
            if (rowValid == 0L) {
                rowMinBot[gz] = (short) y0;
                rowMaxTop[gz] = (short) y1;
            } else {
                if (y0 < rowMinBot[gz]) rowMinBot[gz] = (short) y0;
                if (y1 > rowMaxTop[gz]) rowMaxTop[gz] = (short) y1;
            }
        } else {
            int cb = cellBot[idx];
            int ct = cellTop[idx];
            if (y0 <= ct && y1 >= cb) {
                y0 = Math.min(cb, y0);
                y1 = Math.max(ct, y1);
            } else if (!preferSpan(y0, y1, cb, ct)) {
                return;
            }
            cellBot[idx] = (short) y0;
            cellTop[idx] = (short) y1;
            if (y0 < rowMinBot[gz]) rowMinBot[gz] = (short) y0;
            if (y1 > rowMaxTop[gz]) rowMaxTop[gz] = (short) y1;
        }
        if (gz < minGz) minGz = gz;
        if (gz > maxGz) maxGz = gz;
        if (y0 < minWorldY) minWorldY = y0;
        if (y1 > maxWorldY) maxWorldY = y1;
    }

    private boolean preferSpan(int y0, int y1, int cb, int ct) {
        if (camY < cb && camY < y0) {
            return y0 < cb;
        }
        return y1 > ct;
    }

    private boolean hasBudget() {
        return boxCount < MAX_OCC_BOXES && attemptCount < MAX_OCC_ATTEMPTS && emitCount < MAX_EMIT_ATTEMPTS;
    }

    /**
     * Merges the populated grid into overlapping 3D terrace boxes and rasterizes them,
     * scanning surface levels near {@code camY} first so the box budget is never spent
     * on deep underground slices before the terrain horizon is filled.
     */
    int buildAndRasterize() {
        if (!active || maxGz < minGz || maxWorldY <= minWorldY) {
            return 0;
        }
        Arrays.fill(prevMask, minGz, maxGz + 1, 0L);
        Arrays.fill(seenBoxes, 0);
        int lo = minWorldY + 1;
        int hi = maxWorldY;
        int cy = (int) Math.floor(camY);
        int nearLo = Math.max(lo, cy - 8);
        int nearHi = Math.min(hi, cy + 12);
        // 1. Fine 2-block terraces across the near-camera surface band (base upward).
        if (nearLo <= nearHi) {
            scanLevelRange(nearLo, nearHi, 2);
        }
        // 2. Higher hills/cliffs above the near band (4-block terraces).
        if (nearHi < hi && hasBudget()) {
            scanLevelRange(Math.max(lo, nearHi + 4), hi, 4);
        }
        // 3. Lower valleys/underground below the near band (6-block, then 12-block deep, top-down).
        if (nearLo > lo && hasBudget()) {
            int midLo = Math.max(lo, nearLo - 48);
            int dry = scanLevelRangeDown(Math.min(hi, nearLo - 4), midLo, 6, 0);
            if (midLo > lo && dry < 3 && hasBudget()) {
                scanLevelRangeDown(Math.max(lo, midLo - 12), lo, 12, dry);
            }
        }
        if (hasZ) {
            refreshAllDirtyTiles();
        }
        return boxCount;
    }

    private void scanLevelRange(int start, int end, int step) {
        if (start > end) {
            start = end;
        }
        int level = start;
        while (hasBudget()) {
            if (buildLevelMask(level)) {
                extractLevelBoxes();
            }
            if (level >= end) {
                break;
            }
            level = Math.min(end, level + step);
        }
    }

    private int scanLevelRangeDown(int start, int end, int step, int dryLevels) {
        if (start < end) {
            start = end;
        }
        int level = start;
        while (hasBudget()) {
            if (buildLevelMask(level)) {
                int before = boxCount;
                extractLevelBoxes();
                if (boxCount == before) {
                    if (boxCount >= 64 && ++dryLevels >= 3) {
                        break;
                    }
                } else {
                    dryLevels = 0;
                }
            }
            if (level <= end) {
                break;
            }
            level = Math.max(end, level - step);
        }
        return dryLevels;
    }

    private boolean buildLevelMask(int level) {
        boolean changed = false;
        boolean any = false;
        final short[] bots = this.cellBot;
        final short[] tops = this.cellTop;
        for (int gz = minGz; gz <= maxGz; gz++) {
            long valid = cellValid[gz];
            long mask = 0L;
            if (valid != 0L && rowMinBot[gz] < level && rowMaxTop[gz] >= level) {
                int row = gz << GRID_SHIFT;
                while (valid != 0L) {
                    int gx = Long.numberOfTrailingZeros(valid);
                    valid &= valid - 1L;
                    int idx = row | gx;
                    if (bots[idx] < level && tops[idx] >= level) {
                        mask |= (1L << gx);
                    }
                }
            }
            origMask[gz] = mask;
            remMask[gz] = mask;
            if (mask != prevMask[gz]) {
                prevMask[gz] = mask;
                changed = true;
            }
            if (mask != 0L) {
                any = true;
            }
        }
        return any && changed;
    }

    private void extractLevelBoxes() {
        // Visit rows nearest the camera first so close occluders populate zbuf before distant ones.
        int before = boxCount;
        int mid = Math.max(minGz, Math.min(maxGz, GRID_HALF));
        int maxDelta = Math.max(mid - minGz, maxGz - mid);
        for (int d = 0; d <= maxDelta && hasBudget(); d++) {
            int g1 = mid + d;
            if (g1 <= maxGz) {
                extractRowBoxes(g1);
            }
            if (d > 0 && hasBudget()) {
                int g0 = mid - d;
                if (g0 >= minGz) {
                    extractRowBoxes(g0);
                }
            }
        }
        if (boxCount > before) {
            refreshAllDirtyTiles();
            lastRefreshBoxCount = boxCount;
        }
    }

    private void extractRowBoxes(int gz) {
        while (remMask[gz] != 0L && hasBudget()) {
            int x0 = Long.numberOfTrailingZeros(remMask[gz]);
            long om = origMask[gz];
            int rLen = Long.numberOfTrailingZeros(~(om >>> x0));
            int xr = Math.min(GRID, x0 + rLen);
            int lLen = x0 == 0 ? 0 : Math.min(x0, Long.numberOfLeadingZeros((~om) << (GRID - x0)));
            int xl = x0 - lLen;
            int width = xr - xl;
            long runBits = width == GRID ? -1L : (((1L << width) - 1L) << xl);
            int z0 = gz;
            while (z0 > minGz && (origMask[z0 - 1] & runBits) == runBits) {
                z0--;
            }
            int z1 = gz;
            while (z1 < maxGz && (origMask[z1 + 1] & runBits) == runBits) {
                z1++;
            }
            for (int z = z0; z <= z1; z++) {
                remMask[z] &= ~runBits;
            }
            emitGridBox(xl, xr, z0, z1);
            if (boxCount - lastRefreshBoxCount >= REFRESH_BOX_INTERVAL) {
                refreshAllDirtyTiles();
                lastRefreshBoxCount = boxCount;
            }
        }
    }

    private void emitGridBox(int xl, int xr, int z0, int z1) {
        int key = xl | (xr << 6) | (z0 << 13) | (z1 << 19) | (1 << 30);
        int slot = (key ^ (key >>> 9) ^ (key >>> 18)) & SEEN_MASK;
        if (seenBoxes[slot] == key) {
            return;
        }
        seenBoxes[slot] = key;
        emitCount++;
        final short[] bots = this.cellBot;
        final short[] tops = this.cellTop;
        int bBot = Short.MIN_VALUE;
        int bTop = Short.MAX_VALUE;
        for (int z = z0; z <= z1; z++) {
            int row = z << GRID_SHIFT;
            for (int x = xl; x < xr; x++) {
                int idx = row | x;
                int cb = bots[idx];
                int ct = tops[idx];
                if (cb > bBot) bBot = cb;
                if (ct < bTop) bTop = ct;
            }
        }
        if (bTop <= bBot) {
            return;
        }
        float wx0 = (float) ((baseGx + xl) * CELL_BLOCKS - camX);
        float wx1 = (float) ((baseGx + xr) * CELL_BLOCKS - camX);
        float wz0 = (float) ((baseGz + z0) * CELL_BLOCKS - camZ);
        float wz1 = (float) ((baseGz + z1 + 1) * CELL_BLOCKS - camZ);
        rasterizeBox(wx0, (float) (bBot - camY), wz0, wx1, (float) (bTop - camY), wz1);
    }

    /** Inner-conservatively rasterizes one camera-relative strictly-opaque AABB. */
    void rasterizeBox(float x0, float y0, float z0, float x1, float y1, float z1) {
        if (!active || (eyeX >= x0 && eyeX <= x1 && eyeY >= y0 && eyeY <= y1 && eyeZ >= z0 && eyeZ <= z1)) {
            return;
        }
        int clipInfo = projectBoxCorners(x0, y0, z0, x1, y1, z1);
        int inCount = clipInfo & 15;
        if (inCount == 0) {
            return;
        }
        boolean needClip = inCount < 8;
        boolean anyClipped = needClip || (clipInfo & 16) != 0;
        if (!anyClipped && lastBoxMaxNz <= 0.0f) {
            return;
        }
        int ptCount = collectClippedPoints(needClip);
        if (ptCount < 3 || !buildEntryPlanes(x0, y0, z0, x1, y1, z1)) {
            return;
        }
        attemptCount++;
        int hullN = buildConvexHull(ptCount);
        if (hullN < 3) {
            return;
        }
        if (fillHull(hullN, anyClipped)) {
            boxCount++;
        }
    }

    private boolean buildEntryPlanes(float x0, float y0, float z0, float x1, float y1, float z1) {
        int n = 0;
        if (eyeX < x0) {
            if (!setAxisPlane(n++, 0, x0, x0 - eyeX)) return false;
        } else if (eyeX > x1) {
            if (!setAxisPlane(n++, 0, x1, eyeX - x1)) return false;
        }
        if (eyeY < y0) {
            if (!setAxisPlane(n++, 1, y0, y0 - eyeY)) return false;
        } else if (eyeY > y1) {
            if (!setAxisPlane(n++, 1, y1, eyeY - y1)) return false;
        }
        if (eyeZ < z0) {
            if (!setAxisPlane(n++, 2, z0, z0 - eyeZ)) return false;
        } else if (eyeZ > z1) {
            if (!setAxisPlane(n++, 2, z1, eyeZ - z1)) return false;
        }
        if (n == 0) {
            return false;
        }
        planeCount = n;
        for (int i = n; i < 3; i++) {
            pA[i] = 0.0;
            pAbsA[i] = 0.0;
            pAF[i] = 0.0f;
            pB[i] = 0.0;
            pCMin[i] = 2.0;
            pSpan[i] = 0.0;
        }
        return true;
    }

    private boolean setAxisPlane(int slot, int axis, double c, double eyeDist) {
        if (eyeDist < MIN_PLANE_EYE_DIST) {
            return false;
        }
        double r0 = invD.get(0, axis) - c * invD.m03();
        double r1 = invD.get(1, axis) - c * invD.m13();
        double rg = invD.get(2, axis) - c * invD.m23();
        double r3 = invD.get(3, axis) - c * invD.m33();
        if (!Double.isFinite(rg) || Math.abs(rg) < 1.0e-12) {
            return false;
        }
        double invG = -1.0 / rg;
        double a = r0 * (2.0 / W) * invG;
        double b = r1 * (2.0 / H) * invG;
        double c0 = (r3 - r0 - r1) * invG;
        double cMin = c0 + (a < 0.0 ? a : 0.0) + (b < 0.0 ? b : 0.0);
        double span = Math.abs(a) + Math.abs(b);
        if (!Double.isFinite(a) || !Double.isFinite(b) || !Double.isFinite(cMin)
            || Math.abs(a) > MAX_PLANE_COEFF || Math.abs(b) > MAX_PLANE_COEFF
            || Math.abs(cMin) > MAX_PLANE_COEFF) {
            return false;
        }
        double scale = 1.0 - Z_REL_EPS;
        double as = a * scale;
        pA[slot] = as;
        pAbsA[slot] = Math.abs(as);
        pAF[slot] = (float) as;
        pB[slot] = b * scale;
        pCMin[slot] = cMin * scale - Z_ABS_EPS;
        pSpan[slot] = span * scale;
        return true;
    }

    private int projectBoxCorners(float x0, float y0, float z0, float x1, float y1, float z1) {
        int inCount = 0;
        int nearFlag = 0;
        float maxNz = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            float x = (i & 1) == 0 ? x0 : x1;
            float y = (i & 2) == 0 ? y0 : y1;
            float z = (i & 4) == 0 ? z0 : z1;
            float wx = m00 * x + m10 * y + m20 * z + m30;
            float wy = m01 * x + m11 * y + m21 * z + m31;
            float wz = m02 * x + m12 * y + m22 * z + m32;
            float ww = m03 * x + m13 * y + m23 * z + m33;
            cx[i] = wx;
            cy[i] = wy;
            cw[i] = ww;
            if (ww >= NEAR_W) {
                inCount++;
                float nz = wz / ww;
                if (nz > maxNz) maxNz = nz;
                if (nz > MAX_CLIPPED_Z) {
                    nearFlag = 16;
                }
            }
        }
        lastBoxMaxNz = maxNz;
        return inCount | nearFlag;
    }

    private int collectClippedPoints(boolean needClip) {
        int n = 0;
        double minU = Double.POSITIVE_INFINITY, maxU = Double.NEGATIVE_INFINITY;
        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            float w = cw[i];
            if (w >= NEAR_W) {
                double invW = 1.0 / w;
                double u = (cx[i] * invW + 1.0) * HALF_W;
                double v = (cy[i] * invW + 1.0) * HALF_H;
                px[n] = u; py[n] = v; n++;
                if (u < minU) minU = u;
                if (u > maxU) maxU = u;
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
            }
        }
        if (needClip) {
            int start = n;
            n = appendEdgeClips(n);
            for (int i = start; i < n; i++) {
                double u = px[i], v = py[i];
                if (u < minU) minU = u;
                if (u > maxU) maxU = u;
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
            }
        }
        if (maxU <= 0.0 || minU >= W || maxV <= 0.0 || minV >= H
            || (maxU - minU) < 2.0 || (maxV - minV) < 2.0) {
            return 0;
        }
        // Skip occluder boxes already completely behind closer (or equal-depth) occluders in zbuf.
        if (!needClip && hasZ && isRectOccludedAt(
            (float) minU, (float) maxU, (float) minV, (float) maxV,
            Math.max(0.0f, lastBoxMaxNz) * (1.0f - Z_REL_EPS))) {
            return 0;
        }
        return n;
    }

    private int appendEdgeClips(int n) {
        double invNear = 1.0 / NEAR_W;
        for (int e = 0; e < 12; e++) {
            int a = EDGE_A[e];
            int b = EDGE_B[e];
            float wa = cw[a];
            float wb = cw[b];
            if ((wa >= NEAR_W) == (wb >= NEAR_W)) {
                continue;
            }
            double t = (NEAR_W - wa) / (double) (wb - wa);
            double ix = cx[a] + (cx[b] - cx[a]) * t;
            double iy = cy[a] + (cy[b] - cy[a]) * t;
            px[n] = (ix * invNear + 1.0) * HALF_W;
            py[n] = (iy * invNear + 1.0) * HALF_H;
            n++;
        }
        return n;
    }

    /** Andrew's monotone chain 2D convex hull on {@code px/py[0..n-1]} (n <= 20). */
    private int buildConvexHull(int n) {
        sortPoints(n);
        int k = 0;
        for (int i = 0; i < n; i++) {
            double x = px[i], y = py[i];
            while (k >= 2 && cross(hx[k - 2], hy[k - 2], hx[k - 1], hy[k - 1], x, y) <= 0.0) {
                k--;
            }
            hx[k] = x;
            hy[k] = y;
            k++;
        }
        int lower = k + 1;
        for (int i = n - 2; i >= 0; i--) {
            double x = px[i], y = py[i];
            while (k >= lower && cross(hx[k - 2], hy[k - 2], hx[k - 1], hy[k - 1], x, y) <= 0.0) {
                k--;
            }
            hx[k] = x;
            hy[k] = y;
            k++;
        }
        return k - 1;
    }

    private void sortPoints(int n) {
        for (int i = 1; i < n; i++) {
            double x = px[i], y = py[i];
            int j = i - 1;
            while (j >= 0 && (px[j] > x || (px[j] == x && py[j] > y))) {
                px[j + 1] = px[j];
                py[j + 1] = py[j];
                j--;
            }
            px[j + 1] = x;
            py[j + 1] = y;
        }
    }

    private static double cross(double ox, double oy, double ax, double ay, double bx, double by) {
        return (ax - ox) * (by - oy) - (ay - oy) * (bx - ox);
    }

    private void precomputeHullSlopes(int hn) {
        int prev = hn - 1;
        for (int i = 0; i < hn; i++) {
            double dy = hy[i] - hy[prev];
            hSlope[i] = dy != 0.0 ? (hx[i] - hx[prev]) / dy : 0.0;
            prev = i;
        }
    }

    private void ensureZCleared() {
        if (!hasZ) {
            Arrays.fill(zbuf, 0.0f);
            Arrays.fill(tileMin, 0.0f);
            Arrays.fill(rowTileDirty, 0);
            hasZ = true;
        }
    }

    private boolean fillHull(int hn, boolean anyClipped) {
        double minV = hy[0], maxV = hy[0];
        for (int i = 1; i < hn; i++) {
            double v = hy[i];
            if (v < minV) minV = v;
            if (v > maxV) maxV = v;
        }
        int iy0 = minV <= -EDGE_EPS ? 0 : (int) Math.ceil(minV + EDGE_EPS);
        int iy1 = maxV >= H + EDGE_EPS ? H - 1 : (int) Math.floor(maxV - EDGE_EPS) - 1;
        if (iy0 > iy1) {
            return false;
        }
        ensureZCleared();
        precomputeHullSlopes(hn);
        float boxMaxZ = anyClipped ? 2.0f : lastBoxMaxNz * (1.0f - Z_REL_EPS);
        boolean wrote = false;
        intersectScanline(hn, iy0);
        double l0 = scanOut[0], r0 = scanOut[1];
        for (int iy = iy0; iy <= iy1; iy++) {
            intersectScanline(hn, iy + 1);
            double l1 = scanOut[0], r1 = scanOut[1];
            double lo = Math.max(l0, l1);
            double hi = Math.min(r0, r1);
            if (hi - lo > 1.0) {
                int sx = lo <= -EDGE_EPS ? 0 : (int) Math.ceil(lo + EDGE_EPS);
                int ex = hi >= W + EDGE_EPS ? W - 1 : (int) Math.floor(hi - EDGE_EPS) - 1;
                if (sx <= ex) {
                    wrote |= fillSpan(iy, sx, ex, anyClipped, boxMaxZ);
                }
            }
            l0 = l1;
            r0 = r1;
        }
        return wrote;
    }

    private void intersectScanline(int hn, double y) {
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        int prev = hn - 1;
        for (int i = 0; i < hn; i++) {
            double x0 = hx[prev], y0 = hy[prev];
            double y1 = hy[i];
            if (y0 == y) {
                if (x0 < lo) lo = x0;
                if (x0 > hi) hi = x0;
            } else if ((y0 < y && y1 > y) || (y0 > y && y1 < y)) {
                double x = x0 + (y - y0) * hSlope[i];
                if (x < lo) lo = x;
                if (x > hi) hi = x;
            }
            prev = i;
        }
        scanOut[0] = lo;
        scanOut[1] = hi;
    }

    private boolean fillSpan(int iy, int sx, int ex, boolean anyClipped, float boxMaxZ) {
        if (anyClipped) {
            return fillSpanClipped(iy, sx, ex);
        }
        int pc = planeCount;
        if (pc == 1) return fillSpanOne(iy, sx, ex, boxMaxZ);
        if (pc == 2) return fillSpanTwo(iy, sx, ex, boxMaxZ);
        return fillSpanThree(iy, sx, ex, boxMaxZ);
    }

    /**
     * Evaluates one affine plane at chunk start {@code cx0} with a conservative float-drift
     * margin, returning {@code Float.NaN} when the entire chunk is at or behind {@code tMin}.
     */
    private static float planeChunkStart(double rz, double da, double absA, int cx0, int len, float tMin) {
        double d0 = rz + da * cx0;
        double d0e = d0 + da * len;
        if (d0 <= tMin && d0e <= tMin) {
            return Float.NaN;
        }
        return (float) (d0 - (Math.abs(d0) + Math.abs(d0e) + absA) * CHUNK_FLOAT_ERR);
    }

    private boolean fillSpanOne(int iy, int sx, int ex, float boxMaxZ) {
        final float[] zb = this.zbuf;
        final float[] tm = this.tileMin;
        final double da0 = pA[0], absA0 = pAbsA[0], rz0 = pCMin[0] + pB[0] * iy;
        final float fa0 = pAF[0];
        final int row = iy << W_SHIFT, ty = iy >>> TILE_SHIFT, tRow = ty << TW_SHIFT;
        final int tx0 = sx >>> TILE_SHIFT, tx1 = ex >>> TILE_SHIFT;
        int dirty = 0;
        for (int tx = tx0; tx <= tx1; tx++) {
            float tMin = tm[tRow + tx];
            if (boxMaxZ <= tMin) continue;
            int cx0 = tx == tx0 ? sx : (tx << TILE_SHIFT);
            int cx1 = tx == tx1 ? ex : (tx << TILE_SHIFT) + 7;
            float z0 = planeChunkStart(rz0, da0, absA0, cx0, cx1 - cx0, tMin);
            if (Float.isNaN(z0)) continue;
            boolean w = false;
            for (int i = row + cx0, end = row + cx1; i <= end; i++) {
                if (z0 > zb[i]) { zb[i] = z0; w = true; }
                z0 += fa0;
            }
            if (w) dirty |= (1 << tx);
        }
        if (dirty == 0) return false;
        rowTileDirty[ty] |= dirty;
        return true;
    }

    private boolean fillSpanTwo(int iy, int sx, int ex, float boxMaxZ) {
        final float[] zb = this.zbuf;
        final float[] tm = this.tileMin;
        final double rz0 = pCMin[0] + pB[0] * iy, rz1 = pCMin[1] + pB[1] * iy;
        final int row = iy << W_SHIFT, ty = iy >>> TILE_SHIFT, tRow = ty << TW_SHIFT;
        final int tx0 = sx >>> TILE_SHIFT, tx1 = ex >>> TILE_SHIFT;
        int dirty = 0;
        for (int tx = tx0; tx <= tx1; tx++) {
            float tMin = tm[tRow + tx];
            if (boxMaxZ <= tMin) continue;
            int cx0 = tx == tx0 ? sx : (tx << TILE_SHIFT);
            int cx1 = tx == tx1 ? ex : (tx << TILE_SHIFT) + 7;
            int len = cx1 - cx0;
            float z0 = planeChunkStart(rz0, pA[0], pAbsA[0], cx0, len, tMin);
            if (Float.isNaN(z0)) continue;
            float z1 = planeChunkStart(rz1, pA[1], pAbsA[1], cx0, len, tMin);
            if (Float.isNaN(z1)) continue;
            if (writeChunkTwo(zb, row + cx0, row + cx1, z0, z1, pAF[0], pAF[1])) {
                dirty |= (1 << tx);
            }
        }
        if (dirty == 0) return false;
        rowTileDirty[ty] |= dirty;
        return true;
    }

    private static boolean writeChunkTwo(
        float[] zb, int start, int end, float z0, float z1, float fa0, float fa1
    ) {
        boolean w = false;
        for (int i = start; i <= end; i++) {
            float z = Math.min(z0, z1);
            if (z > zb[i]) { zb[i] = z; w = true; }
            z0 += fa0;
            z1 += fa1;
        }
        return w;
    }

    private boolean fillSpanThree(int iy, int sx, int ex, float boxMaxZ) {
        final float[] zb = this.zbuf;
        final float[] tm = this.tileMin;
        final double rz0 = pCMin[0] + pB[0] * iy;
        final double rz1 = pCMin[1] + pB[1] * iy;
        final double rz2 = pCMin[2] + pB[2] * iy;
        final int row = iy << W_SHIFT, ty = iy >>> TILE_SHIFT, tRow = ty << TW_SHIFT;
        final int tx0 = sx >>> TILE_SHIFT, tx1 = ex >>> TILE_SHIFT;
        int dirty = 0;
        for (int tx = tx0; tx <= tx1; tx++) {
            float tMin = tm[tRow + tx];
            if (boxMaxZ <= tMin) continue;
            int cx0 = tx == tx0 ? sx : (tx << TILE_SHIFT);
            int cx1 = tx == tx1 ? ex : (tx << TILE_SHIFT) + 7;
            if (fillChunkThree(zb, row, cx0, cx1, rz0, rz1, rz2, tMin)) {
                dirty |= (1 << tx);
            }
        }
        if (dirty == 0) return false;
        rowTileDirty[ty] |= dirty;
        return true;
    }

    private boolean fillChunkThree(
        float[] zb, int row, int cx0, int cx1, double rz0, double rz1, double rz2, float tMin
    ) {
        int len = cx1 - cx0;
        float z0 = planeChunkStart(rz0, pA[0], pAbsA[0], cx0, len, tMin);
        if (Float.isNaN(z0)) return false;
        float z1 = planeChunkStart(rz1, pA[1], pAbsA[1], cx0, len, tMin);
        if (Float.isNaN(z1)) return false;
        float z2 = planeChunkStart(rz2, pA[2], pAbsA[2], cx0, len, tMin);
        if (Float.isNaN(z2)) return false;
        return writeChunkThree(zb, row + cx0, row + cx1, z0, z1, z2, pAF[0], pAF[1], pAF[2]);
    }
    private static boolean writeChunkThree(
        float[] zb, int start, int end, float z0, float z1, float z2, float fa0, float fa1, float fa2
    ) {
        boolean w = false;
        for (int i = start; i <= end; i++) {
            float z = Math.min(z0, Math.min(z1, z2));
            if (z > zb[i]) { zb[i] = z; w = true; }
            z0 += fa0;
            z1 += fa1;
            z2 += fa2;
        }
        return w;
    }

    private boolean fillSpanClipped(int iy, int sx, int ex) {
        final float[] zb = this.zbuf;
        final double a0 = pA[0], a1 = pA[1], a2 = pA[2];
        double z0 = pCMin[0] + pB[0] * iy + a0 * sx;
        double z1 = pCMin[1] + pB[1] * iy + a1 * sx;
        double z2 = pCMin[2] + pB[2] * iy + a2 * sx;
        final double s0 = pSpan[0], s1 = pSpan[1], s2 = pSpan[2];
        final double maxClip = MAX_CLIPPED_Z * (1.0 - Z_REL_EPS) - Z_ABS_EPS;
        final int row = iy << W_SHIFT;
        int dirty = 0;
        for (int ix = sx; ix <= ex; ix++) {
            double zMax = Math.min(z0 + s0, Math.min(z1 + s1, z2 + s2));
            if (zMax <= maxClip) {
                float z = (float) Math.min(z0, Math.min(z1, z2));
                int idx = row + ix;
                if (z > zb[idx]) {
                    zb[idx] = z;
                    dirty |= (1 << (ix >>> TILE_SHIFT));
                }
            }
            z0 += a0; z1 += a1; z2 += a2;
        }
        if (dirty == 0) return false;
        rowTileDirty[iy >>> TILE_SHIFT] |= dirty;
        return true;
    }

    private void refreshAllDirtyTiles() {
        for (int ty = 0; ty < TH; ty++) {
            int mask = rowTileDirty[ty];
            while (mask != 0) {
                int tx = Integer.numberOfTrailingZeros(mask);
                mask &= mask - 1;
                refreshTile(tx, ty);
            }
        }
    }

    private float refreshTile(int tx, int ty) {
        int t = (ty << TW_SHIFT) | tx;
        rowTileDirty[ty] &= ~(1 << tx);
        final float[] zb = this.zbuf;
        float cur = tileMin[t];
        int x0 = tx << TILE_SHIFT;
        int y0 = ty << TILE_SHIFT;
        int r0 = (y0 << W_SHIFT) + x0;
        int r7 = r0 + (7 << W_SHIFT);
        float m = Math.min(Math.min(zb[r0], zb[r0 + 7]), Math.min(zb[r7], zb[r7 + 7]));
        if (m <= cur) {
            return cur;
        }
        for (int dy = 0; dy < 8; dy++) {
            int row = ((y0 + dy) << W_SHIFT) + x0;
            float a = Math.min(Math.min(zb[row], zb[row + 1]), Math.min(zb[row + 2], zb[row + 3]));
            float b = Math.min(Math.min(zb[row + 4], zb[row + 5]), Math.min(zb[row + 6], zb[row + 7]));
            m = Math.min(m, Math.min(a, b));
            if (m <= cur) {
                return cur;
            }
        }
        tileMin[t] = m;
        return m;
    }

    /** Returns {@code true} when at least one occluder wrote into the depth buffer. */
    boolean hasOccluders() {
        return hasZ;
    }

    /**
     * Outer-conservative occlusion test for a camera-relative tight geometry AABB.
     * Returns {@code true} only when every screen-space cell overlapping the AABB is strictly
     * closer in {@link #zbuf} than the AABB's nearest corner.
     */
    boolean isOccluded(float x0, float y0, float z0, float x1, float y1, float z1) {
        if (!hasZ || minDistSqToEye(x0, y0, z0, x1, y1, z1) <= MIN_TEST_DIST_SQ) {
            return false;
        }
        float minU = Float.POSITIVE_INFINITY, maxU = Float.NEGATIVE_INFINITY;
        float minV = Float.POSITIVE_INFINITY, maxV = Float.NEGATIVE_INFINITY;
        float maxNz = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            float x = (i & 1) == 0 ? x0 : x1;
            float y = (i & 2) == 0 ? y0 : y1;
            float z = (i & 4) == 0 ? z0 : z1;
            float ww = m03 * x + m13 * y + m23 * z + m33;
            if (!(ww > TEST_NEAR_W) || !Float.isFinite(ww)) {
                return false;
            }
            float wz = m02 * x + m12 * y + m22 * z + m32;
            if (wz > ww) {
                return false;
            }
            float invW = 1.0f / ww;
            float u = ((m00 * x + m10 * y + m20 * z + m30) * invW + 1.0f) * HALF_W;
            float v = ((m01 * x + m11 * y + m21 * z + m31) * invW + 1.0f) * HALF_H;
            float nz = wz * invW;
            if (u < minU) minU = u;
            if (u > maxU) maxU = u;
            if (v < minV) minV = v;
            if (v > maxV) maxV = v;
            if (nz > maxNz) maxNz = nz;
        }
        if (!Float.isFinite(maxNz)) {
            return false;
        }
        float nearestZ = Math.max(0.0f, maxNz) * (1.0f + Z_REL_EPS) + Z_ABS_EPS;
        return isRectOccludedAt(minU, maxU, minV, maxV, nearestZ);
    }

    private float minDistSqToEye(float x0, float y0, float z0, float x1, float y1, float z1) {
        float ex = (float) eyeX, ey = (float) eyeY, ez = (float) eyeZ;
        float dx = ex < x0 ? x0 - ex : (ex > x1 ? ex - x1 : 0.0f);
        float dy = ey < y0 ? y0 - ey : (ey > y1 ? ey - y1 : 0.0f);
        float dz = ez < z0 ? z0 - ez : (ez > z1 ? ez - z1 : 0.0f);
        return dx * dx + dy * dy + dz * dz;
    }

    private boolean isRectOccludedAt(float minU, float maxU, float minV, float maxV, float nearestZ) {
        if (!(maxU >= 0.0f && minU < W && maxV >= 0.0f && minV < H && nearestZ < 1.0f)) {
            return false;
        }
        int ix0 = minU <= EDGE_EPS ? 0 : (int) Math.floor(minU - EDGE_EPS);
        int ix1 = maxU >= W - 1 - EDGE_EPS ? W - 1 : (int) Math.floor(maxU + EDGE_EPS);
        int iy0 = minV <= EDGE_EPS ? 0 : (int) Math.floor(minV - EDGE_EPS);
        int iy1 = maxV >= H - 1 - EDGE_EPS ? H - 1 : (int) Math.floor(maxV + EDGE_EPS);
        final float[] zb = this.zbuf;
        int r0 = iy0 << W_SHIFT;
        int r1 = iy1 << W_SHIFT;
        if (zb[r0 + ix0] <= nearestZ || zb[r0 + ix1] <= nearestZ
            || zb[r1 + ix0] <= nearestZ || zb[r1 + ix1] <= nearestZ) {
            return false;
        }
        return areTilesOccluded(ix0, ix1, iy0, iy1, nearestZ);
    }

    private boolean areTilesOccluded(int ix0, int ix1, int iy0, int iy1, float nearestZ) {
        final float[] tm = this.tileMin;
        int tx0 = ix0 >>> TILE_SHIFT, tx1 = ix1 >>> TILE_SHIFT;
        int ty0 = iy0 >>> TILE_SHIFT, ty1 = iy1 >>> TILE_SHIFT;
        for (int ty = ty0; ty <= ty1; ty++) {
            int tRow = ty << TW_SHIFT;
            int yLo = ty << TILE_SHIFT;
            int yHi = yLo + 7;
            boolean fullY = iy0 <= yLo && iy1 >= yHi;
            int sy0 = fullY ? yLo : Math.max(iy0, yLo);
            int sy1 = fullY ? yHi : Math.min(iy1, yHi);
            for (int tx = tx0; tx <= tx1; tx++) {
                if (tm[tRow + tx] > nearestZ) {
                    continue;
                }
                int xLo = tx << TILE_SHIFT;
                int xHi = xLo + 7;
                if (fullY && ix0 <= xLo && ix1 >= xHi) {
                    if ((rowTileDirty[ty] & (1 << tx)) == 0 || refreshTile(tx, ty) <= nearestZ) {
                        return false;
                    }
                    continue;
                }
                if (!isSubTileOccluded(Math.max(ix0, xLo), Math.min(ix1, xHi), sy0, sy1, nearestZ)) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean isSubTileOccluded(int sx0, int sx1, int sy0, int sy1, float nearestZ) {
        final float[] zb = this.zbuf;
        for (int iy = sy0; iy <= sy1; iy++) {
            int row = iy << W_SHIFT;
            for (int ix = sx0; ix <= sx1; ix++) {
                if (zb[row + ix] <= nearestZ) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Test-only check of the coarse Hi-Z invariant across all {@code 16x9} tiles. */
    boolean verifyHiZInvariant() {
        if (!hasZ) {
            return true;
        }
        for (int ty = 0; ty < TH; ty++) {
            for (int tx = 0; tx < TW; tx++) {
                float exact = Float.POSITIVE_INFINITY;
                for (int dy = 0; dy < 8; dy++) {
                    int row = ((ty * 8 + dy) << W_SHIFT) + tx * 8;
                    for (int dx = 0; dx < 8; dx++) {
                        exact = Math.min(exact, zbuf[row + dx]);
                    }
                }
                float cached = tileMin[(ty << TW_SHIFT) | tx];
                boolean dirty = (rowTileDirty[ty] & (1 << tx)) != 0;
                if (cached > exact || (!dirty && cached != exact)) {
                    return false;
                }
            }
        }
        return true;
    }
}
